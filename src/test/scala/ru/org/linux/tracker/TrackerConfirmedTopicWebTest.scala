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
package ru.org.linux.tracker

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{StatusCode, Uri}

import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.Section
import ru.org.linux.test.{DemoDb, SpringTestSupport, WebHelper}
import ru.org.linux.user.SimpleIntegrationTestConfiguration

/** Подтверждённый топик без свежих комментариев стоит в трекере и в «Активных» темах группы форума по дате
  * подтверждения. В «Последнем сообщении» такой строки выводится «подтверждён» вместо ника автора топика;
  * неподтверждённый топик датирован созданием, и выводится его автор. Проверяются оба шаблона — карточки и таблица:
  * таблицу включает настройка профиля модератора `oldTracker`.
  */
object TrackerConfirmedTopicWebTest:
  private val TestTitle = "TrackerConfirmedTopicWebTest"
  private val TestMsg = "текст топика для TrackerConfirmedTopicWebTest"
  private val ModeratorNick = "svu"
  private val CommitedLabel = "подтверждён"

  /** Группа раздела «Новости»: раздел премодерируемый, топик в нём подтверждают и переносят в форум */
  lazy val NewsGroup: Int =
    DemoDb.run:
      sql"SELECT min(id) FROM groups WHERE section = ${Section.News}".map(rs => rs.int(1)).single.apply().get

  /** Группа раздела «Форум»: «Активные» темы есть только у групп форума */
  lazy val ForumGroup: Int =
    DemoDb.run:
      sql"SELECT min(id) FROM groups WHERE section = ${Section.Forum}".map(rs => rs.int(1)).single.apply().get
