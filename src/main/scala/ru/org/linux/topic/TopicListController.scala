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

import java.time.ZonedDateTime
import java.util.concurrent.CompletionStage

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.jdk.CollectionConverters.*
import scala.jdk.FutureConverters.FutureOps

import com.typesafe.scalalogging.StrictLogging
import org.jspecify.annotations.Nullable
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.{ModelAndView, View}
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AuthUtil.MaybeAuthorized
import ru.org.linux.group.{Group, GroupNotFoundException, GroupService}
import ru.org.linux.rights.AddTopicChecker
import ru.org.linux.section.{Section, SectionController, SectionNotFoundException, SectionService}
import ru.org.linux.site.{BadInputException, ScriptErrorException}
import ru.org.linux.tag.{TagPageController, TagService}
import ru.org.linux.topic.TopicListController.{calculatePTitle, ForumFilter, ForumFilters}
import ru.org.linux.user.UserErrorException
import ru.org.linux.util.{DateUtil, Page, ServletParameterException, StringUtil}

object TopicListController:
  private def calculatePTitle(section: Section, groupOpt: Option[Group], topicListForm: TopicListForm): String =
    groupOpt match
      case Some(group) =>
        s"${section.name} - ${group.title}"
      case None =>
        if topicListForm.yearMonth.isEmpty then
          section.name + topicListForm.filter.map(f => s" (${f.title})").getOrElse("")
        else
          s"Архив: ${section.name}, ${topicListForm.getYear.get}, ${DateUtil.getMonth(topicListForm.getMonth.get)}"

  private def calculateNavTitle(section: Section, group: Option[Group], topicListForm: TopicListForm): String =
    val navTitle = new StringBuilder(section.name)

    group.foreach { group =>
      navTitle.append(s" «${group.title}»")
    }

    topicListForm
      .filter
      .foreach { f =>
        navTitle.append(s" (${f.title})")
      }

    if topicListForm.getMonth.isDefined then
      navTitle
        .append(" - Архив ")
        .append(topicListForm.getYear.get)
        .append(", ")
        .append(DateUtil.getMonth(topicListForm.getMonth.get))

    navTitle.toString
  end calculateNavTitle

  enum ForumFilter(val id: String, val title: String):
    case NoTalks extends ForumFilter("notalks", "без talks")
    case Tech extends ForumFilter("tech", "тех. форум")

    def getId: String = id
    def getTitle: String = title

  private val ForumFilters = Seq(ForumFilter.NoTalks, ForumFilter.Tech)
end TopicListController

