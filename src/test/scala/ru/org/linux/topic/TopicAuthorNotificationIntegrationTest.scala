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
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, EITHER EXPRESS OR
 *    IMPLIED.  See the License for the specific language governing
 *    permissions and limitations under the License.
 */
package ru.org.linux.topic

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.ContextConfiguration
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{AuthorizedSession, IpBlockInfo}
import ru.org.linux.comment.DeleteService
import ru.org.linux.group.{Group, GroupService}
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.test.{DemoDb, TransactionalTestSupport}
import ru.org.linux.user.{Profile, User, UserEventDao, UserEventFilterEnum, UserService}

/** Событие TOPIC — автор узнаёт о действиях другого пользователя с его топиком: правке (в том числе только тегов и
  * черновика), подтверждении, переносе, отмене подтверждения, восстановлении. О собственных действиях автор не
  * оповещается.
  */
@ContextConfiguration(classes = Array(classOf[TopicIntegrationTestConfiguration], classOf[PekkoConfiguration]))
class TopicAuthorNotificationIntegrationTest extends FunSuite with TransactionalTestSupport:
  @Autowired
  var topicService: TopicService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var msgbaseDao: MsgbaseDao = scala.compiletime.uninitialized

  @Autowired
  var groupService: GroupService = scala.compiletime.uninitialized

  @Autowired
  var sectionService: SectionService = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var userEventDao: UserEventDao = scala.compiletime.uninitialized

  @Autowired
  var deleteService: DeleteService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private val Title = "Тест заголовка уведомлений автора"
  private val TopicText = "текст сообщения"
  private val EditedText = "отредактированный текст"
  private val ModeratorNick = "svu"

  /** Автор топиков — обычный пользователь, не модератор: фиксированный ник из demo.db может оказаться заблокированным в
    * новом срезе.
    */
  private def author: User = userService.getUser(DemoDb.PlainUser)

  private def moderator: User = userService.getUser(ModeratorNick)

  private def moderatorSession(user: User = moderator): AuthorizedSession =
    AuthorizedSession(
      user,
      corrector = user.corrector,
      moderator = user.isModerator,
      administrator = user.isAdministrator,
      profile = Profile.DEFAULT,
      ipBlockInfo = IpBlockInfo("127.0.0.1")
    )

  /** Группа премодерируемого раздела: топик в ней можно подтвердить, вернуть в неподтверждённые; раздел новостей —
    * единственный, где групп больше одной.
    */
  private def newsGroups: Seq[Group] = groupService.getGroups(sectionService.getSection(Section.News))
  private def newsGroup: Group = newsGroups.head
  private def otherNewsGroup: Group = newsGroups.find(_.id != newsGroup.id).get

  private def forumGroup: Group = groupService.getGroups(sectionService.getSection(Section.Forum)).head

  /** «Раздел: Группа» — как место топика в форме переноса */
  private def place(group: Group): String = s"${sectionService.getSection(group.sectionId).getTitle}: ${group.title}"

  private def createTopic(by: User, group: Group = newsGroup, draft: Boolean = false): Topic =
    val form = AddTopicRequest(
      title = Title,
      msg = TopicText,
      group = group,
      draft =
        if draft then
          "Сохранить в черновики"
        else
          null)

    springDB.localTx:
      val msgid = topicDao.saveNewMessage(Topic.fromAddRequest(form, by, "127.0.0.1"), by, "integration test", group)
      msgbaseDao.saveNewMessage(MessageText(TopicText, MarkupType.Markdown), msgid)

      topicDao.getById(msgid)
  end createTopic

  private def editTopic(
      id: Int,
      by: User,
      text: String = TopicText,
      commit: Boolean = false,
      bonus: Int = 3,
      changeGroupId: Option[Int] = None,
      publish: Boolean = false,
      newTags: Option[Seq[String]] = None): Boolean =
    val oldMsg = topicDao.getById(id)
    val form = EditTopicRequest(msgid = oldMsg, title = Title)
    val newMsg = Topic.fromEditRequest(groupService.getGroup(oldMsg.groupId), oldMsg, form, publish = publish)

    topicService.updateAndCommit(
      newMsg = newMsg,
      oldMsg = oldMsg,
      user = by,
      newTags = newTags,
      newText = MessageText(text, MarkupType.Markdown),
      commit = commit,
      publish = publish,
      changeGroupId = changeGroupId,
      bonus = bonus,
      pollVariants = None,
      multiselect = false,
      editorBonus = Map.empty,
      images = Seq.empty,
      deleteImages = Seq.empty
    )
  end editTopic

  /** Уведомления TOPIC о топике в порядке добавления: (кому, от кого, приватное ли, текст) */
  private def topicNotifications(topicId: Int): List[(Int, Int, Boolean, String)] =
    springDB.run:
      sql"""SELECT userid, origin_user, private, message FROM user_events
            WHERE message_id = $topicId AND type = 'TOPIC' ORDER BY id"""
        .map(rs => (rs.int("userid"), rs.int("origin_user"), rs.boolean("private"), rs.string("message")))
        .list
        .apply()
  end topicNotifications

  private def notificationMessages(topicId: Int): List[String] = topicNotifications(topicId).map(_._4)

  private def unreadEvents(userId: Int): Int =
    springDB.run:
      sql"SELECT unread_events FROM users WHERE id = $userId".map(rs => rs.int(1)).single.apply().get

  test("edit by another user notifies the author once and marks the notification unread"):
    val topic = createTopic(author)
    val unreadBefore = unreadEvents(author.id)

    assert(editTopic(topic.id, moderator, text = EditedText), "текст изменился")

    assertEquals(topicNotifications(topic.id), List((author.id, moderator.id, true, "Топик отредактирован")))
    assertEquals(unreadEvents(author.id), unreadBefore + 1, "уведомление не прочитано")

    val events = userEventDao
      .getRepliesForUser(author.id, showPrivate = true, 50, 0, UserEventFilterEnum.TOPIC)
      .filter(_.topicId == topic.id)
    assertEquals(events.size, 1)
    assertEquals(events.head.eventType, UserEventFilterEnum.TOPIC)
    assertEquals(events.head.topicId, topic.id)
    assertEquals(events.head.originUserId, moderator.id)
    assertEquals(events.head.eventMessage, "Топик отредактирован")

  test("edit by the author does not notify the author"):
    val topic = createTopic(author)

    assert(editTopic(topic.id, author, text = "правка автора"))

    assert(topicNotifications(topic.id).isEmpty)

  test("edit that changes nothing does not notify"):
    val topic = createTopic(author)

    assert(!editTopic(topic.id, moderator), "ничего не изменилось")

    assert(topicNotifications(topic.id).isEmpty)

  test("tags-only edit notifies the author"):
    val topic = createTopic(author)

    assert(editTopic(topic.id, moderator, newTags = Some(Seq(s"author-notify-${System.nanoTime()}"))))

    assertEquals(notificationMessages(topic.id), List("Топик отредактирован"))

  test("edit of a draft by another user notifies the author"):
    val topic = createTopic(author, draft = true)
    assert(topic.draft)

    assert(editTopic(topic.id, moderator, text = EditedText))

    assertEquals(notificationMessages(topic.id), List("Топик отредактирован"))

  test("publishing another user's draft notifies the author, own draft does not"):
    val foreign = createTopic(author, draft = true)
    val own = createTopic(author, draft = true)

    editTopic(foreign.id, moderator, publish = true, commit = true)
    editTopic(own.id, author, publish = true)

    assert(!topicDao.getById(foreign.id).draft)
    assertEquals(notificationMessages(foreign.id), List("Топик опубликован и подтверждён, бонус +3"))
    assert(topicNotifications(own.id).isEmpty)

  test("edit and commit in one request notify once, naming the bonus"):
    val topic = createTopic(author)

    assert(editTopic(topic.id, moderator, text = EditedText, commit = true, bonus = 5))

    assert(topicDao.getById(topic.id).commited)
    assertEquals(notificationMessages(topic.id), List("Топик отредактирован и подтверждён, бонус +5"))

  test("commit without edits notifies; zero bonus is named too"):
    val withBonus = createTopic(author)
    val withoutBonus = createTopic(author)

    editTopic(withBonus.id, moderator, commit = true, bonus = 3)
    editTopic(withoutBonus.id, moderator, commit = true, bonus = 0)

    assertEquals(notificationMessages(withBonus.id), List("Топик подтверждён, бонус +3"))
    assertEquals(notificationMessages(withoutBonus.id), List("Топик подтверждён, бонус +0"))

  test("commit with a group change names the groups before and after"):
    val topic = createTopic(author)

    editTopic(topic.id, moderator, commit = true, changeGroupId = Some(otherNewsGroup.id))

    val after = topicDao.getById(topic.id)
    assert(after.commited)
    assertEquals(after.groupId, otherNewsGroup.id)
    assertEquals(
      notificationMessages(topic.id),
      List(s"Топик перенесён из «${place(newsGroup)}» в «${place(otherNewsGroup)}» и подтверждён, бонус +3"))

  test("user acting on their own topic is not notified"):
    val committed = createTopic(moderator)
    val moved = createTopic(moderator)

    editTopic(committed.id, moderator, commit = true)
    topicService.moveTopic(moved, forumGroup, moderator)

    assert(topicNotifications(committed.id).isEmpty, "своё подтверждение")
    assert(topicNotifications(moved.id).isEmpty, "свой перенос")

  test("moveTopic notifies the author and names the groups before and after"):
    val topic = createTopic(author)

    topicService.moveTopic(topic, forumGroup, moderator)

    assertEquals(topicDao.getById(topic.id).groupId, forumGroup.id)
    assertEquals(
      notificationMessages(topic.id),
      List(s"Топик перенесён из «${place(newsGroup)}» в «${place(forumGroup)}»"))

  test("moveTopic to the same group changes nothing"):
    val topic = createTopic(author)
    val messagesBefore = msgbaseDao.getMessageText(topic.id).text

    topicService.moveTopic(topic, newsGroup, moderator)

    assert(topicNotifications(topic.id).isEmpty)
    assertEquals(msgbaseDao.getMessageText(topic.id).text, messagesBefore, "заметка о переносе не добавлена")

  test("uncommit notifies the author"):
    val topic = createTopic(author)
    editTopic(topic.id, moderator, commit = true)

    topicService.uncommit(topicDao.getById(topic.id), moderator)

    assert(!topicDao.getById(topic.id).commited)
    assertEquals(notificationMessages(topic.id), List("Топик подтверждён, бонус +3", "Подтверждение топика отменено"))

  test("undelete notifies the author, the notification about deletion stays"):
    val topic = createTopic(author)

    deleteService.deleteTopic(topic, "тестовое удаление", 0)(using moderatorSession())
    deleteService.undeleteTopic(topicDao.getById(topic.id))(using moderatorSession())

    val after = topicDao.getById(topic.id)
    assert(!after.deleted)
    assertEquals(notificationMessages(topic.id), List("Топик восстановлен"))

    val deleteNotifications = springDB.run:
      sql"SELECT count(*) FROM user_events WHERE message_id = ${topic.id} AND type = 'DEL' AND userid = ${author.id}"
        .map(rs => rs.long(1))
        .single
        .apply()
        .get

    assertEquals(deleteNotifications, 1L)

  test("author restoring their own topic is not notified"):
    val topic = createTopic(moderator)

    deleteService.deleteTopic(topic, "тестовое удаление", 0)(using moderatorSession())
    deleteService.undeleteTopic(topicDao.getById(topic.id))(using moderatorSession())

    assert(topicNotifications(topic.id).isEmpty)

  test("deleting the topic removes its TOPIC notifications"):
    val topic = createTopic(author)
    editTopic(topic.id, moderator, text = EditedText)
    assert(topicNotifications(topic.id).nonEmpty)

    deleteService.deleteTopic(topic, "тестовое удаление", 0)(using moderatorSession())

    assert(topicNotifications(topic.id).isEmpty)

  test("anonymous author is not notified"):
    val topic = createTopic(userService.getAnonymous)

    editTopic(topic.id, moderator, text = EditedText)

    assert(topicNotifications(topic.id).isEmpty)

  test("frozen author is not notified"):
    val frozenAuthor = freezeUser(frozenAuthorId)

    try
      val topic = createTopic(frozenAuthor)

      editTopic(topic.id, moderator, text = EditedText)

      assert(topicNotifications(topic.id).isEmpty)
    finally
      // запись о пользователе в кеше пережила бы откат транзакции теста
      userService.invalidateCache(frozenAuthor)

  /** Замораживает пользователя до окончания теста и возвращает его уже замороженным — в том виде, в каком его увидит
    * проверка получателя уведомления.
    */
  private def freezeUser(userId: Int): User =
    userService.invalidateCache(userService.getUserCached(userId))

    springDB.localTx:
      sql"UPDATE users SET frozen_until = CURRENT_TIMESTAMP + interval '1 day' WHERE id = $userId".update.apply()

    userService.getUserCached(userId)
  end freezeUser

  /** Обычный пользователь, не тот, под которым входят остальные тесты */
  private def frozenAuthorId: Int =
    springDB.run:
      sql"""SELECT id FROM users
            WHERE activated AND NOT blocked AND NOT canmod AND NOT candel AND NOT corrector AND passwd <> ''
              AND id > 3 AND id <> ${author.id}
            ORDER BY id
            LIMIT 1""".map(rs => rs.int("id")).single.apply().get
  end frozenAuthorId
end TopicAuthorNotificationIntegrationTest
