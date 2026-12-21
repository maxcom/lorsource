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

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.{OffsetDateTime, ZoneId}
import java.util.concurrent.CompletionStage

import scala.concurrent.ExecutionContext.Implicits.global
import scala.jdk.CollectionConverters.*
import scala.jdk.FutureConverters.FutureOps

import com.google.common.base.Strings
import com.typesafe.scalalogging.StrictLogging
import io.circe.Json
import io.circe.syntax.*
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AccessViolationException
import ru.org.linux.auth.AuthUtil.MaybeAuthorized
import ru.org.linux.comment.CommentReadService
import ru.org.linux.markup.MessageTextService
import ru.org.linux.msgbase.MessageText
import ru.org.linux.rights.{EditProfileChecker, SlowModeChecker}
import ru.org.linux.site.DateFormats
import ru.org.linux.topic.{TopicDao, TopicListService, TopicPermissionService}

@Controller
class WhoisController(
    userStatisticsService: UserStatisticsService,
    userDao: UserDao,
    ignoreListDao: IgnoreListDao,
    textService: MessageTextService,
    userTagService: UserTagService,
    topicPermissionService: TopicPermissionService,
    userService: UserService,
    userLogDao: UserLogDao,
    userLogPrepareService: UserLogPrepareService,
    remarkDao: RemarkDao,
    memoriesDao: MemoriesDao,
    topicDao: TopicDao,
    editProfileChecker: EditProfileChecker,
    slowModeChecker: SlowModeChecker,
    topicListService: TopicListService,
    commentReadService: CommentReadService)
    extends StrictLogging:
  @RequestMapping(value = Array("/people/{nick}/profile"), method = Array(RequestMethod.GET, RequestMethod.HEAD))
  def getInfoNew(
      @PathVariable
      nick: String,
      request: HttpServletRequest): CompletionStage[ModelAndView] =
    MaybeAuthorized { currentUserOpt =>
      val user = userService.getUser(nick)

      if user.blocked && !currentUserOpt.authorized then
        throw new UserBanedException(user, userDao.getBanInfoClass(user))

      if !user.activated && !currentUserOpt.moderator then
        throw UserNotFoundException(user.getName)

      val userStatsF = userStatisticsService.getStats(user)

      val mv = new ModelAndView("whois")

      mv.getModel.put("user", user)
      val userInfo = userDao.getUserInfo(user)
      mv.getModel.put("userInfo", userInfo)

      mv.getModel.put("userpic", userService.getUserpic(user, currentUserOpt.profile.avatarMode, misteryMan = true))

      if user.blocked then
        val banInfo = userDao.getBanInfoClass(user)
        mv.getModel.put("banInfo", banInfo)

        if banInfo != null && banInfo.moderator != 0 then
          mv.getModel.put("bannedBy", userService.getUserCached(banInfo.moderator))

      mv.getModel.put("blockable", currentUserOpt.opt.exists(by => userService.isBlockable(user = user, by = by.user)))
      mv.getModel.put("freezable", currentUserOpt.opt.exists(by => userService.isFreezable(user = user, by = by.user)))

      // add the isFrozen to simplify controller,
      // and put information about moderator who
      // freezes the user, if frozen
      if user.isFrozen then
        mv.getModel.put("isFrozen", true)
        val freezer = userService.getUserCached(userInfo.frozenBy)
        mv.getModel.put("freezer", freezer)

      mv.getModel.put("freezeDurations", getFreezeDurations(user).asJava)

      if currentUserOpt.moderator then
        val othersWithSameEmail = userService.getAllByEmail(user.email).filter(_.id != user.id)

        mv.getModel.put("otherUsers", othersWithSameEmail.asJava)

      if !user.anonymous then
        mv.getModel.put("watchPresent", memoriesDao.isWatchPresetForUser(user))
        mv.getModel.put("favPresent", memoriesDao.isFavPresetForUser(user))

      val viewByOwner = currentUserOpt.userOpt.exists(_.nick == nick)

      mv.getModel.put("moderatorOrCurrentUser", viewByOwner || currentUserOpt.moderator)
      mv.getModel.put("viewByOwner", viewByOwner)

      if viewByOwner || currentUserOpt.moderator then
        mv.getModel.put("deletedTopicsPresent", Boolean.box(topicListService.hasDeletedUserTopics(user)))

      if currentUserOpt.moderator then
        mv.getModel.put("deletedCommentsPresent", Boolean.box(commentReadService.hasDeletedComments(user)))

      val showFuzzy =
        !viewByOwner && {
          !currentUserOpt.authorized ||
          currentUserOpt.userOpt.exists(u => u.getScore < 100 || u.isFrozen || slowModeChecker.check(u).restricted)
        }

      if showFuzzy && userInfo.lastLogin != null then
        val tz = request.getAttribute("timezone").asInstanceOf[ZoneId]
        mv.getModel.put("lastLoginFuzzy", DateFormats.formatFuzzyDate(tz, userInfo.lastLogin))

      currentUserOpt
        .userOpt
        .foreach { currentUser =>
          if !viewByOwner then
            val ignoreList = ignoreListDao.get(currentUser.id)

            mv.getModel.put("ignored", ignoreList.contains(user.id))

            remarkDao
              .getRemark(currentUser, user)
              .foreach { remark =>
                mv.getModel.put("remark", remark)
              }
        }

      if viewByOwner then
        currentUserOpt
          .opt
          .foreach { implicit authorized =>
            mv.getModel.put("hasRemarks", remarkDao.hasRemarks(user))
            val userpicCheck = editProfileChecker.checkLoadUserpic
            mv.getModel.put("canLoadUserpic", userpicCheck.permitted)
            mv.getModel.put("canLoadUserpicReason", userpicCheck.reason)
          }

      val userinfo = userInfo.text

      if !Strings.isNullOrEmpty(userinfo) then
        mv.getModel
          .put(
            "userInfoText",
            textService.renderCommentText(
              MessageText(userinfo, userInfo.markup),
              !topicPermissionService.followAuthorLinks(user)))

      mv.addObject("favoriteTags", userTagService.favoritesGet(user))

      if viewByOwner || currentUserOpt.moderator then
        mv.addObject("ignoreTags", userTagService.ignoresGet(user))

        val logItems = userLogDao.getLogItems(user, currentUserOpt.moderator)
        if logItems.nonEmpty then
          val timezone = request.getAttribute("timezone").asInstanceOf[ZoneId]

          mv.addObject("userlog", userLogPrepareService.prepare(logItems, timezone).asJava)

        mv.getModel.put("draftsCount", Int.box(topicDao.countDrafts(user)))
        mv.getModel.put("invitedUsers", userService.getAllInvitedUsers(user).asJava)

        val slowModeCheck = slowModeChecker.check(user)
        mv.getModel.put("slowMode", slowModeCheck.restricted)
        mv.getModel.put("slowModeReason", slowModeCheck.reason)

      userStatsF
        .map { userStat =>
          mv.getModel.put("userStat", userStat)

          mv
        }
        .asJava
    }

  @RequestMapping(path = Array("/whois.jsp"))
  def getInfo(
      @RequestParam("nick")
      nick: String) = new RedirectView("/people/" + URLEncoder.encode(nick, StandardCharsets.UTF_8) + "/profile")

  /** Обрабатываем исключительную ситуацию для забаненого пользователя
    */
  @ExceptionHandler(Array(classOf[UserBanedException])) @ResponseStatus(HttpStatus.FORBIDDEN)
  def handleUserBanedException(ex: UserBanedException) = new ModelAndView("errors/user-banned", "exception", ex)

  @ExceptionHandler(Array(classOf[UserNotFoundException])) @ResponseStatus(HttpStatus.NOT_FOUND)
  def handleUserNotFound(ex: UserNotFoundException): ModelAndView =
    logger.debug("User not found {}", ex.toString)

    val mav = new ModelAndView("errors/good-penguin")

    mav.addObject("msgTitle", "Ошибка: пользователя не существует")
    mav.addObject("msgHeader", "Пользователя не существует")
    mav.addObject("msgMessage", "")

    mav

  private def getFreezeDurations(user: User): Seq[String] =
    val recentFreeze =
      user.frozenUntil != null && user.frozenUntil.toInstant.isAfter(OffsetDateTime.now().minusYears(2).toInstant)

    val baseFreezeDurations =
      if recentFreeze then
        UserModificationController.LongFreezeDurations
      else
        UserModificationController.FreezeDurations

    (
      if user.isFrozen then
        UserModificationController.Unfreeze ++ baseFreezeDurations
      else
        baseFreezeDurations
    ).keys.toSeq

  @RequestMapping(
    value = Array("/people/{nick}/profile"),
    method = Array(RequestMethod.GET, RequestMethod.HEAD),
    params = Array("year-stats")) @ResponseBody
  def yearStats(
      @PathVariable
      nick: String,
      request: HttpServletRequest): CompletionStage[Json] =
    MaybeAuthorized { currentUser =>
      val user = userService.getUser(nick)

      if !currentUser.moderator && user.blocked then
        throw new AccessViolationException("Пользователь заблокирован")

      val timezone = request.getAttribute("timezone").asInstanceOf[ZoneId]

      userStatisticsService.getYearStats(user, timezone).map(_.asJson).asJava
    }
end WhoisController
