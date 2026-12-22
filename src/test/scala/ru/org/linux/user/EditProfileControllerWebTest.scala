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

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode, Uri}

import ru.org.linux.markup.MarkupType
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.{SpringTestSupport, WebHelper}

object EditProfileControllerWebTest:
  private val MAXCOM_NAME = "Максим Валянский"
  private val MAXCOM_URL = "http://maxcom.pp.ru/"
  private val MAXCOM_EMAIL = "max.valjanski+test93@gmail.com"
  private val MAXCOM_TOWN = "Москва"
  private val MAXCOM_INFO = "test<b>test</b>"
  private val MAXCOM_PASS = "passwd"
  private val JB_NAME = "Тёма"
  private val JB_URL = "http://darkmachine.org"
  private val JB_EMAIL = "mail@darkmachine.org"
  private val JB_TOWN = "Самара"
  private val JB_INFO = "[i]Эффективный менеджер по распилу гос-бабла[/i]"
  private val JB_PASS = "passwd"

  // Имя и город хранятся в БД в исходном (raw) виде, экранирование при отображении
  private val XSS_NAME = "<img src=x onerror=alert(1)>"
  private val XSS_NAME_ESCAPED = "&lt;img src=x onerror=alert(1)&gt;"
  private val XSS_TOWN = "Город & '<b>town</b>"
  private val XSS_TOWN_ESCAPED = "Город &amp; &#39;&lt;b&gt;town&lt;/b&gt;"

  // ниже порога EditProfileChecker.checkLoadUserpic
  private val LowUserpicScore = 10
  private val LowUserpicScoreReason = "низкий score < 45"
