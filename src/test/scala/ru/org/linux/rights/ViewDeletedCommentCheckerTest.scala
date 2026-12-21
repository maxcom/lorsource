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
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{mock, never, verify, when}

import ru.org.linux.auth.{AccessViolationException, AnySession, AuthorizedSession, IpBlockInfo, NonAuthorizedSession}
import ru.org.linux.comment.Comment
import ru.org.linux.reaction.Reactions
import ru.org.linux.site.DeleteInfo
import ru.org.linux.topic.Topic
import ru.org.linux.topic.TopicPermissionService.*
import ru.org.linux.user.{Profile, User}

/** Юнит-тесты [[ViewDeletedCommentChecker]]: кто может смотреть удаленные комментарии и какая причина называется. */
class ViewDeletedCommentCheckerTest extends FunSuite:
  private val TopicId = 1
  private val AuthorId = 7
  private val OtherId = 8

  private val Viewer = makeSession(makeUser(id = OtherId, score = 200))

  // в munit экземпляр класса один на все тесты, поэтому мок пересоздается перед каждым тестом
  private var slowModeChecker: SlowModeChecker = scala.compiletime.uninitialized
  private var checker: ViewDeletedCommentChecker = scala.compiletime.uninitialized

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)
    slowModeChecker = mock(classOf[SlowModeChecker])
    // null из мока в restrict(chain) дал бы MatchError
    when(slowModeChecker.checkChain(any[User])).thenReturn(Unrestricted)
    checker = ViewDeletedCommentChecker(slowModeChecker)

  private def all(topic: Topic, session: AnySession = Viewer): Permission =
    checker.checkViewAllDeletedComments(topic)(using session)

  private def one(
      topic: Topic = makeTopic(),
      comment: Comment = makeComment(AuthorId),
      deleteInfo: DeleteInfo = makeDeleteInfo(1),
      session: AuthorizedSession = Viewer): Permission =
    checker.checkViewDeletedComment(topic, comment, deleteInfo)(using session)

  private def assertRestricted(permission: Permission, reason: String)(using Location): Unit =
    assert(permission.restricted, s"ожидался запрет, получено $permission")
    assertEquals(permission.reason, reason)

  private def makeUser(id: Int, score: Int, frozenUntil: Timestamp = null, anonymous: Boolean = false): User =
    User(
      nick = "user",
      id = id,
      canmod = false,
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

  private def makeTopic(
      postscore: Int = POSTSCORE_UNRESTRICTED,
      expired: Boolean = false,
      draft: Boolean = false,
      scoreLoss: Int = 0): Topic =
    Topic(
      id = TopicId,
      postscore = postscore,
      sticky = false,
      linktext = null,
      url = null,
      rawTitle = "title",
      authorUserId = AuthorId,
      groupId = 1,
      deleted = false,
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
      draft = draft,
      allowAnonymous = false,
      reactions = Reactions.empty,
      expireDate = null,
      openWarnings = 0,
      scoreLoss = scoreLoss
    )

  private def makeComment(authorId: Int): Comment =
    Comment(
      id = 10,
      title = "",
      userid = authorId,
      replyTo = 0,
      topicId = TopicId,
      deleted = true,
      postdate = Timestamp.from(Instant.now()),
      userAgentId = 0,
      postIP = null,
      editorId = 0,
      editDate = null,
      editCount = 0,
      reactions = Reactions.empty
    )

  private def makeDeleteInfo(daysAgo: Long): DeleteInfo =
    DeleteInfo(OtherId, "test", Timestamp.from(Instant.now().minus(daysAgo, ChronoUnit.DAYS)), None)

  // === checkViewAllDeletedComments: все удаленные комментарии топика ===

  test("all: moderator is permitted in any topic"):
    val session = makeSession(makeUser(id = OtherId, score = 0), moderator = true)
    val topic = makeTopic(postscore = POSTSCORE_HIDE_COMMENTS, expired = true, draft = true, scoreLoss = 150)

    assert(all(topic, session).permitted)
    verify(slowModeChecker, never()).checkChain(any[User])

  test("all: anonymous is restricted"):
    assertRestricted(all(makeTopic(), anonymousSession), "только для зарегистрированных")

  test("all: archived topic is restricted"):
    assertRestricted(all(makeTopic(expired = true)), "топик перемещен в архив")

  test("all: draft topic is restricted"):
    assertRestricted(all(makeTopic(draft = true)), "черновик топика ещё не опубликован")

  test("all: moderators-only topic is restricted"):
    assertRestricted(all(makeTopic(postscore = POSTSCORE_MODERATORS_ONLY)), "только для модераторов")

  test("all: topic without comments is restricted"):
    assertRestricted(all(makeTopic(postscore = POSTSCORE_NO_COMMENTS)), "в топике запрещены комментарии")

  test("all: topic with hidden comments is restricted"):
    assertRestricted(all(makeTopic(postscore = POSTSCORE_HIDE_COMMENTS)), "комментарии топика скрыты")

  test("all: score 200 is enough, 199 is not"):
    assert(all(makeTopic(), makeSession(makeUser(id = OtherId, score = 200))).permitted)

    assertRestricted(
      all(makeTopic(), makeSession(makeUser(id = OtherId, score = 199))),
      s"низкий score < $ViewDeletedScore")

  test("all: frozen user is restricted"):
    val frozenUntil = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))

    assertRestricted(
      all(makeTopic(), makeSession(makeUser(id = OtherId, score = 200, frozenUntil = frozenUntil))),
      "установлен режим только для чтения")

  test("all: score loss 149 is fine, 150 is too much"):
    assert(all(makeTopic(scoreLoss = 149)).permitted)

    assertRestricted(all(makeTopic(scoreLoss = 150)), "в топике слишком много удаленных комментариев")

  test("all: slow mode reason is propagated"):
    when(slowModeChecker.checkChain(any[User])).thenReturn(
      Restricted("превышен лимит нарушений правил за последние 3 дня"))

    assertRestricted(all(makeTopic()), "превышен лимит нарушений правил за последние 3 дня")

  test("all: topic state is explained before user score"):
    assertRestricted(
      all(makeTopic(expired = true), makeSession(makeUser(id = OtherId, score = 50))),
      "топик перемещен в архив")

  test("all: slow mode is not consulted when an earlier check fails"):
    all(makeTopic(), makeSession(makeUser(id = OtherId, score = 50)))

    verify(slowModeChecker, never()).checkChain(any[User])

  // === checkViewDeletedComment: один удаленный комментарий ===

  test("one: moderator is permitted"):
    val session = makeSession(makeUser(id = OtherId, score = 0), moderator = true)

    assert(
      one(topic = makeTopic(expired = true, scoreLoss = 150), deleteInfo = makeDeleteInfo(30), session = session)
        .permitted)

  test("one: non-author needs score 200"):
    assertRestricted(
      one(session = makeSession(makeUser(id = OtherId, score = 199))),
      s"низкий score < $ViewDeletedScore")

  test("one: author with low score sees own recently deleted comment"):
    assert(one(session = author(score = 50)).permitted)

  test("one: author cannot see own comment deleted more than 14 days ago"):
    assertRestricted(
      one(deleteInfo = makeDeleteInfo(15), session = author(score = 50)),
      s"комментарий удален более $ViewAfterDeleteDays дней назад")

  test("one: frozen author is restricted"):
    val frozenUntil = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))

    assertRestricted(
      one(session = author(score = 200, frozenUntil = frozenUntil)),
      "установлен режим только для чтения")

  test("one: author with score 200 sees own old comment by the common branch"):
    assert(one(deleteInfo = makeDeleteInfo(15), session = author(score = 200)).permitted)

  test("one: author sees own recent comment in archived topic"):
    assert(one(topic = makeTopic(expired = true), session = author(score = 50)).permitted)

  test("one: non-author in archived topic gets the topic reason"):
    assertRestricted(one(topic = makeTopic(expired = true)), "топик перемещен в архив")

  test("one: author gets the reason of own branch, not of the common one"):
    assertRestricted(
      one(topic = makeTopic(expired = true), deleteInfo = makeDeleteInfo(15), session = author(score = 200)),
      s"комментарий удален более $ViewAfterDeleteDays дней назад"
    )

  // === checkOrThrow ===

  test("checkOrThrow: error contains prefix and reason"):
    val e = intercept[AccessViolationException] {
      all(makeTopic(expired = true)).checkOrThrow("Вы не можете посмотреть это удаленное сообщение")
    }

    assertEquals(e.getMessage, "Вы не можете посмотреть это удаленное сообщение: топик перемещен в архив")

  test("checkOrThrow: permitted passes"):
    all(makeTopic()).checkOrThrow("вы не можете смотреть удаленные комментарии")
end ViewDeletedCommentCheckerTest
