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

import java.util

import scala.concurrent.Future
import scala.concurrent.duration.Deadline

import munit.FunSuite
import org.mockito.ArgumentMatchers.{any, anyBoolean, eq as eqTo}
import org.mockito.Mockito.{reset, when}
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.{Bean, Configuration}
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.web.WebAppConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.{asyncDispatch, get}
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.{request, status}
import org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup
import org.springframework.web.context.WebApplicationContext
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{IpBlockDao, IpBlockInfo, NonAuthorizedSession}
import ru.org.linux.group.{Group, GroupControllerIntegrationTestConfiguration, GroupListDao, GroupService}
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.rights.AddTopicChecker
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.spring.SiteConfig
import ru.org.linux.tag.{TagInfo, TagService}
import ru.org.linux.test.{DemoDb, TransactionalTestSupport}
import ru.org.linux.tracker.TrackerController
import ru.org.linux.user.{Profile, User, UserService, UserTagService}

/** Ссылка «следующие» в списках тем — группы форума, ленты раздела, тега и трекера — появляется, только когда следующая
  * страница существует. Активные теги приходят из OpenSearch, поэтому TagService подменён, как в
  * GroupControllerIntegrationTest. Топики создаёт тест, в транзакции, которая откатывается; что уже было в списках до
  * них, он не предполагает, а считает тем же запросом, каким список читает контроллер.
  */
