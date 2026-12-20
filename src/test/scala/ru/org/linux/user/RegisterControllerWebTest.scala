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

import java.sql.Timestamp
import java.util.Properties

import jakarta.mail.internet.InternetAddress
import munit.FunSuite
import org.jsoup.Jsoup
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode}

import ru.org.linux.auth.SecretTokenService
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.spring.SiteConfig
import ru.org.linux.test.{DemoDb, SpringTestSupport, WebHelper}

/** Активация новой учётной записи: после успешного ввода кода из письма пользователь попадает на приветственную
  * страницу (/help/welcome.md), а не на главную.
  */
@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class RegisterControllerWebTest extends FunSuite with WebHelper with SpringTestSupport:
  private val WelcomePath = "/help/welcome.md"

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Ник пользователя, созданного тестом; удаляется в afterEach. */
  private var createdNick: Option[String] = None

  override def afterEach(context: AfterEach): Unit =
    createdNick.foreach { nick =>
      springDB.run(sql"DELETE FROM users WHERE nick=${nick}".update.apply())
    }

    createdNick = None

  /** Создаёт неактивированную учётную запись так же, как форма регистрации (запись в user_log в тестовом контексте
    * заглушена) и возвращает дату регистрации — она входит в код активации.
    */
  private def registerUser(nick: String, email: String): Timestamp =
    val (_, regdate) = userService.createUser(nick, TestPassword, new InternetAddress(email), "127.0.0.1", None, None)

    createdNick = Some(nick)

    regdate

  /** Код активации из письма регистрации — с тем же секретом, что у приложения под тестом. */
  private def activationCode(nick: String, email: String, regdate: Timestamp): String =
    val properties = new Properties

    properties.setProperty("MainUrl", MainUrl.toString)
    properties.setProperty("Secret", DemoDb.appProperty("Secret"))

    new SecretTokenService(new SiteConfig(properties)).getActivationCode(nick, email, regdate)

  test("successful activation redirects to the welcome page"):
    val nick = s"welcome${System.nanoTime().toString.takeRight(10)}"
    val email = "welcome-test@example.com"

    val response = activate(nick, activationCode(nick, email, registerUser(nick, email)), rememberMe = false)

    assertEquals(response.code, StatusCode.Found, s"status code: ${response.body.merge}")
    assertEquals(response.header(HeaderNames.Location), Some(WelcomePath), "redirect after activation")

    // флажок «Запомнить меня на этом устройстве» снят — cookie сессионная, браузер сотрёт её в конце сеанса
    val setCookie = rememberMeSetCookie(response)
    assert(!setCookie.contains("Max-Age") && !setCookie.contains("Expires"), s"сессионная cookie: $setCookie")

    val auth = response.unsafeCookies.find(_.name == AuthCookie).map(_.value).orNull

    val page = basicRequest.get(MainUrl.addPath("help", "welcome.md")).cookie(AuthCookie, auth).send(backend)

    assertEquals(page.code, StatusCode.Ok, "welcome page status code")
    assert(page.body.merge.contains("Добро пожаловать на Linux.org.ru!"), "welcome page heading")

  test("активация с «Запомнить меня на этом устройстве» выдаёт постоянную cookie на 365 дней"):
    val nick = s"remember${System.nanoTime().toString.takeRight(10)}"
    val email = "remember-test@example.com"

    val response = activate(nick, activationCode(nick, email, registerUser(nick, email)), rememberMe = true)

    assertEquals(response.code, StatusCode.Found, s"status code: ${response.body.merge}")

    val setCookie = rememberMeSetCookie(response)
    assert(setCookie.contains("Max-Age=31536000"), setCookie)

  test("при ошибке капчи форма активации возвращает флажок в том же состоянии"):
    val nick = s"checked${System.nanoTime().toString.takeRight(10)}"
    val email = "checked-test@example.com"

    // без кода капчи проверка отклоняется до запроса к hCaptcha
    val response = activate(
      nick,
      activationCode(nick, email, registerUser(nick, email)),
      rememberMe = true,
      captcha = false)

    assertRememberMeKept(response)

  test("при неверном коде активации форма возвращает флажок в том же состоянии"):
    val nick = s"wrongcode${System.nanoTime().toString.takeRight(10)}"
    val email = "wrongcode-test@example.com"

    registerUser(nick, email)

    val response = activate(nick, "0" * 40, rememberMe = true)

    assertEquals(Jsoup.parse(response.body.merge).select(".error").text(), "Неправильный код активации")
    assertRememberMeKept(response)

  /** Форма показывается снова, и выставленный флажок «Запомнить меня на этом устройстве» остаётся выставленным */
  private def assertRememberMeKept(response: Response[Either[String, String]]): Unit =
    assertEquals(response.code, StatusCode.Ok, "форма показывается снова")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString)
    val checkbox = doc.select("input[type=checkbox][name=rememberMe]")

    assertEquals(checkbox.size, 1)
    assert(checkbox.first.hasAttr("checked"), "выставленный флажок должен остаться выставленным")

  /** POST /activate.jsp — форма активации новой учётной записи; rememberMe — флажок «Запомнить меня на этом
    * устройстве», captcha = false — запрос без кода капчи.
    */
  private def activate(nick: String, code: String, rememberMe: Boolean, captcha: Boolean = true) =
    basicRequest
      .body(
        Map("action" -> "new", "nick" -> nick, "passwd" -> TestPassword, "activation" -> code) ++
          Option.when(captcha)("h-captcha-response" -> "10000000-aaaa-bbbb-cccc-000000000001") ++
          Option.when(rememberMe)("rememberMe" -> "true"))
      .followRedirects(false)
      .post(MainUrl.addPath("activate.jsp"))
      .send(backend)

  /** Заголовок Set-Cookie с remember_me — сырой: атрибуты cookie пишет контейнер */
  private def rememberMeSetCookie(response: Response[?]): String =
    val setCookies = response.headers(HeaderNames.SetCookie)
    val rememberMe = setCookies.filter(_.startsWith(s"$AuthCookie="))

    assertEquals(rememberMe.size, 1, s"ожидается одна Set-Cookie для $AuthCookie, получено: $setCookies")
    rememberMe.head

  test("welcome page opens for an anonymous visitor and links back to the main page"):
    val response = basicRequest.get(MainUrl.addPath("help", "welcome.md")).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assertEquals(doc.select(".msg_body h1").text(), "Добро пожаловать на Linux.org.ru!", "heading")
    assertEquals(doc.select(".msg_body a[href=\"/\"]").text(), "Перейти на главную страницу", "link to the main page")
end RegisterControllerWebTest
