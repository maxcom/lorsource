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
package ru.org.linux.group

import java.util

import scala.concurrent.Future
import scala.concurrent.duration.Deadline
import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.mockito.ArgumentMatchers.{any, anyBoolean, eq as eqTo}
import org.mockito.Mockito.{mock, reset, when}
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.{Bean, Configuration}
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

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{IpBlockInfo, UserDetailsImpl}
import ru.org.linux.rights.AddTopicChecker
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.tag.{TagInfo, TagRef, TagService}
import ru.org.linux.test.{DemoDb, SpringTestSupport}
import ru.org.linux.topic.{ArchiveDao, TopicIntegrationTestConfiguration, TopicPrepareService}
import ru.org.linux.topic.TopicListController.ForumFilter
import ru.org.linux.user.{Profile, User, UserService}

/** Список тем форума со вкладками тегов. Активные теги приходят из OpenSearch, а в демо-данных тегов у тем нет, и
  * настоящий TagService всегда отдаёт пустой список — сервис подменён, теги задаёт тест.
  */
@WebAppConfiguration
@ContextConfiguration(classes = Array(
  classOf[TopicIntegrationTestConfiguration],
  classOf[PekkoConfiguration],
  classOf[GroupControllerIntegrationTestConfiguration]))
class GroupControllerIntegrationTest extends FunSuite with SpringTestSupport:
  import GroupControllerIntegrationTest.*

  @Autowired
  var wac: WebApplicationContext = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var tagService: TagService = scala.compiletime.uninitialized

  private var mockMvc: MockMvc = scala.compiletime.uninitialized

  /** Обычный пользователь: права в тесте задаёт loginAs, флаги учётной записи в базе не важны */
  private var plainUser: User = scala.compiletime.uninitialized

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)

    plainUser = userService.getUser(DemoDb.PlainUser)

    // мок общий на весь кешируемый контекст
    reset(tagService)
    when(tagService.getActiveTopTags(any[Section](), any[Option[Group]](), any[Option[ForumFilter]](), any[Deadline]()))
      .thenReturn(Future.successful(ActiveTags))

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

  /** Вход с заданными правами: контроллер узнаёт администратора по ROLE_ADMIN, а не по флагам в базе */
  private def loginAs(user: User, profile: Profile = Profile.DEFAULT, authorities: String*): Unit =
    val granted: Seq[GrantedAuthority] = ("ROLE_ANONYMOUS" +: authorities).map(new SimpleGrantedAuthority(_))

    val details = new UserDetailsImpl(user, granted.asJava, profile)

    SecurityContextHolder
      .getContext
      .setAuthentication(new UsernamePasswordAuthenticationToken(details, null, granted.asJava))
  end loginAs

  /** Контроллер отвечает CompletionStage: MockMvc начинает асинхронную обработку, ответ разбирается повторным запросом
    * asyncDispatch.
    */
  private def forum(requestBuilder: MockHttpServletRequestBuilder): ResultActions =
    val started = mockMvc.perform(requestBuilder).andExpect(request().asyncStarted()).andReturn()
    mockMvc.perform(asyncDispatch(started))
  end forum

  private def forumModel(requestBuilder: MockHttpServletRequestBuilder): util.Map[String, AnyRef] =
    forum(requestBuilder).andExpect(status.isOk).andReturn().getModelAndView.getModel
  end forumModel

  private def tabs(model: util.Map[String, AnyRef]): Seq[TagTab] =
    if model.containsKey("tagTabs") then
      model.get("tagTabs").asInstanceOf[util.List[TagTab]].asScala.toList
    else
      Nil
  end tabs

  test("анониму — активные теги в описании форума, вкладок нет"):
    val model = forumModel(get(TalksUrl))

    assertEquals(tabs(model), Nil)
    assertEquals(
      model.get("activeTags").asInstanceOf[util.List[TagRef]].asScala.map(_.name).toList,
      ActiveTags.map(_.name))

  test("пользователю и модератору — как анониму: на время проверки вкладки видит только администратор"):
    loginAs(plainUser)
    assertEquals(tabs(forumModel(get(TalksUrl))), Nil)

    loginAs(plainUser, authorities = "ROLE_MODERATOR")
    assertEquals(tabs(forumModel(get(TalksUrl))), Nil)

  test("администратору — «все» и активные теги, каждая вкладка ведёт на первую страницу"):
    loginAs(plainUser, authorities = "ROLE_ADMIN")

    val model = forumModel(get(TalksUrl))

    assertEquals(
      tabs(model),
      Seq(
        TagTab("все", TalksUrl, current = true),
        TagTab("c++", s"$TalksUrl?tag=c%2B%2B", current = false),
        TagTab("gnome", s"$TalksUrl?tag=gnome", current = false),
        TagTab("железо", s"$TalksUrl?tag=%D0%B6%D0%B5%D0%BB%D0%B5%D0%B7%D0%BE", current = false)
      )
    )

  test("вкладки показываются и на второй странице списка, адреса ведут на первую"):
    loginAs(plainUser, authorities = "ROLE_ADMIN")

    val model = forumModel(get(TalksUrl).param("offset", "20"))

    assertEquals(tabs(model).map(_.label), AllTabLabels)
    assertEquals(tabs(model).head, TagTab("все", TalksUrl, current = true))

  test("вкладки сохраняют вид «Активные» и фильтр игнорируемых, плюс в имени тега кодируется"):
    when(tagService.getTagInfo(eqTo("c++"), anyBoolean())).thenReturn(Some(TagInfo("c++", 50, 623)))
    loginAs(plainUser, authorities = "ROLE_ADMIN")

    val model = forumModel(get(TalksUrl).param("tag", "c++").param("lastmod", "true").param("showignored", "true"))

    assertEquals(
      tabs(model),
      Seq(
        TagTab("все", s"$TalksUrl?lastmod=true&showignored=true", current = false),
        TagTab("c++", s"$TalksUrl?tag=c%2B%2B&lastmod=true&showignored=true", current = true),
        TagTab("gnome", s"$TalksUrl?tag=gnome&lastmod=true&showignored=true", current = false),
        TagTab(
          "железо",
          s"$TalksUrl?tag=%D0%B6%D0%B5%D0%BB%D0%B5%D0%B7%D0%BE&lastmod=true&showignored=true",
          current = false)
      )
    )

  test("тег из адреса, которого нет среди активных, — последняя активная вкладка"):
    when(tagService.getTagInfo(eqTo("foo"), anyBoolean())).thenReturn(Some(TagInfo("foo", 1, 700)))
    loginAs(plainUser, authorities = "ROLE_ADMIN")

    val tabsOfTag = tabs(forumModel(get(TalksUrl).param("tag", "foo")))

    assertEquals(tabsOfTag.map(_.label), AllTabLabels :+ "foo")
    assertEquals(tabsOfTag.last, TagTab("foo", s"$TalksUrl?tag=foo", current = true))

  test("активных тегов нет — вкладок нет и у администратора"):
    when(tagService.getActiveTopTags(any[Section](), any[Option[Group]](), any[Option[ForumFilter]](), any[Deadline]()))
      .thenReturn(Future.successful(Seq.empty))
    loginAs(plainUser, authorities = "ROLE_ADMIN")

    val model = forumModel(get(TalksUrl))

    assertEquals(tabs(model), Nil)
    assert(!model.containsKey("activeTags"))

  test("в архиве по месяцам вкладок нет"):
    loginAs(plainUser, authorities = "ROLE_ADMIN")

    val model = forumModel(get("/forum/talks/2000/1"))

    assertEquals(tabs(model), Nil)

  test("старый вид форума остаётся прежним"):
    loginAs(plainUser, Profile.DEFAULT.copy(oldTracker = true), authorities = "ROLE_ADMIN")

    forum(get(TalksUrl)).andExpect(status.isOk).andExpect(view().name("group"))
end GroupControllerIntegrationTest

object GroupControllerIntegrationTest:
  val TalksUrl = "/forum/talks/"

  val ActiveTags: Seq[TagRef] = Seq(TagRef("c++", None), TagRef("gnome", None), TagRef("железо", None))

  val AllTabLabels: Seq[String] = "все" +: ActiveTags.map(_.name)
end GroupControllerIntegrationTest

@Configuration
class GroupControllerIntegrationTestConfiguration:
  /** Подменяет отсканированный сервис: мок @Bean имеет приоритет над определением из component scan */
  @Bean
  def tagService: TagService = mock(classOf[TagService])

  @Bean
  def groupController(
      groupService: GroupService,
      archiveDao: ArchiveDao,
      sectionService: SectionService,
      prepareService: GroupInfoPrepareService,
      groupPermissionService: GroupPermissionService,
      groupListDao: GroupListDao,
      tagService: TagService,
      topicPrepareService: TopicPrepareService,
      addTopicChecker: AddTopicChecker): GroupController =
    new GroupController(
      groupService,
      archiveDao,
      sectionService,
      prepareService,
      groupPermissionService,
      groupListDao,
      tagService,
      topicPrepareService,
      addTopicChecker)
end GroupControllerIntegrationTestConfiguration
