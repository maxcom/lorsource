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
package ru.org.linux.test

import java.nio.file.{Files, Path}
import java.sql.DriverManager
import java.util.Properties

import scala.util.Using

import scalikejdbc.*

import ru.org.linux.section.Section
import ru.org.linux.topic.TopicPermissionService.ViewDeletedScore
import ru.org.linux.user.UserService

/** Тестовая база, загруженная из sql/demo.db, для тестов без Spring-контекста (веб-тесты говорят с приложением по
  * HTTP). Слепок перегенерируют, и окно среза движется, поэтому тесты не пришпиливаются к конкретным строкам: нужная
  * строка ищется запросом по её свойствам.
  *
  * Соединение открывается с реквизитами приложения (jdbc.* в config.properties) только на чтение и на один вызов `run`.
  */
object DemoDb:
  private val ConfigDir = Path.of("src/main/webapp/WEB-INF")

  /** Свойства приложения — те же config.properties, что читает applicationContext.xml: локальный файл, если он есть,
    * перекрывает config.properties.dist, а конфигурация Jetty интеграционных тестов (config-test.properties) грузится
    * последней.
    */
  def appProperty(name: String): String =
    val properties = new Properties

    for file <- Seq("config.properties.dist", "config.properties") do
      val path = ConfigDir.resolve(file)

      if Files.isRegularFile(path) then
        Using.resource(Files.newInputStream(path)): in =>
          properties.load(in)

    Option(getClass.getResourceAsStream("/config-test.properties")).foreach: in =>
      Using.resource(in): stream =>
        properties.load(stream)

    properties.getProperty(name)

  private lazy val Url = appProperty("jdbc.url")
  private lazy val User = appProperty("jdbc.user")
  private lazy val Password = appProperty("jdbc.password")

  /** Выполняет запросы к тестовой базе так же, как SpringDB.run в тестах с контекстом. */
  def run[A](f: DBSession ?=> A): A =
    Using.resource(DriverManager.getConnection(Url, User, Password)): conn =>
      // На autocommit-соединении pgjdbc не выполняет SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY:
      // флаг из setReadOnly относится только к BEGIN, поэтому транзакцию открываем явно
      conn.setAutoCommit(false)
      conn.setReadOnly(true)
      f(using DBSession(conn))

  /** Пользователь, которым веб-тесты входят по умолчанию (`WebHelper.TestUser`): обычный — не модератор, корректор и
    * администратор — и с максимальными правами: score >= 500 даёт пять зелёных звёзд, а с ними и наибольший дневной
    * лимит топиков (GroupPermissionService.topicLimit).
    */
  lazy val PlainUser: String =
    run:
      sql"""SELECT nick FROM users
            WHERE activated AND NOT blocked AND NOT canmod AND NOT candel AND NOT corrector AND score >= 500
            ORDER BY id
            LIMIT 1"""
        .map(rs => rs.string("nick"))
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет обычного пользователя с score >= 500"))

  /** Корректор — не модератор и не администратор: правит чужие топики премодерируемых разделов и подтверждает их, но не
    * переносит топики и не отменяет подтверждение.
    */
  lazy val Corrector: String =
    run:
      sql"""SELECT nick FROM users
            WHERE corrector AND NOT canmod AND NOT candel AND activated AND NOT blocked AND passwd <> ''
              AND (frozen_until IS NULL OR frozen_until <= CURRENT_TIMESTAMP)
            ORDER BY id
            LIMIT 1"""
        .map(rs => rs.string("nick"))
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет корректора"))

  /** Обычный пользователь с низким score (ниже ViewDeletedScore): удалённые топики ему закрыты, и проверка их просмотра
    * называет причину «низкий score». Замороженные исключены: им PUT/POST могут запрещаться раньше. Служебная запись
    * «Deleted» (score 0) исключена: иначе первой по id выбирается она, и тест входит под ней.
    */
  lazy val LowScoreUser: String =
    run:
      sql"""SELECT u.nick FROM users u
            WHERE u.activated AND NOT u.blocked AND NOT u.canmod AND NOT u.candel AND u.passwd <> ''
              AND u.id > ${UserService.DeletedUserId}
              AND (u.frozen_until IS NULL OR u.frozen_until <= CURRENT_TIMESTAMP)
              AND u.score < $ViewDeletedScore
            ORDER BY u.id
            LIMIT 1"""
        .map(rs => rs.string("nick"))
        .single
        .apply()
        .getOrElse(throw new AssertionError(s"в тестовой базе нет обычного пользователя с score < $ViewDeletedScore"))

  /** Устаревший топик форума с неудалённым комментарием. */
  case class ExpiredTopic(id: Int, commentId: Int, group: String)

  /** Устаревшие топики форума с неудалённым комментарием, по одному на топик. Устаревание считается так же, как в
    * TopicDao (`expired`): закреплённый топик не устаревает.
    */
  lazy val ExpiredForumTopics: Seq[ExpiredTopic] =
    run:
      sql"""SELECT t.id AS topic, g.urlname AS group_name,
                   (SELECT min(c.id) FROM comments c WHERE c.topic = t.id AND NOT c.deleted) AS comment
            FROM topics t
              JOIN groups g ON g.id = t.groupid
              JOIN sections s ON s.id = g.section
            WHERE s.id = ${Section.Forum}
              AND NOT t.deleted
              AND NOT t.draft
              AND NOT t.sticky
              AND (t.moderate OR NOT s.moderate)
              AND COALESCE(t.commitdate, t.postdate) < (CURRENT_TIMESTAMP - s.expire)
              AND EXISTS (SELECT 1 FROM comments c WHERE c.topic = t.id AND NOT c.deleted)
            ORDER BY t.id"""
        .map(rs => ExpiredTopic(rs.int("topic"), rs.int("comment"), rs.string("group_name")))
        .list
        .apply()

  /** `index`-й (с нуля) устаревший топик форума с комментарием. */
  def expiredForumTopic(index: Int): ExpiredTopic =
    ExpiredForumTopics
      .lift(index)
      .getOrElse(
        throw new AssertionError(s"в тестовой базе меньше ${index + 1} устаревших топиков форума с комментарием"))

  /** Пользователь без топиков: лента его сообщений (`/people/<nick>/`) отдаёт 404. */
  lazy val UserWithoutTopics: String =
    run:
      sql"""SELECT nick FROM users u
            WHERE u.id > 3 AND NOT EXISTS (SELECT 1 FROM topics t WHERE t.userid = u.id)
            ORDER BY u.id
            LIMIT 1"""
        .map(rs => rs.string("nick"))
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет пользователя без топиков"))

  /** Первый по id обычный пользователь — не заблокирован и не заморожен, не модератор, корректор и администратор — при
    * дополнительном условии `also`.
    */
  private def plainUser(also: SQLSyntax, missing: String): String =
    run:
      sql"""SELECT nick FROM users u
            WHERE u.id > ${UserService.DeletedUserId} AND u.activated AND NOT u.blocked
              AND NOT u.canmod AND NOT u.candel AND NOT u.corrector
              AND (u.frozen_until IS NULL OR u.frozen_until <= CURRENT_TIMESTAMP)
              AND u.passwd <> '' AND $also
            ORDER BY u.id
            LIMIT 1""".map(rs => rs.string("nick")).single.apply().getOrElse(throw new AssertionError(missing))

  /** Обычный пользователь без топиков и черновиков: годится автором топиков, которые создаёт тест, и входом в него, а
    * список его сообщений (`/people/<nick>/`) начинается с чистого листа.
    */
  lazy val PlainUserWithoutTopics: String =
    plainUser(
      also = sqls"NOT EXISTS (SELECT 1 FROM topics t WHERE t.userid = u.id)",
      missing = "в тестовой базе нет обычного пользователя без топиков")

  /** Обычный пользователь без избранного: избранных тем (`memories` с `watch = false`) у него нет, тест добавляет
    * столько, сколько ему нужно.
    */
  lazy val PlainUserWithoutFavorites: String =
    plainUser(
      also = sqls"NOT EXISTS (SELECT 1 FROM memories m WHERE m.userid = u.id AND NOT m.watch)",
      missing = "в тестовой базе нет обычного пользователя без избранного"
    )

  /** Тег с наименьшим числом тем: лента тега `offset=60` заведомо за её концом. */
  lazy val RareTag: String =
    run:
      sql"""SELECT value FROM tags_values WHERE counter > 0 ORDER BY counter, id LIMIT 1"""
        .map(rs => rs.string("value"))
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет тегов"))

  /** Группа раздела «Форум» без расширенного описания (groups.longinfo): на её странице нет блока `.infoblock-small`.
    */
  lazy val ForumGroupWithoutLongInfo: String =
    run:
      sql"""SELECT urlname FROM groups
            WHERE section = ${Section.Forum} AND (longinfo IS NULL OR longinfo = '')
            ORDER BY id
            LIMIT 1"""
        .map(rs => rs.string("urlname"))
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет группы форума без расширенного описания"))

  /** Группа раздела «Форум» без описаний вообще (ни info, ни longinfo): на её странице нет блока `.infoblock`.
    */
  lazy val ForumGroupWithoutInfo: String =
    run:
      sql"""SELECT urlname FROM groups
            WHERE section = ${Section.Forum}
              AND (info IS NULL OR info = '') AND (longinfo IS NULL OR longinfo = '')
            ORDER BY id
            LIMIT 1"""
        .map(rs => rs.string("urlname"))
        .single
        .apply()
        .getOrElse(throw new AssertionError("в тестовой базе нет группы форума без описаний"))

end DemoDb
