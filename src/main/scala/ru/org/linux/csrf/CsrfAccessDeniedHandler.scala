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

import jakarta.servlet.http.{HttpServletRequest, HttpServletResponse}
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.web.access.AccessDeniedHandler

import ru.org.linux.auth.AccessViolationException

/** Страница 403 (`errors/code403.jsp`) для запроса, который не прошла проверка источника ([[RequestOriginFilter]]), и
  * для прочих `AccessDeniedException` цепочки фильтров.
  */
class CsrfAccessDeniedHandler extends AccessDeniedHandler:
  override def handle(
      request: HttpServletRequest,
      response: HttpServletResponse,
      accessDeniedException: AccessDeniedException): Unit =
    if !response.isCommitted then
      val message =
        accessDeniedException match
          case _: RequestOriginDeniedException =>
            CsrfAccessDeniedHandler.RequestOriginMessage
          case _ =>
            CsrfAccessDeniedHandler.DeniedMessage

      request.setAttribute("exception", AccessViolationException(message))
      response.sendError(HttpServletResponse.SC_FORBIDDEN)

  end handle

object CsrfAccessDeniedHandler:
  private val DeniedMessage = "Доступ запрещен"

  /** Текст страницы 403 для запроса, который пришёл не с сайта: страница дописывает точку */
  val RequestOriginMessage =
    "Запрос пришёл не с сайта. Перезагрузите страницу и повторите попытку; если ошибка повторяется, обновите браузер и " +
      "проверьте, что его настройки, прокси и расширения не удаляют заголовки Origin, Referer и Sec-Fetch-Site"

/** Отказ запросу небезопасным методом, источник которого не подтверждён заголовками `Sec-Fetch-Site` и `Origin`
  * (`RequestOriginFilter`), а без них — `Referer` своего источника. Не бросается: фильтр передаёт его в
  * `CsrfAccessDeniedHandler` — так же оформляется страница 403 и для `AccessDeniedException` из цепочки фильтров.
  */
final class RequestOriginDeniedException extends AccessDeniedException(CsrfAccessDeniedHandler.RequestOriginMessage)
