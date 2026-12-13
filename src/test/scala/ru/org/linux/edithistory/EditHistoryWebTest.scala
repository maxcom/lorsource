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

import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.group.Group
import ru.org.linux.section.Section
import ru.org.linux.test.WebHelper
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode, Uri}

import scala.jdk.CollectionConverters.*

object EditHistoryWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val GroupUrl = "linux-org-ru"
  private val TestTitle = "Edit History Web Test"
  private val TopicText = "topic text\nsecond line"

class EditHistoryWebTest extends FunSuite with WebHelper:
  import EditHistoryWebTest.*

  private def historyUrl(topicId: Int, commentId: Int): Uri =
    MainUrl.addPath("forum", GroupUrl, topicId.toString, commentId.toString, "history")

  private def topicUrl(topicId: Int): Uri = MainUrl.addPath("forum", GroupUrl, topicId.toString)

  private def editComment(auth: String, topicId: Int, commentId: Int): Unit =
    val editResponse = basicRequest
      .body(
        Map(
          "section" -> Section.Forum.toString,
          "group" -> TestGroup.toString,
          "topic" -> topicId.toString,
          "original" -> commentId.toString,
          "msg" -> "not so blah blah blah",
          "csrf" -> "csrf"
        ))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .post(MainUrl.addPath("edit_comment"))
      .send(backend)

    assertEquals(editResponse.code, StatusCode.Ok, "edit should succeed")

    val editDoc = Jsoup.parse(editResponse.body.merge, MainUrl.toString())

    assert(editDoc.select(".error").text().isEmpty, "no errors in edit")

  private def deleteCommentQuietly(auth: String, commentId: Int): Unit =
    basicRequest
      .body(
        Map(
          "msgid" -> commentId.toString,
          "reason" -> "test cleanup",
          "bonus" -> "0",
          "delete_replys" -> "false",
          "csrf" -> "csrf"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("delete_comment.jsp"))
      .send(backend)

  private def withEditedComment(test: (Int, Int, String) => Unit): Unit =
    val auth = doLogin()

    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    var commentId = 0

    try
      commentId = postComment(auth, TestGroup, topicId, "blah blah blah")
      assert(commentId > 0, "comment should be posted")

      editComment(auth, topicId, commentId)

      test(topicId, commentId, auth)
    finally
      if commentId > 0 then
        deleteCommentQuietly(auth, commentId)

      deleteTopic(auth, topicId)

  private def topicHistoryUrl(topicId: Int): Uri = MainUrl.addPath("forum", GroupUrl, topicId.toString, "history")

  private def historyPage(auth: String, url: Uri): Element =
    val response = basicRequest.cookie(AuthCookie, auth).get(url).send(backend)

    assertEquals(response.code, StatusCode.Ok, "history should open")

    Jsoup.parse(response.body.merge, MainUrl.toString())

  private def editTopic(auth: String, topicId: Int, title: String, msg: String): Unit =
    // форма правки не даёт править поверх чужой правки: lastEdit — время последней правки из скрытого поля формы
    val form = Jsoup.parse(
      basicRequest
        .cookie(AuthCookie, auth)
        .get(MainUrl.addPath("edit.jsp").addParam("msgid", topicId.toString))
        .send(backend)
        .body
        .merge,
      MainUrl.toString()
    )

    val editResponse = basicRequest
      .body(
        Map(
          "msgid" -> topicId.toString,
          "lastEdit" -> Option(form.selectFirst("input[name=lastEdit]")).map(_.attr("value")).getOrElse(""),
          "title" -> title,
          "msg" -> msg,
          "bonus" -> "0",
          "csrf" -> "csrf"
        ))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("edit.jsp"))
      .send(backend)

    assertEquals(
      editResponse.code,
      StatusCode.Found,
      s"topic edit should redirect to the topic: ${editResponse.body.merge.take(500)}")
  end editTopic

  /** Создаёт топик с текстом, меняет текст, затем — только заголовок; удаляет топик после теста */
  private def withEditedTopic(test: (Int, String) => Unit): Unit =
    val auth = doLogin()

    val response = basicRequest
      .body(
        Map(
          "section" -> Section.Forum.toString,
          "group" -> TestGroup.toString,
          "csrf" -> "csrf",
          "title" -> TestTitle,
          "msg" -> TopicText))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE, "csrf")
      .followRedirects(false)
      .post(MainUrl.addPath("add.jsp"))
      .send(backend)

    assertEquals(response.code, StatusCode.SeeOther, s"topic should be created: ${response.body.merge.take(500)}")

    val topicId = Uri
      .parse(response.header(HeaderNames.Location).get)
      .map(uri => uri.pathSegments.segments.last.v.toInt)
      .fold(error => fail(error), identity)

    try
      val editedText = TopicText.replace("second line", "second line edited")

      editTopic(auth, topicId, TestTitle, editedText)
      editTopic(auth, topicId, s"$TestTitle (edited)", editedText)

      test(topicId, auth)
    finally
      deleteTopic(auth, topicId)
  end withEditedTopic

  test("comment history permissions"):
    withEditedComment: (topicId, commentId, auth) =>
      val anonymousResponse = basicRequest.get(historyUrl(topicId, commentId)).send(backend)

      assertEquals(anonymousResponse.code, StatusCode.Forbidden, "anonymous should be forbidden")

      val userAuth = doLogin("edo", "passwd")

      val userResponse = basicRequest.cookie(AuthCookie, userAuth).get(historyUrl(topicId, commentId)).send(backend)

      assertEquals(userResponse.code, StatusCode.Ok, "authorized user should view history")

      deleteComment(auth, commentId)

      val deletedUserResponse = basicRequest
        .cookie(AuthCookie, userAuth)
        .get(historyUrl(topicId, commentId))
        .send(backend)

      assertEquals(
        deletedUserResponse.code,
        StatusCode.Forbidden,
        "deleted comment history should be forbidden for non-author")

      val authorResponse = basicRequest.cookie(AuthCookie, auth).get(historyUrl(topicId, commentId)).send(backend)

      assertEquals(authorResponse.code, StatusCode.Ok, "author should view history of own deleted comment")

      val moderatorAuth = doLogin("maxcom", "passwd")

      val moderatorResponse = basicRequest
        .cookie(AuthCookie, moderatorAuth)
        .get(historyUrl(topicId, commentId))
        .send(backend)

      assertEquals(moderatorResponse.code, StatusCode.Ok, "moderator should view history of deleted comment")

  test("comment history with foreign comment id"):
    withEditedComment: (_, commentId, auth) =>
      val otherTopicId = createTopic(auth, TestGroup, s"$TestTitle (other)").fold(v => fail(v), identity)

      try
        val response = basicRequest.get(historyUrl(otherTopicId, commentId)).send(backend)

        assertEquals(response.code, StatusCode.NotFound, "foreign comment id should be not found")
      finally
        deleteTopic(auth, otherTopicId)

  test("history link is visible to authorized users only"):
    withEditedComment: (topicId, commentId, _) =>
      val linkSelector = s"a[href=/forum/$GroupUrl/$topicId/$commentId/history]"

      val anonymousDoc = Jsoup.parse(basicRequest.get(topicUrl(topicId)).send(backend).body.merge, MainUrl.toString())

      assert(anonymousDoc.select(linkSelector).isEmpty, "anonymous should not see the history link")
      assert(anonymousDoc.html().contains("исправлений: 1"), "edit summary should be visible to anonymous")

      val userAuth = doLogin("edo", "passwd")

      val userDoc = Jsoup.parse(
        basicRequest.cookie(AuthCookie, userAuth).get(topicUrl(topicId)).send(backend).body.merge,
        MainUrl.toString())

      assert(!userDoc.select(linkSelector).isEmpty, "authorized user should see the history link")

  // панель управления показывает history-diff.js; без JavaScript переключать нечего
  private def assertToolbarHidden(doc: Element): Unit =
    val toolbar = doc.selectFirst("#historyButtonBar")

    assert(toolbar != null, "edits that changed the text get the toolbar")
    assert(toolbar.hasAttr("hidden"), "the toolbar is shown by history-diff.js")

    val formats = toolbar.select("input[name=history-format]").asScala.toList

    assertEquals(formats.map(_.attr("value")), List("line-by-line", "side-by-side"))
    assertEquals(formats.filter(_.hasAttr("checked")).map(_.attr("value")), List("line-by-line"))
  // history-diff.js рисует, как только загрузится: ему нужен уже загруженный diff2html
  private def assertScriptsLoadInOrder(doc: Element): Unit =
    val scripts = doc.select("script").outerHtml()
    val library = scripts.indexOf("$script('/js/diff2html.min.js?")
    val page = scripts.indexOf("$script('/js/history-diff.js?")

    assert(library >= 0, "the page loads diff2html")
    assert(page > library, "history-diff.js is loaded after diff2html")

    // без JavaScript diff остаётся видимым: noscript показывает скрытый pre
    assert(
      doc.select("noscript style").outerHtml().contains(".history-diff-source[hidden] { display: block; }"),
      "without JavaScript the raw diff is shown")

  test("comment history page carries the diff of a text edit"):
    withEditedComment: (topicId, commentId, auth) =>
      val doc = historyPage(auth, historyUrl(topicId, commentId))

      val diff = doc.select("pre.history-diff-source")
      assertEquals(diff.size, 1, "the edit has a diff, the original version does not")

      val expected =
        "--- edit-\\d+\n\\+\\+\\+ edit-\\d+\n@@ -1,1 \\+1,1 @@\n-blah blah blah\n\\+not so blah blah blah\n"

      assert(diff.first().wholeText().matches(expected), s"unexpected diff: ${diff.first().wholeText()}")

      // текст после правки целиком — свёрнут
      val fullText = doc.selectFirst("details.history-fulltext")
      assertEquals(fullText.selectFirst("summary").text(), "Текст после правки целиком")
      assert(!fullText.hasAttr("open"), "collapsed until the reader opens it")
      assert(fullText.text().contains("not so blah blah blah"), "the text after the edit")

      // исходная версия показана как есть
      val messages = doc.select(".messages .msg").asScala.toList
      assertEquals(messages.size, 2)
      assert(messages(1).select("details").isEmpty, "the original version is not collapsed")
      assert(messages(1).select(".msg_body").text().contains("blah blah blah"), "the original text")

      assertToolbarHidden(doc)
      assertScriptsLoadInOrder(doc)

  test("topic history page shows the diff of a text edit and names the edit that left the text alone"):
    withEditedTopic: (topicId, auth) =>
      val doc = historyPage(auth, topicHistoryUrl(topicId))

      assertEquals(doc.select(".messages .msg").size, 3, "two edits and the original version")

      val diff = doc.select("pre.history-diff-source")
      assertEquals(diff.size, 1, "only the edit that changed the text has a diff")

      val expected =
        "--- edit-\\d+\n\\+\\+\\+ edit-\\d+\n@@ -1,2 \\+1,2 @@\n topic text\n-second line\n\\+second line edited\n"

      assert(diff.first().wholeText().matches(expected), s"unexpected diff: ${diff.first().wholeText()}")

      assertEquals(doc.select(".history-note").eachText().asScala.toList, List("Текст не менялся."))

      assertToolbarHidden(doc)
      assertScriptsLoadInOrder(doc)
