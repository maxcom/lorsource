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

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util
import java.util.concurrent.{Callable, TimeUnit}

import scala.collection.mutable
import scala.concurrent.duration.Duration
import scala.jdk.CollectionConverters.*

import com.typesafe.scalalogging.StrictLogging
import jakarta.servlet.http.{HttpServletRequest, HttpServletResponse}
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AnySession
import ru.org.linux.auth.AuthUtil.MaybeAuthorized
import ru.org.linux.comment.*
import ru.org.linux.edithistory.EditHistoryObjectTypeEnum.TOPIC
import ru.org.linux.edithistory.EditHistoryService
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.MsgbaseDao
import ru.org.linux.paginator.PagesInfo
import ru.org.linux.rights.ViewDeletedCommentChecker
import ru.org.linux.search.{MoreLikeThisService, MoreLikeThisTopic}
import ru.org.linux.section.{Section, SectionScrollModeEnum, SectionService}
import ru.org.linux.site.MessageNotFoundException
import ru.org.linux.user.{IgnoreListDao, MemoriesDao, User}
import ru.org.linux.util.StringUtil
import ru.org.linux.warning.WarningService

object TopicController:
  private val MoreLikeThisTimeout = Duration.apply(500, TimeUnit.MILLISECONDS)

  private val JUMP_MIN_DURATION: java.time.Duration = java.time.Duration.ofDays(30)

  /** Допустимые значения параметра filter для редиректа со старых ссылок /view-message.jsp */
  private val AllowedFilterValues = Set("show")

  private def getDefaultFilter(emptyIgnoreList: Boolean): Int =
    var filterMode = CommentFilter.FILTER_IGNORED

    if emptyIgnoreList then
      filterMode &= ~CommentFilter.FILTER_IGNORED

    filterMode

  private def buildPages(topic: Topic, filterModeShow: Boolean, currentPage: Int)(using
      session: AnySession): PagesInfo =
    val messagesPerPage = session.profile.messages
    var base = TopicLinkBuilder.baseLink(topic).lastmod(messagesPerPage)

    if filterModeShow then
      base = base.filterShow()

    val out =
      for i <- 0 until topic.getPageCount(messagesPerPage)
      yield base.page(i).build

    new PagesInfo(out.asJava, currentPage)

  private def checkLastModified(webRequest: WebRequest, message: Topic): Boolean =
    try
      webRequest.checkNotModified(message.lastModified.getTime)
    catch
      case _: IllegalArgumentException =>
        false

  private def getEtag(message: Topic): String = "msg-" + message.id + '-' + message.lastModified.getTime
end TopicController

