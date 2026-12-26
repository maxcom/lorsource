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

package ru.org.linux.user

import java.util

import scala.jdk.CollectionConverters.*

import jakarta.servlet.http.{HttpServletRequest, HttpServletResponse}
import munit.FunSuite
import org.apache.pekko.actor.typed.ActorRef
import org.springframework.beans.factory.annotation.{Autowired, Qualifier}
import org.springframework.context.annotation.{Bean, Configuration}
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.web.WebAppConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.servlet.ViewResolver
import org.springframework.web.servlet.view.AbstractView
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{IpBlockInfo, UserDetailsImpl}
import ru.org.linux.comment.{CommentDao, CommentReadService, DeletedCommentsFilterEnum, ShowCommentsController}
import ru.org.linux.group.GroupService
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.spring.SiteConfig
import ru.org.linux.test.{DemoDb, TransactionalTestSupport}
import ru.org.linux.topic.{AddTopicRequest, Topic, TopicDao, TopicIntegrationTestConfiguration}

/** Ссылка «следующие» в удалённых комментариях и уведомлениях пользователя появляется, только когда следующая страница
  * существует. Комментарии и уведомления создаёт тест, в транзакции, которая откатывается; права входа в нём задаёт
  * тест, флаги учётной записи в базе не важны.
  */
@WebAppConfiguration
@ContextConfiguration(classes = Array(
  classOf[TopicIntegrationTestConfiguration],
  classOf[PekkoConfiguration],
  classOf[UserListsPaginationIntegrationTestConfiguration]))
class UserListsPaginationIntegrationTest extends FunSuite with TransactionalTestSupport:
  import UserListsPaginationIntegrationTest.*

  @Autowired
  var wac: WebApplicationContext = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var msgbaseDao: MsgbaseDao = scala.compiletime.uninitialized

  @Autowired
  var commentDao: CommentDao = scala.compiletime.uninitialized

  @Autowired
  var userEventDao: UserEventDao = scala.compiletime.uninitialized

  @Autowired
  var groupService: GroupService = scala.compiletime.uninitialized

  @Autowired
  var sectionService: SectionService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private var mockMvc: MockMvc = scala.compiletime.uninitialized

  /** Чьи списки заполняет тест */
  private def listed: User = userService.getUser(DemoDb.PlainUserWithoutTopics)

  private def deletedCommentsUrl: String = s"/people/${listed.nick}/deleted-comments"

  /** Модератор — любой другой обычный пользователь */
  private def moderator: User =
    val nick = springDB.run:
      sql"""SELECT nick FROM users
            WHERE id > ${UserService.DeletedUserId} AND activated AND NOT blocked AND passwd <> '' AND id <> ${listed
          .id}
            ORDER BY id
            LIMIT 1""".map(rs => rs.string("nick")).single.apply().get

    userService.getUser(nick)

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)

    val defaultReq = get("/")
    defaultReq.requestAttr("currentUser", userService.getAnonymous)
    defaultReq.requestAttr("ipBlockInfo", IpBlockInfo("127.0.0.1"))

    val builder = webAppContextSetup(wac)
    builder.defaultRequest(defaultReq)
    mockMvc = builder.build()

  override def afterEach(context: AfterEach): Unit =
    SecurityContextHolder.clearContext()
    super.afterEach(context)

  /** Вход с заданными правами: роли задаёт тест, флаги учётной записи в базе не важны */
  private def loginAs(user: User, authorities: String*): Unit =
    val granted: Seq[GrantedAuthority] = ("ROLE_ANONYMOUS" +: authorities).map(new SimpleGrantedAuthority(_))
    val details = new UserDetailsImpl(user, granted.asJava, Profile.DEFAULT)

    SecurityContextHolder
      .getContext
      .setAuthentication(new UsernamePasswordAuthenticationToken(details, null, granted.asJava))

  private def createTopic(by: User): Topic =
    val group = groupService.getGroups(sectionService.getSection(Section.Forum)).head
    val form = AddTopicRequest(title = "Топик листания списков пользователя", msg = Text, group = group)

    springDB.localTx:
      val msgid = topicDao.saveNewMessage(Topic.fromAddRequest(form, by, "127.0.0.1"), by, "integration test", group)
      msgbaseDao.saveNewMessage(MessageText(Text, MarkupType.Markdown), msgid)

      topicDao.getById(msgid)

  /** Комментарий пользователя `by` к топику `topic` — удалённый, если `deleted`: с записью в del_info */
  private def createComment(by: User, topic: Topic, deleted: Boolean)(using Transaction): Int =
    val commentId = sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get

    sql"""INSERT INTO comments (id, userid, title, postdate, replyto, deleted, topic, postip, ua_id)
          VALUES ($commentId, ${by.id}, 'test comment', CURRENT_TIMESTAMP, ${null: Integer}, $deleted, ${topic.id},
                  '127.0.0.1'::inet, create_user_agent('Integration test User Agent'))""".update.apply()
    sql"INSERT INTO msgbase (id, message) VALUES ($commentId, 'test body')".update.apply()

    if deleted then
      sql"""INSERT INTO del_info (msgid, delby, reason, deldate, bonus)
            VALUES ($commentId, ${by.id}, 'integration test', CURRENT_TIMESTAMP, -2)""".update.apply()

    commentId

  /** `count` удалённых комментариев пользователя `by` к топику `topic` */
  private def createDeletedComments(count: Int, by: User, topic: Topic): Unit =
    springDB.localTx:
      (1 to count).foreach: _ =>
        createComment(by, topic, deleted = true)

  /** `count` уведомлений пользователя `listed` — по одному упоминанию в комментарии пользователя `from` */
  private def createMentions(count: Int, from: User, topic: Topic): Unit =
    springDB.localTx:
      (1 to count).foreach: _ =>
        val commentId = createComment(from, topic, deleted = false)

        userEventDao.addEvent(
          eventType = "REF",
          userId = listed.id,
          isPrivate = false,
          topicId = Some(topic.id),
          commentId = Some(commentId),
          message = None,
          originUser = Some(from.id))

  /** Уведомления начинаются с чистого листа: оставшиеся в базе события пользователя не считаются */
  private def clearEvents(): Unit =
    springDB.run(sql"DELETE FROM user_events WHERE userid = ${listed.id}".update.apply())

  private def model(requestBuilder: MockHttpServletRequestBuilder): util.Map[String, AnyRef] =
    mockMvc.perform(requestBuilder).andExpect(status.isOk).andReturn().getModelAndView.getModel

  private def shown(model: util.Map[String, AnyRef], name: String): Int =
    model.get(name).asInstanceOf[util.List[?]].size()

  private def hasMore(model: util.Map[String, AnyRef]): Boolean = model.get("hasMore").asInstanceOf[Boolean]

  test("удалённые комментарии: заполненная последняя страница — без «следующие»; комментарий сверх неё — ссылка есть"):
    val pageSize = 50 // ShowCommentsController.PageSize
    val topic = createTopic(moderator)
    val existing = commentDao.getDeletedComments(listed.id, DeletedCommentsFilterEnum.ALL, 0, NoPageLimit).size
    val total = (existing / pageSize + 1) * pageSize

    createDeletedComments(total - existing, listed, topic)
    loginAs(moderator, "ROLE_MODERATOR")

    def lastPage: MockHttpServletRequestBuilder = get(deletedCommentsUrl).param("offset", (total - pageSize).toString)

    val full = model(lastPage)
    assertEquals(shown(full, "deletedList"), pageSize)
    assert(!full.containsKey("nextLink"))

    createDeletedComments(1, listed, topic)

    assertEquals(model(lastPage).get("nextLink").asInstanceOf[String], s"$deletedCommentsUrl?offset=$total")

  test("уведомления: заполненная последняя страница — без «следующие»; событие сверх неё — ссылка есть"):
    val pageSize = Profile.DEFAULT.topics
    clearEvents()
    loginAs(listed)

    val other = moderator
    createMentions(pageSize, other, createTopic(other))

    val full = model(get(NotificationsUrl))
    assertEquals(shown(full, "topicsList"), pageSize)
    assert(!hasMore(full))

    createMentions(1, other, createTopic(other))

    val notLast = model(get(NotificationsUrl))
    assertEquals(shown(notLast, "topicsList"), pageSize)
    assert(hasMore(notLast))

    val second = model(get(NotificationsUrl).param("offset", pageSize.toString))
    assertEquals(shown(second, "topicsList"), 1)
    assert(!hasMore(second))

  test("уведомления другого пользователя: заполненная страница — без «следующие»; событие сверх неё — ссылка есть"):
    val pageSize = Profile.DEFAULT.topics
    clearEvents()
    createMentions(pageSize, listed, createTopic(listed))
    loginAs(moderator, "ROLE_MODERATOR")

    def page: MockHttpServletRequestBuilder = get("/show-replies.jsp").param("nick", listed.nick)

    val full = model(page)
    assertEquals(shown(full, "topicsList"), pageSize)
    assert(!hasMore(full))

    createMentions(1, listed, createTopic(listed))

    assert(hasMore(model(page)))
