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

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.{Bean, Configuration}
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.web.WebAppConfiguration
import org.springframework.test.web.servlet.{MockMvc, ResultActions}
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.{status, view}
import org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup
import org.springframework.web.context.WebApplicationContext
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{IpBlockInfo, UserDetailsImpl}
import ru.org.linux.group.{Group, GroupService}
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.tag.TagService
import ru.org.linux.test.{DemoDb, TransactionalTestSupport}
import ru.org.linux.user.{MemoriesDao, Profile, User, UserDao, UserService}

/** Списки тем пользователя — сообщения, избранное, отслеживаемые и черновики: ссылка «следующие» появляется, только
  * когда следующая страница существует. Топики и записи избранного создаёт сам тест, в транзакции, которая
  * откатывается.
  */
@WebAppConfiguration
@ContextConfiguration(classes = Array(
  classOf[TopicIntegrationTestConfiguration],
  classOf[PekkoConfiguration],
  classOf[UserTopicListControllerIntegrationTestConfiguration]))
class UserTopicListControllerIntegrationTest extends FunSuite with TransactionalTestSupport:
  import UserTopicListControllerIntegrationTest.*

  @Autowired
  var wac: WebApplicationContext = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var msgbaseDao: MsgbaseDao = scala.compiletime.uninitialized

  @Autowired
  var memoriesDao: MemoriesDao = scala.compiletime.uninitialized

  @Autowired
  var groupService: GroupService = scala.compiletime.uninitialized

  @Autowired
  var sectionService: SectionService = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private var mockMvc: MockMvc = scala.compiletime.uninitialized

  /** Автор топиков: обычный пользователь без топиков — всё, что есть в списках, создал тест */
  private def author: User = userService.getUser(DemoDb.PlainUserWithoutTopics)

  private def profileUrl: String = s"/people/${author.nick}/"

  private def groups(sectionId: Int): Seq[Group] = groupService.getGroups(sectionService.getSection(sectionId))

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

  /** Вход с правами обычного пользователя */
  private def loginAs(user: User): Unit =
    val authorities = java.util.List.of[GrantedAuthority](new SimpleGrantedAuthority("ROLE_ANONYMOUS"))
    val details = new UserDetailsImpl(user, authorities, Profile.DEFAULT)

    SecurityContextHolder
      .getContext
      .setAuthentication(new UsernamePasswordAuthenticationToken(details, null, authorities))

  private def createTopics(count: Int, group: Group, draft: Boolean = false): Seq[Topic] = (1 to count).map: index =>
    val form = AddTopicRequest(
      title = s"Топик списка тем пользователя $index",
      msg = TopicText,
      group = group,
      draft =
        if draft then
          "Сохранить в черновики"
        else
          null)

    springDB.localTx:
      val msgid = topicDao.saveNewMessage(
        Topic.fromAddRequest(form, author, "127.0.0.1"),
        author,
        "integration test",
        group)
      msgbaseDao.saveNewMessage(MessageText(TopicText, MarkupType.Markdown), msgid)

      topicDao.getById(msgid)

  /** Избранное и отслеживаемые начинаются с чистого листа: оставшиеся от веб-тестов записи пользователя не считаются */
  private def clearMemories(): Unit = springDB.run(sql"DELETE FROM memories WHERE userid = ${author.id}".update.apply())

  private def page(path: String): ResultActions =
    mockMvc.perform(get(path)).andExpect(status.isOk).andExpect(view().name("user-topics"))

  private def model(result: ResultActions): util.Map[String, AnyRef] = result.andReturn().getModelAndView.getModel

  private def topicsShown(result: ResultActions): Int = model(result).get("messages").asInstanceOf[util.List[?]].size()

  private def hasMore(result: ResultActions): Boolean = model(result).get("hasMore").asInstanceOf[Boolean]

  test("заполненная страница тем — последняя, ссылки «следующие» на ней нет"):
    createTopics(PageSize, groups(Section.Forum).head)

    val result = page(profileUrl)

    assertEquals(topicsShown(result), PageSize)
    assert(!hasMore(result))

  test("топик сверх страницы — следующая страница существует и заканчивается неполной"):
    createTopics(PageSize + 1, groups(Section.Forum).head)

    val first = page(profileUrl)
    assertEquals(topicsShown(first), PageSize)
    assert(hasMore(first))

    val second = page(s"$profileUrl?offset=$PageSize")
    assertEquals(topicsShown(second), 1)
    assert(!hasMore(second))

  test("произвольное смещение: последние страницы списка, заполненные целиком, — не последняя и последняя"):
    // как в отчёте: offset = число тем − 20 даёт заполненную страницу, с которой ссылка «следующие» вела на 404
    val total = 2 * PageSize + 5
    createTopics(total, groups(Section.Forum).head)

    val last = page(s"$profileUrl?offset=${total - PageSize}")
    assertEquals(topicsShown(last), PageSize)
    assert(!hasMore(last))

    val beforeLast = page(s"$profileUrl?offset=${total - PageSize - 1}")
    assertEquals(topicsShown(beforeLast), PageSize)
    assert(hasMore(beforeLast))

  test("страница за концом списка — 404"):
    createTopics(PageSize, groups(Section.Forum).head)

    mockMvc.perform(get(s"$profileUrl?offset=$PageSize")).andExpect(view().name("errors/code404"))

  test("фильтр раздела задаёт отдельный список, и только его ссылки повторяют раздел"):
    createTopics(PageSize, groups(Section.Forum).head)
    createTopics(1, groups(Section.News).head)

    val forum = page(s"$profileUrl?section=${Section.Forum}")
    assertEquals(topicsShown(forum), PageSize)
    assert(!hasMore(forum))
    assertEquals(model(forum).get("params"), s"section=${Section.Forum}")

    val news = page(s"$profileUrl?section=${Section.News}")
    assertEquals(topicsShown(news), 1)
    assert(!hasMore(news))

    val all = page(profileUrl)
    assertEquals(topicsShown(all), PageSize)
    assert(hasMore(all))
    assert(!model(all).containsKey("params"), "без фильтра раздела ссылкам листания нечего повторять")

  test("ссылки листания обрываются на MaxOffset, даже когда темы ещё есть"):
    createTopics(TopicListService.MaxOffset + PageSize + 1, groups(Section.Forum).head)

    val toLimit = page(s"$profileUrl?offset=${TopicListService.MaxOffset - PageSize}")
    assertEquals(topicsShown(toLimit), PageSize)
    assert(hasMore(toLimit))

    val atLimit = page(s"$profileUrl?offset=${TopicListService.MaxOffset}")
    assertEquals(topicsShown(atLimit), PageSize)
    assert(!hasMore(atLimit))

  test("избранное: заполненная страница — последняя"):
    clearMemories()
    createTopics(PageSize, groups(Section.Forum).head).foreach(memoriesDao.addToMemories(author, _, watch = false))

    val result = page(s"/people/${author.nick}/favs")

    assertEquals(topicsShown(result), PageSize)
    assert(!hasMore(result))

  test("избранное: топик сверх страницы — следующая страница существует"):
    clearMemories()
    createTopics(PageSize + 1, groups(Section.Forum).head).foreach(memoriesDao.addToMemories(author, _, watch = false))

    assert(hasMore(page(s"/people/${author.nick}/favs")))
    assert(!hasMore(page(s"/people/${author.nick}/favs?offset=$PageSize")))

  test("отслеживаемые: заполненная страница — последняя, топик сверх неё — следующая существует"):
    loginAs(author)
    clearMemories()
    val tracked = createTopics(PageSize, groups(Section.Forum).head)
    tracked.foreach(memoriesDao.addToMemories(author, _, watch = true))

    val full = page(s"/people/${author.nick}/tracked")
    assertEquals(topicsShown(full), PageSize)
    assert(!hasMore(full))

    memoriesDao.addToMemories(author, tracked.head, watch = false)
    memoriesDao.addToMemories(author, createTopics(1, groups(Section.News).head).head, watch = true)

    assert(hasMore(page(s"/people/${author.nick}/tracked")))

  test("черновики: заполненная страница — последняя"):
    loginAs(author)
    createTopics(PageSize, groups(Section.Forum).head, draft = true)

    val result = page(s"/people/${author.nick}/drafts")

    assertEquals(topicsShown(result), PageSize)
    assert(!hasMore(result))

  test("черновики: черновик сверх страницы — следующая страница существует"):
    loginAs(author)
    createTopics(PageSize + 1, groups(Section.Forum).head, draft = true)

    assert(hasMore(page(s"/people/${author.nick}/drafts")))
end UserTopicListControllerIntegrationTest

object UserTopicListControllerIntegrationTest:
  private val PageSize = TopicListService.TopicsPerPage
  private val TopicText = "текст топика списка тем пользователя"
end UserTopicListControllerIntegrationTest

@Configuration
class UserTopicListControllerIntegrationTestConfiguration:
  /** TopicListService исключён из сканирования в TopicIntegrationTestConfiguration — как и контроллеры */
  @Bean
  def topicListService(
      tagService: TagService,
      topicListDao: TopicListDao,
      sectionService: SectionService): TopicListService = TopicListService(tagService, topicListDao, sectionService)

  @Bean
  def userTopicListController(
      topicListService: TopicListService,
      userDao: UserDao,
      userService: UserService,
      sectionService: SectionService,
      prepareService: TopicPrepareService,
      topicPermissionService: TopicPermissionService): UserTopicListController =
    UserTopicListController(
      topicListService,
      userDao,
      userService,
      sectionService,
      prepareService,
      topicPermissionService)
end UserTopicListControllerIntegrationTestConfiguration
