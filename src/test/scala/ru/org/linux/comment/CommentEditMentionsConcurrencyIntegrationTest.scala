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

import java.time.Duration
import java.util.concurrent.{CountDownLatch, TimeUnit}

import scala.concurrent.Promise
import scala.util.{Success, Try}

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.test.context.ContextConfiguration
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{AuthorizedSession, IpBlockInfo}
import ru.org.linux.group.{Group, GroupService}
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.MessageText
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.test.{DemoDb, SpringTestSupport}
import ru.org.linux.topic.{AddTopicRequest, Topic, TopicDao, TopicIntegrationTestConfiguration, TopicService}
import ru.org.linux.user.{Profile, User, UserService}

/** Повторная отправка формы правки (двойной клик): обе правки добавляют одно и то же упоминание, причём вторая
  * приходит, пока транзакция первой не завершилась. Вторая ждёт первую на блокировке строки комментария и, прочитав уже
  * уведомлённых после своих UPDATE'ов, видит её событие REF — уведомление одно (CommentCreateService.edit).
  *
  * Намеренно без TransactionalTestSupport: правки выполняются в разных потоках, каждый в собственной транзакции. Топик
  * и комментарий создаются по-настоящему и удаляются через DeleteService, как в веб-тестах.
  */
@ContextConfiguration(classes = Array(classOf[TopicIntegrationTestConfiguration], classOf[PekkoConfiguration]))
class CommentEditMentionsConcurrencyIntegrationTest extends FunSuite with SpringTestSupport:
  @Autowired
  var commentService: CommentCreateService = scala.compiletime.uninitialized

  @Autowired
  var commentDao: CommentDao = scala.compiletime.uninitialized

  @Autowired
  var topicService: TopicService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var groupService: GroupService = scala.compiletime.uninitialized

  @Autowired
  var sectionService: SectionService = scala.compiletime.uninitialized

  @Autowired
  var deleteService: DeleteService = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private val TestTitle = "Comment Edit Mentions Concurrency IntegrationTest"
  private val WaitLimit = Duration.ofSeconds(30)

  /** Новый топик автора — как из формы; форум не «Linux-org-ru», чтобы новый топик не оповещал модераторов */
  private def newTopic(by: User): Int =
    val group = groupService.getGroups(sectionService.getSection(Section.Forum)).find(_.id != Group.LinuxOrgRu).get
    val form = AddTopicRequest(title = TestTitle, msg = "текст темы", group = group, tags = null, draft = null)
    val request = new MockHttpServletRequest()
    request.addHeader("User-Agent", "integration test")

    topicService
      .addMessage(
        request,
        form,
        MessageText("текст темы", MarkupType.Markdown),
        group,
        by,
        Seq.empty,
        Topic.fromAddRequest(form, by, "127.0.0.1"))
      ._1

  private def lockWaits: Long =
    springDB.run:
      sql"SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'".map(rs => rs.long(1)).single.apply().get

  private def awaitLockWait(timeout: Duration): Boolean =
    val deadline = System.nanoTime() + timeout.toNanos
    var waits = lockWaits

    while waits == 0 && System.nanoTime() < deadline do
      Thread.sleep(20)
      waits = lockWaits

    waits > 0

  private def refCount(commentId: Int, userId: Int): Long =
    springDB.run:
      sql"""SELECT count(*) FROM user_events
            WHERE comment_id = $commentId AND userid = $userId AND type = 'REF'"""
        .map(rs => rs.long(1))
        .single
        .apply()
        .get

  private def editing(result: Promise[Set[Int]])(body: => Set[Int]): Thread =
    val runnable: Runnable =
      () =>
        result.complete(Try(body))
        ()

    new Thread(runnable)

  test("resubmitted edit form notifies the mentioned user once"):
    val author = userService.getUser(DemoDb.PlainUser)

    val mentionedId = springDB.run:
      sql"""SELECT u.id FROM users u
            WHERE u.activated AND NOT u.blocked AND NOT u.canmod AND NOT u.candel AND NOT u.corrector
              AND u.nick ~ '^[a-z]' AND u.nick !~ '[^a-z0-9_-]'
              AND u.id NOT IN (${UserService.AnonymousUserId}, ${UserService.DeletedUserId}, ${author.id})
              AND NOT EXISTS (SELECT 1 FROM ignore_list il WHERE il.userid = u.id AND il.ignored = ${author.id})
            ORDER BY u.id
            LIMIT 1"""
        .map(rs => rs.int("id"))
        .single
        .apply()
        .getOrElse(fail("в тестовой базе нет пользователя для упоминания"))

    val mentionedNick = userService.getUserCached(mentionedId).nick
    val original = MessageText("текст без упоминаний", MarkupType.Markdown)
    val text = s"текст с упоминанием @$mentionedNick"

    val held = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val firstResult = Promise[Set[Int]]()
    val secondResult = Promise[Set[Int]]()

    val authorSession = AuthorizedSession(
      author,
      corrector = false,
      moderator = false,
      administrator = false,
      profile = Profile.DEFAULT,
      ipBlockInfo = IpBlockInfo("127.0.0.1"))

    var topicId = 0
    var commentId = 0

    try
      topicId = newTopic(author)

      val (created, _) = commentService.create(
        author,
        Comment.buildNew(None, topicId, 0, author.id, "127.0.0.1"),
        original,
        remoteAddress = "127.0.0.1",
        xForwardedFor = None,
        userAgent = Some("integration test")
      )
      commentId = created

      def newComment: Comment = Comment.buildNew(None, topicId, commentId, author.id, "127.0.0.1")

      def edit: Set[Int] = commentService.edit(
        commentDao.getById(commentId),
        newComment,
        text,
        remoteAddress = "127.0.0.1",
        xForwardedFor = None,
        editor = author,
        originalMessageText = original)

      // первая правка выполнилась, но её транзакция не завершена: держит строку комментария и своё событие REF
      val first =
        editing(firstResult) {
          springDB.localTx {
            val notified = edit
            held.countDown()
            release.await(WaitLimit.toSeconds, TimeUnit.SECONDS)
            notified
          }
        }

      // вторая — та же правка, отправленная повторно, пока первая не завершилась
      val second = editing(secondResult)(edit)

      try
        first.start()
        assert(
          held.await(WaitLimit.toSeconds, TimeUnit.SECONDS),
          s"первая правка не выполнилась: ${firstResult.future.value}")

        second.start()
        assert(awaitLockWait(WaitLimit), "вторая правка не ждала первую")

        release.countDown()
      finally
        release.countDown()

        first.join(WaitLimit)
        second.join(WaitLimit)

      assertEquals(firstResult.future.value, Some(Success(Set(mentionedId))))
      assertEquals(secondResult.future.value, Some(Success(Set.empty[Int])), "повторная правка не уведомляет")
      assertEquals(refCount(commentId, mentionedId), 1L)
    finally
      if commentId > 0 then
        deleteService.deleteComment(commentDao.getById(commentId), "test cleanup", 0, checkForReply = true)(using
          authorSession)

      if topicId > 0 then
        deleteService.deleteTopic(topicDao.getById(topicId), "test cleanup", 0, selfDelete = true)(using authorSession)
    end try
end CommentEditMentionsConcurrencyIntegrationTest
