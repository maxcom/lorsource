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
package ru.org.linux.test

import munit.{BaseFunSuite, FunFixtures}
import org.jsoup.Jsoup
import ru.org.linux.csrf.{CSRFProtectionService, RequestOriginPolicy}
import ru.org.linux.scalikejdbc.Transaction
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.Section
import ru.org.linux.util.LorURI
import scalikejdbc.*
import sttp.capabilities.Effect
import sttp.client4.*
import sttp.client4.httpclient.HttpClientSyncBackend
import sttp.model.{HeaderNames, StatusCode, Uri}
import sttp.shared.Identity

import java.io.File
import scala.jdk.CollectionConverters.*
import sttp.client4.BasicBodyPart
import sttp.model.Part

trait WebHelper extends FunFixtures { self: BaseFunSuite =>
  val AuthCookie = "remember_me"

  /** MainUrl приложения: DemoDb.appProperty читает те же config.properties.dist и config.properties, что и webapp под
    * тестовым Jetty. В worktree порт в них свой (doc/worktrees.md).
    */
  private val mainUrl: String =
    Option(DemoDb.appProperty("MainUrl")).getOrElse(throw new AssertionError("MainUrl is not set in config.properties.dist"))

  /** Адрес тестового Jetty. */
  val MainUrl: Uri = Uri.unsafeParse(mainUrl)

  // Maven передаёт в JVM тестов свойства из командной строки, в том числе lor.http.port из .mvn/maven.config — порт,
  // на котором слушает Jetty. Расхождение с MainUrl означало бы, что тесты ходят не туда: говорим об этом сразу, а не
  // отказом соединения в каждом веб-тесте
  private def checkJettyPort(jettyPort: String): Unit =
    val defaultPort = if MainUrl.scheme.contains("https") then 443 else 80

    require(
      jettyPort.toIntOption.contains(MainUrl.port.getOrElse(defaultPort)),
      s"lor.http.port=$jettyPort не совпадает с портом MainUrl=$MainUrl: в worktree разошлись .mvn/maven.config " +
        "и config.properties (doc/worktrees.md)"
    )

  Option(System.getProperty("lor.http.port")).foreach(checkJettyPort)

  /** Ник для входа по умолчанию — обычный пользователь, найденный в тестовой базе (DemoDb.PlainUser): фиксированный
    * ник из demo.db может оказаться заблокированным в новом срезе, и вход по нему не авторизует сессию.
    */
  def TestUser: String = DemoDb.PlainUser
  val TestPassword = "passwd"

  val GalleryGroup = 19393 // раздел «Галерея» (imagepost: формы add.jsp и edit.jsp — multipart)
  val GalleryImage = "src/test/resources/images/i_want_to_be_a_hero__apng_animated__by_tamalesyatole-d5ht8eu.png"

  /** Бэкенд, который не подменяет заголовки, — для тестов проверки источника запроса, которым нужен запрос не из
    * браузера.
    */
  val rawBackend: SyncBackend = HttpClientSyncBackend()

  /** Источник сайта в том виде, в каком браузер ставит его в Origin: источник MainUrl, совпадает с источником SecureUrl */
  val SiteOrigin: String = RequestOriginPolicy.origin(LorURI.parse(mainUrl))

  /** Как браузер: запрос небезопасным методом уходит с Origin сайта. Проверка источника запроса (RequestOriginFilter,
    * CheckRequestOrigin включён по умолчанию) иначе отвергает его — как и любой клиент без этого заголовка. Origin или
    * Sec-Fetch-Site, заданные тестом, не заменяются.
    */
  val backend: SyncBackend = new SyncBackend:
    override def send[T](request: GenericRequest[T, Any & Effect[Identity]]): Identity[Response[T]] =
      val carriesOrigin =
        RequestOriginPolicy.SafeMethods.contains(request.method.method) ||
          request.header(RequestOriginPolicy.OriginHeader).isDefined ||
          request.header(RequestOriginPolicy.SecFetchSiteHeader).isDefined

      if carriesOrigin then
        rawBackend.send(request)
      else
        rawBackend.send(request.header(RequestOriginPolicy.OriginHeader, SiteOrigin))

    override def close(): Unit = rawBackend.close()

  /** POST /login_process — как форма входа. Ответ — 302 и cookie remember_me: в springapp-security.xml включён
    * alwaysRemember.
    */
  def loginRequest(user: String, password: String) =
    basicRequest
      .body(Map("nick" -> user, "passwd" -> password, "csrf" -> "csrf", "h-captcha-response" -> "10000000-aaaa-bbbb-cccc-000000000001"))
      .cookie(CSRFProtectionService.CSRF_COOKIE -> "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("login_process"))

  def doLogin(user: String = TestUser, password: String = TestPassword): String = {
    val response = loginRequest(user, password).send(backend)

    assertEquals(response.code, StatusCode.Found)

    response.unsafeCookies.find(_.name == AuthCookie).map(_.value).orNull
  }

  def createTopic(auth: String, groupId: Int, title: String): Either[String, Int] = {
    val response = basicRequest
      .body(Map(
        "section" -> Section.Forum.toString,
        "group" -> groupId.toString,
        "csrf" -> "csrf",
        "title" -> title))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("add.jsp"))
      .send(backend)

    if (response.code == StatusCode.SeeOther && response.header(HeaderNames.Location).isDefined) {
      val parsed = Uri.parse(response.header(HeaderNames.Location).get)

      parsed.map(u => u.pathSegments.segments.last.v.toInt)
    } else {
      val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

      Left(doc.select(".error").text())
    }
  }

