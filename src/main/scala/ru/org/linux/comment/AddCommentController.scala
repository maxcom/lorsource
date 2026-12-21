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

import scala.jdk.CollectionConverters.*

import io.circe.{Encoder, Json}
import io.circe.generic.semiauto.*
import io.circe.syntax.*
import jakarta.servlet.http.HttpServletRequest
import org.apache.pekko.actor.typed.ActorRef
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Controller
import org.springframework.validation.Errors
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.{AuthUtil, CaptchaService, LoginAttemptCache}
import ru.org.linux.auth.AuthUtil.{MaybeAuthorized, MaybeAuthorizedCtx}
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.MessageText
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.rights.{AddCommentChecker, PostScoreChecker}
import ru.org.linux.search.SearchQueueSender
import ru.org.linux.topic.TopicPrepareService
import ru.org.linux.util.ServletParameterException

@Controller
class AddCommentController(
    commentPrepareService: CommentPrepareService,
    commentService: CommentCreateService,
    addCommentChecker: AddCommentChecker,
    topicPrepareService: TopicPrepareService,
    searchQueueSender: SearchQueueSender,
    @Qualifier("realtimeHubWS")
    realtimeHubWS: ActorRef[RealtimeEventHub.Protocol],
    textService: MessageTextService,
    passwordEncoder: PasswordEncoder,
    captcha: CaptchaService,
    postScoreChecker: PostScoreChecker,
    loginAttemptCache: LoginAttemptCache):
  /** Показ формы добавления ответа на комментарий.
    */
  @RequestMapping(value = Array("/add_comment.jsp"), method = Array(RequestMethod.GET))
  def showFormReply(
      @ModelAttribute("add") @Validated
      add: CommentRequest,
      errors: Errors): ModelAndView =
    MaybeAuthorizedCtx {
      commentService.checkRequiredParams(add, editMode = false)

      addCommentChecker.checkCommentPosting(add.getTopic).checkOrError(errors)

      val postscore = postScoreChecker.commentRestrictionScore(add.getTopic)

      new ModelAndView(
        "add_comment",
        (
          commentService.prepareReplyto(add, add.getTopic) +
            ("postscoreInfo" -> PostScoreChecker.getPostScoreInfo(postscore))
        ).asJava)
    }

  /** Показ топика с формой добавления комментария верхнего уровня.
    */
  @RequestMapping(path = Array("/comment-message.jsp"))
  def showFormTopic(
      @ModelAttribute("add") @Validated
      add: CommentRequest,
      errors: Errors): ModelAndView =
    MaybeAuthorizedCtx {
      if errors.hasErrors then
        throw new ServletParameterException(errors.getAllErrors.asScala.map(_.getDefaultMessage).mkString(", "))

      val preparedTopic = topicPrepareService.prepareTopic(add.getTopic)

      addCommentChecker.checkCommentPosting(preparedTopic.group, add.getTopic).checkOrThrow()

      new ModelAndView("comment-message", "preparedMessage", preparedTopic)
    }

  /** Добавление комментария.
    *
    * @param add
    *   WEB-форма, содержащая данные
    * @param errors
    *   обработчик ошибок ввода для формы
    * @param request
    *   данные запроса от web-клиента
    * @return
    *   объект web-модели
    */
  @RequestMapping(value = Array("/add_comment.jsp"), method = Array(RequestMethod.POST))
  def addComment(
      @ModelAttribute("add") @Validated
      add: CommentRequest,
      errors: Errors,
      request: HttpServletRequest,
      @RequestAttribute("captchaRequired")
      captchaRequired: Boolean): ModelAndView =
    MaybeAuthorized { /* no implicit! */ sessionUserOpt =>
      commentService.checkRequiredParams(add, editMode = false)

      val attempt = AuthUtil.beginCaptchaCheckedAttempt(
        captcha,
        loginAttemptCache,
        sessionUserOpt,
        add.getNick,
        add.isPreviewMode,
        captchaRequired,
        request,
        errors)

      val postingUser = AuthUtil.postingUser(
        sessionUserOpt,
        Option(add.getNick),
        Option(add.getPassword),
        errors,
        passwordEncoder,
        request,
        loginAttemptCache,
        attempt)
      val user = postingUser.user

      commentService.checkPostData(add, request, errors, editMode = false)(using postingUser)

      val comment = commentService.getComment(add, user, request)

      addCommentChecker.checkCommentPosting(add.getTopic)(using postingUser).checkOrError(errors)

      if textService.isEmpty(MessageText(add.getMsg, postingUser.profile.formatMode)) then
        errors.rejectValue("msg", null, "комментарий не может быть пустым")

      val msg = commentService.getCommentBody(add, user, errors, postingUser.profile.formatMode)

      if add.isPreviewMode || errors.hasErrors then
        val postscore = postScoreChecker.commentRestrictionScore(add.getTopic)

        val info = Map(
          "postscoreInfo" -> PostScoreChecker.getPostScoreInfo(postscore),
          "comment" -> commentPrepareService.prepareCommentForEdit(comment, msg))

        new ModelAndView(
          "add_comment",
          (commentService.prepareReplyto(add, add.getTopic)(using sessionUserOpt) ++ info).asJava)
      else
        val (msgid, mentions) = commentService.create(
          user,
          comment,
          msg,
          remoteAddress = request.getRemoteAddr,
          xForwardedFor = Option(request.getHeader("X-Forwarded-For")),
          userAgent = Option(request.getHeader("user-agent"))
        )

        searchQueueSender.updateComment(msgid)
        realtimeHubWS ! RealtimeEventHub.NewComment(comment.topicId, msgid)
        realtimeHubWS ! RealtimeEventHub.RefreshEvents(mentions)

        new ModelAndView(new RedirectView(add.getTopic.getLink + "?cid=" + msgid, false, false))
      end if
    }

  @RequestMapping(
    value = Array("/add_comment_ajax"),
    produces = Array("application/json; charset=UTF-8"),
    method = Array(RequestMethod.POST)) @ResponseBody
  def addCommentAjax(
      @ModelAttribute("add") @Validated
      add: CommentRequest,
      errors: Errors,
      request: HttpServletRequest,
      @RequestAttribute("captchaRequired")
      captchaRequired: Boolean): Json =
    MaybeAuthorized { /* no implicit! */ sessionUserOpt =>
      val attempt = AuthUtil.beginCaptchaCheckedAttempt(
        captcha,
        loginAttemptCache,
        sessionUserOpt,
        add.getNick,
        add.isPreviewMode,
        captchaRequired,
        request,
        errors)

      val postingUser = AuthUtil.postingUser(
        sessionUserOpt,
        Option(add.getNick),
        Option(add.getPassword),
        errors,
        passwordEncoder,
        request,
        loginAttemptCache,
        attempt)
      val user = postingUser.user

      commentService.checkPostData(add, request, errors, editMode = false)(using postingUser)

      val msg = commentService.getCommentBody(add, user, errors, postingUser.profile.formatMode)
      val comment = commentService.getComment(add, user, request)

      if add.getTopic != null then
        addCommentChecker.checkCommentPosting(add.getTopic)(using postingUser).checkOrError(errors)

      if add.isPreviewMode || errors.hasErrors || comment == null then
        val errorsList = errors.getAllErrors.asScala.map(_.getDefaultMessage).toSeq

        if comment != null then
          val preparedComment = commentPrepareService.prepareCommentForEdit(comment, msg)

          CommentPreview(errorsList, Some(preparedComment.processedMessage)).asJson
        else
          CommentPreview(errorsList, None).asJson
      else
        val (msgid, mentions) = commentService.create(
          user,
          comment,
          msg,
          remoteAddress = request.getRemoteAddr,
          xForwardedFor = Option(request.getHeader("X-Forwarded-For")),
          userAgent = Option(request.getHeader("user-agent"))
        )

        searchQueueSender.updateComment(msgid)

        realtimeHubWS ! RealtimeEventHub.NewComment(comment.topicId, msgid)
        realtimeHubWS ! RealtimeEventHub.RefreshEvents(mentions)

        Map("url" -> (add.getTopic.getLink + "?cid=" + msgid)).asJson
      end if
    }

  @InitBinder(Array("add"))
  def requestValidator(binder: WebDataBinder): Unit = commentService.requestValidator(binder)

  @InitBinder
  def initBinder(binder: WebDataBinder): Unit = commentService.initBinder(binder)
end AddCommentController

case class CommentPreview(errors: Seq[String], preview: Option[String])

object CommentPreview:
  given Encoder[CommentPreview] = deriveEncoder[CommentPreview]
