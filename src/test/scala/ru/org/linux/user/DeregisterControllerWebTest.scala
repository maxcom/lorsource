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
import java.time.Instant

import munit.{FunSuite, Location}
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.{DemoDb, SpringTestSupport, WebHelper}

/** Самостоятельная блокировка аккаунта: кнопка в меню профиля (рисуется всегда, недоступная — с замочком и причиной) и
  * страница /deregister.jsp (DeregisterChecker).
  */
@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class DeregisterControllerWebTest extends FunSuite with WebHelper with SpringTestSupport:
  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private def fetchPage(auth: String, path: String*): Document =
    val cr = basicRequest.get(MainUrl.addPath(path)).cookie(AuthCookie, auth).send(backend)

    assertEquals(cr.code, StatusCode.Ok, "status code")

    Jsoup.parse(cr.body.merge, cr.request.uri.toString())

  private def assertLockedDeregisterButton(doc: Document, reason: String)(using Location): Unit =
    val locked = doc.select("a.btn.disabled:contains(Блокировка)")

    assertEquals(1, locked.size, "ровно одна заблокированная кнопка блокировки аккаунта")
    assertEquals("Блокировка учетной записи", locked.first.text, "подпись кнопки")
    assertEquals(reason, locked.first.attr("title"), "причина в подсказке по клику")
    assertEquals(1, locked.select("i.icon-lock").size, "иконка замочка")
    assertEquals("", locked.first.attr("href"), "заблокированная кнопка без адреса")
    assert(doc.select("a[href=/deregister.jsp]").isEmpty, "ведущей кнопки быть не должно")

  private def assertDeregisterForbidden(auth: String, expectedReason: String)(using Location): Unit =
    val response = basicRequest.get(MainUrl.addPath("deregister.jsp")).cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Forbidden, s"body: ${response.body.merge}")
    assert(
      response.body.merge.contains(s"Блокировка аккаунта недоступна: $expectedReason"),
      s"причина отказа: ${response.body.merge}")

  private def getRegdate(nick: String): Option[Timestamp] =
    DemoDb.run:
      sql"SELECT regdate FROM users WHERE nick = $nick".map(rs => rs.timestampOpt("regdate")).single.apply().get

  private def setRegdate(nick: String, regdate: Timestamp): Unit =
    springDB.run:
      sql"UPDATE users SET regdate=$regdate WHERE nick = $nick".update.apply()

  test("обычному пользователю доступна кнопка и форма"):
    val auth = doLogin()

    val page = fetchPage(auth, "people", TestUser, "edit")

    assertEquals(1, page.select("a[href=/deregister.jsp]").size, "доступная кнопка в меню профиля")

    val form = basicRequest.get(MainUrl.addPath("deregister.jsp")).cookie(AuthCookie, auth).send(backend)

    assertEquals(StatusCode.Ok, form.code, "status code")

    val doc = Jsoup.parse(form.body.merge, form.request.uri.toString())

    assertEquals("deregister.jsp", doc.getElementById("registerForm").attr("action"), "форма блокировки аккаунта")

  test("модератору кнопка заблокирована с причиной, страница отдаёт 403"):
    val auth = doLogin("svu", TestPassword)

    assertLockedDeregisterButton(
      fetchPage(auth, "people", "svu", "edit"),
      "модератор не может заблокировать свой аккаунт")
    assertDeregisterForbidden(auth, "модератор не может заблокировать свой аккаунт")

    val post = basicRequest
      .body(Map("password" -> TestPassword, "acceptBlock" -> "true", "acceptOneway" -> "true"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath("deregister.jsp"))
      .send(backend)

    assertEquals(StatusCode.Forbidden, post.code, s"body: ${post.body.merge}")

  test("аккаунту младше шести месяцев кнопка заблокирована с причиной"):
    val originalRegdate = getRegdate(TestUser)

    setRegdate(TestUser, Timestamp.from(Instant.now()))

    try
      val auth = doLogin()

      val reason = "с момента регистрации прошло меньше 6 месяцев"

      assertLockedDeregisterButton(fetchPage(auth, "people", TestUser, "edit"), reason)
      assertDeregisterForbidden(auth, reason)
    finally
      setRegdate(TestUser, originalRegdate.orNull)
end DeregisterControllerWebTest
