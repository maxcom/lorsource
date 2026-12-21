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

import org.springframework.stereotype.Service

import ru.org.linux.group.GroupService
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.{DeleteInfoDao, MsgbaseDao}
import ru.org.linux.reaction.ReactionListItem
import ru.org.linux.section.SectionService
import ru.org.linux.topic.TopicTagService

@Service
class UserEventPrepareService(
    msgbaseDao: MsgbaseDao,
    messageTextService: MessageTextService,
    userService: UserService,
    deleteInfoDao: DeleteInfoDao,
    sectionService: SectionService,
    groupService: GroupService,
    tagService: TopicTagService):
  /** @param events
    *   список событий
    * @param withText
    *   возвращать ли отрендеренное содержимое уведомлений (используется только для RSS)
    */
  def prepareSimple(events: Seq[UserEvent], withText: Boolean): Seq[PreparedUserEvent] =
    val userIds = (events.map(_.commentAuthor) ++ events.map(_.topicAuthor) ++ events.map(_.originUserId)).filter(
      _ != 0)
    val users = userService.getUsersCachedMap(userIds)

    val tags = tagService.tagRefs(events.map(_.topicId).distinct).view.mapValues(_.map(_.name)).toMap

    events.view.map(event => prepare(event, withText, users, tags)).toSeq

  private def prepare(
      event: UserEvent,
      withText: Boolean,
      users: Map[Int, User],
      tags: Map[Int, Seq[String]]): PreparedUserEvent =
    val msgid =
      if event.isComment then
        event.cid
      else
        event.topicId

    val text =
      if withText then
        val messageText = msgbaseDao.getMessageText(msgid)

        Some(messageTextService.renderTextRSS(messageText))
      else
        None

    val commentAuthor =
      if event.isComment then
        users.get(event.commentAuthor)
      else
        None

    val originAuthor =
      if event.originUserId != 0 then
        users.get(event.originUserId)
      else
        None

    val group = groupService.getGroup(event.groupId)

    val topicAuthor = users(event.topicAuthor)

    val reactions =
      if event.eventType == UserEventFilterEnum.REACTION then
        originAuthor
          .map { u =>
            Seq(ReactionListItem(u, event.reaction, None))
          }
          .getOrElse(Seq.empty)
      else
        Seq.empty

    PreparedUserEvent(
      event = event,
      messageText = text,
      author = originAuthor.orElse(commentAuthor).getOrElse(topicAuthor),
      bonus = loadBonus(event),
      section = sectionService.getSection(group.sectionId),
      group = group,
      tags = tags.getOrElse(event.topicId, Seq.empty).take(TopicTagService.MaxTagsInTitle),
      lastId = event.id,
      date = event.eventDate,
      commentId = event.cid,
      authors = Set(commentAuthor.getOrElse(topicAuthor)),
      reactions = reactions
    )
  end prepare

  private def loadBonus(event: UserEvent): Option[Int] =
    (
      if "DEL" == event.eventType.getType then
        val msgid =
          if event.isComment then
            event.cid
          else
            event.topicId

        deleteInfoDao.getDeleteInfo(msgid)
      else
        None
    )
    .map(_.getBonus)

  private def groupFavorites(
      toGroup: Seq[UserEvent],
      users: Map[Int, User],
      tags: Map[Int, Seq[String]]): Iterable[PreparedUserEvent] =
    // grouped by (topicId, unread)
    val grouped =
      toGroup.foldRight(Map.empty[(Int, Boolean), PreparedUserEvent]) { case (event, acc) =>
        acc.updatedWith((event.topicId, event.unread)) {
          case None =>
            val commentAuthor =
              if event.isComment then
                users.get(event.commentAuthor)
              else
                None

            val group = groupService.getGroup(event.groupId)

            val topicAuthor = users(event.topicAuthor)

            val originAuthor =
              if event.originUserId != 0 then
                users.get(event.originUserId)
              else
                None

            Some(
              PreparedUserEvent(
                event = event,
                messageText = None,
                author = originAuthor.orElse(commentAuthor).getOrElse(topicAuthor),
                bonus = loadBonus(event),
                section = sectionService.getSection(group.sectionId),
                group = group,
                tags = tags.getOrElse(event.topicId, Seq.empty).take(TopicTagService.MaxTagsInTitle),
                lastId = event.id,
                date = event.eventDate,
                commentId = event.cid,
                authors = Set(commentAuthor.getOrElse(topicAuthor)),
                reactions = Seq.empty
              ))
          case Some(existing) =>
            val author =
              if event.isComment then
                users(event.commentAuthor)
              else
                users(event.topicAuthor)

            Some(existing.withSimilarFav(event, author))
        }
      }

    grouped.values
  end groupFavorites

  private def groupReactions(
      toGroup: Seq[UserEvent],
      users: Map[Int, User],
      tags: Map[Int, Seq[String]]): Seq[PreparedUserEvent] =
    toGroup.foldRight(Vector.empty[PreparedUserEvent]) { case (event, acc) =>
      val replaceIdx =
        val similarIdx = acc.indexWhere { existing =>
          existing.event.cid == event.cid && existing.event.topicId == event.topicId &&
          existing.event.unread == event.unread &&
          (Math.abs(event.eventDate.getTime - existing.event.eventDate.getTime) < 30 * 60 * 1000)
        }

        val lastSimilar =
          if acc
              .lastOption
              .exists { existing =>
                existing.event.cid == event.cid && existing.event.topicId == event.topicId &&
                existing.event.unread == event.unread
              }
          then
            acc.length - 1
          else
            -1

        if similarIdx != -1 then
          similarIdx
        else
          lastSimilar
      end replaceIdx

      if replaceIdx == -1 then
        acc :+ prepare(event, withText = false, users, tags)
      else
        acc.updated(replaceIdx, acc(replaceIdx).withSimilarReaction(event, users(event.originUserId)))
    }

  def prepareGrouped(events: Seq[UserEvent], newDesign: Boolean): Seq[PreparedUserEvent] =
    val userIds = (events.map(_.commentAuthor) ++ events.map(_.topicAuthor) ++ events.map(_.originUserId)).filter(
      _ != 0)
    val users = userService.getUsersCachedMap(userIds)

    val tags = tagService.tagRefs(events.map(_.topicId).distinct).view.mapValues(_.map(_.name)).toMap

    val (favorites, rest) = events.partition(event => event.eventType == UserEventFilterEnum.FAVORITES)
    val (reactions, other) = rest.partition(event => event.eventType == UserEventFilterEnum.REACTION)

    val groupedFavorities = groupFavorites(favorites, users, tags)

    val groupedReactions =
      if newDesign then
        groupReactions(reactions, users, tags)
      else
        reactions.view.map(event => prepare(event, withText = false, users, tags))

    val otherPrepared = other.view.map(event => prepare(event, withText = false, users, tags))

    (groupedFavorities ++ otherPrepared ++ groupedReactions)
      .toSeq
      .sorted(using Ordering.by((_: PreparedUserEvent).date).reverse)
  end prepareGrouped
end UserEventPrepareService
