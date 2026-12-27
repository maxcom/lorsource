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

import ru.org.linux.auth.{AccessViolationException, AuthorizedSession, IpBlockInfo}
import ru.org.linux.group.Group
import ru.org.linux.reaction.Reactions
import ru.org.linux.topic.Topic
import ru.org.linux.user.{Profile, User}

/** Юнит-тесты [[ResolveChecker]]: кто может отметить тему как решённую и какая причина называется. */
class ResolveCheckerTest extends FunSuite:
  private val GroupId = 1
  private val AuthorId = 7
  private val OtherId = 8

  private def check(
      topic: Topic = makeTopic(),
      session: AuthorizedSession = author,
      group: Group = makeGroup()): Permission = ResolveChecker.check(group, topic)(using session)

  private def assertRestricted(permission: Permission, reason: String)(using Location): Unit =
    assert(permission.restricted, s"ожидался запрет, получено $permission")
    assertEquals(permission.reason, reason)

  private def makeUser(id: Int, canmod: Boolean = false, frozenUntil: Timestamp = null): User =
    User(
      nick = "user",
      id = id,
      canmod = canmod,
      candel = false,
      anonymous = false,
      corrector = false,
      blocked = false,
      password = "password",
      score = 100,
      maxScore = 100,
      photo = null,
      email = null,
      fullName = null,
      unreadEvents = 0,
      frozenUntil = frozenUntil,
      activated = true
    )

  private def makeSession(
      user: User,
      moderator: Boolean = false,
      ipBlockInfo: IpBlockInfo = IpBlockInfo("127.0.0.1")): AuthorizedSession =
    AuthorizedSession(
      user,
      corrector = false,
      moderator = moderator,
      administrator = false,
      profile = Profile.DEFAULT,
      ipBlockInfo = ipBlockInfo)

  /** Автор темы. */
  private def author: AuthorizedSession = makeSession(makeUser(id = AuthorId))

  /** Зарегистрированный пользователь — не автор темы и не модератор. */
  private def other: AuthorizedSession = makeSession(makeUser(id = OtherId))

  private def moderator: AuthorizedSession = makeSession(makeUser(id = OtherId, canmod = true), moderator = true)

  private def frozenAuthor: AuthorizedSession = makeSession(makeUser(id = AuthorId, frozenUntil = frozenUntil))

  private def frozenUntil: Timestamp = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))

  /** IP заблокирован модераторами; allowPosting — блокировка разрешает постинг зарегистрированным. */
  private def blockedIp(allowPosting: Boolean): IpBlockInfo =
    IpBlockInfo(
      initialized = true,
      ip = "127.0.0.1",
      reason = "test",
      banDate = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS)),
      originalDate = null,
      moderator = 0,
      allowPosting = allowPosting,
      captchaRequired = false
    )

  private def makeGroup(resolvable: Boolean = true): Group =
    Group(
      premoderated = false,
      pollPostAllowed = false,
      linksAllowed = false,
      sectionId = 1,
      defaultLinkText = "",
      urlName = "test",
      image = "",
      topicRestriction = 0,
      commentsRestriction = 0,
      id = GroupId,
      stat3 = 0,
      resolvable = resolvable,
      title = "Test Group",
      info = "",
      longInfo = "",
      excludedTags = ""
    )

  private def makeTopic(deleted: Boolean = false): Topic =
    Topic(
      id = 1,
      postscore = -9999,
      sticky = false,
      linktext = null,
      url = null,
      rawTitle = "title",
      authorUserId = AuthorId,
      groupId = GroupId,
      deleted = deleted,
      expired = false,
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

  // === check ===

  test("author is permitted"):
    assert(check().permitted)

  test("moderator is permitted in a topic of another author"):
    assert(check(session = moderator).permitted)

  test("another user is restricted"):
    assertRestricted(check(session = other), "только для автора или модератора")

  test("group without resolved marks is restricted for the author and the moderator"):
    val group = makeGroup(resolvable = false)

    assertRestricted(check(group = group), "в данной группе нельзя помечать темы как решенные")
    assertRestricted(check(group = group, session = moderator), "в данной группе нельзя помечать темы как решенные")

  test("deleted topic is restricted for the author and the moderator"):
    val deleted = makeTopic(deleted = true)

    assertRestricted(check(topic = deleted), "нельзя помечать удаленные темы как решенные")
    assertRestricted(check(topic = deleted, session = moderator), "нельзя помечать удаленные темы как решенные")

  test("frozen author is restricted"):
    assertRestricted(check(session = frozenAuthor), "установлен режим только для чтения")

  test("frozen moderator is restricted"):
    val frozenModerator = makeSession(
      makeUser(id = OtherId, canmod = true, frozenUntil = frozenUntil),
      moderator = true)

    assertRestricted(check(session = frozenModerator), "установлен режим только для чтения")

  test("expired freeze is permitted"):
    val until = Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS))

    assert(check(session = makeSession(makeUser(id = AuthorId, frozenUntil = until))).permitted)

  test("frozen user is told about the freeze, not about the ownership"):
    val frozenOther = makeSession(makeUser(id = OtherId, frozenUntil = frozenUntil))

    assertRestricted(check(session = frozenOther), "установлен режим только для чтения")

  test("deleted topic is explained before freeze"):
    assertRestricted(
      check(topic = makeTopic(deleted = true), session = frozenAuthor),
      "нельзя помечать удаленные темы как решенные")

  test("blocked IP is restricted unless registered posting is allowed"):
    assertRestricted(
      check(session = makeSession(author.user, ipBlockInfo = blockedIp(allowPosting = false))),
      "постинг с этого IP адреса заблокирован")
    assert(check(session = makeSession(author.user, ipBlockInfo = blockedIp(allowPosting = true))).permitted)

  // === checkOrThrow ===

  test("checkOrThrow names the restriction"):
    val e = intercept[AccessViolationException](check(session = frozenAuthor).checkOrThrow())

    assertEquals(e.getMessage, "Ограничение: установлен режим только для чтения")
end ResolveCheckerTest
