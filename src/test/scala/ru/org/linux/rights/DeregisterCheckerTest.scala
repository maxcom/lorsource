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
import java.time.{Instant, ZonedDateTime, ZoneId}
import java.time.temporal.ChronoUnit

import munit.{FunSuite, Location}

import ru.org.linux.auth.{AuthorizedSession, IpBlockInfo}
import ru.org.linux.user.{Profile, User, UserService}

/** Юнит-тесты [[DeregisterChecker]]: кто может заблокировать свой аккаунт и какая причина называется. */
class DeregisterCheckerTest extends FunSuite:
  private val checker = DeregisterChecker(userDao = null)

  /** Первое число текущего месяца в зоне сервера — якорь дат на границе шести месяцев. Проверка считает срок вперёд
    * (`registrationDate.plusMonths(6)`), поэтому и даты отсчитываются от первого числа. Обратный отсчёт от текущего
    * момента для этого не годится: `minusMonths` усекает день в конце месяца (31 декабря − 6 месяцев = 30 июня), а
    * `plusMonths` его не возвращает, и 31 декабря дата «шесть месяцев и минуту назад» оказывалась старше шести месяцев.
    */
  private val firstDayOfMonth: ZonedDateTime = Instant.now().atZone(ZoneId.systemDefault()).withDayOfMonth(1)

  /** Регистрация меньше шести месяцев назад: через шесть месяцев наступает начало следующего месяца, позже сейчас. */
  private val youngerThanSixMonths: Timestamp = Timestamp.from(firstDayOfMonth.plusMonths(1).minusMonths(6).toInstant)

  /** Регистрация не меньше шести месяцев назад: через шесть месяцев наступило первое число текущего месяца. */
  private val sixMonthsOrOlder: Timestamp = Timestamp.from(firstDayOfMonth.minusMonths(6).toInstant)

  /** Дата регистрации на `months` месяцев раньше текущего момента — для сроков заведомо меньше шести месяцев. */
  private def registeredAt(months: Int): Timestamp =
    Timestamp.from(Instant.now().atZone(ZoneId.systemDefault()).minusMonths(months).toInstant)

  private def check(user: User, registrationDate: Timestamp = registeredAt(months = 20)): Permission =
    checker.check(registrationDate)(using session(user))

  private def assertRestricted(permission: Permission, reason: String)(using Location): Unit =
    assert(permission.restricted, s"ожидался запрет, получено $permission")
    assertEquals(permission.reason, reason)

  private def makeUser(
      id: Int = 100,
      canmod: Boolean = false,
      candel: Boolean = false,
      frozenUntil: Timestamp = null): User =
    User(
      nick = "user",
      id = id,
      canmod = canmod,
      candel = candel,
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

  private def session(user: User): AuthorizedSession =
    AuthorizedSession(
      user,
      corrector = false,
      moderator = false,
      administrator = false,
      profile = Profile.DEFAULT,
      ipBlockInfo = IpBlockInfo("127.0.0.1"))

  // === check ===

  test("old account is permitted"):
    assert(check(makeUser(), sixMonthsOrOlder).permitted)

  test("account younger than six months is restricted"):
    assertRestricted(check(makeUser(), youngerThanSixMonths), "с момента регистрации прошло меньше 6 месяцев")

  test("account without regdate is permitted: it predates the field"):
    assert(check(makeUser(), registrationDate = null).permitted)

  test("service accounts are restricted"):
    assertRestricted(check(makeUser(id = UserService.AnonymousUserId)), "служебный аккаунт нельзя заблокировать")
    assertRestricted(check(makeUser(id = UserService.DeletedUserId)), "служебный аккаунт нельзя заблокировать")

  test("service account is explained before the role"):
    val deleted = makeUser(id = UserService.DeletedUserId, canmod = true, candel = true)

    assertRestricted(check(deleted), "служебный аккаунт нельзя заблокировать")

  test("young account is explained before the role"):
    assertRestricted(
      check(makeUser(canmod = true), registeredAt(months = 3)),
      "с момента регистрации прошло меньше 6 месяцев")

  test("frozen account is restricted"):
    val until = Timestamp.from(Instant.now().plus(1, ChronoUnit.DAYS))

    assertRestricted(check(makeUser(frozenUntil = until)), "установлен режим только для чтения")

  test("expired freeze is permitted"):
    val until = Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS))

    assert(check(makeUser(frozenUntil = until)).permitted)

  test("administrator is restricted"):
    assertRestricted(check(makeUser(candel = true)), "администратор не может заблокировать свой аккаунт")

  test("moderator is restricted"):
    assertRestricted(check(makeUser(canmod = true)), "модератор не может заблокировать свой аккаунт")

  test("an administrator who is also a moderator is told about the administrator status"):
    assertRestricted(check(makeUser(canmod = true, candel = true)), "администратор не может заблокировать свой аккаунт")
end DeregisterCheckerTest
