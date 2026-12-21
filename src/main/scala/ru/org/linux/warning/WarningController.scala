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

package ru.org.linux.warning

import java.beans.PropertyEditorSupport

import scala.beans.BeanProperty
import scala.jdk.CollectionConverters.SeqHasAsJava

import org.springframework.stereotype.Controller
import org.springframework.validation.Errors
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.{AccessViolationException, AuthorizedSession}
import ru.org.linux.auth.AuthUtil.{AuthorizedOnly, CorrectorOrModerator}
import ru.org.linux.comment.{Comment, CommentPrepareService, CommentReadService}
import ru.org.linux.common.DeleteReasons
import ru.org.linux.group.{Group, GroupService}
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.site.MessageNotFoundException
import ru.org.linux.topic.*
import ru.org.linux.user.UserService
import ru.org.linux.util.ServletParameterException
import ru.org.linux.warning.WarningService.MaxWarningsPerHour
import ru.org.linux.warning.WarningType.idToType

class PostWarningRequest(
    @BeanProperty
    var topic: Topic,
    @BeanProperty
    var comment: Comment,
    @BeanProperty
    var text: String,
    @BeanProperty
    var warningType: WarningType,
    @BeanProperty
    var ruleType: String)

@Controller
class WarningController(
    warningService: WarningService,
    topicDao: TopicDao,
    commentReadService: CommentReadService,
    topicPermissionService: TopicPermissionService,
    groupService: GroupService,
    userService: UserService,
    topicPrepareService: TopicPrepareService,
    commentPrepareService: CommentPrepareService,
    springDB: SpringDB):
  @RequestMapping(value = Array("/post-warning"), method = Array(RequestMethod.GET))
  def showForm(
      @ModelAttribute(value = "request")
      request: PostWarningRequest,
      errors: Errors): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      if request.topic == null then
        throw new ServletParameterException("тема не задана")

      val group = groupService.getGroup(request.topic.groupId)

      checkRequest(group, request, errors)

      val mv = new ModelAndView("post-warning")

      val types = warningTypes(request, group)

      prepareView(request, mv, types)

      mv
    }

  private def warningTypes(request: PostWarningRequest, group: Group) =
    if request.comment != null then
      Seq(RuleWarning)
    else if group.premoderated then
      Seq(RuleWarning, SpellingWarning, TagsWarning, GroupWarning)
    else
      Seq(RuleWarning, TagsWarning, GroupWarning)

  private def prepareView(request: PostWarningRequest, mv: ModelAndView, types: Seq[WarningType])(using
      currentUser: AuthorizedSession): Unit =
    if request.comment == null then
      val preparedTopic = topicPrepareService.prepareTopic(request.topic)
      mv.addObject("preparedTopic", preparedTopic)
    else if !request.comment.deleted then
      val preparedComment = commentPrepareService.prepareCommentOnly(request.comment, request.topic, Set.empty)

      mv.addObject("preparedComment", preparedComment)

    if types.size > 1 then
      mv.addObject("warningTypes", types.asJava)

    if types.contains(RuleWarning) then
      mv.addObject("ruleTypes", ("" +: DeleteReasons.DeleteReasons).asJava)

  @RequestMapping(value = Array("/post-warning"), method = Array(RequestMethod.POST))
  def post(
      @ModelAttribute(value = "request")
      request: PostWarningRequest,
      errors: Errors): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      if request.topic == null then
        throw new ServletParameterException("тема не задана")

      val group = groupService.getGroup(request.topic.groupId)

      checkRequest(group, request, errors)

      val types = warningTypes(request, group)

      val hasRuleType = Option(request.ruleType).exists(_.trim.nonEmpty)
      val hasText = Option(request.text).exists(_.trim.nonEmpty)

      if request.warningType == null && types.size == 1 then
        request.warningType = types.head

      if request.warningType != RuleWarning && hasRuleType then
        errors.reject(null, "Пункт правил можно выбрать только при уведомлении о нарушении")

      if request.warningType == null || !types.contains(request.warningType) then
        errors.reject(null, "Не выбран тип уведомления")

      if !hasText && !hasRuleType then
        errors.reject(null, "Заполните комментарий")

      if hasText && request.text.length > 256 then // sync with post-warning.jsp
        errors.reject(null, "Сообщение не может быть более 256 символов")

      if errors.hasErrors then
        val mv = new ModelAndView("post-warning")

        prepareView(request, mv, types)

        mv
      else
        val text =
          if !hasRuleType then
            request.text
          else if !hasText then
            request.ruleType
          else
            s"[${request.ruleType}] ${request.text}"

        warningService.postWarning(request.topic, Option(request.comment), currentUser.user, text, request.warningType)

        val builder = TopicLinkBuilder.baseLink(request.topic)

        val link =
          (
            if request.comment != null then
              builder.comment(request.comment.id)
            else
              builder
          ).build()

        val mv = new ModelAndView("action-done")

        mv.addObject("message", "Уведомление отправлено")
        mv.addObject("link", link)

        mv
      end if
    }

  private def checkRequest(group: Group, request: PostWarningRequest, errors: Errors)(using
      currentUser: AuthorizedSession): Unit =
    assert(request.topic.groupId == group.id)

    if request.comment != null && request.comment.topicId != request.topic.id then
      throw new ServletParameterException("некорректная тема")

    val topicAuthor = userService.getUserCached(request.topic.authorUserId)

    topicPermissionService.checkView(group, request.topic, topicAuthor, showDeleted = false)

    if request.topic.isCommentsHidden then
      throw new AccessViolationException("Вы не можете отправить уведомление")

    if !topicPermissionService.canPostWarning(request.topic, Option(request.comment)) then
      errors.reject(null, "Вы не можете отправить уведомление")

    if request.topic.deleted then
      errors.reject(null, "Топик удален")

    if request.topic.expired then
      errors.reject(null, "Топик перемещен в архив")

    if request.comment != null && request.comment.deleted then
      errors.reject(null, "Комментарий удален")

    if !errors.hasErrors && warningService.lastWarningsCount(currentUser) >= MaxWarningsPerHour then
      errors.reject(null, s"Вы не можете отправить более $MaxWarningsPerHour уведомлений в час")
  end checkRequest

  @RequestMapping(value = Array("/clear-warning"), method = Array(RequestMethod.POST))
  def clear(
      @RequestParam(value = "id")
      id: Int): ModelAndView =
    CorrectorOrModerator { currentUser =>
      val warning = warningService.get(id)
      val topic = topicDao.getById(warning.topicId)

      springDB.localTx:
        warningService.clear(warning, currentUser)

      val builder = TopicLinkBuilder.baseLink(topic)

      val link = warning
        .commentId
        .map { commentId =>
          builder.comment(commentId)
        }
        .getOrElse(builder)
        .build()

      new ModelAndView(new RedirectView(link))
    }

  @InitBinder
  def initBinder(binder: WebDataBinder): Unit =
    binder.registerCustomEditor(
      classOf[Topic],
      new PropertyEditorSupport():
        @throws[IllegalArgumentException]
        override def setAsText(text: String): Unit =
          try
            setValue(topicDao.getById(text.toInt))
          catch
            case e: MessageNotFoundException =>
              throw new IllegalArgumentException(e)

        override def getAsText: String = Option(this.getValue).map(_.asInstanceOf[Topic].id.toString).orNull
    )

    binder.registerCustomEditor(
      classOf[Comment],
      new PropertyEditorSupport():
        @throws[IllegalArgumentException]
        override def setAsText(text: String): Unit =
          if text.isEmpty || "0" == text then
            setValue(null)
          else
            try
              setValue(commentReadService.getById(text.toInt))
            catch
              case e: MessageNotFoundException =>
                throw new IllegalArgumentException(e)

        override def getAsText: String = Option(this.getValue).map(_.asInstanceOf[Comment].id.toString).orNull
    )

    binder.registerCustomEditor(
      classOf[WarningType],
      new PropertyEditorSupport():
        @throws[IllegalArgumentException]
        override def setAsText(text: String): Unit =
          if text.isEmpty then
            setValue(null)
          else
            setValue(idToType.getOrElse(text, new IllegalArgumentException("unknown type")))

        override def getAsText: String = Option(this.getValue).map(_.asInstanceOf[WarningType].id).orNull
    )
  end initBinder
end WarningController