@WebAppConfiguration
@ContextConfiguration(classes = Array(
  classOf[TopicIntegrationTestConfiguration],
  classOf[PekkoConfiguration],
  classOf[GroupControllerIntegrationTestConfiguration],
  classOf[TopicListsPaginationIntegrationTestConfiguration]
))
class TopicListsPaginationIntegrationTest extends FunSuite with TransactionalTestSupport:
  import TopicListsPaginationIntegrationTest.*

  @Autowired
  var wac: WebApplicationContext = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var msgbaseDao: MsgbaseDao = scala.compiletime.uninitialized

  @Autowired
  var groupService: GroupService = scala.compiletime.uninitialized

  @Autowired
  var sectionService: SectionService = scala.compiletime.uninitialized

  @Autowired
  var groupListDao: GroupListDao = scala.compiletime.uninitialized

  @Autowired
  var topicListService: TopicListService = scala.compiletime.uninitialized

  @Autowired
  var tagService: TagService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private var mockMvc: MockMvc = scala.compiletime.uninitialized

  private def anonymousSession: NonAuthorizedSession =
    NonAuthorizedSession(userService.getAnonymous, IpBlockInfo("127.0.0.1"))

  private def author: User = userService.getUser(DemoDb.PlainUser)

  /** Техническая группа форума: её темы видны и в трекере с фильтром «основные» */
  private def generalGroup: Group = groupService.getGroup(sectionService.getSection(Section.Forum), GeneralName)

  private def newsGroup: Group = groupService.getGroups(sectionService.getSection(Section.News)).head

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)

    // мок общий на весь кешируемый контекст
    reset(tagService)
    when(
      tagService.getActiveTopTags(
        any[Section](),
        any[Option[Group]](),
        any[Option[TopicListController.ForumFilter]](),
        any[Deadline]())).thenReturn(Future.successful(Seq.empty))
    // счётчик тем тега приходит из OpenSearch; тесту хватает значения из базы
    when(tagService.countTagTopics(any[String](), any[Option[Section]](), any[Deadline]())).thenReturn(
      Future.successful(None))

    val defaultReq = get("/")
    defaultReq.requestAttr("currentUser", userService.getAnonymous)
    defaultReq.requestAttr("ipBlockInfo", IpBlockInfo("127.0.0.1"))

    val builder = webAppContextSetup(wac)
    builder.defaultRequest(defaultReq)
    mockMvc = builder.build()
  end beforeEach

  /** `count` тем автора в группе; с тегом `tag`, если он задан; подтверждённые — для премодерируемых разделов */
  private def createTopics(count: Int, group: Group, tag: Option[Int] = None, commit: Boolean = false): Unit =
    (1 to count).foreach: index =>
      val form = AddTopicRequest(title = s"Топик листания списков $index", msg = TopicText, group = group)

      springDB.localTx:
        val msgid = topicDao.saveNewMessage(
          Topic.fromAddRequest(form, author, "127.0.0.1"),
          author,
          "integration test",
          group)
        msgbaseDao.saveNewMessage(MessageText(TopicText, MarkupType.Markdown), msgid)

        if commit then
          sql"UPDATE topics SET moderate = true, commitdate = CURRENT_TIMESTAMP WHERE id = $msgid".update.apply()

        tag.foreach: tagId =>
          sql"INSERT INTO tags (msgid, tagid) VALUES ($msgid, $tagId)".update.apply()

  /** Тег без тем: список тем тега начинается с чистого листа */
  private def newTag(): Int =
    val tagId = springDB.run:
      sql"INSERT INTO tags_values (value, counter) VALUES ($Tag, 0) RETURNING id"
        .map(rs => rs.int("id"))
        .single
        .apply()
        .get

    when(tagService.getTagInfo(eqTo(Tag), anyBoolean())).thenReturn(Some(TagInfo(Tag, 0, tagId)))
    when(tagService.getTagId(eqTo(Tag), anyBoolean())).thenReturn(tagId)

    tagId

  /** Доводит список, в котором уже есть `existing` строк, до целого числа полных страниц — не меньше двух — и
    * возвращает получившееся число строк: последняя страница заполнена целиком.
    */
  private def fillToFullPages(existing: Int, pageSize: Int, create: Int => Unit): Int =
    val total = (existing / pageSize + 2) * pageSize

    create(total - existing)
    total

  /** Число строк, которое контроллер читает для анонима, — тем же запросом без лимита страницы */
  private def groupListCount(group: Group): Int =
    groupListDao
      .getGroupListTopics(
        group.id,
        0,
        showIgnored = false,
        showDeleted = false,
        yearMonth = None,
        tagId = None,
        extra = NoPageLimit)(using anonymousSession)
      .size

  private def lentaCount: Int =
    topicListService
      .getTopicsFeed(
        sectionService.getSection(Section.Forum),
        None,
        None,
        0,
        None,
        NoPageLimit,
        noTalks = false,
        tech = false)(using anonymousSession)
      .size

  private def trackerCount: Int =
    groupListDao.getTrackerTopics(Profile.DEFAULT.trackerMode, 0, extra = NoPageLimit)(using anonymousSession).size

  /** Контроллер отвечает CompletionStage: MockMvc начинает асинхронную обработку, ответ разбирается повторным запросом
    * asyncDispatch.
    */
  private def asyncModel(requestBuilder: MockHttpServletRequestBuilder): util.Map[String, AnyRef] =
    val started = mockMvc.perform(requestBuilder).andExpect(request().asyncStarted()).andReturn()
    mockMvc.perform(asyncDispatch(started)).andExpect(status.isOk).andReturn().getModelAndView.getModel
  end asyncModel

  private def syncModel(requestBuilder: MockHttpServletRequestBuilder): util.Map[String, AnyRef] =
    mockMvc.perform(requestBuilder).andExpect(status.isOk).andReturn().getModelAndView.getModel

  /** Тем на странице: у списков с шаблоном view-news они в `messages`, у группы форума — в `topicsList` */
  private def shown(model: util.Map[String, AnyRef], name: String = "messages"): Int =
    model.get(name).asInstanceOf[util.List[?]].size()

  test("группа форума: заполненная последняя страница — без «следующие»; топик сверх неё — ссылка есть"):
    val pageSize = Profile.DEFAULT.topics
    val total = fillToFullPages(groupListCount(generalGroup), pageSize, createTopics(_, generalGroup))

    def lastPage: MockHttpServletRequestBuilder = get(GeneralUrl).param("offset", (total - pageSize).toString)

    val full = asyncModel(lastPage)
    assertEquals(shown(full, "topicsList"), pageSize)
    assertEquals(full.get("hasNext").asInstanceOf[Boolean], false)

    createTopics(1, generalGroup)

    val notLast = asyncModel(lastPage)
    assertEquals(shown(notLast, "topicsList"), pageSize)
    assertEquals(notLast.get("hasNext").asInstanceOf[Boolean], true)
    assertEquals(notLast.get("nextPage").asInstanceOf[Int], total)

  test("лента раздела: заполненная последняя страница — без «следующие»; топик сверх неё — ссылка есть"):
    val pageSize = TopicListService.TopicsPerPage
    val total = fillToFullPages(lentaCount, pageSize, createTopics(_, generalGroup))

    def lastPage: MockHttpServletRequestBuilder = get(LentaUrl).param("offset", (total - pageSize).toString)

    val full = asyncModel(lastPage)
    assertEquals(shown(full), pageSize)
    assertEquals(full.get("hasMore").asInstanceOf[Boolean], false)

    createTopics(1, generalGroup)

    val notLast = asyncModel(lastPage)
    assertEquals(shown(notLast), pageSize)
    assertEquals(notLast.get("hasMore").asInstanceOf[Boolean], true)

  test("тег в разделе форума: заполненная страница — без «следующие»; топик сверх неё — ссылка есть"):
    val tag = newTag()
    val pageSize = Profile.DEFAULT.topics

    def page: MockHttpServletRequestBuilder = get(TagUrl).param("section", Section.Forum.toString)

    createTopics(pageSize, generalGroup, tag = Some(tag))
    val full = asyncModel(page)
    assertEquals(shown(full), pageSize)
    assert(!full.containsKey("nextLink"))

    createTopics(1, generalGroup, tag = Some(tag))
    assertEquals(
      asyncModel(page).get("nextLink").asInstanceOf[String],
      s"/tag/$Tag?section=${Section.Forum}&offset=$pageSize")

  test("тег в премодерируемом разделе: заполненная страница — без «следующие»; топик сверх неё — ссылка есть"):
    val tag = newTag()
    val pageSize = TopicListService.TopicsPerPage

    def page: MockHttpServletRequestBuilder = get(TagUrl).param("section", Section.News.toString)

    createTopics(pageSize, newsGroup, tag = Some(tag), commit = true)
    val full = asyncModel(page)
    assertEquals(shown(full), pageSize)
    assert(!full.containsKey("nextLink"))

    createTopics(1, newsGroup, tag = Some(tag), commit = true)
    assertEquals(
      asyncModel(page).get("nextLink").asInstanceOf[String],
      s"/tag/$Tag?section=${Section.News}&offset=$pageSize")

  test("трекер: заполненная последняя страница — без «следующие»; топик сверх неё — ссылка есть"):
    val pageSize = Profile.DEFAULT.topics
    val total = fillToFullPages(trackerCount, pageSize, createTopics(_, generalGroup))

    def lastPage: MockHttpServletRequestBuilder = get(TrackerUrl).param("offset", (total - pageSize).toString)

    val full = syncModel(lastPage)
    assertEquals(shown(full), pageSize)
    assert(!full.containsKey("nextLink"))

    createTopics(1, generalGroup)

    val notLast = syncModel(lastPage)
    assertEquals(shown(notLast), pageSize)
    assertEquals(notLast.get("nextLink").asInstanceOf[String], s"$TrackerUrl?offset=$total")
