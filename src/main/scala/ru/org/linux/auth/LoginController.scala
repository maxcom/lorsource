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
package ru.org.linux.auth

import java.time.ZoneId
import java.util.concurrent.CompletionStage

import scala.concurrent.{blocking, Future, Promise}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.MapHasAsJava
import scala.jdk.FutureConverters.FutureOps
import scala.util.{Random, Try}
import scala.util.control.NonFatal

import com.typesafe.scalalogging.StrictLogging
import jakarta.servlet.http.{Cookie, HttpServletRequest, HttpServletResponse}
import org.apache.pekko.actor.Scheduler
import org.apache.pekko.actor.typed.ActorRef
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.security.authentication.*
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.{UserDetailsService, UsernameNotFoundException}
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler
import org.springframework.stereotype.Controller
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.{ModelAttribute, RequestAttribute, RequestMapping, RequestMethod,
  RequestParam}
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AuthUtil.MaybeAuthorized
import ru.org.linux.auth.LoginController.delayResponse
import ru.org.linux.email.EmailService
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.spring.SiteConfig
import ru.org.linux.user.{UserDao, UserPermissionService, UserService}

@Controller
class LoginController(
    userDao: UserDao,
    userDetailsService: UserDetailsService,
    userService: UserService,
    rememberMeServices: GenerationBasedTokenRememberMeServices,
    captchaService: CaptchaService,
    loginAttemptCache: LoginAttemptCache,
    authenticationManager: AuthenticationManager,
    scheduler: Scheduler,
    siteConfig: SiteConfig,
    emailService: EmailService,
    @Qualifier("realtimeHubWS")
    realtimeHubWS: ActorRef[RealtimeEventHub.Protocol])
    extends StrictLogging:

  @RequestMapping(value = Array("/login_process"), method = Array(RequestMethod.POST))
  def loginProcess(
      @ModelAttribute("loginForm")
      form: LoginForm,
      bindingResult: BindingResult,
      request: HttpServletRequest,
      response: HttpServletResponse,
      @RequestAttribute(name = "timezone")
      tz: ZoneId): CompletionStage[ModelAndView] =
    MaybeAuthorized { session =>
      if session.authorized then
        Future.successful(new ModelAndView(new RedirectView(safeRedirectUrl(form.redirectUrl)))).asJava
      else
        delayResponse(scheduler, siteConfig.loginDelayMinMillis, siteConfig.loginDelayMaxMillis):
          // метка ставится атомарно ДО проверки пароля: параллельная попытка с тем же IP/ником
          // требует captcha, а не выполняет bcrypt бесплатно; cancel() в finally снимает метку,
          // если попытка не завершилась явной неудачей (recordFailedAttempt заместил её — cancel no-op)
          val attempt = loginAttemptCache.beginAttempt(request.getRemoteAddr, form.nick)
          val requireCaptcha = session.ipBlockInfo.captchaRequired || attempt.captchaRequired

          try
            if requireCaptcha then
              captchaService.checkCaptcha(request, bindingResult)

            if bindingResult.hasErrors then
              loginErrorView(form, bindingResult, requireCaptcha)
            else
              try
                val auth = authenticate(form.nick, form.passwd)
                val userDetails = auth.getDetails.asInstanceOf[UserDetailsImpl]

                if !userDetails.getUser.activated then
                  loginAttemptCache.recordFailedAttempt(request.getRemoteAddr, form.nick)
                  bindingResult.reject(
                    "login.not_activated",
                    "Регистрация не завершена! Инструкция по активации отправлена на указанный при регистрации email.")
                  // captcha is required after the first failed attempt (see LoginAttemptCache)
                  loginErrorView(form, bindingResult, requireCaptcha = true)
                else
                  SecurityContextHolder.getContext.setAuthentication(auth)
                  rememberMeServices.loginSuccess(request, response, auth, form.rememberMe)

                  val user = userDetails.getUser
                  val ip = request.getRemoteAddr

                  val knownNetwork = userService.sameNetworkAsLastLogin(user, ip)

                  AuthUtil.updateLastLogin(auth, userService, ip)

                  if user.hasEmail && UserPermissionService.shouldNotifyLogin(user) && !knownNetwork then
                    // Fire-and-forget: сбой SMTP-отправки никогда не влияет на процесс входа.
                    Future:
                      blocking:
                        try
                          emailService.sendLoginNotification(user, ip, tz)
                        catch
                          case NonFatal(e) =>
                            logger.warn(s"Login notification email failed for ${user.nick} (ip=$ip): {}", e.toString)

                  new ModelAndView(new RedirectView(safeRedirectUrl(form.redirectUrl)))
                end if
              catch
                case e: LockedException =>
                  logger.warn("Login of {} failed; remote IP: {}; {}", form.nick, request.getRemoteAddr, e.toString)
                  new ModelAndView(new RedirectView(s"/people/${form.nick}/profile"))
                case e @ (_: AccountStatusException | _: BadCredentialsException | _: UsernameNotFoundException) =>
                  logger.warn("Login of {} failed; remote IP: {}; {}", form.nick, request.getRemoteAddr, e.toString)
                  loginAttemptCache.recordFailedAttempt(request.getRemoteAddr, form.nick)
                  bindingResult.reject(
                    "login.failed",
                    "Ошибка авторизации. Неправильное имя пользователя, e-mail или пароль.")
                  // captcha is required after the first failed attempt (see LoginAttemptCache)
                  loginErrorView(form, bindingResult, requireCaptcha = true)
            end if
          finally
            attempt.cancel()
          end try
    }

  @RequestMapping(value = Array("/logout"), method = Array(RequestMethod.POST))
  def logout(request: HttpServletRequest, response: HttpServletResponse): ModelAndView =
    val auth = SecurityContextHolder.getContext.getAuthentication

    val userId = Option(auth)
      .flatMap(a => Option(a.getPrincipal))
      .collect { case user: UserDetailsImpl =>
        user.getUser.id
      }

    if auth != null then
      new SecurityContextLogoutHandler().logout(request, response, auth)

    clearCookie(response, "remember_me")
    clearCookie(response, "JSESSIONID")

    userId.foreach(RealtimeEventHub.closeUserSessions(realtimeHubWS, _))

    new ModelAndView(new RedirectView("/login.jsp"))

  @RequestMapping(value = Array("/logout_all_sessions"), method = Array(RequestMethod.POST))
  def logoutAllDevices(request: HttpServletRequest, response: HttpServletResponse): ModelAndView =
    if AuthUtil.isSessionAuthorized then
      userDao.unloginAllSessions(AuthUtil.getCurrentUser)
    logout(request, response)

  @RequestMapping(value = Array("/logout", "/logout_all_sessions"), method = Array(RequestMethod.GET))
  def logoutLink: ModelAndView =
    if AuthUtil.isSessionAuthorized then
      new ModelAndView(new RedirectView("/people/" + AuthUtil.getNick + "/profile"))
    else
      new ModelAndView(new RedirectView("/login.jsp"))

  @RequestMapping(value = Array("/login.jsp"), method = Array(RequestMethod.GET, RequestMethod.HEAD))
  def loginForm(
      @RequestParam(value = "from", required = false)
      from: String,
      request: HttpServletRequest): ModelAndView =
    MaybeAuthorized { session =>
      val form = new LoginForm()
      form.redirectUrl = safeRedirectUrl(Option(from).getOrElse(""))

      if session.authorized then
        new ModelAndView(new RedirectView(safeRedirectUrl(form.redirectUrl)))
      else
        val requireCaptcha =
          session.ipBlockInfo.captchaRequired || loginAttemptCache.requireCaptchaForIp(request.getRemoteAddr)
        new ModelAndView(
          "login-form",
          Map("loginForm" -> form, "requireCaptcha" -> requireCaptcha.asInstanceOf[AnyRef]).asJava)
    }

  private def loginErrorView(form: LoginForm, bindingResult: BindingResult, requireCaptcha: Boolean): ModelAndView =
    val mav = new ModelAndView("login-form")
    mav.addObject("loginForm", form)
    mav.addObject(BindingResult.MODEL_KEY_PREFIX + "loginForm", bindingResult)
    mav.addObject("requireCaptcha", requireCaptcha)
    mav

  private def clearCookie(response: HttpServletResponse, name: String): Unit =
    val cookie = new Cookie(name, null)
    cookie.setMaxAge(0)
    cookie.setPath("/")
    response.addCookie(cookie)

  // Authenticates the user and returns an Authentication whose principal reflects the *current*
  // stored password. DaoAuthenticationProvider may upgrade the password hash (legacy jasypt ->
  // bcrypt) during authentication, but the Authentication it returns still carries the pre-upgrade
  // principal. Since the app is stateless and relies on the password-signed remember-me cookie, the
  // cookie must be signed with the upgraded hash; otherwise it would be rejected on the next request.
  private def authenticate(username: String, password: String): UsernamePasswordAuthenticationToken =
    val token = new UsernamePasswordAuthenticationToken(username, password)
    token.setDetails(userDetailsService.loadUserByUsername(username).asInstanceOf[UserDetailsImpl])

    val auth = authenticationManager.authenticate(token)

    val refreshed = userDetailsService.loadUserByUsername(username).asInstanceOf[UserDetailsImpl]
    val result = UsernamePasswordAuthenticationToken.authenticated(refreshed, null, auth.getAuthorities)
    result.setDetails(refreshed)
    result

  private def safeRedirectUrl(from: String): String = LoginController.safeRedirectUrl(from)