@Controller
class TopicListController(
    sectionService: SectionService,
    topicListService: TopicListService,
    prepareService: TopicPrepareService,
    tagService: TagService,
    groupService: GroupService,
    addTopicChecker: AddTopicChecker,
    topicService: TopicService,
    sectionRssFeedView: SectionRssFeedView)
    extends StrictLogging:
  private def mainTopicsFeedHandler(
      section: Section,
      topicListForm: TopicListForm,
      group: Option[Group]): Future[ModelAndView] =
    MaybeAuthorized { implicit currentUserOpt =>
      val deadline = TagPageController.Timeout.fromNow

      checkRequestConditions(section, group)

      val activeTagsF =
        if topicListForm.yearMonth.isEmpty then
          tagService.getActiveTopTags(section, group, topicListForm.filter, deadline)
        else
          Future.successful(Seq.empty)

      val modelAndView = new ModelAndView("view-news")

      modelAndView.addObject("ptitle", calculatePTitle(section, group, topicListForm))

      modelAndView.addObject("topicListRequest", topicListForm)

      group foreach { group =>
        modelAndView.addObject("group", group)
      }

      modelAndView.addObject("section", section)
      modelAndView.addObject("archiveLink", section.getArchiveLink)

      if section.id != Section.Forum then
        modelAndView.addObject("groupList", SectionController.groupsSorted(groupService.getGroups(section)).asJava)
      else
        modelAndView.addObject("filters", ForumFilters.asJava)
        modelAndView.addObject("filter", topicListForm.filter.getOrElse(""))

      modelAndView.addObject("navtitle", TopicListController.calculateNavTitle(section, group, topicListForm))

      val offsetNavigation = topicListForm.yearMonth.isEmpty

      // список листается постранично, и выборка делается с запасом в одну строку: она показывает, есть ли следующая
      // страница, а готовятся к показу только строки самой страницы. Архив за месяц показывается целиком
      val count =
        if offsetNavigation then
          TopicListService.TopicsPerPage + 1
        else
          TopicListService.TopicsPerPage

      val topics = topicListService.getTopicsFeed(
        section,
        group,
        None,
        topicListForm.offset,
        topicListForm.yearMonth,
        count,
        topicListForm.filter.contains(ForumFilter.NoTalks),
        topicListForm.filter.contains(ForumFilter.Tech)
      )

      val (messages, hasMore) =
        if offsetNavigation then
          val page = Page.of(topics, TopicListService.TopicsPerPage)
          (page.items, page.hasMore && topicListForm.offset < TopicListService.MaxOffset)
        else
          (topics, false)

      modelAndView.addObject("messages", prepareService.prepareTopics(messages, loadUserpics = false).asJava)

      modelAndView.addObject("offsetNavigation", offsetNavigation)
      modelAndView.addObject("hasMore", Boolean.box(hasMore))

      val postingCheck =
        group match
          case Some(group) =>
            addTopicChecker.checkTopicPosting(group)
          case None =>
            addTopicChecker.checkTopicPosting(section)

      val addUrl =
        group match
          case Some(group) if postingCheck.permitted =>
            AddTopicController.getAddUrl(group)
          case None if postingCheck.permitted =>
            AddTopicController.getAddUrl(section)
          case _ =>
            ""

      modelAndView.addObject("addUrl", addUrl)
      modelAndView.addObject("addUrlReason", postingCheck.reason)

      if section.premoderated then
        modelAndView.addObject("uncommitedCount", topicService.getUncommitedCount(section))

      activeTagsF.map { activeTags =>
        if activeTags.nonEmpty then
          modelAndView.addObject("activeTags", activeTags.asJava)

        modelAndView
      }
    }

  @RequestMapping(path = Array(
    "/{section:(?:news)|(?:polls)|(?:articles)|(?:gallery)}/",
    "/{section:(?:news)|(?:polls)|(?:articles)|(?:gallery)}"))
  def topics(
      @PathVariable("section")
      sectionName: String,
      @RequestParam(value = "offset", defaultValue = "0")
      offset: Int): CompletionStage[ModelAndView] =
    val section = sectionService.getSectionByName(sectionName)

    val topicListForm = TopicListForm.ofOffset(offset)

    mainTopicsFeedHandler(section, topicListForm, None)
      .map { modelAndView =>
        modelAndView.addObject("url", section.getNewsViewerLink)
        modelAndView.addObject("rssLink", s"section-rss.jsp?section=${section.id}")
      }
      .asJava

  private def parseFilter(
      @Nullable
      value: String): Option[ForumFilter] =
    Option(value).map(v =>
      ForumFilters.find(_.id == v).getOrElse(throw new UserErrorException("Некорректное значение filter")))

  @RequestMapping(path = Array("/forum/lenta", "/forum/lenta/"))
  def forum(
      @RequestParam(value = "offset", defaultValue = "0")
      offset: Int,
      @RequestParam(value = "filter", required = false)
      filter: String): CompletionStage[ModelAndView] =
    val section = sectionService.getSection(Section.Forum)

    val topicListForm = TopicListForm.ofOffset(offset).copy(filter = parseFilter(filter))

    mainTopicsFeedHandler(section, topicListForm, None)
      .map { modelAndView =>
        if filter == null then
          modelAndView.addObject("url", section.getNewsViewerLink)
          modelAndView.addObject("rssLink", s"section-rss.jsp?section=${section.id}")
        else
          modelAndView.addObject("url", section.getNewsViewerLink + s"?filter=$filter")
          modelAndView.addObject("rssLink", s"section-rss.jsp?section=${section.id}&filter=$filter")
      }
      .asJava
  end forum

  @RequestMapping(path = Array(
    "/{section:(?:news)|(?:polls)|(?:articles)|(?:gallery)}/{group:[^.]+}",
    "/{section:(?:news)|(?:polls)|(?:articles)|(?:gallery)}/{group:[^.]+}/"))
  def topicsByGroup(
      @PathVariable("section")
      sectionName: String,
      @RequestParam(value = "offset", defaultValue = "0")
      offset: Int,
      @PathVariable("group")
      groupName: String): CompletionStage[ModelAndView] =
    val section = sectionService.getSectionByName(sectionName)

    val group = groupService.getGroup(section, groupName)

    val topicListForm = TopicListForm.ofOffset(offset)

    mainTopicsFeedHandler(section, topicListForm, Some(group))
      .map { modelAndView =>
        modelAndView.addObject("url", group.getUrl)
      }
      .asJava
  end topicsByGroup

  @RequestMapping(path = Array("/{section}/archive/{year:\\d{4}}/{month}"))
  def sectionArchive(
      @PathVariable
      section: String,
      @PathVariable
      year: Int,
      @PathVariable
      month: Int): CompletionStage[ModelAndView] =
    val sectionObject = sectionService.getSectionByName(section)

    (
      if sectionObject.premoderated then
        val topicListForm = TopicListForm.orYearMonth(year, month)

        mainTopicsFeedHandler(sectionObject, topicListForm, None)
      else
        Future.successful(new ModelAndView(new RedirectView(sectionObject.getSectionLink)))
    )
    .asJava

  @RequestMapping(value = Array("/show-topics.jsp"), method = Array(RequestMethod.GET))
  def showUserTopics(
      @RequestParam("nick")
      nick: String,
      @RequestParam(value = "output", required = false)
      output: String): View =
    if !StringUtil.checkLoginName(nick) then
      throw BadInputException("некорректное имя пользователя")

    if output != null then
      new RedirectView(s"/people/$nick/?output=rss")
    else
      new RedirectView(s"/people/$nick/")

  @RequestMapping(path = Array("/section-rss.jsp"))
  def showRSS(
      @RequestParam(value = "section", defaultValue = "1")
      sectionId: Int,
      @RequestParam(value = "group", defaultValue = "0")
      groupId: Int,
      @RequestParam(value = "filter", required = false)
      filter: String,
      webRequest: WebRequest): ModelAndView =
    MaybeAuthorized { implicit session =>
      val forumFilter = parseFilter(filter)

      val section = sectionService.getSection(sectionId)
      var ptitle = section.name

      val group =
        if groupId != 0 then
          val g = groupService.getGroup(groupId)
          ptitle += " - " + g.title
          Some(g)
        else
          None

      forumFilter.foreach { f =>
        ptitle += s" (${f.title})"
      }

      checkRequestConditions(section, group)
      val modelAndView = new ModelAndView(sectionRssFeedView)
      modelAndView.addObject("feed-type", "rss")

      group.foreach { group =>
        modelAndView.addObject("group", group)
      }

      modelAndView.addObject("section", section)
      modelAndView.addObject("ptitle", ptitle)

      val notalks = forumFilter.contains(ForumFilter.NoTalks)
      val tech = forumFilter.contains(ForumFilter.Tech)

      val fromDate = ZonedDateTime.now.minusMonths(3)
      val messages = topicListService.getRssTopicsFeed(section, group, fromDate.toInstant, notalks, tech)

      // не лучший вариант, так как включает комментарии
      // по хорошему тут надо учитывать только правки текста топика
      val lastModified = messages.view.map(_.lastModified.getTime).maxOption

      if lastModified.exists(webRequest.checkNotModified) then
        null
      else
        modelAndView.addObject("messages", prepareService.prepareTopicForRSS(messages).asJava)

        modelAndView
    }

  private def checkRequestConditions(section: Section, group: Option[Group]): Unit =
    if section == null then
      throw new ServletParameterException("section or tag required")

    group foreach { group =>
      if group.sectionId != section.id then
        throw new ScriptErrorException(s"группа #${group.id} не принадлежит разделу #${section.id}")
    }

  @ExceptionHandler(Array(classOf[GroupNotFoundException], classOf[SectionNotFoundException]))
  @ResponseStatus(HttpStatus.NOT_FOUND)
  def handleNotFoundException: ModelAndView = new ModelAndView("errors/code404")
end TopicListController
