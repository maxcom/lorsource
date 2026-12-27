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
import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.mockito.ArgumentMatchers.{any, anyBoolean, eq as eqTo}
import org.mockito.Mockito.{reset, when}
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.web.WebAppConfiguration
import org.springframework.test.web.servlet.{MockMvc, ResultActions}
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.{asyncDispatch, get}
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.{request, status, view}
import org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup
import org.springframework.web.context.WebApplicationContext
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{IpBlockInfo, UserDetailsImpl}
import ru.org.linux.group.{Group, GroupControllerIntegrationTestConfiguration, GroupService, TagTab}
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.tag.{TagInfo, TagRef, TagService}
import ru.org.linux.test.{DemoDb, TransactionalTestSupport}
import ru.org.linux.user.{Profile, User, UserService}

/** Ленты раздела, группы и форума (view-news) со вкладками тегов. Активные теги приходят из OpenSearch, а в демо-данных
  * настоящий TagService всегда отдаёт пустой список — сервис подменён, как в GroupControllerIntegrationTest; теги
  * задаёт тест. Что список отфильтрован по тегу, проверяется на темах, которые создаёт тест, в транзакции, которая
  * откатывается: у нового тега до них нет тем.
  */
@WebAppConfiguration
@ContextConfiguration(classes = Array(
  classOf[TopicIntegrationTestConfiguration],
  classOf[PekkoConfiguration],
  classOf[GroupControllerIntegrationTestConfiguration],
  classOf[TopicListsPaginationIntegrationTestConfiguration]
))
class TopicListControllerIntegrationTest extends FunSuite with TransactionalTestSupport:
  import TopicListControllerIntegrationTest.*

  @Autowired
  var wac: WebApplicationContext = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var tagService: TagService = scala.compiletime.uninitialized

  @Autowired
  var groupService: GroupService = scala.compiletime.uninitialized

  @Autowired
  var sectionService: SectionService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var msgbaseDao: MsgbaseDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  private var mockMvc: MockMvc = scala.compiletime.uninitialized

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)

    // мок общий на весь кешируемый контекст
    reset(tagService)
    when(
      tagService.getActiveTopTags(
        any[Section](),
        any[Option[Group]](),
        any[Option[TopicListController.ForumFilter]](),
        any[Deadline]())).thenReturn(Future.successful(ActiveTags))
    // без заглушки мок вернул бы null, а не None, как настоящий сервис для неизвестного тега
    when(tagService.getTagInfo(any[String](), anyBoolean())).thenReturn(None)

    val defaultReq = get("/")
    defaultReq.requestAttr("currentUser", userService.getAnonymous)
    defaultReq.requestAttr("ipBlockInfo", IpBlockInfo("127.0.0.1"))

    val builder = webAppContextSetup(wac)
    builder.defaultRequest(defaultReq)
    mockMvc = builder.build()
  end beforeEach

  override def afterEach(context: AfterEach): Unit =
    SecurityContextHolder.clearContext()
    super.afterEach(context)

  private def author: User = userService.getUser(DemoDb.PlainUser)

  /** Техническая группа форума: её темы видны в ленте форума */
  private def generalGroup: Group = groupService.getGroup(sectionService.getSection(Section.Forum), GeneralName)

  private def newsGroup: Group = groupService.getGroups(sectionService.getSection(Section.News)).head

  /** Вход обычным пользователем */
  private def loginAs(user: User): Unit =
    val granted: util.List[GrantedAuthority] = util
      .List
      .of[GrantedAuthority](new SimpleGrantedAuthority("ROLE_ANONYMOUS"))
    val details = new UserDetailsImpl(user, granted, Profile.DEFAULT)

    SecurityContextHolder.getContext.setAuthentication(new UsernamePasswordAuthenticationToken(details, null, granted))
  end loginAs

  /** Контроллер отвечает CompletionStage: MockMvc начинает асинхронную обработку, ответ разбирается повторным запросом
    * asyncDispatch.
    */
  private def feed(requestBuilder: MockHttpServletRequestBuilder): ResultActions =
    val started = mockMvc.perform(requestBuilder).andExpect(request().asyncStarted()).andReturn()
    mockMvc.perform(asyncDispatch(started))
  end feed

  private def feedModel(requestBuilder: MockHttpServletRequestBuilder): util.Map[String, AnyRef] =
    feed(requestBuilder).andExpect(status.isOk).andExpect(view().name("view-news")).andReturn().getModelAndView.getModel
  end feedModel

  private def tabs(model: util.Map[String, AnyRef]): Seq[TagTab] =
    if model.containsKey("tagTabs") then
      model.get("tagTabs").asInstanceOf[util.List[TagTab]].asScala.toList
    else
      Nil
  end tabs

  private def shown(model: util.Map[String, AnyRef]): Int = model.get("messages").asInstanceOf[util.List[?]].size()

  /** `count` тем автора в группе; с тегом `tag`, если он задан; подтверждённые — для премодерируемых разделов */
  private def createTopics(count: Int, group: Group, tag: Option[Int] = None, commit: Boolean = false): Unit =
    (1 to count).foreach: index =>
      val form = AddTopicRequest(title = s"Топик фильтра по тегу $index", msg = TopicText, group = group)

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

  /** Тег без тем: отфильтрованный список начинается с чистого листа */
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

  test("лента раздела: «все» и активные теги, каждая вкладка ведёт на первую страницу"):
    val model = feedModel(get(NewsUrl))

    assertEquals(
      tabs(model),
      Seq(
        TagTab("все", NewsUrl, current = true),
        TagTab("c++", s"$NewsUrl?tag=c%2B%2B", current = false),
        TagTab("gnome", s"$NewsUrl?tag=gnome", current = false),
        TagTab("железо", s"$NewsUrl?tag=%D0%B6%D0%B5%D0%BB%D0%B5%D0%B7%D0%BE", current = false)
      )
    )
    assertEquals(model.get("url"), NewsUrl)
    // блок «Активные теги» со ссылками на страницу тега по разделу заменён вкладками
    assert(!model.containsKey("activeTags"))

  test("лента раздела: вкладки показываются и на второй странице, адреса ведут на первую"):
    val model = feedModel(get(NewsUrl).param("offset", "20"))

    assertEquals(tabs(model), tabs(feedModel(get(NewsUrl))))
    assertEquals(model.get("url"), NewsUrl)

  test("лента группы: вкладки от адреса группы"):
    val group = newsGroup

    val model = feedModel(get(group.getUrl))

    assertEquals(tabs(model).map(_.url), tabUrls(group.getUrl))
    assertEquals(tabs(model).map(_.current), Seq(true, false, false, false))
    assertEquals(model.get("url"), group.getUrl)

  test("лента форума: вкладки и адрес листания сохраняют фильтр"):
    val model = feedModel(get(LentaUrl).param("filter", "tech"))

    assertEquals(tabs(model).map(_.url), tabUrls(LentaUrl, kept = "filter=tech"))
    assertEquals(tabs(model).head, TagTab("все", s"$LentaUrl?filter=tech", current = true))
    assertEquals(model.get("url"), s"$LentaUrl?filter=tech")

    assertEquals(feedModel(get(LentaUrl)).get("url"), LentaUrl)

  test("выбранный тег — текущая вкладка; адрес листания, заголовок страницы и «Добавить» хранят тег"):
    when(tagService.getTagInfo(eqTo("gnome"), anyBoolean())).thenReturn(Some(TagInfo("gnome", 50, 623)))
    loginAs(author)

    val model = feedModel(get(LentaUrl).param("tag", "gnome"))

    assertEquals(tabs(model).map(_.current), Seq(false, false, true, false))
    assertEquals(model.get("url"), s"$LentaUrl?tag=gnome")
    assertEquals(model.get("ptitle"), "Форум (тег gnome)")
    assertEquals(model.get("addUrl"), s"/add-section.jsp?section=${Section.Forum}&tag=gnome")

  test("тег из адреса, которого нет среди активных, — последняя активная вкладка"):
    when(tagService.getTagInfo(eqTo("foo"), anyBoolean())).thenReturn(Some(TagInfo("foo", 1, 700)))

    val tabsOfTag = tabs(feedModel(get(NewsUrl).param("tag", "foo")))

    assertEquals(tabsOfTag.map(_.label), AllTabLabels :+ "foo")
    assertEquals(tabsOfTag.last, TagTab("foo", s"$NewsUrl?tag=foo", current = true))

  test("неизвестный тег — 404"):
    feed(get(NewsUrl).param("tag", "nosuchtag")).andExpect(view().name("errors/code404"))

  test("в архиве по месяцам вкладок нет"):
    val model = feedModel(get("/news/archive/2007/5"))

    assertEquals(tabs(model), Nil)
    assert(!model.containsKey("url"))

  test("активных тегов нет — вкладок нет"):
    when(
      tagService.getActiveTopTags(
        any[Section](),
        any[Option[Group]](),
        any[Option[TopicListController.ForumFilter]](),
        any[Deadline]())).thenReturn(Future.successful(Seq.empty))

    assertEquals(tabs(feedModel(get(NewsUrl))), Nil)

  test("лента форума: список отфильтрован по тегу"):
    val tag = newTag()
    createTopics(Untagged, generalGroup)
    createTopics(Tagged, generalGroup, tag = Some(tag))

    val model = feedModel(get(LentaUrl).param("tag", Tag))

    assertEquals(shown(model), Tagged)
    assertEquals(model.get("url"), s"$LentaUrl?tag=$Tag")

  test("лента группы: список отфильтрован по тегу"):
    val group = newsGroup
    val tag = newTag()
    createTopics(Tagged, group, tag = Some(tag), commit = true)
    // неподтверждённые темы премодерируемого раздела в ленту не попадают
    createTopics(Untagged, group, tag = Some(tag))

    val model = feedModel(get(group.getUrl).param("tag", Tag))

    assertEquals(shown(model), Tagged)
    assertEquals(model.get("url"), s"${group.getUrl}?tag=$Tag")