@Controller
class TopicController(
    sectionService: SectionService,
    topicDao: TopicDao,
    prepareService: CommentPrepareService,
    topicPrepareService: TopicPrepareService,
    commentService: CommentReadService,
    ignoreListDao: IgnoreListDao,
    editHistoryService: EditHistoryService,
    memoriesDao: MemoriesDao,
    permissionService: TopicPermissionService,
    viewDeletedCommentChecker: ViewDeletedCommentChecker,
    moreLikeThisService: MoreLikeThisService,
    topicTagService: TopicTagService,
    msgbaseDao: MsgbaseDao,
    textService: MessageTextService,
    warningService: WarningService)
    extends StrictLogging:
  @RequestMapping(value = Array("/{section:(?:forum)|(?:news)|(?:polls)|(?:articles)|(?:gallery)}/{group}/{id}"))
  def getMessageMain(
      webRequest: WebRequest,
      request: HttpServletRequest,
      response: HttpServletResponse,
      @RequestParam(value = "filter", required = false)
      filter: String,
      @RequestParam(value = "cid", required = false)
      cid: Integer,
      @RequestParam(value = "deleted", required = false)
      deleted: String,
      @RequestParam(value = "skipdeleted", required = false, defaultValue = "false")
      skipDeleted: Boolean,
      @PathVariable("section")
      sectionName: String,
      @PathVariable("group")
      groupName: String,
      @PathVariable("id")
      msgid: Int): ModelAndView =
    MaybeAuthorized { implicit session =>
      if cid != null then
        jumpMessage(msgid, cid, skipDeleted)
      else
        val section = sectionService.getSectionByName(sectionName)

        val showDeleted = deleted != null

        val topic = topicDao.getById(msgid)

        if showDeleted then
          if !session.moderator && showDeleted && !("POST" == request.getMethod) then
            new ModelAndView(new RedirectView(topic.getLink))
          else
            getMessage(topic, section, webRequest, request, response, -1, null, groupName, 0, showDeleted = true)
        else
          getMessage(topic, section, webRequest, request, response, 0, filter, groupName, 0, showDeleted = false)
    }

  @RequestMapping(
    value = Array("/{section:(?:forum)|(?:news)|(?:polls)|(?:articles)|(?:gallery)}/{group}/{id}/page{page}"),
    method = Array(RequestMethod.GET))
  def getMessagePage(
      webRequest: WebRequest,
      request: HttpServletRequest,
      response: HttpServletResponse,
      @RequestParam(value = "filter", required = false)
      filter: String,
      @PathVariable("section")
      sectionName: String,
      @PathVariable("group")
      groupName: String,
      @PathVariable("id")
      msgid: Int,
      @PathVariable("page")
      page: Int): ModelAndView =
    MaybeAuthorized { implicit session =>
      val section = sectionService.getSectionByName(sectionName)
      val topic = topicDao.getById(msgid)

      if page == -1 then
        new ModelAndView(new RedirectView(topic.getLink))
      else
        getMessage(topic, section, webRequest, request, response, page, filter, groupName, 0, showDeleted = false)
    }

  @RequestMapping(
    value = Array("/{section:(?:forum)|(?:news)|(?:polls)|(?:articles)|(?:gallery)}/{group}/{id}/thread/{threadRoot}"),
    method = Array(RequestMethod.GET))
  def getMessageThread(
      webRequest: WebRequest,
      request: HttpServletRequest,
      response: HttpServletResponse,
      @RequestParam(value = "filter", required = false)
      filter: String,
      @PathVariable("section")
      sectionName: String,
      @PathVariable("group")
      groupName: String,
      @PathVariable("id")
      msgid: Int,
      @PathVariable("threadRoot")
      threadRoot: Int): ModelAndView =
    MaybeAuthorized { implicit session =>
      val section = sectionService.getSectionByName(sectionName)
      val topic = topicDao.getById(msgid)

      getMessage(topic, section, webRequest, request, response, 0, filter, groupName, threadRoot, showDeleted = false)
    }

  private def getMessage(
      topic: Topic,
      section: Section,
      webRequest: WebRequest,
      request: HttpServletRequest,
      response: HttpServletResponse,
      page: Int,
      filter: String,
      groupName: String,
      threadRoot: Int,
      showDeleted: Boolean)(using session: AnySession): ModelAndView =
    val deadline = TopicController.MoreLikeThisTimeout.fromNow

    val tags = topicTagService.getTagRefs(topic)
    val moreLikeThis = moreLikeThisService.searchSimilar(topic, tags)
    val messageText = msgbaseDao.getMessageText(topic.id)
    val plainText = textService.extractPlainText(messageText)

    val warnings =
      if !topic.expired && (session.moderator || session.corrector) then
        warningService.load(topic, forModerator = session.moderator)
      else
        Seq.empty

    val ignoreList: Set[Int] = session
      .userOpt
      .map { currentUser =>
        ignoreListDao.get(currentUser.id)
      }
      .getOrElse(Set.empty)

    val preparedMessage = topicPrepareService.prepareTopic(topic, tags, messageText, warnings, ignoreList)

    val group = preparedMessage.group

    if !(group.urlName == groupName) || group.sectionId != section.id then
      return new ModelAndView(new RedirectView(topic.getLink))

    val params = new mutable.HashMap[String, AnyRef]()

    val editInfoSummary = editHistoryService.editInfoSummary(topic.id, TOPIC)

    if editInfoSummary.nonEmpty then
      params.put("editInfo", topicPrepareService.prepareEditInfo(editInfoSummary.get, topic))

    permissionService.checkView(group, topic, preparedMessage.author, showDeleted)

    val pages = topic.getPageCount(session.profile.messages)

    if page >= pages && page > 0 then
      if pages == 0 then
        return new ModelAndView(new RedirectView(topic.getLink))
      else
        return new ModelAndView(new RedirectView(topic.getLinkPage(pages - 1)))

    if showDeleted || topic.deleted then
      logger.info(
        s"View deleted ${topic.getLink} by " +
          s"${session.user.nick} (topic deleted = ${topic.deleted}; show deleted comments = $showDeleted)")

    params.put("showDeleted", Boolean.box(showDeleted))
    params.put("message", topic)
    params.put("preparedMessage", preparedMessage)
    params.put("showModerationNote", Boolean.box(showModerationNote(topic, preparedMessage)))

    params.put("ogDescription", MessageTextService.trimPlainText(plainText, 160, encodeHtml = true))
    params.put("page", Integer.valueOf(page))
    params.put("group", group)
    params.put("showAdsense", Boolean.box(!session.authorized || !session.profile.hideAdsense))

    if topic.expireDate != null && !topic.expired &&
      topic.expireDate.toInstant.isBefore(Instant.now().plus(14, ChronoUnit.DAYS))
    then
      params.put("expireDate", topic.expireDate)

    if !session.authorized && topic.expired then
      val etag = TopicController.getEtag(topic)

      response.setHeader("Etag", etag)

      if request.getHeader("If-None-Match") != null then
        if etag == request.getHeader("If-None-Match") then
          response.setStatus(HttpServletResponse.SC_NOT_MODIFIED)
          return null
        else if TopicController.checkLastModified(webRequest, topic) then
          return null

    params.put("messageMenu", topicPrepareService.getTopicMenu(preparedMessage, loadUserpics = true))
    params.put("memoriesInfo", memoriesDao.getTopicInfo(topic.id, session.userOpt))

    val (filterMode, filterModeShow) =
      if filter == "show" then
        (CommentFilter.FILTER_NONE, true)
      else
        (TopicController.getDefaultFilter(ignoreList.isEmpty), false)

    params.put("filterModeShow", Boolean.box(filterModeShow))

    loadTopicScroller(params, topic, session.userOpt, ignoreList.nonEmpty)

    val comments = getCommentList(topic, showDeleted)
    val hideSet = commentService.makeHideSet(comments, filterMode, ignoreList)

    val (commentsFiltered, unfilteredCount) =
      if threadRoot != 0 then
        params.put("threadMode", Boolean.box(true))
        params.put("threadRoot", Integer.valueOf(threadRoot))

        (
          commentService.getCommentsSubtree(comments, threadRoot, hideSet).sortBy(_.id),
          commentService.getCommentsSubtree(comments, threadRoot, Set.empty[Int]).size)
      else
        (getCommentsForPage(comments, page, hideSet), getCommentsForPage(comments, page, Set.empty[Int]).size)

    params.put("unfilteredCount", Integer.valueOf(unfilteredCount))

    val commentsPrepared = prepareService.prepareCommentList(
      comments = comments,
      list = commentsFiltered,
      topic = topic,
      hideSet = hideSet,
      ignoreList = ignoreList,
      filterShow = filterModeShow)

    params.put("commentsPrepared", commentsPrepared.asJava)

    if comments.comments.isEmpty then
      params.put("lastCommentId", Integer.valueOf(0))
    else
      params.put("lastCommentId", Integer.valueOf(comments.comments.last.id))

    val add = new CommentRequest
    params.put("add", add)

    if pages > 1 && !showDeleted && threadRoot == 0 && comments.comments.nonEmpty then
      params.put("pages", TopicController.buildPages(topic, filterModeShow, page))

    // realtime-уведомления о новых комментариях: только последняя страница полной ветки комментариев
    // (не при просмотре удалённых и не в отдельном треде)
    params.put("realtimeEnabled", Boolean.box(!showDeleted && threadRoot == 0 && !topic.expired && page >= pages - 1))

    params.put(
      "moreLikeThisGetter",
      new Callable[java.util.List[java.util.List[MoreLikeThisTopic]]]:
        override def call(): util.List[util.List[MoreLikeThisTopic]] =
          moreLikeThisService.resultsOrNothing(topic, moreLikeThis, deadline)
    )

    params.put(
      "showDeletedButton",
      Boolean.box(viewDeletedCommentChecker.checkViewAllDeletedComments(topic).permitted && !showDeleted))

    params.put(
      "dateJumps",
      prepareService.buildDateJumpSet(commentsFiltered, TopicController.JUMP_MIN_DURATION).map(Integer.valueOf).asJava)

    new ModelAndView("view-topic", params.asJava)
  end getMessage

  /** Предупреждение о правилах на странице удалённого топика: его видит автор, чей топик удалил модератор. Только в
    * постмодерируемых разделах: удаление неподтверждённого топика премодерируемого раздела — отказ в публикации, а не
    * нарушение правил. Черновик не публиковался, поэтому для него предупреждения тоже нет.
    */
  private def showModerationNote(topic: Topic, prepared: PreparedTopic)(using session: AnySession): Boolean =
    topic.deleted && !topic.draft && !prepared.section.premoderated && session.authorized &&
      session.user.id == topic.authorUserId && Option(prepared.deleteInfo).exists(_.userid != topic.authorUserId)

  private def getCommentList(topic: Topic, showDeleted: Boolean): CommentList =
    if topic.isCommentsHidden && !showDeleted then
      new CommentList(Vector.empty, Instant.EPOCH)
    else
      commentService.getCommentList(topic, showDeleted)

  private def getCommentsForPage(commentList: CommentList, page: Int, hideSet: Set[Int])(using
      session: AnySession): Seq[Comment] =
    val comments = commentList.comments

    if page != -1 then
      val limit = session.profile.messages
      val offset = session.profile.messages * page

      comments
        .view
        .slice(offset, Math.min(offset + limit, comments.size))
        .filter(comment => !hideSet.contains(comment.id))
        .toSeq
    else
      comments.view.filter(comment => !hideSet.contains(comment.id)).toSeq

  private def loadTopicScroller(
      params: mutable.Map[String, AnyRef],
      topic: Topic,
      currentUser: Option[User],
      useIgnoreList: Boolean): Unit =
    val scrollMode = sectionService.getScrollMode(topic.sectionId)

    val (prevMessage, nextMessage) =
      if useIgnoreList then
        (
          topicDao.getPreviousMessage(topic, currentUser.orNull, scrollMode),
          topicDao.getNextMessage(topic, currentUser.orNull, scrollMode))
      else
        (topicDao.getPreviousMessage(topic, null, scrollMode), topicDao.getNextMessage(topic, null, scrollMode))

    params.put("prevMessage", prevMessage.orNull)
    params.put("nextMessage", nextMessage.orNull)

    val topScroller =
      if prevMessage.isEmpty && nextMessage.isEmpty then
        false
      else
        scrollMode != SectionScrollModeEnum.NO_SCROLL

    params.put("topScroller", Boolean.box(topScroller))

    val bottomScroller = scrollMode != SectionScrollModeEnum.NO_SCROLL

    params.put("bottomScroller", Boolean.box(bottomScroller))
  end loadTopicScroller

  /** Оставлено для старых ссылок /view-message.jsp
    *
    * @param msgid
    *   id топика
    * @param page
    *   страница топика
    * @param lastmod
    *   параметр для кэширования
    * @param filter
    *   фильтр; в редирект прокидывается только значение "show", иные значения игнорируются
    * @return
    *   вовзращает редирект на новый код
    */
  @RequestMapping(path = Array("/view-message.jsp"))
  def getMessageOld(
      @RequestParam("msgid")
      msgid: Int,
      @RequestParam(value = "page", required = false)
      page: Integer,
      @RequestParam(value = "lastmod", required = false)
      lastmod: java.lang.Long,
      @RequestParam(value = "filter", required = false)
      filter: String): ModelAndView =
    val topic = topicDao.getById(msgid)

    val link = new StringBuilder(topic.getLink)
    val params = new StringBuilder

    if page != null then
      link.append("/page").append(page)

    if lastmod != null && !topic.expired then
      params.append("?lastmod=").append(topic.lastModified.getTime)

    if filter != null && TopicController.AllowedFilterValues.contains(filter) then
      if params.isEmpty then
        params.append('?')
      else
        params.append('&')

      params.append("filter=").append(filter)

    link.append(params)

    new ModelAndView(new RedirectView(link.toString))
  end getMessageOld

  /** Переход к комментарию: страница топика с якорем на него. Удалённый, если он виден пользователю, — /view-deleted.
    * Остальным он «не существует» — как и отсутствующий в базе.
    *
    * @param skipDeleted
    *   удалённый или отсутствующий комментарий не открывается: переход к следующему за ним
    */
  private def jumpMessage(msgid: Int, cid: Int, skipDeleted: Boolean): ModelAndView =
    MaybeAuthorized { implicit session =>
      val topic = topicDao.getById(msgid)
      val comments = getCommentList(topic, showDeleted = false)

      val link =
        comments.getNodeOpt(cid) match
          case Some(node) =>
            commentLink(topic, comments, node.comment)
          case None if skipDeleted =>
            nearestComment(comments, cid).map(comment => commentLink(topic, comments, comment)).getOrElse(topic.getLink)
          case None =>
            missingCommentLink(topic, cid)

      new ModelAndView(new RedirectView(link))
    }

  /** Адрес комментария на странице топика: страница, где он показан, и якорь на него. Скрытый игнор-листом комментарий
    * показан только с filter=show.
    *
    * @param showDeleted
    *   комментарий показан только вместе с удалёнными (вся ветка на одной странице)
    */
  private def commentLink(topic: Topic, comments: CommentList, comment: Comment, showDeleted: Boolean = false)(using
      session: AnySession): String =
    val page =
      if showDeleted then
        0
      else
        comments.getCommentPage(comment, session.profile.messages)

    val link = TopicLinkBuilder.pageLink(topic, page).lastmod(session.profile.messages).comment(comment.id)
    val withDeleted =
      if showDeleted then
        link.showDeleted()
      else
        link

    if hiddenByIgnoreList(comments, comment.id) then
      withDeleted.filterShow().build
    else
      withDeleted.build

  /** Скрыт ли комментарий игнор-листом пользователя: в списке его автор либо автор комментария, на который он отвечает.
    */
  private def hiddenByIgnoreList(comments: CommentList, commentId: Int)(using session: AnySession): Boolean =
    if session.authorized then
      val ignoreList = ignoreListDao.get(session.user.id)
      val filterMode = TopicController.getDefaultFilter(ignoreList.isEmpty)

      commentService.makeHideSet(comments, filterMode, ignoreList).contains(commentId)
    else
      false

  /** skipdeleted=true: комментарий, следующий за пропускаемым, а если такого нет — последний в топике */
  private def nearestComment(comments: CommentList, cid: Int): Option[Comment] =
    val list = comments.comments

    Option.when(list.nonEmpty)(list.find(_.id > cid).getOrElse(list.last))

  /** Комментария нет среди неудалённых: он удалён, скрыт вместе с комментариями топика или не существует. Удалённый
    * комментарий открывается на странице /view-deleted тем, кому он виден; остальным, как и отсутствующему в базе, —
    * «Сообщение удалено или не существует» со ссылкой на топик.
    */
  private def missingCommentLink(topic: Topic, cid: Int)(using session: AnySession): String =
    commentService.findById(cid).filter(_.topicId == topic.id) match
      case Some(comment) if session.moderator && !comment.deleted =>
        // не удалён, но скрыт вместе с комментариями топика: модератору — среди удалённых
        commentLink(topic, getCommentList(topic, showDeleted = true), comment, showDeleted = true)
      case Some(comment) if comment.deleted && permissionService.canViewDeletedComment(topic, comment) =>
        s"/view-deleted?id=$cid"
      case _ =>
        throw new MessageNotFoundException(topic, cid, s"Сообщение #$cid было удалено или не существует")

  @RequestMapping(value = Array("/jump-message.jsp"), method = Array(RequestMethod.GET, RequestMethod.HEAD))
  def jumpMessage(
      @RequestParam
      msgid: Int,
      @RequestParam(required = false)
      page: Integer,
      @RequestParam(required = false)
      cid: Integer): ModelAndView =
    if cid != null then
      jumpMessage(msgid, cid, skipDeleted = false)
    else
      val topic = topicDao.getById(msgid)

      val builder: TopicLinkBuilder =
        if page != null then
          TopicLinkBuilder.pageLink(topic, page)
        else
          TopicLinkBuilder.baseLink(topic)

      new ModelAndView(new RedirectView(builder.build))

  @ExceptionHandler(Array(classOf[MessageNotFoundException])) @ResponseStatus(HttpStatus.NOT_FOUND)
  def handleMessageNotFoundException(ex: MessageNotFoundException): ModelAndView =
    logger.debug("Not found", ex)

    if ex.topic != null then
      val mav = new ModelAndView("errors/good-penguin")
      val topic = ex.topic
      mav.addObject("msgTitle", "Ошибка: сообщения не существует")
      mav.addObject("msgHeader", "Сообщение удалено или не существует")
      mav.addObject(
        "msgMessage",
        String.format(
          "Сообщение %d в топике <a href=\"%s\">%s</a> удалено или не существует",
          ex.id,
          topic.getLink,
          StringUtil.escapeHtml(topic.title))
      )
      mav
    else
      new ModelAndView("errors/code404")
  end handleMessageNotFoundException
end TopicController