end LoginController

object LoginController:
  // Sanitizes the post-login redirect target. `from` is attacker-controllable via the `from`
  // query parameter, so only same-site relative paths are allowed; anything else falls back to "/".
  def safeRedirectUrl(from: String): String =
    if isLocalRedirect(from) then
      from
    else
      "/"

  // Accepts only same-site relative paths: "/" or "/path...".
  // Rejects "//host" and "/\host" (protocol-relative variants that browsers normalize to off-site
  // absolute URLs), and anything not starting with "/". Raw ASCII control characters are rejected
  // too: browsers strip tab/CR/LF from URLs before parsing (WHATWG URL standard), so "/<TAB>/evil.com"
  // would otherwise become protocol-relative "//evil.com".
  private def isLocalRedirect(url: String): Boolean =
    url != null && url.nonEmpty && url.charAt(0) == '/' &&
      (url.length == 1 || (url.charAt(1) != '/' && url.charAt(1) != '\\')) && !url.exists(c => c < ' ' || c == '\u007f')

  /** Случайная задержка из включительного диапазона [minMillis, maxMillis]; maxMillis >= minMillis. */
  def delayMillis(minMillis: Int, maxMillis: Int): Int = Random.nextInt(maxMillis - minMillis + 1) + minMillis

  def delayResponse[T](scheduler: Scheduler, minMillis: Int, maxMillis: Int)(resp: => T): CompletionStage[T] =
    val r = Try(resp)
    val delay = delayMillis(minMillis, maxMillis)

    if delay <= 0 then
      Future.fromTry(r).asJava
    else
      val p = Promise[T]()

      scheduler.scheduleOnce(delay.millis):
        p.complete(r)

      p.future.asJava
end LoginController
