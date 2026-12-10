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
package ru.org.linux.comment

import munit.FunSuite
import org.jsoup.Jsoup
import scalikejdbc.*
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.group.Group
import ru.org.linux.markup.MarkupType
import ru.org.linux.section.Section
import ru.org.linux.test.{DemoDb, WebHelper}
import ru.org.linux.user.UserService

/** Уведомление об упоминании при правке комментария через форму (POST /edit_comment): добавленное правкой упоминание
  * создаёт у упомянутого событие REF, повторная правка с тем же упоминанием — нет.
  */
object CommentEditMentionsWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestTitle = "Comment Edit Mentions Web Test"

class CommentEditMentionsWebTest extends FunSuite with WebHelper:
  import CommentEditMentionsWebTest.*

  private def userId(nick: String): Int =
    DemoDb.run:
      sql"SELECT id FROM users WHERE nick = $nick".map(rs => rs.int("id")).single.apply().get

  /** Кого «упоминают» в тексте; ник — только из символов, которые распознаёт упоминание */
  private def mentionedUser: (Int, String) =
    val authorId = userId(TestUser)
    val excluded = Seq(UserService.AnonymousUserId, UserService.DeletedUserId, authorId)

    DemoDb.run:
      sql"""SELECT u.id, u.nick FROM users u
            WHERE u.activated AND NOT u.blocked AND NOT u.canmod AND NOT u.candel AND NOT u.corrector
              AND u.nick ~ '^[a-z]' AND u.nick !~ '[^a-z0-9_-]'
              AND u.id NOT IN ($excluded)
              AND NOT EXISTS (SELECT 1 FROM ignore_list il WHERE il.userid = u.id AND il.ignored = $authorId)
            ORDER BY u.id
            LIMIT 1"""
        .map(rs => (rs.int("id"), rs.string("nick")))
        .single
        .apply()
        .getOrElse(fail("в тестовой базе нет пользователя для упоминания"))

  private def refCount(commentId: Int, userId: Int): Long =
    DemoDb.run:
      sql"""SELECT count(*) FROM user_events
            WHERE comment_id = $commentId AND userid = $userId AND type = 'REF'"""
        .map(rs => rs.long(1))
        .single
        .apply()
        .get

  private def mention(commentId: Int, nick: String): String =
    val markup = DemoDb.run:
      sql"SELECT markup FROM msgbase WHERE id = $commentId".map(rs => rs.string("markup")).single.apply().get

    MarkupType.of(markup) match
      case MarkupType.Markdown =>
        s"@$nick"
      case MarkupType.Lorcode | MarkupType.LorcodeUlb =>
        s"[user]$nick[/user]"
      case MarkupType.Html =>
        fail(s"в разметке ${MarkupType.Html.title} упоминаний нет")

  private def editComment(auth: String, topicId: Int, commentId: Int, text: String): Unit =
    val response = basicRequest
      .body(
        Map(
          "section" -> Section.Forum.toString,
          "group" -> TestGroup.toString,
          "topic" -> topicId.toString,
          "original" -> commentId.toString,
          "msg" -> text,
          "csrf" -> "csrf"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .post(MainUrl.addPath("edit_comment"))
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, "edit should succeed")

    val doc = Jsoup.parse(response.body.merge, MainUrl.toString())

    assert(doc.select(".error").text().isEmpty, s"no errors in edit: ${doc.select(".error").text()}")
  end editComment

  test("edit with a new mention notifies the mentioned user once"):
    val auth = doLogin()
    val (mentionedId, nick) = mentionedUser

    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)
    var commentId = 0

    try
      commentId = postComment(auth, TestGroup, topicId, "blah blah blah")
      assert(commentId > 0, "comment should be posted")

      val mentionText = mention(commentId, nick)

      editComment(auth, topicId, commentId, s"not so blah blah blah $mentionText")
      assertEquals(refCount(commentId, mentionedId), 1L, "new mention notifies")

      editComment(auth, topicId, commentId, s"not so blah blah blah again $mentionText")
      assertEquals(refCount(commentId, mentionedId), 1L, "unchanged mention does not notify again")
    finally
      if commentId > 0 then
        deleteComment(auth, commentId)

      deleteTopic(auth, topicId)
end CommentEditMentionsWebTest
