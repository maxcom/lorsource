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

import java.util.Locale

import ru.org.linux.util.LorURI

/** Проверка источника небезопасного запроса (всё, кроме `SafeMethods`) по заголовкам, которые ставит сам браузер:
  * запрос разрешён, если `Sec-Fetch-Site: same-origin` или `Origin` — один из доверенных источников сайта.
  *
  * Остальные значения Sec-Fetch-Site решаются по Origin: cross-site, same-site (другой поддомен), none (набранный
  * вручную адрес), неизвестное значение браузера будущей версии, отсутствие заголовка — оно бывает у не-браузерного
  * клиента и у браузера старше марта 2023 (Chrome 76, Firefox 90, Safari 16.4); кроме того, Sec-Fetch-* приходит только
  * по HTTPS. Чужой Origin и `null` (sandboxed iframe, redirect с другого источника) отклоняются. Откуда взялась
  * проверка и как внедряется — doc/csrf.md.
  */
final class RequestOriginPolicy(trustedOrigins: Set[String]):
  def allows(secFetchSite: String, origin: String): Boolean =
    secFetchSite == RequestOriginPolicy.SameOrigin || (origin != null && trustedOrigins.contains(origin))

object RequestOriginPolicy:
  val SecFetchSiteHeader = "Sec-Fetch-Site"
  val OriginHeader = "Origin"

  private val SameOrigin = "same-origin"

  /** Методы, которые по RFC 9110 не должны менять состояние; тот же набор, что не проверяет CsrfFilter */
  val SafeMethods: Set[String] = Set("GET", "HEAD", "OPTIONS", "TRACE")

  private val DefaultPorts = Map("http" -> 80, "https" -> 443)

  /** Доверенные источники сайта — источник SecureUrl: страницы отдаются только с него, остальные хосты urlrewrite.xml
    * перенаправляет туда же
    */
  def trustedOrigins(siteUrl: LorURI): Set[String] = Set(origin(siteUrl))

  /** Источник URL в том виде, в каком браузер присылает его в Origin: scheme://host[:port] в нижнем регистре, без порта
    * по умолчанию
    */
  def origin(url: LorURI): String =
    val scheme = url.getScheme.toLowerCase(Locale.ROOT)
    val host = url.getHost.toLowerCase(Locale.ROOT)
    val port = url.getPort

    if port == -1 || port == DefaultPorts.getOrElse(scheme, -1) then
      s"$scheme://$host"
    else
      s"$scheme://$host:$port"
end RequestOriginPolicy
