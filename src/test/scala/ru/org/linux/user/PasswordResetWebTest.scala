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

import java.time.Instant

import jakarta.mail.internet.InternetAddress
import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.{SpringTestSupport, WebHelper}

/** Сброс пароля модератора.
  *
  * Модераторский сброс — кнопка «Сбросить пароль» на чужом профиле, usermod.jsp — заменяет пароль случайным, которого
  * никто не узнаёт, и прекращает вход по cookie; для самого себя это ловушка (ResetPasswordController.requireNotSelf):
  * на своём профиле кнопки нет, форма подтверждения и POST отказывают с 403.
  *
  * По email пароль модератора сбрасывается только по запросу вошедшего модератора (LostPasswordController) — защита
  * учётной записи от захвата через почту: обычному пользователю lostpwd.jsp отвечает 403, анониму — 403 с объяснением,
  * как выйти из положения. Успешный запрос отправляет письмо через SMTP, которого в тестах нет, — его проверяет
  * LostPasswordControllerIntegrationTest с подменным EmailService.
  *
  * Модераторов тесты заводят сами и удаляют в afterEach: в демо-данных нет модератора с email, а сбрасывать пароль
  * демо-аккаунту нельзя — при регрессии запрета под ним не войдёт ни один тест, пока базу не пересоберут.
  */
@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class PasswordResetWebTest extends FunSuite with WebHelper with SpringTestSupport:
  private val SelfResetForbidden = "Свой пароль меняется в настройках профиля"

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Пользователи, заведённые тестом; удаляются в afterEach. */
  private var createdUserIds: List[Int] = Nil

  override def afterEach(context: AfterEach): Unit =
    createdUserIds.foreach(id => springDB.run(sql"DELETE FROM users WHERE id = $id".update.apply()))

    createdUserIds = Nil

  /** Активированный модератор (без прав администратора) с email и паролем TestPassword. */
  private def newModerator(): User =
    val nick = s"modreset${System.nanoTime().toString.takeRight(10)}"

    val (id, _) = userService.createUser(
      nick,
      TestPassword,
      new InternetAddress(s"$nick@example.com"),
      "127.0.0.1",
      None,
      None)

    createdUserIds = id :: createdUserIds

    springDB.run:
      sql"UPDATE users SET activated = true, canmod = true WHERE id = $id".update.apply()

    userService.getUser(nick)

  private def fetchPage(auth: String, path: String*): Document =
    val cr = basicRequest.get(MainUrl.addPath(path)).cookie(AuthCookie, auth).send(backend)

    assertEquals(cr.code, StatusCode.Ok, "status code")

    Jsoup.parse(cr.body.merge, cr.request.uri.toString())

  private def resetPasswordLink(nick: String): String = s"""a[href="/people/$nick/profile?reset-password"]"""

  /** GET /people/<nick>/profile?reset-password — форма подтверждения сброса пароля. */
  private def fetchResetPasswordForm(auth: String, nick: String): Response[Either[String, String]] =
    basicRequest
      .get(MainUrl.addPath("people", nick, "profile").addParam("reset-password", ""))
      .cookie(AuthCookie, auth)
      .send(backend)

  /** POST usermod.jsp, action=reset-password. */
  private def postResetPassword(auth: String, userId: Int): Response[Either[String, String]] =
    basicRequest
      .body(Map("action" -> "reset-password", "id" -> userId.toString))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath("usermod.jsp"))
      .send(backend)

  /** POST /lostpwd.jsp с адресом; auth — cookie входа (None — аноним: тогда нужна капча). */
  private def requestPasswordReset(email: String, auth: Option[String]): Response[Either[String, String]] =
    val captcha = Option.when(auth.isEmpty)("h-captcha-response" -> TestCaptcha)

    val request = basicRequest.body(Map("email" -> email) ++ captcha).post(MainUrl.addPath("lostpwd.jsp"))

    auth.fold(request)(value => request.cookie(AuthCookie, value)).send(backend)

  private def resetDate(user: User): Instant =
    springDB.run:
      sql"SELECT lostpwd FROM users WHERE id = ${user.id}"
        .map(rs => rs.timestamp("lostpwd").toInstant)
        .single
        .apply()
        .get

  /** Отказ 403, страница называет причину. */
  private def assertForbidden(response: Response[Either[String, String]], reason: String*): Unit =
    val body = response.body.merge

    assertEquals(response.code, StatusCode.Forbidden, s"body: $body")
    reason.foreach(text => assert(body.contains(text), s"«$text» нет в причине отказа: $body"))

  /** Отказ 403, при этом сброс не был запрошен: дата сброса осталась исходной (epoch), кода не было. */
  private def assertRefused(response: Response[Either[String, String]], moderator: User, reason: String*): Unit =
    assertForbidden(response, reason*)
    assertEquals(resetDate(moderator), Instant.EPOCH, "сброс пароля не должен быть запрошен")

  test("модератор не сбрасывает пароль самому себе"):
    val moderator = newModerator()
    val auth = doLogin(moderator.nick)

    val ownProfile = fetchPage(auth, "people", moderator.nick, "profile")

    assert(
      ownProfile.select(resetPasswordLink(moderator.nick)).isEmpty,
      "кнопки «Сбросить пароль» не должно быть на своём профиле")

    assertForbidden(fetchResetPasswordForm(auth, moderator.nick), SelfResetForbidden)
    assertForbidden(postResetPassword(auth, moderator.id), SelfResetForbidden)

    // пароль не сброшен: вход с прежним паролем по-прежнему проходит (doLogin требует 302 и cookie)
    assert(doLogin(moderator.nick) != null, "вход с прежним паролем")

  test("на чужом профиле кнопка «Сбросить пароль» остаётся"):
    val (moderator, other) = (newModerator(), newModerator())
    val auth = doLogin(moderator.nick)

    assert(
      !fetchPage(auth, "people", other.nick, "profile").select(resetPasswordLink(other.nick)).isEmpty,
      s"кнопка «Сбросить пароль» на странице ${other.nick}")

    val form = fetchResetPasswordForm(auth, other.nick)

    assertEquals(form.code, StatusCode.Ok, s"форма подтверждения: ${form.body.merge}")

    val doc = Jsoup.parse(form.body.merge, form.request.uri.toString())

    assertEquals(
      doc.select("form[action=\"/usermod.jsp\"] input[name=action][value=reset-password]").size,
      1,
      "форма отправляет usermod.jsp с action=reset-password")
    assertEquals(doc.select("form[action=\"/usermod.jsp\"] input[name=id]").attr("value"), other.id.toString)

  test("обычному пользователю пароль модератора по email не сбрасывают"):
    val moderator = newModerator()

    assertRefused(
      requestPasswordReset(moderator.email, Some(doLogin())),
      moderator,
      "этот пароль могут сбросить только модераторы")

  test("анониму объясняют, как сбросить пароль модератора"):
    val moderator = newModerator()

    assertRefused(
      requestPasswordReset(moderator.email, None),
      moderator,
      "Пароль модератора нельзя сбросить без входа на сайт",
      "Попросите другого модератора открыть вашу страницу профиля и нажать «Получить забытый пароль»"
    )
end PasswordResetWebTest
