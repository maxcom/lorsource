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

import java.sql.Timestamp

import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.SeqHasAsJava

import org.springframework.stereotype.Service

import ru.org.linux.auth.AuthorizedSession
import ru.org.linux.common.DeleteReasons
import ru.org.linux.msgbase.{DeleteInfoDao, InsertDeleteInfo}
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.site.ScriptErrorException
import ru.org.linux.topic.{Topic, TopicAction, TopicDao}
import ru.org.linux.user.{User, UserConstants, UserErrorException, UserEventService, UserService}

@Service
class DeleteService(
    commentDao: CommentDao,
    userService: UserService,
    userEventService: UserEventService,
    deleteInfoDao: DeleteInfoDao,
    commentService: CommentReadService,
    topicDao: TopicDao,
    springDB: SpringDB):
  /** Удаление топика и если удаляет модератор изменить автору score
    *
    * @param topic
    *   удаляемый топик
    * @param reason
    *   причина удаления
    * @param scoreBonus
    *   дельта изменения score автора топика
    * @param selfDelete
    *   самоудаление автором: применяется атомарная проверка отсутствия ответов (stat1=0 внутри UPDATE) — предотвращает
    *   удаление темы, в которую параллельно добавили комментарий
    */
  def deleteTopic(topic: Topic, reason: String, scoreBonus: Int, selfDelete: Boolean = false)(using
      currentUser: AuthorizedSession): Unit =
    springDB.localTx {
      assert(scoreBonus <= 20 && scoreBonus >= 0, "Некорректное значение bonus")
      assert(scoreBonus == 0 || currentUser.moderator, "Только модератор может менять score")

      val deleted = doDeleteTopic(topic, currentUser.user, reason, -scoreBonus, requireNoComments = selfDelete)

      if selfDelete && deleted.isEmpty then
        // уточняем причину отказа: UPDATE пуст либо из-за параллельного ответа (stat1 != 0),
        // либо из-за предиката NOT deleted — тему уже удалил кто-то другой
        val alreadyDeleted = topicDao.findById(topic.id).forall(_.deleted)

        if alreadyDeleted then
          throw new UserErrorException("Сообщение уже удалено")
        else
          throw new UserErrorException("Нельзя удалить сообщение с ответами")

      deleted.foreach { info =>
        deleteInfoDao.insert(info)

        userEventService.processTopicDeleted(Seq(topic.id))
        userEventService.insertTopicDeleteNotification(topic, info)
      }
    }

  /** Удаляет один комментарий
    *
    * @param comment
    *   удаляемый комментарий
    * @param reason
    *   причина удаления
    * @param scoreBonus
    *   сколько шкворца снять
    * @param checkForReply
    *   производить ли проверку на ответы
    * @throws ScriptErrorException
    *   генерируем исключение если на комментарий есть ответы
    */
  def deleteComment(comment: Comment, reason: String, scoreBonus: Int, checkForReply: Boolean)(using
      currentUser: AuthorizedSession): Boolean =
    springDB.localTx {
      assert(scoreBonus == 0 || currentUser.moderator, "Только модератор может менять score")
      assert(checkForReply || currentUser.moderator, "Только модератор может удалять без ответов")

      if checkForReply then
        // блокируем строку комментария (FOR UPDATE конфликтует с FOR KEY SHARE от FK вставки ответа),
        // чтобы параллельная вставка ответа не прошла между проверкой и удалением
        commentDao.lockForUpdate(comment.id)

        if commentDao.getRepliesCount(comment.id) != 0 then
          throw new ScriptErrorException("Нельзя удалить комментарий с ответами")

      val deleted = doDeleteCommentWithScore(comment, -scoreBonus, reason, deleteBy = currentUser.user)

      deleted.foreach { info =>
        deleteInfoDao.insert(info)

        commentDao.updateStatsAfterDelete(comment.id, 1, scoreLossDelta(comment.userid, info.bonus))
        userEventService.processCommentsDeleted(Seq(comment.id))
        userEventService.insertCommentDeleteNotification(comment, info)
      }

      deleted.isDefined
    }

  /** Удаление комментария с ответами.
    *
    * @param comment
    *   удаляемый комментарий
    * @param scoreBonus
    *   сколько снять скора у автора комментария
    * @return
    *   список идентификационных номеров удалённых комментариев
    */
  def deleteCommentWithReplys(topic: Topic, comment: Comment, reason: String, scoreBonus: Int)(using
      currentUser: AuthorizedSession): Seq[Int] =
    springDB.localTx {
      assert(currentUser.moderator, "Только модератор может удалять с ответами")

      val commentList = commentService.getCommentList(topic, showDeleted = false)

      val node = commentList.getNode(comment.id)

      val replys = DeleteService.getAllReplys(node, 0)

      deleteReplys(comment, reason, replys, currentUser.user, -scoreBonus, notifyReplys = !topic.expired)
    }

  /** Удаление топиков, сообщений по ip и за определенный период времени, те комментарии на которые существуют ответы
    * пропускаем
    *
    * @param ip
    *   ip для которых удаляем сообщения (не проверяется на корректность)
    * @param timeDelta
    *   врменной промежуток удаления (не проверяется на корректность)
    * @param reason
    *   причина удаления, которая будет вписана для удаляемых топиков
    * @return
    *   список id удаленных сообщений
    */
  def deleteByIPAddress(ip: String, timeDelta: Timestamp, reason: String)(using
      currentUser: AuthorizedSession): DeleteCommentResult =
    springDB.localTx {
      assert(currentUser.moderator, "Только модератор может выполнять массовое удаление")

      val topics = topicDao.getAllByIPForUpdate(ip, timeDelta)
      val comments = commentDao.getCommentsByIPAddressForUpdate(ip, timeDelta)

      massDelete(currentUser.user, topics, comments, reason)
    }

  /** Блокировка и массивное удаление всех топиков и комментариев пользователя со всеми ответами на комментарии
    *
    * @param user
    *   пользователь для экзекуции
    * @param currentUser
    *   экзекутор-модератор
    * @param reason
    *   причина блокировки
    * @return
    *   список удаленных комментариев
    */
  def deleteAllAndBlock(user: User, reason: String)(using currentUser: AuthorizedSession): DeleteCommentResult =
    val result = springDB.localTx {
      assert(currentUser.moderator, "Только модератор может выполнять массовое удаление")

      userService.block(user, currentUser.user, reason)

      val topics = topicDao.getUserTopicForUpdate(user)
      val comments = commentDao.getAllByUserForUpdate(user)

      massDelete(
        currentUser.user,
        topics,
        comments,
        "Блокировка пользователя с удалением сообщений",
        notifyUser = false)
    }

    userService.invalidateCache(user)

    result
  end deleteAllAndBlock

  def undeleteComment(comment: Comment)(using currentUser: AuthorizedSession): Unit =
    springDB.localTx {
      assert(currentUser.moderator, "Только модератор может восстанавливать")

      val deleteInfo = deleteInfoDao.getDeleteInfo(comment.id, true)

      deleteInfo.foreach { info =>
        if info.getBonus != 0 then
          userService.changeScore(comment.userid, -info.getBonus)
      }

      // восстановление возвращает вклад штрафов в topics.score_loss
      val scoreLossRestore = -deleteInfo.fold(0)(info => scoreLossDelta(comment.userid, info.getBonus))

      commentDao.undeleteComment(comment)
      deleteInfoDao.delete(comment.id)
      topicDao.updateLastmod(comment.topicId, scoreLossRestore)
    }

  /** Восстанавливает удалённый топик.
    *
    * @return
    *   уведомлён ли автор топика о восстановлении
    */
  def undeleteTopic(topic: Topic)(using currentUser: AuthorizedSession): Boolean =
    springDB.localTx {
      assert(currentUser.moderator, "Только модератор может восстанавливать")

      val deleteInfo = deleteInfoDao.getDeleteInfo(topic.id, true)

      deleteInfo.foreach { info =>
        if info.getBonus != 0 then
          userService.changeScore(topic.authorUserId, -info.getBonus)
      }

      topicDao.undelete(topic)
      deleteInfoDao.delete(topic.id)

      userEventService.insertTopicActionNotification(topic, currentUser.user, TopicAction.UndeletedMessage)
    }

  /** Приращение topics.score_loss при удалении комментария с данным штрафом (анонимные авторы не учитываются, как и в
    * бывшем запросе DeleteInfoDao.scoreLoss).
    */
  private def scoreLossDelta(userid: Int, bonus: Int): Int =
    if userid != UserConstants.ANONYMOUS_ID && bonus != 0 then
      -bonus
    else
      0

  /** Удалить комментарий и сменить score автору.
    *
    * @param comment
    *   удаляемый комментарий
    * @param scoreBonus
    *   сколько снять скора у автора комментария
    * @return
    *   DeleteInfo, который потом надо вставить в БД
    */
  private def doDeleteCommentWithScore(comment: Comment, scoreBonus: Int, reason: String, deleteBy: User)(using
      Transaction): Option[InsertDeleteInfo] =
    assert(scoreBonus <= 0, s"Score bonus '$scoreBonus' on delete must be non-positive")

    val deleted = commentDao.deleteComment(comment.id)

    val effectiveBonus =
      if scoreBonus != 0 && comment.userid != UserConstants.ANONYMOUS_ID &&
        userService.getUserCached(comment.userid).isFrozen
      then
        0
      else
        scoreBonus

    if deleted && effectiveBonus != 0 then
      userService.changeScore(comment.userid, effectiveBonus)

    if deleted then
      Some(InsertDeleteInfo(comment.id, reason, effectiveBonus, deleteBy))
    else
      None
  end doDeleteCommentWithScore

  /** Удалить комментарий и сменить score автору.
    *
    * @param commentId
    *   удаляемый комментарий
    * @return
    *   DeleteInfo, rоторый потом надо вставить в БД
    */
  private def doDeleteComment(commentId: Int, reason: String, deleteBy: User)(using
      Transaction): Option[InsertDeleteInfo] =
    val deleted = commentDao.deleteComment(commentId)

    if deleted then
      Some(InsertDeleteInfo(commentId, reason, 0, deleteBy))
    else
      None

  /** Удалить рекурсивно ответы на комментарий
    *
    * @param replys
    *   список ответов
    * @param user
    *   пользователь, удаляющий комментарий
    * @param rootBonus
    *   сколько снять скора у автора корневого комментария
    * @return
    *   список идентификационных номеров удалённых комментариев
    */
  private def deleteReplys(
      root: Comment,
      rootReason: String,
      replys: Seq[DeleteService.CommentAndDepth],
      user: User,
      rootBonus: Int,
      notifyReplys: Boolean)(using Transaction): Seq[Int] =
    val score = rootBonus < -2

    val deleteInfos = new ArrayBuffer[InsertDeleteInfo](initialSize = replys.size)
    var lossDelta = 0

    for cur <- replys do
      val child = cur.comment
      val (bonus, reason) = DeleteReasons.replyBonusAndReason(score, cur.depth)

      val del = doDeleteCommentWithScore(child, bonus, reason, user)

      del.foreach { info =>
        deleteInfos.addOne(info)
        lossDelta += scoreLossDelta(child.userid, info.bonus)

        if notifyReplys then
          userEventService.insertCommentDeleteNotification(child, info)
      }

    val deletedMain = doDeleteCommentWithScore(root, rootBonus, rootReason, user)

    deletedMain.foreach { info =>
      deleteInfos.addOne(info)
      lossDelta += scoreLossDelta(root.userid, info.bonus)
      userEventService.insertCommentDeleteNotification(root, info)
    }

    if deleteInfos.nonEmpty then
      deleteInfoDao.insert(deleteInfos.toSeq)

      commentDao.updateStatsAfterDelete(root.id, deleteInfos.size, lossDelta)

    val deletedComments = deleteInfos.map(_.msgid).toVector

    userEventService.processCommentsDeleted(deletedComments)

    deletedComments
  end deleteReplys

  private def doDeleteTopic(topic: Topic, moderator: User, reason: String, scoreBonus: Int, requireNoComments: Boolean)(
      using Transaction): Option[InsertDeleteInfo] =
    assert(scoreBonus <= 0, s"Score bonus '$scoreBonus' on delete must be non-positive")

    val deleted = topicDao.delete(topic.id, requireNoComments)

    if deleted then
      val effectiveBonus =
        if scoreBonus != 0 && topic.authorUserId != UserConstants.ANONYMOUS_ID &&
          userService.getUserCached(topic.authorUserId).isFrozen
        then
          0
        else
          scoreBonus

      if effectiveBonus != 0 then
        userService.changeScore(topic.authorUserId, effectiveBonus)

      Some(InsertDeleteInfo(topic.id, reason, effectiveBonus, moderator))
    else
      None
  end doDeleteTopic

  private def massDelete(
      moderator: User,
      topics: Seq[Int],
      comments: Seq[Int],
      reason: String,
      notifyUser: Boolean = true)(using Transaction): DeleteCommentResult =
    // deleteTopics
    val deletedTopicsBuilder = Vector.newBuilder[InsertDeleteInfo]

    for mid <- topics do
      val deleted = topicDao.delete(mid)

      if deleted then
        val info = InsertDeleteInfo(mid, reason, 0, moderator)
        deletedTopicsBuilder.addOne(info)

    val deletedTopics = deletedTopicsBuilder.result()

    userEventService.processTopicDeleted(deletedTopics.map(_.msgid))

    // delete comments
    val skippedComments = new ArrayBuffer[Int]
    val deletedComments = new ArrayBuffer[InsertDeleteInfo]

    for msgid <- comments do
      if commentDao.getRepliesCount(msgid) == 0 then
        val deleted = doDeleteComment(msgid, reason, moderator)

        deleted.foreach { info =>
          commentDao.updateStatsAfterDelete(msgid, 1)
          deletedComments.addOne(info)
        }
      else
        skippedComments.addOne(msgid)

    val deletedCommentIds = deletedComments.map(_.msgid).toVector

    userEventService.processCommentsDeleted(deletedCommentIds)

    // common
    val allDeleted = deletedComments.toSeq ++ deletedTopics
    deleteInfoDao.insert(allDeleted)

    if notifyUser then
      userEventService.insertTopicMassDeleteNotifications(deletedTopics.map(_.msgid), reason, moderator)
      userEventService.insertCommentMassDeleteNotifications(deletedCommentIds, reason, moderator)

    new DeleteCommentResult(
      deletedTopics.view.map(_.msgid).map(Integer.valueOf).toVector.asJava,
      deletedCommentIds.map(Integer.valueOf).asJava,
      skippedComments.map(Integer.valueOf).asJava
    )
  end massDelete
end DeleteService

object DeleteService:
  private def getAllReplys(node: CommentNode, depth: Int): Seq[CommentAndDepth] =
    node
      .childNodes
      .view
      .flatMap { r =>
        getAllReplys(r, depth + 1) :+ CommentAndDepth(r.comment, depth)
      }
      .toVector

  private case class CommentAndDepth(comment: Comment, depth: Int)
