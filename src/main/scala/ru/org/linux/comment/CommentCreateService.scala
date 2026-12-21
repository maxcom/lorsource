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

import java.beans.PropertyEditorSupport

import com.google.common.base.Preconditions
import com.typesafe.scalalogging.StrictLogging
import jakarta.servlet.http.HttpServletRequest
import org.jspecify.annotations.Nullable
import org.springframework.stereotype.Service
import org.springframework.validation.Errors
import org.springframework.web.bind.WebDataBinder

import ru.org.linux.auth.*
import ru.org.linux.edithistory.{EditHistoryObjectTypeEnum, EditHistoryRecord, EditHistoryService}
import ru.org.linux.markup.{MarkupType, MessageTextService}
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.site.MessageNotFoundException
import ru.org.linux.topic.{Topic, TopicDao, TopicPermissionService}
import ru.org.linux.user.*
import ru.org.linux.util.{ExceptionBindingErrorProcessor, ServletParameterException}

object CommentCreateService:
  /** Формирование строки в лог-файл.
    *
    * @param message
    *   сообщение
    * @param remoteAddress
    *   IP-адрес, с которого был добавлен комментарий
    * @param xForwardedFor
    *   IP-адрес через шлюз, с которого был добавлен комментарий
    * @return
    *   строка, готовая для добавления в лог-файл
    */
  private def makeLogString(message: String, remoteAddress: String, xForwardedFor: Option[String]) =
    val logMessage = new StringBuilder()

    logMessage.append(message).append("; ip: ").append(remoteAddress)

    xForwardedFor.foreach { xForwardedFor =>
      logMessage.append(" XFF:").append(xForwardedFor)
    }

    logMessage.toString
end CommentCreateService

