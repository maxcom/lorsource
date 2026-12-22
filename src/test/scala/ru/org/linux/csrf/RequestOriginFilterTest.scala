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

import ru.org.linux.spring.SiteConfig

/** Фильтр работает в режиме «только журнал»: строка описывает запрос, который отклонила бы проверка источника, а сам
  * запрос всегда уходит дальше по цепочке.
  */
class RequestOriginFilterTest extends FunSuite:
  private val TrustedOrigin = "https://www.linux.org.ru"
  private val Token = "5f1c0d8e-7f0e-4a3b-9c2d-000000000001"
  private val OtherToken = "00000000-0000-0000-0000-000000000002"

  private val filter = RequestOriginFilter(new SiteConfig(config(s"$TrustedOrigin/")))

  test("безопасные методы фильтр не рассматривает"):
    for method <- RequestOriginPolicy.SafeMethods.toSeq do
      assertEquals(filter.wouldReject(withCsrf(httpRequest(method, "/"))), None, method)

  test("same-origin разрешён без Origin"):
    val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))
    request.addHeader("Sec-Fetch-Site", "same-origin")

    assertEquals(filter.wouldReject(request), None)

  test("доверенный Origin разрешён без Sec-Fetch-Site"):
    val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))
    request.addHeader("Origin", TrustedOrigin)

    assertEquals(filter.wouldReject(request), None)

  test("без обоих заголовков запрос с верным токеном попадает в журнал"):
    val line = filter
      .wouldReject(withCsrf(httpRequest("POST", "/add_comment.jsp")))
      .getOrElse(fail("нет строки журнала"))
    val expected =
      "Запрос отклонила бы проверка источника: POST /add_comment.jsp, Sec-Fetch-Site=-, Origin=-, " +
        "csrf=valid, remember_me=no, ip=192.0.2.1, User-Agent=-"

    assertEquals(line, expected)

  test("cross-site с чужим Origin попадает в журнал"):
    val request = withCsrf(httpRequest("DELETE", "/x"))
    request.addHeader("Sec-Fetch-Site", "cross-site")
    request.addHeader("Origin", "https://evil.example")
    request.addHeader("User-Agent", "Mozilla/5.0")

    val line = filter.wouldReject(request).getOrElse(fail("нет строки журнала"))

    assert(line.contains("DELETE /x, "), line)
    assert(line.contains("Sec-Fetch-Site=cross-site"), line)
    assert(line.contains("Origin=https://evil.example"), line)
    assert(line.contains("User-Agent=Mozilla/5.0"), line)

  test("строка журнала различает верный и неверный токен и наличие remember_me"):
    val valid = withCsrf(httpRequest("POST", "/a"))
    valid.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, Token), new Cookie("remember_me", "value"))
    assert(filter.wouldReject(valid).exists(_.contains("csrf=valid, remember_me=yes")))

    val invalid = withCsrf(httpRequest("POST", "/b"), OtherToken)
    assert(filter.wouldReject(invalid).exists(_.contains("csrf=invalid")))

    val noParam = httpRequest("POST", "/c")
    noParam.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, Token))
    assert(filter.wouldReject(noParam).exists(_.contains("csrf=invalid")))

  test("без cookie CSRF_TOKEN запрос в журнал не попадает: он и сейчас не проходит проверку токена"):
    assertEquals(filter.wouldReject(httpRequest("POST", "/add_comment.jsp")), None)

    val empty = httpRequest("POST", "/add_comment.jsp")
    empty.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, ""))
    assertEquals(filter.wouldReject(empty), None)

  test("multipart-тело фильтр не разбирает"):
    val request = withCsrf(httpRequest("POST", "/add.jsp"), OtherToken)
    request.setContentType("multipart/form-data; boundary=xyz")

    assert(filter.wouldReject(request).exists(_.contains("csrf=multipart")))

  test("запрос всегда уходит дальше по цепочке"):
    val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))
    val chain = MockFilterChain()

    filter.doFilter(request, new MockHttpServletResponse, chain)

    assert(filter.wouldReject(request).isDefined)
    assert(chain.getRequest eq request)

  test("повторная диспетчеризация того же запроса не рассматривает его второй раз"):
    // страницу 403/500 контейнер рендерит повторным проходом цепочки (ERROR), асинхронный контроллер — ASYNC;
    // цепочка при этом проходится целиком, пропускается только сам фильтр
    val checked = AtomicInteger()
    val counting =
      new RequestOriginFilter(new SiteConfig(config(s"$TrustedOrigin/"))):
        override protected def doFilterInternal(
            request: HttpServletRequest,
            response: HttpServletResponse,
            filterChain: FilterChain): Unit =
          checked.incrementAndGet()
          super.doFilterInternal(request, response, filterChain)

    val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))

    counting.doFilter(request, new MockHttpServletResponse, MockFilterChain())
    assertEquals(checked.get(), 1)

    // ERROR OncePerRequestFilter распознаёт по атрибуту jakarta.servlet.error.request_uri, ASYNC — по типу диспетчера
    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, request.getRequestURI)

    for dispatcherType <- Seq(DispatcherType.ERROR, DispatcherType.ASYNC) do
      request.setDispatcherType(dispatcherType)
      val chain = MockFilterChain()

      counting.doFilter(request, new MockHttpServletResponse, chain)

      assert(chain.getRequest eq request, dispatcherType.toString)

    assertEquals(checked.get(), 1)

  private def httpRequest(method: String, uri: String): MockHttpServletRequest =
    val request = MockHttpServletRequest(method, uri)

    request.setRemoteAddr("192.0.2.1")
    request

  private def withCsrf(request: MockHttpServletRequest, token: String = Token): MockHttpServletRequest =
    request.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, Token))
    request.setParameter(CSRFProtectionService.CSRF_INPUT_NAME, token)
    request

  private def config(secureUrl: String): Properties =
    val properties = Properties()

    properties.setProperty("MainUrl", "http://www.linux.org.ru/")
    properties.setProperty("SecureUrl", secureUrl)
    properties
end RequestOriginFilterTest
