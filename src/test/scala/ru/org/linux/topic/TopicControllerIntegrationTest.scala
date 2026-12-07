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
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.web.WebAppConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.{redirectedUrl, status}
import org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup
import org.springframework.web.context.WebApplicationContext
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.IpBlockInfo
import ru.org.linux.section.Section
import ru.org.linux.test.{DemoDb, SpringTestSupport}
import ru.org.linux.user.{Profile, UserService}

/** Топики берутся из demo.db запросом, а не по фиксированным id: слепок перегенерируют, и окно среза движется. */
object TopicControllerIntegrationTest:
  /** Топик форума с комментарием и его адрес. */
  private val ForumTopic = DemoDb.expiredForumTopic(0)
  private val ForumTopicUrl = s"/${Section.getUrlName(Section.Forum)}/${ForumTopic.group}/${ForumTopic.id}"

  /** Публичный топик без комментариев — его адрес. */
  private val NoCommentsTopicUrl: String =
    DemoDb.run:
      sql"""SELECT t.id, g.section, g.urlname
            FROM topics t
              JOIN groups g ON g.id = t.groupid
              JOIN sections s ON s.id = g.section
            WHERE NOT t.deleted AND NOT t.draft AND (t.moderate OR NOT s.moderate) AND t.stat1 = 0
            ORDER BY t.id
            LIMIT 1"""
        .map(rs => s"/${Section.getUrlName(rs.int("section"))}/${rs.string("urlname")}/${rs.int("id")}")
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет топика без комментариев"))

@WebAppConfiguration
@ContextConfiguration(classes = Array(classOf[TopicIntegrationTestConfiguration], classOf[PekkoConfiguration]))
class TopicControllerIntegrationTest extends FunSuite with SpringTestSupport:
  import TopicControllerIntegrationTest.*

  @Autowired
  var wac: WebApplicationContext = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  private var mockMvc: MockMvc = scala.compiletime.uninitialized

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)
    val defaultReq = get("/")
    defaultReq.requestAttr("currentUser", userService.getAnonymous)
    defaultReq.requestAttr("ipBlockInfo", IpBlockInfo("127.0.0.1"))

    val builder = webAppContextSetup(wac)
    builder.defaultRequest(defaultReq)
    mockMvc = builder.build()

  /** Число страниц выбранного топика для профиля по умолчанию: заранее неизвестно, сколько в нём комментариев. */
  private def pages(topicId: Int): Int = topicDao.getById(topicId).getPageCount(Profile.DEFAULT.messages)

  test("jumpToComment"):
    mockMvc
      .perform(get(s"$ForumTopicUrl?cid=${ForumTopic.commentId}"))
      .andExpect(status.isFound)
      .andExpect(redirectedUrl(s"$ForumTopicUrl#comment-${ForumTopic.commentId}"))

  test("loadBase"):
    mockMvc.perform(get(ForumTopicUrl)).andExpect(status.isOk)

  test("loadBaseZeroComments"):
    mockMvc.perform(get(NoCommentsTopicUrl)).andExpect(status.isOk)

  test("wrongPage"):
    // страница за концом ведёт на последнюю (TopicController.getMessage)
    val beyondLast = s"$ForumTopicUrl/page${pages(ForumTopic.id) + 10}"

    mockMvc
      .perform(get(beyondLast))
      .andExpect(status.isFound)
      .andExpect(redirectedUrl(topicDao.getById(ForumTopic.id).getLinkPage(pages(ForumTopic.id) - 1)))

  test("zeroCommentsWrongPage"):
    mockMvc
      .perform(get(s"$NoCommentsTopicUrl/page10"))
      .andExpect(status.isFound)
      .andExpect(redirectedUrl(NoCommentsTopicUrl))

end TopicControllerIntegrationTest