@Service
class CommentCreateService(
    commentDao: CommentDao,
    topicDao: TopicDao,
    userService: UserService,
    commentPrepareService: CommentPrepareService,
    floodProtector: FloodProtector,
    editHistoryService: EditHistoryService,
    textService: MessageTextService,
    userEventService: UserEventService,
    msgbaseDao: MsgbaseDao,
    ignoreListDao: IgnoreListDao,
    permissionService: TopicPermissionService,
    springDB: SpringDB)
    extends StrictLogging:
  def requestValidator(binder: WebDataBinder): Unit =
    binder.setValidator(new CommentRequestValidator)
    binder.setBindingErrorProcessor(new ExceptionBindingErrorProcessor)

  def initBinder(binder: WebDataBinder): Unit =
    binder.registerCustomEditor(
      classOf[Topic],
      new PropertyEditorSupport():
        @throws[IllegalArgumentException]
        override def setAsText(text: String): Unit =
          try
            setValue(topicDao.getById(text.split(",")(0).toInt))
          catch
            case e: MessageNotFoundException =>
              throw new IllegalArgumentException(e)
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
              setValue(commentDao.getById(text.toInt))
            catch
              case e: MessageNotFoundException =>
                throw new IllegalArgumentException(e)
    )

    binder.registerCustomEditor(classOf[User], new UserPropertyEditor(userService))
  end initBinder

  /** Проверка валидности данных запроса.
    *
    * @param commentRequest
    *   WEB-форма, содержащая данные
    * @param postingUser
    *   сессия пользователя, добавляющего комментарий (posting user)
    * @param request
    *   данные запроса от web-клиента
    * @param errors
    *   обработчик ошибок ввода для формы
    */
  def checkPostData(commentRequest: CommentRequest, request: HttpServletRequest, errors: Errors, editMode: Boolean)(
      using postingUser: AnySession): Unit =
    if commentRequest.getMsg == null then
      errors.rejectValue("msg", null, "комментарий не задан")
      commentRequest.setMsg("")

    if !commentRequest.isPreviewMode && !errors.hasErrors && !editMode then
      floodProtector.checkRateLimit(FloodProtector.AddComment, request.getRemoteAddr, postingUser.user, errors)

  /** Получить текст комментария.
    *
    * @param commentRequest
    *   WEB-форма, содержащая данные
    * @param user
    *   пользователь, добавляющий или изменяющий комментарий
    * @param errors
    *   обработчик ошибок ввода для формы
    * @return
    *   текст комментария
    */
  def getCommentBody(commentRequest: CommentRequest, user: User, errors: Errors, mode: MarkupType): MessageText =
    val messageText = MessageText(commentRequest.getMsg, mode)

    val maxLength =
      if user.anonymous then
        4096
      else
        8192

    if messageText.text.length > maxLength then
      errors.rejectValue("msg", null, "Слишком большое сообщение")

    messageText

  /** Получить объект комментария из WEB-запроса.
    *
    * @param commentRequest
    *   WEB-форма, содержащая данные
    * @param user
    *   пользователь, добавляющий или изменяющий комментарий
    * @param request
    *   данные запроса от web-клиента
    * @return
    *   объект комментария из WEB-запроса
    */
  def getComment(commentRequest: CommentRequest, user: User, request: HttpServletRequest): Comment =
    if commentRequest.getTopic != null then
      val replyto = Option(commentRequest.getReplyto).map(_.id)

      val commentId =
        if commentRequest.getOriginal == null then
          0
        else
          commentRequest.getOriginal.id

      Comment.buildNew(replyto, commentRequest.getTopic.id, commentId, user.id, request.getRemoteAddr)
    else
      null

  /** Обязательные параметры формы комментария заданы: тема — всегда, редактируемый комментарий (original) — в форме
    * правки. Иначе запрос некорректен (400), а дальше по обработчику его ждал бы NPE; ошибка привязки (неразборчивое
    * значение) оставляет поле пустым — то же, что отсутствие параметра.
    *
    * @param commentRequest
    *   WEB-форма, содержащая данные
    * @param editMode
    *   форма правки комментария
    */
  @throws[ServletParameterException]
  def checkRequiredParams(commentRequest: CommentRequest, editMode: Boolean): Unit =
    if commentRequest.getTopic == null then
      throw new ServletParameterException("тема не задана")
    if editMode && commentRequest.getOriginal == null then
      throw new ServletParameterException("Комментарий не задан")

  /** Комментарий из другой темы, чем тема запроса, — некорректный запрос (400), а не нарушение прав: без явной проверки
    * несогласованные параметры доходят до assert в CommentPrepareService.prepareCommentOnly.
    */
  @throws[ServletParameterException]
  def checkCommentTopic(
      @Nullable
      comment: Comment,
      topic: Topic): Unit =
    if comment != null && comment.topicId != topic.id then
      throw new ServletParameterException("некорректная тема")

  @throws[UserNotFoundException]
  def prepareReplyto(add: CommentRequest, topic: Topic)(using currentUser: AnySession): Map[String, AnyRef] =
    checkCommentTopic(add.getReplyto, topic)

    if add.getReplyto != null && permissionService.canShowReplyPreview(add.getReplyto, topic) then
      val ignoreList = currentUser.opt.map(user => ignoreListDao.get(user.user.id)).getOrElse(Set.empty)

      val preparedComment = commentPrepareService.prepareCommentOnly(add.getReplyto, topic, ignoreList)

      Map("onComment" -> preparedComment)
    else
      Map.empty

  /** Создание нового комментария.
    *
    * @param comment
    *   объект комментария
    * @param commentBody
    *   текст комментария
    * @param remoteAddress
    *   IP-адрес, с которого был добавлен комментарий
    * @param xForwardedFor
    *   IP-адрес через шлюз, с которого был добавлен комментарий
    * @param userAgent
    *   заголовок User-Agent запроса
    * @return
    *   идентификационный номер нового комментария + список пользователей у которых появились события
    */
  @throws[MessageNotFoundException]
  def create(
      author: User,
      comment: Comment,
      commentBody: MessageText,
      remoteAddress: String,
      xForwardedFor: Option[String],
      userAgent: Option[String]): (Int, Set[Int]) =
    springDB.localTx {
      Preconditions.checkArgument(comment.userid == author.id)

      val notifyUsers = Set.newBuilder[Int]

      val commentId = commentDao.saveNewMessage(comment, userAgent)

      // Перепроверяем в транзакции (после вставки — когда триггер comins держит блокировку
      // строки topics до конца транзакции), что тема не удалена параллельно с добавлением
      // комментария; иначе откатываем вставку (заодно не даём ответу «пережить» удаление темы).
      if topicDao.getById(comment.topicId).deleted then
        throw new UserErrorException("нельзя добавлять в удаленные темы")

      msgbaseDao.saveNewMessage(commentBody, commentId)

      if permissionService.isUserCastAllowed(author) then
        val mentions = notifyMentions(author, comment, commentBody, commentId)
        notifyUsers.addAll(mentions.map(_.id))

      val parentCommentOpt: Option[Comment] =
        if comment.replyTo != 0 then
          val parentComment = commentDao.getById(comment.replyTo)

          // Аналогично: если родитель удалён параллельно с ответом (удаление ждёт нашего
          // FOR KEY SHARE от FK), отказываем и откатываем вставку ответа.
          if parentComment.deleted then
            throw new UserErrorException("нельзя комментировать удаленные комментарии")

          val mention = notifyReply(comment, commentId, parentComment)

          mention.foreach(user => notifyUsers.addOne(user.id))

          Some(parentComment)
        else
          None

      val commentNotified = userEventService.insertCommentWatchNotification(comment, parentCommentOpt, commentId)

      notifyUsers.addAll(commentNotified)

      logger.info(CommentCreateService.makeLogString("Написан комментарий " + commentId, remoteAddress, xForwardedFor))

      (commentId, notifyUsers.result())
    }

  /* оповещение об ответе на коммент */
  private def notifyReply(comment: Comment, commentId: Int, parentComment: Comment)(using Transaction): Option[User] =
    val notifyUser =
      if parentComment.userid != comment.userid then
        Some(userService.getUserCached(parentComment.userid))
          .filterNot(_.anonymous)
          .filterNot { parentAuthor =>
            ignoreListDao.get(parentAuthor.id).contains(comment.userid)
          }
      else
        None

    notifyUser.foreach { parentAuthor =>
      userEventService.addReplyEvent(parentAuthor, comment.topicId, commentId)
    }

    notifyUser

  /* кастование пользователей */
  private def notifyMentions(author: User, comment: Comment, commentBody: MessageText, commentId: Int) =
    val userRefs = textService.mentions(commentBody).filter((p: User) => !userService.isIgnoring(p.id, author.id))

    userEventService.addUserRefEvent(userRefs, comment.topicId, commentId)

    userRefs

  private def notifyEditedMentions(editor: User, comment: Comment, commentBody: MessageText): Set[Int] =
    /* Одно уведомление об упоминании на комментарий. Снятое затем возвращённое упоминание не уведомляется снова:
       его событие REF уже есть. Ответ и отслеживание темы (REPLY, WATCH) — другие уведомления, отправленными
       они не считаются */
    val alreadyNotified = userEventService.getCommentNotifiedUsers(comment.id)

    val userRefs = textService
      .mentions(commentBody)
      .filterNot(user => userService.isIgnoring(user.id, editor.id))
      .filterNot(user => alreadyNotified.contains(user.id))

    userEventService.addUserRefEvent(userRefs, comment.topicId, comment.id)

    userRefs.map(_.id).toSet

  /** Редактирование комментария.
    *
    * @param oldComment
    *   данные старого комментария
    * @param newComment
    *   данные нового комментария
    * @param commentBody
    *   текст нового комментария
    * @param remoteAddress
    *   IP-адрес, с которого был добавлен комментарий
    * @param xForwardedFor
    *   IP-адрес через шлюз, с которого был добавлен комментарий
    * @param editor
    *   пользователь, изменивший комментарий
    * @param originalMessageText
    *   старое содержимое комментария
    * @return
    *   идентификационные номера пользователей, уведомлённых об упоминании этой правкой
    */
  def edit(
      oldComment: Comment,
      newComment: Comment,
      commentBody: String,
      remoteAddress: String,
      xForwardedFor: Option[String],
      editor: User,
      originalMessageText: MessageText): Set[Int] =
    springDB.localTx {
      commentDao.changeTitle(oldComment, newComment.title)
      msgbaseDao.updateMessage(oldComment.id, commentBody)

      /* Уже уведомлённые читаются после UPDATE'ов комментария, а не до них: при повторном отправлении формы вторая
       транзакция ждёт первую на блокировке строки и (READ COMMITTED) видит её события */
      val notified =
        if permissionService.isUserCastAllowed(editor) then
          notifyEditedMentions(editor, oldComment, MessageText(commentBody, originalMessageText.markup))
        else
          Set.empty[Int]

      /* Обновление времени последнего изменения топика для того, чтобы данные в кеше автоматически обновились  */
      topicDao.updateLastmod(oldComment.topicId)

      addEditHistoryItem(editor, oldComment, originalMessageText.text, newComment, commentBody)

      updateLatestEditorInfo(editor, oldComment, newComment)

      logger.info(
        CommentCreateService.makeLogString("Изменён комментарий " + oldComment.id, remoteAddress, xForwardedFor))

      notified
    }

  /** Добавить элемент истории для комментария.
    *
    * @param editor
    *   пользователь, изменивший комментарий
    * @param original
    *   оригинал (старый комментарий)
    * @param originalMessageText
    *   старое содержимое комментария
    * @param comment
    *   изменённый комментарий
    * @param messageText
    *   новое содержимое комментария
    */
  private def addEditHistoryItem(
      editor: User,
      original: Comment,
      originalMessageText: String,
      comment: Comment,
      messageText: String)(using Transaction): Unit =
    val editHistoryRecord = EditHistoryRecord(
      msgid = original.id,
      objectType = EditHistoryObjectTypeEnum.COMMENT,
      editor = editor.id,
      oldtitle = Some(original.title).filterNot(_ == comment.title),
      oldmessage = Some(originalMessageText).filterNot(_ == messageText)
    )

    if editHistoryRecord.oldtitle.isDefined || editHistoryRecord.oldmessage.isDefined then
      editHistoryService.insert(editHistoryRecord)

  /** Обновление информации о последнем изменении коммента.
    *
    * @param editor
    *   пользователь, изменивший комментарий
    * @param original
    *   оригинал (старый комментарий)
    * @param comment
    *   изменённый комментарий
    */
  private def updateLatestEditorInfo(editor: User, original: Comment, comment: Comment)(using Transaction): Unit =
    val editCount = editHistoryService.editCount(original.id, EditHistoryObjectTypeEnum.COMMENT)

    commentDao.updateLatestEditorInfo(original.id, editor.id, comment.postdate, editCount)
end CommentCreateService
