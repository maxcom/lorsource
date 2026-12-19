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

import jakarta.servlet.FilterChain
import jakarta.servlet.http.{Cookie, HttpServletRequest, HttpServletResponse}
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.WebUtils

import ru.org.linux.spring.SiteConfig

/** Проверка источника запроса небезопасным методом по заголовкам, которые ставит сам браузер (doc/csrf.md) — защита от
  * CSRF. Запрос, который не прошла [[RequestOriginPolicy]], получает 403 через [[CsrfAccessDeniedHandler]]; о каждом
  * отказе пишется строка в журнал. Проверка включена всегда: настройки, которая её отключала, нет.
  *
  * О запросе, прошедшем только по `Referer` (браузер без `Sec-Fetch-Site` и `Origin`), пишется строка INFO: по ней
  * видно, какому браузеру ещё нужен резерв ([[passedByReferer]]).
  *
  * Cookie `CSRF_TOKEN` — токен, который сайт выдавал до перехода на проверку заголовков, — больше не читается и
  * стирается первым же ответом запросу, который её принёс ([[clearStaleCsrfCookie]]).
  */
class RequestOriginFilter(siteConfig: SiteConfig, accessDeniedHandler: CsrfAccessDeniedHandler)
    extends OncePerRequestFilter:
  private val policy = RequestOriginPolicy(RequestOriginPolicy.trustedOrigins(siteConfig.getSecureURI))

  private val RememberMeCookie = "remember_me"
  private val StaleCsrfCookie = "CSRF_TOKEN"
  private val NoHeader = "-"
  private val InvalidReferer = "invalid"
  private val Rejected = "Запрос отклонён проверкой источника"
  private val PassedByReferer = "Запрос прошёл по Referer"

  override protected def doFilterInternal(
      request: HttpServletRequest,
      response: HttpServletResponse,
      filterChain: FilterChain): Unit =
    clearStaleCsrfCookie(request, response)

    if denied(request) then
      logger.warn(logLine(request))

      accessDeniedHandler.handle(request, response, RequestOriginDeniedException())
    else
      passedByReferer(request).foreach(logger.info(_))
      filterChain.doFilter(request, response)

  /** Запрос небезопасным методом, который не прошла проверка источника */
  def denied(request: HttpServletRequest): Boolean =
    if RequestOriginPolicy.SafeMethods.contains(request.getMethod) then
      false
    else
      !policy.allows(
        request.getHeader(RequestOriginPolicy.SecFetchSiteHeader),
        request.getHeader(RequestOriginPolicy.OriginHeader),
        request.getHeader(RequestOriginPolicy.RefererHeader)
      )

  /** Строка журнала для отклонённого запроса ([[denied]]) */
  def logLine(request: HttpServletRequest): String = line(request, Rejected)

  /** Строка журнала для запроса небезопасным методом, который прошла только `Referer`: ни `Sec-Fetch-Site`, ни
    * `Origin`, источник в `Referer` — доверенный. None — запрос прошла проверку по другим заголовкам, безопасным
    * методом или не прошла вовсе.
    */
  def passedByReferer(request: HttpServletRequest): Option[String] =
    val onlyReferer =
      !RequestOriginPolicy.SafeMethods.contains(request.getMethod) &&
        request.getHeader(RequestOriginPolicy.SecFetchSiteHeader) == null &&
        request.getHeader(RequestOriginPolicy.OriginHeader) == null && !denied(request)

    if onlyReferer then
      Some(line(request, PassedByReferer))
    else
      None

  /** Cookie CSRF_TOKEN выдавалась на 744 дня, и сама она из браузера не исчезнет: сайт её больше не читает, а она
    * продолжала бы уходить с каждым запросом ещё до двух лет. Для удаления хватает имени и пути — остальные атрибуты в
    * идентичность cookie не входят.
    */
  private def clearStaleCsrfCookie(request: HttpServletRequest, response: HttpServletResponse): Unit =
    if WebUtils.getCookie(request, StaleCsrfCookie) != null then
      val cookie = new Cookie(StaleCsrfCookie, null)
      cookie.setPath("/")
      cookie.setMaxAge(0)
      response.addCookie(cookie)

  private def line(request: HttpServletRequest, verdict: String): String =
    val secFetchSite = value(request.getHeader(RequestOriginPolicy.SecFetchSiteHeader))
    val origin = value(request.getHeader(RequestOriginPolicy.OriginHeader))
    val referer = refererValue(request)
    val userAgent = value(request.getHeader("User-Agent"))

    val rememberMe =
      if hasCookie(request, RememberMeCookie) then
        "yes"
      else
        "no"

    s"$verdict: ${request.getMethod} ${request.getRequestURI}, " +
      s"${RequestOriginPolicy.SecFetchSiteHeader}=$secFetchSite, " +
      s"${RequestOriginPolicy.OriginHeader}=$origin, ${RequestOriginPolicy.RefererHeader}=$referer, " +
      s"$RememberMeCookie=$rememberMe, ip=${request.getRemoteAddr}, User-Agent=$userAgent"

  /** `-` — заголовка нет; `invalid` — есть, но источник из него не получился */
  private def refererValue(request: HttpServletRequest): String =
    val referer = request.getHeader(RequestOriginPolicy.RefererHeader)

    if referer == null then
      NoHeader
    else
      RequestOriginPolicy.refererOrigin(referer).getOrElse(InvalidReferer)

  private def hasCookie(request: HttpServletRequest, name: String): Boolean = WebUtils.getCookie(request, name) != null

  private def value(headerValue: String): String = Option(headerValue).filter(_.nonEmpty).getOrElse(NoHeader)
end RequestOriginFilter
