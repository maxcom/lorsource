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

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.{Bean, Configuration, ImportResource}
import org.springframework.test.context.ContextConfiguration
import scalikejdbc.*

import ru.org.linux.auth.{AuthorizedSession, IpBlockInfo, NonAuthorizedSession}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.TransactionalTestSupport
import ru.org.linux.tracker.TrackerFilterEnum
import ru.org.linux.user.{Profile, UserDao, UserService}

@ContextConfiguration(classes = Array(classOf[GroupListDaoIntegrationTestConfiguration]))
class GroupListDaoIntegrationTest extends FunSuite with TransactionalTestSupport:

  @Autowired
  var groupListDao: GroupListDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  @Autowired
  var userDao: UserDao = scala.compiletime.uninitialized

  private lazy val anonymousSession: NonAuthorizedSession =
    NonAuthorizedSession(userDao.getUser(UserService.AnonymousUserId), IpBlockInfo("127.0.0.1"))

  @Autowired
  var groupDao: GroupDao = scala.compiletime.uninitialized

  test("getGroupTrackerTopicsNonAuthorized"):
    val topics = groupListDao.getGroupTrackerTopics(126, 0, None)(using anonymousSession)
    assert(topics != null, "Topics should not be null")

  test("getGroupTrackerTopicsAuthorized"):
    val user = userDao.getUser(1)
    val session = AuthorizedSession(
      user,
      corrector = false,
      moderator = false,
      administrator = false,
      profile = Profile.DEFAULT,
      ipBlockInfo = IpBlockInfo("127.0.0.1"))
    val topics = groupListDao.getGroupTrackerTopics(126, 0, None)(using session)
    assert(topics != null, "Topics should not be null")

  test("getGroupListTopicsNonAuthorized"):
    val topics =
      groupListDao.getGroupListTopics(126, 0, showIgnored = false, showDeleted = false, yearMonth = None, tagId = None)(
        using anonymousSession)
    assert(topics != null, "Topics should not be null")

  test("getGroupListTopicsWithYearMonth"):
    val topics =
      groupListDao.getGroupListTopics(
        126,
        0,
        showIgnored = false,
        showDeleted = false,
        yearMonth = Some((2025, 1)),
        tagId = None)(using anonymousSession)
    assert(topics != null, "Topics should not be null")

  test("getGroupStickyTopicsNonAuthorized"):
    val group = groupDao.getGroup(126)
    val topics = groupListDao.getGroupStickyTopics(group, None)(using anonymousSession)
    assert(topics != null, "Sticky topics should not be null")

  test("getTrackerTopicsAll"):
    val topics = groupListDao.getTrackerTopics(TrackerFilterEnum.ALL, 0)(using anonymousSession)
    assert(topics != null, "Tracker topics should not be null")

  test("getTrackerTopicsMain"):
    val topics = groupListDao.getTrackerTopics(TrackerFilterEnum.MAIN, 0)(using anonymousSession)
    assert(topics != null, "Tracker topics should not be null")

  test("getTrackerTopicsNotalks"):
    val topics = groupListDao.getTrackerTopics(TrackerFilterEnum.NOTALKS, 0)(using anonymousSession)
    assert(topics != null, "Tracker topics should not be null")

  test("getTrackerTopicsTech"):
    val topics = groupListDao.getTrackerTopics(TrackerFilterEnum.TECH, 0)(using anonymousSession)
    assert(topics != null, "Tracker topics should not be null")

  test("getTrackerTopicsAuthorized"):
    val user = userDao.getUser(1)
    val session = AuthorizedSession(
      user,
      corrector = false,
      moderator = false,
      administrator = false,
      profile = Profile.DEFAULT,
      ipBlockInfo = IpBlockInfo("127.0.0.1"))
    val topics = groupListDao.getTrackerTopics(TrackerFilterEnum.MAIN, 0)(using session)
    assert(topics != null, "Tracker topics should not be null")

  test("trackerTopicsResultsStructure"):
    val topics = groupListDao.getTrackerTopics(TrackerFilterEnum.ALL, 0)(using anonymousSession)
    topics.foreach { topic =>
      assertNotEquals(topic.topicId, 0, "Topic ID should not be 0")
      assertNotEquals(topic.topicAuthor, 0, "Topic author should not be 0")
      assert(topic.groupTitle != null, "Group title should not be null")
      assert(topic.groupUrlName != null, "Group URL name should not be null")
      assert(topic.section > 0, "Section should be positive")
    }

  private val GalleryGroupId = 4962 // группа «Скриншоты» премодерируемой секции «Галерея»

  test("trackerCommitedTopicRisesToTop"):
    val topicId = springDB.run:
      val id = sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get
      sql"""INSERT INTO topics (id, groupid, userid, title, moderate, postdate, lastmod, deleted, draft)
            VALUES ($id, $GalleryGroupId, 1, 'Топик для проверки сортировки трекера', 'f',
                    CURRENT_TIMESTAMP - '30 days'::interval, CURRENT_TIMESTAMP, 'f', 'f')""".update.apply()
      id

    val before = groupListDao.getTrackerTopics(TrackerFilterEnum.ALL, 0)(using anonymousSession)
    assert(!before.exists(_.topicId == topicId), "старый неподтверждённый топик не должен попадать в трекер")

    // подтверждение (эквивалент TopicDao.commit)
    springDB.run:
      sql"""UPDATE topics SET moderate='t', commitby=1, commitdate=CURRENT_TIMESTAMP, lastmod=CURRENT_TIMESTAMP
            WHERE id = $topicId AND NOT moderate""".update.apply()

    val after = groupListDao.getTrackerTopics(TrackerFilterEnum.ALL, 0)(using anonymousSession)
    assert(after.exists(_.topicId == topicId), "подтверждённый топик должен попасть в трекер")
    assertEquals(after.head.topicId, topicId, "подтверждённый топик должен подняться на первое место (по commitdate)")
    assert(after.head.commitLast, "строка подтверждённого топика без комментариев датирована подтверждением")

    val groupTracker = groupListDao.getGroupTrackerTopics(GalleryGroupId, 0, None)(using anonymousSession)
    assert(groupTracker.exists(_.topicId == topicId), "подтверждённый топик должен попасть в активные темы группы")
    assert(
      groupTracker.exists(row => row.topicId == topicId && row.commitLast),
      "в активных темах группы строка тоже датирована подтверждением")

    val newTopics =
      groupListDao.getGroupListTopics(
        GalleryGroupId,
        0,
        showIgnored = false,
        showDeleted = false,
        yearMonth = None,
        tagId = None)(using anonymousSession)
    assert(newTopics.exists(_.topicId == topicId), "подтверждённый топик должен попасть в новые темы группы")
    assert(
      newTopics.forall(!_.commitLast),
      "новые темы сортируются по дате топика — подтверждение не датировало строку")

  test("trackerCommitLastOnlyWhenConfirmationIsTheLastEvent"):
    val commenterId = springDB.run:
      sql"SELECT id FROM users WHERE nick = 'svu'".map(rs => rs.int(1)).single.apply().get

    val (uncommitedId, commentedId) = springDB.run:
      val uncommitedId = sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get
      sql"""INSERT INTO topics (id, groupid, userid, title, moderate, postdate, lastmod, deleted, draft)
            VALUES ($uncommitedId, $GalleryGroupId, 1, 'Неподтверждённый топик', 'f', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,
                    'f', 'f')""".update.apply()

      // подтверждён час назад, комментарий оставлен только что: строка датирована комментарием
      val commentedId = sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get
      sql"""INSERT INTO topics (id, groupid, userid, title, moderate, commitby, commitdate, postdate, lastmod, deleted, draft)
            VALUES ($commentedId, $GalleryGroupId, 1, 'Подтверждённый топик со свежим комментарием', 't', 1,
                    CURRENT_TIMESTAMP - '1 hour'::interval, CURRENT_TIMESTAMP - '2 hours'::interval, CURRENT_TIMESTAMP,
                    'f', 'f')""".update.apply()

      val commentId = sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get
      sql"""INSERT INTO comments (id, userid, title, postdate, replyto, deleted, topic, postip, ua_id)
            VALUES ($commentId, $commenterId, 'Комментарий новее подтверждения', CURRENT_TIMESTAMP, NULL, 'f', $commentedId,
                    '127.0.0.1'::inet, create_user_agent('GroupListDaoIntegrationTest'))""".update.apply()
      sql"INSERT INTO msgbase (id, message) VALUES ($commentId, 'комментарий новее подтверждения')".update.apply()

      (uncommitedId, commentedId)

    val rows = groupListDao.getTrackerTopics(TrackerFilterEnum.ALL, 0)(using anonymousSession)

    val uncommited = rows
      .find(_.topicId == uncommitedId)
      .getOrElse(fail("неподтверждённый топик должен попадать в трекер с фильтром ALL"))
    assert(uncommited.uncommited)
    assert(!uncommited.commitLast, "строка неподтверждённого топика датирована созданием — выводится автор")

    val commented = rows
      .find(_.topicId == commentedId)
      .getOrElse(fail("подтверждённый топик со свежим комментарием должен попадать в трекер"))
    assertEquals(commented.lastCommentBy, Some(commenterId))
    assert(!commented.commitLast, "комментарий новее подтверждения — выводится автор комментария")

  test("groupListsOpenOneYear"):
    // подтверждённые темы без комментариев: и в «Новых», и в «Активных» строка датирована датой темы
    val (nineMonthsAgo, thirteenMonthsAgo) = springDB.run:
      val nineMonthsAgo = sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get
      sql"""INSERT INTO topics (id, groupid, userid, title, moderate, postdate, lastmod, deleted, draft)
            VALUES ($nineMonthsAgo, $GalleryGroupId, 1, 'Тема девятимесячной давности', 't',
                    CURRENT_TIMESTAMP - '9 months'::interval, CURRENT_TIMESTAMP - '9 months'::interval, 'f', 'f')"""
        .update
        .apply()

      val thirteenMonthsAgo = sql"select nextval('s_msgid') as msgid".map(rs => rs.int("msgid")).single.apply().get
      sql"""INSERT INTO topics (id, groupid, userid, title, moderate, postdate, lastmod, deleted, draft)
            VALUES ($thirteenMonthsAgo, $GalleryGroupId, 1, 'Тема год и месяц назад', 't',
                    CURRENT_TIMESTAMP - '13 months'::interval, CURRENT_TIMESTAMP - '13 months'::interval, 'f', 'f')"""
        .update
        .apply()

      (nineMonthsAgo, thirteenMonthsAgo)

    val newTopics =
      groupListDao.getGroupListTopics(
        GalleryGroupId,
        0,
        showIgnored = false,
        showDeleted = false,
        yearMonth = None,
        tagId = None)(using anonymousSession)

    assert(
      newTopics.exists(_.topicId == nineMonthsAgo),
      "список открывается за год: тема девятимесячной давности ещё в нём")
    assert(!newTopics.exists(_.topicId == thirteenMonthsAgo), "тема старше года — только в архиве по месяцам")

    val activeTopics = groupListDao.getGroupTrackerTopics(GalleryGroupId, 0, None)(using anonymousSession)

    assert(activeTopics.exists(_.topicId == nineMonthsAgo), "тема девятимесячной давности входит в «Активные»")
    assert(!activeTopics.exists(_.topicId == thirteenMonthsAgo), "тема старше года не входит в «Активные»")

end GroupListDaoIntegrationTest

@Configuration @ImportResource(Array("classpath:database.xml", "classpath:common.xml"))
class GroupListDaoIntegrationTestConfiguration:

  @Bean
  def groupListDao(springDB: SpringDB): GroupListDao = new GroupListDao(springDB)

  @Bean
  def groupDao(springDB: SpringDB): GroupDao = new GroupDao(springDB)

  @Bean
  def userDao(springDB: SpringDB): UserDao = new UserDao(springDB)

end GroupListDaoIntegrationTestConfiguration
