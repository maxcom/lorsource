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
import sttp.model.{HeaderNames, StatusCode}

import ru.org.linux.test.WebHelper

/** Cookie remember_me выдаётся с SameSite=Lax (GenerationBasedTokenRememberMeServices). Атрибут пишет контейнер — из
  * атрибутов jakarta.servlet.http.Cookie, — поэтому проверяется сырой заголовок Set-Cookie ответа реального Jetty.
  */
class RememberMeCookieWebTest extends FunSuite with WebHelper:
  test("cookie remember_me выдаётся с SameSite=Lax и HttpOnly"):
    val response = loginRequest(TestUser, TestPassword).send(backend)

    assertEquals(response.code, StatusCode.Found, s"вход должен удаться: ${response.body.merge.take(200)}")

    val setCookies = response.headers(HeaderNames.SetCookie)
    val rememberMe = setCookies.filter(_.startsWith(s"$AuthCookie="))

    assertEquals(rememberMe.size, 1, s"ожидается одна Set-Cookie для $AuthCookie, получено: $setCookies")
    assert(rememberMe.head.contains("SameSite=Lax"), rememberMe.head)
    assert(rememberMe.head.contains("HttpOnly"), rememberMe.head)
end RememberMeCookieWebTest
