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

import java.time.Instant

import munit.FunSuite
import sttp.client4.*
import sttp.model.StatusCode

import ru.org.linux.test.WebHelper

class LogoutWebTest extends FunSuite with WebHelper:
  authorized().test("logout clears JSESSIONID and remember_me cookies"): auth =>
    val response = basicRequest
      .cookie(AuthCookie, auth)
      .followRedirects(false)
      .post(MainUrl.addPath("logout"))
      .send(backend)

    assertEquals(response.code, StatusCode.Found)

    // Порядок Set-Cookie в sttp не совпадает с порядком на проводе (HttpHeaders.map()),
    // поэтому проверяем существование deletion-куки, а не позицию в списке.
    // Jetty для maxAge=0 эмитит Expires=epoch (без Max-Age)
    for name <- Seq(AuthCookie, "JSESSIONID") do
      val deletion = response
        .unsafeCookies
        .find { c =>
          c.name == name && c.value.isEmpty && (c.maxAge.contains(0L) || c.expires.contains(Instant.EPOCH))
        }
      assert(deletion.isDefined, s"expected deletion Set-Cookie for $name, got: ${response.unsafeCookies}")
end LogoutWebTest
