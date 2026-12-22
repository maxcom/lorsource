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
import java.time.{Instant, ZoneId}

import org.jspecify.annotations.Nullable
import org.springframework.stereotype.Service

import ru.org.linux.auth.AuthorizedSession
import ru.org.linux.user.UserDao

/** Самостоятельная блокировка аккаунта (/deregister.jsp): DeregisterController и кнопка в меню профиля. */
@Service
class DeregisterChecker(userDao: UserDao):
  def check(using session: AuthorizedSession): Permission = check(userDao.getUserInfo(session.user).registrationDate)

  /** Проверка по готовой дате регистрации (`users.regdate`): null у аккаунтов, заведённых до появления поля, — они
    * стары, ограничение срока на них не действует.
    */
  def check(
      @Nullable
      registrationDate: Timestamp)(using session: AuthorizedSession): Permission =
    val user = session.user

    Unrestricted
      .restrict(UserDao.SpecialUserIds.contains(user.id), "служебный аккаунт нельзя заблокировать")
      .restrict(isYoungerThanSixMonths(registrationDate), "с момента регистрации прошло меньше 6 месяцев")
      .restrict(FrozenUserChecker.checkChain)
      .restrict(user.isAdministrator, "администратор не может заблокировать свой аккаунт")
      .restrict(user.isModerator, "модератор не может заблокировать свой аккаунт")
      .seal

  private def isYoungerThanSixMonths(
      @Nullable
      registrationDate: Timestamp): Boolean =
    registrationDate != null &&
      registrationDate.toInstant.atZone(ZoneId.systemDefault()).plusMonths(6).toInstant.isAfter(Instant.now())
end DeregisterChecker
