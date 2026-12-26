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
package ru.org.linux.tracker

import java.net.URLEncoder

import scala.jdk.CollectionConverters.*

import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.{ModelAttribute, RequestMapping, RequestParam}
import org.springframework.web.servlet.{ModelAndView, View}
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AuthUtil.MaybeAuthorized
import ru.org.linux.auth.IpBlockDao
import ru.org.linux.group.GroupListDao
import ru.org.linux.topic.{TopicListService, TopicPrepareService, TopicService}
import ru.org.linux.user.{UserErrorException, UserService}
import ru.org.linux.util.Page

@Controller
class TrackerController(
    groupListDao: GroupListDao,
    userService: UserService,
    ipBlockDao: IpBlockDao,
    topicPrepareService: TopicPrepareService,
    topicService: TopicService):
  @ModelAttribute("filters")
  def getFilter: java.util.List[TrackerFilterEnum] = TrackerFilterEnum.values.toSeq.asJava

  @RequestMapping(path = Array("/tracker.jsp")) @throws[Exception]
  def trackerOldUrl(
      @RequestParam(value = "filter", defaultValue = "all")
      filterAction: String): View =
    MaybeAuthorized { session =>
      val defaultFilter = session.profile.trackerMode
      val redirectView = new RedirectView("/tracker")

      redirectView.setExposeModelAttributes(false)
      val filter = TrackerFilterEnum.getByValue(filterAction)

      if !filter.contains(defaultFilter) then
        redirectView.setUrl("/tracker?filter=" + URLEncoder.encode(filterAction, "UTF-8"))

      redirectView
    }

  private def makeTitle(filter: TrackerFilterEnum, defaultFilter: TrackerFilterEnum) =
    if filter != defaultFilter then
      "Активные топики (" + filter.label + ")"
    else
      "Активные топики"

  private def buildTrackerUrl(offset: Int, filter: Option[TrackerFilterEnum]): String =
    val additionalQuery = filter.map("filter=" + _.value)

    if offset > 0 then
      s"/tracker?offset=$offset${additionalQuery.map("&amp;" + _).getOrElse("")}"
    else
      s"/tracker${additionalQuery.map("?" + _).getOrElse("")}"

  @RequestMapping(path = Array("/tracker")) @throws[Exception]
  def tracker(
      @RequestParam(value = "filter", required = false)
      filterAction: String,
      @RequestParam(value = "offset", required = false, defaultValue = "0")
      offset: Int): ModelAndView =
    MaybeAuthorized { implicit session =>
      if offset < 0 || offset > TopicListService.MaxOffset then
        throw new UserErrorException("Некорректное значение offset")

      val defaultFilter = session.profile.trackerMode
      val trackerFilter = TrackerFilterEnum.getByValue(filterAction).getOrElse(defaultFilter)

      val params = new java.util.HashMap[String, AnyRef]

      params.put("filter", trackerFilter.value)

      params.put("defaultFilter", defaultFilter)

      val topics = session.profile.topics

      params.put("title", makeTitle(trackerFilter, defaultFilter))

      // строка сверх страницы показывает, существует ли следующая; готовятся к показу только строки самой страницы
      val page = Page.of(groupListDao.getTrackerTopics(trackerFilter, offset, extra = 1), topics)

      params.put("messages", page.items.map(topicPrepareService.prepareListItem).asJava)

      if page.hasMore && offset < TopicListService.MaxOffset then
        params.put("nextLink", buildTrackerUrl(offset + topics, Some(trackerFilter).filter(_ != defaultFilter)))

      if offset >= topics then
        params.put("prevLink", buildTrackerUrl(offset - topics, Some(trackerFilter).filter(_ != defaultFilter)))

      if session.moderator then
        params.put("newUsers", userService.getNewUsers.asJava)
        params.put("frozenUsers", userService.getFrozenUsers.asJava)
        params.put("unFrozenUsers", userService.getUnFrozenUsers.asJava)
        params.put("blockedUsers", userService.getRecentlyBlocked.asJava)
        params.put("unBlockedUsers", userService.getRecentlyUnBlocked.asJava)
        params.put("recentUserpics", userService.getRecentUserpics.asJava)
        params.put("blockedIps", ipBlockDao.getRecentlyBlocked.asJava)
        params.put("unBlockedIps", ipBlockDao.getRecentlyUnBlocked.asJava)
      else
        params.put("newUsers", Seq.empty.asJava)
        params.put("frozenUsers", Seq.empty.asJava)
        params.put("unFrozenUsers", Seq.empty.asJava)
        params.put("blockedUsers", Seq.empty.asJava)
        params.put("unBlockedUsers", Seq.empty.asJava)
        params.put("recentUserpics", Seq.empty.asJava)
        params.put("blockedIps", Seq.empty.asJava)
        params.put("unBlockedIps", Seq.empty.asJava)

      if session.moderator || session.corrector then
        val uncommitedCounts = topicService.getUncommitedCounts

        params.put("uncommitedCounts", uncommitedCounts.asJava)

      new ModelAndView("tracker-new", params)
    }
end TrackerController
