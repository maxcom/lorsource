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

import munit.{FunSuite, Location}
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.group.Group
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.test.{SpringTestSupport, WebHelper}
import ru.org.linux.topic.TopicPermissionService.POSTSCORE_MODERATORS_ONLY
import ru.org.linux.user.SimpleIntegrationTestConfiguration
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{StatusCode, Uri}

/** Просмотр удаленных комментариев: запрещающий ответ (403) называет причину запрета
  * ([[ru.org.linux.rights.ViewDeletedCommentChecker]]).
  *
  * Топику выставляется postscore «только для модераторов», поэтому запрет не зависит от score тестовых пользователей.
  * Автор в течение 14 дней после удаления видит свой комментарий независимо от топика.
  *
  * Автору комментария, удалённого модератором, показывается предупреждение о правилах
  * (tags/moderation-note.tag), модератору — нет.
  */
object DeletedCommentWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val GroupUrl = "linux-org-ru"
  private val TestTitle = "Deleted Comment View Web Test"
  private val Marker = "xyzzy-view-deleted-marker-3141"
  private val ForbiddenMessage = "Вы не можете посмотреть это удаленное сообщение"
  private val Note = "Ваше сообщение было удалено модератором"

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class DeletedCommentWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import DeletedCommentWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private def viewDeletedUrl(commentId: Int): Uri = MainUrl.addPath("view-deleted").addParam("id", commentId.toString)

  private def topicUrl(topicId: Int): Uri = MainUrl.addPath("forum", GroupUrl, topicId.toString)

  private def viewDeleted(auth: String, commentId: Int): (StatusCode, String) =
    val response = basicRequest.cookie(AuthCookie, auth).get(viewDeletedUrl(commentId)).send(backend)

    (response.code, response.body.merge)

  private def assertForbidden(response: (StatusCode, String), reason: String)(using Location): Unit =
    assertEquals(response._1, StatusCode.Forbidden, s"body: ${response._2}")
    assert(response._2.contains(s"$ForbiddenMessage: $reason"), s"unexpected body: ${response._2}")
    assert(!response._2.contains(Marker), "deleted comment must not be disclosed")

  /** Топик с удаленным модератором комментарием; удаленные комментарии топика — только для модераторов */
  private def withDeletedComment(test: (Int, Int, String, String) => Unit): Unit =
    val auth = doLogin()
    val moderatorAuth = doLogin("maxcom", "passwd")

    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try
      val commentId = postComment(auth, TestGroup, topicId, s"comment body $Marker")
      assert(commentId > 0, "comment should be posted")

      deleteComment(moderatorAuth, commentId)

      springDB.localTx {
        sql"UPDATE topics SET postscore = $POSTSCORE_MODERATORS_ONLY WHERE id = $topicId".update.apply()
      }

      test(topicId, commentId, auth, moderatorAuth)
    finally
      // починка del_info нужна и тогда, когда удаление топика упало: иначе топик, удалённый модератором,
      // сутки занимает дневной лимит автора
      try deleteTopic(moderatorAuth, topicId)
      finally springDB.localTx(markDeletedByAuthor(topicId))

  test("view-deleted: moderator and author see the comment, others get the reason"):
    withDeletedComment: (_, commentId, auth, moderatorAuth) =>
      val (moderatorStatus, moderatorHtml) = viewDeleted(moderatorAuth, commentId)

      assertEquals(moderatorStatus, StatusCode.Ok, s"body: $moderatorHtml")
      assert(moderatorHtml.contains(Marker), "moderator should see deleted comment")
      assert(!moderatorHtml.contains(Note), "moderator should not see the moderation note")

      val (authorStatus, authorHtml) = viewDeleted(auth, commentId)

      assertEquals(authorStatus, StatusCode.Ok, s"body: $authorHtml")
      assert(authorHtml.contains(Marker), "author should see own recently deleted comment")
      assert(authorHtml.contains(Note), "author should see the moderation note: comment deleted by moderator")

      assertForbidden(viewDeleted(doLogin("edo", "passwd"), commentId), "только для модераторов")

      val anonymousHtml = basicRequest.get(viewDeletedUrl(commentId)).send(backend).body.merge

      assert(!anonymousHtml.contains(Marker), "anonymous should not see deleted comment")

      // срок просмотра своего комментария истек: автору называется срок, а не «только для модераторов»
      springDB.localTx {
        sql"UPDATE del_info SET deldate = deldate - interval '15 days' WHERE msgid = $commentId".update.apply()
      }

      assertForbidden(viewDeleted(auth, commentId), "комментарий удален более 14 дней назад")

  test("deleted comments of a topic: forbidden response names the reason"):
    withDeletedComment: (topicId, _, _, _) =>
      val response = basicRequest
        .cookie(AuthCookie, doLogin("edo", "passwd"))
        .cookie(CSRFProtectionService.CSRF_COOKIE -> "csrf")
        .body(Map("deleted" -> "1", "csrf" -> "csrf"))
        .post(topicUrl(topicId).addParam("deleted", "1"))
        .send(backend)

      assertEquals(response.code, StatusCode.Forbidden, s"body: ${response.body.merge}")
      assert(
        response.body.merge.contains("вы не можете смотреть удаленные комментарии: только для модераторов"),
        s"unexpected body: ${response.body.merge}")
