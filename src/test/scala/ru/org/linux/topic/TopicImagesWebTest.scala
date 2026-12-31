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
package ru.org.linux.topic

import java.io.{ByteArrayInputStream, File}
import java.nio.file.Files
import java.sql.Timestamp
import javax.imageio.ImageIO

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{Part, StatusCode, Uri}

import ru.org.linux.gallery.Image
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.section.Section
import ru.org.linux.test.{SpringTestSupport, WebHelper}
import ru.org.linux.user.SimpleIntegrationTestConfiguration

/** Изображения топика: слоты загрузки в add.jsp и edit.jsp, удаление отмеченных изображений через форму правки и ссылки
  * на оригиналы, которыми открывается окно на весь экран.
  */
object TopicImagesWebTest:
  private val TestTitle = "TopicImagesWebTest галерея"
  private val TestMsg = "текст галерейного топика для TopicImagesWebTest"
  private val ImageLimit = 4
  private val PostScoreNoComments = 10001 // запрещает новые комментарии; правка контента такого топика закрыта

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class TopicImagesWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import TopicImagesWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private val image = new File(GalleryImage)

  private def part(name: String, value: String): Part[BasicBodyPart] = multipart(name, value)

  private def filePart(name: String): Part[BasicBodyPart] = multipartFile(name, image)

  /** Пустая файловая часть (filename="", без содержимого) — так браузер отправляет каждый незаполненный input файла, а
    * значит таких частей в запросе больше, чем выбранных файлов.
    */
  private def emptyFilePart(name: String): Part[BasicBodyPart] = multipart(name, "").fileName("")

  private def postAdd(auth: String, parts: Part[BasicBodyPart]*): Response[Either[String, String]] =
    basicRequest
      .multipartBody(
        Seq[Part[BasicBodyPart]](
          part("section", Section.Gallery.toString),
          part("group", GalleryGroup.toString),
          part("title", TestTitle),
          part("msg", TestMsg)) ++ parts)
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath("add.jsp"))
      .send(backend)

  private def postEdit(auth: String, topicId: Int, parts: Part[BasicBodyPart]*): Response[Either[String, String]] =
    basicRequest
      .multipartBody(Seq[Part[BasicBodyPart]](part("msgid", topicId.toString), part("title", TestTitle)) ++ parts)
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath("edit.jsp"))
      .send(backend)

  private def form(response: Response[Either[String, String]]): Document =
    assertEquals(response.code, StatusCode.Ok, s"форма должна вернуться, body: ${response.body.merge}")
    Jsoup.parse(response.body.merge, MainUrl.toString)

  private def activeImageIds(topicId: Int): List[Int] =
    springDB.run:
      sql"SELECT id FROM images WHERE topic = $topicId AND NOT deleted ORDER BY id".map(rs => rs.int(1)).list.apply()

  private def isDeleted(imageId: Int): Boolean =
    springDB.run:
      sql"SELECT deleted FROM images WHERE id = $imageId".map(rs => rs.boolean(1)).single.apply().get

  /** Наборы id изображений до правки (`edit_info.oldaddimages`). */
  private def oldImageSets(topicId: Int): List[String] =
    springDB.run:
      sql"SELECT oldaddimages::text FROM edit_info WHERE msgid = $topicId ORDER BY id DESC"
        .map(rs => rs.string(1))
        .list
        .apply()

  private def lastmod(topicId: Int): Timestamp =
    springDB.run:
      sql"SELECT lastmod FROM topics WHERE id = $topicId".map(rs => rs.timestamp(1)).single.apply().get

  private def groupUrlName(topicId: Int): String =
    springDB.run:
      sql"SELECT g.urlname FROM groups g JOIN topics t ON t.groupid = g.id WHERE t.id = $topicId"
        .map(rs => rs.string(1))
        .single
        .apply()
        .get

  private def getPage(auth: String, path: Uri): Document =
    val response = basicRequest.get(path).cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Ok, s"GET $path: body: ${response.body.merge}")
    Jsoup.parse(response.body.merge, MainUrl.toString)

  private def createdTopicId(page: Document): Int =
    page
      .select("a[href]")
      .asScala
      .find(_.text().contains("Перейти к сообщению"))
      .map(_.attr("href").split("/").last.toInt)
      .getOrElse(fail("ссылка на созданный топик не найдена"))

  private def fileInputs(page: Document): List[String] =
    page.select("input[type=file]").asScala.map(_.attr("name")).toList

  for extension <- Seq("webp", "avif") do
    authorized().test(s"$extension: оригинал доступен до и после сохранения, уменьшенные копии остаются JPEG"): auth =>
      checkGalleryUpload(auth, extension)

  authorized().test("HEIC с расширением .avif отклоняется при предпросмотре"): auth =>
    val upload = multipartFile("images[0]", new File("src/test/resources/images/square.heic")).fileName("shot.avif")
    val preview = form(postAdd(auth, part("preview", "preview"), upload))
    assert(preview.select(".error").text().contains("Некорректное изображение"))
    assertEquals(preview.select("""input[name="uploadedImages[0]"]""").attr("value"), "")

  /** Проверяет загрузку с предпросмотром, сохранение оригинала и все размеры JPEG-превью. */
  private def checkGalleryUpload(auth: String, extension: String): Unit =
    val screenshot = new File(s"src/test/resources/images/screenshot.$extension")
    val mimeType = s"image/$extension"

    def checkOriginal(url: Uri): Unit =
      val response = basicRequest.get(url).cookie(AuthCookie, auth).response(asByteArrayAlways).send(backend)
      assertEquals(response.code, StatusCode.Ok)
      assertEquals(response.contentType, Some(mimeType))
      assert(response.body.sameElements(Files.readAllBytes(screenshot.toPath)))

    // Формат определяет содержимое файла, даже если расширение неверное.
    val upload = multipartFile("images[0]", screenshot).fileName("shot.jpg")
    val preview = form(postAdd(auth, part("preview", "preview"), upload))
    assert(preview.select(".error").isEmpty, preview.select(".error").text())
    val accept = preview.select("input[type=file]").attr("accept").split(",").toSet
    assert(accept.contains(mimeType) && accept.contains(s".$extension"))
    val uploaded = preview.select("""input[name="uploadedImages[0]"]""").attr("value")
    assert(uploaded.endsWith(s".$extension"), uploaded)
    val previewUrl = uri"${MainUrl}gallery/preview/$uploaded"
    checkOriginal(previewUrl)
    assertEquals(basicRequest.get(previewUrl).send(backend).code, StatusCode.Forbidden)

    val topicId = createdTopicId(form(postAdd(auth, part("uploadedImages[0]", uploaded))))
    try
      val id = activeImageIds(topicId).head
      val original = uri"${MainUrl}images/$id/original.$extension"
      val topic = Jsoup.parse(topicPage(auth, topicId), MainUrl.toString)
      assertEquals(originalLinks(topic), List(original.toString))
      val edit = getPage(auth, uri"${MainUrl}edit.jsp?msgid=$topicId")
      assertEquals(edit.select(".edit-image-slots").attr("data-accept").split(",").toSet, accept)
      assert(!edit.select(s"a[href$$='/images/$id/original.$extension']").isEmpty)
      checkOriginal(original)

      for width <- Image.Sizes do
        val scaled = basicRequest
          .get(uri"${MainUrl}images/$id/${width}px.jpg")
          .cookie(AuthCookie, auth)
          .response(asByteArrayAlways)
          .send(backend)
        assertEquals(scaled.code, StatusCode.Ok)
        assertEquals(scaled.contentType, Some("image/jpeg"))
        assertEquals(ImageIO.read(new ByteArrayInputStream(scaled.body)).getWidth, width)
    finally
      deleteTopic(auth, topicId)
    end try
  end checkGalleryUpload

  authorized().test("edit.jsp: у каждого сохранённого изображения чекбокс «удалить», ссылки delete_image нет"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image, image)

    try
      val page = getPage(auth, uri"${MainUrl}edit.jsp?msgid=$topicId")
      val ids = activeImageIds(topicId)

      val checkboxes = page.select("input[name=deleteImages]").asScala

      assertEquals(checkboxes.map(_.attr("value")).toSet, ids.map(_.toString).toSet)
      assert(checkboxes.forall(_.attr("type") == "checkbox"), "чекбоксы должны быть типа checkbox")
      assert(checkboxes.forall(!_.hasAttr("checked")), "изначально ничего не отмечено")
      assert(page.select("a[href*=delete_image]").asScala.isEmpty, "ссылки на отдельное удаление быть не должно")

      // лимит 4 минус 2 изображения: свободные слоты, input файла — с индексом слота
      assertEquals(fileInputs(page), List("images[0]", "images[1]"))
      assertEquals(
        page.select("input[name^=uploadedImages]").asScala.map(_.attr("name")).toList,
        List("uploadedImages[0]", "uploadedImages[1]"))
    finally
      deleteTopic(auth, topicId)

  authorized().test("edit.jsp: отмеченное изображение удаляется вместе с правкой, история запоминает набор до неё"):
    auth =>
      val topicId = createGalleryTopic(auth, TestTitle, image, image)

      try
        val first :: second :: Nil = activeImageIds(topicId): @unchecked

        springDB.run(sql"UPDATE topics SET lastmod = '2001-01-01' WHERE id = $topicId".update.apply())

        val response = postEdit(auth, topicId, part("deleteImages", first.toString))

        assertEquals(response.code, StatusCode.Found, s"body: ${response.body.merge}")

        assert(isDeleted(first), "отмеченное изображение удалено")
        assert(!isDeleted(second), "неотмеченное изображение осталось")
        assertEquals(oldImageSets(topicId), List(s"{$first,$second}"))
        assert(lastmod(topicId).after(Timestamp.valueOf("2001-01-01 00:00:00")), "правка обновляет lastmod")

        val group = groupUrlName(topicId)

        val topicPage = getPage(auth, uri"${MainUrl}gallery/$group/$topicId").html()
        assert(!topicPage.contains(s"images/$first/"), "удалённое изображение не показывается в топике")
        assert(topicPage.contains(s"images/$second/"), "оставшееся изображение показывается в топике")

        val historyPage = getPage(auth, uri"${MainUrl}gallery/$group/$topicId/history").html()
        assert(historyPage.contains("Удалены изображения"), "история правок показывает удаление")
        assert(historyPage.contains(s"images/$first/"), "история правок показывает удалённое изображение")
      finally
        deleteTopic(auth, topicId)
      end try

  authorized().test("edit.jsp: предпросмотр без отмеченного изображения сохраняет отметку и освобождает слот"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image, image, image)

    try
      val gone :: remaining :: _ = activeImageIds(topicId): @unchecked

      val page = form(postEdit(auth, topicId, part("preview", "preview"), part("deleteImages", gone.toString)))

      assert(page.select(".error").asScala.isEmpty, page.select(".error").text())

      val preview = page.select("div.messages").html()
      assert(!preview.contains(s"images/$gone/"), "предпросмотр без отмеченного изображения")
      assert(preview.contains(s"images/$remaining/"), "предпросмотр с оставшимися изображениями")

      assert(
        page.select(s"input[name=deleteImages][value=$gone]").hasAttr("checked"),
        "отметка должна сохраниться в форме")
      assertEquals(page.select(".edit-image").size, 3)

      // лимит 4 минус 2 оставшихся
      assertEquals(fileInputs(page), List("images[0]", "images[1]"))

      assert(!isDeleted(gone), "предпросмотр ничего не удаляет")
    finally
      deleteTopic(auth, topicId)
    end try

  authorized().test("edit.jsp: отмеченные изображения можно удалить сразу несколько"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image, image, image, image)

    try
      val first :: second :: rest = activeImageIds(topicId): @unchecked

      val response = postEdit(
        auth,
        topicId,
        part("deleteImages", first.toString),
        part("deleteImages", second.toString))

      assertEquals(response.code, StatusCode.Found, s"body: ${response.body.merge}")

      assert(isDeleted(first), "первое изображение удалено")
      assert(isDeleted(second), "второе изображение удалено")
      assertEquals(activeImageIds(topicId), rest)
      assertEquals(oldImageSets(topicId), List(s"{$first,$second${rest.map(id => s",$id").mkString}}"))
    finally
      deleteTopic(auth, topicId)

  authorized().test("edit.jsp: единственное изображение галереи без замены не удаляется"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image)

    try
      val only = activeImageIds(topicId).head

      val page = form(postEdit(auth, topicId, part("deleteImages", only.toString)))

      assert(
        page.select(".error").text().contains("Для этого раздела требуется как минимум одно изображение"),
        page.select(".error").text())
      assert(!isDeleted(only), "изображение должно остаться")
      assert(page.select(s"input[name=deleteImages][value=$only]").hasAttr("checked"), "отметка сохранена в форме")
    finally
      deleteTopic(auth, topicId)

  authorized().test("edit.jsp: единственное изображение галереи заменяется загрузкой в той же правке"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image)

    try
      val old = activeImageIds(topicId).head

      val response = postEdit(auth, topicId, part("deleteImages", old.toString), filePart("images[0]"))

      assertEquals(response.code, StatusCode.Found, s"body: ${response.body.merge}")

      assert(isDeleted(old), "заменённое изображение удалено")
      assertEquals(activeImageIds(topicId).length, 1)
      assertEquals(oldImageSets(topicId), List(s"{$old}"))
    finally
      deleteTopic(auth, topicId)

  authorized().test("edit.jsp: слот, добавленный скриптом при отметке, принимает замену за одну правку"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image, image, image, image)

    try
      // все места заняты: свободных слотов в форме нет, add-form.js добавляет пару uploadedImages[0] + images[0]
      assertEquals(fileInputs(getPage(auth, uri"${MainUrl}edit.jsp?msgid=$topicId")), List.empty)

      val first :: rest = activeImageIds(topicId): @unchecked

      val response = postEdit(
        auth,
        topicId,
        part("deleteImages", first.toString),
        part("uploadedImages[0]", ""),
        filePart("images[0]"))

      assertEquals(response.code, StatusCode.Found, s"body: ${response.body.merge}")

      assert(isDeleted(first), "отмеченное изображение удалено")
      assertEquals(activeImageIds(topicId).length, ImageLimit)
      rest.foreach(id => assert(!isDeleted(id), s"изображение $id должно остаться"))
    finally
      deleteTopic(auth, topicId)
    end try

  authorized().test("edit.jsp: id чужого изображения игнорируется"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image)
    val otherTopicId = createGalleryTopic(auth, TestTitle, image)

    try
      val foreign = activeImageIds(otherTopicId).head

      val page = form(postEdit(auth, topicId, part("deleteImages", foreign.toString)))

      assert(page.select(".error").text().contains("Нет изменений"), page.select(".error").text())
      assert(!isDeleted(foreign), "чужое изображение не удалено")
      assert(oldImageSets(topicId).isEmpty, "правки не было")
    finally
      deleteTopic(auth, topicId)
      deleteTopic(auth, otherTopicId)

  authorized().test("edit.jsp: редактор с правом правки только тегов не может удалить изображение"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image, image)

    try
      val moderator = doLogin("maxcom", "passwd")

      val setPostscore = basicRequest
        .body(Map("msgid" -> topicId.toString, "postscore" -> PostScoreNoComments.toString))
        .cookie(AuthCookie, moderator)
        .post(MainUrl.addPath("setpostscore.jsp"))
        .send(backend)
      assertEquals(setPostscore.code, StatusCode.Ok, s"body: ${setPostscore.body.merge}")

      val first :: second :: Nil = activeImageIds(topicId): @unchecked

      val response = postEdit(auth, topicId, part("deleteImages", first.toString))

      assertEquals(response.code, StatusCode.Forbidden, s"body: ${response.body.merge}")
      assert(
        response.body.merge.contains("нельзя править это сообщение, только теги"),
        s"expected tags-only rejection, got: ${response.body.merge}")

      assert(!isDeleted(first), "первое изображение на месте")
      assert(!isDeleted(second), "второе изображение на месте")
      assert(oldImageSets(topicId).isEmpty, "правки не было")
    finally
      deleteTopic(auth, topicId)
    end try

  authorized().test("edit.jsp: вторая картинка, добавленная после предпросмотра, не затирает первую"): auth =>
    val topicId = createGalleryTopic(auth, TestTitle, image)

    try
      val preview = form(
        postEdit(
          auth,
          topicId,
          part("preview", "preview"),
          filePart("images[0]"),
          emptyFilePart("images[1]"),
          emptyFilePart("images[2]")))

      assert(preview.select(".error").asScala.isEmpty, preview.select(".error").text())

      val uploaded = preview.select("""input[name="uploadedImages[0]"]""").attr("value")

      assert(uploaded.nonEmpty, "имя загруженного превью должно сохраниться в форме")
      assertEquals(fileInputs(preview), List("images[1]", "images[2]"))

      val save = postEdit(
        auth,
        topicId,
        part("uploadedImages[0]", uploaded),
        filePart("images[1]"),
        emptyFilePart("images[2]"))

      assertEquals(save.code, StatusCode.Found, s"body: ${save.body.merge}")
      assertEquals(activeImageIds(topicId).length, 3, "исходное и оба новых изображения сохранены")
    finally
      deleteTopic(auth, topicId)
    end try

  authorized().test("add.jsp: вторая картинка после предпросмотра не затирает первую"): auth =>
    val preview = form(
      postAdd(
        auth,
        part("preview", "preview"),
        filePart("images[0]"),
        emptyFilePart("images[1]"),
        emptyFilePart("images[2]"),
        emptyFilePart("images[3]")))

    assert(preview.select(".error").asScala.isEmpty, preview.select(".error").text())

    val uploaded = preview.select("""input[name="uploadedImages[0]"]""").attr("value")

    assert(uploaded.nonEmpty, "имя загруженного превью должно сохраниться в форме")
    assertEquals(fileInputs(preview), List("images[1]", "images[2]", "images[3]"))

    val save = postAdd(
      auth,
      part("uploadedImages[0]", uploaded),
      filePart("images[1]"),
      emptyFilePart("images[2]"),
      emptyFilePart("images[3]"))

    assertEquals(save.code, StatusCode.Ok, s"body: ${save.body.merge}")

    val page = Jsoup.parse(save.body.merge, MainUrl.toString)

    assert(page.select(".error").asScala.isEmpty, page.select(".error").text())

    val topicId = createdTopicId(page)

    try assertEquals(activeImageIds(topicId).length, 2, "оба изображения сохранены")
    finally deleteTopic(auth, topicId)

  authorized().test("delete_image: отдельный механизм удаления убран, запрос получает 404"): auth =>
    val response = basicRequest.get(uri"${MainUrl}delete_image?id=1").cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.NotFound)

  authorized().test(
    "топик: картинки слайдера и одиночная картинка — ссылки a.image-full на оригинал для окна на весь экран"): auth =>
    val sliderTopic = createGalleryTopic(auth, TestTitle, image, image)
    val singleTopic = createGalleryTopic(auth, TestTitle, image)

    try
      val slider = Jsoup.parse(topicPage(auth, sliderTopic), MainUrl.toString)
      val sliderImages = activeImageIds(sliderTopic)

      assertEquals(sliderImages.length, 2)
      assertEquals(originalLinks(slider), sliderImages.map(originalUrl))
      assert(slider.select(".slider-indicators a.image-full").isEmpty, "точки слайдера — не ссылки на оригинал")

      val single = Jsoup.parse(topicPage(auth, singleTopic), MainUrl.toString)
      val singleImages = activeImageIds(singleTopic)

      assertEquals(singleImages.length, 1)
      assertEquals(originalLinks(single), singleImages.map(originalUrl))
      assertEquals(single.select("article.msg a.image-full").attr("itemprop"), "contentURL")
      assertEquals(single.select("a.image-full img.medium-image").size, 1, "ссылка обёрнута вокруг картинки топика")
    finally
      deleteTopic(auth, sliderTopic)
      deleteTopic(auth, singleTopic)
    end try

  /** Ссылки a.image-full топика: адрес оригинала, внутри — картинка с srcset и alt, на самой ссылке — размеры оригинала
    * в пикселях; всё это копирует окно на весь экран.
    */
  private def originalLinks(page: Document): List[String] =
    page
      .select("article.msg a.image-full")
      .asScala
      .toList
      .map: link =>
        val image = link.selectFirst("img")

        assert(image != null, "внутри ссылки на оригинал должна быть картинка")
        assert(image.attr("srcset").nonEmpty, "у картинки должен быть srcset")
        assertEquals(image.attr("alt"), TestTitle)

        val width = link.attr("data-original-width").toIntOption
        val height = link.attr("data-original-height").toIntOption

        assert(
          width.exists(_ > 0) && height.exists(_ > 0),
          s"размеры оригинала: ${width.getOrElse("?")}×${height.getOrElse("?")}")

        link.attr("abs:href")

  private def originalUrl(imageId: Int): String = s"${MainUrl}images/$imageId/original.png"
end TopicImagesWebTest
