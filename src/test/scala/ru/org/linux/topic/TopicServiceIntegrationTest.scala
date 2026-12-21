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

import java.sql.Timestamp

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.ContextConfiguration
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.gallery.Image
import ru.org.linux.group.GroupService
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.test.TransactionalTestSupport
import ru.org.linux.user.{User, UserErrorException, UserService}

/** Raw-заголовок топика хранится в БД без типографики; Topic.title (makeTitle) — только для отображения. Заголовок из
  * формы не должен сравниваться с типографированным значением и не должен писаться в БД в типографированном виде (см.
  * TopicService.modifyTopic и TopicDao.saveNewMessage).
  */
@ContextConfiguration(classes = Array(classOf[TopicIntegrationTestConfiguration], classOf[PekkoConfiguration]))
class TopicServiceIntegrationTest extends FunSuite with TransactionalTestSupport:
  @Autowired
  var topicService: TopicService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var msgbaseDao: MsgbaseDao = scala.compiletime.uninitialized

  @Autowired
  var groupService: GroupService = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private val RawTitle = """Тест заголовка "в кавычках" -- и тире"""

  private var groupId: Int = scala.compiletime.uninitialized

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)
    groupId = springDB.run:
      sql"select groupid from topics order by id limit 1".map(rs => rs.int(1)).single.apply().get

  private def user: User = userService.getUser("maxcom")

  private def createTopic(title: String): Int =
    val form = new AddTopicRequest(title = title, msg = "текст сообщения")
    form.group = groupService.getGroup(groupId)

    val topic = Topic.fromAddRequest(form, user, "127.0.0.1")

    springDB.localTx:
      val msgid = topicDao.saveNewMessage(topic, user, "test user agent", form.group)
      msgbaseDao.saveNewMessage(MessageText("текст сообщения", MarkupType.Markdown), msgid)
      msgid

  private def oldTitles(msgid: Int): List[String] =
    springDB.run:
      sql"select oldtitle from edit_info where msgid = $msgid and oldtitle is not null"
        .map(rs => rs.string("oldtitle"))
        .list
        .apply()

  test("topic creation stores raw title without typography"):
    val id = createTopic(RawTitle)

    assertEquals(topicDao.getById(id).rawTitle, RawTitle)

  test("edit without title change keeps raw title in DB and records no title change"):
    val id = createTopic(RawTitle)
    val oldMsg = topicDao.getById(id)
    val form = new EditTopicRequest(msgid = oldMsg, title = RawTitle)
    val newMsg = Topic.fromEditRequest(groupService.getGroup(oldMsg.groupId), oldMsg, form, publish = false)
    val oldText = msgbaseDao.getMessageText(id)
    val newText = MessageText(oldText.text + " (дополнено)", oldText.markup)

    val changed = topicService.updateAndCommit(
      newMsg = newMsg,
      oldMsg = oldMsg,
      user = user,
      newTags = None,
      newText = newText,
      commit = false,
      publish = false,
      changeGroupId = None,
      bonus = 0,
      pollVariants = None,
      multiselect = false,
      editorBonus = Map.empty,
      images = Seq.empty,
      deleteImages = Seq.empty
    )

    assert(changed, "изменился только текст")
    assertEquals(topicDao.getById(id).rawTitle, RawTitle)
    assertEquals(oldTitles(id), List.empty)

  test("edit stores new title as raw, oldtitle keeps raw"):
    val id = createTopic(RawTitle)
    val oldMsg = topicDao.getById(id)
    val newTitle = """Новый заголовок "проекта" -- v2"""
    val form = new EditTopicRequest(msgid = oldMsg, title = newTitle)
    val newMsg = Topic.fromEditRequest(groupService.getGroup(oldMsg.groupId), oldMsg, form, publish = false)

    val changed = topicService.updateAndCommit(
      newMsg = newMsg,
      oldMsg = oldMsg,
      user = user,
      newTags = None,
      newText = msgbaseDao.getMessageText(id),
      commit = false,
      publish = false,
      changeGroupId = None,
      bonus = 0,
      pollVariants = None,
      multiselect = false,
      editorBonus = Map.empty,
      images = Seq.empty,
      deleteImages = Seq.empty
    )

    assert(changed, "изменился только заголовок")
    assertEquals(topicDao.getById(id).rawTitle, newTitle)
    assertEquals(oldTitles(id), List(RawTitle))

  test("deleting an image marks it deleted and records the image set before the edit"):
    val id = createTopic(RawTitle)
    val imageId = springDB.localTx:
      sql"INSERT INTO images (topic, extension, main) VALUES ($id, 'jpg', false) RETURNING id"
        .map(rs => rs.int(1))
        .single
        .apply()
        .get

    val oldMsg = topicDao.getById(id)
    val form = new EditTopicRequest(msgid = oldMsg, title = RawTitle)
    val newMsg = Topic.fromEditRequest(groupService.getGroup(oldMsg.groupId), oldMsg, form, publish = false)

    val changed = topicService.updateAndCommit(
      newMsg = newMsg,
      oldMsg = oldMsg,
      user = user,
      newTags = None,
      newText = msgbaseDao.getMessageText(id),
      commit = false,
      publish = false,
      changeGroupId = None,
      bonus = 0,
      pollVariants = None,
      multiselect = false,
      editorBonus = Map.empty,
      images = Seq.empty,
      deleteImages = Seq(Image(imageId, id, s"images/$imageId/original.jpg", deleted = false))
    )

    assert(changed, "изменился только набор изображений")

    val deleted = springDB.run:
      sql"SELECT deleted FROM images WHERE id = $imageId".map(rs => rs.boolean(1)).single.apply()
    assertEquals(deleted, Some(true))

    val oldImageSets = springDB.run:
      sql"SELECT oldaddimages::text FROM edit_info WHERE msgid = $id".map(rs => rs.string(1)).list.apply()
    assertEquals(oldImageSets, List(s"{$imageId}"))

  test("commit pays bonus once, repeated commit is rejected without double pay"):
    val id = createTopic(RawTitle)
    val scoreBefore = user.getScore

    def commitTopic(bonus: Int): Unit =
      val oldMsg = topicDao.getById(id)
      val form = new EditTopicRequest(msgid = oldMsg, title = RawTitle)
      val newMsg = Topic.fromEditRequest(groupService.getGroup(oldMsg.groupId), oldMsg, form, publish = false)

      topicService.updateAndCommit(
        newMsg = newMsg,
        oldMsg = oldMsg,
        user = user,
        newTags = None,
        newText = msgbaseDao.getMessageText(id),
        commit = true,
        publish = false,
        changeGroupId = None,
        bonus = bonus,
        pollVariants = None,
        multiselect = false,
        editorBonus = Map.empty,
        images = Seq.empty,
        deleteImages = Seq.empty
      )
      ()
    end commitTopic

    commitTopic(5)

    assert(topicDao.getById(id).commited)
    assertEquals(userService.getUser("maxcom").getScore, scoreBefore + 5)

    intercept[UserErrorException]:
      commitTopic(5)

    assertEquals(userService.getUser("maxcom").getScore, scoreBefore + 5)

  test("uncommit updates lastmod"):
    val id = createTopic(RawTitle)

    springDB.localTx:
      assert(topicDao.commit(topicDao.getById(id), user))
      val committed = topicDao.getById(id)
      // CURRENT_TIMESTAMP внутри транзакции заморожен: commit уже записал то же значение,
      // поэтому для проверки обновления выставляем явно старую дату
      sql"UPDATE topics SET lastmod='2001-01-01' WHERE id = $id".update.apply()

      topicDao.uncommit(committed)

      val after = topicDao.getById(id)
      assert(!after.commited)
      assert(
        after.lastModified.after(Timestamp.valueOf("2001-01-01 00:00:00")),
        "uncommit должен обновлять lastmod на текущее время")
end TopicServiceIntegrationTest
