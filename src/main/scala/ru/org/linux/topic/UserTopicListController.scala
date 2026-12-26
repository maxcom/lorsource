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

import scala.jdk.CollectionConverters.*

import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.util.UriComponentsBuilder

import ru.org.linux.auth.{AccessViolationException, AnySession}
import ru.org.linux.auth.AuthUtil.{AuthorizedOnly, MaybeAuthorized}
import ru.org.linux.section.{SectionNotFoundException, SectionService}
import ru.org.linux.user.*
import ru.org.linux.util.Page

@Controller @RequestMapping(path = Array("/people/{nick}", "/people/{nick}/"))
class UserTopicListController(
    topicListService: TopicListService,
    userDao: UserDao,
    userService: UserService,
    sectionService: SectionService,
    prepareService: TopicPrepareService,
    topicPermissionService: TopicPermissionService):
  @RequestMapping(value = Array("favs"))
  def showUserFavs(
      @PathVariable
      nick: String,
      @RequestParam(value = "offset", defaultValue = "0")
      rawOffset: Int): ModelAndView =
    MaybeAuthorized { implicit currentUser =>
      val (modelAndView, user) = mkModel(nick)

      modelAndView.addObject(
        "url",
        UriComponentsBuilder.fromUriString("/people/{nick}/favs").buildAndExpand(nick).encode.toUriString)

      modelAndView.addObject("ptitle", s"Избранные сообщения ${user.nick}")
      modelAndView.addObject("navtitle", s"Избранные сообщения")

      val offset = TopicListService.fixOffset(rawOffset)
      modelAndView.addObject("offset", offset)
      showPage(
        modelAndView,
        offset,
        topicListService.getUserTopics(
          user = user,
          offset = offset,
          favorites = true,
          watches = false,
          limit = TopicListService.TopicsPerPage + 1))
      modelAndView.setViewName("user-topics")

      modelAndView
    }

  @RequestMapping(value = Array("drafts"))
  def showUserDrafts(
      @PathVariable
      nick: String,
      @RequestParam(value = "offset", defaultValue = "0")
      rawOffset: Int): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      val (modelAndView, user) = mkModel(nick)

      if !currentUser.moderator && !(user == currentUser.user) then
        throw new AccessViolationException("Вы не можете смотреть черновики другого пользователя")

      modelAndView.addObject(
        "url",
        UriComponentsBuilder.fromUriString("/people/{nick}/drafts").buildAndExpand(nick).encode.toUriString)

      modelAndView.addObject("ptitle", s"Черновики ${user.nick}")
      modelAndView.addObject("navtitle", s"Черновики")
      val offset = TopicListService.fixOffset(rawOffset)
      modelAndView.addObject("offset", offset)
      showPage(modelAndView, offset, topicListService.getDrafts(user, offset, TopicListService.TopicsPerPage + 1))
      modelAndView.setViewName("user-topics")

      modelAndView
    }

  @RequestMapping(params = Array("output=rss")) @ResponseStatus(HttpStatus.GONE)
  def showUserTopicsRssGone: ModelAndView = new ModelAndView("errors/code410")

  @RequestMapping
  def showUserTopics(
      @PathVariable
      nick: String,
      @RequestParam(value = "offset", defaultValue = "0")
      rawOffset: Int,
      @RequestParam(value = "section", defaultValue = "0")
      sectionId: Int): ModelAndView =
    MaybeAuthorized { implicit currentUser =>
      val (modelAndView, user) = mkModel(nick)

      if user.id == UserConstants.ANONYMOUS_ID && !currentUser.moderator then
        throw new UserErrorException("Лента для пользователя anonymous не доступна")

      val section =
        if sectionId != 0 then
          Some(sectionService.getSection(sectionId))
        else
          None

      val userInfo = userDao.getUserInfo(user)

      if topicPermissionService.followAuthorLinks(user) then
        modelAndView.addObject("meLink", userInfo.url)

      modelAndView.addObject("nick", user.nick)
      modelAndView.addObject(
        "url",
        UriComponentsBuilder.fromUriString("/people/{nick}/").buildAndExpand(nick).encode.toUriString)
      modelAndView.addObject("ptitle", s"Сообщения ${user.nick}")
      modelAndView.addObject("navtitle", s"Сообщения")

      val offset = TopicListService.fixOffset(rawOffset)
      modelAndView.addObject("offset", offset)
      val rows = topicListService.getUserTopics(
        user = user,
        section = section,
        offset = offset,
        favorites = false,
        watches = false,
        limit = TopicListService.TopicsPerPage + 1)

      if rows.nonEmpty then
        section.foreach { section =>
          modelAndView.addObject("section", section)
          // фильтр раздела повторяется в ссылках листания
          modelAndView.addObject("params", s"section=${section.id}")
        }

        val sections = topicListService.getUserSections(user)

        modelAndView.addObject("sectionList", sections.asJava)

        showPage(modelAndView, offset, rows)

        modelAndView.setViewName("user-topics")

        modelAndView.addObject("showSearch", true)

        modelAndView
      else
        new ModelAndView("errors/code404")
      end if
    }

  @RequestMapping(value = Array("deleted-topics"), method = Array(RequestMethod.GET))
  def showDeletedTopics(
      @PathVariable
      nick: String): ModelAndView =
    AuthorizedOnly { currentUser =>
      val user = userService.getUserCached(nick)

      if !currentUser.moderator && !(user == currentUser.user) then
        throw new AccessViolationException("Вы не можете смотреть удаленные темы другого пользователя")

      val topics = topicListService.getDeletedUserTopics(user, currentUser.profile.topics)

      val params = Map[String, AnyRef]("topics" -> topics.asJava, "user" -> user)

      new ModelAndView("deleted-topics", params.asJava)
    }

  @RequestMapping(value = Array("tracked"))
  def showUserWatches(
      @PathVariable
      nick: String,
      @RequestParam(value = "offset", defaultValue = "0")
      rawOffset: Int): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      val (modelAndView, user) = mkModel(nick)

      if !currentUser.moderator && !(user == currentUser.user) then
        throw new AccessViolationException("Вы не можете смотреть отслеживаемые темы другого пользователя")

      modelAndView.addObject(
        "url",
        UriComponentsBuilder.fromUriString("/people/{nick}/tracked").buildAndExpand(nick).encode.toUriString)

      modelAndView.addObject("ptitle", s"Отслеживаемые сообщения ${user.nick}")
      modelAndView.addObject("navtitle", s"Отслеживаемые сообщения")

      val offset = TopicListService.fixOffset(rawOffset)
      modelAndView.addObject("offset", offset)

      showPage(
        modelAndView,
        offset,
        topicListService.getUserTopics(
          user = user,
          offset = offset,
          favorites = true,
          watches = true,
          limit = TopicListService.TopicsPerPage + 1))
      modelAndView.setViewName("user-topics")

      modelAndView
    }

  /** Строки страницы — не больше `TopicsPerPage` — и `hasMore`: есть ли следующая страница, до которой доходят ссылки
    * листания (дальше `TopicListService.MaxOffset` их нет).
    */
  private def showPage(modelAndView: ModelAndView, offset: Int, rows: Seq[Topic])(using AnySession): Unit =
    val page = Page.of(rows, TopicListService.TopicsPerPage)

    modelAndView.addObject("hasMore", Boolean.box(page.hasMore && offset < TopicListService.MaxOffset))
    prepareTopics(modelAndView, page.items)

  private def prepareTopics(modelAndView: ModelAndView, messages: Seq[Topic])(using AnySession): Unit =
    modelAndView.addObject("messages", prepareService.prepareTopics(messages, loadUserpics = false).asJava)

  private def mkModel(nick: String): (ModelAndView, User) =
    val modelAndView = new ModelAndView()

    val user = userService.getUserCached(nick)

    modelAndView.addObject("user", user)
    modelAndView.addObject(
      "whoisLink",
      UriComponentsBuilder.fromUriString("/people/{nick}/profile").buildAndExpand(nick).encode.toUriString)

    (modelAndView, user)

  @ExceptionHandler(Array(classOf[UserNotFoundException], classOf[SectionNotFoundException]))
  @ResponseStatus(HttpStatus.NOT_FOUND)
  def handleNotFoundException = new ModelAndView("errors/code404")
end UserTopicListController
