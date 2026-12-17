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

/** Фильтр в двух режимах (`CheckRequestOrigin`): включённый (по умолчанию) отвергает запросы, которые не прошла
  * проверка источника; выключенный только записывает их в журнал и пропускает дальше по цепочке.
  */
class RequestOriginFilterTest extends FunSuite:
  private val TrustedOrigin = "https://www.linux.org.ru"
  private val Token = "5f1c0d8e-7f0e-4a3b-9c2d-000000000001"
  private val OtherToken = "00000000-0000-0000-0000-000000000002"
  private val NoHeaders = "Sec-Fetch-Site=-, Origin=-, Referer=-, "

  private val rejecting = newFilter(checkRequestOrigin = None)
  private val logging = newFilter(Some("false"))
  private val filters = Seq("включён" -> rejecting, "выключен" -> logging)

  test("безопасные методы фильтр не рассматривает"):
    for (name, filter) <- filters do
      for method <- RequestOriginPolicy.SafeMethods.toSeq do
        val request = withCsrf(httpRequest(method, "/"))
        val chain = MockFilterChain()

        filter.doFilter(request, new MockHttpServletResponse, chain)

        assertEquals(chain.getRequest eq request, true, s"$name $method")

  test("same-origin разрешён без Origin"):
    for (name, filter) <- filters do
      val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))
      request.addHeader("Sec-Fetch-Site", "same-origin")

      assertEquals(filter.denied(request), false, name)

  test("доверенный Origin разрешён без Sec-Fetch-Site"):
    for (name, filter) <- filters do
      val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))
      request.addHeader("Origin", TrustedOrigin)

      assertEquals(filter.denied(request), false, name)

  test("без Sec-Fetch-Site и Origin Referer своего источника разрешает запрос"):
    // Firefox до 70-й версии не посылает ни того, ни другого
    for (name, filter) <- filters do
      val request = withCsrf(httpRequest("POST", "/reactions/ajax"))
      request.addHeader("Referer", s"$TrustedOrigin/topic/1234")

      assertEquals(filter.denied(request), false, name)

  test("включённый режим: без свойства CheckRequestOrigin защита не снимается"):
    assertEquals(rejecting.logLine(withCsrf(httpRequest("POST", "/add_comment.jsp"))).isDefined, true)

  test("включённый режим: отклонённый запрос не уходит дальше по цепочке и получает 403"):
    val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))
    val response = new MockHttpServletResponse
    val chain = MockFilterChain()

    rejecting.doFilter(request, response, chain)

    assertEquals(response.getStatus, HttpServletResponse.SC_FORBIDDEN)
    assertEquals(Option(chain.getRequest), None)
    assertEquals(
      request.getAttribute("exception").asInstanceOf[AccessViolationException].getMessage,
      CsrfAccessDeniedHandler.RequestOriginMessage)

  test("включённый режим: отказ не зависит от токена"):
    // путь с ручной проверкой токена CsrfFilter пропускает: без заголовков запрос получает 403 и без cookie CSRF_TOKEN,
    // и с неверным токеном
    val requests = Seq(
      "без cookie" -> httpRequest("POST", "/add_comment.jsp"),
      "с неверным токеном" -> withCsrf(httpRequest("POST", "/add_comment.jsp"), OtherToken))

    for (name, request) <- requests do
      val response = new MockHttpServletResponse
      val chain = MockFilterChain()

      rejecting.doFilter(request, response, chain)

      assertEquals(response.getStatus, HttpServletResponse.SC_FORBIDDEN, name)
      assertEquals(Option(chain.getRequest), None, name)

  test("включённый режим: чужой Referer не помогает — запрос получает 403"):
    val request = withCsrf(httpRequest("POST", "/reactions/ajax"))
    request.addHeader("Referer", "https://beta.linux.org.ru/topic/1234")
    val response = new MockHttpServletResponse
    val chain = MockFilterChain()

    rejecting.doFilter(request, response, chain)

    assertEquals(response.getStatus, HttpServletResponse.SC_FORBIDDEN)
    assertEquals(Option(chain.getRequest), None)

  test("включённый режим: о каждом отказе пишется в журнал, csrf=- без cookie CSRF_TOKEN"):
    val expected =
      "Запрос отклонён проверкой источника: POST /add_comment.jsp, " + NoHeaders +
        "csrf=valid, remember_me=no, ip=192.0.2.1, User-Agent=-"

    assertEquals(rejecting.logLine(withCsrf(httpRequest("POST", "/add_comment.jsp"))), Some(expected))

    val noCookie = httpRequest("POST", "/add_comment.jsp")

    assertEquals(
      rejecting.logLine(noCookie),
      Some(
        "Запрос отклонён проверкой источника: POST /add_comment.jsp, " + NoHeaders +
          "csrf=-, remember_me=no, ip=192.0.2.1, User-Agent=-")
    )

  test("включённый режим: разрешённый запрос уходит дальше по цепочке"):
    val sameOrigin = withCsrf(httpRequest("POST", "/add_comment.jsp"))
    sameOrigin.addHeader("Sec-Fetch-Site", "same-origin")

    val trusted = httpRequest("DELETE", "/x")
    trusted.addHeader("Origin", TrustedOrigin)

    val byReferer = withCsrf(httpRequest("POST", "/reactions/ajax"))
    byReferer.addHeader("Referer", s"$TrustedOrigin/topic/1234")

    for request <- Seq(sameOrigin, trusted, byReferer) do
      val chain = MockFilterChain()
      val response = new MockHttpServletResponse

      rejecting.doFilter(request, response, chain)

      assertEquals(chain.getRequest eq request, true, request.getMethod)
      assert(response.getStatus != HttpServletResponse.SC_FORBIDDEN, request.getMethod)

  test("о запросе, прошедшем по Referer, пишется в журнал в обоих режимах"):
    val request = withCsrf(httpRequest("POST", "/reactions/ajax"))
    request.addHeader("Referer", s"$TrustedOrigin/topic/1234?page=1#comment")
    request.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, Token), new Cookie("remember_me", "value"))
    request.addHeader("User-Agent", "Mozilla/5.0 (Android 8.1.0; Tablet; rv:68.0) Gecko/68.0 Firefox/68.0")

    val expected =
      "Запрос прошёл по Referer: POST /reactions/ajax, Sec-Fetch-Site=-, Origin=-, " +
        "Referer=https://www.linux.org.ru, csrf=valid, remember_me=yes, ip=192.0.2.1, " +
        "User-Agent=Mozilla/5.0 (Android 8.1.0; Tablet; rv:68.0) Gecko/68.0 Firefox/68.0"

    for (name, filter) <- filters do
      assertEquals(filter.passedByReferer(request), Some(expected), name)

  test("строка о проходе по Referer не пишется запросу, который прошёл проверку по-другому"):
    val own = s"$TrustedOrigin/topic/1234"

    val withOrigin = withCsrf(httpRequest("POST", "/a"))
    withOrigin.addHeader("Origin", TrustedOrigin)

    val withSecFetchSite = withCsrf(httpRequest("POST", "/a"))
    withSecFetchSite.addHeader("Sec-Fetch-Site", "same-origin")

    val safe = withCsrf(httpRequest("GET", "/a"))
    safe.addHeader("Referer", own)

    val nullOrigin = withCsrf(httpRequest("POST", "/a"))
    nullOrigin.addHeader("Origin", "null")
    nullOrigin.addHeader("Referer", own)

    val foreignReferer = withCsrf(httpRequest("POST", "/a"))
    foreignReferer.addHeader("Referer", "https://evil.example/")

    val cases = Seq(
      "с Origin" -> withOrigin,
      "с Sec-Fetch-Site" -> withSecFetchSite,
      "безопасный метод" -> safe,
      "без Referer" -> withCsrf(httpRequest("POST", "/a")),
      "с Origin: null" -> nullOrigin,
      "с чужим Referer" -> foreignReferer
    )

    for (name, filter) <- filters do
      for (how, request) <- cases do
        assertEquals(filter.passedByReferer(request), None, s"$name, $how")

  test("выключенный режим: без обоих заголовков запрос с верным токеном попадает в журнал"):
    val line = logging.logLine(withCsrf(httpRequest("POST", "/add_comment.jsp"))).getOrElse(fail("нет строки журнала"))
    val expected =
      "Запрос отклонила бы проверка источника: POST /add_comment.jsp, " + NoHeaders +
        "csrf=valid, remember_me=no, ip=192.0.2.1, User-Agent=-"

    assertEquals(line, expected)

  test("выключенный режим: cross-site с чужим Origin попадает в журнал"):
    val request = withCsrf(httpRequest("DELETE", "/x"))
    request.addHeader("Sec-Fetch-Site", "cross-site")
    request.addHeader("Origin", "https://evil.example")
    request.addHeader("User-Agent", "Mozilla/5.0")

    val line = logging.logLine(request).getOrElse(fail("нет строки журнала"))

    assert(line.contains("DELETE /x, "), line)
    assert(line.contains("Sec-Fetch-Site=cross-site"), line)
    assert(line.contains("Origin=https://evil.example"), line)
    assert(line.contains("User-Agent=Mozilla/5.0"), line)

  test("в строке журнала Referer — источник без пути и запроса, invalid — если источник не разобрался"):
    def lineWith(referer: String): String =
      val request = withCsrf(httpRequest("POST", "/a"))
      request.addHeader("Referer", referer)
      logging.logLine(request).getOrElse(fail("нет строки журнала"))

    assert(lineWith("https://evil.example/path?x=1#y").contains("Referer=https://evil.example, csrf=valid"))
    assert(lineWith(s"$TrustedOrigin/topic/1234").contains(s"Referer=$TrustedOrigin, csrf=valid"))
    assert(lineWith("/topic/1234").contains("Referer=invalid, csrf=valid"))

  test("выключенный режим: строка журнала различает верный и неверный токен и наличие remember_me"):
    val valid = withCsrf(httpRequest("POST", "/a"))
    valid.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, Token), new Cookie("remember_me", "value"))
    assert(logging.logLine(valid).exists(_.contains("csrf=valid, remember_me=yes")))

    val invalid = withCsrf(httpRequest("POST", "/b"), OtherToken)
    assert(logging.logLine(invalid).exists(_.contains("csrf=invalid")))

    val noParam = httpRequest("POST", "/c")
    noParam.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, Token))
    assert(logging.logLine(noParam).exists(_.contains("csrf=invalid")))

  test(
    "выключенный режим: без cookie CSRF_TOKEN запрос в журнал не попадает — он и сейчас не проходит проверку токена"):
    assertEquals(logging.logLine(httpRequest("POST", "/add_comment.jsp")), None)

    val empty = httpRequest("POST", "/add_comment.jsp")
    empty.setCookies(new Cookie(CSRFProtectionService.CSRF_COOKIE, ""))
    assertEquals(logging.logLine(empty), None)

  test("выключенный режим: без cookie CSRF_TOKEN в журнал не попадает и запрос, прошедший по Referer"):
    val request = httpRequest("POST", "/a")
    request.addHeader("Referer", s"$TrustedOrigin/topic/1234")

    assertEquals(logging.passedByReferer(request), None)
    // во включённом режиме пишется каждое решение фильтра
    assert(rejecting.passedByReferer(request).isDefined)

  test("выключенный режим: multipart-тело фильтр не разбирает"):
    val request = withCsrf(httpRequest("POST", "/add.jsp"), OtherToken)
    request.setContentType("multipart/form-data; boundary=xyz")

    assert(logging.logLine(request).exists(_.contains("csrf=multipart")))

  test("выключенный режим: отклонённый запрос всегда уходит дальше по цепочке"):
    val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))
    val chain = MockFilterChain()

    logging.doFilter(request, new MockHttpServletResponse, chain)

    assert(logging.logLine(request).isDefined)
    assertEquals(chain.getRequest eq request, true)

  test("повторная диспетчеризация того же запроса не рассматривает его второй раз"):
    // страницу 403/500 контейнер рендерит повторным проходом цепочки (ERROR), асинхронный контроллер — ASYNC;
    // цепочка при этом проходится целиком, пропускается только сам фильтр
    for (name, checkRequestOrigin) <- Seq("включён" -> None, "выключен" -> Some("false")) do
      val checked = AtomicInteger()
      val counting = newFilter(checkRequestOrigin, () => checked.incrementAndGet())
      val request = withCsrf(httpRequest("POST", "/add_comment.jsp"))

      counting.doFilter(request, new MockHttpServletResponse, MockFilterChain())
      assertEquals(checked.get(), 1, name)

      // ERROR OncePerRequestFilter распознаёт по атрибуту jakarta.servlet.error.request_uri, ASYNC — по типу диспетчера
      request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, request.getRequestURI)

      for dispatcherType <- Seq(DispatcherType.ERROR, DispatcherType.ASYNC) do
        request.setDispatcherType(dispatcherType)
        val chain = MockFilterChain()

        counting.doFilter(request, new MockHttpServletResponse, chain)

        assertEquals(chain.getRequest eq request, true, s"$name $dispatcherType")

      assertEquals(checked.get(), 1, name)

  /** Фильтр над доверенным источником TrustedOrigin; `check` вызывается в начале каждого прохода doFilterInternal */
  private def newFilter(checkRequestOrigin: Option[String], check: Runnable = () => ()): RequestOriginFilter =
    val properties = config(s"$TrustedOrigin/")

    checkRequestOrigin.foreach(properties.setProperty("CheckRequestOrigin", _))

    new RequestOriginFilter(new SiteConfig(properties), CsrfAccessDeniedHandler()):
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
