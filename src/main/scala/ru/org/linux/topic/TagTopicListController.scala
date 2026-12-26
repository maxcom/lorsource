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

import java.util.concurrent.CompletionStage

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.jdk.CollectionConverters.SeqHasAsJava
import scala.jdk.FutureConverters.FutureOps

import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.{ModelAndView, View}
import org.springframework.web.servlet.view.RedirectView
import org.springframework.web.util.{UriComponentsBuilder, UriTemplate}

import ru.org.linux.auth.AuthUtil.MaybeAuthorized
import ru.org.linux.group.GroupListDao
import ru.org.linux.rights.AddTopicChecker
import ru.org.linux.section.{Section, SectionNotFoundException, SectionService}
import ru.org.linux.tag.{TagName, TagNotFoundException, TagPageController, TagService}
import ru.org.linux.user.UserTagService
import ru.org.linux.util.Page

@Controller
object TagTopicListController:
  private val TagUriTemplate = new UriTemplate("/tag/{tag}")
  private val TagUriSectionTemplate = new UriTemplate("/tag/{tag}?section={section}")
  private val TagsUriTemplate = new UriTemplate("/tags/{tag}")

  def tagListUrl(tag: String): String = TagUriTemplate.expand(tag).toString

  def tagListUrl(tag: String, section: Section): String =
    TagUriSectionTemplate.expand(tag, Integer.valueOf(section.id)).toString

  def tagsUrl(letter: Char): String = TagsUriTemplate.expand(letter.toString).toString

  private def buildTagUri(tag: String, section: Int, offset: Int) =
    val builder: UriComponentsBuilder = UriComponentsBuilder.fromUri(TagUriTemplate.expand(tag))

    if section != 0 then
      builder.queryParam("section", Integer.valueOf(section))

    if offset != 0 then
      builder.queryParam("offset", Integer.valueOf(offset))

    builder.build.toUriString
end TagTopicListController

@Controller
class TagTopicListController(
    userTagService: UserTagService,
    sectionService: SectionService,
    tagService: TagService,
    topicListService: TopicListService,
    prepareService: TopicPrepareService,
    topicTagDao: TopicTagDao,
    groupListDao: GroupListDao,
    addTopicChecker: AddTopicChecker):

  private def getTitle(tag: String, section: Section) = s"${tag.capitalize} (${section.name})"

  @RequestMapping(
    value = Array("/tag/{tag}"),
    method = Array(RequestMethod.GET, RequestMethod.HEAD),
    params = Array("section"))
  def tagFeed(
      @PathVariable
      tag: String,
      @RequestParam(value = "offset", defaultValue = "0")
      rawOffset: Int,
      @RequestParam(value = "section", defaultValue = "0")
      sectionId: Int): CompletionStage[ModelAndView] =
    MaybeAuthorized { implicit currentUserOpt =>
      TagName.checkTag(tag)

      val deadline = TagPageController.Timeout.fromNow

      val section = sectionService.getSection(sectionId)

      (
        tagService.getTagInfo(tag, skipZero = true) match
          case Some(tagInfo) =>
            // не дёргаем OpenSearch для несуществующего тега
            val countF = tagService.countTagTopics(tag = tag, section = Some(section), deadline = deadline)

            val forumMode = section.id == Section.Forum

            val modelAndView =
              new ModelAndView(
                if forumMode then
                  "tag-topics-forum-new"
                else
                  "tag-topics")

            modelAndView.addObject("section", section)

            modelAndView.addObject("tagTitle", tag.capitalize)
            modelAndView.addObject("ptitle", getTitle(tag, section))

            val offset = TopicListService.fixOffset(rawOffset)

            modelAndView.addObject("offsetNavigation", true)
            modelAndView.addObject("tag", tag)
            modelAndView.addObject("section", sectionId)
            modelAndView.addObject("offset", offset)

            val sections = topicTagDao.getTagSections(tagInfo.id).map(sectionService.idToSection)

            modelAndView.addObject("sectionList", sections.asJava)

            currentUserOpt
              .opt
              .foreach { currentUser =>
                modelAndView.addObject("showFavoriteTagButton", !userTagService.hasFavoriteTag(currentUser.user, tag))
                modelAndView.addObject("showUnFavoriteTagButton", userTagService.hasFavoriteTag(currentUser.user, tag))

                if !currentUser.moderator then
                  modelAndView.addObject("showIgnoreTagButton", !userTagService.hasIgnoreTag(currentUser.user, tag))
                  modelAndView.addObject("showUnIgnoreTagButton", userTagService.hasIgnoreTag(currentUser.user, tag))
              }

            val pageSize =
              if forumMode then
                currentUserOpt.profile.topics
              else
                TopicListService.TopicsPerPage

            // выборка делается с запасом в одну строку: она показывает, есть ли следующая страница, а готовятся
            // к показу только строки самой страницы
            val (preparedTopics, hasMore) =
              if forumMode then
                val rows = Page.of(groupListDao.getSectionListTopics(section, offset, tagInfo.id, extra = 1), pageSize)

                (rows.items.map(prepareService.prepareListItem), rows.hasMore)
              else
                val rows = Page.of(
                  topicListService.getTopicsFeed(
                    section,
                    None,
                    Some(tag),
                    offset,
                    None,
                    pageSize + 1,
                    noTalks = false,
                    tech = false),
                  pageSize)

                (prepareService.prepareTopics(rows.items, loadUserpics = false), rows.hasMore)

            modelAndView.addObject("messages", preparedTopics.asJava)

            modelAndView.addObject("url", TagTopicListController.tagListUrl(tag))
            modelAndView.addObject("favsCount", userTagService.countFavs(tagInfo.id))
            modelAndView.addObject("ignoreCount", userTagService.countIgnore(tagInfo.id))

            if hasMore && offset < TopicListService.MaxOffset then
              modelAndView.addObject("nextLink", TagTopicListController.buildTagUri(tag, sectionId, offset + pageSize))

            if offset > pageSize then
              modelAndView.addObject("prevLink", TagTopicListController.buildTagUri(tag, sectionId, offset - pageSize))

            val postingCheck = addTopicChecker.checkTopicPosting(section)

            if postingCheck.permitted then
              modelAndView.addObject("addUrl", AddTopicController.getAddUrl(section, tag))
            else
              modelAndView.addObject("addUrlReason", postingCheck.reason)

            if preparedTopics.isEmpty then
              Future.successful(new ModelAndView("errors/code404"))
            else
              // при недоступности OpenSearch счётчик берём из БД (tags_values.counter)
              countF.map { count =>
                modelAndView.addObject("counter", count.getOrElse(tagInfo.topicCount.toLong))
                modelAndView
              }
          case None =>
            tagService
              .getTagBySynonym(tag)
              .map { mainName =>
                Future.successful(
                  new ModelAndView(
                    new RedirectView(TagTopicListController.buildTagUri(mainName.name, sectionId, 0), false, false)))
              }
              .getOrElse(throw new TagNotFoundException())
      ).asJava
    }

  @RequestMapping(
    value = Array("/view-news.jsp"),
    method = Array(RequestMethod.GET, RequestMethod.HEAD),
    params = Array("tag"))
  def tagFeedOld(
      @RequestParam
      tag: String): View = new RedirectView(TagTopicListController.tagListUrl(tag))

  @ExceptionHandler(Array(classOf[SectionNotFoundException])) @ResponseStatus(HttpStatus.NOT_FOUND)
  def handleNotFoundException = new ModelAndView("errors/code404")
end TagTopicListController
