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
package ru.org.linux.group

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util
import java.util.concurrent.CompletionStage

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.jdk.CollectionConverters.SeqHasAsJava
import scala.jdk.FutureConverters.FutureOps

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.{ModelAndView, View}
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.{AccessViolationException, AnySession}
import ru.org.linux.auth.AuthUtil.MaybeAuthorized
import ru.org.linux.rights.AddTopicChecker
import ru.org.linux.section.{Section, SectionController, SectionService}
import ru.org.linux.tag.{TagInfo, TagPageController, TagRef, TagService}
import ru.org.linux.topic.{ArchiveDao, TagTopicListController, TopicListService, TopicPrepareService}
import ru.org.linux.util.{Page, ServletParameterBadValueException}

private object GroupController:
  private val AllTopicsTab = "все"

  /** Вкладки фильтра списка тем форума по тегу — «все» и активные теги группы. None — вкладок нет: активные теги пусты.
    *
    * Тег из адреса, которого нет среди активных, показываем последней вкладкой: иначе ни одна вкладка не отмечена и не
    * видно, чем отфильтрован список.
    */
  private def tagTabs(
      group: Group,
      activeTags: Seq[TagRef],
      currentTag: Option[TagInfo],
      lastmod: Boolean,
      showIgnored: Boolean): Option[Seq[TagTab]] =
    if activeTags.isEmpty then
      None
    else
      val tags =
        activeTags ++
          currentTag.filterNot(tag => activeTags.exists(_.name == tag.name)).map(tag => TagRef(tag.name, None))

      Some(
        TagTab(AllTopicsTab, tagFilterUrl(group.getUrl, None, lastmod, showIgnored), currentTag.isEmpty) +:
          tags.map { tag =>
            TagTab(
              tag.name,
              tagFilterUrl(group.getUrl, Some(tag.name), lastmod, showIgnored),
              currentTag.exists(_.name == tag.name))
          })

  /** Адрес первой страницы списка с фильтром по тегу; вид «Активные» и фильтр игнорируемых сохраняются.
    *
    * Имя тега кодируется как в форме («c++» → c%2B%2B): `<spring:param>` оставляет плюс как есть, и контейнер
    * превращает его в пробел — по такой ссылке тег не находится.
    */
  private def tagFilterUrl(groupUrl: String, tag: Option[String], lastmod: Boolean, showIgnored: Boolean): String =
    // вид «Активные» и фильтр игнорируемых попадают в адрес только когда они включены
    val flags = Seq("lastmod" -> lastmod, "showignored" -> showIgnored).collect { case (name, true) =>
      name -> "true"
    }

    val params = tag.map("tag" -> _).toSeq ++ flags

    val query = params.map((name, value) => s"$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}").mkString("&")

    if query.isEmpty then
      groupUrl
    else
      s"$groupUrl?$query"
  end tagFilterUrl
end GroupController

