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

package ru.org.linux.csrf

import java.time.Instant

import munit.FunSuite
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode}

import ru.org.linux.test.WebHelper

/** Проверка источника запроса в реальной цепочке фильтров (springapp-security.xml) и стирание устаревшей cookie
  * CSRF_TOKEN. WebHelper.backend ставит Origin, как браузер, поэтому запросы здесь уходят через rawBackend — он не
  * ставит ни Origin, ни Referer.
  */
class RequestOriginWebTest extends FunSuite with WebHelper:
  private val ForeignOrigin = "https://evil.example"
  private val StaleCsrfCookie = "CSRF_TOKEN"

  test("POST без заголовков источника отвергается с 403"):
    assertDenied(postLogout().send(rawBackend))

  test("чужой Origin отвергается с 403"):
    assertDenied(postLogout().header(RequestOriginPolicy.OriginHeader, ForeignOrigin).send(rawBackend))

  test("cross-site с чужим Origin отвергается с 403"):
    assertDenied(
      postLogout()
        .header(RequestOriginPolicy.SecFetchSiteHeader, "cross-site")
        .header(RequestOriginPolicy.OriginHeader, ForeignOrigin)
        .send(rawBackend))

  test("same-site без Origin отвергается с 403"):
    // другой поддомен
    assertDenied(postLogout().header(RequestOriginPolicy.SecFetchSiteHeader, "same-site").send(rawBackend))

  test("Sec-Fetch-Site: same-origin проходит без Origin"):
    val response = postLogout().header(RequestOriginPolicy.SecFetchSiteHeader, "same-origin").send(rawBackend)

    assertEquals(response.code, StatusCode.Found)

  test("доверенный Origin проходит без Sec-Fetch-Site"):
    val response = postLogout().header(RequestOriginPolicy.OriginHeader, SiteOrigin).send(rawBackend)

    assertEquals(response.code, StatusCode.Found)

  test("без заголовков источника Referer своего источника проходит"):
    // Firefox до 70-й версии не посылает ни Sec-Fetch-Site, ни Origin
    val response = postLogout().header(RequestOriginPolicy.RefererHeader, s"$SiteOrigin/topic/1234").send(rawBackend)

    assertEquals(response.code, StatusCode.Found)

  test("Referer чужого источника отвергается с 403"):
    val referers = Seq(
      "https://evil.example/topic/1234",
      "https" + SiteOrigin.drop("http".length), // другая схема
      s"$SiteOrigin.evil.example/topic/1234", // источник сайта — начало чужого хоста
      s"https://evil.example/?next=$SiteOrigin/topic/1234"
    )

    for referer <- referers do
      val response = postLogout().header(RequestOriginPolicy.RefererHeader, referer).send(rawBackend)

      assertEquals(response.code, StatusCode.Forbidden, referer)
      assert(response.body.merge.contains(CsrfAccessDeniedHandler.RequestOriginMessage), referer)

  test("Origin: null отвергается с 403 даже со своим Referer"):
    // sandboxed iframe: браузер, приславший Origin, уже назвал источник, Referer его не заменяет
    val response = postLogout()
      .header(RequestOriginPolicy.OriginHeader, "null")
      .header(RequestOriginPolicy.RefererHeader, s"$SiteOrigin/topic/1234")
      .send(rawBackend)

    assertDenied(response)

  test("add_comment.jsp: без заголовков источника запрос не доходит до контроллера"):
    // контроллер ответил бы формой или 303; фильтр стоит раньше него
    val response = basicRequest
      .body(Map("topic" -> "0", "msg" -> "текст"))
      .followRedirects(false)
      .post(MainUrl.addPath("add_comment.jsp"))
      .send(rawBackend)

    assertDenied(response)

  test("устаревшая cookie CSRF_TOKEN стирается первым же ответом"):
    // cookie токена выдавалась на 744 дня; сайт её больше не читает
    val response = basicRequest
      .cookie(StaleCsrfCookie, "stale-token")
      .get(MainUrl.addPath("login.jsp"))
      .send(rawBackend)

    assertEquals(response.code, StatusCode.Ok)

    val csrfCookies = response.unsafeCookies.filter(_.name == StaleCsrfCookie)

    assertEquals(
      csrfCookies.size,
      1,
      s"ожидается одна Set-Cookie, стирающая $StaleCsrfCookie, получено: ${response.headers(HeaderNames.SetCookie)}")
    assert(csrfCookies.head.value.isEmpty, s"стирающая cookie должна быть пустой: ${csrfCookies.head}")
    // Jetty для maxAge=0 эмитит Expires=epoch (без Max-Age)
    assert(
      csrfCookies.head.maxAge.contains(0L) || csrfCookies.head.expires.contains(Instant.EPOCH),
      s"cookie должна быть удалена: ${csrfCookies.head}")

  test("cookie CSRF_TOKEN больше не выдаётся"):
    val response = basicRequest.get(MainUrl.addPath("login.jsp")).send(rawBackend)

    assertEquals(response.code, StatusCode.Ok)

    assert(
      !response.unsafeCookies.exists(_.name == StaleCsrfCookie),
      s"$StaleCsrfCookie не должна выдаваться, получено: ${response.headers(HeaderNames.SetCookie)}"
    )

  /** POST /logout — запрос, который без проверки источника выполнился бы */
  private def postLogout() = basicRequest.followRedirects(false).post(MainUrl.addPath("logout"))

  private def assertDenied(response: Response[Either[String, String]]): Unit =
    assertEquals(response.code, StatusCode.Forbidden)

    val body = response.body.merge

    assert(body.contains(CsrfAccessDeniedHandler.RequestOriginMessage), body)
    // стилизованная страница 403 (errors/code403.jsp)
    assert(body.contains("combined.css"), body)
end RequestOriginWebTest
