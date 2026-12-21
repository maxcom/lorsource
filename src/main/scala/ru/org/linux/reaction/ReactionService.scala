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
package ru.org.linux.reaction

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.ZoneId
import java.util.Date

import scala.beans.{BeanProperty, BooleanBeanProperty}
import scala.collection.immutable.TreeMap
import scala.jdk.CollectionConverters.*

import org.apache.pekko.actor.typed.ActorRef
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service

import ru.org.linux.auth.AnySession
import ru.org.linux.comment.Comment
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.reaction.PreparedReactions.allZeros
import ru.org.linux.reaction.ReactionService.DefinedReactions
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.section.Section
import ru.org.linux.site.DateFormats
import ru.org.linux.topic.{Topic, TopicDao}
import ru.org.linux.user.*

case class PreparedReaction(
    @BeanProperty
    count: Int,
    @BeanProperty
    topUsers: java.util.List[User],
    @BooleanBeanProperty
    hasMore: Boolean,
    @BooleanBeanProperty
    clicked: Boolean,
    @BeanProperty
    description: String)

case class PreparedReactions(
    reactions: Map[String, PreparedReaction],
    @BooleanBeanProperty
    allowInteract: Boolean):
  // used in jsp
  def getMap: java.util.Map[String, PreparedReaction] = reactions.asJava

  // empty is a keyword in jsp
  // used in jsp
  def isEmptyMap: Boolean = !reactions.exists(_._2.count > 0)

  // used in jsp
  def isTotal: Boolean = reactions.forall(_._2.count > 0)

case class ReactionListItem(
    @BeanProperty
    user: User,
    @BeanProperty
    reaction: String,
    date: Option[Date]):
  // for jsp
  def dateFormatted(tz: ZoneId): String = date.map(d => DateFormats.formatDefault(tz, d)).getOrElse("")

case class PreparedReactionList(reactions: Seq[ReactionListItem]):
  // used in jsp
  def getList: java.util.List[ReactionListItem] = reactions.asJava

object PreparedReactions:
  val emptyDisabled: PreparedReactions = PreparedReactions(Map.empty, allowInteract = false)

  val allZeros: Map[String, PreparedReaction] =
    DefinedReactions
      .view
      .map { case (r, d) =>
        r -> PreparedReaction(0, Seq.empty.asJava, hasMore = false, clicked = false, description = d)
      }
      .to(TreeMap)

case class PreparedReactionView(
    @BeanProperty
    item: ReactionsLogItem,
    @BeanProperty
    title: String,
    @BeanProperty
    targetUser: User,
    @BeanProperty
    textPreview: String,
    sectionId: Int,
    groupUrlName: String):
  def getLink: String =
    val topicLink: String =
      Section.getSectionLink(sectionId) + URLEncoder.encode(groupUrlName, StandardCharsets.UTF_8) + '/' + item.topicId

    item.commentId match
      case Some(commentId) =>
        topicLink + "?cid=" + commentId
      case None =>
        topicLink

  def isComment: Boolean = item.commentId.isDefined
end PreparedReactionView

object ReactionService:
  val ReactionsLimit = 5 // per 10 minutes

  // beer: "\uD83C\uDF7A" (fix sort order)
  val DefinedReactions: Map[String, String] =
    Map(
      "\uD83D\uDC4D" -> "большой палец вверх",
      "\uD83D\uDC4E" -> "большой палец вниз",
      "\uD83D\uDE0A" -> "улыбающееся лицо",
      "\uD83D\uDE31" -> "лицо, кричащее от страха",
      "\uD83E\uDD26" -> "facepalm",
      "\uD83D\uDD25" -> "огонь",
      "\uD83E\uDD14" -> "задумчивое лицо",
      "\uD83E\uDD21" -> "клоунада",
      "\u2615\u2615" -> "два чая этому господину!",
      "\uD83E\uDE97" -> "боян!!!1111",
      "\uD83D\uDE22" -> "грусть-печаль",
      "\uD83D\uDEAE" -> "не нужно!",
      "\uD83C\uDF89" -> "хлопушка",
      "\uD83E\uDD2C" -> "нет слов!"
    )

  val AllowedReactions: Set[String] = DefinedReactions.keySet
end ReactionService

