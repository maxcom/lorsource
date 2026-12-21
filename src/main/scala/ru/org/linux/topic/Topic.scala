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

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.sql.{ResultSet, Timestamp}
import java.time.Instant
import java.util.Date

import scala.beans.{BeanProperty, BooleanBeanProperty}

import com.google.common.base.Strings
import org.jspecify.annotations.Nullable

import ru.org.linux.group.Group
import ru.org.linux.reaction.{ReactionDao, Reactions}
import ru.org.linux.section.Section
import ru.org.linux.section.Section.{Articles, News}
import ru.org.linux.topic.TopicPermissionService.POSTSCORE_HIDE_COMMENTS
import ru.org.linux.user.User
import ru.org.linux.util.{StringUtil, URLUtil}

case class Topic(
    @BeanProperty
    id: Int,
    @BeanProperty
    postscore: Int,
    @BooleanBeanProperty
    sticky: Boolean,
    @Nullable @BeanProperty
    linktext: String,
    @Nullable @BeanProperty
    url: String,
    rawTitle: String,
    @BeanProperty
    authorUserId: Int,
    @BeanProperty
    groupId: Int,
    @BooleanBeanProperty
    deleted: Boolean,
    @BooleanBeanProperty
    expired: Boolean,
    @BeanProperty
    commitby: Int,
    @BeanProperty
    postdate: Timestamp,
    @BeanProperty @Nullable
    commitDate: Timestamp,
    @BeanProperty
    groupUrl: String,
    @BeanProperty
    lastModified: Timestamp,
    @BeanProperty
    sectionId: Int,
    @BeanProperty
    commentCount: Int,
    @BooleanBeanProperty
    commited: Boolean,
    @BooleanBeanProperty
    notop: Boolean,
    @BeanProperty
    userAgentId: Int,
    @BeanProperty
    postIP: String,
    @BooleanBeanProperty
    resolved: Boolean,
    @BooleanBeanProperty
    minor: Boolean,
    @BooleanBeanProperty
    draft: Boolean,
    @BooleanBeanProperty
    allowAnonymous: Boolean,
    reactions: Reactions,
    @Nullable
    expireDate: Timestamp,
    @BeanProperty
    openWarnings: Int,
    /** Сумма штрафов (sum(-bonus)) удалённых комментариев топика; поддерживается при удалении/восстановлении */
    @BeanProperty
    scoreLoss: Int = 0):
  def getPageCount(messages: Int): Int = Math.ceil(commentCount / messages.toDouble).toInt

  def title: String = StringUtil.makeTitle(rawTitle)
  def getTitle: String = title

  /** Дата размещения сообщения на сайте
    *
    * @return
    *   postdate для постмодерируемых и commitdate для премодерируемых, прошедших модерацию
    */
  def getEffectiveDate: Instant =
    if commited && commitDate != null then
      commitDate.toInstant
    else
      postdate.toInstant

  def getEffectiveDateJsp: Date = Date.from(getEffectiveDate)

  def getLink: String =
    Section.getSectionLink(sectionId) + URLEncoder.encode(groupUrl, StandardCharsets.UTF_8) + '/' + id

  def getLinkPage(page: Int): String =
    if page == 0 then
      getLink
    else
      Section.getSectionLink(sectionId) + URLEncoder.encode(groupUrl, StandardCharsets.UTF_8) + '/' + id + "/page" +
        page

  def isCommentsHidden: Boolean = postscore == POSTSCORE_HIDE_COMMENTS

  def withId(id: Int): Topic = copy(id = id)
end Topic

