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
package ru.org.linux.comment

import munit.{FunSuite, Location}
import org.jsoup.Jsoup
import sttp.client4.*
import sttp.model.{StatusCode, Uri}

import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.group.Group
import ru.org.linux.section.Section
import ru.org.linux.test.{DemoDb, WebHelper}

/** Формы комментария и жалобы с некорректными параметрами — не заданная тема (в форме правки — ещё и правимый
  * комментарий) или комментарий из другой темы — отдают 400, а не внутреннюю ошибку: без явных проверок такие запросы
  * доходят до NPE в обработчиках и до assert в CommentPrepareService.prepareCommentOnly.
  *
  * Топики и комментарии — устаревшие, но не удалённые — ищутся в demo.db, а не пришпиливаются к id. Топик создаётся
  * там, где ошибка устаревшей темы закрывает путь до проверки или подменяет сообщение.
  */
object CommentFormBadRequestWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestTitle = "Comment Form Bad Request Web Test"
  private val Text = "текст комментария"

  /** Комментарий CommentId лежит в теме CommentTopic. */
  private val commentTopic = DemoDb.expiredForumTopic(0)
  private val CommentTopic = commentTopic.id
  private val CommentId = commentTopic.commentId

  /** OtherTopic — другая тема, в ней лежит комментарий OtherTopicCommentId. */
  private val otherTopic = DemoDb.expiredForumTopic(1)
  private val OtherTopic = otherTopic.id
  private val OtherTopicCommentId = otherTopic.commentId

  private val MismatchMessage = "некорректная тема"
  private val TopicMissingMessage = "тема не задана"
  private val CommentMissingMessage = "Комментарий не задан"