end EditProfileControllerWebTest

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class EditProfileControllerWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import EditProfileControllerWebTest.*

  @Autowired
  var userDao: UserDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  private def rescueMaxcom(): Unit =
    val user = userDao.getUser(userDao.findUserId("maxcom"))
    userService.updateUser(
      user,
      MAXCOM_NAME,
      MAXCOM_URL,
      Some(MAXCOM_EMAIL),
      MAXCOM_TOWN,
      Some(MAXCOM_PASS),
      MAXCOM_INFO,
      MarkupType.Lorcode,
      "127.0.0.1")
    springDB.localTx {
      userDao.acceptNewEmail(user, MAXCOM_EMAIL)
    }

  private def rescueJB(): Unit =
    val user = userDao.getUser(userDao.findUserId("JB"))
    userService.updateUser(
      user,
      JB_NAME,
      JB_URL,
      Some(JB_EMAIL),
      JB_TOWN,
      Some(JB_PASS),
      JB_INFO,
      MarkupType.Lorcode,
      "127.0.0.1")
    springDB.localTx {
      userDao.acceptNewEmail(user, JB_EMAIL)
    }
    springDB.localTx {
      userDao.unblock(user)
    }

  private def setScore(user: User, score: Int): Unit =
    springDB.run:
      sql"UPDATE users SET score=$score WHERE id=${user.id}".update.apply()

  private def fetchPage(auth: String, path: String*): Document =
    val cr = basicRequest.get(MainUrl.addPath(path)).cookie(AuthCookie, auth).send(backend)

    assertEquals(cr.code, StatusCode.Ok, "status code")

    Jsoup.parse(cr.body.merge, cr.request.uri.toString())

  /** Заблокированная кнопка ищется по подписи: на странице их может быть несколько (userpic и блокировка аккаунта).
    */
  private def assertLockedUserpicButton(doc: Document, label: String): Unit =
    val locked = doc.select("a.btn.disabled").asScala.filter(_.text() == label)

    assertEquals(1, locked.size, s"ровно одна заблокированная кнопка «$label»")
    assertEquals(LowUserpicScoreReason, locked.head.attr("title"), "popover reason")
    assertEquals(1, locked.head.select("i.icon-lock").size, "lock icon")
    assertEquals("", locked.head.attr("href"), "locked button has no href")
    assert(doc.select("a[href=/addphoto.jsp], form[action=addphoto.jsp]").isEmpty, "addphoto must not be reachable")

  override def beforeEach(context: BeforeEach): Unit =
    rescueMaxcom()
    rescueJB()

  override def afterEach(context: AfterEach): Unit =
    rescueMaxcom()
    rescueJB()

  test("Вводим те же данные которые и были изначально. После изменений должен быть redirect в профиль"):
    val auth = doLogin("JB", JB_PASS)

    val cr = basicRequest.get(MainUrl.addPath("people", "JB", "edit")).cookie(AuthCookie, auth).send(backend)

    assertEquals(cr.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())

    assertEquals("/people/JB/edit", doc.getElementById("editRegForm").attr("action"), "form action")

    val name = doc.getElementById("name").`val`
    val url = doc.getElementById("url").`val`
    val email = doc.getElementById("email").`val`
    val town = doc.getElementById("town").`val`
    val info = doc.getElementById("info").`val`

    assertEquals(JB_NAME, name, "JB_NAME")
    assertEquals(JB_URL, url, "JB_URL")
    assertEquals(JB_EMAIL, email, "JB_EMAIL")
    assertEquals(JB_TOWN, town, "JB_TOWN")
    assertEquals(JB_INFO, info, "JB_INFO")

    val cr2 = basicRequest
      .body(
        Map(
          ("name", name),
          ("url", url),
          ("email", email),
          ("town", town),
          ("info", info),
          ("infoMarkup", "lorcode"),
          ("oldpass", JB_PASS)))
      .post(MainUrl.addPath("people", "JB", "edit"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .send(backend)

    assertEquals(StatusCode.Found, cr2.code, "redirect status")
    assertEquals(
      Some(MainUrl.resolve(Uri.unsafeParse("people/JB/profile"))),
      cr2.header(HeaderNames.Location).map(Uri.unsafeParse).map(MainUrl.resolve),
      "redirect location"
    )

  test("ChangePassword"):
    val auth = doLogin("maxcom", MAXCOM_PASS)

    val cr = basicRequest.get(MainUrl.addPath("people", "maxcom", "edit")).cookie(AuthCookie, auth).send(backend)

    assertEquals(StatusCode.Ok, cr.code, "status code")

    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())

    val name = doc.getElementById("name").`val`
    val url = doc.getElementById("url").`val`
    val email = doc.getElementById("email").`val`
    val town = doc.getElementById("town").`val`
    val info = doc.getElementById("info").`val`

    assertEquals(MAXCOM_NAME, name, "MAXCOM_NAME")
    assertEquals(MAXCOM_URL, url, "MAXCOM_URL")
    assertEquals(MAXCOM_EMAIL, email, "MAXCOM_EMAIL")
    assertEquals(MAXCOM_TOWN, town, "MAXCOM_TOWN")
    assertEquals(MAXCOM_INFO, info, "MAXCOM_INFO")

    val cr2 = basicRequest
      .body(
        Map(
          ("name", name),
          ("url", url),
          ("email", email),
          ("town", town),
          ("info", info),
          ("infoMarkup", "lorcode"),
          ("oldpass", "passwd"),
          ("password", "newpassword10"),
          ("password2", "newpassword10")
        ))
      .post(MainUrl.addPath("people", "maxcom", "edit"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .send(backend)

    assertEquals(StatusCode.Found, cr2.code, "redirect status")

    val newAuth = getAuthCookie(cr2)
    assert(newAuth != null, "newAuth should not be null")

    val location = Uri.unsafeParse(cr2.header(HeaderNames.Location).get)

    val cr3 = basicRequest.get(MainUrl.resolve(location)).cookie(AuthCookie, newAuth).send(backend)

    assertEquals(StatusCode.Ok, cr3.code, "status code")

    val cr4 = basicRequest
      .body(
        Map(
          ("name", name),
          ("url", url),
          ("email", email),
          ("town", town),
          ("info", info),
          ("infoMarkup", "lorcode"),
          ("oldpass", "newpassword10"),
          ("password", "longpassword1"),
          ("password2", "longpassword1")
        ))
      .post(MainUrl.addPath("people", "maxcom", "edit"))
      .cookie(AuthCookie, newAuth)
      .followRedirects(false)
      .send(backend)

    assertEquals(StatusCode.Found, cr4.code, "redirect status")

    val newAuth2 = getAuthCookie(cr4)

    val location2 = Uri.unsafeParse(cr4.header(HeaderNames.Location).get)

    val cr5 = basicRequest.get(MainUrl.resolve(location2)).cookie(AuthCookie, newAuth2).send(backend)

    assertEquals(StatusCode.Ok, cr5.code, "status code")

  test("Для изменения регистрации нужен ваш пароль"):
    val auth = doLogin("JB", JB_PASS)

    val cr = basicRequest.get(MainUrl.addPath("people", "JB", "edit")).cookie(AuthCookie, auth).send(backend)

    assertEquals(StatusCode.Ok, cr.code, "status code")

    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())

    assertEquals("/people/JB/edit", doc.getElementById("editRegForm").attr("action"), "form action")

    val name = doc.getElementById("name").`val`
    val url = doc.getElementById("url").`val`
    val email = doc.getElementById("email").`val`
    val town = doc.getElementById("town").`val`
    val info = doc.getElementById("info").`val`

    assertEquals(JB_NAME, name, "JB_NAME")
    assertEquals(JB_URL, url, "JB_URL")
    assertEquals(JB_EMAIL, email, "JB_EMAIL")
    assertEquals(JB_TOWN, town, "JB_TOWN")
    assertEquals(JB_INFO, info, "JB_INFO")

    val cr2 = basicRequest
      .body(
        Map(("name", name), ("url", url), ("email", email), ("town", town), ("info", info), ("infoMarkup", "lorcode")))
      .post(MainUrl.addPath("people", "JB", "edit"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .send(backend)

    val doc2 = Jsoup.parse(cr2.body.merge, cr2.request.uri.toString())

    assertEquals(StatusCode.Ok, cr2.code, "status code")

    assertEquals("Для изменения регистрации нужен ваш пароль", doc2.select(".error").text.trim, "error message")
    assertEquals("/people/JB/edit", doc2.getElementById("editRegForm").attr("action"), "form action")

  test("Имя и город хранятся в БД raw, при отображении экранируются ровно один раз"):
    val auth = doLogin("maxcom", MAXCOM_PASS)

    val cr = basicRequest
      .body(
        Map(
          ("name", XSS_NAME),
          ("url", MAXCOM_URL),
          ("email", MAXCOM_EMAIL),
          ("town", XSS_TOWN),
          ("info", MAXCOM_INFO),
          ("infoMarkup", "lorcode"),
          ("oldpass", MAXCOM_PASS)))
      .post(MainUrl.addPath("people", "maxcom", "edit"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .send(backend)

    assertEquals(StatusCode.Found, cr.code, "redirect status")
    assertEquals(
      Some(MainUrl.resolve(Uri.unsafeParse("people/maxcom/profile"))),
      cr.header(HeaderNames.Location).map(Uri.unsafeParse).map(MainUrl.resolve),
      "redirect location"
    )

    val stored = userDao.getUser(userDao.findUserId("maxcom"))

    assertEquals(XSS_NAME, stored.getName, "name stored raw in DB")
    assertEquals(XSS_TOWN, userDao.getUserInfo(stored).town, "town stored raw in DB")

    val whois = basicRequest.get(MainUrl.addPath("people", "maxcom", "profile")).cookie(AuthCookie, auth).send(backend)

    assertEquals(StatusCode.Ok, whois.code, "profile status code")

    val body = whois.body.merge

    assert(!body.contains(XSS_NAME), "raw name must not appear in HTML")
    assert(body.contains(XSS_NAME_ESCAPED), "name should appear escaped once in HTML")
    assert(!body.contains("&amp;lt;img"), "name must not be double-escaped")

    assert(!body.contains(XSS_TOWN), "raw town must not appear in HTML")
    assert(body.contains(XSS_TOWN_ESCAPED), "town should appear escaped once in HTML")
    assert(!body.contains("&amp;amp;"), "town must not be double-escaped")

  test("Слишком длинное имя отклоняется серверной валидацией"):
    val auth = doLogin("maxcom", MAXCOM_PASS)

    val longName = "a" * (RegisterRequestValidator.MaxNameLength + 1)

    val cr = basicRequest
      .body(
        Map(
          ("name", longName),
          ("url", MAXCOM_URL),
          ("email", MAXCOM_EMAIL),
          ("town", MAXCOM_TOWN),
          ("info", MAXCOM_INFO),
          ("infoMarkup", "lorcode"),
          ("oldpass", MAXCOM_PASS)
        ))
      .post(MainUrl.addPath("people", "maxcom", "edit"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .send(backend)

    assertEquals(StatusCode.Ok, cr.code, "form re-rendered on validation error")

    val doc = Jsoup.parse(cr.body.merge, cr.request.uri.toString())

    assertEquals(
      s"Слишком длинное имя (максимум ${RegisterRequestValidator.MaxNameLength} символов)",
      doc.select("label.error[for=name]").text.trim,
      "error message")

    assertEquals(MAXCOM_NAME, userDao.getUser(userDao.findUserId("maxcom")).getName, "name unchanged in DB")

  test("Кнопка загрузки userpic заблокирована и показывает причину при низком score"):
    val jb = userDao.getUser(userDao.findUserId("JB"))
    val originalScore = jb.getScore

    setScore(jb, LowUserpicScore)

    try
      val auth = doLogin("JB", JB_PASS)

      val editPage = fetchPage(auth, "people", "JB", "edit")
      assertLockedUserpicButton(editPage, "Фото")

      val settingsPage = fetchPage(auth, "people", "JB", "settings")
      assertLockedUserpicButton(settingsPage, "Фото")

      val profilePage = fetchPage(auth, "people", "JB", "profile")
      assertLockedUserpicButton(profilePage, "Изменить")
    finally
      setScore(jb, originalScore)
      // getUser перечитывает из БД и обновляет idToUserCache — иначе другие тесты увидят JB с низким score
      userService.getUser("JB")

  test("смена пароля сохраняет сессионный вход: вход без «Запомнить меня на этом устройстве»"):
    assertPasswordChangeKeepsLoginKind(rememberMe = false)

  test("смена пароля сохраняет постоянный вход: вход с «Запомнить меня на этом устройстве»"):
    assertPasswordChangeKeepsLoginKind(rememberMe = true)

  /** Max-Age входящей cookie серверу не виден; вид входа несёт токен — подписанный флаг session
    * (GenerationBasedTokenRememberMeServices).
    */
  private def assertPasswordChangeKeepsLoginKind(rememberMe: Boolean): Unit =
    val response = changePassword(doLogin("maxcom", MAXCOM_PASS, rememberMe), MAXCOM_PASS, "newpassword10")

    assertEquals(StatusCode.Found, response.code, s"redirect status: ${response.body.merge.take(200)}")

    val setCookies = response.headers(HeaderNames.SetCookie)
    val setCookie = setCookies.filter(_.startsWith(s"$AuthCookie="))

    assertEquals(setCookie.size, 1, s"ожидается одна Set-Cookie для $AuthCookie, получено: $setCookies")

    if rememberMe then
      assert(setCookie.head.contains("Max-Age=31536000"), setCookie.head)
    else
      assert(
        !setCookie.head.contains("Max-Age") && !setCookie.head.contains("Expires"),
        s"сессионная cookie должна остаться сессионной: ${setCookie.head}")

    // перевыпущенная cookie подписана новым паролем и авторизует
    val editPage = fetchPage(getAuthCookie(response), "people", "maxcom", "edit")

    assertEquals("/people/maxcom/edit", editPage.getElementById("editRegForm").attr("action"), "форма правки доступна")
  end assertPasswordChangeKeepsLoginKind

  private def changePassword(auth: String, oldPassword: String, newPassword: String): Response[Either[String, String]] =
    basicRequest
      .body(
        Map(
          ("name", MAXCOM_NAME),
          ("url", MAXCOM_URL),
          ("email", MAXCOM_EMAIL),
          ("town", MAXCOM_TOWN),
          ("info", MAXCOM_INFO),
          ("infoMarkup", "lorcode"),
          ("oldpass", oldPassword),
          ("password", newPassword),
          ("password2", newPassword)
        ))
      .post(MainUrl.addPath("people", "maxcom", "edit"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .send(backend)

  private def getAuthCookie(cr: Response[?]): String = cr.unsafeCookies.find(_.name == AuthCookie).map(_.value).orNull
end EditProfileControllerWebTest