end TopicListControllerIntegrationTest

object TopicListControllerIntegrationTest:
  val NewsUrl = "/news/"
  val LentaUrl = "/forum/lenta/"

  val ActiveTags: Seq[TagRef] = Seq(TagRef("c++", None), TagRef("gnome", None), TagRef("железо", None))
  val AllTabLabels: Seq[String] = "все" +: ActiveTags.map(_.name)

  /** Параметры адреса вкладок активных тегов — имя тега кодируется, как в форме («c++» → c%2B%2B) */
  private val ActiveTagParams: Seq[String] = Seq("tag=c%2B%2B", "tag=gnome", "tag=%D0%B6%D0%B5%D0%BB%D0%B5%D0%B7%D0%BE")

  /** Адреса вкладок без выбранного тега: «все» — адрес списка с включёнными параметрами `kept`, за ним активные теги с
    * теми же параметрами.
    */
  def tabUrls(listUrl: String, kept: String = ""): Seq[String] =
    val suffix =
      if kept.isEmpty then
        ""
      else
        s"&$kept"

    (
      if kept.isEmpty then
        listUrl
      else
        s"$listUrl?$kept"
    ) +: ActiveTagParams.map(param => s"$listUrl?$param$suffix")

  private val GeneralName = "general"
  private val Tag = "tagfiltertest"
  private val TopicText = "текст топика фильтра по тегу"

  /** Тем с тегом и без него в проверке фильтра */
  private val Tagged = 2
  private val Untagged = 2
end TopicListControllerIntegrationTest