object Topic:
  def pageCount(commentCount: Int, messages: Int): Int = Math.ceil(commentCount / messages.toDouble).toInt

  def fromResultSet(rs: ResultSet): Topic =
    val postscore =
      if rs.getObject("postscore") == null then
        TopicPermissionService.POSTSCORE_UNRESTRICTED
      else
        rs.getInt("postscore")

    val sticky = rs.getBoolean("sticky")

    Topic(
      id = rs.getInt("msgid"),
      postscore = postscore,
      sticky = sticky,
      linktext = rs.getString("linktext"),
      url = rs.getString("url"),
      rawTitle = rs.getString("title"),
      authorUserId = rs.getInt("userid"),
      groupId = rs.getInt("guid"),
      deleted = rs.getBoolean("deleted"),
      expired = !sticky && rs.getBoolean("expired"),
      commitby = rs.getInt("commitby"),
      postdate = rs.getTimestamp("postdate"),
      commitDate = rs.getTimestamp("commitdate"),
      groupUrl = rs.getString("urlname"),
      lastModified = rs.getTimestamp("lastmod"),
      sectionId = rs.getInt("section"),
      commentCount = rs.getInt("stat1"),
      commited = rs.getBoolean("moderate"),
      notop = rs.getBoolean("notop"),
      userAgentId = rs.getInt("ua_id"),
      postIP = rs.getString("postip"),
      resolved = rs.getBoolean("resolved"),
      minor = rs.getBoolean("minor"),
      draft = rs.getBoolean("draft"),
      allowAnonymous = rs.getBoolean("allow_anonymous"),
      reactions = ReactionDao.parse(rs.getString("reactions")),
      expireDate =
        if !sticky then
          rs.getTimestamp("expire_date")
        else
          null
      ,
      openWarnings = rs.getInt("open_warnings"),
      scoreLoss = rs.getInt("score_loss")
    )
  end fromResultSet

  def fromAddRequest(form: AddTopicRequest, user: User, postIP: String): Topic =
    val group = form.group

    Topic(
      userAgentId = 0,
      postIP = postIP,
      groupId = form.group.id,
      linktext =
        if form.linktext != null then
          form.linktext
        else
          null
      ,
      url =
        if !Strings.isNullOrEmpty(form.url) then
          URLUtil.fixURL(form.url)
        else
          null
      ,
      rawTitle =
        if form.title != null then
          form.title
        else
          ""
      ,
      sectionId = group.sectionId,
      // Defaults
      id = 0,
      postscore = 0,
      sticky = false,
      deleted = false,
      expired = false,
      commitby = 0,
      postdate = Timestamp.from(Instant.now()),
      commitDate = null,
      groupUrl = group.urlName,
      lastModified = Timestamp.from(Instant.now()),
      commentCount = 0,
      commited = false,
      notop = false,
      authorUserId = user.id,
      resolved = false,
      minor = false,
      draft = form.isDraftMode,
      allowAnonymous = form.allowAnonymous,
      reactions = Reactions.empty,
      expireDate = null,
      openWarnings = 0,
      scoreLoss = 0
    )
  end fromAddRequest

  def fromEditRequest(group: Group, original: Topic, form: EditTopicRequest, publish: Boolean): Topic =
    val sectionId = group.sectionId

    val minor: Boolean =
      if sectionId == News || sectionId == Articles then
        form.minor
      else
        original.minor

    Topic(
      userAgentId = original.userAgentId,
      postIP = original.postIP,
      groupId = original.groupId,
      linktext =
        if form.linktext != null && group.linksAllowed then
          form.linktext
        else
          original.linktext
      ,
      url =
        if form.url != null && group.linksAllowed then
          URLUtil.fixURL(form.url)
        else
          original.url
      ,
      rawTitle =
        if form.title != null then
          form.title
        else
          original.rawTitle
      ,
      resolved = original.resolved,
      sectionId = sectionId,
      id = original.id,
      postscore = original.postscore,
      sticky = original.sticky,
      deleted = original.deleted,
      expired = original.expired,
      commitby = original.commitby,
      postdate = original.postdate,
      commitDate = original.commitDate,
      groupUrl = original.groupUrl,
      lastModified = Timestamp.from(Instant.now()),
      commentCount = original.commentCount,
      commited = original.commited,
      notop = original.notop,
      authorUserId = original.authorUserId,
      draft =
        if publish then
          false
        else
          original.draft
      ,
      minor = minor,
      allowAnonymous = original.allowAnonymous,
      reactions = original.reactions,
      expireDate = original.expireDate,
      openWarnings = original.openWarnings,
      scoreLoss = original.scoreLoss
    )
  end fromEditRequest
end Topic
