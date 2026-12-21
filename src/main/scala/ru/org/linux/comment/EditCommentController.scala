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
package ru.org.linux.comment

import java.util
import java.util.Date

import scala.jdk.CollectionConverters.*

import jakarta.servlet.http.HttpServletRequest
import org.apache.pekko.actor.typed.ActorRef
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Controller
import org.springframework.validation.Errors
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AuthUtil.AuthorizedOnly
import ru.org.linux.auth.CaptchaService
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.rights.AddCommentChecker
import ru.org.linux.search.SearchQueueSender
import ru.org.linux.topic.TopicPermissionService
import ru.org.linux.user.IgnoreListDao
import ru.org.linux.util.ServletParameterException

@Controller
class EditCommentController(
    commentService: CommentCreateService,
    msgbaseDao: MsgbaseDao,
    topicPermissionService: TopicPermissionService,
    commentPrepareService: CommentPrepareService,
    searchQueueSender: SearchQueueSender,
    textService: MessageTextService,
    commentReadService: CommentReadService,
    ignoreListDao: IgnoreListDao,
    captcha: CaptchaService,
    addCommentChecker: AddCommentChecker,
    @Qualifier("realtimeHubWS")
    realtimeHubWS: ActorRef[RealtimeEventHub.Protocol]):
  @InitBinder(Array("add"))
  def requestValidator(binder: WebDataBinder): Unit = commentService.requestValidator(binder)

  @InitBinder
  def initBinder(binder: WebDataBinder): Unit = commentService.initBinder(binder)

  /** Показ формы изменения комментария.
    */
  @RequestMapping(value = Array("/edit_comment"), method = Array(RequestMethod.GET))
  def editCommentShowHandler(
      @ModelAttribute("add") @Validated
      commentRequest: CommentRequest,
      errors: Errors): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      val topic = commentRequest.getTopic
      if topic == null then
        throw new ServletParameterException("тема не задана")

      if errors.hasErrors then
        throw new ServletParameterException(errors.getAllErrors.asScala.map(_.getDefaultMessage).mkString(", "))

      val original = commentRequest.getOriginal
      commentService.checkRequiredParams(commentRequest, editMode = true)

      commentService.checkCommentTopic(original, topic)

      val comment = commentRequest.getOriginal

      val messageText = msgbaseDao.getMessageText(original.id)

      val commentEditable = topicPermissionService.isCommentEditableNow(
        comment,
        commentReadService.hasAnswers(comment),
        topic,
        messageText.markup)

      if commentEditable then
        commentRequest.setMsg(messageText.text)

        val formParams = new util.HashMap[String, AnyRef]

        val ignoreList = ignoreListDao.get(currentUser.user.id)

        formParams.put("comment", commentPrepareService.prepareCommentOnly(comment, topic, ignoreList))
        formParams.put("formatModeFormId", messageText.markup.formId)
        formParams.put("formatModeTitle", messageText.markup.title)

        formParams.put("deadline", Date.from(topicPermissionService.getEditDeadline(comment)))

        new ModelAndView("edit_comment", formParams)
      else
        new ModelAndView(new RedirectView(topic.getLink + "?cid=" + original.id))
    }

  /** Изменение комментария.
    *
    * @param commentRequest
    *   WEB-форма, содержащая данные
    * @param errors
    *   обработчик ошибок ввода для формы
    * @param request
    *   данные запроса от web-клиента
    * @return
    *   объект web-модели
    */
  @RequestMapping(value = Array("/edit_comment"), method = Array(RequestMethod.POST))
  def editCommentPostHandler(
      @ModelAttribute("add") @Validated
      commentRequest: CommentRequest,
      errors: Errors,
      request: HttpServletRequest,
      @RequestAttribute("captchaRequired")
      captchaRequired: Boolean): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      commentService.checkRequiredParams(commentRequest, editMode = true)
      commentService.checkCommentTopic(commentRequest.getOriginal, commentRequest.getTopic)

      if !commentRequest.isPreviewMode && !errors.hasErrors && captchaRequired then
        captcha.checkCaptcha(request, errors)

      commentService.checkPostData(commentRequest, request, errors, editMode = true)

      val user = currentUser.user
      val comment = commentService.getComment(commentRequest, user, request)

      val formParams =
        new util.HashMap[String, AnyRef](commentService.prepareReplyto(commentRequest, commentRequest.getTopic).asJava)

      val originalMessageText = msgbaseDao.getMessageText(commentRequest.getOriginal.id)

      if textService.isEmpty(MessageText.apply(commentRequest.getMsg, originalMessageText.markup)) then
        errors.rejectValue("msg", null, "комментарий не может быть пустым")

      val msg = commentService.getCommentBody(commentRequest, user, errors, originalMessageText.markup)

      if commentRequest.getTopic != null then
        addCommentChecker.checkCommentPosting(commentRequest.getTopic).checkOrError(errors)
        formParams.put("comment", commentPrepareService.prepareCommentForEdit(comment, msg))

      topicPermissionService.checkCommentsEditingAllowed(
        commentRequest.getOriginal,
        commentRequest.getTopic,
        errors,
        originalMessageText.markup)

      if commentRequest.isPreviewMode || errors.hasErrors || comment == null then
        formParams.put("formatModeFormId", originalMessageText.markup.formId)
        formParams.put("formatModeTitle", originalMessageText.markup.title)

        val modelAndView = new ModelAndView("edit_comment", formParams)

        formParams.put("deadline", Date.from(topicPermissionService.getEditDeadline(commentRequest.getOriginal)))

        modelAndView
      else
        val notified = commentService.edit(
          commentRequest.getOriginal,
          comment,
          msg.text,
          request.getRemoteAddr,
          Option(request.getHeader("X-Forwarded-For")),
          user,
          originalMessageText)

        searchQueueSender.updateComment(commentRequest.getOriginal.id)

        realtimeHubWS ! RealtimeEventHub.RefreshEvents(notified)

        val returnUrl = commentRequest.getTopic.getLink + "?cid=" + commentRequest.getOriginal.id

        new ModelAndView(new RedirectView(returnUrl, false, false))
      end if
    }
end EditCommentController
