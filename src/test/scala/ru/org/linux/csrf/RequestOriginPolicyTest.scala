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

import munit.FunSuite

import ru.org.linux.util.LorURI

class RequestOriginPolicyTest extends FunSuite:
  private val Site = "https://www.linux.org.ru"
  private val policy = RequestOriginPolicy(Set(Site))

  private def label(value: String): String = Option(value).getOrElse("<нет заголовка>")

  test("same-origin разрешён без проверки Origin"):
    assert(policy.allows("same-origin", null))
    assert(policy.allows("same-origin", "https://evil.example"))

  test("доверенный Origin разрешён при любом Sec-Fetch-Site, включая отсутствие заголовка"):
    // браузеры старше марта 2023 не присылают Sec-Fetch-*, а Origin есть у каждого POST
    for secFetchSite <- Seq("cross-site", "same-site", "none", null, "значение-будущей-версии") do
      assert(policy.allows(secFetchSite, Site), label(secFetchSite))

  test("чужой, пустой и null Origin отклоняются при любом Sec-Fetch-Site"):
    val rejected = Seq(
      "https://evil.example",
      "https://beta.linux.org.ru",
      "http://www.linux.org.ru", // схема входит в источник
      "null", // sandboxed iframe, redirect с другого источника
      "",
      null
    )

    for secFetchSite <- Seq("cross-site", "same-site", "none", null) do
      for origin <- rejected do
        assert(!policy.allows(secFetchSite, origin), s"$label(secFetchSite) / $label(origin)")

  test("safe methods — те, что не проверяет CsrfFilter"):
    assertEquals(RequestOriginPolicy.SafeMethods, Set("GET", "HEAD", "OPTIONS", "TRACE"))

  test("origin записан как в заголовке Origin браузера"):
    assertEquals(RequestOriginPolicy.origin(LorURI.parse("https://www.linux.org.ru/")), Site)
    // порт по умолчанию браузер в Origin не пишет
    assertEquals(RequestOriginPolicy.origin(LorURI.parse("https://WWW.Linux.org.ru:443/path?x=1")), Site)
    assertEquals(RequestOriginPolicy.origin(LorURI.parse("http://www.linux.org.ru:80/")), "http://www.linux.org.ru")
    assertEquals(RequestOriginPolicy.origin(LorURI.parse("http://127.0.0.1:8080/")), "http://127.0.0.1:8080")
    assertEquals(
      RequestOriginPolicy.origin(LorURI.parse("https://www.linux.org.ru:8443/ws")),
      "https://www.linux.org.ru:8443")

  test("доверенный источник сайта — источник SecureUrl"):
    assertEquals(RequestOriginPolicy.trustedOrigins(LorURI.parse("https://www.linux.org.ru:443/")), Set(Site))
end RequestOriginPolicyTest