end TrackerConfirmedTopicWebTest

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class TrackerConfirmedTopicWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import TrackerConfirmedTopicWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Неподтверждённая новость, написанная `TestUser` */
  private def insertNewsTopic(title: String)(using Transaction): Int =
    val authorId = sql"SELECT id FROM users WHERE nick = ${TestUser}".map(rs => rs.int(1)).single.apply().get

    val topicId = sql"SELECT nextval('s_msgid')".map(rs => rs.int(1)).single.apply().get

    sql"""INSERT INTO topics (groupid, userid, title, url, moderate, postdate, id, linktext, deleted, ua_id, postip, draft, lastmod, allow_anonymous)
          VALUES ($NewsGroup, $authorId, $title, '', 'f', CURRENT_TIMESTAMP, $topicId, '', 'f',
                  create_user_agent('TrackerConfirmedTopicWebTest'), '127.0.0.1'::inet, 'f', CURRENT_TIMESTAMP, 'f')"""
      .update
      .apply()

    sql"INSERT INTO msgbase (id, message, markup) VALUES ($topicId, $TestMsg, 'MARKDOWN')".update.apply()

    topicId
  end insertNewsTopic

  /** Удаляет топик со всеми следами теста. Счётчик непрочитанных автора вырос триггером при вставке уведомлений о
    * подтверждении и переносе — пересчитывается. Бонус за подтверждение нулевой, счёт автора не менялся.
    */
  private def deleteTopicRows(topicId: Int)(using Transaction): Unit =
    sql"DELETE FROM user_events WHERE message_id = $topicId".update.apply()
    sql"DELETE FROM topic_users_notified WHERE topic = $topicId".update.apply()
    sql"DELETE FROM edit_info WHERE msgid = $topicId".update.apply()
    sql"DELETE FROM del_info WHERE msgid = $topicId".update.apply()
    sql"DELETE FROM msgbase WHERE id = $topicId".update.apply()
    sql"DELETE FROM memories WHERE topic = $topicId".update.apply()
    sql"DELETE FROM topics WHERE id = $topicId".update.apply()

    sql"""UPDATE users
          SET unread_events = (SELECT count(*) FROM user_events WHERE unread AND userid = users.id)
          WHERE id = (SELECT id FROM users WHERE nick = ${TestUser})""".update.apply()
  end deleteTopicRows

  /** Настройки пользователя в `user_settings` как есть; `None` — строки нет */
  private def readSettings(userId: Int)(using Transaction): Option[String] =
    sql"SELECT settings::text FROM user_settings WHERE id = $userId".map(rs => rs.string(1)).single.apply()

  /** Старый шаблон трекера — таблица вместо карточек */
  private def enableOldTracker(userId: Int)(using Transaction): Unit =
    val updated = sql"UPDATE user_settings SET settings = settings || 'oldTracker=>true' WHERE id = $userId"
      .update
      .apply()

    if updated == 0 then
      sql"INSERT INTO user_settings (id, settings) VALUES ($userId, 'oldTracker=>true')".update.apply()

  private def restoreSettings(userId: Int, settings: Option[String])(using Transaction): Unit =
    settings match
      case Some(saved) =>
        sql"UPDATE user_settings SET settings = $saved::hstore WHERE id = $userId".update.apply()
      case None =>
        sql"DELETE FROM user_settings WHERE id = $userId".update.apply()

  private def post(auth: String, path: String, params: (String, String)*): Response[Either[String, String]] =
    basicRequest
      .body(params.toMap)
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath(path))
      .send(backend)
  end post

  private def get(auth: String, url: Uri): String =
    val response = basicRequest.cookie(AuthCookie, auth).get(url).send(backend)

    assertEquals(response.code, StatusCode.Ok, s"GET $url")

    response.body.merge
  end get

  /** POST edit.jsp — как форма редактирования; при `commit` отправляется и кнопка подтверждения, с нулевым бонусом */
  private def postEdit(auth: String, topicId: Int, title: String, commit: Boolean): Response[Either[String, String]] =
    val params =
      Seq("msgid" -> topicId.toString, "title" -> title, "msg" -> TestMsg) ++
        Option.when(commit)(Seq("commit" -> "Подтвердить", "bonus" -> "0")).getOrElse(Seq.empty)

    post(auth, "edit.jsp", params*)
  end postEdit

  private def assertRedirected(response: Response[Either[String, String]], what: String): Unit =
    assertEquals(response.code, StatusCode.Found, s"$what: status ${response.code}, body: ${response.body.merge}")

  private def tracker(moderatorAuth: String): String = get(moderatorAuth, uri"${MainUrl}tracker?filter=all")

  /** «Активные» темы групп форума — та же выборка, что в трекере */
  private lazy val activeTopicsUrl: Uri =
    val urlName = DemoDb.run:
      sql"SELECT urlname FROM groups WHERE id = $ForumGroup".map(rs => rs.string(1)).single.apply().get

    uri"${MainUrl}forum/$urlName/?lastmod=true"

  /** Строка топика: карточка нового шаблона (`.tracker-item`, на странице группы — `.group-item`) или строка таблицы
    * старого
    */
  private def topicRow(html: String, title: String): Option[Element] =
    Jsoup
      .parse(html)
      .select(".tracker-item, .group-item, .message-table tbody tr")
      .asScala
      .find(_.text().contains(title))

  private def requireRow(html: String, title: String): Element =
    topicRow(html, title).getOrElse(fail(s"топика «$title» нет на странице:\n$html"))

  /** «Последнее сообщение» строки без даты: ник того, кто его оставил, либо «подтверждён» */
  private def lastEvent(row: Element): String =
    val cell = row.select(".tracker-last, td.dateinterval").first()
    cell.select("time").remove()
    cell.text()

  /** Строка подтверждённого топика датирована подтверждением: «подтверждён», а не ник автора */
  private def assertCommitedRow(html: String, title: String, oldTemplate: Boolean): Unit =
    val template =
      if oldTemplate then
        "старый шаблон"
      else
        "новый шаблон"
    val expectedTag =
      if oldTemplate then
        "tr"
      else
        "a"

    val row = requireRow(html, title)
    assertEquals(row.tagName(), expectedTag, s"$template не рендерится: строка топика — не $expectedTag")

    val last = lastEvent(row)
    assert(last.contains(CommitedLabel), s"$template: строка не помечена как подтверждённая: $last")
    assert(!last.contains(TestUser), s"$template: ник автора вместо «подтверждён»: $last")
  end assertCommitedRow

  test("подтверждённый топик — «подтверждён» вместо автора в «Последнем сообщении»"):
    val title = s"$TestTitle ${System.nanoTime()}"
    val topicId = springDB.localTx(insertNewsTopic(title))

    try
      val moderatorAuth = doLogin(ModeratorNick, TestPassword)

      val before = lastEvent(requireRow(tracker(moderatorAuth), title))
      assert(before.contains(TestUser), s"неподтверждённый топик датирован созданием — выводится автор: $before")
      assert(!before.contains(CommitedLabel), s"неподтверждённый топик помечен как подтверждённый: $before")

      assertRedirected(postEdit(moderatorAuth, topicId, title, commit = true), "подтверждение")

      // подтверждённый топик переносится в форум с тем же commitdate — им датирована строка и в «Активных» темах группы
      assertRedirected(
        post(moderatorAuth, "mt.jsp", "msgid" -> topicId.toString, "moveto" -> ForumGroup.toString),
        "перенос")

      assertCommitedRow(tracker(moderatorAuth), title, oldTemplate = false)
      assertCommitedRow(get(moderatorAuth, activeTopicsUrl), title, oldTemplate = false)

      val moderatorId = DemoDb.run:
        sql"SELECT id FROM users WHERE nick = $ModeratorNick".map(rs => rs.int(1)).single.apply().get
      val savedSettings = springDB.localTx(readSettings(moderatorId))

      springDB.localTx(enableOldTracker(moderatorId))
      try
        assertCommitedRow(tracker(moderatorAuth), title, oldTemplate = true)
        assertCommitedRow(get(moderatorAuth, activeTopicsUrl), title, oldTemplate = true)
      finally
        springDB.localTx(restoreSettings(moderatorId, savedSettings))
      end try
    finally
      springDB.localTx(deleteTopicRows(topicId))
    end try
end TrackerConfirmedTopicWebTest
