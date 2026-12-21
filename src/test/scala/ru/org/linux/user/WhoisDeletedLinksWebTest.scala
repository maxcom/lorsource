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
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.group.Group
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.{SpringTestSupport, WebHelper}

/** Ссылки «удаленные» на профиле (/people/<nick>/profile): удалённые топики — владельцу и модератору, удалённые
  * комментарии — только модератору, и лишь когда у пользователя есть что показывать.
  *
  * Тест не предполагает, что база равна demo.db: «чистый» пользователь для отрицательных проверок ищется на лету, а
  * удалённый комментарий для положительной — создаётся самим тестом.
  */
object WhoisDeletedLinksWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestTitle = "Whois deleted links web test"

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class WhoisDeletedLinksWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import WhoisDeletedLinksWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private def getProfile(auth: String, nick: String): String =
    val response = basicRequest.cookie(AuthCookie, auth).get(MainUrl.addPath("people", nick, "profile")).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")
    response.body.merge

  /** Активированный пользователь без удалённых комментариев и топиков: ссылок «удаленные» на его профиле быть не
    * должно. Фиксированный ник на локальной базе может оказаться «грязным» (ручные проверки, остатки других тестов),
    * поэтому пользователь ищется на лету.
    */
  private def findCleanUser: String =
    springDB.run:
      sql"""SELECT u.nick FROM users u
            WHERE u.activated AND NOT u.blocked AND u.id > ${UserService.DeletedUserId} AND u.passwd <> ''
              AND NOT EXISTS (SELECT 1 FROM comments c JOIN topics t ON c.topic = t.id
                              WHERE c.userid = u.id AND (c.deleted OR t.deleted))
              AND NOT EXISTS (SELECT 1 FROM topics t JOIN del_info d ON d.msgid = t.id
                              WHERE t.userid = u.id AND t.deleted AND d.deldate IS NOT NULL)
            ORDER BY u.id
            LIMIT 1"""
        .map(rs => rs.string("nick"))
        .single
        .apply()
        .getOrElse(fail("в базе нет пользователя без удалённых сообщений"))

  authorized().test("deleted topics link appears on own profile only after deletion"): auth =>
    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    deleteTopic(auth, topicId)

    val body = getProfile(auth, TestUser)

    assert(body.contains(s"/people/$TestUser/deleted-topics"), "deleted topics link should be shown")

  authorized().test("deleted topics link is not shown without deleted topics"): auth =>
    val body = getProfile(auth, findCleanUser)

    assert(!body.contains("deleted-topics"), "deleted topics link should not be shown")

  authorized("maxcom").test("deleted comments link depends on deleted comments presence"): auth =>
    val cleanBody = getProfile(auth, findCleanUser)

    assert(!cleanBody.contains("deleted-comments"), "deleted comments link should not be shown")
    assert(!cleanBody.contains("deleted-topics"), "deleted topics link should not be shown")

    // удалённый комментарий создаётся здесь, а не берётся из остатков других тестов
    val authorAuth = doLogin()
    val topicId = createTopic(authorAuth, TestGroup, s"$TestTitle (deleted comment)").fold(v => fail(v), identity)

    try
      val commentId = postComment(authorAuth, TestGroup, topicId, "comment for Whois deleted links web test")
      assert(commentId > 0, "comment should be posted")

      deleteComment(auth, commentId)

      val body = getProfile(auth, TestUser)

      assert(body.contains(s"/people/$TestUser/deleted-comments"), "deleted comments link should be shown")
    finally
      // починка del_info нужна и тогда, когда удаление топика упало: иначе топик, удалённый модератором,
      // сутки занимает дневной лимит автора
      try deleteTopic(auth, topicId)
      finally springDB.localTx(markDeletedByAuthor(topicId))
end WhoisDeletedLinksWebTest
