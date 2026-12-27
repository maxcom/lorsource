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

import java.time.Instant

import scala.jdk.CollectionConverters.MapHasAsJava

import com.typesafe.scalalogging.StrictLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.util.UriComponentsBuilder

import ru.org.linux.auth.{AccessViolationException, SecretTokenService}
import ru.org.linux.auth.AuthUtil.ModeratorOnly
import ru.org.linux.util.StringUtil

object ResetPasswordController:
  /** Сброс пароля модератором — форма подтверждения и `usermod.jsp?action=reset-password` — защита чужой учётной
    * записи: новый пароль никому не показывается, а вход по cookie прекращается. Применённый к самому себе, он
    * оставляет модератора с неизвестным паролем и без входа, поэтому оба обработчика проверяют одно и то же.
    */
  def requireNotSelf(user: User, moderator: User): Unit =
    if user.id == moderator.id then
      throw new AccessViolationException(
        "Свой пароль меняется в настройках профиля («Профиль» → «Новый пароль»). Если старый пароль неизвестен — " +
          "нажмите «Получить забытый пароль» на своей странице профиля")
end ResetPasswordController

@Controller
class ResetPasswordController(
    userDao: UserDao,
    userService: UserService,
    secretTokenService: SecretTokenService,
    userPermissionService: UserPermissionService)
    extends StrictLogging:
  @RequestMapping(
    value = Array("/people/{nick}/profile"),
    method = Array(RequestMethod.GET, RequestMethod.HEAD),
    params = Array("reset-password"))
  def showModeratorForm(
      @PathVariable
      nick: String): ModelAndView =
    ModeratorOnly { moderator =>
      val user = userService.getUser(nick)

      ResetPasswordController.requireNotSelf(user, moderator.user)

      val modelAndView = new ModelAndView("confirm-password-reset")

      modelAndView.addObject("user", user)
      modelAndView.addObject(
        "whoisLink",
        UriComponentsBuilder.fromUriString("/people/{nick}/profile").buildAndExpand(nick).encode.toUriString)

      modelAndView
    }

  @RequestMapping(value = Array("/reset-password"), method = Array(RequestMethod.GET))
  def showCodeForm = new ModelAndView("reset-password-form")

  @RequestMapping(value = Array("/reset-password"), method = Array(RequestMethod.POST))
  def resetPassword(
      @RequestParam("nick")
      nick: String,
      @RequestParam("code")
      formCode: String): ModelAndView =
    val user = userService.getUser(nick)

    if !userPermissionService.canResetPasswordByCode(user) then
      throw new AccessViolationException("Пароль этого пользователя нельзя сбросить")

    val resetDate = userDao.getResetDate(user)

    val isExpired = resetDate.plus(UserPermissionService.ResetCodeMaxAge).isBefore(Instant.now)

    val isEpoch = resetDate == Instant.EPOCH

    if isEpoch || isExpired then
      throw new UserErrorException("Срок действия кода истёк (24 часа). Запросите сброс пароля повторно.")

    if !secretTokenService.verifyResetCode(user.nick, user.email, resetDate, formCode) then
      logger.warn("Код проверки не совпадает; login={}", nick)

      throw new UserErrorException("Код не совпадает")
    else
      val password = userService.resetPassword(user)

      new ModelAndView(
        "action-done",
        Map(
          "message" -> "Установлен новый пароль",
          "bigMessage" -> ("Ваш новый пароль: " + StringUtil.escapeHtml(password))).asJava)
  end resetPassword

  /** Отказ в доступе — страница 403, как у остальных инструментов модератора. Без своего обработчика его показала бы
    * форма сброса по коду: AccessViolationException — подкласс UserErrorException.
    */
  @ExceptionHandler(Array(classOf[AccessViolationException])) @ResponseStatus(HttpStatus.FORBIDDEN)
  def handleAccessViolation(ex: AccessViolationException) = new ModelAndView("errors/code403", "exception", ex)

  @ExceptionHandler(Array(classOf[UserNotFoundException], classOf[UserErrorException]))
  def handleUserError(ex: Exception) = new ModelAndView("reset-password-form", "error", ex.getMessage)
end ResetPasswordController