  /** Создаёт галерейный топик с изображениями и возвращает его id; один и тот же файл можно передать
    * несколько раз.
    */
  def createGalleryTopic(auth: String, title: String, images: File*): Int = {
    val response = basicRequest
      .multipartBody(Seq[Part[BasicBodyPart]](
          multipart("section", Section.Gallery.toString),
          multipart("group", GalleryGroup.toString),
          multipart("title", title),
          multipart("msg", "текст галерейного топика"),
          multipart("csrf", "csrf")) ++ images.map(multipartFile("images", _)))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE -> "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("add.jsp"))
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, s"не удалось создать галерейный топик: ${response.body.merge}")

    val doc = Jsoup.parse(response.body.merge, MainUrl.toString)

    assert(doc.select(".error").asScala.isEmpty, s"ошибки создания галерейного топика: ${doc.select(".error").text()}")

    doc.select("a[href]").asScala
      .find(_.text().contains("Перейти к сообщению"))
      .map(_.attr("href").split("/").last.toInt)
      .getOrElse(fail("ссылка на созданный топик не найдена"))
  }

  /** Сохраняет черновик топика в форуме и возвращает его id */
  def createDraft(auth: String, groupId: Int, title: String, text: String): Either[String, Int] = {
    val response = basicRequest
      .body(Map(
        "section" -> Section.Forum.toString,
        "group" -> groupId.toString,
        "csrf" -> "csrf",
        "title" -> title,
        "msg" -> text,
        "draft" -> "Сохранить в черновики"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE -> "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("add.jsp"))
      .send(backend)

    if ((response.code == StatusCode.SeeOther || response.code == StatusCode.Found) &&
        response.header(HeaderNames.Location).isDefined) {
      Uri.parse(response.header(HeaderNames.Location).get).map(u => u.pathSegments.segments.last.v.toInt)
    } else {
      val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

      Left(doc.select(".error").text())
    }
  }

  /** Страница топика любого раздела. view-message.jsp перенаправляет на канонический адрес топика; редирект
    * проходится вручную, иначе теряется cookie авторизации.
    */
  def topicPage(auth: String, topicId: Int): String = {
    val redirect = basicRequest
      .get(uri"${MainUrl}view-message.jsp?msgid=$topicId")
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .send(backend)

    assertEquals(redirect.code, StatusCode.Found, "redirect status code")

    val location = redirect.header(HeaderNames.Location).getOrElse(fail("Location header missing"))
    val topicUri = Uri.parse(MainUrl.toString.stripSuffix("/") + location).fold(e => fail(e), identity)

    val response = basicRequest.get(topicUri).cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    response.body.merge
  }

  def deleteComment(auth: String, commentId: Int, reason: String = "test cleanup"): Unit = {
    val response = basicRequest
      .body(Map(
        "msgid" -> commentId.toString,
        "reason" -> reason,
        "bonus" -> "0",
        "delete_replys" -> "false",
        "csrf" -> "csrf"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("delete_comment.jsp"))
      .send(backend)

    assert(response.code == StatusCode.Ok, s"Delete comment $commentId failed: ${response.code}")
  }

  def deleteTopic(auth: String, topicId: Int, reason: String = "test cleanup"): Unit = {
    val response = basicRequest
      .body(Map(
        "msgid" -> topicId.toString,
        "reason" -> reason,
        "bonus" -> "0",
        "csrf" -> "csrf"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("delete.jsp"))
      .send(backend)

    assert(response.code == StatusCode.Ok, s"Delete topic $topicId failed: ${response.code}")
  }

  /** Добавляет комментарий в топик и возвращает его id; 0 — если сервер не перенаправил на новый комментарий */
  def postComment(auth: String, groupId: Int, topicId: Int, text: String): Int = {
    val response = basicRequest
      .body(Map(
        "section" -> Section.Forum.toString,
        "group" -> groupId.toString,
        "topic" -> topicId.toString,
        "msg" -> text,
        "csrf" -> "csrf"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("add_comment.jsp"))
      .send(backend)

    assert(response.code == StatusCode.Ok || response.code == StatusCode.SeeOther, "post should succeed")

    val doc = Jsoup.parse(response.body.merge, MainUrl.toString())

    assert(doc.select(".error").text().isEmpty, "no errors in post")

    response
      .header(HeaderNames.Location)
      .map(Uri.parse)
      .flatMap(_.toOption)
      .flatMap(_.params.get("cid"))
      .map(_.toInt)
      .getOrElse(0)
  }

  /** Переводит запись об удалении топика на его автора: топик, удалённый модератором, сутки считается в дневном
    * лимите топиков автора (TopicDao.countRecentTopics), а хватит пяти таких — и createTopic перестанет работать
    * во всех тестах. Если топик не удаляли, записи нет, и запрос ничего не меняет.
    *
    * Вызывать внутри транзакции: `springDB.localTx(markDeletedByAuthor(topicId))`.
    */
  def markDeletedByAuthor(topicId: Int)(using Transaction): Unit =
    sql"""UPDATE del_info SET delby = (SELECT userid FROM topics WHERE id = $topicId)
          WHERE msgid = $topicId""".update.apply()

  def authorized(user: String = TestUser, password: String = TestPassword): FunFixture[String] = FunFixture[String](
    setup = { _ => doLogin(user, password) },
    teardown = { _ => },
  )
}