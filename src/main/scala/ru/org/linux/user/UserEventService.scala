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
import java.util

import scala.jdk.CollectionConverters.*

import com.typesafe.scalalogging.StrictLogging
import org.springframework.stereotype.Service

import ru.org.linux.comment.Comment
import ru.org.linux.msgbase.InsertDeleteInfo
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.topic.Topic
import ru.org.linux.user.UserConstants
import ru.org.linux.user.UserEventFilterEnum.*

@Service
class UserEventService(userEventDao: UserEventDao, userService: UserService, springDB: SpringDB) extends StrictLogging:
  /** Добавление уведомления об упоминании пользователей в комментарии.
    *
    * @param users
    *   список пользователей. которых надо оповестить
    * @param topicId
    *   идентификационный номер топика
    * @param commentId
    *   идентификационный номер комментария
    */
  def addUserRefEvent(users: collection.Set[User], topicId: Int, commentId: Int): Unit =
    for user <- users do
      userEventDao.addEvent(REFERENCE.getType, user.id, isPrivate = false, Some(topicId), Some(commentId), None)

  /** Добавление уведомления об упоминании пользователей в топике.
    *
    * @param users
    *   список пользователей. которых надо оповестить
    * @param topicId
    *   идентификационный номер топика
    */
  def addUserRefEvent(users: Set[Int], topicId: Int): Unit = addTopicEvent(REFERENCE, users, topicId)

  def getNotifiedUsers(topicId: Int): util.Set[Integer] = userEventDao.getNotifiedUsers(topicId).toSet.asJava

  /** Пользователи, уже уведомлённые об упоминании в комментарии */
  def getCommentNotifiedUsers(commentId: Int): Set[Int] = userEventDao.getCommentNotifiedUsers(commentId).toSet

  /** Добавление уведомления об ответе на сообщение пользователя.
    */
  def addReplyEvent(parentAuthor: User, topicId: Int, commentId: Int)(using Transaction): Unit =
    userEventDao.addEvent(ANSWERS.getType, parentAuthor.id, isPrivate = false, Some(topicId), Some(commentId), None)

  /** Добавление уведомления о назначении тега сообщению.
    *
    * @param userIdList
    *   список ID пользователей, которых надо оповестить
    * @param topicId
    *   идентификационный номер топика
    */
  def addUserTagEvent(userIdList: Seq[Int], topicId: Int): Unit = addTopicEvent(TAG, userIdList, topicId)

  /** Добавление уведомления о новом топике группы (форума).
    *
    * @param userIdList
    *   список ID пользователей, которых надо оповестить
    * @param topicId
    *   идентификационный номер топика
    */
  def addGroupEvent(userIdList: Seq[Int], topicId: Int): Unit = addTopicEvent(GROUP, userIdList, topicId)

  /** Уведомление о топике (REF, TAG, GROUP): получатели запоминаются за топиком в topic_users_notified, поэтому
    * повторно по этому топику не оповещаются.
    *
    * @param eventType
    *   тип уведомления
    * @param users
    *   список ID пользователей, которых надо оповестить
    * @param topicId
    *   идентификационный номер топика
    */
  private def addTopicEvent(eventType: UserEventFilterEnum, users: Iterable[Int], topicId: Int): Unit =
    springDB.localTx {
      userEventDao.insertTopicNotification(topicId, users)

      users.foreach { userId =>
        userEventDao.addEvent(eventType.getType, userId, isPrivate = false, Some(topicId), None, None)
      }
    }

  def addWarningEvent(
      author: User,
      users: Seq[User],
      topic: Topic,
      comment: Option[Comment],
      message: String,
      warningId: Int): Unit =
    for user <- users do
      userEventDao.addEvent(
        eventType = WARNING.getType,
        userId = user.id,
        isPrivate = true,
        topicId = Some(topic.id),
        commentId = comment.map(_.id),
        message = Some(message),
        originUser = Some(author.id),
        warningId = Some(warningId)
      )

  /** Очистка старых уведомлений пользователей.
    *
    * @param maxEventsPerUser
    *   максимальное количество уведомлений для одного пользователя
    */
  def cleanupOldEvents(maxEventsPerUser: Int): Unit =
    val oldEventsList = userEventDao.getUserIdListByOldEvents(maxEventsPerUser)

    oldEventsList
      .asScala
      .foreach { userId =>
        logger.info(s"Cleaning up events for userid=$userId")
        springDB.localTx {
          userEventDao.cleanupOldEvents(userId, maxEventsPerUser)
        }
      }

    val deleted = springDB.localTx {
      userEventDao.dropBannedUserEvents()
    }

    if deleted != 0 then
      logger.info(s"Deleted $deleted abandoned events")

    val deletedOld = springDB.localTx {
      userEventDao.dropOldEvents()
    }

    if deletedOld != 0 then
      logger.info(s"Deleted $deletedOld events older than 10 years")
  end cleanupOldEvents

  /** Получить список уведомлений для пользователя.
    *
    * @param user
    *   пользователь
    * @param showPrivate
    *   включать ли приватные
    * @param topics
    *   кол-во уведомлений
    * @param offset
    *   сдвиг относительно начала
    * @param eventFilter
    *   тип уведомлений
    * @return
    *   список уведомлений
    */
  def getUserEvents(
      user: User,
      showPrivate: Boolean,
      topics: Int,
      offset: Int,
      eventFilter: UserEventFilterEnum): Seq[UserEvent] =
    userEventDao.getRepliesForUser(user.id, showPrivate, topics, offset, eventFilter)

  def getEvent(id: Int): Option[UserEvent] = userEventDao.getEvent(id)

  /** Сброс уведомлений.
    *
    * @param user
    *   пользователь которому сбрасываем
    */
  def resetUnreadEvents(user: User, topId: Int, eventType: Option[UserEventFilterEnum] = None): Unit =
    springDB.localTx {
      userEventDao.resetUnreadEvents(user.id, topId, eventType)
    }
  def resetSingleEvent(user: User, eventId: Int): Unit =
    springDB.localTx {
      userEventDao.resetSingle(user.id, eventId)
    }
  def resetUnreadEvents(user: User, topId: Int, topicId: Int, eventType: UserEventFilterEnum): Unit =
    springDB.localTx {
      userEventDao.resetUnreadEvents(user.id, topId, topicId, eventType)
    }
  def resetUnreadReactionGroup(user: User, firstEventId: Int, lastEventId: Int, topicId: Int, commentId: Int): Unit =
    springDB.localTx {
      userEventDao.resetUnreadReactionGroup(user.id, firstEventId, lastEventId, topicId, commentId)
    }

  /** Удаление уведомлений, относящихся к удаленным топикам
    *
    * @param msgids
    *   идентификаторы топиков
    */
  def processTopicDeleted(msgids: Seq[Int]): Unit =
    springDB.localTx {
      userEventDao.recalcEventCount(userEventDao.deleteTopicEvents(msgids))
    }

  /** Удаление уведомлений, относящихся к удаленным комментариям
    *
    * @param msgids
    *   идентификаторы комментариев
    */
  def processCommentsDeleted(msgids: Seq[Int]): Seq[Int] =
    springDB.localTx {
      val users = userEventDao.deleteCommentEvents(msgids)

      userEventDao.recalcEventCount(users)

      users
    }

  def insertCommentWatchNotification(comment: Comment, parentComment: Option[Comment], commentId: Int)(using
      Transaction): Seq[Int] = userEventDao.insertCommentWatchNotification(comment, parentComment, commentId)

  def getEventTypes(user: User): Seq[UserEventFilterEnum] =
    val unsorted = userEventDao.getEventTypes(user.id).toSet

    if unsorted.sizeIs > 1 then
      UserEventFilterEnum.values.view.filter(v => v == UserEventFilterEnum.ALL || unsorted(v)).toSeq
    else
      Seq.empty

  def insertTopicDeleteNotification(topic: Topic, info: InsertDeleteInfo): Unit =
    assert(topic.id == info.msgid)

    if info.deleteUser.id != topic.authorUserId && topic.authorUserId != UserConstants.ANONYMOUS_ID &&
      !userService.getUserCached(topic.authorUserId).isFrozen
    then
      userEventDao.addEvent(
        eventType = DELETED.getType,
        userId = topic.authorUserId,
        isPrivate = true,
        topicId = Some(topic.id),
        commentId = None,
        message = Some(info.reason))

  def insertCommentDeleteNotification(comment: Comment, info: InsertDeleteInfo): Unit =
    assert(comment.id == info.msgid)

    if info.deleteUser.id != comment.userid && comment.userid != UserConstants.ANONYMOUS_ID &&
      !userService.getUserCached(comment.userid).isFrozen
    then
      userEventDao.addEvent(
        eventType = DELETED.getType,
        userId = comment.userid,
        isPrivate = true,
        topicId = Some(comment.topicId),
        commentId = Some(comment.id),
        message = Some(info.reason))

  def insertTopicMassDeleteNotifications(topicsIds: Seq[Int], reason: String, deletedBy: User): Unit =
    if topicsIds.nonEmpty then
      userEventDao.insertTopicMassDeleteNotifications(topicsIds, reason, deletedBy.id)

  def insertCommentMassDeleteNotifications(commentIds: Seq[Int], reason: String, deletedBy: User): Unit =
    if commentIds.nonEmpty then
      userEventDao.insertCommentMassDeleteNotifications(commentIds, reason, deletedBy.id)

  /** Уведомление автору топика о действии с ним другого пользователя: правке, подтверждении, переносе, восстановлении.
    *
    * О собственных действиях автор не оповещается; анонимному и замороженному автору уведомление не нужно — как и об
    * удалении. Приватное: иначе через ленту уведомлений станут видны заголовки ещё не подтверждённых топиков.
    *
    * @param topic
    *   топик
    * @param actionBy
    *   пользователь, сделавший действие
    * @param message
    *   что произошло с топиком
    * @return
    *   отправлено ли уведомление
    */
  def insertTopicActionNotification(topic: Topic, actionBy: User, message: String): Boolean =
    val notify =
      actionBy.id != topic.authorUserId && topic.authorUserId != UserConstants.ANONYMOUS_ID &&
        !userService.getUserCached(topic.authorUserId).isFrozen

    if notify then
      userEventDao.addEvent(
        eventType = TOPIC.getType,
        userId = topic.authorUserId,
        isPrivate = true,
        topicId = Some(topic.id),
        commentId = None,
        message = Some(message),
        originUser = Some(actionBy.id)
      )

    notify
end UserEventService
