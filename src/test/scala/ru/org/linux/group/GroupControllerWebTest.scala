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
package ru.org.linux.group

import munit.FunSuite
import org.jsoup.Jsoup
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode}

import ru.org.linux.test.{DemoDb, WebHelper}

class GroupControllerWebTest extends FunSuite with WebHelper:
  /** Группа без расширенного описания ищется в demo.db, а не пришпиливается к urlname: описание групп — данные
    * production, и у зафиксированной группы оно может появиться.
    */
  private val GroupWithoutLongInfo = DemoDb.ForumGroupWithoutLongInfo

  test("group page without trailing slash redirects to canonical form"):
    val response = basicRequest.get(MainUrl.addPath("forum", "talks")).followRedirects(false).send(backend)

    assertEquals(response.code, StatusCode.MovedPermanently, "status code")
    assertEquals(response.header(HeaderNames.Location), Some("/forum/talks/"), "location")

  test("talks page contains info"):
    val response = basicRequest.get(MainUrl.addPath("forum", "talks")).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".infoblock").text().nonEmpty, "infoblock should have text")

  authorized("maxcom").test("talks page contains info and edit link for moderator"): auth =>
    val response = basicRequest.get(uri"${MainUrl}forum/talks/").cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".infoblock").text().nonEmpty, "infoblock should have text")

    assertEquals("[править]", doc.select(".infoblock p").last.text(), "last paragraph should be edit link")

    assertEquals("groupmod.jsp?group=8404", doc.select(".infoblock p").last.select("a").attr("href"), "edit link href")

  authorized("maxcom").test("group without long info shows no infoblock-small for moderator"): auth =>
    val response = basicRequest.get(uri"${MainUrl}forum/$GroupWithoutLongInfo/").cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".infoblock-small").isEmpty, "infoblock-small should not be present for group without long info")
end GroupControllerWebTest
