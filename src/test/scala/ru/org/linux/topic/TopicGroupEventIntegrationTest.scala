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

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.test.context.ContextConfiguration
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.group.{Group, GroupService}
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.tag.TagService
import ru.org.linux.test.{DemoDb, TransactionalTestSupport}
import ru.org.linux.user.{IgnoreListDao, User, UserEventDao, UserEventFilterEnum, UserService, UserTagDao}

/** Событие GROUP — новый топик группы (форума). Новый топик форума «Linux-org-ru» оповещает активных модераторов
  * всегда, независимо от подписок по тегам (TopicService.sendEvents).
  */
@ContextConfiguration(classes = Array(classOf[TopicIntegrationTestConfiguration], classOf[PekkoConfiguration]))
class TopicGroupEventIntegrationTest extends FunSuite with TransactionalTestSupport:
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
  var tagService: TagService = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var userEventDao: UserEventDao = scala.compiletime.uninitialized

  @Autowired
  var userTagDao: UserTagDao = scala.compiletime.uninitialized

  @Autowired
  var ignoreListDao: IgnoreListDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private val ModeratorNick = "svu"
  private val Title = "Тест заголовка"
  private val TopicText = "текст сообщения"

  /** Автор новых топиков — обычный пользователь, не модератор: фиксированный ник из demo.db может оказаться
    * заблокированным в новом срезе.
    */
  private def topicAuthor: User = userService.getUser(DemoDb.PlainUser)

  private def moderator: User = userService.getUser(ModeratorNick)
  private def feedbackGroup: Group = groupService.getGroup(Group.LinuxOrgRu)

  /** Последний вход модератора — `daysAgo` суток назад. Активен модератор, заходивший не позднее 30 суток назад;
    * lastlogin задаётся явно, потому что на «грязной» базе он зависит от прошлых прогонов.
    */
  private def setModeratorLastLogin(daysAgo: Int): Unit =
    springDB.localTx:
      sql"""UPDATE users SET lastlogin = CURRENT_TIMESTAMP - make_interval(days => $daysAgo)
            WHERE id = ${moderator.id}""".update.apply()

  private def eventTypes(topicId: Int, userId: Int): List[String] =
    springDB.run:
      sql"SELECT type FROM user_events WHERE message_id = $topicId AND userid = $userId"
        .map(rs => rs.string("type"))
        .list
        .apply()

  private def eventCount(topicId: Int): Int =
    springDB.run:
      sql"SELECT count(*) FROM user_events WHERE message_id = $topicId".map(rs => rs.int(1)).single.apply().get

  /** Новый топик через TopicService.addMessage — как из формы; возвращает id топика и оповещённых */
  private def postTopic(
      group: Group,
      by: User,
      text: String = TopicText,
      tags: String = null,
      draft: Boolean = false): (Int, Set[Int]) =
    val form = AddTopicRequest(
      title = Title,
      msg = text,
      group = group,
      tags = tags,
      draft =
        if draft then
          "Сохранить в черновики"
        else
          null)
    val request = new MockHttpServletRequest()
    request.addHeader("User-Agent", "integration test")

    topicService.addMessage(
      request,
      form,
      MessageText(text, MarkupType.Markdown),
      group,
      by,
      Seq.empty,
      Topic.fromAddRequest(form, by, "127.0.0.1"))
  end postTopic

  private def editTopic(id: Int, by: User, publish: Boolean, text: MessageText): Boolean =
    val oldMsg = topicDao.getById(id)
    val form = EditTopicRequest(msgid = oldMsg, title = Title)
    val newMsg = Topic.fromEditRequest(groupService.getGroup(oldMsg.groupId), oldMsg, form, publish = publish)

    topicService.updateAndCommit(
      newMsg = newMsg,
      oldMsg = oldMsg,
      user = by,
      newTags = None,
      newText = text,
      commit = false,
      publish = publish,
      changeGroupId = None,
      bonus = 0,
      pollVariants = None,
      multiselect = false,
      editorBonus = Map.empty,
      images = Seq.empty,
      deleteImages = Seq.empty
    )
  end editTopic

  test("new topic in linux-org-ru notifies an active moderator with a GROUP event"):
    setModeratorLastLogin(daysAgo = 0)

    val (msgid, notified) = postTopic(feedbackGroup, topicAuthor)

    assert(notified.contains(moderator.id), "active moderator is notified")
    assertEquals(eventTypes(msgid, moderator.id), List("GROUP"))

    val groupEvents = userEventDao.getRepliesForUser(moderator.id, showPrivate = true, 50, 0, UserEventFilterEnum.GROUP)
    assert(groupEvents.exists(e => e.topicId == msgid && e.eventType == UserEventFilterEnum.GROUP))

  test("new topic in another forum notifies nobody"):
    setModeratorLastLogin(daysAgo = 0)
    val otherGroup = groupService.getGroups(sectionService.getSection(Section.Forum)).find(_.id != Group.LinuxOrgRu).get

    val (msgid, notified) = postTopic(otherGroup, topicAuthor)

    assert(notified.isEmpty, s"nobody is notified, got $notified")
    assertEquals(eventCount(msgid), 0)

  test("moderator who has not logged in for 30 days is not notified"):
    setModeratorLastLogin(daysAgo = 31)

    val (msgid, notified) = postTopic(feedbackGroup, topicAuthor)

    assert(!notified.contains(moderator.id), "inactive moderator is not notified")
    assertEquals(eventTypes(msgid, moderator.id), Nil)

  test("moderator subscribed to the tag of the topic gets a single TAG event, not GROUP"):
    setModeratorLastLogin(daysAgo = 0)
    val tagName = s"group-event-${System.nanoTime()}"

    springDB.localTx:
      userTagDao.addTag(moderator.id, tagService.getOrCreateTag(tagName), isFavorite = true)

    val (msgid, notified) = postTopic(feedbackGroup, topicAuthor, tags = tagName)

    assert(notified.contains(moderator.id))
    assertEquals(eventTypes(msgid, moderator.id), List("TAG"))

  test("moderator mentioned in the topic text gets a single REF event, not GROUP"):
    setModeratorLastLogin(daysAgo = 0)

    val (msgid, notified) = postTopic(feedbackGroup, topicAuthor, text = s"$TopicText @$ModeratorNick")

    assert(notified.contains(moderator.id))
    assertEquals(eventTypes(msgid, moderator.id), List("REF"))

  test("moderator ignoring the author gets no TAG event, but still gets GROUP"):
    setModeratorLastLogin(daysAgo = 0)
    val tagName = s"group-event-${System.nanoTime()}"

    springDB.localTx:
      userTagDao.addTag(moderator.id, tagService.getOrCreateTag(tagName), isFavorite = true)
      ignoreListDao.addUser(moderator, topicAuthor)

    val (msgid, notified) = postTopic(feedbackGroup, topicAuthor, tags = tagName)

    assert(notified.contains(moderator.id), "ignoring the author does not cancel GROUP")
    assertEquals(eventTypes(msgid, moderator.id), List("GROUP"))

  test("moderator is not notified about own topic"):
    setModeratorLastLogin(daysAgo = 0)

    val (msgid, notified) = postTopic(feedbackGroup, moderator)

    assert(!notified.contains(moderator.id))
    assertEquals(eventTypes(msgid, moderator.id), Nil)

  test("draft notifies moderators once, when it is first published"):
    setModeratorLastLogin(daysAgo = 0)

    val (draftId, notified) = postTopic(feedbackGroup, topicAuthor, draft = true)
    assert(notified.isEmpty, "a draft is not a new topic yet")
    assertEquals(eventTypes(draftId, moderator.id), Nil)

    val text = msgbaseDao.getMessageText(draftId)
    editTopic(draftId, topicAuthor, publish = true, text)
    assertEquals(eventTypes(draftId, moderator.id), List("GROUP"), "published draft is a new topic")

    editTopic(draftId, topicAuthor, publish = false, MessageText(text.text + " (дополнено)", text.markup))
    assertEquals(eventTypes(draftId, moderator.id), List("GROUP"), "an edit does not notify again")
end TopicGroupEventIntegrationTest