end UserListsPaginationIntegrationTest

object UserListsPaginationIntegrationTest:
  private val NotificationsUrl = "/notifications"
  private val Text = "текст топика листания списков пользователя"

  /** Запас строк, которым выборка списка превращается в выборку всего списка */
  private val NoPageLimit = 100000
end UserListsPaginationIntegrationTest

@Configuration
class UserListsPaginationIntegrationTestConfiguration:
  /** Представления не рендерятся: JSP в интеграционных тестах всё равно нет, а представление deleted-comments совпадает
    * с адресом обработчика — InternalResourceViewResolver по умолчанию уходит с ним в цикл
    */
  @Bean
  def viewResolver: ViewResolver =
    (_, _) =>
      new AbstractView:
        override protected def renderMergedOutputModel(
            model: util.Map[String, AnyRef],
            request: HttpServletRequest,
            response: HttpServletResponse): Unit = ()

  @Bean
  def userEventFeedView(siteConfig: SiteConfig): UserEventFeedView = UserEventFeedView(siteConfig)

  @Bean
  def userEventController(
      userEventFeedView: UserEventFeedView,
      userService: UserService,
      userEventService: UserEventService,
      prepareService: UserEventPrepareService,
      @Qualifier("realtimeHubWS")
      realtimeHubWS: ActorRef[RealtimeEventHub.Protocol]): UserEventController =
    UserEventController(userEventFeedView, userService, userEventService, prepareService, realtimeHubWS)

  @Bean
  def showCommentsController(userService: UserService, commentService: CommentReadService): ShowCommentsController =
    ShowCommentsController(userService, commentService)
end UserListsPaginationIntegrationTestConfiguration
