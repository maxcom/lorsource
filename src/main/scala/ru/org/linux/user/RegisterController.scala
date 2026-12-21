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

import scala.annotation.unused
import scala.jdk.CollectionConverters.*

import com.typesafe.scalalogging.StrictLogging
import io.circe.Json
import io.circe.syntax.EncoderOps
import jakarta.mail.internet.InternetAddress
import jakarta.servlet.http.{HttpServletRequest, HttpServletResponse}
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.security.authentication.{AuthenticationManager, BadCredentialsException,
  UsernamePasswordAuthenticationToken}
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Controller
import org.springframework.validation.{BeanPropertyBindingResult, Errors}
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.*
import ru.org.linux.auth.AuthUtil.AuthorizedOnly
import ru.org.linux.email.EmailService
import ru.org.linux.util.{ExceptionBindingErrorProcessor, LorHttpUtils, StringUtil}

@Controller
class RegisterController(
    captcha: CaptchaService,
    rememberMeServices: GenerationBasedTokenRememberMeServices,
    @Qualifier("authenticationManager")
    authenticationManager: AuthenticationManager,
    userDetailsService: UserDetailsServiceImpl,
    userDao: UserDao,
    emailService: EmailService,
    userService: UserService,
    secretTokenService: SecretTokenService,
    emailDomainsBlockDao: EmailDomainsBlockDao,
    userPermissionService: UserPermissionService)
    extends StrictLogging:
  private val registerRequestValidator = new RegisterRequestValidator(emailDomainsBlockDao)

  @RequestMapping(value = Array("/register.jsp"), method = Array(RequestMethod.GET))
  def register(
      @unused @ModelAttribute("form")
      form: RegisterRequest,
      response: HttpServletResponse): ModelAndView =
    AuthUtil.MaybeAuthorized { session =>
      if session.authorized then
        new ModelAndView(new RedirectView("/people/" + session.user.nick + "/profile"))
      else
        response.setHeader("Cache-Control", "no-store, no-cache, must-revalidate")

        if userPermissionService.canRegister(session.ipBlockInfo) then
          new ModelAndView("register", "permit", secretTokenService.makeRegisterPermit())
        else
          new ModelAndView("no-register")
    }

  @RequestMapping(value = Array("/register.jsp"), method = Array(RequestMethod.POST))
  def doRegister(
      request: HttpServletRequest,
      @Validated @ModelAttribute("form")
      form: RegisterRequest,
      errors: Errors,
      @RequestParam(required = false)
      permit: String): ModelAndView =
    if permit == null || !secretTokenService.checkRegisterPermit(permit) then
      new ModelAndView("no-register")
    else
      if !errors.hasErrors then
        captcha.checkCaptcha(request, errors)

        if userDao.isUserExists(form.getNick) || userDao.hasSimilarUsers(form.getNick) then
          errors.rejectValue("nick", null, "Это имя пользователя уже используется. Пожалуйста выберите другое имя.")

        userService
          .getByEmail(form.getEmail, searchBlocked = true)
          .foreach { byEmail =>
            if !byEmail.blocked || userService.wasRecentlyBlocker(byEmail) then
              errors.rejectValue(
                "email",
                null,
                "пользователь с таким e-mail уже зарегистрирован. " +
                  "Если вы забыли параметры своего аккаунта, воспользуйтесь формой восстановления пароля."
              )
          }

      if !errors.hasErrors then
        val mail = new InternetAddress(form.getEmail.toLowerCase)
        val (userid, regdate) = userService.createUser(
          nick = form.getNick,
          password = form.getPassword,
          mail = mail,
          ip = request.getRemoteAddr,
          userAgent = Option(request.getHeader("user-agent")),
          language = Option(request.getHeader("accept-language"))
        )

        logger.info(s"Зарегистрирован пользователь ${form.getNick} (id=$userid) ${LorHttpUtils.getRequestIP(request)}")

        emailService.sendRegistrationEmail(form.getNick, mail.getAddress, regdate, isNew = true)

        new ModelAndView(
          "action-done",
          Map(
            "message" -> "Добавление пользователя прошло успешно",
            "bigMessage" -> (
              "Ожидайте письма с кодом активации. Учетные записи, не прошедшие активацию, " +
                "автоматически удаляются через 12 часов."
            )
          ).asJava
        )
      else
        val params = Map("permit" -> permit)
        new ModelAndView("register", params.asJava)
      end if

  private def activationFormParams(nick: String, activation: String) =
    val nickSanitized = Option(nick).filter(StringUtil.checkLoginName).orNull
    val activationSanitized = Option(activation).filter(_.forall(_.isLetterOrDigit)).orNull

    Map("nick" -> nickSanitized, "activation" -> activationSanitized)

  private def captchaErrorMessage(errors: Errors): String =
    errors.getAllErrors.asScala.map(_.getDefaultMessage).mkString("; ")

  @RequestMapping(value = Array("/activate", "/activate.jsp"), method = Array(RequestMethod.GET))
  def activateForm(
      @RequestParam(required = false)
      nick: String,
      @RequestParam(required = false)
      activation: String): ModelAndView = new ModelAndView("activate", activationFormParams(nick, activation).asJava)

  @RequestMapping(
    value = Array("/activate", "/activate.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("action"))
  def activateNew(
      request: HttpServletRequest,
      response: HttpServletResponse,
      @RequestParam
      activation: String,
      @RequestParam
      nick: String,
      @RequestParam
      passwd: String,
      @RequestParam(value = "rememberMe", required = false, defaultValue = "false")
      rememberMe: Boolean): ModelAndView =
    val captchaErrors = new BeanPropertyBindingResult(null, "activate")

    captcha.checkCaptcha(request, captchaErrors)

    if captchaErrors.hasErrors then
      val params =
        activationFormParams(nick, activation) +
          ("rememberMe" -> rememberMe) +
          ("error" -> captchaErrorMessage(captchaErrors))

      new ModelAndView("activate", params.asJava)
    else
      try
        val details = userDetailsService.loadUserByUsername(nick)

        if !details.getUser.activated then
          val token = new UsernamePasswordAuthenticationToken(nick, passwd)

          token.setDetails(details)

          val auth = authenticationManager.authenticate(token)
          val userDetails = auth.getDetails.asInstanceOf[UserDetailsImpl]

          val regdate = userDao.getUserInfo(userDetails.getUser).registrationDate

          if secretTokenService.verifyActivationCode(
              userDetails.getUser.nick,
              userDetails.getUser.email,
              regdate,
              activation)
          then
            logger.info(s"Activated user ${userDetails.getUser.nick}")
            userService.activateUser(userDetails.getUser)

            val updatedDetails = userDetailsService.loadUserByUsername(nick)
            token.setDetails(updatedDetails)
            val updatedAuth = authenticationManager.authenticate(token)

            SecurityContextHolder.getContext.setAuthentication(updatedAuth)
            rememberMeServices.loginSuccess(request, response, updatedAuth, rememberMe)
            AuthUtil.updateLastLogin(updatedAuth, userService, request.getRemoteAddr)

            new ModelAndView(new RedirectView("/help/welcome.md"))
          else
            logger.warn(s"Wrong activation code for ${userDetails.getUser.nick}")

            val params =
              activationFormParams(nick, activation) +
                ("rememberMe" -> rememberMe) +
                ("error" -> "Неправильный код активации")
            new ModelAndView("activate", params.asJava)
          end if
        else
          new ModelAndView(new RedirectView("/"))
        end if
      catch
        case _: UsernameNotFoundException =>
          val params =
            activationFormParams(nick, activation) +
              ("rememberMe" -> rememberMe) +
              ("error" -> "Пользователь не найден")
          new ModelAndView("activate", params.asJava)
        case _: BadCredentialsException =>
          val params =
            activationFormParams(nick, activation) +
              ("rememberMe" -> rememberMe) +
              ("error" -> "Неправильный логин или пароль")
          new ModelAndView("activate", params.asJava)
    end if
  end activateNew

  @RequestMapping(
    value = Array("/activate", "/activate.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("!action"))
  def activate(
      request: HttpServletRequest,
      @RequestAttribute("captchaRequired")
      captchaRequired: Boolean,
      @RequestParam
      activation: String): ModelAndView =
    AuthorizedOnly { currentUser =>
      val newEmail = userDao.getNewEmail(currentUser.user)

      if newEmail == null then
        throw new AccessViolationException("new_email == null?!")

      val captchaErrors = new BeanPropertyBindingResult(null, "activate")

      if captchaRequired then
        captcha.checkCaptcha(request, captchaErrors)

      val regdate = userDao.getUserInfo(currentUser.user).registrationDate

      if captchaErrors.hasErrors then
        val params =
          activationFormParams(currentUser.user.nick, activation) + ("error" -> captchaErrorMessage(captchaErrors))

        new ModelAndView("activate", params.asJava)
      else if !secretTokenService.verifyActivationCode(currentUser.user.nick, newEmail, regdate, activation) then
        val params = activationFormParams(currentUser.user.nick, activation) + ("error" -> "Неправильный код активации")

        new ModelAndView("activate", params.asJava)
      else
        userService.acceptNewEmail(currentUser.user, newEmail)

        new ModelAndView(new RedirectView("/people/" + currentUser.user.nick + "/profile"))
    }

  @ResponseBody @RequestMapping(path = Array("check-login"))
  def ajaxLoginCheck(
      @RequestParam
      nick: String): Json =
    (
      if nick.isEmpty then
        "Не задан nick."
      else if !StringUtil.checkLoginName(nick) then
        "Некорректное имя пользователя."
      else if nick != null && nick.length > UserConstants.MAX_NICK_LENGTH then
        "Слишком длинное имя пользователя."
      else if userDao.isUserExists(nick) || userDao.hasSimilarUsers(nick) then
        "Это имя пользователя уже используется. Пожалуйста выберите другое имя."
      else
        "true"
    )
    .asJson

  @InitBinder(Array("form"))
  def requestValidator(binder: WebDataBinder): Unit =
    binder.setValidator(registerRequestValidator)
    binder.setBindingErrorProcessor(new ExceptionBindingErrorProcessor)
end RegisterController
