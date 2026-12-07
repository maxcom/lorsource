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
package ru.org.linux.rights

import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit

import munit.{FunSuite, Location}
import org.mockito.ArgumentMatchers.{any, anyBoolean, anyInt}
import org.mockito.Mockito.{mock, never, verify, when}

import ru.org.linux.auth.{AccessViolationException, AnySession, AuthorizedSession, IpBlockInfo, NonAuthorizedSession}
import ru.org.linux.msgbase.DeleteInfoDao
import ru.org.linux.reaction.Reactions
import ru.org.linux.site.{DeleteInfo, MessageNotFoundException}
import ru.org.linux.topic.Topic
import ru.org.linux.topic.TopicPermissionService.ViewDeletedScore
import ru.org.linux.user.{Profile, User}

/** Юнит-тесты [[ViewDeletedTopicChecker]]: кто может смотреть удаленные топики и какая причина называется. */
class ViewDeletedTopicCheckerTest extends FunSuite:
  private val TopicId = 1
  private val AuthorId = 7
  private val OtherId = 8

  private val Viewer = makeSession(makeUser(id = OtherId, score = 200))

  // в munit экземпляр класса один на все тесты, поэтому мок пересоздается перед каждым тестом
  private var slowModeChecker: SlowModeChecker = scala.compiletime.uninitialized
  private var deleteInfoDao: DeleteInfoDao = scala.compiletime.uninitialized
  private var checker: ViewDeletedTopicChecker = scala.compiletime.uninitialized

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)
    slowModeChecker = mock(classOf[SlowModeChecker])
    // null из мока в restrict(chain) дал бы MatchError
    when(slowModeChecker.checkChain(any[User])).thenReturn(Unrestricted)
    deleteInfoDao = mock(classOf[DeleteInfoDao])
    // по умолчанию топик удален недавно
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(Some(makeDeleteInfo(1)))
    checker = ViewDeletedTopicChecker(deleteInfoDao, slowModeChecker)

  private def check(
      topic: Topic = makeTopic(),
      topicAuthor: User = makeUser(id = AuthorId, score = 0),
      session: AnySession = Viewer): Permission = checker.checkViewDeletedTopic(topic, topicAuthor)(using session)

  private def assertRestricted(permission: Permission, reason: String)(using Location): Unit =
    assert(permission.restricted, s"ожидался запрет, получено $permission")
    assertEquals(permission.reason, reason)

  private def makeUser(
      id: Int,
      score: Int,
      canmod: Boolean = false,
      frozenUntil: Timestamp = null,
      anonymous: Boolean = false): User =
    User(
      nick = "user",
      id = id,
      canmod = canmod,
      candel = false,
      anonymous = anonymous,
      corrector = false,
      blocked = false,
      password = "password",
      score = score,
      maxScore = score,
      photo = null,
      email = null,
      fullName = null,
      unreadEvents = 0,
      frozenUntil = frozenUntil,
      activated = true
    )

  private def makeSession(user: User, moderator: Boolean = false): AuthorizedSession =
    AuthorizedSession(
      user,
      corrector = false,
      moderator = moderator,
      administrator = false,
      profile = Profile.DEFAULT,
      ipBlockInfo = IpBlockInfo("127.0.0.1"))

  private def author(score: Int, frozenUntil: Timestamp = null): AuthorizedSession =
    makeSession(makeUser(id = AuthorId, score, frozenUntil = frozenUntil))

  private def anonymousSession: NonAuthorizedSession =
    NonAuthorizedSession(makeUser(id = 2, score = 0, anonymous = true), IpBlockInfo("127.0.0.1"))

  private def makeTopic(expired: Boolean = false): Topic =
    Topic(
      id = TopicId,
      postscore = -9999,
      sticky = false,
      linktext = null,
      url = null,
      rawTitle = "title",
      authorUserId = AuthorId,
      groupId = 1,
      deleted = true,
      expired = expired,
      commitby = 0,
      postdate = Timestamp.from(Instant.now()),
      commitDate = null,
      groupUrl = "test",
      lastModified = Timestamp.from(Instant.now()),
      sectionId = 1,
      commentCount = 0,
      commited = false,
      notop = false,
      userAgentId = 0,
      postIP = "127.0.0.1",
      resolved = false,
      minor = false,
      draft = false,
      allowAnonymous = false,
      reactions = Reactions.empty,
      expireDate = null,
      openWarnings = 0,
      scoreLoss = 0
    )

  private def makeDeleteInfo(daysAgo: Long): DeleteInfo =
    DeleteInfo(OtherId, "test", Timestamp.from(Instant.now().minus(daysAgo, ChronoUnit.DAYS)), None)

  // === checkViewDeletedTopic ===

  test("moderator is permitted in any topic"):
    val session = makeSession(makeUser(id = OtherId, score = 0), moderator = true)

    assert(check(makeTopic(expired = true), session = session).permitted)
    verify(deleteInfoDao, never()).getDeleteInfo(anyInt(), anyBoolean())
    verify(slowModeChecker, never()).checkChain(any[User])

  test("author sees own fresh deleted topic"):
    assert(check(session = author(score = 0)).permitted)
    // автору не важны ни score, ни slow mode
    verify(slowModeChecker, never()).checkChain(any[User])

  test("author cannot see own topic deleted 15 days ago"):
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(Some(makeDeleteInfo(15)))

    assertRestricted(check(session = author(score = 0)), "топик удален более 14 дней назад")

  test("missing delete info means deleted long ago for the author too"):
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(None)

    assertRestricted(check(session = author(score = 0)), "топик удален более 14 дней назад")

  test("frozen author is restricted"):
    val frozenUntil = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))

    assertRestricted(
      check(session = author(score = 0, frozenUntil = frozenUntil)),
      "установлен режим только для чтения")

  test("delete expire is explained before freeze for the author too"):
    val frozenUntil = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(Some(makeDeleteInfo(15)))

    assertRestricted(check(session = author(score = 0, frozenUntil = frozenUntil)), "топик удален более 14 дней назад")

  test("author cannot see own expired deleted topic"):
    assertRestricted(check(makeTopic(expired = true), session = author(score = 0)), "топик перемещен в архив")

  test("anonymous is restricted"):
    assertRestricted(check(session = anonymousSession), "только для зарегистрированных")

  test("score 200 is enough, 199 is not"):
    assert(check().permitted)

    assertRestricted(
      check(session = makeSession(makeUser(id = OtherId, score = 199))),
      s"низкий score < $ViewDeletedScore")

  test("topic deleted 13 days ago can be viewed"):
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(Some(makeDeleteInfo(13)))

    assert(check().permitted)

  test("topic deleted 15 days ago cannot be viewed"):
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(Some(makeDeleteInfo(15)))

    assertRestricted(check(), "топик удален более 14 дней назад")

  test("missing delete info means deleted long ago"):
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(None)

    assertRestricted(check(), "топик удален более 14 дней назад")

  test("frozen user is restricted"):
    val frozenUntil = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))

    assertRestricted(
      check(session = makeSession(makeUser(id = OtherId, score = 200, frozenUntil = frozenUntil))),
      "установлен режим только для чтения")

  test("slow mode reason is propagated"):
    when(slowModeChecker.checkChain(any[User])).thenReturn(
      Restricted("превышен лимит нарушений правил за последние 3 дня"))

    assertRestricted(check(), "превышен лимит нарушений правил за последние 3 дня")

  test("slow mode is not consulted when score is too low"):
    check(session = makeSession(makeUser(id = OtherId, score = 50)))

    verify(slowModeChecker, never()).checkChain(any[User])

  test("topics of moderator authors are hidden"):
    assertRestricted(check(topicAuthor = makeUser(id = AuthorId, score = 0, canmod = true)), "автор топика — модератор")

  test("topic state is explained before user score"):
    assertRestricted(
      check(makeTopic(expired = true), session = makeSession(makeUser(id = OtherId, score = 50))),
      "топик перемещен в архив")

  test("delete expire is explained before freeze"):
    val frozenUntil = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))
    when(deleteInfoDao.getDeleteInfo(anyInt(), anyBoolean())).thenReturn(Some(makeDeleteInfo(15)))

    assertRestricted(
      check(session = makeSession(makeUser(id = OtherId, score = 200, frozenUntil = frozenUntil))),
      "топик удален более 14 дней назад")

  // === checkOrNotFound ===

  test("checkOrNotFound: anonymous gets not found"):
    val e = intercept[MessageNotFoundException] {
      check(session = anonymousSession).checkOrNotFound(TopicId, "Сообщение удалено")(using anonymousSession)
    }

    assertEquals(e.getMessage, "Сообщение удалено")

  test("checkOrNotFound: authorized gets violation with reason"):
    val e = intercept[AccessViolationException] {
      check(makeTopic(expired = true)).checkOrNotFound(TopicId, "Сообщение удалено")(using Viewer)
    }

    assertEquals(e.getMessage, "Сообщение удалено: топик перемещен в архив")

  test("checkOrNotFound: permitted passes"):
    check().checkOrNotFound(TopicId, "Сообщение удалено")(using Viewer)
end ViewDeletedTopicCheckerTest
