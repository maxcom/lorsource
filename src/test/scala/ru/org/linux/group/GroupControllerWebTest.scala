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
import org.jsoup.nodes.Document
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

    assert(doc.select("a[href*=\"groupmod.jsp\"]").isEmpty, "настройки группы не показываются анониму")

  authorized("maxcom").test("talks page contains info and settings button for moderator"): auth =>
    val response = basicRequest.get(uri"${MainUrl}forum/talks/").cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".infoblock").text().nonEmpty, "infoblock should have text")

    val settings = doc.select("a[href*=\"groupmod.jsp\"]")
    assertEquals(settings.size, 1, "на странице одна ссылка на настройки группы")
    assertEquals("Настройки", settings.first().text(), "кнопка настроек в навигации")

  authorized("maxcom").test("group without long info shows no infoblock-small for moderator"): auth =>
    val response = basicRequest.get(uri"${MainUrl}forum/$GroupWithoutLongInfo/").cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".infoblock-small").isEmpty, "infoblock-small should not be present for group without long info")

  /** Группа без описаний вообще (и info, и longinfo пусты) не показывает пустой блок с фоном: страница ищется в
    * demo.db, а не пришпиливается к urlname — по той же причине, что и GroupWithoutLongInfo выше.
    */
  test("group without any info shows no infoblock"):
    val response = basicRequest.get(uri"${MainUrl}forum/${DemoDb.ForumGroupWithoutInfo}/").send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".infoblock").isEmpty, "infoblock should not be present for group without any info")

  /** id группы talks: не пришпиливаем его к demo.db, берём кнопку «Настройки» со страницы группы */
  private def talksGroupId(auth: String): Int =
    val response = basicRequest.get(uri"${MainUrl}forum/talks/").cookie(AuthCookie, auth).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())
    val href = doc.select("a[href*=\"groupmod.jsp\"]").attr("href")

    href
      .stripPrefix("groupmod.jsp?group=")
      .toIntOption
      .getOrElse(fail(s"кнопка «Настройки» не найдена на странице группы talks: $href"))

  private def fetchGroupForm(auth: String, groupId: Int): Document =
    val response = basicRequest
      .get(MainUrl.addPath("groupmod.jsp").withParam("group", groupId.toString))
      .cookie(AuthCookie, auth)
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    Jsoup.parse(response.body.merge, response.request.uri.toString())

  /** Значения обязательных полей формы правки группы: POST требует все, отдаём группе её же значения. longinfo берём
    * wholeText: описание многострочное, text() схлопнул бы переводы строк и изменил бы данные группы.
    */
  private def groupFormFields(doc: Document): Map[String, String] =
    val resolvable =
      if doc.select("input[name=resolvable]").hasAttr("checked") then
        Map("resolvable" -> "on")
      else
        Map.empty[String, String]

    Map(
      "group" -> doc.select("input[name=group]").attr("value"),
      "title" -> doc.select("input[name=title]").attr("value"),
      "info" -> doc.select("input[name=info]").attr("value"),
      "urlName" -> doc.select("input[name=urlName]").attr("value"),
      "longinfo" -> Option(doc.selectFirst("textarea[name=longinfo]")).map(_.wholeText()).getOrElse("")
    ) ++ resolvable

  private def postGroupForm(auth: String, fields: Map[String, String]): Unit =
    val response = basicRequest
      .body(fields)
      .cookie(AuthCookie, auth)
      .post(MainUrl.addPath("groupmod.jsp"))
      .send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")

    val doc = Jsoup.parse(response.body.merge, response.request.uri.toString())

    assert(doc.select(".error").isEmpty, s"форма вернула ошибку: ${doc.select(".error").text()}")

  authorized("maxcom").test("administrator sees excluded tags field and can change it"): auth =>
    val groupId = talksGroupId(auth)
    val fields = groupFormFields(fetchGroupForm(auth, groupId))

    postGroupForm(auth, fields ++ Map("excludedTags" -> "Linux, Тест-тег"))

    // сохранённое значение показывается нормализованным: trim, нижний регистр, сортировка
    assertEquals(fetchGroupForm(auth, groupId).select("input[name=excludedTags]").attr("value"), "linux,тест-тег")

    // чистим за собой: настройка вернулась к пустому значению
    postGroupForm(auth, fields ++ Map("excludedTags" -> ""))

    assertEquals(fetchGroupForm(auth, groupId).select("input[name=excludedTags]").attr("value"), "")

  authorized("svu").test("moderator form has no excluded tags field and posted value is ignored"): auth =>
    val groupId = talksGroupId(auth)
    val form = fetchGroupForm(auth, groupId)
    val fields = groupFormFields(form)

    assert(form.select("input[name=excludedTags]").isEmpty, "у модератора поля «Исключаемые теги» быть не должно")

    // подделанный POST с полем, которого в форме модератора нет, игнорируется
    postGroupForm(auth, fields ++ Map("excludedTags" -> "hacked"))

    // а проверяем под администратором: значение осталось пустым
    val adminAuth = doLogin("maxcom")

    assertEquals(fetchGroupForm(adminAuth, groupId).select("input[name=excludedTags]").attr("value"), "")
end GroupControllerWebTest
