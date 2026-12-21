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

import scala.collection.immutable.ListMap
import scala.jdk.CollectionConverters.*

import jakarta.servlet.ServletRequest
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.{PathVariable, RequestMapping, RequestMethod, RequestParam}
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AccessViolationException
import ru.org.linux.auth.AuthUtil.AuthorizedOnly
import ru.org.linux.rights.EditProfileChecker
import ru.org.linux.site.{BadInputException, DefaultProfile, Theme}
import ru.org.linux.tracker.TrackerFilterEnum
import ru.org.linux.user.UserPermissionService.DeprecatedFeaturesScore

@Controller @RequestMapping(path = Array("/people/{nick}/settings"))
class EditSettingsController(profileDao: ProfileDao, editProfileChecker: EditProfileChecker):
  @RequestMapping(method = Array(RequestMethod.GET))
  def showForm(
      @PathVariable
      nick: String): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      if !(currentUser.user.nick == nick) then
        throw new AccessViolationException("Not authorized")

      val params = new util.HashMap[String, AnyRef]

      val nonDeprecatedThemes = Theme.THEMES.asScala.view.filterNot(_.isDeprecated).map(_.getId).toVector

      if currentUser.user.score >= DeprecatedFeaturesScore then
        params.put("stylesList", Theme.THEMES.asScala.map(_.getId).asJava)
      else if DefaultProfile.getTheme(currentUser.profile.style).isDeprecated then
        params.put("stylesList", (nonDeprecatedThemes :+ currentUser.profile.style).asJava)
      else
        params.put("stylesList", nonDeprecatedThemes.asJava)

      params.put("trackerModes", TrackerFilterEnum.values.filter(_.canBeDefault))

      params.put("topicsValues", (DefaultProfile.TopicsValues + currentUser.profile.topics).toSeq.sorted.asJava)
      params.put("messagesValues", (DefaultProfile.CommentsValues + currentUser.profile.messages).toSeq.sorted.asJava)

      params.put("format_mode", currentUser.profile.formatMode.formId)

      val allFormats = UserPermissionService.allowedFormats(currentUser.user)

      val allowedFormats =
        if currentUser.user.score >= DeprecatedFeaturesScore || currentUser.profile.formatMode.deprecated then
          allFormats
        else
          allFormats.filterNot(_.deprecated)

      params.put("formatModes", allowedFormats.toSeq.sorted.view.map(m => m.formId -> m.title).to(ListMap).asJava)

      params.put("avatarsList", DefaultProfile.getAvatars.asJava)

      val userpicCheck = editProfileChecker.checkLoadUserpic
      params.put("canLoadUserpic", Boolean.box(userpicCheck.permitted))
      params.put("canLoadUserpicReason", userpicCheck.reason)

      new ModelAndView("edit-settings", params)
    }

  @RequestMapping(method = Array(RequestMethod.POST))
  def updateSettings(
      request: ServletRequest,
      @RequestParam("topics")
      topics: Int,
      @RequestParam("messages")
      messages: Int,
      @RequestParam("format_mode")
      formatMode: String,
      @PathVariable
      nick: String): ModelAndView =
    AuthorizedOnly { currentUser =>
      if !(currentUser.user.nick == nick) then
        throw new AccessViolationException("Not authorized")
      if !(DefaultProfile.TopicsValues.contains(topics) || topics == currentUser.profile.topics) then
        throw new BadInputException("некорректное число тем")
      if !(DefaultProfile.CommentsValues.contains(messages) || messages == currentUser.profile.messages) then
        throw new BadInputException("некорректное число комментариев")
      if !DefaultProfile.isStyle(request.getParameter("style")) then
        throw new BadInputException("неправльное название темы")

      if !UserPermissionService.allowedFormats(currentUser.user).map(_.formId).contains(formatMode) then
        throw new BadInputException("некорректный режим форматирования")

      val builder = new ProfileBuilder(currentUser.profile)

      builder.setTopics(topics)
      builder.setMessages(messages)
      builder.setShowPhotos("on" == request.getParameter("photos"))
      builder.setHideAdsense("on" == request.getParameter("hideAdsense"))
      builder.setShowGalleryOnMain("on" == request.getParameter("mainGallery"))
      builder.setFormatMode(formatMode)
      builder.setStyle(request.getParameter("style"))
      builder.setOldTracker("on" == request.getParameter("oldTracker"))
      builder.setOldNotifications("on" == request.getParameter("oldNotifications"))
      builder.setTrackerMode(
        TrackerFilterEnum.getByValue(request.getParameter("trackerMode")).getOrElse(DefaultProfile.DefaultTrackerMode))

      val avatar = request.getParameter("avatar")
      if !DefaultProfile.getAvatars.contains(avatar) then
        throw new BadInputException("invalid avatar value")

      builder.setAvatarMode(avatar)
      builder.setReactionNotification("on" == request.getParameter("reactionNotification"))

      profileDao.writeProfile(currentUser.user, builder)

      new ModelAndView(new RedirectView("/people/" + nick + "/profile"))
    }
end EditSettingsController
