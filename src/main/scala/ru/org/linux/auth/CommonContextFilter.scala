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

import java.time.ZoneId
import java.time.zone.ZoneRulesException
import java.util.Locale

import jakarta.servlet.{FilterChain, ServletRequest, ServletResponse}
import jakarta.servlet.http.{HttpServletRequest, HttpServletResponse}
import org.springframework.beans.factory.InitializingBean
import org.springframework.web.filter.GenericFilterBean

import ru.org.linux.auth.CommonContextFilter.{BadTimezones, Russian}
import ru.org.linux.site.Template
import ru.org.linux.spring.SiteConfig
import ru.org.linux.user.UserService

object CommonContextFilter:
  private val Russian = Locale.forLanguageTag("ru")
  private val BadTimezones: Set[String] = Set("Factory", "Etc/Unknown")

class CommonContextFilter(siteConfig: SiteConfig, ipBlockService: IpBlockService, userService: UserService)
    extends GenericFilterBean
    with InitializingBean:
  override def doFilter(req: ServletRequest, res: ServletResponse, chain: FilterChain): Unit =
    val request = req.asInstanceOf[HttpServletRequest]
    val response = res.asInstanceOf[HttpServletResponse]
    val currentUser = AuthUtil.getCurrentUser

    val cookies = getCookies(request)
    val timezoneName = cookies.get("tz").filter(_.nonEmpty).filterNot(BadTimezones.contains)

    val timezone =
      (
        try
          timezoneName.map(ZoneId.of)
        catch
          case ex: ZoneRulesException =>
            logger.info(s"Wrong timezone: $timezoneName (${ex.toString})")
            None
      ).getOrElse(ZoneId.systemDefault())

    request.setAttribute("timezone", timezone)

    request.setAttribute("configuration", siteConfig)
    request.setAttribute("template", new Template)

    if currentUser != null then
      request.setAttribute("currentUser", currentUser)
    else
      request.setAttribute("currentUser", userService.getAnonymous)

    val ipBlockInfo = ipBlockService.getBlockInfo(request.getRemoteAddr)
    request.setAttribute("ipBlockInfo", ipBlockInfo)
    request.setAttribute("captchaRequired", currentUser == null || ipBlockInfo.captchaRequired)

    request.setCharacterEncoding("utf-8")
    res.setLocale(Russian)

    response.addHeader("Cache-Control", "private")

    // Ник авторизованного пользователя — для access.log nginx ($upstream_http_x_lor_user);
    // nginx прячет заголовок от клиента (proxy_hide_header). Ник — ASCII [a-z0-9_-] (StringUtil.checkLoginName).
    if currentUser != null then
      response.setHeader("X-Lor-User", currentUser.nick)

    chain.doFilter(req, res)
  end doFilter

  private def getCookies(request: HttpServletRequest): Map[String, String] =
    Option(request.getCookies)
      .map { cookies =>
        cookies.view.map(c => c.getName -> c.getValue).toMap
      }
      .getOrElse(Map.empty)
end CommonContextFilter
