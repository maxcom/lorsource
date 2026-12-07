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

import ru.org.linux.auth.AnySession
import ru.org.linux.msgbase.DeleteInfoDao
import ru.org.linux.topic.Topic
import ru.org.linux.topic.TopicPermissionService.{ViewAfterDeleteDays, ViewDeletedScore}
import ru.org.linux.user.User

/** Просмотр удалённых топиков: страница удалённого топика (TopicPermissionService.checkView). */
@Service
class ViewDeletedTopicChecker(deleteInfoDao: DeleteInfoDao, slowModeChecker: SlowModeChecker):
  /** Просмотр удалённого топика. Автору своего неустаревшего удалённого топика достаточно, остальным зарегистрированным
    * — по цепочке; запрет переводится в исключение вызовом Permission.checkOrNotFound: анонимному — «не найдено» (404),
    * авторизованному — 403 с причиной.
    */
  def checkViewDeletedTopic(topic: Topic, topicAuthor: User)(using session: AnySession): Permission =
    assert(topic.deleted)
    assert(topicAuthor.id == topic.authorUserId)

    Unrestricted
      .permit(session.moderator)
      .restrict(topic.expired, "топик перемещен в архив")
      .restrict(!session.authorized, "только для зарегистрированных")
      .permit(session.userOpt.exists(_.id == topic.authorUserId))
      .restrict(deletedLongAgo(topic.id), s"топик удален более $ViewAfterDeleteDays дней назад")
      .restrict(FrozenUserChecker.checkChain)
      .restrict(session.user.score < ViewDeletedScore, s"низкий score < $ViewDeletedScore")
      .restrict(slowModeChecker.checkChain(session.user))
      .restrict(topicAuthor.canmod, "автор топика — модератор")
      .seal

  /** Записи об удалении нет или она старше ViewAfterDeleteDays дней */
  private def deletedLongAgo(topicId: Int): Boolean =
    deleteInfoDao
      .getDeleteInfo(topicId)
      .map(_.delDate)
      .map(_.toInstant)
      .forall(_.isBefore(Instant.now.minus(ViewAfterDeleteDays, ChronoUnit.DAYS)))
end ViewDeletedTopicChecker