class CommentFormBadRequestWebTest extends FunSuite with WebHelper:
  import CommentFormBadRequestWebTest.*

  private def formUrl(path: String, params: (String, Any)*): Uri =
    params.foldLeft(MainUrl.addPath(path))((uri, param) => uri.addParam(param._1, param._2.toString))

  private def get(auth: String, uri: Uri): (StatusCode, String) =
    val response = basicRequest.cookie(AuthCookie, auth).get(uri).send(backend)

    (response.code, response.body.merge)

  private def post(auth: String, uri: Uri, params: Map[String, String]): (StatusCode, String) =
    val response = basicRequest
      .body(params + ("csrf" -> "csrf"))
      .cookie(AuthCookie, auth)
      .cookie(CSRFProtectionService.CSRF_COOKIE -> "csrf")
      .post(uri)
      .send(backend)

    (response.code, response.body.merge)

  private def assertBadRequest(response: (StatusCode, String), message: String)(using Location): Unit =
    val (status, body) = response

    assertEquals(status, StatusCode.BadRequest, s"body: ${body.take(300)}")
    assertEquals(Jsoup.parse(body, MainUrl.toString()).select("h1").text(), message, s"body: ${body.take(300)}")

  private def assertMismatch(response: (StatusCode, String))(using Location): Unit =
    assertBadRequest(response, MismatchMessage)

  test("add_comment.jsp: GET без темы — 400"):
    val response = basicRequest.get(formUrl("add_comment.jsp")).send(backend)

    assertBadRequest((response.code, response.body.merge), TopicMissingMessage)

  test("comment-message.jsp: GET без темы — 400"):
    val response = basicRequest.get(formUrl("comment-message.jsp")).send(backend)

    assertBadRequest((response.code, response.body.merge), TopicMissingMessage)

  authorized().test("add_comment.jsp: POST без темы — 400"): auth =>
    assertBadRequest(post(auth, formUrl("add_comment.jsp"), Map("msg" -> Text)), TopicMissingMessage)

  authorized().test("add_comment.jsp: POST без темы и с replyto — 400"): auth =>
    assertBadRequest(
      post(auth, formUrl("add_comment.jsp"), Map("replyto" -> CommentId.toString, "msg" -> Text)),
      TopicMissingMessage)

  authorized().test("edit_comment: GET без темы — 400"): auth =>
    assertBadRequest(get(auth, formUrl("edit_comment", "original" -> CommentId)), TopicMissingMessage)

  authorized().test("edit_comment: GET без комментария — 400"): auth =>
    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try assertBadRequest(get(auth, formUrl("edit_comment", "topic" -> topicId)), CommentMissingMessage)
    finally deleteTopic(auth, topicId)

  authorized().test("edit_comment: POST без темы — 400"): auth =>
    assertBadRequest(
      post(auth, formUrl("edit_comment"), Map("original" -> CommentId.toString, "msg" -> Text)),
      TopicMissingMessage)

  authorized().test("edit_comment: POST без комментария — 400"): auth =>
    assertBadRequest(
      post(auth, formUrl("edit_comment"), Map("topic" -> CommentTopic.toString, "msg" -> Text)),
      CommentMissingMessage)

  authorized().test("edit_comment: POST с неразборчивой темой — 400"): auth =>
    // ошибка привязки оставляет поле пустым — то же, что отсутствие параметра
    assertBadRequest(
      post(auth, formUrl("edit_comment"), Map("topic" -> "abc", "original" -> CommentId.toString, "msg" -> Text)),
      TopicMissingMessage)

  authorized().test("post-warning: GET без темы — 400"): auth =>
    assertBadRequest(get(auth, formUrl("post-warning")), TopicMissingMessage)

  authorized().test("post-warning: POST без темы — 400"): auth =>
    assertBadRequest(
      post(auth, formUrl("post-warning"), Map("comment" -> CommentId.toString, "text" -> Text)),
      TopicMissingMessage)

  test("add_comment.jsp: ответ на комментарий из другой темы — 400"):
    val response = basicRequest
      .get(formUrl("add_comment.jsp", "topic" -> OtherTopic, "replyto" -> CommentId))
      .send(backend)

    assertMismatch((response.code, response.body.merge))

  test("add_comment.jsp: ответ на комментарий этой темы — форма, не 400"):
    val response = basicRequest
      .get(formUrl("add_comment.jsp", "topic" -> CommentTopic, "replyto" -> CommentId))
      .send(backend)

    assertEquals(response.code, StatusCode.Ok)

  authorized().test("add_comment.jsp: POST ответа на комментарий из другой темы — 400"): auth =>
    assertMismatch(
      post(
        auth,
        formUrl("add_comment.jsp"),
        Map(
          "section" -> Section.Forum.toString,
          "group" -> TestGroup.toString,
          "topic" -> OtherTopic.toString,
          "replyto" -> CommentId.toString,
          "msg" -> Text)
      ))

  authorized().test("edit_comment: POST с replyto из другой темы — 400"): auth =>
    // original согласован с topic, чужая тема только у replyto
    assertMismatch(
      post(
        auth,
        formUrl("edit_comment"),
        Map(
          "topic" -> OtherTopic.toString,
          "original" -> OtherTopicCommentId.toString,
          "replyto" -> CommentId.toString,
          "msg" -> Text)))

  authorized().test("edit_comment: POST правки комментария из другой темы — 400"): auth =>
    assertMismatch(
      post(
        auth,
        formUrl("edit_comment"),
        Map("topic" -> OtherTopic.toString, "original" -> CommentId.toString, "msg" -> Text)))

  authorized().test("edit_comment: GET правки комментария из другой темы — 400"): auth =>
    val topicId = createTopic(auth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try assertMismatch(get(auth, formUrl("edit_comment", "topic" -> topicId, "original" -> CommentId)))
    finally deleteTopic(auth, topicId)

  authorized().test("post-warning: жалоба на комментарий из другой темы — 400"): auth =>
    assertMismatch(get(auth, formUrl("post-warning", "topic" -> OtherTopic, "comment" -> CommentId)))

  authorized().test("post-warning: POST жалобы на комментарий из другой темы — 400"): auth =>
    assertMismatch(
      post(
        auth,
        formUrl("post-warning"),
        Map("topic" -> OtherTopic.toString, "comment" -> CommentId.toString, "text" -> Text)))

  authorized().test("post-warning: жалоба на комментарий этой темы — форма, не 400"): auth =>
    val (status, _) = get(auth, formUrl("post-warning", "topic" -> CommentTopic, "comment" -> CommentId))

    assertEquals(status, StatusCode.Ok)
end CommentFormBadRequestWebTest
