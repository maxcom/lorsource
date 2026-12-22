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

import java.sql.Timestamp
import java.time.Instant

import scala.annotation.tailrec

import com.typesafe.scalalogging.StrictLogging
import jakarta.mail.internet.{AddressException, InternetAddress}
import org.jspecify.annotations.Nullable
import org.springframework.stereotype.Repository
import scalikejdbc.*

import ru.org.linux.markup.MarkupType
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.section.SectionController.NonTech
import ru.org.linux.util.{StringUtil, URLUtil}

@Repository
object UserDao:
  /** Размер порции при удалении пользователей в [[deleteUsers]] — одна транзакция на порцию. */
  val DeleteBatchSize = 500

  val SpecialUserIds: Seq[Int] = Seq(UserService.AnonymousUserId, UserService.DeletedUserId)

  /** Критерий заблокированного автора для кандидатов окончательного удаления: заблокирован более 3 лет назад; при
    * отсутствии даты блокировки — дата последнего посещения, затем дата регистрации. Автор без всех трёх дат считается
    * старым. Общий для TopicDao и CommentDao.
    *
    * Критерии описаны в doc/data-retention.md
    *
    * Предполагает, что запрос соединяет таблицы `users` и `ban_info` под этими именами (`LEFT JOIN ban_info ON
    * ban_info.userid = users.id`; у заблокированного пользователя не более одной строки `ban_info`, при разблокировке
    * строка удаляется).
    */
  val BlockedAuthorCondition: SQLSyntax =
    sqls"""(
    users.blocked
    AND users.id NOT IN (${SpecialUserIds})
    AND (
      COALESCE(ban_info.bandate, users.lastlogin, users.regdate) < CURRENT_TIMESTAMP - interval '3 years'
      OR (ban_info.bandate IS NULL AND users.lastlogin IS NULL AND users.regdate IS NULL)
    )
  )"""

  /** Критерий неактивного автора: не посещал сайт более 10 лет (lastlogin, при отсутствии — regdate). Автор без обеих
    * дат считается старым. Для удалённых сообщений неактивных авторов действует общее 10-летнее правило; данный
    * критерий используется только в [[AuthorInactivityCondition]] (черновики).
    *
    * Критерии описаны в doc/data-retention.md
    */
  val InactiveAuthorCondition: SQLSyntax =
    sqls"""(
    users.id NOT IN (${SpecialUserIds})
    AND (
      COALESCE(users.lastlogin, users.regdate) < CURRENT_TIMESTAMP - interval '10 years'
      OR (users.lastlogin IS NULL AND users.regdate IS NULL)
    )
  )"""

  /** Критерий неактивности автора: заблокирован ([[BlockedAuthorCondition]]) или давно не активен
    * ([[InactiveAuthorCondition]]). Используется там, где давность удаления сообщения не проверяется (черновики).
    */
  val AuthorInactivityCondition: SQLSyntax = sqls"(${BlockedAuthorCondition} OR ${InactiveAuthorCondition})"

  /** Критерий «нового заблокированного пользователя» для кандидатов окончательного удаления (общий для TopicDao и
    * CommentDao). Детали описаны в doc/data-retention.md
    *
    * Предполагает, что запрос соединяет таблицы `users` и `ban_info` под этими именами (`LEFT JOIN ban_info ON
    * ban_info.userid = users.id`; у заблокированного пользователя не более одной строки `ban_info`).
    */
  val LowScoreBlockedAuthorCondition: SQLSyntax =
    sqls"""(
    users.blocked
    AND users.max_score < 50
    AND users.id NOT IN (${SpecialUserIds})
    AND (
      COALESCE(ban_info.bandate, users.lastlogin, users.regdate) < CURRENT_TIMESTAMP - interval '6 months'
      OR (ban_info.bandate IS NULL AND users.lastlogin IS NULL AND users.regdate IS NULL)
    )
  )"""
end UserDao

