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
package ru.org.linux.comment

import java.sql.{ResultSet, Timestamp}
import java.time.Instant

import scala.beans.{BeanProperty, BooleanBeanProperty}

import org.jspecify.annotations.Nullable

import ru.org.linux.reaction.{ReactionDao, Reactions}

case class Comment(
    @BeanProperty
    id: Int,
    @BeanProperty
    title: String,
    @BeanProperty
    userid: Int,
    @BeanProperty
    replyTo: Int,
    @BeanProperty
    topicId: Int,
    @BooleanBeanProperty
    deleted: Boolean,
    @BeanProperty
    postdate: Timestamp,
    userAgentId: Int,
    @Nullable @BeanProperty
    postIP: String,
    editorId: Int,
    @Nullable
    editDate: Timestamp,
    editCount: Int,
    reactions: Reactions):
  def isIgnored(ignoreList: Set[Int]): Boolean = ignoreList.contains(userid)
end Comment

object Comment:
  def apply(rs: ResultSet): Comment =
    Comment(
      id = rs.getInt("msgid"),
      title = rs.getString("title"),
      topicId = rs.getInt("topic"),
      replyTo = rs.getInt("replyto"),
      deleted = rs.getBoolean("deleted"),
      postdate = rs.getTimestamp("postdate"),
      userid = rs.getInt("userid"),
      userAgentId = rs.getInt("ua_id"),
      postIP = rs.getString("postip"),
      editCount = rs.getInt("edit_count"),
      editorId = rs.getInt("editor_id"),
      editDate = rs.getTimestamp("edit_date"),
      reactions = ReactionDao.parse(rs.getString("reactions"))
    )

  def buildNew(replyto: Option[Int], topic: Int, msgid: Int, userid: Int, postIP: String): Comment =
    Comment(
      id = msgid,
      title = "",
      topicId = topic,
      replyTo = replyto.getOrElse(0),
      editCount = 0,
      editDate = null,
      editorId = 0,
      deleted = false,
      postdate = Timestamp.from(Instant.now()),
      userid = userid,
      userAgentId = 0,
      postIP = postIP,
      reactions = Reactions.empty
    )
end Comment
