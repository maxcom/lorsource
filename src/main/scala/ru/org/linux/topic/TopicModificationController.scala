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

import com.typesafe.scalalogging.StrictLogging
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.{RequestMapping, RequestMethod, RequestParam}
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AccessViolationException
import ru.org.linux.auth.AuthUtil.ModeratorOnly
import ru.org.linux.group.GroupService
import ru.org.linux.rights.PostScoreChecker
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.search.SearchQueueSender
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.user.{UserErrorException, UserService}

@Controller
class TopicModificationController(
    prepareService: TopicPrepareService,
    messageDao: TopicDao,
    sectionService: SectionService,
    groupService: GroupService,
    userService: UserService,
    searchQueueSender: SearchQueueSender,
    topicService: TopicService,
    springDB: SpringDB)
    extends StrictLogging:

  @RequestMapping(value = Array("/setpostscore.jsp"), method = Array(RequestMethod.GET))
  def showForm(
      @RequestParam
      msgid: Int): ModelAndView =
    ModeratorOnly { _ =>
      val message = messageDao.getById(msgid)

      new ModelAndView(
        "setpostscore",
        Map("message" -> message, "group" -> groupService.getGroup(message.groupId)).asJava)
    }

  @RequestMapping(value = Array("/setpostscore.jsp"), method = Array(RequestMethod.POST))
  def modifyTopic(
      @RequestParam
      msgid: Int,
      @RequestParam
      postscore: Int,
      @RequestParam(defaultValue = "false")
      sticky: Boolean,
      @RequestParam(defaultValue = "false")
      notop: Boolean): ModelAndView =
    ModeratorOnly { currentUser =>
      if postscore < TopicPermissionService.POSTSCORE_UNRESTRICTED then
        throw new UserErrorException(s"invalid postscore $postscore")

      if postscore > TopicPermissionService.POSTSCORE_UNRESTRICTED &&
        postscore < TopicPermissionService.POSTSCORE_REGISTERED_ONLY
      then
        throw new UserErrorException(s"invalid postscore $postscore")

      if postscore > TopicPermissionService.POSTSCORE_HIDE_COMMENTS then
        throw new UserErrorException(s"invalid postscore $postscore")

      val topic = messageDao.getById(msgid)

      springDB.localTx:
        messageDao.setTopicOptions(topic, postscore, sticky, notop)

      val out = new StringBuilder
      if topic.postscore != postscore then
        out.append("Установлен новый уровень записи: ").append(postScoreInfoFull(postscore)).append("<br>")
        logger.info(s"Установлен новый уровень записи $postscore для $msgid пользователем ${currentUser.user.nick}")

        searchQueueSender.updateMessage(topic.id, true)

      if topic.sticky != sticky then
        out.append("Новое значение sticky: ").append(sticky).append("<br>")
        logger.info(s"Новое значение sticky: $sticky")

      if topic.notop != notop then
        out.append("Новое значение notop: ").append(notop).append("<br>")
        logger.info(s"Новое значение notop: $notop")

      new ModelAndView(
        "action-done",
        Map("message" -> "Данные изменены", "bigMessage" -> out.toString, "link" -> topic.getLink).asJava)
    }

  @RequestMapping(value = Array("/mt.jsp"), method = Array(RequestMethod.POST))
  def moveTopic(
      @RequestParam
      msgid: Int,
      @RequestParam("moveto")
      newgr: Int): RedirectView =
    ModeratorOnly { currentUser =>
      val msg = messageDao.getById(msgid)
      if msg.deleted then
        throw new AccessViolationException("Сообщение удалено")

      val newGrp = groupService.getGroup(newgr)

      if msg.groupId != newGrp.id then
        topicService.moveTopic(msg, newGrp, currentUser.user)
        logger.info(
          s"topic ${msg.id} moved by ${currentUser.user.nick} from news/forum ${msg.groupUrl} to forum ${newGrp.title}")

      searchQueueSender.updateMessage(msg.id, true)

      new RedirectView(TopicLinkBuilder.baseLink(msg).forceLastmod.build)
    }

  @RequestMapping(value = Array("/mt.jsp"), method = Array(RequestMethod.GET))
  def moveToForumForm(
      @RequestParam
      msgid: Int): ModelAndView =
    ModeratorOnly { _ =>
      val topic = messageDao.getById(msgid)
      val sections = Seq(sectionService.getSection(Section.Forum), sectionService.getSection(Section.Articles))

      val groups = sections.flatMap(g => groupService.getGroups(g))

      new ModelAndView(
        "mtn",
        Map(
          "message" -> topic,
          "groups" -> groups.map(g => g.id -> s"${sectionService.getSection(g.sectionId).getTitle}: ${g.title}").asJava,
          "author" -> userService.getUserCached(topic.authorUserId)
        ).asJava
      )
    }

  @RequestMapping(value = Array("/mtn.jsp"), method = Array(RequestMethod.GET)) @throws[Exception]
  def movePremoderatedForm(
      @RequestParam
      msgid: Int): ModelAndView =
    ModeratorOnly { _ =>
      val topic = messageDao.getById(msgid)
      val currentSection = sectionService.getSection(topic.sectionId)

      val sections =
        if currentSection.premoderated && !currentSection.isPollPostAllowed then
          sectionService.sections.filter(s => s.premoderated && !s.isPollPostAllowed)
        else
          Seq(currentSection)

      val groups = sections.flatMap(g => groupService.getGroups(g))

      new ModelAndView(
        "mtn",
        Map(
          "message" -> topic,
          "groups" -> groups.map(g => g.id -> s"${sectionService.getSection(g.sectionId).getTitle}: ${g.title}").asJava,
          "author" -> userService.getUserCached(topic.authorUserId)
        ).asJava
      )
    }

  @RequestMapping(value = Array("/uncommit.jsp"), method = Array(RequestMethod.GET))
  def uncommitForm(
      @RequestParam
      msgid: Int): ModelAndView =
    ModeratorOnly { implicit currentUser =>
      val message = messageDao.getById(msgid)

      checkUncommitable(message)

      new ModelAndView(
        "uncommit",
        Map("message" -> message, "preparedMessage" -> prepareService.prepareTopic(message)).asJava)
    }

  @RequestMapping(value = Array("/uncommit.jsp"), method = Array(RequestMethod.POST))
  def uncommit(
      @RequestParam
      msgid: Int): ModelAndView =
    ModeratorOnly { currentUser =>
      val topic = messageDao.getById(msgid)

      checkUncommitable(topic)

      topicService.uncommit(topic, currentUser.user)

      searchQueueSender.updateMessage(topic.id, true)

      logger.info(s"Отменено подтверждение сообщения $msgid пользователем ${currentUser.user.nick}")

      new ModelAndView("action-done", Map("message" -> "Подтверждение отменено", "link" -> topic.getLink).asJava)
    }

  private def checkUncommitable(message: Topic): Unit =
    if message.expired then
      throw new AccessViolationException("нельзя восстанавливать устаревшие сообщения")
    if message.deleted then
      throw new AccessViolationException("сообщение удалено")
    if !message.commited then
      throw new AccessViolationException("сообщение не подтверждено")

  private def postScoreInfoFull(postscore: Int): String =
    val info = PostScoreChecker.getPostScoreInfo(postscore)

    if info.isEmpty then
      "без ограничений"
    else
      info
end TopicModificationController