@Repository
class UserDao(springDB: SpringDB) extends StrictLogging:

  @throws(classOf[UserNotFoundException])
  def findUserId(nick: String): Int =
    if nick == null then
      throw new NullPointerException()

    if !StringUtil.checkLoginName(nick) then
      throw UserNotFoundException("<invalid name>")

    val list = springDB.run(sql"SELECT id FROM users WHERE nick=${nick}".map(rs => rs.int("id")).list.apply())

    if list.isEmpty then
      throw UserNotFoundException(nick)

    if list.size > 1 then
      throw new RuntimeException("list.size()>1 ???")

    list.head

  @throws(classOf[UserNotFoundException])
  def getUser(id: Int): User =
    springDB.run(
      sql"SELECT id,nick,score,max_score,candel,canmod,corrector,passwd,blocked,activated,photo,email,name,unread_events,frozen_until FROM users WHERE id=${id}"
        .map(rs => User.fromResultSet(rs.underlying))
        .single
        .apply()
        .getOrElse(throw UserNotFoundException(id)))

  def getUserInfo(user: User): UserInfo =
    springDB.run(
      sql"SELECT url, town, lastlogin, regdate, freezing_reason, frozen_by, userinfo, userinfo_markup FROM users WHERE id=${user
          .id}".map(rs => UserInfo(rs.underlying)).single.apply().orNull)

  @Nullable
  def getBanInfoClass(user: User): BanInfo =
    springDB.run(
      sql"SELECT * FROM ban_info WHERE userid=${user.id}"
        .map(rs => BanInfo(rs.timestamp("bandate"), rs.string("reason"), rs.int("ban_by")))
        .single
        .apply()
        .orNull)

  def getExactCommentCount(user: User): Int =
    springDB.run(
      sql"SELECT count(*) as c FROM comments WHERE userid=${user.id} AND NOT deleted"
        .map(rs => rs.int("c"))
        .single
        .apply()
        .getOrElse(0))

  def getFirstAndLastCommentDate(user: User): (Timestamp, Timestamp) =
    springDB.run(
      sql"SELECT min(postdate) as first, max(postdate) as last FROM comments WHERE comments.userid=${user.id}"
        .map(rs => (rs.timestamp("first"), rs.timestamp("last")))
        .single
        .apply()
        .get)

  def getNewUserIds: Seq[Int] =
    springDB.run(sql"""SELECT id FROM users
            WHERE regdate IS NOT NULL
            AND regdate > CURRENT_TIMESTAMP - interval '3 days'
            ORDER BY regdate""".map(rs => rs.int("id")).list.apply())

  def getNewUsersByIP(
      @Nullable
      ip: String,
      @Nullable
      userAgent: Integer): Seq[(Int, Timestamp, Timestamp)] =
    if ip != null || userAgent != null then
      val ipFragment: SQLSyntax = Option(ip)
        .map(v => sqls"AND (info->'ip')::inet <<= ${v}::inet")
        .getOrElse(SQLSyntax.empty)
      val uaFragment: SQLSyntax = Option(userAgent)
        .map(v => sqls"AND (info->'user_agent')=${v}::text")
        .getOrElse(SQLSyntax.empty)

      springDB.run(
        sql"""SELECT users.id, lastlogin, regdate FROM users JOIN user_log ON users.id = user_log.userid
              WHERE regdate IS NOT NULL
              AND regdate > CURRENT_TIMESTAMP - interval '3 days'
              AND action='register'
              $ipFragment $uaFragment
              ORDER BY regdate DESC"""
          .map(rs => (rs.int("id"), rs.timestamp("regdate"), rs.timestamp("lastlogin")))
          .list
          .apply())
    else
      springDB.run(
        sql"""SELECT users.id, lastlogin, regdate FROM users
              WHERE regdate IS NOT NULL
              AND regdate > CURRENT_TIMESTAMP - interval '3 days'
              ORDER BY regdate DESC"""
          .map(rs => (rs.int("id"), rs.timestamp("regdate"), rs.timestamp("lastlogin")))
          .list
          .apply())

  def getFrozenUserIds: Seq[(Int, Option[Instant])] =
    springDB.run(
      sql"SELECT id, lastlogin FROM users WHERE frozen_until > CURRENT_TIMESTAMP AND NOT blocked ORDER BY frozen_until"
        .map(rs => (rs.int("id"), rs.timestampOpt("lastlogin").map(_.toInstant)))
        .list
        .apply())

  def getUnFrozenUserIds: Seq[(Int, Option[Instant])] =
    springDB.run(
      sql"""SELECT id, lastlogin FROM users
            WHERE frozen_until < CURRENT_TIMESTAMP AND frozen_until > CURRENT_TIMESTAMP - '3 days'::interval AND NOT blocked
            ORDER BY frozen_until"""
        .map(rs => (rs.int("id"), rs.timestampOpt("lastlogin").map(_.toInstant)))
        .list
        .apply())

  def removeTown(user: User)(using Transaction): Unit =
    sql"UPDATE users SET town=null WHERE id=${user.id}".update.apply()

  def removeUrl(user: User)(using Transaction): Unit = sql"UPDATE users SET url=null WHERE id=${user.id}".update.apply()

  def resetUserpic(user: User)(using Transaction): Boolean =
    sql"UPDATE users SET photo=null WHERE id=${user.id} AND photo IS NOT NULL".update.apply() > 0

  def setPhoto(user: User, photo: String)(using Transaction): Unit =
    sql"UPDATE users SET photo=${photo} WHERE id=${user.id}".update.apply()

  /** Все активные имена файлов аватарок. Используется для того, чтобы не удалять файлы, которые сейчас привязаны к
    * пользователям.
    */
  def getAllActivePhotos: Set[String] =
    springDB.run {
      sql"SELECT photo FROM users WHERE photo IS NOT NULL".map(rs => rs.string("photo")).list.apply().toSet
    }

  def updateUserInfo(userid: Int, text: String, markup: MarkupType)(using Transaction): Boolean =
    sql"UPDATE users SET userinfo=${text}, userinfo_markup=${markup
        .id} WHERE id=${userid} AND (userinfo IS DISTINCT FROM ${text} OR userinfo_markup IS DISTINCT FROM ${markup
        .id})".update.apply() > 0

  def resetUserInfo(userid: Int)(using Transaction): Boolean =
    sql"UPDATE users SET userinfo=null WHERE id=${userid} AND userinfo IS NOT NULL".update.apply() > 0

  def changeScore(id: Int, delta: Int)(using Transaction): Unit =
    val updated = sql"UPDATE users SET score=score+${delta} WHERE id=${id}".update.apply()
    if updated == 0 then
      throw new IllegalArgumentException(UserNotFoundException(id))

  def setCorrector(user: User)(using Transaction): Unit =
    if !user.corrector then
      sql"UPDATE users SET corrector='t' WHERE id=${user.id}".update.apply()

  def unsetCorrector(user: User)(using Transaction): Unit =
    if user.corrector then
      sql"UPDATE users SET corrector='f' WHERE id=${user.id}".update.apply()

  def setPassword(user: User, encodedPassword: String)(using Transaction): Unit =
    sql"UPDATE users SET passwd=${encodedPassword}, lostpwd = 'epoch' WHERE id=${user.id}".update.apply()

  def updatePasswordHash(user: User, encodedPassword: String)(using Transaction): Unit =
    sql"UPDATE users SET passwd=${encodedPassword} WHERE id=${user.id}".update.apply()

  def updateResetDate(user: User, now: Instant)(using Transaction): Unit =
    sql"UPDATE users SET lostpwd=${now} WHERE id=${user.id}".update.apply()

  def getResetDate(user: User): Instant =
    springDB.run(
      sql"SELECT lostpwd FROM users WHERE id=${user.id}"
        .map(rs => rs.timestamp("lostpwd"))
        .single
        .apply()
        .get
        .toInstant)

  def block(user: User, moderator: User, reason: String)(using Transaction): Unit =
    require(!UserDao.SpecialUserIds.contains(user.id), "служебный аккаунт нельзя заблокировать")

    sql"UPDATE users SET blocked='t' WHERE id=${user.id}".update.apply()
    sql"INSERT INTO ban_info (userid, reason, ban_by) VALUES (${user.id}, ${reason}, ${moderator.id})".update.apply()

  def freezeUser(user: User, moderator: User, reason: String, until: Timestamp)(using Transaction): Unit =
    sql"UPDATE users SET frozen_until=${until}, frozen_by=${moderator.id}, freezing_reason=${reason} WHERE id=${user
        .id}".update.apply()

  def score50(user: User)(using Transaction): Boolean =
    sql"UPDATE users SET score=GREATEST(score, 50), max_score=GREATEST(max_score, 50) WHERE id=${user.id} AND score<50"
      .update
      .apply() > 0

  def unblock(user: User)(using Transaction): Unit =
    sql"UPDATE users SET blocked='f' WHERE id=${user.id}".update.apply()
    sql"DELETE FROM ban_info WHERE userid=${user.id}".update.apply()

  def getModerators: Seq[(Int, Option[Instant])] =
    springDB.run(
      sql"SELECT id, lastlogin FROM users WHERE canmod ORDER BY id"
        .map(rs => (rs.int("id"), rs.timestampOpt("lastlogin").map(_.toInstant)))
        .list
        .apply())

  def getCorrectors: Seq[(Int, Option[Instant])] =
    springDB.run(
      sql"SELECT id, lastlogin FROM users WHERE corrector ORDER BY id"
        .map(rs => (rs.int("id"), rs.timestampOpt("lastlogin").map(_.toInstant)))
        .list
        .apply())

  def getByEmail(email: String, searchBlocked: Boolean): Int =
    try
      val parsedAddress = new InternetAddress(email.toLowerCase, true)
      val address = parsedAddress.getAddress.toLowerCase

      if searchBlocked then
        springDB.run(
          sql"SELECT id FROM users WHERE normalize_email(email)=normalize_email(${address}) ORDER BY blocked ASC, id DESC LIMIT 1"
            .map(rs => rs.int("id"))
            .single
            .apply()
            .getOrElse(0))
      else
        springDB.run(
          sql"SELECT id FROM users WHERE normalize_email(email)=normalize_email(${address}) AND NOT blocked ORDER BY id DESC LIMIT 1"
            .map(rs => rs.int("id"))
            .single
            .apply()
            .getOrElse(0))
    catch
      case _: AddressException =>
        0

  def getAllByEmail(email: String): Seq[Int] =
    if email == null || email.isEmpty then
      Seq.empty
    else
      springDB.run(
        sql"SELECT id FROM users WHERE normalize_email(email)=normalize_email(${email.toLowerCase}) ORDER BY id DESC"
          .map(rs => rs.int("id"))
          .list
          .apply())

  def activateUser(user: User)(using Transaction): Unit =
    sql"UPDATE users SET activated='t' WHERE id=${user.id}".update.apply()

  def updateName(user: User, name: String)(using Transaction): Boolean =
    sql"UPDATE users SET name=${name} WHERE id=${user.id} AND name IS DISTINCT FROM ${name}".update.apply() > 0

  def updateUrl(user: User, url: String)(using Transaction): Boolean =
    sql"UPDATE users SET url=${url} WHERE id=${user.id} AND url IS DISTINCT FROM ${url}".update.apply() > 0

  def updateTown(user: User, town: String)(using Transaction): Boolean =
    sql"UPDATE users SET town=${town} WHERE id=${user.id} AND town IS DISTINCT FROM ${town}".update.apply() > 0

  def setNewEmail(user: User, newEmail: String)(using Transaction): Unit =
    sql"UPDATE users SET new_email=${newEmail} WHERE id=${user.id}".update.apply()

  def createUser(name: String, nick: String, encodedPassword: String, url: String, mail: InternetAddress, town: String)(
      using Transaction): (Int, Timestamp) =
    val fixedUrl = Option(url).map(URLUtil.fixURL).orNull

    sql"""INSERT INTO users
          (id, name, nick, passwd, url, email, town, score, max_score, regdate, userinfo_markup)
          VALUES (nextval('s_uid'), ${name}, ${nick}, ${encodedPassword}, ${fixedUrl}, ${mail
        .getAddress}, ${town}, 45, 45, current_timestamp, ${Profile.DEFAULT.formatMode.id})
          RETURNING id, regdate""".map(rs => (rs.int("id"), rs.timestamp("regdate"))).single.apply().get

  def isUserExists(nick: String): Boolean =
    springDB.run(
      sql"SELECT count(*) as c FROM users WHERE nick=${nick}".map(rs => rs.int("c")).single.apply().getOrElse(0) > 0)

  def hasSimilarUsers(nick: String): Boolean =
    springDB.run(
      sql"""SELECT count(*) FROM users
            WHERE score>=200 AND lastlogin>CURRENT_TIMESTAMP-'3 years'::interval
            AND levenshtein_less_equal(lower(nick), ${nick.toLowerCase}, 1)<=1"""
        .map(rs => rs.int("count"))
        .single
        .apply()
        .getOrElse(0) > 0)

  @Nullable
  def getNewEmail(user: User): String =
    springDB.run(
      sql"SELECT new_email FROM users WHERE id=${user.id}".map(rs => rs.string("new_email")).single.apply().orNull)

  def acceptNewEmail(user: User, newEmail: String)(using Transaction): Unit =
    sql"UPDATE users SET email=${newEmail}, new_email=null WHERE id=${user.id}".update.apply()

  def updateLastlogin(user: User, force: Boolean, ip: String): Boolean =
    if force then
      springDB.run(
        sql"UPDATE users SET lastlogin=CURRENT_TIMESTAMP, lastip=${ip}::inet WHERE id=${user.id}".update.apply())
      true
    else
      springDB.run(
        sql"""UPDATE users SET lastlogin=CURRENT_TIMESTAMP, lastip=${ip}::inet WHERE id=${user
            .id} AND CURRENT_TIMESTAMP-lastlogin > '1 hour'::interval""".update.apply()) > 0

  /** Совпадает ли адрес с сетью последнего входа: /24 для IPv4, /64 для IPv6.
    *
    * Вызывать до updateLastlogin — сравнивается с предыдущим сохранённым lastip. Возвращает false, если предыдущий
    * адрес неизвестен (lastip IS NULL), адресы из разных семейств или пользователь не найден.
    */
  def sameNetworkAsLastLogin(user: User, ip: String): Boolean =
    springDB.run(
      sql"""SELECT network(set_masklen(lastip, case family(lastip) when 6 then 64 else 24 end))
                   = network(set_masklen(${ip}::inet, case family(${ip}::inet) when 6 then 64 else 24 end)) AS same
            FROM users WHERE id=${user.id}"""
        .map(rs => rs.booleanOpt("same").getOrElse(false))
        .single
        .apply()
        .getOrElse(false))

  def unloginAllSessions(user: User): Unit =
    springDB.run(sql"UPDATE users SET token_generation=token_generation+1 WHERE id=${user.id}".update.apply())

  def getTokenGeneration(nick: String): Int =
    springDB.run(
      sql"SELECT token_generation FROM users WHERE nick=${nick}"
        .map(rs => rs.int("token_generation"))
        .single
        .apply()
        .get)

  def countUnactivated(ip: String): Int =
    springDB.run(sql"""SELECT count(*) FROM users JOIN user_log ON users.id = user_log.userid
            WHERE NOT activated AND NOT blocked AND regdate>CURRENT_TIMESTAMP-'1 day'::interval
            AND action='register' AND info->'ip'=${ip}""".map(rs => rs.int("count")).single.apply().getOrElse(0))

  def getUsersWithAgent(ip: Option[String], userAgent: Option[Int], limit: Int): Seq[UserAndAgent] =
    val ipFragment: SQLSyntax = ip.map(v => sqls"AND c.postip <<= ${v}::inet").getOrElse(SQLSyntax.empty)
    val uaFragment: SQLSyntax = userAgent.map(v => sqls"AND c.ua_id=${v}").getOrElse(SQLSyntax.empty)

    springDB.run(sql"""SELECT MAX(c.postdate) AS lastdate, u.nick, c.ua_id, ua.name AS user_agent, blocked
            FROM (SELECT ua_id, userid, postdate, postip FROM comments UNION ALL SELECT ua_id, userid, postdate, postip FROM topics) c
            LEFT JOIN user_agents ua ON c.ua_id = ua.id
            JOIN users u ON c.userid = u.id
            WHERE c.postdate>CURRENT_TIMESTAMP - '1 year'::interval
            $ipFragment $uaFragment
            GROUP BY u.nick, blocked, c.ua_id, ua.name
            ORDER BY MAX(c.postdate) DESC, u.nick, ua.name
            LIMIT ${limit}""".map(toUserAndAgent).list.apply())

  private val toUserAndAgent =
    (rs: WrappedResultSet) =>
      UserAndAgent(rs.timestamp("lastdate"), rs.string("nick"), rs.string("user_agent"), rs.boolean("blocked"))

  def updateScore()(using Transaction): Unit =
    sql"""update users set score=score+1
            where id in (
              select distinct comments.userid from comments, topics
              where comments.postdate>CURRENT_TIMESTAMP-'2 days'::interval
              and topics.id=comments.topic and
              not topics.groupid in (${NonTech}) and
              not comments.deleted and not topics.deleted and not topics.notop
            )""".update.apply()
    updateMaxScore()

  def updateMaxScore()(using Transaction): Unit =
    sql"update users set max_score=score where score>max_score".update.apply()

  def blockLowScoreUsers(): Seq[Int] =
    springDB.run(
      sql"""update users set blocked='t' where id in (select id from users
            where score<-50 and id not in (${UserDao.SpecialUserIds}) and max_score<150 and not blocked) returning id"""
        .map(rs => rs.int("id"))
        .list
        .apply())

  /** Удаляет неотактивированные аккаунты вместе с их персональными данными (через [[deleteUsersBatchTx]]):
    *   - незаблокированные, зарегистрированные более 12 часов назад;
    *   - заблокированные, зарегистрированные более 30 дней назад.
    *
    * Удаление выполняется порциями по [[UserDao.DeleteBatchSize]], каждая порция — отдельная транзакция. Кандидаты
    * порции выбираются повторно (`FOR UPDATE`) внутри транзакции удаления: условие `NOT activated` проверяется атомарно
    * в момент удаления, поэтому параллельно активированный аккаунт не удаляется.
    *
    * Возвращает число удалённых пользователей: (незаблокированные, заблокированные).
    */
  def deleteInactivatedAccounts(): (Int, Int) =
    (deleteStaleUnactivated(blocked = false), deleteStaleUnactivated(blocked = true))

  /** Удаляет неотактивированные аккаунты порциями, пока остаются кандидаты. */
  private def deleteStaleUnactivated(blocked: Boolean): Int =
    @tailrec
    def loop(acc: Int): Int =
      val deleted = deleteStaleUnactivatedBatch(blocked)
      if deleted > 0 then
        loop(acc + deleted)
      else
        acc

    loop(0)

  /** Одна порция: повторный выбор кандидатов (атомарная проверка `NOT activated`) и удаление в одной транзакции. */
  private def deleteStaleUnactivatedBatch(blocked: Boolean): Int =
    springDB.localTx {
      val condition =
        if blocked then
          sqls"blocked AND regdate < CURRENT_TIMESTAMP - interval '30 days'"
        else
          sqls"NOT blocked AND regdate < CURRENT_TIMESTAMP - interval '12 hours'"

      val ids =
        sql"""SELECT id FROM users WHERE NOT activated AND $condition
              LIMIT ${UserDao.DeleteBatchSize} FOR UPDATE""".map(rs => rs.int("id")).list.apply()

      if ids.nonEmpty then
        deleteUsersBatchTx(ids)
      else
        0
    }

  /** Заблокированные пользователи без активности, подлежащие удалению.
    *
    * Критерии описаны в doc/data-retention.md
    */
  def getDeletableBlockedUserIds: Seq[Int] =
    springDB.run(
      sql"""SELECT u.id FROM users u
            LEFT JOIN ban_info b ON b.userid = u.id
            WHERE u.blocked
            AND u.id NOT IN (${UserDao.SpecialUserIds})
            AND NOT EXISTS (SELECT 1 FROM topics WHERE userid = u.id)
            AND NOT EXISTS (SELECT 1 FROM topics WHERE commitby = u.id)
            AND NOT EXISTS (SELECT 1 FROM comments WHERE userid = u.id)
            AND NOT EXISTS (SELECT 1 FROM comments WHERE editor_id = u.id)
            AND NOT EXISTS (SELECT 1 FROM reactions_log WHERE origin_user = u.id)
            AND NOT EXISTS (SELECT 1 FROM vote_users WHERE userid = u.id)
            AND NOT EXISTS (SELECT 1 FROM user_invites WHERE owner = u.id OR invited_user = u.id)
            AND NOT EXISTS (SELECT 1 FROM message_warnings WHERE author = u.id OR closed_by = u.id)
            AND NOT EXISTS (SELECT 1 FROM del_info WHERE delby = u.id)
            AND NOT EXISTS (SELECT 1 FROM edit_info WHERE editor = u.id)
            AND NOT EXISTS (SELECT 1 FROM users fu WHERE fu.frozen_by = u.id)
            AND NOT EXISTS (SELECT 1 FROM ban_info bb WHERE bb.ban_by = u.id)
            AND (COALESCE(b.bandate, u.lastlogin, u.regdate) < CURRENT_TIMESTAMP - interval '3 years'
                 OR (b.bandate IS NULL AND u.lastlogin IS NULL AND u.regdate IS NULL))"""
        .map(rs => rs.int("id"))
        .list
        .apply())

  /** Незаблокированные пользователи без активности, не заходившие на сайт более 10 лет, подлежащие удалению.
    *
    * Критерии описаны в doc/data-retention.md
    */
  def getDeletableInactiveUserIds: Seq[Int] =
    springDB.run(sql"""SELECT u.id FROM users u
            WHERE NOT u.blocked
            AND u.id NOT IN (${UserDao.SpecialUserIds})
            AND NOT EXISTS (SELECT 1 FROM topics WHERE userid = u.id)
            AND NOT EXISTS (SELECT 1 FROM topics WHERE commitby = u.id)
            AND NOT EXISTS (SELECT 1 FROM comments WHERE userid = u.id)
            AND NOT EXISTS (SELECT 1 FROM comments WHERE editor_id = u.id)
            AND NOT EXISTS (SELECT 1 FROM reactions_log WHERE origin_user = u.id)
            AND NOT EXISTS (SELECT 1 FROM vote_users WHERE userid = u.id)
            AND NOT EXISTS (SELECT 1 FROM user_invites WHERE owner = u.id OR invited_user = u.id)
            AND NOT EXISTS (SELECT 1 FROM message_warnings WHERE author = u.id OR closed_by = u.id)
            AND NOT EXISTS (SELECT 1 FROM del_info WHERE delby = u.id)
            AND NOT EXISTS (SELECT 1 FROM edit_info WHERE editor = u.id)
            AND NOT EXISTS (SELECT 1 FROM users fu WHERE fu.frozen_by = u.id)
            AND NOT EXISTS (SELECT 1 FROM ban_info bb WHERE bb.ban_by = u.id)
            AND (COALESCE(u.lastlogin, u.regdate) < CURRENT_TIMESTAMP - interval '10 years'
                 OR (u.lastlogin IS NULL AND u.regdate IS NULL))""".map(rs => rs.int("id")).list.apply())

  /** Удаляет пользователей вместе с их личными данными. Все ссылки, оставшиеся от активности пользователя (топики,
    * комментарии, реакции, голоса, инвайты, предупреждения, правки), уже отсечены в [[getDeletableBlockedUserIds]] и
    * [[getDeletableInactiveUserIds]], поэтому здесь удаляются только персональные записи пользователя. Записи
    * `user_log` удаляются автоматически (FK с ON DELETE CASCADE).
    *
    * Удаление выполняется порциями по [[UserDao.DeleteBatchSize]], каждая порция — в отдельной транзакции.
    */
  def deleteUsers(ids: Seq[Int]): Int = ids.grouped(UserDao.DeleteBatchSize).map(deleteUsersBatch).sum

  private def deleteUsersBatch(ids: Seq[Int]): Int = springDB.localTx(deleteUsersBatchTx(ids))

  private def deleteUsersBatchTx(ids: Seq[Int])(using Transaction): Int =
    sql"DELETE FROM ban_info WHERE userid IN ($ids)".update.apply()
    sql"DELETE FROM user_events WHERE userid IN ($ids) OR origin_user IN ($ids)".update.apply()
    sql"DELETE FROM topic_users_notified WHERE userid IN ($ids)".update.apply()
    sql"DELETE FROM memories WHERE userid IN ($ids)".update.apply()
    sql"DELETE FROM ignore_list WHERE userid IN ($ids) OR ignored IN ($ids)".update.apply()
    sql"DELETE FROM user_remarks WHERE user_id IN ($ids) OR ref_user_id IN ($ids)".update.apply()
    sql"DELETE FROM user_tags WHERE user_id IN ($ids)".update.apply()
    sql"DELETE FROM user_settings WHERE id IN ($ids)".update.apply()
    sql"DELETE FROM reactions_log WHERE origin_user IN ($ids)".update.apply()
    sql"DELETE FROM users WHERE id IN ($ids)".update.apply()
end UserDao
