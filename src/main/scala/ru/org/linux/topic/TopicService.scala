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

import java.time.OffsetDateTime

import com.typesafe.scalalogging.StrictLogging
import jakarta.servlet.http.HttpServletRequest
import org.apache.pekko.actor.typed.ActorRef
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import org.springframework.validation.Errors
import org.springframework.web.multipart.MultipartFile

import ru.org.linux.auth.AuthorizedSession
import ru.org.linux.edithistory.{EditHistoryDao, EditHistoryObjectTypeEnum, EditHistoryRecord}
import ru.org.linux.gallery.{Image, ImageService, UploadedImagePreview}
import ru.org.linux.group.{Group, GroupPermissionService, GroupService}
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.poll.{PollDao, PollVariant}
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.rights.AddTopicChecker
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.search.SearchQueueSender
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.site.ScriptErrorException
import ru.org.linux.tag.TagName
import ru.org.linux.user.*
import ru.org.linux.util.LorHttpUtils

object TopicService:
  private def sendTagEventsNeeded(section: Section, oldMsg: Topic, commit: Boolean): Boolean =
    val needCommit = section.premoderated && !oldMsg.commited

    val fresh = oldMsg.getEffectiveDate.isAfter(OffsetDateTime.now.minusMonths(1).toInstant)

    commit || (!needCommit && fresh)

