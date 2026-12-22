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
import org.jsoup.nodes.Document
import scalikejdbc.*
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.test.{DemoDb, WebHelper}

/** Служебные записи (anonymous, Deleted) нельзя заблокировать ни в каком виде: формы на профиле не показываются,
  * usermod.jsp и wipe отказывают (UserService.isBlockable); UserDao.block не пишет в базу даже при обходе интерфейса.
  */
class UserModificationControllerWebTest extends FunSuite with WebHelper:
  private val Moderator = "svu"

  private def serviceNick(id: Int): String =
    DemoDb.run:
      sql"SELECT nick FROM users WHERE id = $id".map(rs => rs.string("nick")).single.apply().get

  private def isBlocked(id: Int): Boolean =
    DemoDb.run:
      sql"SELECT blocked FROM users WHERE id = $id".map(rs => rs.boolean(1)).single.apply().get

  private def fetchPage(auth: String, path: String*): Document =
    val cr = basicRequest.get(MainUrl.addPath(path)).cookie(AuthCookie, auth).send(backend)

    assertEquals(cr.code, StatusCode.Ok, "status code")

    Jsoup.parse(cr.body.merge, cr.request.uri.toString())

  private def postBlock(moderatorAuth: String, userId: Int): Response[Either[String, String]] =
    basicRequest
      .body(Map("action" -> "block", "id" -> userId.toString, "reason" -> "UserModificationControllerWebTest"))
      .cookie(AuthCookie, moderatorAuth)
      .followRedirects(false)
      .post(MainUrl.addPath("usermod.jsp"))
      .send(backend)

  private val ServiceUserIds: Seq[Int] = Seq(UserService.AnonymousUserId, UserService.DeletedUserId)

  test("на странице служебной записи модератор не видит форм блокировки"):
    val auth = doLogin(Moderator)

    for id <- ServiceUserIds do
      val nick = serviceNick(id)
      val page = fetchPage(auth, "people", nick, "profile")

      assert(
        page.select("form[action=usermod.jsp] button[name=action][value=block]").isEmpty,
        s"форма блокировки не должна показываться на странице $nick")
      assert(
        page.select(s"a[href=/people/$nick/profile/wipe]").isEmpty,
        s"ссылка на блокировку с удалением сообщений не должна показываться на странице $nick")

  test("usermod.jsp не блокирует служебные записи"):
    val auth = doLogin(Moderator)

    for id <- ServiceUserIds do
      assert(!isBlocked(id), s"служебная запись id=$id заблокирована до теста")

      val response = postBlock(auth, id)

      assertEquals(response.code, StatusCode.Forbidden, s"body: ${response.body.merge}")
      assert(response.body.merge.contains("нельзя заблокировать"), s"причина отказа: ${response.body.merge}")
      assert(!isBlocked(id), s"служебная запись id=$id не должна быть заблокирована после теста")

  test("wipe не открывается для служебных записей"):
    val auth = doLogin(Moderator)

    for id <- ServiceUserIds do
      val response = basicRequest
        .get(MainUrl.addPath("people", serviceNick(id), "profile", "wipe"))
        .cookie(AuthCookie, auth)
        .send(backend)

      assertEquals(response.code, StatusCode.Forbidden, s"body: ${response.body.merge}")
end UserModificationControllerWebTest
