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

import com.google.common.base.Strings
import com.typesafe.scalalogging.StrictLogging
import jakarta.mail.internet.{AddressException, InternetAddress}
import jakarta.servlet.http.{HttpServletRequest, HttpServletResponse}
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException
import org.springframework.security.authentication.{AuthenticationManager, UsernamePasswordAuthenticationToken}
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.validation.Errors
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.*
import ru.org.linux.auth.AuthUtil.AuthorizedOnly
import ru.org.linux.email.EmailService
import ru.org.linux.markup.MarkupType
import ru.org.linux.rights.{DeregisterChecker, EditProfileChecker, IpBlockChecker}
import ru.org.linux.util.{ExceptionBindingErrorProcessor, StringUtil, URLUtil}

@Controller @RequestMapping(Array("/people/{nick}/edit"))
class EditProfileController(
    rememberMeServices: GenerationBasedTokenRememberMeServices,
    authenticationManager: AuthenticationManager,
    userDetailsService: UserDetailsServiceImpl,
    userDao: UserDao,
    userService: UserService,
    emailService: EmailService,
    emailDomainsBlockDao: EmailDomainsBlockDao,
    editProfileChecker: EditProfileChecker,
    deregisterChecker: DeregisterChecker)
    extends StrictLogging:
  private val validator = new EditProfileRequestValidator(emailDomainsBlockDao)

  @RequestMapping(method = Array(RequestMethod.GET))
  def show(
      @ModelAttribute("form")
      form: EditProfileRequest,
      @PathVariable("nick")
      nick: String,
      response: HttpServletResponse): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      if currentUser.user.nick != nick then
        throw new AccessViolationException("Not authorized")

      val user = currentUser.user

      val userInfo = userDao.getUserInfo(user)

      val effectiveMarkup =
        if Strings.isNullOrEmpty(userInfo.text) || userInfo.text.trim.isEmpty then
          currentUser.profile.formatMode
        else
          userInfo.markup

      val mv = new ModelAndView("edit-profile")

      val userpicCheck = editProfileChecker.checkLoadUserpic
      mv.getModel.put("canLoadUserpic", userpicCheck.permitted)
      mv.getModel.put("canLoadUserpicReason", userpicCheck.reason)
      val editProfileInfoCheck = editProfileChecker.checkEditProfileInfo

      mv.getModel.put("canEditInfo", editProfileInfoCheck.permitted)
      mv.getModel.put("canEditInfoReason", editProfileInfoCheck.reason)

      putDeregisterPermission(mv)

      mv.getModel.put("infoMarkupFormId", effectiveMarkup.formId)
      mv.getModel.put("infoMarkupTitle", effectiveMarkup.title)

      form.setEmail(user.email)
      form.setUrl(userInfo.url)
      form.setTown(userInfo.town)
      form.setName(user.getName)
      form.setInfo(userInfo.text)
      form.setInfoMarkup(effectiveMarkup.formId)

      response.setHeader("Cache-Control", "no-store, no-cache, must-revalidate")

      mv
    }

  @RequestMapping(method = Array(RequestMethod.POST))
  def edit(
      request: HttpServletRequest,
      response: HttpServletResponse,
      @PathVariable("nick")
      nick: String,
      @Validated @ModelAttribute("form")
      form: EditProfileRequest,
      errors: Errors): ModelAndView =
    AuthorizedOnly { implicit currentUser =>
      if currentUser.user.nick != nick then
        throw new AccessViolationException("Not authorized")

      val newPassword = Option(Strings.emptyToNull(form.getPassword))

      if newPassword.exists(_.equalsIgnoreCase(nick)) then
        errors.reject(null, "пароль не может совпадать с логином")

      val mail = Option(form.getEmail)
        .filter(_.nonEmpty)
        .flatMap { mail =>
          try
            Some(new InternetAddress(mail))
          catch
            case e: AddressException =>
              errors.rejectValue("email", null, "Некорректный e-mail: " + e.getMessage)
              None
        }

      val url = Option(form.getUrl).filter(_.nonEmpty).map(URLUtil.fixURL).orNull

      // Имя и город хранятся в БД в исходном (raw) виде, экранирование при отображении
      // (whois.jsp c:out, server.jsp) и в userlog (UserLogPrepareService.escapeHtml)
      val name = Option(form.getName).filter(_.nonEmpty).orNull
      val town = Option(form.getTown).filter(_.nonEmpty).orNull
      val info = Option(form.getInfo).filter(_.nonEmpty).orNull

      val infoMarkup =
        if info != null then
          val formMarkup = Option(form.getInfoMarkup)
            .filter(_.nonEmpty)
            .flatMap { v =>
              try
                Some(MarkupType.ofFormId(v))
              catch
                case _: IllegalArgumentException =>
                  None
            }
            .getOrElse(currentUser.profile.formatMode)

          val allowedFormats = UserPermissionService.allowedFormats(currentUser.user)
          if !allowedFormats.contains(formMarkup) then
            currentUser.profile.formatMode
          else
            formMarkup
        else
          currentUser.profile.formatMode

      IpBlockChecker.check.checkOrError(errors)

      val user = currentUser.user

      if Strings.isNullOrEmpty(form.getOldpass) then
        errors.rejectValue("oldpass", null, "Для изменения регистрации нужен ваш пароль")
      else if !userService.matchPassword(user, form.getOldpass) then
        errors.rejectValue("oldpass", null, "Неверный пароль")

      val newEmail = mail.flatMap { mail =>
        if user.email != null && user.email == mail.getAddress.toLowerCase then
          None
        else
          if userDao.getByEmail(mail.getAddress.toLowerCase, false) != 0 then
            errors.rejectValue("email", null, "такой email уже используется")

          Some(mail.getAddress.toLowerCase)
      }

      val mv = new ModelAndView("edit-profile")

      val userpicCheck = editProfileChecker.checkLoadUserpic
      mv.getModel.put("canLoadUserpic", userpicCheck.permitted)
      mv.getModel.put("canLoadUserpicReason", userpicCheck.reason)
      val canEditProfileInfo = editProfileChecker.checkEditProfileInfo.permitted

      mv.getModel.put("canEditInfo", canEditProfileInfo)

      putDeregisterPermission(mv)

      mv.getModel.put("infoMarkupFormId", infoMarkup.formId)
      mv.getModel.put("infoMarkupTitle", infoMarkup.title)

      if !errors.hasErrors then
        if canEditProfileInfo then
          userService.updateUser(user, name, url, newEmail, town, newPassword, info, infoMarkup, request.getRemoteAddr)
        else
          userService.updateEmailPasswd(user, newEmail, newPassword, request.getRemoteAddr)

        // Обновление token-а аутентификации после смены пароля
        newPassword.foreach { newPassword =>
          updateAuthToken(request, response, user, newPassword)
        }

        newEmail match
          case Some(newEmail) =>
            try
              val regdate = userDao.getUserInfo(user).registrationDate
              emailService.sendRegistrationEmail(user.nick, newEmail, regdate, isNew = false)

              val msg =
                s"Обновление регистрации прошло успешно. " +
                  s"Ожидайте письма на ${StringUtil.escapeHtml(newEmail)} с кодом активации смены email."

              new ModelAndView("action-done", "message", msg)
            catch
              case ex: SMTPAddressFailedException =>
                logger.warn("Failed to send email to {}", newEmail, ex)
                errors.rejectValue(
                  "email",
                  null,
                  "Не удалось отправить письмо активации на указанный адрес. " + "Проверьте корректность e-mail.")
                mv
          case None =>
            new ModelAndView(new RedirectView("/people/" + user.nick + "/profile"))
        end match
      else
        mv
      end if
    }

  /** Состояние кнопки «Блокировка учетной записи» в меню профиля: она рисуется всегда, недоступная — с замочком и
    * причиной (DeregisterChecker).
    */
  private def putDeregisterPermission(mv: ModelAndView)(using session: AuthorizedSession): Unit =
    val check = deregisterChecker.check
    mv.getModel.put("canDeregister", check.permitted)
    mv.getModel.put("canDeregisterReason", check.reason)

  private def updateAuthToken(
      request: HttpServletRequest,
      response: HttpServletResponse,
      user: User,
      newPassword: String): Unit =
    try
      val token = new UsernamePasswordAuthenticationToken(user.nick, newPassword)
      val details = userDetailsService.loadUserByUsername(user.nick)

      token.setDetails(details)

      val auth = authenticationManager.authenticate(token)

      SecurityContextHolder.getContext.setAuthentication(auth)

      // Вид входа (сессионный или постоянный) хранится в cookie — перевыпускаем тот же: сайт без сессий, и другой
      // cookie у аутентификации нет
      rememberMeServices.loginSuccess(request, response, auth, !rememberMeServices.isSessionLogin(request))
    catch
      case ex: Exception =>
        logger.error("В этом месте не должно быть исключительных ситуаций. ", ex)

  @InitBinder(Array("form"))
  def requestValidator(binder: WebDataBinder): Unit =
    binder.setValidator(validator)
    binder.setBindingErrorProcessor(new ExceptionBindingErrorProcessor)
end EditProfileController
