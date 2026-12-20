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
package ru.org.linux.user

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}
import scalikejdbc.*
import sttp.client4.*
import sttp.model.{HeaderNames, StatusCode, Uri}

import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.section.Section
import ru.org.linux.test.{SpringTestSupport, WebHelper}
import ru.org.linux.util.StringUtil

/** Аватар автора без фотографии на странице топика и в профиле: зритель со стилем «empty» (он по умолчанию) видит
  * картинку сайта, и хеш email автора не уходит в Gravatar и не попадает в исходник страницы.
  *
  * Тест только читает: топик и его автор находятся запросом.
  */
@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[SimpleIntegrationTestConfiguration]))))
class UserpicWebTest extends FunSuite with WebHelper with SpringTestSupport:
  @Autowired
  var userDao: UserDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Топик форума и его автор — активный, не заблокированный, с заданным email (User.hasEmail: NULL вместо email дал бы
    * пустую заглушку) и без фотографии: такой топик и профиль автора аноним открывает, и аватар автора в обоих —
    * заглушка.
    */
  private def topicWithoutPhoto: (Uri, User) =
    val (topicId, urlName, authorId) = springDB.run:
      sql"""SELECT t.id AS topic, g.urlname AS url_name, u.id AS author
            FROM topics t
              JOIN users u ON u.id = t.userid
              JOIN groups g ON g.id = t.groupid
            WHERE g.section = ${Section.Forum} AND NOT t.deleted AND NOT t.draft
              AND u.activated AND NOT u.blocked
              AND u.email IS NOT NULL AND COALESCE(u.photo, '') = ''
            ORDER BY t.id
            LIMIT 1"""
        .map(rs => (rs.int("topic"), rs.string("url_name"), rs.int("author")))
        .single
        .apply()
        .getOrElse(fail("в базе нет топика форума автора без фотографии"))

    val topicUrl = MainUrl.addPath(Section.getUrlName(Section.Forum), urlName, topicId.toString)

    (topicUrl, userDao.getUser(authorId))

  /** Страница, открытая анонимом. */
  private def page(uri: Uri): String =
    val response = basicRequest.get(uri).send(backend)

    assertEquals(response.code, StatusCode.Ok, s"status code: $uri")
    response.body.merge

  test("Картинка сайта вместо Gravatar на странице топика и в профиле"):
    val (topicUrl, author) = topicWithoutPhoto
    val emailHash = StringUtil.gravatarHash(author.email)
    val userpic = s"""src="${UserService.NoPhotoUserpic.url}""""

    for (what, uri) <- Seq("топик" -> topicUrl, "профиль" -> MainUrl.addPath("people", author.nick, "profile")) do
      val body = page(uri)

      assert(body.contains(userpic), s"$what: аватар автора — не картинка сайта")
      assert(!body.contains(emailHash), s"$what: хеш email автора попал на страницу")
      assert(!body.contains("gravatar"), s"$what: на странице есть запрос к Gravatar")

  test("Картинка сайта отдаётся как SVG"):
    val response = basicRequest.get(MainUrl.addPath("img", "no-photo.svg")).send(backend)

    assertEquals(response.code, StatusCode.Ok, "status code")
    assert(
      response.header(HeaderNames.ContentType).exists(_.startsWith("image/svg")),
      s"content type: ${response.header(HeaderNames.ContentType)}")
end UserpicWebTest