@Service
class ReactionService(
    userService: UserService,
    reactionDao: ReactionDao,
    topicDao: TopicDao,
    userEventDao: UserEventDao,
    @Qualifier("realtimeHubWS")
    realtimeHubWS: ActorRef[RealtimeEventHub.Protocol],
    ignoreListDao: IgnoreListDao,
    profileDao: ProfileDao,
    msgbaseDao: MsgbaseDao,
    textService: MessageTextService,
    springDB: SpringDB):
  def allowInteract(currentUser: Option[User], topic: Topic, comment: Option[Comment]): Boolean =
    val authorId = comment.map(_.userid).getOrElse(topic.authorUserId)

    currentUser.isDefined && !currentUser.exists(_.isFrozen) && !topic.deleted && !topic.draft && !topic.expired &&
    comment.forall(!_.deleted) && currentUser.forall(_.id != authorId) &&
    (comment.isEmpty || !topic.isCommentsHidden)

  def prepareReactionList(
      reactions: Reactions,
      reactionsLog: Seq[ReactionsLogItem],
      ignoreList: Set[Int]): PreparedReactionList =
    val log = reactionsLog.view.map(r => r.originUserId -> r.setDate).toMap

    val epoch = new Date(0)

    PreparedReactionList(
      (reactions.reactions -- ignoreList)
        .map { r =>
          ReactionListItem(userService.getUserCached(r._1), r._2, log.get(r._1))
        }
        .toSeq
        .sortBy(_.date.getOrElse(epoch)))

  def prepare(reactions: Reactions, ignoreList: Set[Int], topic: Topic, comment: Option[Comment])(using
      session: AnySession): PreparedReactions =
    PreparedReactions(
      allZeros ++
        reactions
          .reactions
          .groupMap(_._2)(_._1)
          .view
          .map { case (r, userIds) =>
            val userIdsSet = userIds.toSet

            val filteredUserIds = userIdsSet -- ignoreList
            val users = userService.getUsersCached(filteredUserIds)
            val clicked = session.userOpt.map(_.id).exists(userIdsSet.contains)

            r ->
              PreparedReaction(
                filteredUserIds.size,
                users.sortBy(-_.getScore).take(3).asJava,
                hasMore = users.sizeIs > 3,
                clicked = clicked,
                DefinedReactions.getOrElse(r, r))
          },
      allowInteract = allowInteract(session.userOpt, topic, comment)
    )

  private def isNotificationsEnabledFor(userId: Int): Boolean = profileDao.readProfile(userId).reactionNotification

  def setCommentReaction(topic: Topic, comment: Comment, user: User, reaction: String, set: Boolean): Int =
    val r = springDB.localTx {
      if set then
        reactionDao.checkRateLimit(user)

      val newCount = reactionDao.setCommentReaction(comment, user, reaction, set)

      topicDao.updateLastmod(comment.topicId)

      if set then
        val authorsIgnoreList = ignoreListDao.get(comment.userid)

        if !authorsIgnoreList.contains(user.id) && comment.userid != UserConstants.ANONYMOUS_ID &&
          isNotificationsEnabledFor(comment.userid)
        then
          userEventDao.insertReactionNotification(user, topic, Some(comment))
      else
        userEventDao.deleteUnreadReactionNotification(user, topic, Some(comment))

      newCount
    }

    realtimeHubWS ! RealtimeEventHub.RefreshEvents(Set(comment.userid))

    r
  end setCommentReaction

  def setTopicReaction(topic: Topic, user: User, reaction: String, set: Boolean): Int =
    val r = springDB.localTx {
      if set then
        reactionDao.checkRateLimit(user)

      val newCount = reactionDao.setTopicReaction(topic, user, reaction, set)

      topicDao.updateLastmod(topic.id)

      if set then
        val authorsIgnoreList = ignoreListDao.get(topic.authorUserId)

        if !authorsIgnoreList.contains(user.id) && topic.authorUserId != UserConstants.ANONYMOUS_ID &&
          isNotificationsEnabledFor(topic.authorUserId)
        then
          userEventDao.insertReactionNotification(user, topic, None)
      else
        userEventDao.deleteUnreadReactionNotification(user, topic, None)

      newCount
    }

    realtimeHubWS ! RealtimeEventHub.RefreshEvents(Set(topic.authorUserId))

    r
  end setTopicReaction

  def getReactionsView(
      originUser: User,
      offset: Int,
      size: Int,
      modeTo: Boolean,
      allowDeleted: Boolean): Seq[PreparedReactionView] =
    val items = reactionDao.getReactionsView(originUser, offset, size, modeTo, allowDeleted)
    val textIds = items.view.map(_.item).map(i => i.commentId.getOrElse(i.topicId)).distinct.toSeq
    val targetUserIds = items.view.map(_.targetUserId).distinct.toSeq

    val texts: Map[Int, MessageText] = msgbaseDao.getMessageText(textIds)
    val targetUsers: Map[Int, User] = userService.getUsersCached(targetUserIds).view.map(u => u.id -> u).toMap

    items.map { item =>
      val plainText = textService.extractPlainText(texts(item.item.commentId.getOrElse(item.item.topicId)))
      val textPreview = MessageTextService.trimPlainText(plainText, 250, encodeHtml = false)

      PreparedReactionView(
        item = item.item,
        title = item.title,
        targetUser = targetUsers(item.targetUserId),
        textPreview = textPreview,
        sectionId = item.sectionId,
        groupUrlName = item.groupUrlName
      )
    }
  end getReactionsView
end ReactionService

class ReactionRateLimitException extends RuntimeException
