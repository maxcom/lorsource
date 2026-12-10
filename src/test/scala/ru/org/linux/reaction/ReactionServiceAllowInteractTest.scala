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
package ru.org.linux.reaction

import java.sql.Timestamp

import munit.FunSuite

import ru.org.linux.comment.Comment
import ru.org.linux.topic.Topic
import ru.org.linux.user.User

// allowInteract ничего не читает из зависимостей сервиса, поэтому они не нужны
class ReactionServiceAllowInteractTest extends FunSuite:
  private val service = new ReactionService(null, null, null, null, null, null, null, null, null, null)

  private val AuthorId = 1
  private val ReactorId = 2

  private def user(id: Int): User =
    User(
      nick = s"user$id",
      id = id,
      canmod = false,
      candel = false,
      anonymous = false,
      corrector = false,
      blocked = false,
      password = "",
      score = 100,
      maxScore = 800,
      photo = null,
      email = null,
      fullName = null,
      unreadEvents = 0,
      frozenUntil = null,
      activated = true
    )

  private def topic(draft: Boolean): Topic =
    Topic(
      id = 100,
      postscore = 0,
      sticky = false,
      linktext = null,
      url = null,
      rawTitle = "Тема для теста",
      authorUserId = AuthorId,
      groupId = 1,
      deleted = false,
      expired = false,
      commitby = 0,
      postdate = new Timestamp(0),
      commitDate = null,
      groupUrl = "testgroup",
      lastModified = new Timestamp(0),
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
      reactions = Reactions(Map.empty),
      expireDate = null,
      openWarnings = 0
    )

  private def comment(): Comment =
    Comment(
      id = 200,
      title = "",
      userid = AuthorId,
      replyTo = 0,
      topicId = 100,
      deleted = false,
      postdate = new Timestamp(0),
      userAgentId = 0,
      postIP = "127.0.0.1",
      editorId = 0,
      editDate = null,
      editCount = 0,
      reactions = Reactions(Map.empty)
    )

  test("чужой опубликованный топик доступен для реакций") {
    assert(service.allowInteract(Some(user(ReactorId)), topic(draft = false), None))
  }

  test("черновик топика недоступен для реакций") {
    assert(!service.allowInteract(Some(user(ReactorId)), topic(draft = true), None))
  }

  test("черновик топика недоступен для реакций и на комментарии") {
    assert(!service.allowInteract(Some(user(ReactorId)), topic(draft = true), Some(comment())))
  }

  test("свой топик недоступен для реакций независимо от черновика") {
    assert(!service.allowInteract(Some(user(AuthorId)), topic(draft = false), None))
    assert(!service.allowInteract(Some(user(AuthorId)), topic(draft = true), None))
  }
end ReactionServiceAllowInteractTest
