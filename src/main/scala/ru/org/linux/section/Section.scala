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

package ru.org.linux.section

import scala.beans.{BeanProperty, BooleanBeanProperty}

import org.apache.commons.lang3.StringUtils
import scalikejdbc.WrappedResultSet

import ru.org.linux.topic.TopicPermissionService

case class Section(
    @BeanProperty
    name: String,
    @BooleanBeanProperty
    imagepost: Boolean,
    @BooleanBeanProperty
    premoderated: Boolean,
    @BeanProperty
    id: Int,
    @BooleanBeanProperty
    votepoll: Boolean,
    @BeanProperty
    scrollMode: SectionScrollModeEnum,
    @BeanProperty
    topicsRestriction: Int,
    @BooleanBeanProperty
    imageAllowed: Boolean):
  import Section.*

  def getTitle: String = name

  def isPollPostAllowed: Boolean = votepoll

  def getUrlName: String = Section.getUrlName(id)

  def getArchiveLink(year: Int, month: Int): String = s"$getArchiveLink$year/$month"

  def getArchiveLink: String =
    if id == Forum then
      null
    else
      s"${Section.getSectionLink(id)}archive/"

  def getNewsViewerLink: String =
    if id == Forum then
      "/forum/lenta/"
    else
      Section.getSectionLink(id)

  def getSectionLink: String = Section.getSectionLink(id)

  def uncommitedName: String =
    id match
      case Section.Gallery =>
        "Неподтверждённые галереи"
      case _ =>
        "Неподтверждённые " + name.toLowerCase

  def uncommitedNameShort: String =
    id match
      case Section.Gallery =>
        "неподтв. галереи"
      case _ =>
        "неподтв. " + name.toLowerCase

  def uncommitedNameShortCap: String = StringUtils.capitalize(uncommitedNameShort)
end Section

object Section:
  final val Forum = 2
  final val Gallery = 3
  final val News = 1
  final val Polls = 5
  final val Articles = 6

  private val sections: Map[Int, String] =
    Map(News -> "news", Forum -> "forum", Gallery -> "gallery", Polls -> "polls", Articles -> "articles")

  def getCommentPostscore(id: Int): Int =
    id match
      case Forum | News =>
        TopicPermissionService.POSTSCORE_UNRESTRICTED
      case Articles | Gallery | Polls =>
        TopicPermissionService.POSTSCORE_REGISTERED_ONLY
      case _ =>
        50

  def fromWrappedResultSet(rs: WrappedResultSet): Section =
    new Section(
      rs.string("name"),
      rs.boolean("imagepost"),
      rs.boolean("moderate"),
      rs.int("id"),
      rs.boolean("vote"),
      SectionScrollModeEnum.valueOf(rs.string("scroll_mode")),
      rs.intOpt("restrict_topics").getOrElse(TopicPermissionService.POSTSCORE_UNRESTRICTED),
      rs.boolean("imageallowed")
    )

  def getSectionLink(section: Int): String = "/" + getUrlName(section) + "/"

  def getUrlName(section: Int): String =
    sections.get(section) match
      case None =>
        throw new SectionNotFoundException(section)
      case Some(name) =>
        name
end Section
