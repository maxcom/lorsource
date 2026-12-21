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

import java.io.File

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*

import ru.org.linux.group.Group
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.test.{SpringTestSupport, WebHelper}
import ru.org.linux.user.SimpleIntegrationTestConfiguration

/** Предупреждение о правилах на странице топика, удалённого модератором (TopicController: showModerationNote). Его
  * видит только автор и только в постмодерируемом разделе: в премодерируемом удаление — это отказ в публикации, а не
  * нарушение правил. Самоудаление и черновики (они не публиковались) предупреждения не получают. Текст предупреждения —
  * tags/moderation-note.tag.
  */
object DeletedTopicModerationNoteWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestTitle = "Deleted Topic Moderation Note Web Test"
  private val DraftText = "черновик для DeletedTopicModerationNoteWebTest"
  private val Note = "Ваше сообщение было удалено модератором"

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class DeletedTopicModerationNoteWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import DeletedTopicModerationNoteWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private val image = new File(GalleryImage)

  /** Подтверждает топик, как это делает модератор премодерируемого раздела: такой топик удаляют уже после публикации —
    * как в форуме.
    */
  private def commitAsModerator(topicId: Int): Unit =
    springDB.localTx:
      sql"""UPDATE topics SET moderate = 't', commitby = (SELECT id FROM users WHERE nick = 'maxcom'),
            commitdate = CURRENT_TIMESTAMP, lastmod = CURRENT_TIMESTAMP WHERE id = $topicId""".update.apply()

  test("форум: у существующего топика предупреждения нет"):
    val auth = doLogin()

    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try
      // контроль для остальных тестов: текст предупреждения появляется на странице только из-за удаления модератором
      assert(!topicPage(auth, topicId).contains(Note), "у существующего топика предупреждения нет")
    finally
      // самоудаление не попадает в дневной лимит автора — и тогда, когда проверка упала
      deleteTopic(auth, topicId)

  test("форум: предупреждение видит автор удалённого модератором топика, а модератор — нет"):
    val auth = doLogin()
    val moderatorAuth = doLogin("maxcom", "passwd")

    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try
      deleteTopic(moderatorAuth, topicId)

      assert(topicPage(auth, topicId).contains(Note), "автор должен видеть предупреждение")
      assert(!topicPage(moderatorAuth, topicId).contains(Note), "модератор не должен видеть предупреждение")
    finally
      springDB.localTx(markDeletedByAuthor(topicId))

  test("форум: топик, удалённый автором или не опубликованный (черновик), предупреждения не получает"):
    val auth = doLogin()
    val moderatorAuth = doLogin("maxcom", "passwd")

    val ownTopicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)
    val draftId = createDraft(auth, TestGroup, TestTitle, DraftText).fold(v => fail(v), identity)

    deleteTopic(auth, ownTopicId)
    deleteTopic(moderatorAuth, draftId)

    assert(!topicPage(auth, ownTopicId).contains(Note), "самоудаление — не действие модератора")
    assert(!topicPage(auth, draftId).contains(Note), "черновик не публиковался")

  test("галерея (премодерируемый раздел): предупреждения нет ни у отклонённого, ни у подтверждённого топика"):
    val auth = doLogin()
    val moderatorAuth = doLogin("maxcom", "passwd")

    // неподтверждённый топик модератор отклоняет, подтверждённый — удаляет уже после публикации
    val rejectedId = createGalleryTopic(auth, TestTitle, image)
    val publishedId = createGalleryTopic(auth, TestTitle, image)

    commitAsModerator(publishedId)

    try
      deleteTopic(moderatorAuth, rejectedId)
      deleteTopic(moderatorAuth, publishedId)

      assert(!topicPage(auth, rejectedId).contains(Note), "отклонённый топик не публиковался")
      assert(!topicPage(auth, publishedId).contains(Note), "в премодерируемом разделе предупреждения нет")
    finally
      springDB.localTx:
        markDeletedByAuthor(rejectedId)
        markDeletedByAuthor(publishedId)
end DeletedTopicModerationNoteWebTest
