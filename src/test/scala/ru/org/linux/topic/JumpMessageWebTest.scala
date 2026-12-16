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

import scala.jdk.CollectionConverters.*

import munit.{FunSuite, Location}
import org.jsoup.Jsoup
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode, Uri}

import ru.org.linux.group.Group
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.test.{DemoDb, SpringTestSupport, WebHelper}
import ru.org.linux.topic.TopicPermissionService.{POSTSCORE_HIDE_COMMENTS, POSTSCORE_MODERATORS_ONLY}
import ru.org.linux.user.{IgnoreListDao, Profile, SimpleIntegrationTestConfiguration, UserDao}

/** Переход к комментарию (TopicController.jumpMessage), оба входа: /jump-message.jsp?msgid&cid и <топик>?cid=.
  *
  * Неудалённый комментарий открывается на странице топика. Удалённый открывается на странице /view-deleted
  * (DeletedCommentController) тем, кому он виден; остальным, как и отсутствующему в базе, — страница 404 со ссылкой на
  * топик.
  *
  * Топику выставляется postscore «только для модераторов», поэтому право просмотра удалённого не зависит от score
  * тестовых пользователей. Автор в течение 14 дней после удаления видит свой комментарий независимо от топика.
  *
  * Комментарий, скрытый игнор-листом, ищется с filter=show.
  */
object JumpMessageWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestTitle = "Jump Message Web Test"
  private val Marker = "xyzzy-jump-message-marker-2718"
  private val NotFoundHeader = "Сообщение удалено или не существует"
  private val ModeratorNick = "maxcom"
  private val TopicButton = "Перейти в топик"

  /** Топик с удалённым и неудалённым комментариями одного автора */
  private case class TestTopic(topic: Topic, deletedId: Int, visibleId: Int, authorAuth: String, moderatorAuth: String)

  private def viewDeletedUrl(commentId: Int): String = s"/view-deleted?id=$commentId"

  private def jumpUrl(f: TestTopic, commentId: Int): String = s"/jump-message.jsp?msgid=${f.topic.id}&cid=$commentId"

  /** <топик>?cid= — второй вход; skipdeleted=true пропускает удалённый комментарий (ссылка realtime на новые
    * комментарии, js/lor/realtime.js). /jump-message.jsp параметра не принимает.
    */
  private def topicJumpUrl(f: TestTopic, commentId: Int, skipDeleted: Boolean = false): String =
    val skip = Option.when(skipDeleted)("&skipdeleted=true").getOrElse("")

    s"${f.topic.getLink}?cid=$commentId$skip"

  /** Адрес комментария на странице топика — так его строит TopicLinkBuilder. Топик умещается в одну страницу профиля по
    * умолчанию, поэтому страница всегда первая.
    */
  private def commentLink(
      f: TestTopic,
      commentId: Int,
      showDeleted: Boolean = false,
      filterShow: Boolean = false): String =
    val link = TopicLinkBuilder.pageLink(f.topic, 0).lastmod(Profile.DEFAULT.messages).comment(commentId)
    val withDeleted =
      if showDeleted then
        link.showDeleted()
      else
        link

    if filterShow then
      withDeleted.filterShow().build
    else
      withDeleted.build
