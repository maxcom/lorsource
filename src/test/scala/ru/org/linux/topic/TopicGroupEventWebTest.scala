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
package ru.org.linux.topic

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import sttp.client4.*
import sttp.model.{StatusCode, Uri}

import ru.org.linux.group.Group
import ru.org.linux.test.WebHelper

/** Новый топик форума «Linux-org-ru» оповещает активных модераторов событием GROUP: на странице уведомлений оно
  * показано со значком и названием форума, попадает в фильтр «форумы» и уходит вместе с удалением топика. Проверяются
  * оба шаблона уведомлений: новый (свои уведомления) и старый (модератор смотрит чужие).
  */
object TopicGroupEventWebTest:
  private val TestGroup = Group.LinuxOrgRu
  private val TestTitle = "Topic Group Event Web Test"
  private val GroupEventTitle = "Новый топик в форуме"

class TopicGroupEventWebTest extends FunSuite with WebHelper:
  import TopicGroupEventWebTest.*

  private def get(auth: String, url: Uri): String =
    val response = basicRequest.cookie(AuthCookie, auth).get(url).send(backend)

    assertEquals(response.code, StatusCode.Ok, s"GET $url")

    response.body.merge

  /** Строка уведомления о топике с таким заголовком — в новом шаблоне (`.notifications-item`) и в старом (строка
    * таблицы).
    */
  private def notificationRow(html: String, title: String): Option[Element] =
    Jsoup.parse(html).select(".notifications-item, .message-table tr").asScala.find(_.text().contains(title))

  test("новый топик форума — в уведомлениях активного модератора, в том числе в фильтре «форумы»"):
    val title = s"$TestTitle ${System.nanoTime()}"

    // вход обновляет lastlogin — модератор активен и получает событие о созданном после этого топике
    val moderatorAuth = doLogin("svu", "passwd")
    val adminAuth = doLogin("maxcom", "passwd")
    val auth = doLogin()

    val topicId = createTopic(auth, TestGroup, title).fold(v => fail(v), identity)

    try
      val row = notificationRow(get(moderatorAuth, uri"${MainUrl}notifications"), title).getOrElse(
        fail("уведомления о новом топике нет среди уведомлений модератора"))

      assert(row.hasClass("notifications-item"), "свои уведомления рендерятся новым шаблоном")
      assert(row.select(s"[title='$GroupEventTitle']").asScala.nonEmpty, "событие GROUP показано со значком форума")
      assert(row.text().contains("Linux-org-ru"), "назван форум топика")

      val filtered = get(moderatorAuth, uri"${MainUrl}notifications?filter=group")
      assert(notificationRow(filtered, title).isDefined, "событие GROUP попадает в фильтр по своему типу")

      val byTag = get(moderatorAuth, uri"${MainUrl}notifications?filter=tag")
      assert(notificationRow(byTag, title).isEmpty, "событие GROUP — не событие по тегу")

      // старый шаблон: модератор смотрит уведомления другого пользователя
      val oldDesignRow = notificationRow(get(adminAuth, uri"${MainUrl}show-replies.jsp?nick=svu"), title).getOrElse(
        fail("в старом шаблоне уведомлений события нет"))
      assert(oldDesignRow.select(s"[title='$GroupEventTitle']").asScala.nonEmpty, "в старом шаблоне — тот же значок")
    finally
      deleteTopic(auth, topicId)
    end try

    assert(
      notificationRow(get(moderatorAuth, uri"${MainUrl}notifications"), title).isEmpty,
      "уведомление удаляется вместе с топиком")
end TopicGroupEventWebTest
