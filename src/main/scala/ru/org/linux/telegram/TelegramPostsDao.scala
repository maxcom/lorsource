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
package ru.org.linux.telegram

import org.springframework.stereotype.Repository
import scalikejdbc.*

import ru.org.linux.group.Group
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.telegram.TelegramPostsDao.RequiredActiveUsers
import ru.org.linux.topic.{Topic, TopicPermissionService}
import ru.org.linux.warning.WarningService.TopicMaxWarnings

@Repository
class TelegramPostsDao(springDB: SpringDB):
  def storePost(topic: Topic, telegramId: Int): Unit =
    springDB.run:
      sql"insert into telegram_posts (topic_id, telegram_id) values (${topic.id}, $telegramId)".update.apply()

  def hotTopic: Option[Topic] =
    springDB.run:
      sql"""select topics.postdate, topics.id as msgid, topics.userid, topics.title,
            topics.groupid as guid, topics.url, topics.linktext, topics.ua_id,
            urlname, section, topics.sticky, topics.postip,
            COALESCE(commitdate, topics.postdate)<(CURRENT_TIMESTAMP-sections.expire) as expired, topics.deleted, lastmod, commitby,
            commitdate, topics.stat1, postscore, topics.moderate, notop,
            topics.resolved, minor, draft, allow_anonymous, topics.reactions,
            COALESCE(commitdate, topics.postdate) + sections.expire as expire_date,
            open_warnings, topics.score_loss
            from topics join groups ON (groups.id=topics.groupid) join sections on (sections.id=groups.section)
            where topics.id in (
              select topic from comments join users on comments.userid=users.id join topics on (comments.topic=topics.id)
                join groups on (groups.id=topics.groupid) join sections on (sections.id=groups.section)
              where comments.postdate>CURRENT_TIMESTAMP-'5 hour'::interval and score>=100
                and topics.groupid!=${Group.LinuxOrgRu}
                and topics.open_warnings <= $TopicMaxWarnings
                and (topics.moderate OR NOT sections.moderate)
                and topics.id not in (select topic_id from telegram_posts) and not topics.deleted AND not comments.deleted
                and not notop and not draft and topics.postscore is distinct from ${TopicPermissionService
          .POSTSCORE_HIDE_COMMENTS}
              group by topic
              having count (distinct comments.userid)>=$RequiredActiveUsers
              order by count(distinct comments.userid) desc
              limit 1)""".map(rs => Topic.fromResultSet(rs.underlying)).single.apply()

  def topicToDelete: Option[Int] =
    springDB.run:
      sql"""select telegram_id from telegram_posts join topics on topic_id = topics.id where
            telegram_posts.postdate>CURRENT_TIMESTAMP-'47 hours'::interval and
            (topics.deleted or topics.notop or topics.open_warnings > $TopicMaxWarnings or
            topics.postscore is not distinct from ${TopicPermissionService.POSTSCORE_HIDE_COMMENTS})
            limit 1""".map(rs => rs.int("telegram_id")).single.apply()

  def storeDeletion(post: Int): Int =
    springDB.run:
      sql"delete from telegram_posts where telegram_id=$post".update.apply()
end TelegramPostsDao

object TelegramPostsDao:
  val RequiredActiveUsers = 15
