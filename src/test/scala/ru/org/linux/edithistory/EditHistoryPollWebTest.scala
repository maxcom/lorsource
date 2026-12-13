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
package ru.org.linux.edithistory

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.test.{SpringTestSupport, WebHelper}
import ru.org.linux.user.SimpleIntegrationTestConfiguration

/** Страница истории правок показывает, что правка изменила в опросе: добавленный и удалённый варианты, подпись
  * переименованного и переключённый мультивыбор. Правки проходят через форму топика (edit.jsp).
  */
object EditHistoryPollWebTest:
  private val PollGroup = 19387 // раздел «Голосования» (section 5, votepoll + premoderated)
  private val TestTitle = "EditHistoryPollWebTest опрос"
  private val TestMsg = "текст топика-опроса для EditHistoryPollWebTest"
  private val VariantA = "Ubuntu 24.04"
  private val VariantB = "Fedora"
  private val VariantAdded = "Другое"

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class EditHistoryPollWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import EditHistoryPollWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private case class PollTopic(id: Int, variantIds: List[Int])

  /** Неподтверждённый опрос с вариантами VariantA и VariantB. Автор — тот, кем тест входит (`TestUser`):
    * неподтверждённый опрос в премодерируемом разделе виден и правится автором.
    */
  private def insertPollTopic()(using Transaction): PollTopic =
    val authorId = sql"SELECT id FROM users WHERE nick = ${TestUser}".map(rs => rs.int(1)).single.apply().get

    val topicId = sql"SELECT nextval('s_msgid')".map(rs => rs.int(1)).single.apply().get

    sql"""INSERT INTO topics (groupid, userid, title, url, moderate, postdate, id, linktext, deleted, ua_id, postip, draft, lastmod, allow_anonymous)
          VALUES ($PollGroup, $authorId, $TestTitle, '', 'f', CURRENT_TIMESTAMP, $topicId, '', 'f',
                  create_user_agent('EditHistoryPollWebTest'), '127.0.0.1'::inet, 'f', CURRENT_TIMESTAMP, 'f')"""
      .update
      .apply()

    sql"INSERT INTO msgbase (id, message, markup) VALUES ($topicId, $TestMsg, 'MARKDOWN')".update.apply()

    val voteId = sql"SELECT nextval('vote_id')".map(rs => rs.int(1)).single.apply().get
    sql"INSERT INTO polls (id, multiselect, topic) VALUES ($voteId, false, $topicId)".update.apply()

    val variantIds = List(VariantA, VariantB).map { label =>
      sql"INSERT INTO polls_variants (id, vote, label) VALUES (nextval('votes_id'), $voteId, $label)".update.apply()
      sql"SELECT id FROM polls_variants WHERE vote = $voteId AND label = $label".map(rs => rs.int(1)).single.apply().get
    }

    PollTopic(topicId, variantIds)
  end insertPollTopic

  private def createPollTopic(): PollTopic = springDB.localTx(insertPollTopic())

  private def variantId(topicId: Int, label: String): Int =
    springDB.run:
      sql"""SELECT v.id FROM polls_variants v JOIN polls p ON p.id = v.vote
            WHERE p.topic = $topicId AND v.label = $label""".map(rs => rs.int(1)).single.apply().get

  private def deletePollTopicRows(topicId: Int)(using Transaction): Unit =
    sql"DELETE FROM polls_variants WHERE vote IN (SELECT id FROM polls WHERE topic = $topicId)".update.apply()
    sql"DELETE FROM polls WHERE topic = $topicId".update.apply()
    sql"DELETE FROM user_events WHERE message_id = $topicId".update.apply()
    sql"DELETE FROM tags WHERE msgid = $topicId".update.apply()
    sql"DELETE FROM edit_info WHERE msgid = $topicId".update.apply()
    sql"DELETE FROM msgbase WHERE id = $topicId".update.apply()
    sql"DELETE FROM memories WHERE topic = $topicId".update.apply()
    sql"DELETE FROM topics WHERE id = $topicId".update.apply()
  end deletePollTopicRows

  /** Правит опрос топика, как это делает форма правки: `labels` — подписи существующих вариантов по их id, пустая
    * подпись удаляет вариант; `newVariants` — новые варианты, они встают в конец.
    */
  private def editPoll(
      auth: String,
      topic: PollTopic,
      labels: Seq[(Int, String)],
      newVariants: Seq[String] = Nil,
      multiselect: Boolean = false): Unit =
    // форма правки не даёт править поверх чужой правки: lastEdit — время последней правки из скрытого поля формы
    val form = Jsoup.parse(
      basicRequest
        .cookie(AuthCookie, auth)
        .get(MainUrl.addPath("edit.jsp").addParam("msgid", topic.id.toString))
        .send(backend)
        .body
        .merge,
      MainUrl.toString()
    )

    val response = basicRequest
      .body(
        Map(
          "msgid" -> topic.id.toString,
          "lastEdit" -> Option(form.selectFirst("input[name=lastEdit]")).map(_.attr("value")).getOrElse(""),
          "title" -> TestTitle,
          "msg" -> TestMsg,
          "bonus" -> "0",
          "csrf" -> "csrf"
        ) ++ labels.map((id, label) => s"poll[$id]" -> label) ++
          newVariants.zipWithIndex.map((label, index) => s"newPoll[$index]" -> label) ++
          Option.when(multiselect)("multiselect" -> "true"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("edit.jsp"))
      .send(backend)

    assertEquals(
      response.code,
      StatusCode.Found,
      s"topic edit should redirect to the topic: ${response.body.merge.take(500)}")
  end editPoll

  private def historyPage(auth: String, topicId: Int): Element =
    val response = basicRequest
      .cookie(AuthCookie, auth)
      .get(MainUrl.addPath("polls", "polls", topicId.toString, "history"))
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, s"history should open: ${response.body.merge.take(500)}")

    Jsoup.parse(response.body.merge, MainUrl.toString())
  end historyPage

  /** Строки опроса записи: тип выключенного переключателя и подпись варианта — с отметками, если они есть */
  private def pollLines(message: Element): List[(String, String)] =
    message
      .select(".history-poll > div")
      .asScala
      .toList
      .map: line =>
        val input = line.selectFirst("input")
        val label = line.selectFirst("label")

        assert(input.hasAttr("disabled"), "переключатели опроса в истории выключены")

        val labelHtml = label.childNodes().asScala.filterNot(_.nodeName() == "input").map(_.outerHtml()).mkString.trim

        (input.attr("type"), labelHtml)
  end pollLines

  test("topic history page marks what the edits changed in the poll"):
    val topic = createPollTopic()

    try
      val auth = doLogin()
      val variantA = topic.variantIds(0)
      val variantB = topic.variantIds(1)

      // первая правка добавила вариант
      editPoll(auth, topic, Seq(variantA -> VariantA, variantB -> VariantB), Seq(VariantAdded))
      val variantAdded = variantId(topic.id, VariantAdded)

      // вторая переименовала один вариант, удалила другой и включила мультивыбор. Вариант, не переданный форме,
      // удаляется — поэтому добавленный передаётся с его подписью
      editPoll(
        auth,
        topic,
        Seq(variantA -> "", variantB -> "Fedora KDE", variantAdded -> VariantAdded),
        multiselect = true)

      val doc = historyPage(auth, topic.id)

      val messages = doc.select(".messages .msg").asScala.toList
      assertEquals(messages.size, 3, "two edits and the original version")

      // текст не менялся ни разу: панелей с diff нет, переключатель формата не нужен
      assert(doc.select("pre.history-diff-source").isEmpty, "no edit changed the text")
      assert(doc.selectFirst("#historyButtonBar") == null, "no text diff — no format switch")
      assertEquals(doc.select(".history-note").eachText().asScala.toList, List.fill(2)("Текст не менялся."))

      // вторая правка — самая свежая запись. Удалённый вариант зачёркнут там, где стоял до правки, у переименованного
      // отмечены изменившиеся слова; добавленных вариантов у правки нет
      assertEquals(
        pollLines(messages(0)),
        List(("checkbox", "<del>Ubuntu 24.04</del>"), ("checkbox", "Fedora <ins>KDE</ins>"), ("checkbox", "Другое")))
      assertEquals(
        messages(0).selectFirst(".history-poll-multiselect").html(),
        "Мультивыбор: <del>нет</del> <ins>да</ins>")
      assertEquals(messages(0).select(".history-poll del").size, 2, "the removed variant and the switched multiselect")
      assertEquals(messages(0).select(".history-poll ins").size, 2, "the new word of the label and the multiselect")

      // первая правка добавила вариант: он отмечен после вариантов, которые были до правки
      assertEquals(
        pollLines(messages(1)),
        List(("radio", "Ubuntu 24.04"), ("radio", "Fedora"), ("radio", "<ins>Другое</ins>")))
      assert(messages(1).selectFirst(".history-poll-multiselect") == null, "the edit did not switch multiselect")
      assertEquals(messages(1).select(".history-poll del, .history-poll ins").size, 1)

      // исходная версия — опрос без отметок
      assertEquals(pollLines(messages(2)), List(("radio", "Ubuntu 24.04"), ("radio", "Fedora")))
      assert(messages(2).select(".history-poll del, .history-poll ins").isEmpty, "the original version has no marks")

      // отметки рисует сервер: легенда объясняет их и без JavaScript
      assertEquals(
        doc.select(".history-legend .history-swatch").eachText().asScala.toList,
        List("- удалено", "+ добавлено"))
    finally
      springDB.localTx(deletePollTopicRows(topic.id))
    end try
end EditHistoryPollWebTest
