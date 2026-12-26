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

import scala.collection.mutable

import com.github.benmanes.caffeine.cache.{Cache, Caffeine}
import org.springframework.stereotype.Service

import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.site.MessageNotFoundException
import ru.org.linux.topic.Topic
import ru.org.linux.user.User

@Service
class CommentReadService(commentDao: CommentDao, springDB: SpringDB):
  private val cache: Cache[Int, CommentList] = Caffeine.newBuilder().maximumSize(20000).build[Int, CommentList]

  /** Получить объект комментария по идентификационному номеру
    *
    * @param id
    *   идентификационный номер комментария
    * @return
    *   объект комментария
    * @throws MessageNotFoundException
    *   если комментарий не найден
    */
  @throws[MessageNotFoundException]
  def getById(id: Int): Comment = commentDao.getById(id)

  /** Найти объект комментария по идентификационному номеру
    *
    * @param id
    *   идентификационный номер комментария
    * @return
    *   объект комментария или None, если комментария нет
    */
  def findById(id: Int): Option[Comment] = commentDao.findById(id)

  /** Проверка, имеет ли указанный комментарий ответы.
    *
    * Вызывается вне транзакции (UX-проверка в контроллере); атомарная проверка при удалении — в
    * [[ru.org.linux.comment.DeleteService.deleteComment]].
    *
    * @param comment
    *   объект комментария
    * @return
    *   true если есть ответы, иначе false
    */
  def hasAnswers(comment: Comment): Boolean = springDB.localTx(commentDao.getRepliesCount(comment.id) > 0)

  /** Список комментариев топика.
    *
    * @param topic
    *   топик
    * @param showDeleted
    *   вместе с удаленными
    * @return
    *   список комментариев топика
    */
  def getCommentList(topic: Topic, showDeleted: Boolean): CommentList =
    if showDeleted then
      new CommentList(commentDao.getCommentList(topic.id, true).toVector, topic.lastModified.toInstant)
    else
      val commentList = cache.getIfPresent(topic.id)

      if commentList == null || commentList.lastmod.isBefore(topic.lastModified.toInstant) then
        val newList = new CommentList(commentDao.getCommentList(topic.id, false).toVector, topic.lastModified.toInstant)
        cache.put(topic.id, newList)
        newList
      else
        commentList

  /** Получить список последних удалённых комментариев пользователя.
    *
    * @param user
    *   объект пользователя
    * @param offset
    *   сдвиг относительно начала
    * @param limit
    *   сколько комментариев вернуть
    * @return
    *   список удалённых комментариев пользователя
    */
  def getDeletedComments(
      user: User,
      filter: DeletedCommentsFilterEnum,
      offset: Int,
      limit: Int): Seq[CommentsListItem] = commentDao.getDeletedComments(user.id, filter, offset, limit)

  def hasDeletedComments(user: User): Boolean = commentDao.hasDeletedComments(user.id)

  def makeHideSet(comments: CommentList, filterChain: Int, ignoreList: Set[Int]): Set[Int] =
    if filterChain == CommentFilter.FILTER_NONE then
      Set.empty[Int]
    else
      val hideSet = mutable.HashSet.empty[Int]

      /* hide ignored */
      if (filterChain & CommentFilter.FILTER_IGNORED) > 0 && ignoreList.nonEmpty then
        comments.root.hideIgnored(hideSet, ignoreList)

      hideSet.toSet

  def getCommentsSubtree(comments: CommentList, parentId: Int, hideSet: Set[Int]): Seq[Comment] =
    val parentNode = comments.getNode(parentId)

    val childList = new mutable.ArrayBuffer[Comment]()

    parentNode.foreach((comment: Comment) =>
      if !hideSet.contains(comment.id) then
        childList += comment)

    childList.toSeq
end CommentReadService
