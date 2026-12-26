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

import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.RichOptional

import org.springframework.stereotype.Service

import ru.org.linux.auth.AnySession
import ru.org.linux.edithistory.EditInfoSummary
import ru.org.linux.gallery.{Image, ImageService, UploadedImagePreview}
import ru.org.linux.group.{GroupPermissionService, GroupService, PreparedTopicsListItem, TopicsListItem}
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.{DeleteInfoDao, MessageText, MsgbaseDao, UserAgentDao}
import ru.org.linux.poll.{Poll, PollPrepareService, PreparedPoll}
import ru.org.linux.reaction.ReactionService
import ru.org.linux.rights.{AddCommentChecker, EditTopicChecker, PostScoreChecker, ResolveChecker, VoteChecker}
import ru.org.linux.section.SectionService
import ru.org.linux.spring.SiteConfig
import ru.org.linux.tag.TagRef
import ru.org.linux.user.*
import ru.org.linux.util.StringUtil
import ru.org.linux.warning.{Warning, WarningService}

@Service
class TopicPrepareService(
    sectionService: SectionService,
    groupService: GroupService,
    deleteInfoDao: DeleteInfoDao,
    pollPrepareService: PollPrepareService,
    remarkDao: RemarkDao,
    textService: MessageTextService,
    siteConfig: SiteConfig,
    userService: UserService,
    topicPermissionService: TopicPermissionService,
    groupPermissionService: GroupPermissionService,
    topicTagService: TopicTagService,
    msgbaseDao: MsgbaseDao,
    imageService: ImageService,
    userAgentDao: UserAgentDao,
    reactionPrepareService: ReactionService,
    ignoreListDao: IgnoreListDao,
    warningService: WarningService,
    addCommentChecker: AddCommentChecker,
    postScoreChecker: PostScoreChecker):
  def prepareTopic(message: Topic)(using session: AnySession): PreparedTopic =
    prepareTopic(
      message,
      topicTagService.getTagRefs(message),
      minimizeCut = false,
      None,
      msgbaseDao.getMessageText(message.id),
      imageLazyLoad = false,
      ignoreList = currentIgnoreList
    )

  def prepareTopic(message: Topic, ignoreList: Set[Int])(using session: AnySession): PreparedTopic =
    prepareTopic(
      message,
      topicTagService.getTagRefs(message),
      minimizeCut = false,
      None,
      msgbaseDao.getMessageText(message.id),
      imageLazyLoad = false,
      ignoreList = ignoreList)

  def prepareTopic(message: Topic, tags: Seq[TagRef], text: MessageText, warnings: Seq[Warning], ignoreList: Set[Int])(
      using session: AnySession): PreparedTopic =
    prepareTopic(
      message,
      tags,
      minimizeCut = false,
      None,
      text,
      Seq.empty,
      warnings,
      imageLazyLoad = false,
      ignoreList = ignoreList)

  /** Предпросмотр топика: `images` — новые изображения, `excludeImages` — id сохранённых изображений, отмеченных для
    * удаления (в предпросмотре их нет).
    */
  def prepareTopicPreview(
      topic: Topic,
      tags: Seq[TagRef],
      newPoll: Option[Poll],
      text: MessageText,
      images: Seq[UploadedImagePreview],
      excludeImages: Set[Int] = Set.empty)(using AnySession): PreparedTopic =
    val imageObjects = images.map(_.toImage)

    prepareTopic(
      topic,
      tags,
      minimizeCut = false,
      newPoll.map(pollPrepareService.preparePollPreview),
      text,
      imageObjects,
      imageLazyLoad = false,
      ignoreList = currentIgnoreList,
      excludeImages = excludeImages
    )
  end prepareTopicPreview

  def prepareEditInfo(editInfo: EditInfoSummary, topic: Topic)(using session: AnySession): PreparedEditInfoSummary =
    val lastEditor = userService.getUserCached(editInfo.editor).nick
    val editCount = editInfo.editCount
    val lastEditDate = editInfo.editdate

    PreparedEditInfoSummary(
      lastEditor,
      editCount,
      lastEditDate,
      showHistory = topicPermissionService.canViewHistory(topic))

  /** Функция подготовки топика
    *
    * @param topic
    *   топик
    * @param tags
    *   список тэгов
    * @param minimizeCut
    *   сворачивать ли cut
    * @param poll
    *   опрос к топику
    * @return
    *   подготовленный топик
    */
  private def prepareTopic(
      topic: Topic,
      tags: Seq[TagRef],
      minimizeCut: Boolean,
      poll: Option[PreparedPoll],
      text: MessageText,
      images: Seq[Image] = Seq.empty,
      warnings: Seq[Warning] = Seq.empty,
      imageLazyLoad: Boolean,
      ignoreList: Set[Int],
      excludeImages: Set[Int] = Set.empty)(using session: AnySession): PreparedTopic =
    val group = groupService.getGroup(topic.groupId)
    val author = userService.getUserCached(topic.authorUserId)
    val section = sectionService.getSection(topic.sectionId)

    val deleteInfo =
      if topic.deleted then
        deleteInfoDao.getDeleteInfo(topic.id)
      else
        None

    val deleteUser = deleteInfo.map(_.userid).map(userService.getUserCached)

    val preparedPoll =
      if section.isPollPostAllowed then
        Some(poll.getOrElse(pollPrepareService.preparePoll(topic, session.userOpt.orNull)))
      else
        None

    val commiter =
      if topic.commitby != 0 then
        Some(userService.getUserCached(topic.commitby))
      else
        None

    val url = s"${siteConfig.getSecureUrlWithoutSlash}${topic.getLink}"
    val processedMessage = textService.renderTopic(
      text,
      minimizeCut,
      !topicPermissionService.followInTopic(topic, author),
      url)

    val preparedImages =
      if section.imagepost || section.imageAllowed then
        val currentImages =
          if topic.id != 0 then
            imageService.allImagesForTopic(topic).filterNot(image => excludeImages.contains(image.id))
          else
            Seq.empty

        val loadedImages = currentImages ++ images

        loadedImages.flatMap(imageService.prepareImage(_, imageLazyLoad))
      else
        Seq.empty

    val remark = session
      .userOpt
      .flatMap { user =>
        remarkDao.getRemark(user, author)
      }

    lazy val postscore = postScoreChecker.commentRestrictionScore(group, topic)

    val showRegisterInvite =
      !session.authorized && !topic.expired && !topic.deleted &&
        (session.user.isFrozen || postscore <= 45 && postscore != TopicPermissionService.POSTSCORE_UNRESTRICTED)

    val postscoreInfo =
      if !topic.expired then
        PostScoreChecker.getPostScoreInfo(postscore)
      else
        ""

    val userAgent =
      if session.moderator then
        userAgentDao.getUserAgentById(topic.userAgentId).toScala
      else
        None

    val votingCheck = VoteChecker.check(topic)

    PreparedTopic(
      topic,
      author,
      deleteInfo.orNull,
      deleteUser.orNull,
      processedMessage,
      preparedPoll.orNull,
      commiter.orNull,
      tags.asJava,
      group,
      section,
      text.markup,
      postscoreInfo,
      remark.orNull,
      showRegisterInvite,
      userAgent.orNull,
      reactionPrepareService.prepare(topic.reactions, ignoreList, topic, None),
      warningService.prepareWarning(warnings).asJava,
      preparedImages.asJava,
      votingCheck.permitted,
      votingCheck.reason
    )
  end prepareTopic

  /** Подготовка ленты топиков для пользователя сообщения рендерятся со свернутым cut
    *
    * @param messages
    *   список топиков
    * @param user
    *   пользователь
    * @param loadUserpics
    *   флаг загрузки аватар
    * @return
    *   список подготовленных топиков
    */
  def prepareTopics(messages: Seq[Topic], loadUserpics: Boolean)(using
      user: AnySession): Seq[PersonalizedPreparedTopic] =
    val textMap = loadTexts(messages)
    val tags = topicTagService.tagRefs(messages.map(_.id))
    val ignoreList = currentIgnoreList

    messages
      .zipWithIndex
      .map { case (message, idx) =>
        val preparedMessage = prepareTopic(
          message,
          tags.getOrElse(message.id, Seq.empty),
          minimizeCut = true,
          None,
          textMap(message.id),
          imageLazyLoad = idx >= 2,
          ignoreList = ignoreList)

        val topicMenu = getTopicMenu(preparedMessage, loadUserpics)
        PersonalizedPreparedTopic(preparedMessage, topicMenu)
      }
  end prepareTopics

  private def loadTexts(messages: Seq[Topic]) = msgbaseDao.getMessageText(messages.map(_.id))

  private def currentIgnoreList(using session: AnySession): Set[Int] =
    session.userOpt.map(user => ignoreListDao.get(user.id)).getOrElse(Set.empty[Int])

  /** Подготовка ленты топиков для RSS
    *
    * @param messages
    *   список топиков
    * @return
    *   список подготовленных топиков
    */
  def prepareTopicForRSS(messages: Seq[Topic])(using AnySession): Seq[PreparedTopic] =
    val textMap = loadTexts(messages)
    val tags = topicTagService.tagRefs(messages.map(_.id))
    val ignoreList = currentIgnoreList

    messages
      .view
      .map { message =>
        prepareTopic(
          message,
          tags.getOrElse(message.id, Seq.empty),
          minimizeCut = true,
          None,
          textMap(message.id),
          imageLazyLoad = false,
          ignoreList = ignoreList)
      }
      .toSeq

  def getTopicMenu(topic: PreparedTopic, loadUserpics: Boolean)(using session: AnySession): TopicMenu =
    val topicEditable = EditTopicChecker.checkContentEdit(topic).permitted
    val tagsEditable = EditTopicChecker.checkTagsEdit(topic).permitted

    val (resolvable, deletable, undeletable) = session
      .opt
      .map { implicit currentUser =>
        val resolvable = ResolveChecker.check(topic.group, topic.message).permitted

        val deletable = groupPermissionService.isDeletable(topic.message)
        val undeletable = groupPermissionService.isUndeletable(topic.message)

        (resolvable, deletable, undeletable)
      }
      .getOrElse((false, false, false))

    val userpic =
      if loadUserpics && session.profile.showPhotos then
        Some(userService.getUserpic(topic.author, session.profile.avatarMode, misteryMan = true))
      else
        None

    val showComments = !topic.message.isCommentsHidden

    val commitCheck = EditTopicChecker.checkCommit(topic.message)
    val commitable = topic.committable && commitCheck.permitted

    val commentPostingCheck = addCommentChecker.checkCommentPosting(topic.group, topic.message)

    TopicMenu(
      topicEditable = topicEditable,
      tagsEditable = tagsEditable,
      resolvable = resolvable,
      commentsAllowed = commentPostingCheck.permitted,
      deletable = deletable,
      undeletable = undeletable,
      commitable = commitable,
      userpic = userpic.orNull,
      showComments = showComments,
      warningsAllowed = topicPermissionService.canPostWarning(topic.message, comment = None),
      miniEditable = topic.canBeMini && commitCheck.permitted,
      commentsAllowedReason = commentPostingCheck.reason
    )
  end getTopicMenu

  def prepareBrief(topic: Topic, groupInTitle: Boolean = false, sectionInTitle: Boolean = false): BriefTopicRef =
    val showComments = !topic.isCommentsHidden

    val commentCount =
      if showComments then
        topic.commentCount
      else
        0

    val groupTitle =
      if sectionInTitle then
        val section = sectionService.getSection(topic.sectionId)

        Some(section.getTitle)
      else if groupInTitle then
        val group = groupService.getGroup(topic.groupId)

        Some(group.title)
      else
        None

    BriefTopicRef(topic.getLink, topic.title, commentCount, groupTitle)
  end prepareBrief

  def prepareListItem(item: TopicsListItem)(using session: AnySession): PreparedTopicsListItem =
    val author = userService.getUserCached(item.topicAuthor)
    val msgid = item.topicId
    val stat1 = item.commentCount
    val groupTitle = item.groupTitle
    val title = StringUtil.makeTitle(item.title)
    val lastCommentId = item.lastCommentId.getOrElse(0)

    val lastCommentBy = item.lastCommentBy.map(id => userService.getUserCached(id))

    val resolved = item.resolved
    val section = item.section
    val groupUrlName = item.groupUrlName
    val postdate = item.postdate
    val sticky = item.sticky
    val uncommited = item.uncommited
    val commitLast = item.commitLast
    val pages = Topic.pageCount(stat1, session.profile.messages)

    val tags = topicTagService.getTagsForTitle(msgid)

    val topicPostscore = item.topicPostscore
    val deleted = item.deleted

    PreparedTopicsListItem(
      author,
      msgid,
      stat1,
      groupTitle,
      title,
      lastCommentId,
      lastCommentBy.orNull,
      resolved,
      section,
      groupUrlName,
      postdate,
      uncommited,
      commitLast,
      pages,
      tags.asJava,
      deleted,
      sticky,
      topicPostscore
    )
  end prepareListItem
end TopicPrepareService
