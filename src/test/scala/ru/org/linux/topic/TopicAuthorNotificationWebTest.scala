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

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{StatusCode, Uri}

import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.Section
import ru.org.linux.test.{DemoDb, SpringTestSupport, WebHelper}
import ru.org.linux.user.SimpleIntegrationTestConfiguration

/** Событие TOPIC — действия модератора и корректора с топиком автора: подтверждение, отмена подтверждения, правка,
  * перенос, восстановление. Проверяются страница уведомлений автора (новый шаблон), счётчик непрочитанных, фильтр «мои
  * топики» и старый шаблон (администратор смотрит чужие уведомления). О собственной правке автор не узнаёт.
  */
object TopicAuthorNotificationWebTest:
  private val TestTitle = "TopicAuthorNotificationWebTest"
  private val TestMsg = "текст топика для TopicAuthorNotificationWebTest"
  private val EditedMsg = "отредактированный текст для TopicAuthorNotificationWebTest"
  private val ActionIconTitle = "Изменения вашего топика"
  private val ModeratorNick = "svu"
  private val AdminNick = "maxcom"
  private val Bonus = 5
  private val DeleteReason = "тестовое удаление"

  /** Группа раздела «Новости»: раздел премодерируемый, топик в нём подтверждают, возвращают в неподтверждённые, удаляют
    * и восстанавливают, а модератор переносит его в форум.
    */
  lazy val NewsGroup: Int =
    DemoDb.run:
      sql"SELECT min(id) FROM groups WHERE section = ${Section.News}".map(rs => rs.int(1)).single.apply().get

  lazy val ForumGroup: Int =
    DemoDb.run:
      sql"SELECT min(id) FROM groups WHERE section = ${Section.Forum}".map(rs => rs.int(1)).single.apply().get

  /** «Раздел: Группа» — место топика в тексте уведомления о переносе */
  private def place(groupId: Int): String =
    DemoDb.run:
      sql"""SELECT s.name || ': ' || g.title FROM groups g JOIN sections s ON s.id = g.section WHERE g.id = $groupId"""
        .map(rs => rs.string(1))
        .single
        .apply()
        .get

  lazy val MovedMessage: String = s"Топик перенесён из «${place(NewsGroup)}» в «${place(ForumGroup)}»"
