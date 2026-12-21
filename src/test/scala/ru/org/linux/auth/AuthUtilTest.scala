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
package ru.org.linux.auth

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.validation.MapBindingResult

import ru.org.linux.user.User

/** [[AuthUtil.postingUser]]: вход по nick/password из формы комментария, отправленной анонимно. */
class AuthUtilTest extends FunSuite:
  private val Password = "passwd"
  private val WrongPasswordMessage = "задан неверно"

  private val encoder = PasswordEncoderImpl()

  private def makeUser(id: Int, nick: String, password: String, anonymous: Boolean): User =
    User(
      nick = nick,
      id = id,
      canmod = false,
      candel = false,
      anonymous = anonymous,
      corrector = false,
      blocked = false,
      password = password,
      score = 100,
      maxScore = 100,
      photo = null,
      email = null,
      fullName = null,
      unreadEvents = 0,
      frozenUntil = null,
      activated = true
    )

  private val registered = makeUser(7, "registered", encoder.encode(Password), anonymous = false)

  private val anonymousSession =
    NonAuthorizedSession(makeUser(2, "anonymous", password = "", anonymous = true), IpBlockInfo("127.0.0.1"))

  /** Проверка указанных в форме nick/password: полученная сессия, ошибки формы и нужна ли теперь captcha этому нику. */
  private def postingUser(formPassword: Option[String]): (AnySession, Seq[String], Boolean) =
    val loginAttemptCache = LoginAttemptCache()
    val errors = new MapBindingResult(Map.empty.asJava, "add")

    val session = AuthUtil.postingUser(
      session = anonymousSession,
      formUser = Some(registered),
      formPassword = formPassword,
      errors = errors,
      passwordEncoder = encoder,
      request = MockHttpServletRequest("POST", "/add_comment.jsp"),
      loginAttemptCache = loginAttemptCache,
      attempt = LoginAttemptCache.NoAttempt
    )

    val messages = errors.getAllErrors.asScala.map(_.getDefaultMessage).toSeq

    (session, messages, loginAttemptCache.requireCaptchaForUser(registered.nick))

  test("postingUser: верный пароль входит под указанным пользователем"):
    val (session, messages, captchaRequired) = postingUser(Some(Password))

    session match
      case authorized: AuthorizedSession =>
        assertEquals(authorized.user, registered)
      case other =>
        fail(s"ожидалась авторизованная сессия, получено $other")

    assert(messages.isEmpty, messages.toString)
    assert(!captchaRequired)

  test("postingUser: неверный пароль — ошибка формы и учёт неудачи"):
    val (session, messages, captchaRequired) = postingUser(Some("definitely-wrong"))

    assertEquals(session, anonymousSession)
    assert(messages.exists(_.contains(WrongPasswordMessage)), messages.toString)
    assert(captchaRequired)

  test("postingUser: отсутствующий пароль — неверный пароль, а не исключение"):
    val (session, messages, captchaRequired) = postingUser(None)

    assertEquals(session, anonymousSession)
    assert(messages.exists(_.contains(WrongPasswordMessage)), messages.toString)
    assert(captchaRequired)
end AuthUtilTest
