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
package ru.org.linux.user

import munit.FunSuite
import org.jsoup.Jsoup
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.gallery.Image
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.{SpringTestSupport, WebHelper}
import ru.org.linux.util.image.{ImageInfo, ImageTestUtil}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode, Uri}

import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.Properties
import javax.imageio.ImageIO

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database-admin.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))
  ))
class UserpicControllerWebTest extends FunSuite with WebHelper with SpringTestSupport:
  @Autowired
  var userDao: UserDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Каталог загрузки приложения — те же config.properties, что читает applicationContext.xml. */
  private def uploadPath: String =
    val properties = new Properties

    for name <- Seq("config.properties.dist", "config.properties") do
      val file = new File("src/main/webapp/WEB-INF", name)
      if file.isFile then
        val in = Files.newInputStream(file.toPath)
        try properties.load(in)
        finally in.close()

    properties.getProperty("upload.path")

  private def rescueJB(): Unit =
    val user = userDao.getUser(userDao.findUserId("JB"))
    springDB.run:
      sql"DELETE FROM user_log WHERE userid=${user.id}".update.apply()
    springDB.localTx {
      userDao.unblock(user)
    }

  private def addPhoto(filename: String, auth: String) =
    val file = new File(filename)
    basicRequest
      .multipartBody(multipart("csrf", "csrf"), multipartFile("file", file))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE -> "csrf")
      .post(MainUrl.addPath("addphoto.jsp"))
      .followRedirects(false)
      .send(backend)

  /** Файл установленной аватарки пользователя; остаётся в каталоге загрузки. */
  private def photoOf(nick: String): File =
    val photo = userDao.getUser(userDao.findUserId(nick)).photo
    assert(photo != null && photo.nonEmpty, s"фотография не установлена: $nick")
    new File(uploadPath, "photos/" + photo)

  private def errorText(response: Response[Either[String, String]]): String =
    Jsoup.parse(response.body.merge, response.request.uri.toString()).select(".error").text

  override def beforeEach(context: BeforeEach): Unit = rescueJB()

  override def afterEach(context: AfterEach): Unit = rescueJB()

  test("Страница загрузки фото"):
    val auth = doLogin("JB", "passwd")
    val response = basicRequest.cookie(AuthCookie, auth).get(MainUrl.addPath("addphoto.jsp")).send(backend)
    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())
    val text = doc.select("ul").text
    assert(text.contains(s"до ${Image.MaxDimension}x${Image.MaxDimension} пикселей"), s"лимит размеров: $text")
    assert(
      text.contains(s"крупнее ${UserService.MaxImageSize}x${UserService.MaxImageSize} пикселей будет уменьшено"),
      s"упоминание уменьшения: $text")
    assert(text.contains(s"не более ${Image.MaxFileSize / 1024 / 1024} МБ"), s"лимит размера файла: $text")
    assertEquals(doc.select("input[type=file]").attr("accept"), "image/jpeg,image/png,image/gif", "accept")

  test("Тест неправильной картинки: XML файл"):
    val auth = doLogin("JB", "passwd")
    val cr = addPhoto("src/test/resources/database.xml", auth)
    assertEquals(cr.code, StatusCode.BadRequest, "status code")
    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())
    assertEquals("Ошибка! Invalid image", doc.select(".error").text, "error message")

  test("Тест неверного CSRF: форма с ошибкой"):
    val auth = doLogin("JB", "passwd")
    val cr = basicRequest
      .multipartBody(
        multipart("csrf", "wrong-csrf-value"),
        multipartFile("file", new File("src/test/resources/database.xml")))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE -> "actual-cookie-token")
      .post(MainUrl.addPath("addphoto.jsp"))
      .followRedirects(false)
      .send(backend)
    assertEquals(cr.code, StatusCode.BadRequest, "status code")
    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())
    assertEquals("Ошибка! сбой добавления, попробуйте еще раз", doc.select(".error").text, "error message")

  test("Тест неправильной картинки: слишком большой файл"):
    val auth = doLogin("JB", "passwd")
    val big = Files.createTempFile("lor-too-big-", ".bin")
    try
      // пустой файл достаточен: размер проверяется до разбора заголовка
      Files.write(big, new Array[Byte](Image.MaxFileSize + 1))
      val cr = addPhoto(big.toString, auth)
      assertEquals(cr.code, StatusCode.BadRequest, "status code")
      val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())
      assertEquals(
        "Ошибка! Сбой загрузки изображения: слишком большой файл",
        doc.select(".error").text,
        "error message")
    finally
      Files.deleteIfExists(big)

  test("Тест неправильной картинки: слишком большие размеры"):
    val auth = doLogin("JB", "passwd")
    val wide = Files.createTempFile("lor-wide-", ".png")
    try
      ImageIO.write(new BufferedImage(Image.MaxDimension + 1, 100, BufferedImage.TYPE_INT_RGB), "png", wide.toFile)
      val cr = addPhoto(wide.toString, auth)
      assertEquals(cr.code, StatusCode.BadRequest, "status code")
      val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())
      assertEquals(
        "Ошибка! Сбой загрузки изображения: недопустимые размеры фотографии",
        doc.select(".error").text,
        "error message")
    finally
      Files.deleteIfExists(wide)

  test("Тест неправильной картинки: слишком маленькие размеры"):
    val auth = doLogin("JB", "passwd")
    val cr = addPhoto("src/main/webapp/img/twitter.png", auth)
    assertEquals(cr.code, StatusCode.BadRequest, "status code")
    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())
    assertEquals(
      "Ошибка! Сбой загрузки изображения: недопустимые размеры фотографии",
      doc.select(".error").text,
      "error message")

  test("Тест неправильной картинки: анимация GIF"):
    val auth = doLogin("JB", "passwd")
    val cr = addPhoto("src/test/resources/images/animated.gif", auth)
    assertEquals(cr.code, StatusCode.BadRequest, "status code")
    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())
    assertEquals("Ошибка! Сбой загрузки изображения: анимация не допустима", doc.select(".error").text, "error message")

  test("Тест валидной картинки"):
    val auth = doLogin("JB", "passwd")
    val cr = addPhoto("src/main/webapp/tango/img/android.png", auth)
    assertEquals(StatusCode.Found, cr.code, "status code")
    val redirect = cr.header(HeaderNames.Location).map(Uri.unsafeParse)
    val url = Uri.unsafeParse("http://127.0.0.1:8080/people/JB/profile")
    assertEquals(Some(url.path), redirect.map(_.path), "redirect path")
    assert(redirect.get.params.get("nocache").isDefined, "nocache param exists")
    assert(redirect.get.params.get("nocache").exists(_.nonEmpty), "nocache has value")

    val photo = photoOf("JB")
    assert(photo.getName.endsWith(".png"), s"формат сохранён: ${photo.getName}")
    val info = new ImageInfo(photo.getAbsolutePath)
    assertEquals((info.getWidth, info.getHeight), (64, 64), "маленькое изображение не увеличивается")
    assertEquals(ImageTestUtil.pngChunkTypes(photo), Seq("IHDR", "IDAT", "IEND"), "метаданные удалены")

  test("Тест большой фотографии: уменьшается и очищается от метаданных"):
    // 4000x3000, 3.5 МБ, с EXIF (модель телефона), XMP и ICC-профилем
    val auth = doLogin("JB", "passwd")
    val cr = addPhoto("src/test/resources/images/exif.jpg", auth)
    assertEquals(cr.code, StatusCode.Found, s"status code: ${errorText(cr)}")

    val photo = photoOf("JB")
    assert(photo.getName.endsWith(".jpg"), s"формат сохранён: ${photo.getName}")
    val info = new ImageInfo(photo.getAbsolutePath)
    assertEquals((info.getWidth, info.getHeight), (300, 225), "уменьшена до 300x300")

    assert(ImageTestUtil.jpegMetadataMarkers(photo).isEmpty, "остались маркеры метаданных")

  test("Тест APNG анимации"):
    val auth = doLogin("JB", "passwd")
    val cr = addPhoto(
      "src/test/resources/images/i_want_to_be_a_hero__apng_animated__by_tamalesyatole-d5ht8eu.png",
      auth)
    assertEquals(cr.code, StatusCode.BadRequest, "status code")
    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())
    assertEquals("Ошибка! Сбой загрузки изображения: анимация не допустима", doc.select(".error").text, "error message")
