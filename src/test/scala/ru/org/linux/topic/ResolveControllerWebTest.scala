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

import munit.{FunSuite, Location}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode}

import ru.org.linux.group.Group
import ru.org.linux.test.{DemoDb, WebHelper}

object ResolveControllerWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestTitle = "Resolve Controller Web Test"
  private val Moderator = "maxcom"

/** POST /resolve.jsp: отметка темы решённой и запреты на неё (ResolveChecker). */
class ResolveControllerWebTest extends FunSuite with WebHelper:
  import ResolveControllerWebTest.*

  /** Запрет checker'а показывается страницей ошибки с этим префиксом (Permission.checkOrThrow). */
  private val RestrictionPrefix = "Ограничение: "

  private def postResolve(auth: String, topicId: Int, resolve: String): Response[Either[String, String]] =
    basicRequest
      .body(Map("msgid" -> topicId.toString, "resolve" -> resolve))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath("resolve.jsp"))
      .send(backend)

  /** Тема отмечена решённой; у темы, которую ещё не отмечали, `resolved` NULL, а не false. */
  private def isResolved(topicId: Int): Boolean =
    DemoDb.run:
      sql"SELECT COALESCE(resolved, false) FROM topics WHERE id = $topicId".map(rs => rs.boolean(1)).single.apply().get

  /** Заморозка пользователя тестов по умолчанию (`TestUser`) — как форма профиля модератора: `shift` — срок заморозки
    * либо «Разморозить». `usermod.jsp` принимает id пользователя, а не ник (UserIdPropertyEditor).
    */
  private def setFreeze(moderatorAuth: String, shift: String): Unit =
    val userId = DemoDb.run:
      sql"SELECT id FROM users WHERE nick = $TestUser".map(rs => rs.int("id")).single.apply().get

    val response = basicRequest
      .body(
        Map("action" -> "freeze", "id" -> userId.toString, "reason" -> "ResolveControllerWebTest", "shift" -> shift))
      .cookie(AuthCookie, moderatorAuth)
      .followRedirects(false)
      .post(MainUrl.addPath("usermod.jsp"))
      .send(backend)

    assertEquals(response.code, StatusCode.Found, s"body: ${response.body.merge}")

  /** Выполняет тело, пока `TestUser` заморожен; размораживает в любом случае — замороженный аккаунт не оставит
    * веб-тестам входа по умолчанию (WebHelper.TestUser).
    */
  private def frozenBy(moderatorAuth: String)(body: => Unit): Unit =
    setFreeze(moderatorAuth, "30 минут")

    try body
    finally setFreeze(moderatorAuth, "Разморозить")

  private def assertForbidden(response: Response[Either[String, String]], reason: String)(using Location): Unit =
    assertEquals(response.code, StatusCode.Forbidden, s"body: ${response.body.merge}")
    assert(response.body.merge.contains(s"$RestrictionPrefix$reason"), s"unexpected body: ${response.body.merge}")

  authorized().test("POST resolve.jsp redirects to the topic"): auth =>
    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try
      val response = basicRequest
        .body(Map("msgid" -> topicId.toString, "resolve" -> "yes"))
        .cookie(AuthCookie, auth)
        .followRedirects(false)
        .post(MainUrl.addPath("resolve.jsp"))
        .send(backend)

      assertEquals(response.code, StatusCode.Found)

      val location = response.header(HeaderNames.Location)
      assert(location.isDefined, "redirect location expected")
      assert(location.get.contains(topicId.toString), s"expected redirect to the topic, got: $location")
    finally
      deleteTopic(auth, topicId)

  test("frozen author cannot resolve the topic"):
    val auth = doLogin()
    val moderatorAuth = doLogin(Moderator, TestPassword)
    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try
      frozenBy(moderatorAuth):
        assertForbidden(postResolve(auth, topicId, "yes"), "установлен режим только для чтения")
        assert(!isResolved(topicId), "замороженный автор не должен отмечать тему решённой")

        // меню и контроллер считают права одинаково: кнопки «Отметить как решённую» нет
        assert(!topicPage(auth, topicId).contains("resolve.jsp"), "замороженному автору показывается форма отметки")

      // после разморозки право возвращается
      assertEquals(postResolve(auth, topicId, "yes").code, StatusCode.Found)
      assert(isResolved(topicId), "тема должна быть отмечена решённой")
    finally
      deleteTopic(auth, topicId)

  test("deleted topic cannot be resolved"):
    val auth = doLogin()
    val moderatorAuth = doLogin(Moderator, TestPassword)
    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    // удаляет сам автор: топик, удалённый модератором, сутки занимает дневной лимит топиков автора
    deleteTopic(auth, topicId)

    assertForbidden(postResolve(auth, topicId, "yes"), "нельзя помечать удаленные темы как решенные")
    assertForbidden(postResolve(moderatorAuth, topicId, "yes"), "нельзя помечать удаленные темы как решенные")
    assert(!isResolved(topicId), "удалённая тема не должна отмечаться решённой")

  test("GET resolve.jsp is rejected"):
    val response = basicRequest.followRedirects(false).get(MainUrl.addPath("resolve.jsp")).send(backend)

    assertEquals(response.code, StatusCode.MethodNotAllowed)
end ResolveControllerWebTest
