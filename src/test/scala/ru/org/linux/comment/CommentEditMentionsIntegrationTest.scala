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
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.ContextConfiguration
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.{DemoDb, TransactionalTestSupport}
import ru.org.linux.topic.{TopicDao, TopicIntegrationTestConfiguration}
import ru.org.linux.user.{IgnoreListDao, MemoriesDao, User, UserService}

/** Уведомление об упоминании при правке комментария (CommentCreateService.edit). Оповещается тот, кого упомянули
  * правкой, если по этому комментарию ему ещё не отправляли такого оповещения: упоминание, не изменившееся при правке,
  * и снятое затем возвращённое повторно не отправляется. Уведомление другого типа (ответ, отслеживание темы)
  * отправленным не считается.
  */
@ContextConfiguration(classes = Array(classOf[TopicIntegrationTestConfiguration], classOf[PekkoConfiguration]))
class CommentEditMentionsIntegrationTest extends FunSuite with TransactionalTestSupport:
  @Autowired
  var commentService: CommentCreateService = scala.compiletime.uninitialized

  @Autowired
  var commentDao: CommentDao = scala.compiletime.uninitialized

  @Autowired
  var msgbaseDao: MsgbaseDao = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var memoriesDao: MemoriesDao = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var ignoreListDao: IgnoreListDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Автор комментариев и правок — обычный пользователь с высоким score (DemoDb.PlainUser): кастовать ему можно */
  private def author: User = userService.getUser(DemoDb.PlainUser)

  private def topicId: Int =
    springDB.run:
      sql"SELECT min(id) FROM topics WHERE NOT deleted AND NOT draft".map(rs => rs.int(1)).single.apply().get

  /** Кого «упоминают» в тексте; ник — только из символов, которые распознаёт упоминание */
  private def mentionedUser(exclude: Set[Int] = Set.empty): User =
    val excluded = (exclude + author.id + UserService.AnonymousUserId + UserService.DeletedUserId).toSeq
    val authorId = author.id

    val nick = springDB.run:
      sql"""SELECT u.nick FROM users u
            WHERE u.activated AND NOT u.blocked
              AND u.id NOT IN ($excluded)
              AND u.nick ~ '^[a-z]' AND u.nick !~ '[^a-z0-9_-]'
              AND NOT EXISTS (SELECT 1 FROM ignore_list il WHERE il.userid = u.id AND il.ignored = $authorId)
            ORDER BY u.id
            LIMIT 1"""
        .map(rs => rs.string("nick"))
        .single
        .apply()
        .getOrElse(fail("в тестовой базе нет пользователя для упоминания"))

    userService.getUser(nick)

  /** Типы уведомлений пользователя по комментарию в порядке добавления. Отслеживание темы (WATCH) входит только с
    * `withWatch`: в остальном оно зависит от подписок тестовой базы.
    */
  private def eventTypes(commentId: Int, userId: Int, withWatch: Boolean = false): List[String] =
    val watchFilter =
      if withWatch then
        SQLSyntax.empty
      else
        sqls"AND type <> 'WATCH'"

    springDB.run:
      sql"""SELECT type FROM user_events
            WHERE comment_id = $commentId AND userid = $userId $watchFilter
            ORDER BY id""".map(rs => rs.string("type")).list.apply()

  private def postComment(by: User, text: String, replyTo: Option[Int] = None): Int =
    val (commentId, _) = commentService.create(
      by,
      Comment.buildNew(replyTo, topicId, 0, by.id, "127.0.0.1"),
      MessageText(text, MarkupType.Markdown),
      remoteAddress = "127.0.0.1",
      xForwardedFor = None,
      userAgent = Some("integration test")
    )
    commentId

  private def editComment(by: User, commentId: Int, text: String): Set[Int] =
    val old = commentDao.getById(commentId)

    commentService.edit(
      old,
      Comment.buildNew(Option.when(old.replyTo != 0)(old.replyTo), old.topicId, commentId, by.id, "127.0.0.1"),
      text,
      remoteAddress = "127.0.0.1",
      xForwardedFor = None,
      editor = by,
      originalMessageText = msgbaseDao.getMessageText(commentId)
    )

  test("правка с новым упоминанием уведомляет упомянутого"):
    val mentioned = mentionedUser()
    val commentId = postComment(author, "текст без упоминаний")
    assertEquals(eventTypes(commentId, mentioned.id), Nil)

    val notified = editComment(author, commentId, s"текст с упоминанием @${mentioned.nick}")

    assertEquals(notified, Set(mentioned.id))
    assertEquals(eventTypes(commentId, mentioned.id), List("REF"))

  test("повторная правка уведомляет только вновь упомянутых"):
    val first = mentionedUser()
    val second = mentionedUser(exclude = Set(first.id))
    val commentId = postComment(author, "текст без упоминаний")

    assertEquals(editComment(author, commentId, s"текст @${first.nick}"), Set(first.id))
    assertEquals(editComment(author, commentId, s"текст @${first.nick} и @${second.nick}"), Set(second.id))

    assertEquals(eventTypes(commentId, first.id), List("REF"))
    assertEquals(eventTypes(commentId, second.id), List("REF"))

  test("снятое и возвращённое упоминание не уведомляет повторно"):
    val mentioned = mentionedUser()
    val commentId = postComment(author, s"текст @${mentioned.nick}")
    assertEquals(eventTypes(commentId, mentioned.id), List("REF"))

    assertEquals(editComment(author, commentId, "текст без упоминаний"), Set.empty[Int])
    assertEquals(editComment(author, commentId, s"другой текст @${mentioned.nick}"), Set.empty[Int])

    assertEquals(eventTypes(commentId, mentioned.id), List("REF"))

  test("автор родительского комментария получает упоминание, хотя уже уведомлён ответом"):
    val parentAuthor = mentionedUser()
    val parentId = postComment(parentAuthor, "вопрос")
    val replyId = postComment(author, "ответ", replyTo = Some(parentId))
    assertEquals(eventTypes(replyId, parentAuthor.id), List("REPLY"))

    val notified = editComment(author, replyId, s"ответ с упоминанием @${parentAuthor.nick}")

    assertEquals(notified, Set(parentAuthor.id))
    assertEquals(eventTypes(replyId, parentAuthor.id), List("REPLY", "REF"))

  test("подписчик темы получает упоминание, хотя уже уведомлён отслеживанием"):
    val mentioned = mentionedUser()
    memoriesDao.addToMemories(mentioned, topicDao.getById(topicId), watch = true)
    val commentId = postComment(author, "текст без упоминаний")
    assertEquals(eventTypes(commentId, mentioned.id, withWatch = true), List("WATCH"))

    val notified = editComment(author, commentId, s"текст с упоминанием @${mentioned.nick}")

    assertEquals(notified, Set(mentioned.id))
    assertEquals(eventTypes(commentId, mentioned.id, withWatch = true), List("WATCH", "REF"))

  test("игнорирующий автора не уведомляется"):
    val mentioned = mentionedUser()
    ignoreListDao.addUser(mentioned, author)

    val commentId = postComment(author, s"текст @${mentioned.nick}")
    assertEquals(eventTypes(commentId, mentioned.id), Nil)

    assertEquals(editComment(author, commentId, s"другой текст @${mentioned.nick}"), Set.empty[Int])

    assertEquals(eventTypes(commentId, mentioned.id), Nil)

  test("правка автора без права кастования никого не уведомляет"):
    val mentioned = mentionedUser()
    val commentId = postComment(author, "текст без упоминаний")

    val notified = editComment(author.copy(score = -1), commentId, s"текст @${mentioned.nick}")

    assertEquals(notified, Set.empty[Int])
    assertEquals(eventTypes(commentId, mentioned.id), Nil)
end CommentEditMentionsIntegrationTest
