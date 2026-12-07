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
import org.apache.pekko.actor.typed.ActorRef
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.{Bean, Configuration, ImportResource}
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ContextConfiguration
import scalikejdbc.*

import ru.org.linux.auth.{IpBlockDao, PasswordEncoderImpl}
import ru.org.linux.edithistory.{EditHistoryDao, EditHistoryService}
import ru.org.linux.gallery.{ImageDao, ImageService}
import ru.org.linux.group.{GroupDao, GroupService}
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.{DeleteInfoDao, MsgbaseDao, UserAgentDao}
import ru.org.linux.poll.PollDao
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.section.{SectionDao, SectionDaoImpl, SectionService}
import ru.org.linux.spring.SiteConfig
import ru.org.linux.test.{DemoDb, SpringTestSupport}
import ru.org.linux.topic.TopicDaoIntegrationTest.*
import ru.org.linux.user.*
import ru.org.linux.util.bbcode.LorCodeService

@ContextConfiguration(classes = Array(classOf[TopicDaoIntegrationTestConfiguration]))
class TopicDaoIntegrationTest extends FunSuite with SpringTestSupport:
  @Autowired
  var topicDao: TopicDao = scala.compiletime.uninitialized

  @Autowired
  var sectionService: SectionService = scala.compiletime.uninitialized

  test("loadTopic"):
    val topic = topicDao.getById(TestTopic)

    assert(topic != null)
    assertEquals(topic.id, TestTopic)

  test("nextPrev"):
    val topic = topicDao.getById(TestTopic)
    val scrollMode = sectionService.getScrollMode(topic.sectionId)

    val nextTopic = topicDao.getNextMessage(topic, null, scrollMode)
    val prevTopic = topicDao.getPreviousMessage(topic, null, scrollMode)

    assert(nextTopic.isDefined)
    assert(prevTopic.isDefined)
    assert(topic.id != nextTopic.get.id)
    assert(topic.id != prevTopic.get.id)

end TopicDaoIntegrationTest

object TopicDaoIntegrationTest:
  /** Топик с соседями по разделу: getPreviousMessage и getNextMessage ищут топики того же раздела с более ранней и
    * более поздней датой подтверждения (commitdate), поэтому подходят только подтверждённые топики. Ищется, а не
    * пришпиливается к id: слепок demo.db перегенерируют.
    */
  lazy val TestTopic: Int =
    DemoDb.run:
      sql"""SELECT t.id
            FROM topics t
              JOIN groups g ON g.id = t.groupid
            WHERE NOT t.deleted AND NOT t.draft AND NOT t.sticky AND t.commitdate IS NOT NULL
              AND EXISTS (SELECT 1 FROM topics n JOIN groups ng ON ng.id = n.groupid
                          WHERE ng.section = g.section AND NOT n.deleted AND NOT n.draft AND NOT n.sticky
                            AND n.commitdate < t.commitdate)
              AND EXISTS (SELECT 1 FROM topics n JOIN groups ng ON ng.id = n.groupid
                          WHERE ng.section = g.section AND NOT n.deleted AND NOT n.draft AND NOT n.sticky
                            AND n.commitdate > t.commitdate)
            ORDER BY t.id
            LIMIT 1""".map(rs => rs.int("id")).single.apply().get

@Configuration @ImportResource(Array("classpath:database.xml", "classpath:common.xml"))
class TopicDaoIntegrationTestConfiguration:
  @Bean
  def passwordEncoder: PasswordEncoder = new PasswordEncoderImpl

  @Bean
  def groupDao(springDB: SpringDB) = new GroupDao(springDB)

  @Bean
  def groupService(groupDao: GroupDao) = new GroupService(groupDao)

  @Bean
  def sectionService(sectionDao: SectionDao) = new SectionService(sectionDao)

  @Bean
  def sectionDao(springDB: SpringDB) = new SectionDaoImpl(springDB)

  @Bean
  def topicDao(springDB: SpringDB) = new TopicDao(springDB)

  @Bean
  def userDao(springDB: SpringDB) = new UserDao(springDB)

  @Bean
  def userInvitesDao(springDB: SpringDB) = new UserInvitesDao(springDB)

  @Bean
  def imageDao(sectionService: SectionService, springDB: SpringDB) = new ImageDao(sectionService, springDB)

  @Bean
  def ipBlockDao(springDB: SpringDB) = new IpBlockDao(springDB)

  @Bean
  def imageService = Mockito.mock(classOf[ImageService])

  @Bean
  def ignoreListDao(springDB: SpringDB) = new IgnoreListDao(springDB)

  @Bean
  def profileDao(springDB: SpringDB) = new ProfileDao(springDB)

  @Bean
  def userService(
      siteConfig: SiteConfig,
      userDao: UserDao,
      ignoreListDao: IgnoreListDao,
      userInvitesDao: UserInvitesDao,
      userLogDao: UserLogDao,
      userAgentDao: UserAgentDao,
      springDB: SpringDB,
      profileDao: ProfileDao,
      passwordEncoder: PasswordEncoder,
      realtimeHubWS: ActorRef[RealtimeEventHub.Protocol]) =
    new UserService(
      siteConfig = siteConfig,
      userDao = userDao,
      ignoreListDao = ignoreListDao,
      userInvitesDao = userInvitesDao,
      userLogDao = userLogDao,
      userAgentDao = userAgentDao,
      profileDao = profileDao,
      springDB = springDB,
      passwordEncoder = passwordEncoder,
      realtimeHubWS = realtimeHubWS
    )

  @Bean(Array("realtimeHubWS"))
  def realtimeHub: ActorRef[RealtimeEventHub.Protocol] = Mockito.mock(classOf[ActorRef[RealtimeEventHub.Protocol]])

  @Bean
  def userLogDao = Mockito.mock(classOf[UserLogDao])

  @Bean
  def userAgentDao = Mockito.mock(classOf[UserAgentDao])

  @Bean
  def topicTagService = Mockito.mock(classOf[TopicTagService])

  @Bean
  def msgbaseDao = Mockito.mock(classOf[MsgbaseDao])

  @Bean
  def deleteInfoDao = Mockito.mock(classOf[DeleteInfoDao])

  @Bean
  def editHistoryService = Mockito.mock(classOf[EditHistoryService])

  @Bean
  def editHistoryDao = Mockito.mock(classOf[EditHistoryDao])

  @Bean
  def lorcodeService = Mockito.mock(classOf[LorCodeService])

  @Bean
  def textService = Mockito.mock(classOf[MessageTextService])

  @Bean
  def pollDao = Mockito.mock(classOf[PollDao])
end TopicDaoIntegrationTestConfiguration
