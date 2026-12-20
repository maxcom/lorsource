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
import org.jsoup.Jsoup
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode}

import ru.org.linux.test.WebHelper

/** Cookie remember_me выдаётся с SameSite=Lax (GenerationBasedTokenRememberMeServices), а её срок выбирает флажок
  * «Запомнить меня на этом устройстве». Атрибуты пишет контейнер — из атрибутов jakarta.servlet.http.Cookie, — поэтому
  * срок и SameSite проверяются по сырым заголовкам Set-Cookie ответа реального Jetty.
  */
class RememberMeCookieWebTest extends FunSuite with WebHelper:
  private val CheckboxLabel = "Запомнить меня на этом устройстве"
  private val CheckboxHelp =
    "Отмечая этот пункт, вы соглашаетесь на установку постоянной cookie для входа сроком до 1 года. " +
      "Если пункт не выбран, вход будет действовать только до закрытия браузера."

  test("без «Запомнить меня на этом устройстве» cookie remember_me сессионная: SameSite=Lax, HttpOnly, без Max-Age"):
    val header = rememberMeSetCookie(rememberMe = false)

    assert(header.contains("SameSite=Lax"), header)
    assert(header.contains("HttpOnly"), header)
    assert(!header.contains("Max-Age"), s"сессионная cookie не должна иметь Max-Age: $header")
    assert(!header.contains("Expires"), s"сессионная cookie не должна иметь Expires: $header")

  test("с «Запомнить меня на этом устройстве» cookie remember_me постоянная: Max-Age — 365 дней"):
    val header = rememberMeSetCookie(rememberMe = true)

    assert(header.contains("Max-Age=31536000"), header)
    assert(header.contains("SameSite=Lax"), header)
    assert(header.contains("HttpOnly"), header)

  test("форма входа предлагает флажок «Запомнить меня на этом устройстве», выключенный по умолчанию"):
    assertRememberMeCheckbox("login.jsp")

  test("форма активации предлагает флажок «Запомнить меня на этом устройстве», выключенный по умолчанию"):
    assertRememberMeCheckbox("activate.jsp")

  private def rememberMeSetCookie(rememberMe: Boolean): String =
    val response = loginRequest(TestUser, TestPassword, rememberMe).send(backend)

    assertEquals(response.code, StatusCode.Found, s"вход должен удаться: ${response.body.merge.take(200)}")

    val setCookies = response.headers(HeaderNames.SetCookie)
    val authSetCookie = setCookies.filter(_.startsWith(s"$AuthCookie="))

    assertEquals(authSetCookie.size, 1, s"ожидается одна Set-Cookie для $AuthCookie, получено: $setCookies")
    authSetCookie.head

  /** Флажок внутри label с формулировкой и подписью; снятый — браузер не присылает параметр rememberMe */
  private def assertRememberMeCheckbox(path: String): Unit =
    val response = basicRequest.get(MainUrl.addPath(path)).send(backend)

    assertEquals(response.code, StatusCode.Ok)

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString)
    val checkbox = doc.select("input[type=checkbox][name=rememberMe]")

    assertEquals(checkbox.size, 1, s"ожидается один флажок rememberMe: ${doc.select("input")}")

    val element = checkbox.first
    assert(!element.hasAttr("checked"), "флажок должен быть выключен по умолчанию")
    assertEquals(element.attr("value"), "true")

    val label = element.parent()
    assertEquals(label.nodeName(), "label", "флажок должен лежать в label")
    assert(label.text().contains(CheckboxLabel), label.text())
    assert(label.text().contains(CheckboxHelp), label.text())
end RememberMeCookieWebTest
