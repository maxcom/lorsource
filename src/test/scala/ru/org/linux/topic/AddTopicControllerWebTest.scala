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
import org.jsoup.Jsoup
import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.group.Group
import ru.org.linux.section.Section
import ru.org.linux.test.WebHelper
import sttp.client4.*
import sttp.model.StatusCode

import scala.jdk.CollectionConverters._

object AddTopicControllerWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestGroupNews = 2
  private val TestTitle = "Test Title"

  /** Значения `group`, из которых группа не получается: параметра нет, не число, несуществующий id (Int.MaxValue не
    * может достаться группе: последовательность integer переполнится раньше)
    */
  private val BadGroups: Seq[Option[String]] = Seq(None, Some("not-a-number"), Some(Int.MaxValue.toString))
  private val GroupNotSet = "Группа не задана"

class AddTopicControllerWebTest extends FunSuite with WebHelper:
  import AddTopicControllerWebTest.*

  private def assertBadRequest(response: Response[Either[String, String]], group: Option[String]): Unit =
    assertEquals(response.code, StatusCode.BadRequest, s"status code ($group)")

    val doc = Jsoup.parse(response.body.merge, MainUrl.toString())
    assert(doc.text().contains("некорректные"), s"$group: unexpected body: ${doc.text().take(200)}")

  authorized().test("post form opens and has CSRF"): auth =>
    val response = basicRequest
      .get(uri"${MainUrl}add.jsp?group=${TestGroup}")
      .cookie(AuthCookie, auth)
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select("input[name=csrf]").asScala.nonEmpty, "csrf input should exist")

  authorized().test("post action rejects request without CSRF"): auth =>
    val response = basicRequest
      .body(Map(
        "section" -> Section.Forum.toString,
        "group" -> TestGroup.toString))
      .post(MainUrl.addPath("add.jsp"))
      .cookie(AuthCookie, auth)
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, MainUrl.toString())

    assert(doc.select("#messageForm").asScala.nonEmpty, "message form should exist")
    assert(doc.select(".error").asScala.nonEmpty, "error should exist")
    assert(doc.select("input[name=csrf]").asScala.nonEmpty, "csrf input should exist")

  test("POST add.jsp with bad group answers 400 instead of NPE"):
    BadGroups.foreach { group =>
      val response = basicRequest
        .body(group.fold(Map.empty[String, String])(g => Map("group" -> g)) + ("title" -> TestTitle))
        .post(MainUrl.addPath("add.jsp"))
        .send(backend)

      assertBadRequest(response, group)

      val doc = Jsoup.parse(response.body.merge, MainUrl.toString())
      assert(doc.select("h1").text().contains(GroupNotSet), s"$group: unexpected body: ${doc.select("h1").text()}")
    }

  test("GET add.jsp with bad group answers 400"):
    BadGroups.foreach { group =>
      val url = group.fold(MainUrl.addPath("add.jsp"))(g => MainUrl.addPath("add.jsp").addParam("group", g))

      assertBadRequest(basicRequest.get(url).send(backend), group)
    }

  authorized().test("post action performs post"): auth =>
    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)
    deleteTopic(auth, topicId)

  test("post news without auth"):
    val response = basicRequest
      .body(Map(
        "nick" -> TestUser,
        "password" -> TestPassword,
        "h-captcha-response" -> "10000000-aaaa-bbbb-cccc-000000000001",
        "section" -> Section.News.toString,
        "group" -> TestGroupNews.toString,
        "csrf" -> "csrf",
        "title" -> "Новость без аутентификации"))
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .post(MainUrl.addPath("add.jsp"))
      .send(backend)

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".error").asScala.isEmpty, doc.select(".error").text())
    assert(doc.select("#messageForm").asScala.isEmpty, "message form should be empty")

    assertEquals(response.code, StatusCode.Ok, "status code")

    val finalDoc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(finalDoc.text().contains("Вы поместили сообщение в защищенный раздел."), "should contain success message")

    val topicLink = finalDoc.select("a[href]").asScala
      .find(_.text().contains("Перейти к сообщению"))
      .getOrElse(fail("topic link not found"))
    val topicId = topicLink.attr("href").split("/").last.toInt

    val auth = doLogin()
    deleteTopic(auth, topicId)