end JumpMessageWebTest

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class JumpMessageWebTest extends FunSuite with WebHelper with SpringTestSupport:
  import JumpMessageWebTest.*

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  @Autowired
  var userDao: UserDao = scala.compiletime.uninitialized

  // контекст веб-теста минимальный (SimpleIntegrationTestConfiguration): этих DAO в нём нет
  private lazy val topicDao = TopicDao(springDB)

  private lazy val ignoreListDao = IgnoreListDao(springDB)

  /** Ответ на GET без прохода редиректа */
  private case class Reply(code: StatusCode, location: Option[String], body: String)

  /** GET без прохода редиректа; auth — cookie входа, для анонимного запроса — None */
  private def get(auth: Option[String], url: String): Reply =
    val request = basicRequest.get(Uri.unsafeParse(MainUrl.toString.stripSuffix("/") + url)).followRedirects(false)
    val response = auth.fold(request)(request.cookie(AuthCookie, _)).send(backend)

    Reply(response.code, response.header(HeaderNames.Location), response.body.merge)

  private def assertRedirect(reply: Reply, location: String)(using Location): Unit =
    assertEquals(reply.code, StatusCode.Found, s"body: ${reply.body}")
    assertEquals(reply.location, Some(location))

  /** Страница 404 «Сообщение удалено или не существует» со ссылкой на топик и без текста комментария */
  private def assertNotFound(reply: Reply, topicLink: String)(using Location): Unit =
    assertEquals(reply.code, StatusCode.NotFound, s"body: ${reply.body}")
    assert(reply.body.contains(NotFoundHeader), s"unexpected body: ${reply.body}")
    assert(reply.body.contains(s"href=\"$topicLink\""), s"no link to the topic: ${reply.body}")
    assert(!reply.body.contains(Marker), "comment must not be disclosed")

  /** Топик с двумя комментариями: первый удалён модератором, второй неудалённый. Удалённые комментарии топика — только
    * для модераторов и автора.
    */
  private def withTestTopic(test: TestTopic => Unit): Unit =
    val authorAuth = doLogin()
    val moderatorAuth = doLogin(ModeratorNick, TestPassword)

    val topicId = createTopic(authorAuth, TestGroup, TestTitle).fold(v => fail(v), identity)

    try
      val deletedId = postComment(authorAuth, TestGroup, topicId, s"удалённый комментарий $Marker")
      val visibleId = postComment(authorAuth, TestGroup, topicId, s"неудалённый комментарий $Marker")

      assert(deletedId > 0 && visibleId > 0, "comments should be posted")

      deleteComment(moderatorAuth, deletedId)

      springDB.localTx:
        sql"UPDATE topics SET postscore = $POSTSCORE_MODERATORS_ONLY WHERE id = $topicId".update.apply()

      test(TestTopic(topicDao.getById(topicId), deletedId, visibleId, authorAuth, moderatorAuth))
    finally
      // как в DeletedCommentWebTest: удалённый модератором топик не должен занимать дневной лимит автора
      try deleteTopic(moderatorAuth, topicId)
      finally springDB.localTx(markDeletedByAuthor(topicId))
  end withTestTopic

  /** Модератор не видит комментарии автора, пока выполняется `test`; запись игнор-листа, уже бывшая в demo.db, остаётся
    * на месте.
    */
  private def withIgnoredAuthor(test: => Unit): Unit =
    val moderator = userDao.getUser(userDao.findUserId(ModeratorNick))
    val author = userDao.getUser(userDao.findUserId(TestUser))
    val ignoredBefore = ignoreListDao.get(moderator.id).contains(author.id)

    ignoreListDao.addUser(moderator, author)

    try test
    finally
      if !ignoredBefore then
        ignoreListDao.remove(moderator, author)

  test("удалённый комментарий: модератору и автору — /view-deleted, остальным — 404 со ссылкой на топик"):
    withTestTopic: f =>
      assertRedirect(get(Some(f.moderatorAuth), jumpUrl(f, f.deletedId)), viewDeletedUrl(f.deletedId))
      assertRedirect(get(Some(f.moderatorAuth), topicJumpUrl(f, f.deletedId)), viewDeletedUrl(f.deletedId))
      assertRedirect(get(Some(f.authorAuth), jumpUrl(f, f.deletedId)), viewDeletedUrl(f.deletedId))

      // цель редиректа показывает комментарий
      val page = get(Some(f.moderatorAuth), viewDeletedUrl(f.deletedId))

      assertEquals(page.code, StatusCode.Ok, s"body: ${page.body}")
      assert(page.body.contains(Marker), "moderator should see deleted comment")

      assertNotFound(get(Some(doLogin(DemoDb.LowScoreUser)), jumpUrl(f, f.deletedId)), f.topic.getLink)
      assertNotFound(get(None, jumpUrl(f, f.deletedId)), f.topic.getLink)
      assertNotFound(get(None, topicJumpUrl(f, f.deletedId)), f.topic.getLink)

  test("несуществующий комментарий: 404 со ссылкой на топик — модератору, автору и анониму"):
    withTestTopic: f =>
      val missingId = springDB.run:
        sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get

      assertNotFound(get(Some(f.moderatorAuth), jumpUrl(f, missingId)), f.topic.getLink)
      assertNotFound(get(Some(f.authorAuth), jumpUrl(f, missingId)), f.topic.getLink)
      assertNotFound(get(None, jumpUrl(f, missingId)), f.topic.getLink)

  test("неудалённый комментарий: страница топика с якорем на него"):
    withTestTopic: f =>
      for
        auth <- Seq(None, Some(f.authorAuth), Some(f.moderatorAuth))
        url <- Seq(jumpUrl(f, f.visibleId), topicJumpUrl(f, f.visibleId))
      do
        assertRedirect(get(auth, url), commentLink(f, f.visibleId))

  test("skipdeleted=true: удалённый комментарий пропускается — переход к следующему"):
    withTestTopic: f =>
      val url = topicJumpUrl(f, f.deletedId, skipDeleted = true)

      assertRedirect(get(Some(f.moderatorAuth), url), commentLink(f, f.visibleId))
      assertRedirect(get(None, url), commentLink(f, f.visibleId))

  test("игнор-лист: скрытый комментарий открывается с filter=show"):
    withTestTopic: f =>
      withIgnoredAuthor:
        for url <- Seq(jumpUrl(f, f.visibleId), topicJumpUrl(f, f.visibleId)) do
          assertRedirect(get(Some(f.moderatorAuth), url), commentLink(f, f.visibleId, filterShow = true))

  test("комментарии топика скрыты: модератору — среди удалённых, остальным — 404 со ссылкой на топик"):
    withTestTopic: f =>
      springDB.localTx:
        sql"UPDATE topics SET postscore = $POSTSCORE_HIDE_COMMENTS WHERE id = ${f.topic.id}".update.apply()

      val location = commentLink(f, f.visibleId, showDeleted = true)

      assertRedirect(get(Some(f.moderatorAuth), jumpUrl(f, f.visibleId)), location)

      val topic = get(Some(f.moderatorAuth), location)

      assertEquals(topic.code, StatusCode.Ok, s"body: ${topic.body}")
      assert(topic.body.contains(s"id=\"comment-${f.visibleId}\""), "comment should be shown among deleted")

      assertNotFound(get(Some(f.authorAuth), jumpUrl(f, f.visibleId)), f.topic.getLink)
      assertNotFound(get(None, jumpUrl(f, f.visibleId)), f.topic.getLink)

      // скрытый игнор-листом — и с filter=show
      withIgnoredAuthor:
        assertRedirect(
          get(Some(f.moderatorAuth), jumpUrl(f, f.visibleId)),
          commentLink(f, f.visibleId, showDeleted = true, filterShow = true))

  test("/view-deleted: модератору «Перейти в топик» ведёт к комментарию среди удалённых"):
    withTestTopic: f =>
      val doc = Jsoup.parse(get(Some(f.moderatorAuth), viewDeletedUrl(f.deletedId)).body, MainUrl.toString)
      val link = doc
        .select("a[href]")
        .asScala
        .find(_.text() == TopicButton)
        .getOrElse(fail(s"нет ссылки «$TopicButton»"))

      assertEquals(link.attr("href"), s"${f.topic.getLink}?deleted=true#comment-${f.deletedId}")

      val topic = get(Some(f.moderatorAuth), link.attr("href"))

      assertEquals(topic.code, StatusCode.Ok, s"body: ${topic.body}")
      assert(topic.body.contains(s"id=\"comment-${f.deletedId}\""), "deleted comment should be shown in the topic")

end JumpMessageWebTest
