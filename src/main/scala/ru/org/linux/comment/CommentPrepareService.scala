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

import java.time.Duration

import scala.jdk.OptionConverters.*

import org.springframework.stereotype.Service

import ru.org.linux.auth.AnySession
import ru.org.linux.group.{Group, GroupService}
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.{DeleteInfoDao, MessageText, MsgbaseDao, UserAgentDao}
import ru.org.linux.reaction.{PreparedReactions, ReactionService}
import ru.org.linux.rights.AddCommentChecker
import ru.org.linux.site.ApiDeleteInfo
import ru.org.linux.topic.{Topic, TopicPermissionService}
import ru.org.linux.user.*
import ru.org.linux.util.StringUtil
import ru.org.linux.warning.{Warning, WarningService}

@Service
class CommentPrepareService(
    textService: MessageTextService,
    msgbaseDao: MsgbaseDao,
    topicPermissionService: TopicPermissionService,
    userService: UserService,
    deleteInfoDao: DeleteInfoDao,
    userAgentDao: UserAgentDao,
    remarkDao: RemarkDao,
    groupService: GroupService,
    reactionPrepareService: ReactionService,
    warningService: WarningService,
    addCommentChecker: AddCommentChecker):

  private def prepareComment(
      messageText: MessageText,
      author: User,
      remark: Option[String],
      comment: Comment,
      comments: Option[CommentList],
      topic: Topic,
      hideSet: Set[Int],
      samePageComments: Set[Int],
      group: Group,
      ignoreList: Set[Int],
      filterShow: Boolean,
      warnings: Seq[Warning])(using session: AnySession) =
    val processedMessage = textService.renderCommentText(messageText, !topicPermissionService.followAuthorLinks(author))

    val (answerLink, answerSamepage, answerCount, replyInfo, hasAnswers) =
      if comments.isDefined then
        val replyInfo: Option[ReplyInfo] =
          if comment.replyTo != 0 then
            comments.get.getNodeOpt(comment.replyTo) match
              case None => // ответ на удаленный комментарий
                Some(new ReplyInfo(comment.replyTo, true))
              case Some(replyNode) =>
                val reply = replyNode.comment
                val samePage = samePageComments.contains(reply.id)
                val replyAuthor = userService.getUserCached(reply.userid).nick
                val replyTitle = Option(reply.title).map(_.trim).filter(_.nonEmpty).map(StringUtil.makeTitle).orNull
                Some(new ReplyInfo(reply.id, replyAuthor, replyTitle, reply.postdate, samePage, false))
          else
            None

        val node = comments.get.getNode(comment.id)
        val replysFiltered = node.childNodes.filter(commentNode => !hideSet.contains(commentNode.comment.id))

        val answerCount = replysFiltered.size

        if answerCount > 1 then
          val link =
            if !filterShow then
              s"${topic.getLink}/thread/${comment.id}#comments"
            else
              s"${topic.getLink}/thread/${comment.id}?filter=show#comments"

          (Some(link), false, answerCount, replyInfo, true)
        else if answerCount == 1 then
          val answerSamepage = samePageComments.contains(replysFiltered.head.comment.id)

          val link =
            if !filterShow then
              s"${topic.getLink}?cid=${replysFiltered.head.comment.id}"
            else
              s"${topic.getLink}?filter=show&cid=${replysFiltered.head.comment.id}"

          (Some(link), answerSamepage, 1, replyInfo, true)
        else
          (None, false, 0, replyInfo, false)
        end if
      else
        (None, false, 0, None, false)

    val userpic: Option[Userpic] =
      if session.profile.showPhotos then
        Some(userService.getUserpic(author, session.profile.avatarMode, misteryMan = false))
      else
        None

    val deleteInfo = loadDeleteInfo(comment)
    val apiDeleteInfo = deleteInfo.map(i => new ApiDeleteInfo(userService.getUserCached(i.userid).nick, i.getReason))
    val editSummary = loadEditSummary(topic, comment)

    val (postIP, userAgent) =
      if session != null && session.moderator then
        (Option(comment.postIP), userAgentDao.getUserAgentById(comment.userAgentId).toScala)
      else
        (None, None)

    val undeletable = topicPermissionService.isUndeletable(topic, comment, deleteInfo)
    val deletable = topicPermissionService.isCommentDeletableNow(comment, topic, hasAnswers)
    val editable = topicPermissionService.isCommentEditableNow(comment, hasAnswers, topic, messageText.markup)
    val warningsAllowed = topicPermissionService.canPostWarning(topic, Some(comment))

    val authorReadonly = addCommentChecker.checkCommentPostingForUser(group, topic, author).restricted

    val preparedWarnings = warningService.prepareWarning(warnings)

    PreparedComment(
      comment = comment,
      author = author,
      processedMessage = processedMessage,
      reply = replyInfo,
      deletable = deletable,
      editable = editable,
      remark = remark,
      userpic = userpic,
      deleteInfo = apiDeleteInfo,
      editSummary = editSummary,
      postIP = postIP,
      userAgent = userAgent,
      undeletable = undeletable,
      answerCount = answerCount,
      answerLink = answerLink,
      answerSamepage = answerSamepage,
      authorReadonly = authorReadonly,
      reactions = reactionPrepareService.prepare(comment.reactions, ignoreList, topic, Some(comment)),
      warningsAllowed = warningsAllowed,
      warnings = preparedWarnings
    )
  end prepareComment

  private def loadDeleteInfo(comment: Comment) =
    if comment.deleted then
      deleteInfoDao.getDeleteInfo(comment.id)
    else
      None

  private def loadEditSummary(topic: Topic, comment: Comment)(using session: AnySession): Option[EditSummary] =
    if comment.editCount > 0 then
      Some(
        EditSummary(
          userService.getUserCached(comment.editorId).nick,
          comment.editDate,
          comment.editCount,
          topicPermissionService.canViewHistory(topic, comment)))
    else
      None

  def prepareCommentOnly(comment: Comment, topic: Topic, ignoreList: Set[Int])(using
      currentUser: AnySession): PreparedComment =
    assert(comment.topicId == topic.id)

    val messageText = msgbaseDao.getMessageText(comment.id)
    val author = userService.getUserCached(comment.userid)
    val group = groupService.getGroup(topic.groupId)

    prepareComment(
      messageText = messageText,
      author = author,
      remark = None,
      comment = comment,
      comments = None,
      topic = topic,
      hideSet = Set.empty,
      samePageComments = Set.empty,
      group = group,
      ignoreList = ignoreList,
      filterShow = false,
      warnings = Seq.empty
    )
  end prepareCommentOnly

  /** Подготовить комментарий для последующего редактирования в комментарии не используется автор и не важно существует
    * ли ответ и автор ответа
    *
    * @param comment
    *   Редактируемый комментарий
    * @param message
    *   Тело комментария
    * @return
    *   подготовленный коментарий
    */
  def prepareCommentForEdit(comment: Comment, message: MessageText): PreparedComment =
    val author = userService.getUserCached(comment.userid)
    val processedMessage = textService.renderCommentText(message, nofollow = false)

    PreparedComment(
      comment = comment,
      author = author,
      reply = None,
      editable = false,
      remark = None,
      userpic = None,
      deleteInfo = None,
      editSummary = None,
      postIP = None,
      userAgent = None,
      undeletable = false,
      answerCount = 0,
      answerLink = None,
      answerSamepage = false,
      authorReadonly = false,
      processedMessage = processedMessage,
      deletable = false,
      reactions = PreparedReactions.emptyDisabled,
      warningsAllowed = false,
      warnings = Seq.empty
    )
  end prepareCommentForEdit

  def prepareCommentList(
      comments: CommentList,
      list: Seq[Comment],
      topic: Topic,
      hideSet: Set[Int],
      ignoreList: Set[Int],
      filterShow: Boolean)(using currentUser: AnySession): Seq[PreparedComment] =
    if list.isEmpty then
      Seq.empty
    else
      val texts = msgbaseDao.getMessageText(list.map(_.id))
      val users = userService.getUsersCachedMap(list.map(_.userid))
      val group = groupService.getGroup(topic.groupId)

      val allWarnings: Map[Int, Seq[Warning]] =
        if !topic.expired && currentUser.moderator then
          warningService.load(list)
        else
          Map.empty

      val remarks = currentUser
        .opt
        .map { user =>
          remarkDao.getRemarks(user.user, users.values)
        }
        .getOrElse(Map.empty[Int, Remark])

      val samePageComments = list.map(_.id).toSet

      list.map { comment =>
        val text = texts(comment.id)
        val author = users(comment.userid)
        val remark = remarks.get(author.id)
        val warnings = allWarnings.getOrElse(comment.id, Seq.empty)

        prepareComment(
          text,
          author,
          remark.map(_.text),
          comment,
          Option(comments),
          topic,
          hideSet,
          samePageComments,
          group,
          ignoreList,
          filterShow,
          warnings)
      }

  def buildDateJumpSet(comments: Seq[Comment], jumpMinDuration: Duration): Set[Int] =
    val commentDates = comments
      .view
      .map { c =>
        c.id -> c.postdate.toInstant
      }

    commentDates
      .view
      .zip(commentDates.drop(1))
      .filter { case (first, second) =>
        Duration.between(first._2, second._2).compareTo(jumpMinDuration) > 0
      }
      .map(_._2._1)
      .toSet
end CommentPrepareService