end TopicListsPaginationIntegrationTest

object TopicListsPaginationIntegrationTest:
  private val GeneralName = "general"
  private val GeneralUrl = s"/forum/$GeneralName/"
  private val LentaUrl = "/forum/lenta"
  private val Tag = "paginationtest"
  private val TagUrl = s"/tag/$Tag"
  private val TrackerUrl = "/tracker"
  private val TopicText = "текст топика листания списков"

  /** Запас строк, которым выборка списка превращается в выборку всего списка */
  private val NoPageLimit = 100000
end TopicListsPaginationIntegrationTest

@Configuration
class TopicListsPaginationIntegrationTestConfiguration:
  /** TopicListService исключён из сканирования в TopicIntegrationTestConfiguration — как и контроллеры */
  @Bean
  def topicListService(
      tagService: TagService,
      topicListDao: TopicListDao,
      sectionService: SectionService): TopicListService = TopicListService(tagService, topicListDao, sectionService)

  @Bean
  def sectionRssFeedView(siteConfig: SiteConfig): SectionRssFeedView = SectionRssFeedView(siteConfig)

  @Bean
  def topicListController(
      sectionService: SectionService,
      topicListService: TopicListService,
      prepareService: TopicPrepareService,
      tagService: TagService,
      groupService: GroupService,
      addTopicChecker: AddTopicChecker,
      topicService: TopicService,
      sectionRssFeedView: SectionRssFeedView): TopicListController =
    TopicListController(
      sectionService,
      topicListService,
      prepareService,
      tagService,
      groupService,
      addTopicChecker,
      topicService,
      sectionRssFeedView)

  @Bean
  def tagTopicListController(
      userTagService: UserTagService,
      sectionService: SectionService,
      tagService: TagService,
      topicListService: TopicListService,
      prepareService: TopicPrepareService,
      topicTagDao: TopicTagDao,
      groupListDao: GroupListDao,
      addTopicChecker: AddTopicChecker): TagTopicListController =
    TagTopicListController(
      userTagService,
      sectionService,
      tagService,
      topicListService,
      prepareService,
      topicTagDao,
      groupListDao,
      addTopicChecker)

  @Bean
  def trackerController(
      groupListDao: GroupListDao,
      userService: UserService,
      ipBlockDao: IpBlockDao,
      topicPrepareService: TopicPrepareService,
      topicService: TopicService): TrackerController =
    TrackerController(groupListDao, userService, ipBlockDao, topicPrepareService, topicService)
end TopicListsPaginationIntegrationTestConfiguration
