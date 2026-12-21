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

package ru.org.linux.auth

import java.time.OffsetDateTime

import org.springframework.stereotype.Repository
import scalikejdbc.*

import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given

@Repository
class IpBlockDao(springDB: SpringDB):
  def getBlockInfo(addr: String): IpBlockInfo = springDB.run(getBlockInfoInternal(addr))

  def blockIP(
      ip: String,
      moderatorId: Int,
      reason: String,
      banUntil: Option[OffsetDateTime],
      allowPosting: Boolean,
      captchaRequired: Boolean): Unit =
    springDB.run:
      sql"""INSERT INTO b_ips (ip, mod_id, date, reason, ban_date, allow_posting, captcha_required)
            VALUES ($ip::inet, $moderatorId, CURRENT_TIMESTAMP, $reason, $banUntil, $allowPosting, $captchaRequired)
            ON CONFLICT (ip) DO UPDATE SET
              mod_id = EXCLUDED.mod_id,
              date = CURRENT_TIMESTAMP,
              reason = EXCLUDED.reason,
              ban_date = EXCLUDED.ban_date,
              allow_posting = EXCLUDED.allow_posting,
              captcha_required = EXCLUDED.captcha_required""".update.apply()

  /** Автоматическая блокировка списка IP (TOR exit nodes) одним батчем в одной транзакции. Не перекрывает действующие
    * ручные блокировки (mod_id != 0): ручная запись перезаписывается только если её срок истёк. Автоматические записи
    * обновляются лишь тогда, когда до конца блокировки осталось меньше 7 дней, — чтобы не переписывать все строки при
    * каждом запуске.
    */
  def autoBlockIPs(
      ips: Seq[String],
      reason: String,
      banUntil: OffsetDateTime,
      allowPosting: Boolean,
      captchaRequired: Boolean): Unit =
    if ips.nonEmpty then
      springDB.localTx:
        sql"""INSERT INTO b_ips (ip, mod_id, date, reason, ban_date, allow_posting, captcha_required)
              VALUES ({ip}::inet, 0, CURRENT_TIMESTAMP, {reason}, {banUntil}, {allowPosting}, {captchaRequired})
              ON CONFLICT (ip) DO UPDATE SET
                mod_id = 0,
                date = CURRENT_TIMESTAMP,
                reason = EXCLUDED.reason,
                ban_date = EXCLUDED.ban_date,
                allow_posting = EXCLUDED.allow_posting,
                captcha_required = EXCLUDED.captcha_required
              WHERE (b_ips.mod_id = 0 AND b_ips.ban_date < CURRENT_TIMESTAMP + interval '7 days')
                 OR (b_ips.mod_id != 0 AND b_ips.ban_date < CURRENT_TIMESTAMP)"""
          .batchByName(
            ips.map(ip =>
              Seq(
                "ip" -> ip,
                "reason" -> reason,
                "banUntil" -> banUntil,
                "allowPosting" -> allowPosting,
                "captchaRequired" -> captchaRequired))*)
          .apply[Array]()

  /** Удаление устаревших автоматических блокировок (mod_id = 0), покинувших список TOR exit nodes. */
  def deleteExpiredAutoBlocks: Int =
    springDB.run:
      sql"""DELETE FROM b_ips
          WHERE mod_id = 0 AND ban_date < CURRENT_TIMESTAMP - interval '14 days'""".update.apply()

  def getRecentlyBlocked: Seq[String] = springDB.run(getRecentlyBlockedInternal)

  def getRecentlyUnBlocked: Seq[String] = springDB.run(getRecentlyUnBlockedInternal)

  private def getBlockInfoInternal(addr: String)(using DBSession): IpBlockInfo =
    sql"""SELECT ip, reason, ban_date, date, mod_id, allow_posting, captcha_required
          FROM b_ips WHERE ip = $addr::inet"""
      .map(IpBlockInfo.fromWrappedResultSet)
      .single
      .apply()
      .getOrElse(IpBlockInfo(addr))

  private def getRecentlyBlockedInternal(using DBSession): Seq[String] =
    sql"""SELECT ip FROM b_ips
          WHERE date > CURRENT_TIMESTAMP - interval '3 days'
          AND ban_date > CURRENT_TIMESTAMP AND mod_id != 0
          ORDER BY date""".map(rs => rs.string("ip")).list.apply()

  private def getRecentlyUnBlockedInternal(using DBSession): Seq[String] =
    sql"""SELECT ip FROM b_ips
          WHERE ban_date < CURRENT_TIMESTAMP
          AND ban_date > CURRENT_TIMESTAMP - interval '3 days' AND mod_id != 0
          ORDER BY ban_date""".map(rs => rs.string("ip")).list.apply()

end IpBlockDao
