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

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

import io.circe.Json
import jakarta.servlet.http.HttpServletResponse
import org.apache.pekko.actor.typed.ActorRef
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.{AccessViolationException, AuthorizedSession, AuthUtil}
import ru.org.linux.auth.AuthUtil.{AuthorizedOnly, MaybeAuthorized}
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.site.BadInputException
import ru.org.linux.user.UserEvent.NoReaction
import ru.org.linux.util.{Page, StringUtil}

object UserEventController:
  private[user] def isValidClickRange(firstEvent: UserEvent, lastEvent: UserEvent): Boolean =
    if firstEvent.id > lastEvent.id || firstEvent.unread != lastEvent.unread then
      false
    else
      lastEvent.eventType match
        case UserEventFilterEnum.FAVORITES =>
          firstEvent.eventType == UserEventFilterEnum.FAVORITES && firstEvent.topicId == lastEvent.topicId
        case UserEventFilterEnum.REACTION =>
          firstEvent.eventType == UserEventFilterEnum.REACTION && firstEvent.topicId == lastEvent.topicId &&
          firstEvent.cid == lastEvent.cid
        case _ =>
          firstEvent.id == lastEvent.id && firstEvent.eventType == lastEvent.eventType

@Controller
class UserEventController(
    feedView: UserEventFeedView,
    userService: UserService,
    userEventService: UserEventService,
    prepareService: UserEventPrepareService,
    @Qualifier("realtimeHubWS")
    realtimeHubWS: ActorRef[RealtimeEventHub.Protocol]):
  @RequestMapping(value = Array("/notifications"), method = Array(RequestMethod.POST))
  def resetNotifications(
      @RequestParam
      topId: Int): RedirectView =
    AuthorizedOnly { currentUser =>
      userEventService.resetUnreadEvents(currentUser.user, topId)
      RealtimeEventHub.notifyEvents(realtimeHubWS, Set(currentUser.user.id))

      val view = new RedirectView("/notifications")
      view.setExposeModelAttributes(false)
      view
    }

  @RequestMapping(value = Array("/notifications-click"), method = Array(RequestMethod.POST))
  def clickNotifications(
      @RequestParam
      firstId: Int,
      @RequestParam
      lastId: Int): RedirectView =
    AuthorizedOnly { currentUser =>
      val url = processClickNotifications(firstId, lastId, currentUser)
      val view = new RedirectView(url)
      view.setExposeModelAttributes(false)
      view
    }

  @RequestMapping(
    value = Array("/notifications-click/ajax"),
    method = Array(RequestMethod.POST),
    produces = Array("application/json")) @ResponseBody
  def clickNotificationsAjax(
      @RequestParam
      firstId: Int,
      @RequestParam
      lastId: Int): Json =
    AuthorizedOnly { currentUser =>
      val url = processClickNotifications(firstId, lastId, currentUser)
      Json.obj("url" -> Json.fromString(url))
    }

  private def processClickNotifications(firstId: Int, lastId: Int, currentUser: AuthorizedSession): String =
    val firstEventOpt = userEventService.getEvent(firstId)
    val lastEventOpt = userEventService.getEvent(lastId)

    if firstEventOpt.isEmpty || lastEventOpt.isEmpty then
      "/notifications"
    else
      val firstEvent = firstEventOpt.get
      val lastEvent = lastEventOpt.get

      if currentUser.user.id != firstEvent.userId || currentUser.user.id != lastEvent.userId then
        throw new AccessViolationException("event owner does not match")

      if lastEvent.unread then
        if !UserEventController.isValidClickRange(firstEvent, lastEvent) then
          throw new BadInputException("invalid notification click range")

        if lastEvent.eventType == UserEventFilterEnum.FAVORITES then
          userEventService.resetUnreadEvents(currentUser.user, lastEvent.id, lastEvent.topicId, lastEvent.eventType)
        else if lastEvent.eventType == UserEventFilterEnum.REACTION then
          userEventService.resetUnreadReactionGroup(
            currentUser.user,
            firstEvent.id,
            lastEvent.id,
            lastEvent.topicId,
            lastEvent.cid)
        else
          userEventService.resetSingleEvent(currentUser.user, lastEvent.id)

        RealtimeEventHub.notifyEvents(realtimeHubWS, Set(currentUser.user.id))

      val preparedFirstEvent = prepareService.prepareSimple(Seq(firstEvent), withText = false).head
      preparedFirstEvent.getLink
    end if
  end processClickNotifications

  /** Показывает уведомления для текущего пользователя
    *
    * @param response
    *   ответ
    * @param offsetRaw
    *   смещение
    * @return
    *   вьюшку
    */
  @RequestMapping(value = Array("/notifications"), method = Array(RequestMethod.GET, RequestMethod.HEAD))
  def showNotifications(
      response: HttpServletResponse,
      @RequestParam(value = "filter", defaultValue = "all")
      filter: String,
      @RequestParam(value = "offset", defaultValue = "0")
      offsetRaw: Int): ModelAndView =
    AuthorizedOnly { currentUser =>
      val eventFilter = UserEventFilterEnum.fromNameOrDefault(filter)
      val nick = currentUser.user.nick

      val params = mutable.Map[String, Any]()

      params.put("filterValues", userEventService.getEventTypes(currentUser.user).asJava)

      params.put("filter", eventFilter.getName)
      params.put("nick", nick)

      if eventFilter != UserEventFilterEnum.ALL then
        params.put("addition_query", s"&filter=${eventFilter.getName}")
      else
        params.put("addition_query", "")

      params.put("link", "/notifications")

      val offset =
        if offsetRaw < 0 then
          0
        else
          offsetRaw

      val firstPage = offset == 0

      val topics = currentUser.profile.topics

      params.put("firstPage", firstPage)
      params.put("topics", topics)
      params.put("offset", offset)
      params.put("disable_event_header", true)
      params.put("unreadCount", currentUser.user.unreadEvents)
      params.put("isMyNotifications", true)

      response.addHeader("Cache-Control", "no-store")

      val list = userEventService
        .getUserEvents(currentUser.user, showPrivate = true, OldEventsCleaner.MaxEventsPerUser, 0, eventFilter)
        .filterNot(r => r.eventType == UserEventFilterEnum.REACTION && r.reaction == NoReaction)

      val prepared = prepareService.prepareGrouped(list, !currentUser.profile.oldNotifications)

      params.put("enableReset", list.nonEmpty && currentUser.user.unreadEvents > 0)

      if list.nonEmpty then
        params.put("topId", prepared.view.map(_.lastId).max)

      // события читаются все сразу, поэтому о следующей странице знает длина списка, а не заполненность этой
      params.put("topicsList", prepared.slice(offset, offset + topics).asJava)
      params.put("hasMore", offset + topics < prepared.size)

      if !currentUser.profile.oldNotifications then
        new ModelAndView("show-replies-new", params.asJava)
      else
        new ModelAndView("show-replies", params.asJava)
    }

  @RequestMapping(
    value = Array("/show-replies.jsp"),
    method = Array(RequestMethod.GET, RequestMethod.HEAD),
    params = Array("!output", "!nick"))
  def showNotificationsOld(): ModelAndView =
    AuthUtil.AuthorizedOnly { _ =>
      new ModelAndView(new RedirectView("/notifications"))
    }

  @RequestMapping(
    value = Array("/show-replies.jsp"),
    method = Array(RequestMethod.GET, RequestMethod.HEAD),
    params = Array("!output"))
  def showNotificationsForModerator(
      @RequestParam(value = "filter", defaultValue = "all")
      filter: String,
      @RequestParam(value = "nick")
      nick: String,
      @RequestParam(value = "offset", defaultValue = "0")
      offsetRaw: Int): ModelAndView =
    AuthUtil.AuthorizedOnly { currentUser =>
      if !StringUtil.checkLoginName(nick) then
        throw new BadInputException("некорректное имя пользователя")

      if currentUser.user.nick == nick then
        new ModelAndView(new RedirectView("/notifications"))
      else
        if !currentUser.moderator then
          throw new AccessViolationException("нельзя смотреть чужие уведомления")

        val eventFilter = UserEventFilterEnum.fromNameOrDefault(filter)

        val params = mutable.Map[String, Any]()

        params.put("filter", eventFilter.getName)
        if eventFilter != UserEventFilterEnum.ALL then
          params.put("addition_query", s"&filter=${eventFilter.getName}")
        else
          params.put("addition_query", "")

        params.put("nick", nick)
        params.put("link", s"/show-replies.jsp?nick=$nick")

        val offset =
          if offsetRaw < 0 then
            0
          else
            offsetRaw

        val firstPage = offset == 0

        val topics = currentUser.profile.topics

        params.put("firstPage", firstPage)
        params.put("topics", topics)
        params.put("offset", offset)

        val user = userService.getUser(nick)
        params.put("filterValues", userEventService.getEventTypes(user).asJava)

        // строка сверх страницы показывает, существует ли следующая; готовятся к показу только строки самой страницы
        val page = Page.of(
          userEventService.getUserEvents(user, showPrivate = true, topics + 1, offset, eventFilter),
          topics)

        params.put("isMyNotifications", false)
        params.put("topicsList", prepareService.prepareSimple(page.items, withText = false).asJava)
        params.put("hasMore", page.hasMore)

        new ModelAndView("show-replies", params.asJava)
      end if
    }

  @RequestMapping(
    value = Array("/show-replies.jsp"),
    method = Array(RequestMethod.GET, RequestMethod.HEAD),
    params = Array("output"))
  def repliesFeed(
      @RequestParam(value = "output")
      output: String,
      response: HttpServletResponse,
      @RequestParam(value = "filter", defaultValue = "all")
      filter: String,
      @RequestParam(value = "nick")
      nick: String): ModelAndView =
    MaybeAuthorized { currentUserOpt =>
      if !StringUtil.checkLoginName(nick) then
        throw new BadInputException("некорректное имя пользователя")

      val viewByOwner = currentUserOpt.userOpt.exists(_.nick == nick)

      val eventFilter = UserEventFilterEnum.fromNameOrDefault(filter)

      val params = mutable.Map[String, Any]()

      params.put("nick", nick)
      params.put("link", s"/show-replies.jsp?nick=$nick")

      val topics = 200

      val time = System.currentTimeMillis
      response.setDateHeader("Expires", time + 1000 * 90)

      val user = userService.getUser(nick)

      val list = userEventService.getUserEvents(user, viewByOwner, topics, 0, eventFilter)
      val prepared = prepareService.prepareSimple(list, withText = true)
      params.put("topicsList", prepared.asJava)

      val result = new ModelAndView(feedView, params.asJava)

      result.addObject("feed-type", "rss")

      if "atom" == output then
        result.addObject("feed-type", "atom")

      result
    }

  @ExceptionHandler(Array(classOf[UserNotFoundException])) @ResponseStatus(HttpStatus.NOT_FOUND)
  def handleUserNotFound: ModelAndView =
    val mav = new ModelAndView("errors/good-penguin")

    mav.addObject("msgTitle", "Ошибка: пользователя не существует")
    mav.addObject("msgHeader", "Пользователя не существует")
    mav.addObject("msgMessage", "")

    mav
end UserEventController
