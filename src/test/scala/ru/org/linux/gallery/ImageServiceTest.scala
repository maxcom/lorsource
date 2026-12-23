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

import java.nio.file.{Files, Path, StandardOpenOption}
import java.nio.file.attribute.FileTime

import munit.FunSuite
import org.mockito.Mockito
import org.springframework.util.FileSystemUtils

import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.spring.SiteConfig
import ru.org.linux.user.UserService

/** Юнит-тесты для [[ImageService]] (выборочно). */
class ImageServiceTest extends FunSuite:
  private val siteConfig = Mockito.mock(classOf[SiteConfig])
  private val imageDao = Mockito.mock(classOf[ImageDao])
  private val userService = Mockito.mock(classOf[UserService])
  private val springDB = Mockito.mock(classOf[SpringDB])

  private def newService(uploadPath: String = "/tmp/lor-image-service-test"): ImageService =
    Mockito.when(siteConfig.getUploadPath).thenReturn(uploadPath)
    Mockito.when(siteConfig.getSecureUrl).thenReturn("http://localhost/")
    new ImageService(imageDao, userService, siteConfig, springDB)

  /** Оригинал и JPEG-превью лежат по тем же путям, что после сохранения топика. */
  private def withAvif(body: (ImageService, Image, Path) => Unit): Unit =
    val root = Files.createTempDirectory("lor-avif-")
    val image = Image(42, 1, "images/42/original.avif", deleted = false)
    val original = root.resolve(image.original)
    try
      Files.createDirectories(original.getParent)
      Files.copy(Path.of("src/test/resources/images/screenshot.avif"), original)
      Files.copy(Path.of("sql/demo-images/screenshot/1000px.jpg"), root.resolve(image.getMedium))
      body(newService(root.toString + "/"), image, original)
    finally
      FileSystemUtils.deleteRecursively(root)

  test("повторный просмотр топика использует уже прочитанные размеры AVIF"):
    withAvif { (service, image, _) =>
      val first = service.prepareImage(image).get
      val second = service.prepareImage(image, lazyLoad = true).get
      assertEquals((first.fullInfo.getWidth, first.fullInfo.getHeight), (1280, 720))
      assert(second.fullInfo eq first.fullInfo)
      assert(second.lazyLoad)
    }

  test("изменение времени или размера AVIF обновляет данные, удалённый файл не берётся из кэша"):
    withAvif { (service, image, original) =>
      val first = service.prepareImage(image).get.fullInfo
      val modified = FileTime.fromMillis(Files.getLastModifiedTime(original).toMillis + 60000)
      Files.setLastModifiedTime(original, modified)
      val updated = service.prepareImage(image).get.fullInfo
      assert(!(updated eq first))

      // Добавляем пустой блок free, оставляя время изменения прежним.
      Files.write(original, Array[Byte](0, 0, 0, 8, 'f', 'r', 'e', 'e'), StandardOpenOption.APPEND)
      Files.setLastModifiedTime(original, modified)
      assertEquals(service.prepareImage(image).get.fullInfo.getSize, first.getSize + 8)

      Files.delete(original)
      assertEquals(service.prepareImage(image), None)
    }

  test("prepareImageReturnsNoneForPurged"):
    val service = newService()
    val image = Image(id = 42, topicId = 1, original = "images/42/original.jpg", deleted = true, purged = true)

    val prepared = service.prepareImage(image)

    assert(prepared.isEmpty, "purged image should not be prepared")

  test("prepareImageReturnsNoneForPurgedLazy"):
    val service = newService()
    val image = Image(id = 43, topicId = 1, original = "images/43/original.jpg", deleted = false, purged = true)

    val prepared = service.prepareImage(image, lazyLoad = true)

    assert(prepared.isEmpty, "purged image should not be prepared (lazy)")
end ImageServiceTest
