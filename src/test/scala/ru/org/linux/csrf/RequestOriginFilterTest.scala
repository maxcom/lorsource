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

import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

import jakarta.servlet.{DispatcherType, FilterChain, RequestDispatcher}
import jakarta.servlet.http.{Cookie, HttpServletRequest, HttpServletResponse}
import munit.FunSuite
import org.springframework.mock.web.{MockFilterChain, MockHttpServletRequest, MockHttpServletResponse}

import ru.org.linux.auth.AccessViolationException
import ru.org.linux.spring.SiteConfig

/** Фильтр отвергает запросы небезопасным методом, которые не прошли проверку источника — 403 и строка в журнал о каждом
  * отказе, — и стирает устаревшую cookie CSRF_TOKEN.
  */
class RequestOriginFilterTest extends FunSuite:
  private val TrustedOrigin = "https://www.linux.org.ru"
  private val StaleCsrfCookie = "CSRF_TOKEN"
  private val NoHeaders = "Sec-Fetch-Site=-, Origin=-, Referer=-, "

  private val filter = newFilter()

  test("безопасные методы фильтр не рассматривает"):
    for method <- RequestOriginPolicy.SafeMethods.toSeq do
      val request = httpRequest(method, "/")
      val chain = MockFilterChain()

      filter.doFilter(request, new MockHttpServletResponse, chain)

      assertEquals(chain.getRequest eq request, true, method)

  test("same-origin разрешён без Origin"):
    val request = httpRequest("POST", "/add_comment.jsp")
    request.addHeader("Sec-Fetch-Site", "same-origin")

    assertEquals(filter.denied(request), false)

  test("доверенный Origin разрешён без Sec-Fetch-Site"):
    val request = httpRequest("POST", "/add_comment.jsp")
    request.addHeader("Origin", TrustedOrigin)

    assertEquals(filter.denied(request), false)

  test("без Sec-Fetch-Site и Origin Referer своего источника разрешает запрос"):
    // Firefox до 70-й версии не посылает ни того, ни другого
    val request = httpRequest("POST", "/reactions/ajax")
    request.addHeader("Referer", s"$TrustedOrigin/topic/1234")

    assertEquals(filter.denied(request), false)

  test("отклонённый запрос не уходит дальше по цепочке и получает 403"):
    val request = httpRequest("POST", "/add_comment.jsp")
    val response = new MockHttpServletResponse
    val chain = MockFilterChain()

    filter.doFilter(request, response, chain)

    assertEquals(response.getStatus, HttpServletResponse.SC_FORBIDDEN)
    assertEquals(Option(chain.getRequest), None)
    assertEquals(
      request.getAttribute("exception").asInstanceOf[AccessViolationException].getMessage,
      CsrfAccessDeniedHandler.RequestOriginMessage)

  test("чужой Referer не помогает — запрос получает 403"):
    val request = httpRequest("POST", "/reactions/ajax")
    request.addHeader("Referer", "https://beta.linux.org.ru/topic/1234")
    val response = new MockHttpServletResponse
    val chain = MockFilterChain()

    filter.doFilter(request, response, chain)

    assertEquals(response.getStatus, HttpServletResponse.SC_FORBIDDEN)
    assertEquals(Option(chain.getRequest), None)

  test("о каждом отказе пишется в журнал"):
    assertEquals(
      filter.logLine(httpRequest("POST", "/add_comment.jsp")),
      "Запрос отклонён проверкой источника: POST /add_comment.jsp, " + NoHeaders +
        "remember_me=no, ip=192.0.2.1, User-Agent=-"
    )

  test("разрешённый запрос уходит дальше по цепочке"):
    val sameOrigin = httpRequest("POST", "/add_comment.jsp")
    sameOrigin.addHeader("Sec-Fetch-Site", "same-origin")

    val trusted = httpRequest("DELETE", "/x")
    trusted.addHeader("Origin", TrustedOrigin)

    val byReferer = httpRequest("POST", "/reactions/ajax")
    byReferer.addHeader("Referer", s"$TrustedOrigin/topic/1234")

    for request <- Seq(sameOrigin, trusted, byReferer) do
      val chain = MockFilterChain()
      val response = new MockHttpServletResponse

      filter.doFilter(request, response, chain)

      assertEquals(chain.getRequest eq request, true, request.getMethod)
      assert(response.getStatus != HttpServletResponse.SC_FORBIDDEN, request.getMethod)

  test("о запросе, прошедшем по Referer, пишется в журнал"):
    val request = httpRequest("POST", "/reactions/ajax")
    request.addHeader("Referer", s"$TrustedOrigin/topic/1234?page=1#comment")
    request.setCookies(new Cookie("remember_me", "value"))
    request.addHeader("User-Agent", "Mozilla/5.0 (Android 8.1.0; Tablet; rv:68.0) Gecko/68.0 Firefox/68.0")

    assertEquals(
      filter.passedByReferer(request),
      Some(
        "Запрос прошёл по Referer: POST /reactions/ajax, Sec-Fetch-Site=-, Origin=-, " +
          "Referer=https://www.linux.org.ru, remember_me=yes, ip=192.0.2.1, " +
          "User-Agent=Mozilla/5.0 (Android 8.1.0; Tablet; rv:68.0) Gecko/68.0 Firefox/68.0")
    )

  test("строка о проходе по Referer не пишется запросу, который прошёл проверку по-другому"):
    val own = s"$TrustedOrigin/topic/1234"

    val withOrigin = httpRequest("POST", "/a")
    withOrigin.addHeader("Origin", TrustedOrigin)

    val withSecFetchSite = httpRequest("POST", "/a")
    withSecFetchSite.addHeader("Sec-Fetch-Site", "same-origin")

    val safe = httpRequest("GET", "/a")
    safe.addHeader("Referer", own)

    val nullOrigin = httpRequest("POST", "/a")
    nullOrigin.addHeader("Origin", "null")
    nullOrigin.addHeader("Referer", own)

    val foreignReferer = httpRequest("POST", "/a")
    foreignReferer.addHeader("Referer", "https://evil.example/")

    val cases = Seq(
      "с Origin" -> withOrigin,
      "с Sec-Fetch-Site" -> withSecFetchSite,
      "безопасный метод" -> safe,
      "без Referer" -> httpRequest("POST", "/a"),
      "с Origin: null" -> nullOrigin,
      "с чужим Referer" -> foreignReferer
    )

    for (how, request) <- cases do
      assertEquals(filter.passedByReferer(request), None, how)

  test("cross-site с чужим Origin попадает в журнал"):
    val request = httpRequest("DELETE", "/x")
    request.addHeader("Sec-Fetch-Site", "cross-site")
    request.addHeader("Origin", "https://evil.example")
    request.addHeader("User-Agent", "Mozilla/5.0")

    val line = filter.logLine(request)

    assert(line.startsWith("Запрос отклонён проверкой источника: DELETE /x, "), line)
    assert(line.contains("Sec-Fetch-Site=cross-site"), line)
    assert(line.contains("Origin=https://evil.example"), line)
    assert(line.contains("User-Agent=Mozilla/5.0"), line)

  test("в строке журнала Referer — источник без пути и запроса, invalid — если источник не разобрался"):
    def lineWith(referer: String): String =
      val request = httpRequest("POST", "/a")
      request.addHeader("Referer", referer)
      filter.logLine(request)

    assert(lineWith("https://evil.example/path?x=1#y").contains("Referer=https://evil.example, remember_me=no"))
    assert(lineWith(s"$TrustedOrigin/topic/1234").contains(s"Referer=$TrustedOrigin, remember_me=no"))
    assert(lineWith("/topic/1234").contains("Referer=invalid, remember_me=no"))

  test("устаревшая cookie CSRF_TOKEN стирается в ответе"):
    val request = httpRequest("GET", "/")
    request.setCookies(new Cookie(StaleCsrfCookie, "stale-token"))
    val response = new MockHttpServletResponse

    filter.doFilter(request, response, MockFilterChain())

    val deleted = response.getCookie(StaleCsrfCookie)

    assert(deleted != null, s"expected deletion Set-Cookie for $StaleCsrfCookie")
    assertEquals(deleted.getMaxAge, 0)
    assertEquals(deleted.getPath, "/")

  test("устаревшая cookie CSRF_TOKEN стирается и в ответе отклонённому запросу"):
    val request = httpRequest("POST", "/add_comment.jsp")
    request.setCookies(new Cookie(StaleCsrfCookie, "stale-token"))
    val response = new MockHttpServletResponse

    filter.doFilter(request, response, MockFilterChain())

    assertEquals(response.getStatus, HttpServletResponse.SC_FORBIDDEN)
    assert(response.getCookie(StaleCsrfCookie) != null, s"expected deletion Set-Cookie for $StaleCsrfCookie")

  test("без устаревшей cookie CSRF_TOKEN ответ её не упоминает"):
    val response = new MockHttpServletResponse

    filter.doFilter(httpRequest("GET", "/"), response, MockFilterChain())

    assertEquals(Option(response.getCookie(StaleCsrfCookie)), None)

  test("повторная диспетчеризация того же запроса не рассматривает его второй раз"):
    // страницу 403/500 контейнер рендерит повторным проходом цепочки (ERROR), асинхронный контроллер — ASYNC;
    // цепочка при этом проходится целиком, пропускается только сам фильтр
    val checked = AtomicInteger()
    val counting = newFilter(() => checked.incrementAndGet())
    val request = httpRequest("POST", "/add_comment.jsp")

    counting.doFilter(request, new MockHttpServletResponse, MockFilterChain())
    assertEquals(checked.get(), 1)

    // ERROR OncePerRequestFilter распознаёт по атрибуту jakarta.servlet.error.request_uri, ASYNC — по типу диспетчера
    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, request.getRequestURI)

    for dispatcherType <- Seq(DispatcherType.ERROR, DispatcherType.ASYNC) do
      request.setDispatcherType(dispatcherType)
      val chain = MockFilterChain()

      counting.doFilter(request, new MockHttpServletResponse, chain)

      assertEquals(chain.getRequest eq request, true, dispatcherType.toString)

    assertEquals(checked.get(), 1)

  /** Фильтр над доверенным источником TrustedOrigin; `check` вызывается в начале каждого прохода doFilterInternal */
  private def newFilter(check: Runnable = () => ()): RequestOriginFilter =
    new RequestOriginFilter(new SiteConfig(config(s"$TrustedOrigin/")), CsrfAccessDeniedHandler()):
      override protected def doFilterInternal(
          request: HttpServletRequest,
          response: HttpServletResponse,
          filterChain: FilterChain): Unit =
        check.run()
        super.doFilterInternal(request, response, filterChain)

  private def httpRequest(method: String, uri: String): MockHttpServletRequest =
    val request = MockHttpServletRequest(method, uri)

    request.setRemoteAddr("192.0.2.1")
    request

  private def config(secureUrl: String): Properties =
    val properties = Properties()

    properties.setProperty("MainUrl", "http://www.linux.org.ru/")
    properties.setProperty("SecureUrl", secureUrl)
    properties
end RequestOriginFilterTest