@Controller
class GroupController(
    groupService: GroupService,
    archiveDao: ArchiveDao,
    sectionService: SectionService,
    prepareService: GroupInfoPrepareService,
    groupPermissionService: GroupPermissionService,
    groupListDao: GroupListDao,
    tagService: TagService,
    topicPrepareService: TopicPrepareService,
    addTopicChecker: AddTopicChecker):
  @RequestMapping(path = Array("/group.jsp"))
  def topics(
      @RequestParam("group")
      groupId: Int,
      @RequestParam(value = "offset", required = false)
      offsetObject: Integer): View =
    val group = groupService.getGroup(groupId)

    if offsetObject != null then
      new RedirectView(group.getUrl + "?offset=" + offsetObject)
    else
      new RedirectView(group.getUrl)

  @RequestMapping(path = Array("/group-lastmod.jsp"))
  def topicsLastmod(
      @RequestParam("group")
      groupId: Int,
      @RequestParam(value = "offset", required = false)
      offsetObject: Integer): View =
    val group = groupService.getGroup(groupId)

    if offsetObject != null then
      new RedirectView(s"${group.getUrl}?offset=$offsetObject&lastmod=true")
    else
      new RedirectView(s"${group.getUrl}?lastmod=true")

  @RequestMapping(path = Array("/forum/{group}/{year:\\d{4}}/{month:\\d+}"))
  def forumArchive(
      @PathVariable("group")
      groupName: String,
      @RequestParam(defaultValue = "0", value = "offset")
      offset: Int,
      @PathVariable
      year: Int,
      @PathVariable
      month: Int,
      @RequestParam(value = "showignored", defaultValue = "false")
      showIgnored: Boolean): CompletionStage[ModelAndView] =
    MaybeAuthorized { implicit currentUserOpt =>
      val section = sectionService.getSection(Section.Forum)
      val group = groupService.getGroup(section, groupName)

      if year < 1990 || year > 3000 then
        throw new ServletParameterBadValueException("year", "указан некорректный год")

      if month < 1 || month > 12 then
        throw new ServletParameterBadValueException("month", "указан некорректный месяц")

      forum(
        section,
        group,
        offset,
        lastmod = false,
        Some((year, month)),
        tagInfo = None,
        showDeleted = false,
        showIgnored = showIgnored)
    }

  private def isFirstPage(offset: Int): Boolean =
    if offset != 0 then
      if offset < 0 then
        throw new ServletParameterBadValueException("offset", "offset не может быть отрицательным")

      false
    else
      true

  @RequestMapping(path = Array("/forum/{group}", "/forum/{group}/"))
  def forum(
      @PathVariable("group")
      groupName: String,
      @RequestParam(defaultValue = "0", value = "offset")
      offset: Int,
      @RequestParam(defaultValue = "false")
      lastmod: Boolean,
      @RequestParam(required = false)
      tag: String,
      @RequestParam(defaultValue = "false")
      showDeleted: Boolean,
      @RequestParam(value = "showignored", defaultValue = "false")
      showIgnored: Boolean,
      request: HttpServletRequest): CompletionStage[ModelAndView] =
    MaybeAuthorized { implicit session =>
      val section = sectionService.getSection(Section.Forum)
      val group = groupService.getGroup(section, groupName)

      if showDeleted then
        if !session.authorized then
          throw new AccessViolationException("Вы не авторизованы")

        if !groupPermissionService.canViewAllDeletedTopics then
          throw new AccessViolationException("Вы не можете смотреть удаленные сообщения")

      if showDeleted && !("POST" == request.getMethod) then
        Future.successful(new ModelAndView(new RedirectView(group.getUrl))).asJava
      else if !isFirstPage(offset) && offset > TopicListService.MaxOffset then
        Future.successful(new ModelAndView(new RedirectView(s"${group.getUrl}archive"))).asJava
      else
        val tagOpt = Option(tag)
        val tagInfo: Option[TagInfo] = tagOpt.flatMap(v => tagService.getTagInfo(v, skipZero = true))

        if tagOpt.isDefined && tagInfo.isEmpty then
          Future.successful(new ModelAndView("errors/code404")).asJava
        else
          forum(section, group, offset, lastmod, None, tagInfo, showDeleted = showDeleted, showIgnored = showIgnored)
    }

  private def forum(
      section: Section,
      group: Group,
      offset: Int,
      lastmod: Boolean,
      yearMonth: Option[(Int, Int)],
      tagInfo: Option[TagInfo],
      showDeleted: Boolean,
      showIgnored: Boolean)(using currentUser: AnySession): CompletionStage[ModelAndView] =
    val deadline = TagPageController.Timeout.fromNow

    val firstPage = isFirstPage(offset)

    val activeTagsF = tagService
      .getActiveTopTags(section, Some(group), None, deadline)
      .map { tags =>
        tags.map(tag => tag.copy(url = Some(TagTopicListController.tagListUrl(tag.name, section))))
      }

    val params = new util.HashMap[String, AnyRef]

    params.put("showDeleted", Boolean.box(showDeleted))
    params.put(
      "showDeletedButton",
      Boolean.box(!lastmod && yearMonth.isEmpty && groupPermissionService.canViewAllDeletedTopics))

    params.put("groupList", SectionController.groupsSorted(groupService.getGroups(section)).asJava)

    params.put("firstPage", Boolean.box(firstPage))
    params.put("offset", Integer.valueOf(offset))

    params.put("prevPage", Integer.valueOf(offset - currentUser.profile.topics))
    params.put("nextPage", Integer.valueOf(offset + currentUser.profile.topics))
    params.put("lastmod", Boolean.box(lastmod))

    params.put("showIgnored", Boolean.box(showIgnored))
    params.put("group", group)

    params.put("section", section)
    params.put("groupInfo", prepareService.prepareGroupInfo(group))

    val tagId = tagInfo.map(_.id)

    tagInfo.foreach { t =>
      params.put("tag", TagService.tagRef(t, 0))
      params.put("tagTitle", t.name.capitalize)
    }

    // строка сверх страницы показывает, существует ли следующая; готовятся к показу только строки самой страницы
    val rows =
      if !lastmod then
        groupListDao.getGroupListTopics(group.id, offset, showIgnored, showDeleted, yearMonth, tagId, extra = 1)
      else
        groupListDao.getGroupTrackerTopics(group.id, offset, tagId, extra = 1)

    val page = Page.of(rows, currentUser.profile.topics)
    val mainTopics = page.items.map(topicPrepareService.prepareListItem)

    yearMonth match
      case Some((year, month)) =>
        params.put("year", Integer.valueOf(year))
        params.put("month", Integer.valueOf(month))
        params.put("url", group.getArchiveLink(year, month))

        params.put(
          "hasNext",
          Boolean.box(offset + currentUser.profile.topics < archiveDao.getArchiveCount(group.id, year, month)))
      case None =>
        params.put("url", group.getUrl)
        params.put("hasNext", Boolean.box(page.hasMore && offset < TopicListService.MaxOffset))

    if yearMonth.isEmpty && offset == 0 && !lastmod then
      val stickyTopics = groupListDao.getGroupStickyTopics(group, tagId).map(topicPrepareService.prepareListItem)

      params.put("topicsList", (stickyTopics.view ++ mainTopics).toSeq.asJava)
    else
      params.put("topicsList", mainTopics.asJava)

    val postingCheck = addTopicChecker.checkTopicPosting(group)

    params.put("addable", Boolean.box(postingCheck.permitted))
    params.put("addableReason", postingCheck.reason)

    activeTagsF
      .map { activeTags =>
        if activeTags.nonEmpty then
          params.put("activeTags", activeTags.asJava)

        // в архиве по месяцам активных тегов последнего года не показываем
        if yearMonth.isEmpty then
          GroupController
            .tagTabs(group, activeTags, tagInfo, lastmod, showIgnored)
            .foreach(tabs => params.put("tagTabs", tabs.asJava))

        if !currentUser.profile.oldTracker then
          new ModelAndView("group-new", params)
        else
          new ModelAndView("group", params)
      }
      .asJava
  end forum

  @ExceptionHandler(Array(classOf[GroupNotFoundException])) @ResponseStatus(HttpStatus.NOT_FOUND)
  def handleNotFoundException = new ModelAndView("errors/code404")
end GroupController
