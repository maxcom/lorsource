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

import java.time.{Instant, ZonedDateTime}
import java.util.{Calendar, Date}

import org.springframework.stereotype.Service

import ru.org.linux.auth.{AnySession, AuthorizedSession}
import ru.org.linux.group.Group
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.tag.TagService
import ru.org.linux.topic.TopicListRequest.{CommitMode, DateLimit}
import ru.org.linux.user.User

@Service
object TopicListService:
  /** Глубина листания списков тем: `fixOffset` не пускает дальше, и на странице с таким `offset` ссылки «следующие» нет
    */
  val MaxOffset = 300

  /** Тем на странице там, где размер страницы не зависит от профиля пользователя: списки тем пользователя, раздела и
    * тега вне форума. Те же 20 — шаг ссылок листания в user-topics.jsp и view-news.jsp.
    */
  val TopicsPerPage = 20

  def fixOffset(offset: Int): Int =
    if offset < 0 then
      0
    else if offset > MaxOffset then
      MaxOffset
    else
      offset

@Service
class TopicListService(tagService: TagService, topicListDao: TopicListDao, sectionService: SectionService):
  def getTopicsFeed(
      section: Section,
      group: Option[Group],
      tag: Option[String],
      offset: Int,
      yearMonth: Option[(Int, Int)],
      count: Int,
      noTalks: Boolean,
      tech: Boolean)(using AnySession): Seq[Topic] =
    val commitMode =
      if section.premoderated then
        CommitMode.CommittedOnly
      else
        CommitMode.PostmoderatedOnly

    val base = TopicListRequest(
      notalks = noTalks,
      tech = tech,
      sections = Set(section.id),
      commitMode = commitMode,
      group = group.map(_.id).getOrElse(0),
      tag = tag.map(tagService.getTagId(_)).getOrElse(0)
    )

    val dto =
      if yearMonth.isDefined then
        val calendar = Calendar.getInstance
        calendar.set(yearMonth.get._1, yearMonth.get._2 - 1, 1, 0, 0, 0)
        val fromDate = calendar.getTime
        calendar.add(Calendar.MONTH, 1)
        val toDate = calendar.getTime
        base.copy(dateLimit = DateLimit.Between(fromDate, toDate))
      else
        val withLimit = base.copy(limit = Some(count), offset = Some(TopicListService.fixOffset(offset)).filter(_ > 0))
        if tag.isEmpty && group.isEmpty && !section.premoderated then
          val calendar = Calendar.getInstance
          calendar.setTime(new Date)
          calendar.add(Calendar.MONTH, -6)
          withLimit.copy(dateLimit = DateLimit.FromDate(calendar.getTime))
        else
          withLimit

    topicListDao.getTopics(dto)
  end getTopicsFeed

  /** `limit` строк списка тем пользователя начиная со строки `offset` */
  def getUserTopics(
      user: User,
      section: Option[Section] = None,
      offset: Int,
      favorites: Boolean,
      watches: Boolean,
      limit: Int)(using AnySession): Seq[Topic] =
    val dto = TopicListRequest(
      limit = Some(limit),
      offset = Some(offset),
      commitMode = CommitMode.All,
      userId = user.id,
      userFavs = favorites,
      userWatches = watches,
      sections = section.map(s => Set(s.id)).getOrElse(Set.empty)
    )

    topicListDao.getTopics(dto, skipIgnoreList = true)

  /** `limit` черновиков пользователя начиная со строки `offset` */
  def getDrafts(user: User, offset: Int, limit: Int)(using AuthorizedSession): Seq[Topic] =
    val dto = TopicListRequest(
      limit = Some(limit),
      offset = Some(offset),
      commitMode = CommitMode.All,
      userId = user.id,
      showDraft = true)

    topicListDao.getTopics(dto)

  def getRssTopicsFeed(section: Section, group: Option[Group], fromDate: Instant, noTalks: Boolean, tech: Boolean)(using
      AnySession): Seq[Topic] =
    val commitMode =
      if section.premoderated then
        CommitMode.CommittedOnly
      else
        CommitMode.PostmoderatedOnly

    val dto = TopicListRequest(
      sections = Set(section.id),
      group = group.map(_.id).getOrElse(0),
      dateLimit = DateLimit.FromDate(Date.from(fromDate)),
      notalks = noTalks,
      tech = tech,
      limit = Some(30),
      commitMode = commitMode
    )

    topicListDao.getTopics(dto)

  def getUncommitedTopic(section: Option[Section], fromDate: Instant)(using AnySession): Seq[Topic] =
    val dto = TopicListRequest(
      commitMode = CommitMode.UncommittedOnly,
      sections = section.map(s => Set(s.id)).getOrElse(Set.empty),
      dateLimit = DateLimit.FromDate(Date.from(fromDate)))

    topicListDao.getTopics(dto)

  def getDeletedTopics(sectionId: Int, skipBadReason: Boolean): Seq[DeletedTopic] =
    topicListDao.getDeletedTopics(sectionId, skipBadReason = skipBadReason)

  def getMainPage(count: Int)(using session: AnySession): Seq[Topic] =
    val sections =
      if session.profile.showGalleryOnMain then
        Set(Section.News, Section.Gallery, Section.Polls, Section.Articles)
      else
        Set(Section.News)

    val dto = TopicListRequest(
      limit = Some(count),
      dateLimit = DateLimit.FromDate(Date.from(ZonedDateTime.now.minusMonths(3).toInstant)),
      commitMode = CommitMode.CommittedOnly,
      sections = sections
    )

    topicListDao.getTopics(dto)

  def getTopics(topicListRequest: TopicListRequest)(using AnySession): Seq[Topic] =
    topicListDao.getTopics(topicListRequest)

  def getDeletedUserTopics(user: User, topics: Int): Seq[DeletedTopic] = topicListDao.getDeletedUserTopics(user, topics)

  def hasDeletedUserTopics(user: User): Boolean = topicListDao.hasDeletedUserTopics(user)

  def getUserSections(user: User): Seq[Section] = topicListDao.getUserSections(user).map(sectionService.idToSection)
end TopicListService
