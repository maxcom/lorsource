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
    assert(policy.allows("same-origin", null, null))
    assert(policy.allows("same-origin", "https://evil.example", null))

  test("доверенный Origin разрешён при любом Sec-Fetch-Site, включая отсутствие заголовка"):
    // браузеры старше марта 2023 не присылают Sec-Fetch-*, поэтому всё, кроме same-origin, решает Origin
    for secFetchSite <- Seq("cross-site", "same-site", "none", null, "значение-будущей-версии") do
      assert(policy.allows(secFetchSite, Site, null), label(secFetchSite))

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
        assert(!policy.allows(secFetchSite, origin, null), s"$label(secFetchSite) / $label(origin)")

  test("без Sec-Fetch-Site и Origin запрос разрешает Referer своего источника"):
    // Firefox до 70-й версии не ставит Origin на same-origin POST; Referer браузер пишет с путём и запросом
    val trusted = Seq(
      "https://www.linux.org.ru/topic/1234",
      "https://www.linux.org.ru/topic/1234?page=1&filter=on#comment",
      "https://www.linux.org.ru:443/",
      "https://www.linux.org.ru",
      "HTTPS://WWW.LINUX.ORG.RU:443/",
      "https://www.linux.org.ru/tag/c++",
      "https://www.linux.org.ru/search?q=a[b]|c^d" // эти символы браузер в пути и запросе не кодирует
    )

    for referer <- trusted do
      assert(policy.allows(null, null, referer), referer)

  test("Referer своего источника не помогает, когда браузер прислал Sec-Fetch-Site или Origin"):
    // приславший хоть один из них уже назвал источник: Origin: null — sandboxed iframe, same-site — другой поддомен
    val own = "https://www.linux.org.ru/topic/1234"

    for secFetchSite <- Seq("same-site", "cross-site", "none", "значение-будущей-версии", "") do
      assert(!policy.allows(secFetchSite, null, own), label(secFetchSite))

    for origin <- Seq("null", "https://evil.example", "https://beta.linux.org.ru", "") do
      assert(!policy.allows(null, origin, own), label(origin))

  test("чужой, относительный и битый Referer отклоняются без Sec-Fetch-Site и Origin"):
    val rejected = Seq(
      null,
      "",
      "null",
      "/topic/1234", // относительный адрес
      "topic/1234",
      "//www.linux.org.ru/topic/1234", // без схемы
      "https:www.linux.org.ru/topic/1234",
      " https://www.linux.org.ru/topic/1234",
      "https://beta.linux.org.ru/topic/1234", // другой поддомен
      "http://www.linux.org.ru/topic/1234", // схема входит в источник
      "https://www.linux.org.ru.evil.example/",
      "https://www.linux.org.ru@evil.example/", // хост — evil.example, сайт — в userinfo
      "https://evil.example@www.linux.org.ru/", // userinfo не разбирается: хосту не доверяем
      "https://www.linux.org.ru:8443/",
      "https://www.linux.org.ru./",
      "https://www_linux.org.ru/",
      "https://www.linux.org.ru\\@evil.example/",
      "https://evil.example/?next=https://www.linux.org.ru/"
    )

    for referer <- rejected do
      assert(!policy.allows(null, null, referer), label(referer))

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

  test("refererOrigin — источник Referer в том же виде, что Origin, или None, если он не получился"):
    assertEquals(RequestOriginPolicy.refererOrigin("https://www.linux.org.ru/topic/1234?page=1#comment"), Some(Site))
    assertEquals(RequestOriginPolicy.refererOrigin("HTTPS://WWW.Linux.org.ru:443/path?x=1"), Some(Site))
    assertEquals(RequestOriginPolicy.refererOrigin("https://evil.example/path"), Some("https://evil.example"))
    assertEquals(
      RequestOriginPolicy.refererOrigin("https://www.linux.org.ru:8443/ws"),
      Some("https://www.linux.org.ru:8443"))

    // userinfo не разбирается, с какой бы стороны он ни стоял
    val notParsed = Seq(
      "/topic/1234",
      "https://www.linux.org.ru@evil.example/",
      "https://evil.example@www.linux.org.ru/",
      "https://www.linux.org.ru:99999/",
      "https://www.linux.org.ru\\@evil.example/",
      ""
    )

    for referer <- notParsed do
      assertEquals(RequestOriginPolicy.refererOrigin(referer), None, label(referer))

    assertEquals(RequestOriginPolicy.refererOrigin(null), None)

  test("доверенный источник сайта — источник SecureUrl"):
    assertEquals(RequestOriginPolicy.trustedOrigins(LorURI.parse("https://www.linux.org.ru:443/")), Set(Site))
end RequestOriginPolicyTest
