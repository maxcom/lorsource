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
import jakarta.servlet.http.{HttpServletRequest, HttpServletResponse}
import org.springframework.util.StringUtils
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.WebUtils

import ru.org.linux.spring.SiteConfig

/** Проверка источника запроса небезопасным методом по заголовкам, которые ставит сам браузер (doc/csrf.md). Работает
  * вместе с проверкой CSRF-токена, а не вместо неё: фильтр стоит в цепочке сразу после CsrfFilter, поэтому запрос с
  * неверным токеном до него не доходит.
  *
  * Режим задаёт `CheckRequestOrigin` (`SiteConfig.checkRequestOrigin`):
  *   - включён (по умолчанию) — запрос, который не прошла [[RequestOriginPolicy]], получает 403 через
  *     [[CsrfAccessDeniedHandler]]; о каждом отказе пишется строка в журнал;
  *   - выключен — запрос уходит дальше по цепочке, фильтр только записывает в журнал те, которые отклонила бы проверка.
  *     Строка пишется только при cookie CSRF_TOKEN: без неё запрос и сейчас не проходит проверку токена.
  *
  * О запросе, прошедшем только по `Referer` (браузер без `Sec-Fetch-Site` и `Origin`), в обоих режимах пишется строка
  * INFO: по ним видно, какому браузеру ещё нужен резерв ([[passedByReferer]]).
  *
  * Шесть путей с ручной проверкой (`SpringSecurityConfiguration.ManuallyCheckedCsrfPaths`) CsrfFilter пропускает, и до
  * фильтра доходит запрос с любым токеном. Для строки журнала фильтр сверяет токен сам, если тело не multipart; на
  * решение токен не влияет.
  */
class RequestOriginFilter(siteConfig: SiteConfig, accessDeniedHandler: CsrfAccessDeniedHandler)
    extends OncePerRequestFilter:
  private val policy = RequestOriginPolicy(RequestOriginPolicy.trustedOrigins(siteConfig.getSecureURI))
  private val reject = siteConfig.checkRequestOrigin

  private val RememberMeCookie = "remember_me"
  private val MultipartToken = "multipart"
  private val NoCookieToken = "-"
  private val NoHeader = "-"
  private val InvalidReferer = "invalid"
  private val Rejected = "Запрос отклонён проверкой источника"
  private val WouldReject = "Запрос отклонила бы проверка источника"
  private val PassedByReferer = "Запрос прошёл по Referer"

  override protected def doFilterInternal(
      request: HttpServletRequest,
      response: HttpServletResponse,
      filterChain: FilterChain): Unit =
    if denied(request) then
      logLine(request).foreach(logger.warn(_))

      if reject then
        accessDeniedHandler.handle(request, response, RequestOriginDeniedException())
      else
        filterChain.doFilter(request, response)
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

  /** Строка журнала для отклонённого запроса ([[denied]]). None — режим журнала и нет cookie CSRF_TOKEN: без неё запрос
    * и сейчас не проходит проверку токена.
    */
  def logLine(request: HttpServletRequest): Option[String] =
    val token = csrfTokenState(request)

    Option.when(logged(token)):
      val verdict =
        if reject then
          Rejected
        else
          WouldReject

      line(request, verdict, token)

  /** Строка журнала для запроса небезопасным методом, который прошла только `Referer`: ни `Sec-Fetch-Site`, ни
    * `Origin`, источник в `Referer` — доверенный. None — запрос прошла проверку по другим заголовкам, безопасным
    * методом или не прошла вовсе. Как и [[logLine]], в режиме журнала пишется только при cookie CSRF_TOKEN.
    */
  def passedByReferer(request: HttpServletRequest): Option[String] =
    val onlyReferer =
      !RequestOriginPolicy.SafeMethods.contains(request.getMethod) &&
        request.getHeader(RequestOriginPolicy.SecFetchSiteHeader) == null &&
        request.getHeader(RequestOriginPolicy.OriginHeader) == null && !denied(request)

    if onlyReferer then
      val token = csrfTokenState(request)

      Option.when(logged(token))(line(request, PassedByReferer, token))
    else
      None

  /** None — cookie CSRF_TOKEN нет; multipart — тело не разбирается, токен остаётся неизвестным */
  private def csrfTokenState(request: HttpServletRequest): Option[String] =
    val cookie = Option(WebUtils.getCookie(request, CSRFProtectionService.CSRF_COOKIE))
      .map(_.getValue)
      .filter(_.nonEmpty)

    cookie.map: cookieValue =>
      if StringUtils.startsWithIgnoreCase(request.getContentType, "multipart/") then
        MultipartToken
      else
        val token = Option(request.getParameter(CSRFProtectionService.CSRF_INPUT_NAME)).filter(_.nonEmpty)

        if token.exists(CSRFProtectionService.tokenMatches(cookieValue, _)) then
          "valid"
        else
          "invalid"

  /** В режиме журнала строка пишется только при cookie CSRF_TOKEN: без неё запрос и сейчас не проходит проверку токена
    */
  private def logged(token: Option[String]): Boolean = reject || token.isDefined

  private def line(request: HttpServletRequest, verdict: String, token: Option[String]): String =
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
      s"csrf=${token.getOrElse(NoCookieToken)}, " +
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
