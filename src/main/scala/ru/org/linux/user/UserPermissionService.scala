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
package ru.org.linux.user

import org.springframework.stereotype.Service
import ru.org.linux.auth.IpBlockInfo
import ru.org.linux.markup.MarkupType
import ru.org.linux.markup.MarkupType.{Html, Lorcode, LorcodeUlb, Markdown}
import ru.org.linux.user.UserPermissionService.*

import java.time.Duration

object UserPermissionService {
  private val MaxUnactivatedPerIp = 2
  val DeprecatedFeaturesScore = 500
  private val LoginNotificationScore = 500

  def allowedFormats(user: User): Set[MarkupType] = {
    if (user==null || user.anonymous) { // anonymous
      Set(Lorcode, Markdown)
    } else {
      Set(Lorcode, LorcodeUlb, Markdown)
    }
  }

  /**
    * Форматы, доступные для редактирования существующих текстов.
    * Html запрещён для создания, но администраторы могут править legacy-тексты.
    */
  def legacyEditableFormats(user: User): Set[MarkupType] = {
    val base = allowedFormats(user)
    if (user!=null && user.isAdministrator) base + Html else base
  }

  /**
    * Должен ли пользователь получать email-уведомление о новом входе в свою учётную запись.
    * Условие: score >= LoginNotificationScore, либо наличие одной из ролей — модератор,
    * корректор, администратор.
    */
  def shouldNotifyLogin(user: User): Boolean =
    user.score >= LoginNotificationScore || user.isModerator || user.isAdministrator || user.corrector

  val ResetCodeMaxAge: Duration = Duration.ofDays(1)
}

@Service
class UserPermissionService(userLogDao: UserLogDao, userDao: UserDao) {
  def canResetPassword(user: User): Boolean = {
    !userLogDao.hasRecentSelfEvent(user, UserPermissionService.ResetCodeMaxAge, UserLogAction.SentPasswordReset)
  }

  def canRegister(ipBlockInfo: IpBlockInfo): Boolean = !ipBlockInfo.isBlocked &&
    userDao.countUnactivated(ipBlockInfo.ip) < MaxUnactivatedPerIp
  
  def canResetPasswordByCode(user: User): Boolean =
    !user.blocked && user.activated && !user.anonymous && !user.isAdministrator
}