end TopicAuthorNotificationWebTest

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class TopicAuthorNotificationWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import TopicAuthorNotificationWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Неподтверждённая новость, написанная `TestUser`: автор — тот, кем тест входит по умолчанию */
  private def insertNewsTopic(title: String)(using Transaction): Int =
    val authorId = sql"SELECT id FROM users WHERE nick = ${TestUser}".map(rs => rs.int(1)).single.apply().get

    val topicId = sql"SELECT nextval('s_msgid')".map(rs => rs.int(1)).single.apply().get

    sql"""INSERT INTO topics (groupid, userid, title, url, moderate, postdate, id, linktext, deleted, ua_id, postip, draft, lastmod, allow_anonymous)
          VALUES ($NewsGroup, $authorId, $title, '', 'f', CURRENT_TIMESTAMP, $topicId, '', 'f',
                  create_user_agent('TopicAuthorNotificationWebTest'), '127.0.0.1'::inet, 'f', CURRENT_TIMESTAMP, 'f')"""
      .update
      .apply()

    sql"INSERT INTO msgbase (id, message, markup) VALUES ($topicId, $TestMsg, 'MARKDOWN')".update.apply()

    topicId
  end insertNewsTopic

  /** Удаляет топик со всеми следами теста. Счётчик непрочитанных автора вырос триггером при вставке уведомлений, а
    * `paidBonus` — бонус за подтверждение, выплаченный по-настоящему: то и другое возвращается.
    */
  private def deleteTopicRows(topicId: Int, paidBonus: Int = 0)(using Transaction): Unit =
    sql"DELETE FROM user_events WHERE message_id = $topicId".update.apply()
    sql"DELETE FROM topic_users_notified WHERE topic = $topicId".update.apply()
    sql"DELETE FROM edit_info WHERE msgid = $topicId".update.apply()
    sql"DELETE FROM del_info WHERE msgid = $topicId".update.apply()
    sql"DELETE FROM msgbase WHERE id = $topicId".update.apply()
    sql"DELETE FROM memories WHERE topic = $topicId".update.apply()
    sql"DELETE FROM topics WHERE id = $topicId".update.apply()

    sql"""UPDATE users
          SET score = score - $paidBonus,
              unread_events = (SELECT count(*) FROM user_events WHERE unread AND userid = users.id)
          WHERE id = (SELECT id FROM users WHERE nick = ${TestUser})""".update.apply()
  end deleteTopicRows

  private def post(auth: String, path: String, params: (String, String)*): Response[Either[String, String]] =
    basicRequest
      .body(params.toMap)
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath(path))
      .send(backend)
  end post

  private def get(auth: String, url: Uri): String =
    val response = basicRequest.cookie(AuthCookie, auth).get(url).send(backend)

    assertEquals(response.code, StatusCode.Ok, s"GET $url")

    response.body.merge
  end get

  private def unreadCount(auth: String): Int = get(auth, uri"${MainUrl}notifications-count").trim.toInt

  /** Строка уведомления о топике с таким заголовком и таким текстом: в новом шаблоне (`.notifications-item`) и в старом
    * (строка таблицы).
    */
  private def notificationRow(html: String, title: String, message: String): Option[Element] =
    Jsoup
      .parse(html)
      .select(".notifications-item, .message-table tr")
      .asScala
      .find(row => row.text().contains(title) && row.text().contains(message))

  private def notifications(auth: String, filter: String = "all"): String =
    get(auth, uri"${MainUrl}notifications?filter=$filter")

  private def requireRow(html: String, title: String, message: String): Element =
    notificationRow(html, title, message).getOrElse(fail(s"уведомления «$message» нет на странице:\n$html"))

  /** В строке — значок изменений топика и ник того, кто сделал действие */
  private def assertActionRow(row: Element, actedBy: String): Unit =
    assert(row.select(s"[title='$ActionIconTitle']").asScala.nonEmpty, "нет значка изменений топика")
    assert(row.text().contains(actedBy), s"не назван тот, кто сделал действие ($actedBy): ${row.text()}")

  /** Событие TOPIC попадает в фильтр «мои топики» и не попадает в фильтр «ответы» */
  private def assertTopicFilter(auth: String, title: String, message: String): Unit =
    assert(
      notificationRow(notifications(auth, "topic"), title, message).isDefined,
      "событие не попадает в фильтр «мои топики»")
    assert(
      notificationRow(notifications(auth, "answers"), title, message).isEmpty,
      "событие о топике попало в фильтр «ответы»")

  private def assertRedirected(response: Response[Either[String, String]], what: String): Unit =
    assertEquals(response.code, StatusCode.Found, s"$what: status ${response.code}, body: ${response.body.merge}")

  /** POST edit.jsp — как форма редактирования; при `commit` отправляется и кнопка подтверждения */
  private def postEdit(
      auth: String,
      topicId: Int,
      title: String,
      msg: String,
      commit: Boolean = false,
      lastEdit: Option[String] = None): Response[Either[String, String]] =
    val params =
      Seq("msgid" -> topicId.toString, "title" -> title, "msg" -> msg, "csrf" -> "csrf") ++
        Option.when(commit)(Seq("commit" -> "Подтвердить", "bonus" -> Bonus.toString)).getOrElse(Seq.empty) ++
        lastEdit.map("lastEdit" -> _)

    post(auth, "edit.jsp", params*)
  end postEdit

  test("подтверждение, отмена подтверждения и правка модератором — в уведомлениях автора"):
    val title = s"$TestTitle модератор ${System.nanoTime()}"
    val topicId = springDB.localTx(insertNewsTopic(title))

    try
      val authorAuth = doLogin()
      val moderatorAuth = doLogin(ModeratorNick, TestPassword)
      val unreadBefore = unreadCount(authorAuth)

      val committedMessage = s"Топик подтверждён, бонус +$Bonus"

      assertRedirected(postEdit(moderatorAuth, topicId, title, TestMsg, commit = true), "подтверждение")

      assertEquals(unreadCount(authorAuth), unreadBefore + 1, "уведомление о подтверждении не пришло")

      val committedRow = requireRow(notifications(authorAuth), title, committedMessage)
      assert(committedRow.hasClass("notifications-item"), "свои уведомления рендерятся новым шаблоном")
      assertActionRow(committedRow, ModeratorNick)

      val uncommitted = post(moderatorAuth, "uncommit.jsp", "msgid" -> topicId.toString, "csrf" -> "csrf")
      assertEquals(uncommitted.code, StatusCode.Ok, s"отмена подтверждения: body: ${uncommitted.body.merge}")

      val uncommittedMessage = "Подтверждение топика отменено"
      assertActionRow(requireRow(notifications(authorAuth), title, uncommittedMessage), ModeratorNick)

      assertRedirected(postEdit(moderatorAuth, topicId, title, EditedMsg), "правка модератором")

      val editedMessage = "Топик отредактирован"
      assertActionRow(requireRow(notifications(authorAuth), title, editedMessage), ModeratorNick)
      assertEquals(unreadCount(authorAuth), unreadBefore + 3, "три действия — три непрочитанных уведомления")

      assertTopicFilter(authorAuth, title, committedMessage)

      // старый шаблон: администратор смотрит уведомления автора
      val oldDesignRow = requireRow(
        get(doLogin(AdminNick, TestPassword), uri"${MainUrl}show-replies.jsp?nick=$TestUser"),
        title,
        editedMessage)
      assert(oldDesignRow.tagName() == "tr", "чужие уведомления рендерятся старым шаблоном — строкой таблицы")
      assertActionRow(oldDesignRow, ModeratorNick)
    finally
      springDB.localTx(deleteTopicRows(topicId, paidBonus = Bonus))
    end try

  test("правка топика автором его не уведомляет"):
    val title = s"$TestTitle своя правка ${System.nanoTime()}"
    val topicId = springDB.localTx(insertNewsTopic(title))

    try
      val authorAuth = doLogin()
      val moderatorAuth = doLogin(ModeratorNick, TestPassword)

      assertRedirected(postEdit(moderatorAuth, topicId, title, EditedMsg), "правка модератором")

      val unreadBefore = unreadCount(authorAuth)

      // после чужой правки форма требует lastEdit — дату последнего исправления
      val editForm = Jsoup.parse(get(authorAuth, uri"${MainUrl}edit.jsp?msgid=$topicId"))
      val lastEdit = editForm.select("input[name=lastEdit]").attr("value")
      assert(lastEdit.nonEmpty, "в форме правки нет даты последнего исправления")

      assertRedirected(
        postEdit(authorAuth, topicId, title, s"$EditedMsg (дополнено автором)", lastEdit = Some(lastEdit)),
        "правка автором")

      assertEquals(unreadCount(authorAuth), unreadBefore, "о собственной правке пришло уведомление")
      // уведомление о правке осталось одно — о правке модератора
      val editRows = Jsoup
        .parse(notifications(authorAuth))
        .select(".notifications-item")
        .asScala
        .count: row =>
          row.text().contains(title) && row.text().contains("Топик отредактирован")

      assertEquals(editRows, 1, "о собственной правке автора появилось второе уведомление")
    finally
      springDB.localTx(deleteTopicRows(topicId))
    end try

  test("правка корректором — в уведомлениях автора"):
    val title = s"$TestTitle корректор ${System.nanoTime()}"
    val topicId = springDB.localTx(insertNewsTopic(title))

    try
      val authorAuth = doLogin()
      val corrector = DemoDb.Corrector
      val correctorAuth = doLogin(corrector, TestPassword)
      val unreadBefore = unreadCount(authorAuth)

      assertRedirected(postEdit(correctorAuth, topicId, title, EditedMsg), "правка корректором")

      assertEquals(unreadCount(authorAuth), unreadBefore + 1, "уведомление о правке корректором не пришло")
      assertActionRow(requireRow(notifications(authorAuth), title, "Топик отредактирован"), corrector)
    finally
      springDB.localTx(deleteTopicRows(topicId))

  test("перенос топика модератором — в уведомлениях автора с разделом и группой до и после"):
    val title = s"$TestTitle перенос ${System.nanoTime()}"
    val topicId = springDB.localTx(insertNewsTopic(title))

    try
      val authorAuth = doLogin()
      val moderatorAuth = doLogin(ModeratorNick, TestPassword)
      val unreadBefore = unreadCount(authorAuth)

      val moved = post(
        moderatorAuth,
        "mt.jsp",
        "msgid" -> topicId.toString,
        "moveto" -> ForumGroup.toString,
        "csrf" -> "csrf")
      assertRedirected(moved, "перенос")

      assertEquals(unreadCount(authorAuth), unreadBefore + 1, "уведомление о переносе не пришло")

      val row = requireRow(notifications(authorAuth), title, MovedMessage)
      assertActionRow(row, ModeratorNick)
    finally
      springDB.localTx(deleteTopicRows(topicId))
    end try

  test("удаление и восстановление топика модератором — два уведомления автору"):
    val title = s"$TestTitle восстановление ${System.nanoTime()}"
    val topicId = springDB.localTx(insertNewsTopic(title))

    try
      val authorAuth = doLogin()
      val moderatorAuth = doLogin(ModeratorNick, TestPassword)
      val unreadBefore = unreadCount(authorAuth)

      deleteTopic(moderatorAuth, topicId, reason = DeleteReason)

      assertEquals(unreadCount(authorAuth), unreadBefore + 1, "уведомление об удалении не пришло")
      assert(
        notificationRow(notifications(authorAuth), title, DeleteReason).isDefined,
        "уведомление об удалении с причиной")

      val restored = post(moderatorAuth, "undelete", "msgid" -> topicId.toString, "csrf" -> "csrf")
      assertEquals(restored.code, StatusCode.Ok, s"восстановление: body: ${restored.body.merge}")

      assertEquals(unreadCount(authorAuth), unreadBefore + 2, "уведомление о восстановлении не пришло")
      assertActionRow(requireRow(notifications(authorAuth), title, "Топик восстановлен"), ModeratorNick)
    finally
      springDB.localTx(deleteTopicRows(topicId))
end TopicAuthorNotificationWebTest
