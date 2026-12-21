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

import java.time.Instant
import java.time.temporal.ChronoUnit

import org.springframework.stereotype.Service

import ru.org.linux.auth.{AnySession, AuthorizedSession}
import ru.org.linux.comment.Comment
import ru.org.linux.rights.ViewDeletedCommentChecker.ScoreLossLimit
import ru.org.linux.site.DeleteInfo
import ru.org.linux.topic.Topic
import ru.org.linux.topic.TopicPermissionService.{POSTSCORE_HIDE_COMMENTS, POSTSCORE_MODERATORS_ONLY,
  POSTSCORE_NO_COMMENTS, ViewAfterDeleteDays, ViewDeletedScore}

@Service
class ViewDeletedCommentChecker(slowModeChecker: SlowModeChecker):
  /** Все удаленные комментарии топика: режим showDeleted и кнопка «Показать удаленные комментарии» */
  def checkViewAllDeletedComments(topic: Topic)(using session: AnySession): Permission =
    Unrestricted
      .permit(session.moderator)
      .restrict(topic.expired, "топик перемещен в архив")
      .restrict(topic.draft, "черновик топика ещё не опубликован")
      .restrict(topic.postscore == POSTSCORE_MODERATORS_ONLY, "только для модераторов")
      .restrict(topic.postscore == POSTSCORE_NO_COMMENTS, "в топике запрещены комментарии")
      .restrict(topic.postscore == POSTSCORE_HIDE_COMMENTS, "комментарии топика скрыты")
      .restrict(!session.authorized, "только для зарегистрированных")
      .restrict(FrozenUserChecker.checkChain)
      .restrict(session.user.score < ViewDeletedScore, s"низкий score < $ViewDeletedScore")
      .restrict(topic.scoreLoss >= ScoreLossLimit, "в топике слишком много удаленных комментариев")
      .restrict(slowModeChecker.checkChain(session.user))
      .seal

  /** Один удаленный комментарий: страница /view-deleted, переход к нему по ссылке (TopicController.jumpMessage) и
    * предпросмотр ответа (TopicPermissionService.canShowReplyPreview)
    */
  def checkViewDeletedComment(topic: Topic, comment: Comment, deleteInfo: DeleteInfo)(using
      session: AuthorizedSession): Permission =
    assert(comment.topicId == topic.id)
    assert(comment.deleted)

    val common = checkViewAllDeletedComments(topic)

    // автору причина из общей ветки («низкий score») не объяснила бы, что истек срок
    if session.user.id != comment.userid then
      common
    else
      checkOwnDeletedComment(deleteInfo).or(common)

  private def checkOwnDeletedComment(deleteInfo: DeleteInfo)(using session: AuthorizedSession): Permission =
    Unrestricted
      .restrict(FrozenUserChecker.checkChain)
      .restrict(
        !deleteInfo.delDate.toInstant.isAfter(Instant.now.minus(ViewAfterDeleteDays, ChronoUnit.DAYS)),
        s"комментарий удален более $ViewAfterDeleteDays дней назад"
      )
      .seal
end ViewDeletedCommentChecker

object ViewDeletedCommentChecker:
  private val ScoreLossLimit = 150
