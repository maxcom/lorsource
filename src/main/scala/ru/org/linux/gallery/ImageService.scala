/*
 * Copyright 1998-2026 Linux.org.ru
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package ru.org.linux.gallery

import java.io.{File, FileNotFoundException, IOException}
import java.nio.file.{Files, NoSuchFileException, Path}
import java.nio.file.attribute.{BasicFileAttributes, FileTime}
import java.time.{Duration, Instant}

import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

import com.github.benmanes.caffeine.cache.{Cache, Caffeine}
import com.google.common.base.Preconditions
import com.typesafe.scalalogging.StrictLogging
import org.jspecify.annotations.Nullable
import org.springframework.stereotype.Service
import org.springframework.validation.Errors
import org.springframework.web.multipart.MultipartFile

import ru.org.linux.auth.AuthorizedSession
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.spring.SiteConfig
import ru.org.linux.topic.{PreparedGalleryItem, PreparedImage, Topic}
import ru.org.linux.user.{User, UserService}
import ru.org.linux.util.BadImageException
import ru.org.linux.util.image.{ImageInfo, ImageUtil}

@Service
class ImageService(imageDao: ImageDao, userService: UserService, siteConfig: SiteConfig, springDB: SpringDB)
    extends StrictLogging:

  private val previewPath = new File(siteConfig.getUploadPath + "/gallery/preview")
  private val galleryPath = new File(siteConfig.getUploadPath + "/images")
  private val htmlPath = siteConfig.getUploadPath

  private case class AvifKey(filename: String, fileKey: AnyRef, size: Long, modified: FileTime)
  private val avifInfo: Cache[AvifKey, ImageInfo] = Caffeine.newBuilder().maximumSize(4096).build()

  /** NightMonkeys читает AVIF целиком даже для получения размеров. При показе топика проверяем атрибуты файла одним
    * запросом и повторно используем размеры, пока оригинал не изменился.
    */
  private def originalInfo(filename: String): ImageInfo =
    if filename.endsWith(".avif") then
      val attrs = Files.readAttributes(Path.of(filename), classOf[BasicFileAttributes])
      val key = AvifKey(filename, attrs.fileKey(), attrs.size(), attrs.lastModifiedTime())
      avifInfo.get(key, _ => new ImageInfo(filename))
    else
      new ImageInfo(filename)

  /** Пометить изображение удалённым (`images.deleted`). Историю правки и `lastmod` топика записывает вызывающий —
    * [[ru.org.linux.topic.TopicService.modifyTopic]], в той же транзакции, что и остальные правки топика.
    */
  def deleteImage(image: Image)(using Transaction): Unit = imageDao.deleteImage(image)

  def prepareGalleryItem(item: GalleryItem): PreparedGalleryItem =
    PreparedGalleryItem(item, userService.getUserCached(item.userid), new ImageInfo(htmlPath + item.image.getMedium))

  def prepareImage(image: Image): Option[PreparedImage] = prepareImage(image, lazyLoad = false)

  def prepareImage(image: Image, lazyLoad: Boolean): Option[PreparedImage] =
    Preconditions.checkNotNull(image)

    if image.purged then
      logger.info(s"Image purged, skip prepare id=${image.id}")
      None
    else
      val mediumName = image.getMedium

      try
        val mediumImageInfo = new ImageInfo(htmlPath + mediumName)
        val fullInfo = originalInfo(htmlPath + image.original)
        val medURI = siteConfig.getSecureUrl + mediumName
        val fullURI = siteConfig.getSecureUrl + image.original

        Some(PreparedImage(medURI, mediumImageInfo, fullURI, fullInfo, image, lazyLoad))
      catch
        case e @ (_: FileNotFoundException | _: NoSuchFileException) =>
          logger.error(s"Image not found! id=${image.id}: ${e.getMessage}")
          None
        case NonFatal(e) =>
          logger.error(s"Bad image id=${image.id}", e)
          None
    end if
  end prepareImage

  def prepareGalleryItem(items: java.util.List[GalleryItem]): java.util.List[PreparedGalleryItem] =
    items
      .asScala
      .flatMap { img =>
        try
          Some(prepareGalleryItem(img))
        catch
          case NonFatal(ex) =>
            logger.warn("Failed to get info for {}", img.image.getMedium, ex)
            None
      }
      .asJava

  def getGalleryItems(countItems: Int, tagId: Int): Seq[GalleryItem] = imageDao.getGalleryItems(countItems, tagId)

  def getGalleryItems(countItems: Int): java.util.List[GalleryItem] = imageDao.getGalleryItems(countItems).asJava

  def allImagesForTopic(topic: Topic): Seq[Image] = imageDao.allImagesForTopic(topic.id)

  @throws(classOf[IOException]) @throws(classOf[BadImageException])
  private def createImagePreview(user: User, file: File, errors: Errors): Option[UploadedImagePreview] =
    if !file.isFile then
      errors.reject(null, "Сбой загрузки изображения: не файл")

    if !file.canRead then
      errors.reject(null, "Сбой загрузки изображения: файл нельзя прочитать")

    if file.length > Image.MaxFileSize then
      errors.reject(null, "Сбой загрузки изображения: слишком большой файл")

    val imageParam = ImageUtil.imageInfo(file)

    if imageParam.getHeight < Image.MinDimension || imageParam.getHeight > Image.MaxDimension then
      errors.reject(null, "Сбой загрузки изображения: недопустимые размеры изображения")

    if imageParam.getWidth < Image.MinDimension || imageParam.getWidth > Image.MaxDimension then
      errors.reject(null, "Сбой загрузки изображения: недопустимые размеры изображения")

    if imageParam.getHeight / (imageParam.getWidth + 1d) > 2.3 then
      errors.reject(null, "Сбой загрузки изображения: слишком узкое изображение")

    if imageParam.getWidth / (imageParam.getHeight + 1d) > 5 then
      errors.reject(null, "Сбой загрузки изображения: слишком широкое изображение")

    if !errors.hasErrors then
      Some(
        UploadedImagePreview.create(
          prefix = uploadedImagePrefix(user),
          extension = imageParam.getExtension,
          previewPath = previewPath,
          uploadedData = file))
    else
      None
  end createImagePreview

  private def uploadedImagePrefix(user: User) = s"preview-${user.id}-"

  private def saveToTempFile(
      @Nullable
      imageUpload: MultipartFile): Option[File] =
    if imageUpload != null && !imageUpload.isEmpty then
      val uploadedFile = File.createTempFile("lor-image-", "")
      logger.debug(s"Transferring upload to: $uploadedFile")
      imageUpload.transferTo(uploadedFile.toPath)

      Some(uploadedFile)
    else
      None

  def processUpload(uploadedImage: Option[String], imageUpload: MultipartFile, errors: Errors)(using
      currentUser: AuthorizedSession): Option[UploadedImagePreview] =
    val image = saveToTempFile(imageUpload)

    image match
      case Some(image) =>
        try
          createImagePreview(currentUser.user, image, errors).map { previewImage =>
            logger.info(s"Created image preview: $image -> ${previewImage.mainFile}")

            previewImage
          }
        catch
          case e: BadImageException =>
            errors.reject(null, "Некорректное изображение: " + e.getMessage)
            None
      case None =>
        uploadedImage
          .filter(_.startsWith(uploadedImagePrefix(currentUser.user)))
          .map(f => UploadedImagePreview.reuse(previewPath, f))
          .filter(_.mainFile.exists)
  end processUpload

  def saveImage(imagePreview: UploadedImagePreview, msgid: Int): Unit =
    springDB.localTx {
      val id = imageDao.saveImage(msgid, imagePreview.extension)

      imagePreview.moveTo(galleryPath, id.toString)
    }

  def cleanOldPreviews(age: Duration): Unit =
    if previewPath.exists() then
      val deadline = Instant.now.minus(age)

      Files
        .newDirectoryStream(previewPath.toPath)
        .asScala
        .filter(p => p.toFile.isFile && Files.getLastModifiedTime(p).toInstant.isBefore(deadline))
        .foreach { p =>
          logger.info(s"Delete old preview $p (last modified ${Files.getLastModifiedTime(p)})")

          p.toFile.delete()
        }

  /** Физически удалить с диска все файлы изображения (каталог `images/{id}/`).
    *
    * @return
    *   true если каталог существовал и был удалён (или уже отсутствовал, но считаем успешным no-op для идемпотности).
    *   false при ошибке удаления.
    */
  def purgeImageFiles(image: Image): Boolean =
    val dir = Path.of(siteConfig.getUploadPath, "images", image.id.toString)

    try
      if Files.isDirectory(dir) then
        val stream = Files.newDirectoryStream(dir)
        try
          stream
            .asScala
            .foreach { f =>
              Files.deleteIfExists(f)
            }
          Files.deleteIfExists(dir)
        finally
          stream.close()
        logger.info(s"Purged image files id=${image.id} dir=$dir")
      else
        logger.info(s"Image dir already absent id=${image.id} dir=$dir")
      true
    catch
      case e: IOException =>
        logger.warn(s"Failed to purge image files id=${image.id} dir=$dir: ${e.getMessage}")
        false
    end try
  end purgeImageFiles

  /** Пометить изображения как физически удалённые в одной транзакции. */
  def markPurged(ids: Seq[Int]): Unit =
    springDB.localTx {
      imageDao.markPurged(ids)
    }
end ImageService
