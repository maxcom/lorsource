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
package ru.org.linux.auth

import munit.FunSuite
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.test.WebHelper

/** Сайт не пользуется HttpSession: ни один ответ не должен выставлять cookie JSESSIONID. Помнит remember-me фильтр:
  * пока он объявлялся элементом <remember-me>, он сохранял контекст в сессии при каждой автоавторизации по cookie (см.
  * springapp-security.xml).
  */
class SessionlessWebTest extends FunSuite with WebHelper:
  // синхронный контроллер (MainPageController) и асинхронный (WhoisController): цепочка фильтров проходится
  // и по ASYNC-диспетчеризации
  private val AuthorizedPages = Seq(MainUrl, uri"${MainUrl}people/$TestUser/profile")

  authorized().test("authorized request does not create an HTTP session"): auth =>
    for page <- AuthorizedPages do
      val response = basicRequest.cookie(AuthCookie, auth).get(page).send(backend)

      assertEquals(response.code, StatusCode.Ok, page.toString)
      // автоавторизация выполнена в этом же запросе: заголовок выставляет CommonContextFilter
      assertEquals(response.header("X-Lor-User"), Some(TestUser), page.toString)
      assertNoSessionCookie(response, page.toString)

  test("anonymous request does not create an HTTP session"):
    val response = basicRequest.get(MainUrl).send(backend)

    assertEquals(response.code, StatusCode.Ok)
    assertNoSessionCookie(response, MainUrl.toString)

  private def assertNoSessionCookie(response: Response[?], page: String): Unit =
    val cookies = response.unsafeCookies.map(c => s"${c.name}=${c.value}")

    assert(!response.unsafeCookies.exists(_.name == "JSESSIONID"), s"$page: unexpected JSESSIONID, got: $cookies")
end SessionlessWebTest
