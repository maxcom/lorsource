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

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.jsoup.Jsoup
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{StatusCode, Uri}

import ru.org.linux.section.Section
import ru.org.linux.test.{DemoDb, WebHelper}
import ru.org.linux.user.UserService
import ru.org.linux.warning.WarningService.TopicMaxWarnings

/** Шаблон user-topics.jsp по HTTP: интеграционные тесты контроллера JSP не рендерят, а ссылка «следующие» рисуется в
  * нём. Избранное взято за пример списка: тема в него добавляется одним запросом, топиков для целой страницы не нужно.
  */
class UserTopicListControllerWebTest extends FunSuite with WebHelper:
  import UserTopicListControllerWebTest.*

  private def addFavorite(auth: String, msgid: Int): Int =
    val response = basicRequest
      .body(Map("add" -> "add", "msgid" -> msgid.toString, "watch" -> "false"))
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath("memories.jsp"))
      .send(backend)

    val body = response.body.merge

    assertEquals(response.code, StatusCode.Ok, s"body: $body")

    "\"id\"\\s*:\\s*(\\d+)"
      .r
      .findFirstMatchIn(body)
      .map(_.group(1).toInt)
      .getOrElse(fail(s"в ответе нет id записи избранного: $body"))

  private def removeFavorite(auth: String, id: Int): Unit =
    val response = basicRequest
      .body(Map("remove" -> "remove", "id" -> id.toString))
      .cookie(AuthCookie, auth)
      .post(MainUrl.addPath("memories.jsp"))
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, s"body: ${response.body.merge}")

  private def get(path: Uri): String =
    val response = basicRequest.get(path).send(backend)

    assertEquals(response.code, StatusCode.Ok, s"body: ${response.body.merge}")

    response.body.merge

  private def favoritesPage(nick: String, offset: Option[Int] = None): String =
    get(MainUrl.addPath("people", nick, "favs").addParams(offset.map("offset" -> _.toString).toSeq*))

  private def topicsPage(nick: String, offset: Option[Int] = None): String =
    get(MainUrl.addPath("people", nick).addParams(offset.map("offset" -> _.toString).toSeq*))

  /** Тем на странице — по элементам `article`, в которые news.tag выводит каждую тему */
  private def topicsOn(page: String): Int = Jsoup.parse(page).select("article").size()

  /** Ссылки блока листания — текст → адрес; блок пуст, когда страница единственная */
  private def navigation(page: String): Map[String, String] =
    Jsoup.parse(page).select("table.nav a").asScala.map(a => a.text() -> a.attr("href")).toMap

  test("заполненная последняя страница избранного — без ссылки «следующие»; тема сверх неё — ссылка есть"):
    val nick = DemoDb.PlainUserWithoutFavorites
    val auth = doLogin(nick)
    val added = mutable.ArrayBuffer[Int]()

    try
      ForumTopics
        .take(PageSize)
        .foreach: msgid =>
          added += addFavorite(auth, msgid)

      val lastFullPage = favoritesPage(nick)
      assertEquals(topicsOn(lastFullPage), PageSize)
      assertEquals(
        navigation(lastFullPage),
        Map.empty[String, String],
        "заполненная страница — последняя, ссылок листания на ней быть не должно")

      added += addFavorite(auth, ForumTopics(PageSize))

      val firstOfTwo = favoritesPage(nick)
      assertEquals(topicsOn(firstOfTwo), PageSize)
      assertEquals(navigation(firstOfTwo), Map("следующие →" -> s"/people/$nick/favs?offset=$PageSize"))

      val second = favoritesPage(nick, offset = Some(PageSize))
      assertEquals(topicsOn(second), 1)
      assertEquals(navigation(second), Map("← предыдущие" -> s"/people/$nick/favs"))
    finally
      added.foreach(removeFavorite(auth, _))
    end try

  test("ссылки листания списка тем не начинаются с пустого параметра — фильтра раздела нет"):
    val author = MostTopicsAuthor

    assume(
      author.total > PageSize,
      s"в тестовой базе нет автора больше чем со страницей тем: больше всего у ${author.nick} — ${author.total}")

    assertEquals(navigation(topicsPage(author.nick)), Map("следующие →" -> s"/people/${author.nick}/?offset=$PageSize"))

    // со второй страницы назад ведёт «предыдущие» — на первую, без параметров
    val next =
      if author.total > 2 * PageSize then
        Map("следующие →" -> s"/people/${author.nick}/?offset=${2 * PageSize}")
      else
        Map.empty[String, String]

    assertEquals(
      navigation(topicsPage(author.nick, offset = Some(PageSize))),
      Map("← предыдущие" -> s"/people/${author.nick}/") ++ next)
end UserTopicListControllerWebTest

object UserTopicListControllerWebTest:
  private val PageSize = TopicListService.TopicsPerPage

  private case class Author(nick: String, total: Int)

  /** Публичные темы форума: их тест добавляет в избранное — по одной теме на страницу не хватит */
  private lazy val ForumTopics: Seq[Int] =
    val topics = DemoDb.run:
      sql"""SELECT t.id FROM topics t
            JOIN groups g ON g.id = t.groupid
            WHERE g.section = ${Section.Forum} AND NOT t.deleted AND NOT t.draft
              AND t.open_warnings <= $TopicMaxWarnings
            ORDER BY t.id
            LIMIT ${PageSize + 1}""".map(rs => rs.int("id")).list.apply()

    if topics.sizeIs > PageSize then
      topics
    else
      throw new AssertionError("в тестовой базе мало публичных тем форума")

  /** Автор, у которого больше всего видимых тем, и сколько их */
  private lazy val MostTopicsAuthor: Author =
    val nick = DemoDb.run:
      sql"""SELECT u.nick
            FROM topics t
              JOIN users u ON u.id = t.userid
            WHERE NOT t.deleted AND NOT t.draft AND NOT u.blocked AND u.id <> ${UserService.AnonymousUserId}
              AND t.open_warnings <= $TopicMaxWarnings
            GROUP BY u.nick
            ORDER BY count(*) DESC
            LIMIT 1"""
        .map(rs => rs.string("nick"))
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет автора с темами"))

    val total = DemoDb.run:
      sql"""SELECT count(*)
            FROM topics t
              JOIN users u ON u.id = t.userid
            WHERE u.nick = $nick AND NOT t.deleted AND NOT t.draft AND t.open_warnings <= $TopicMaxWarnings"""
        .map(rs => rs.long(1))
        .single
        .apply()
        .get

    Author(nick, total.toInt)
  end MostTopicsAuthor
end UserTopicListControllerWebTest