@Service
class TopicService(
    topicDao: TopicDao,
    msgbaseDao: MsgbaseDao,
    sectionService: SectionService,
    groupService: GroupService,
    imageService: ImageService,
    pollDao: PollDao,
    userEventService: UserEventService,
    topicTagService: TopicTagService,
    userService: UserService,
    userTagService: UserTagService,
    textService: MessageTextService,
    editHistoryDao: EditHistoryDao,
    permissionService: GroupPermissionService,
    springDB: SpringDB,
    addTopicChecker: AddTopicChecker,
    @Qualifier("realtimeHubWS")
    realtimeHubWS: ActorRef[RealtimeEventHub.Protocol],
    searchQueueSender: SearchQueueSender)
    extends StrictLogging:

  def addMessage(
      request: HttpServletRequest,
      form: AddTopicRequest,
      message: MessageText,
      group: Group,
      user: User,
      images: Seq[UploadedImagePreview],
      previewMsg: Topic): (Int, Set[Int]) =
    springDB.localTx {
      val section = sectionService.getSection(group.sectionId)

      if section.imagepost && images.isEmpty then
        throw new ScriptErrorException("scrn is empty?!")

      val msgid = topicDao.saveNewMessage(previewMsg, user, request.getHeader("User-Agent"), group)

      msgbaseDao.saveNewMessage(message, msgid)

      images.foreach { imagePreview =>
        imageService.saveImage(imagePreview, msgid)
      }

      if section.isPollPostAllowed then
        pollDao.createPoll(form.poll.toSeq, form.multiSelect, msgid)

      val tags = TagName.parseAndSanitizeTags(form.tags)

      topicTagService.updateTags(msgid, tags)

      val notified =
        if !previewMsg.draft then
          val groupSubscribers = topicGroupSubscribers(group.id, user.id)

          if section.premoderated then
            sendEvents(message, msgid, Seq.empty, user.id, groupSubscribers)
          else
            sendEvents(message, msgid, tags, user.id, groupSubscribers)
        else
          Set.empty[Int]

      val logmessage = s"Написана тема $msgid ${LorHttpUtils.getRequestIP(request)}"

      logger.info(logmessage)

      (msgid, notified)
    }

  /** Кому событие GROUP о новом топике группы: активные модераторы нового топика форума «Linux-org-ru»
    * ([[Group.LinuxOrgRu]]) — всегда, независимо от подписок по тегам и списков игнорирования. Автору — никогда.
    */
  private def topicGroupSubscribers(groupId: Int, author: Int): Set[Int] =
    if groupId == Group.LinuxOrgRu then
      userService.getActiveModeratorIds - author
    else
      Set.empty

  /** Отправляет уведомления типа REF (ссылка на пользователя), TAG (уведомление по тегу) и GROUP (новый топик группы).
    *
    * @param message
    *   текст сообщения
    * @param msgid
    *   идентификатор сообщения
    * @param tags
    *   теги сообщения
    * @param author
    *   автор сообщения (ему не будет отправлено уведомление)
    * @param groupSubscribers
    *   кому отправить GROUP независимо от тегов; уже оповещённым упоминанием или тегом он не отправляется
    */
  private def sendEvents(
      message: MessageText,
      msgid: Int,
      tags: Seq[String],
      author: Int,
      groupSubscribers: Set[Int]): Set[Int] =
    val notifiedUsers = userEventService.getNotifiedUsers(msgid)

    var userRefs = textService.mentions(message)
    userRefs = userRefs.filterNot(p => userService.isIgnoring(p.id, author))

    // оповещение пользователей по тегам
    val userIdListByTags = userTagService.getUserIdListByTags(author, tags)
    val userRefIds = userRefs.view.map(_.id).filterNot(notifiedUsers.contains).toSet

    // Не оповещать пользователей, которые ранее были оповещены через упоминание
    val tagUsers = userIdListByTags.filterNot(u => userRefIds.contains(u) || notifiedUsers.contains(u))

    userEventService.addUserRefEvent(userRefIds, msgid)
    userEventService.addUserTagEvent(tagUsers, msgid)

    // по одному уведомлению на топик: упоминанием или тегом уже оповещены
    val tagUserSet = tagUsers.toSet
    val groupUsers = groupSubscribers.filterNot(u =>
      notifiedUsers.contains(u) || userRefIds.contains(u) || tagUserSet.contains(u))

    userEventService.addGroupEvent(groupUsers.toSeq, msgid)

    userRefIds ++ tagUsers ++ groupUsers
  end sendEvents

  private def modifyTopic(
      newMsg: Topic,
      oldMsg: Topic,
      user: User,
      newTags: Option[Seq[String]],
      newText: MessageText,
      pollVariants: Option[Seq[PollVariant]],
      multiselect: Boolean,
      images: Seq[UploadedImagePreview],
      deleteImages: Seq[Image])(using Transaction): Boolean =
    var editHistoryRecord = EditHistoryRecord(
      msgid = oldMsg.id,
      editor = user.id,
      objectType = EditHistoryObjectTypeEnum.TOPIC)

    val oldText = msgbaseDao.getMessageText(oldMsg.id).text
    // набор изображений до правки: история по нему различает добавленные и удалённые
    val oldImages = imageService.allImagesForTopic(oldMsg)

    var modified = false

    if !(oldText == newText.text) then
      msgbaseDao.updateMessage(oldMsg.id, newText.text)

      editHistoryRecord = editHistoryRecord.copy(oldmessage = Some(oldText))
      modified = true

    // Заголовок в newMsg приходит из формы в raw-виде (как хранится в БД);
    // сравниваем и сохраняем raw, чтобы типографика не «утекала» в БД
    val oldRawTitle = oldMsg.rawTitle

    if !(oldRawTitle == newMsg.rawTitle) then
      topicDao.updateTitle(oldMsg.id, newMsg.rawTitle)

      editHistoryRecord = editHistoryRecord.copy(oldtitle = Some(oldRawTitle))
      modified = true

    if !TopicDao.equalStrings(oldMsg.linktext, newMsg.linktext) then
      topicDao.updateLinktext(oldMsg.id, newMsg.linktext)

      editHistoryRecord = editHistoryRecord.copy(oldlinktext = Some(oldMsg.linktext))
      modified = true

    if !TopicDao.equalStrings(oldMsg.url, newMsg.url) then
      topicDao.updateUrl(oldMsg.id, newMsg.url)

      editHistoryRecord = editHistoryRecord.copy(oldurl = Some(oldMsg.url))
      modified = true

    if oldMsg.minor != newMsg.minor then
      topicDao.setMinor(oldMsg.id, newMsg.minor)

      editHistoryRecord = editHistoryRecord.copy(oldminor = Some(oldMsg.minor))
      modified = true

    newTags.foreach { newTags =>
      val oldTags = topicTagService.getTags(newMsg)
      val modifiedTags = topicTagService.updateTags(newMsg.id, newTags)

      if modifiedTags then
        editHistoryRecord = editHistoryRecord.copy(oldtags = Some(oldTags))
        modified = true
    }

    images.foreach { imagePreview =>
      imageService.saveImage(imagePreview, oldMsg.id)
      editHistoryRecord = editHistoryRecord.copy(oldaddimages = Some(oldImages.map(_.id)))

      modified = true
    }

    deleteImages.foreach { image =>
      imageService.deleteImage(image)
      editHistoryRecord = editHistoryRecord.copy(oldaddimages = Some(oldImages.map(_.id)))

      modified = true
    }

    pollVariants.foreach { newPollVariants =>
      val oldPoll = pollDao.getPollByTopicId(oldMsg.id)

      if pollDao.updatePoll(oldPoll, newPollVariants, multiselect) then
        editHistoryRecord = editHistoryRecord.copy(oldPoll = Some(oldPoll))
        modified = true
    }

    if modified then
      topicDao.updateLastmod(oldMsg.id)
      editHistoryDao.insert(editHistoryRecord)

    modified
  end modifyTopic

  /** Новые (`images`) и удаляемые (`deleteImages`) изображения применяются в одной транзакции с остальными правками и
    * попадают в одну запись истории.
    */
  def updateAndCommit(
      newMsg: Topic,
      oldMsg: Topic,
      user: User,
      newTags: Option[Seq[String]],
      newText: MessageText,
      commit: Boolean,
      publish: Boolean,
      changeGroupId: Option[Int],
      bonus: Int,
      pollVariants: Option[Seq[PollVariant]],
      multiselect: Boolean,
      editorBonus: Map[User, Int],
      images: Seq[UploadedImagePreview],
      deleteImages: Seq[Image]): Boolean =
    val (modified, users) = springDB.localTx {
      val modified = modifyTopic(
        newMsg = newMsg,
        oldMsg = oldMsg,
        user = user,
        newTags = newTags,
        newText = newText,
        pollVariants = pollVariants,
        multiselect = multiselect,
        images = images,
        deleteImages = deleteImages
      )

      val notified =
        if !newMsg.draft && !newMsg.expired then
          val section = sectionService.getSection(oldMsg.sectionId)

          // впервые опубликованный черновик для получателей GROUP — новый топик
          val groupSubscribers =
            if publish then
              topicGroupSubscribers(oldMsg.groupId, oldMsg.authorUserId)
            else
              Set.empty

          if newTags.isDefined && TopicService.sendTagEventsNeeded(section, oldMsg, commit) then
            sendEvents(newText, oldMsg.id, newTags.get, oldMsg.authorUserId, groupSubscribers)
          else
            sendEvents(newText, oldMsg.id, Seq.empty, oldMsg.authorUserId, groupSubscribers)
        else
          Set.empty[Int]

      if publish then
        topicDao.publish(newMsg)

      // группа меняется только вместе с подтверждением
      val movedTo: Option[Group] =
        if commit then
          changeGroupId
            .filter(_ != oldMsg.groupId)
            .map { newGroupId =>
              val newGroup = groupService.getGroup(newGroupId)

              topicDao.changeGroup(oldMsg, newGroupId)

              newGroup
            }
        else
          None

      if commit then
        doCommit(oldMsg, user, bonus, editorBonus)

      val actions: Seq[TopicAction] =
        (
          if modified then
            Seq(TopicAction.Edited)
          else
            Seq.empty
        ) ++ (
          if publish then
            Seq(TopicAction.Published)
          else
            Seq.empty
        ) ++ movedTo.toList.map(movedAction(oldMsg, _)) ++ (
          if commit then
            Seq(TopicAction.Committed(bonus))
          else
            Seq.empty
        )

      // все действия правки — в одном уведомлении автора; черновик — тоже его топик
      val authorNotified = TopicAction
        .describe(actions)
        .exists { message =>
          userEventService.insertTopicActionNotification(oldMsg, user, message)
        }

      (
        modified,
        if authorNotified then
          notified + oldMsg.authorUserId
        else
          notified
      )
    }

    if modified then
      logger.info(s"сообщение ${oldMsg.id} исправлено ${user.nick}")

    if users.nonEmpty then
      RealtimeEventHub.notifyEvents(realtimeHubWS, users)

    if (modified || commit || publish) && !newMsg.draft then
      searchQueueSender.updateMessage(newMsg.id, true)

    modified
  end updateAndCommit

  private def doCommit(msg: Topic, commiter: User, bonus: Int, editorBonus: Map[User, Int])(using Transaction): Unit =
    assert(bonus <= 20 && bonus >= 0, "Некорректное значение bonus")

    if msg.draft then
      topicDao.publish(msg)

    if !topicDao.commit(msg, commiter) then
      throw new UserErrorException("Топик уже подтвержден")

    userService.changeScore(msg.authorUserId, bonus)

    for (key, delta) <- editorBonus do
      userService.changeScore(key.id, delta)

  /** Обработка слотов загрузки изображений формы ([[ImageTopicRequest]]). Свободному слоту может прийти файл или пустая
    * часть; слоты сверх лимита (`imageLimit - currentImageCount`) игнорируются.
    *
    * @param currentImageCount
    *   сколько изображений уже есть у топика и останется после правки: от них отсчитывается лимит слотов
    * @return
    *   превью новых изображений; при этом `form.uploadedImages` перезаписывается — имена всех превью и свободные слоты
    *   до лимита
    */
  def processUploads(form: ImageTopicRequest, group: Group, errors: Errors, currentImageCount: Int = 0)(using
      postingUser: AuthorizedSession): Seq[UploadedImagePreview] =
    val section = sectionService.getSection(group.sectionId)

    val imagesNonNull = Option(form.images).getOrElse(Array.empty[MultipartFile])
    val imagesLimit = Math.max(0, permissionService.imageLimit(section) - currentImageCount)

    val imagePreviews: Seq[UploadedImagePreview] =
      if permissionService.isImagePostingAllowed(section) && addTopicChecker.checkTopicPosting(group).permitted then

        val imagePreviews =
          Option(form.uploadedImages)
            .getOrElse(Array.empty[String])
            .view
            .zipAll(imagesNonNull, null, null)
            .take(imagesLimit)
            .flatMap { case (existing, upload) =>
              imageService.processUpload(Option(existing), upload, errors)
            }
            .toVector

        imagePreviews
      else
        Seq.empty

    form.uploadedImages = (imagePreviews.map(_.mainFile.getName) ++ Vector.fill(imagesLimit - imagePreviews.size)(null))
      .toArray

    if section.imagepost && currentImageCount == 0 && imagePreviews.isEmpty then
      errors.reject(null, "Для этого раздела требуется как минимум одно изображение")

    imagePreviews
  end processUploads

  def getById(id: Int): Topic = topicDao.getById(id)

  def getUncommitedCounts: Seq[(Section, Int)] =
    topicDao
      .getUncommitedCounts
      .view
      .map { p =>
        sectionService.getSection(p._1) -> p._2
      }
      .toVector

  def getUncommitedCount(section: Section): Int = topicDao.getUncommitedCount(section.id)

  /** Перенос для уведомления автора: с разделом и группой топика до и после */
  private def movedAction(oldMsg: Topic, newGroup: Group): TopicAction.Moved =
    val oldGroup = groupService.getGroup(oldMsg.groupId)

    TopicAction.Moved(
      from = TopicAction.place(sectionService.getSection(oldMsg.sectionId).getTitle, oldGroup.title),
      to = TopicAction.place(sectionService.getSection(newGroup.sectionId).getTitle, newGroup.title)
    )

  /** Перенос топика в другую группу. Оповещает автора, если переносил не он.
    */
  def moveTopic(msg: Topic, newGrp: Group, moveBy: User): Unit =
    val authorNotified = springDB.localTx {
      val moved = msg.groupId != newGrp.id

      if moved then
        topicDao.moveTopic(msg, newGrp)

        if !newGrp.linksAllowed then
          val markup = msgbaseDao.getMessageText(msg.id).markup
          val moveInfo = textService.moveInfo(markup, msg.url, msg.linktext, moveBy, msg.groupUrl)
          msgbaseDao.appendMessage(msg.id, moveInfo)

        userEventService.insertTopicActionNotification(msg, moveBy, TopicAction.message(movedAction(msg, newGrp)))
      else
        false
    }

    if authorNotified then
      RealtimeEventHub.notifyEvents(realtimeHubWS, Set(msg.authorUserId))

  /** Отмена подтверждения: топик возвращается в неподтверждённые. Оповещает автора, если отменял не он.
    */
  def uncommit(topic: Topic, uncommitBy: User): Unit =
    val authorNotified = springDB.localTx {
      topicDao.uncommit(topic)

      userEventService.insertTopicActionNotification(topic, uncommitBy, TopicAction.UncommittedMessage)
    }

    if authorNotified then
      RealtimeEventHub.notifyEvents(realtimeHubWS, Set(topic.authorUserId))
end TopicService
