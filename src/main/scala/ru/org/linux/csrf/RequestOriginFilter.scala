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

/** Первый этап замены CSRF-токена проверкой источника запроса (doc/csrf.md): ничего не блокирует, а записывает в журнал
  * запросы, которые отклонила бы [[RequestOriginPolicy]].
  *
  * Стоит в цепочке сразу после CsrfFilter: запрос с неверным токеном до фильтра не доходит, поэтому строка с csrf=valid
  * — запрос, который сегодня проходит, а после включения проверки получит 403. Шесть путей с ручной проверкой
  * (`SpringSecurityConfiguration.ManuallyCheckedCsrfPaths`) CsrfFilter пропускает; для них фильтр сверяет токен сам,
  * если тело не multipart, — csrf=invalid в строке означает, что запрос отклонён и сейчас.
  */
class RequestOriginFilter(siteConfig: SiteConfig) extends OncePerRequestFilter:
  private val policy = RequestOriginPolicy(RequestOriginPolicy.trustedOrigins(siteConfig.getSecureURI))

  private val RememberMeCookie = "remember_me"
  private val MultipartToken = "multipart"

  override protected def doFilterInternal(
      request: HttpServletRequest,
      response: HttpServletResponse,
      filterChain: FilterChain): Unit =
    wouldReject(request).foreach(logger.warn(_))

    filterChain.doFilter(request, response)

  /** Строка журнала для запроса, который отклонила бы проверка источника. None — запрос разрешён, безопасный метод или
    * нет cookie CSRF_TOKEN: без неё запрос и сейчас не проходит проверку токена.
    */
  def wouldReject(request: HttpServletRequest): Option[String] =
    if RequestOriginPolicy.SafeMethods.contains(request.getMethod) then
      None
    else
      val secFetchSite = request.getHeader(RequestOriginPolicy.SecFetchSiteHeader)
      val origin = request.getHeader(RequestOriginPolicy.OriginHeader)

      if policy.allows(secFetchSite, origin) then
        None
      else
        csrfTokenState(request).map: token =>
          val rememberMe =
            if hasCookie(request, RememberMeCookie) then
              "yes"
            else
              "no"

          s"Запрос отклонила бы проверка источника: ${request.getMethod} ${request.getRequestURI}, " +
            s"${RequestOriginPolicy.SecFetchSiteHeader}=${value(secFetchSite)}, " +
            s"${RequestOriginPolicy.OriginHeader}=${value(origin)}, csrf=$token, " +
            s"$RememberMeCookie=$rememberMe, ip=${request.getRemoteAddr}, " +
            s"User-Agent=${value(request.getHeader("User-Agent"))}"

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

  private def hasCookie(request: HttpServletRequest, name: String): Boolean = WebUtils.getCookie(request, name) != null

  private def value(headerValue: String): String = Option(headerValue).filter(_.nonEmpty).getOrElse("-")
end RequestOriginFilter
