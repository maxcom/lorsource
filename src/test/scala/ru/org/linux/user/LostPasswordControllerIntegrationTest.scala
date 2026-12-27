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

import jakarta.mail.internet.InternetAddress
import munit.FunSuite
import org.apache.pekko.actor.Scheduler
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{mock, reset, verify}
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.{Bean, Configuration}
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.web.WebAppConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.{asyncDispatch, get, post}
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.{request, status, view}
import org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup
import org.springframework.web.context.WebApplicationContext
import scalikejdbc.*

import ru.org.linux.PekkoConfiguration
import ru.org.linux.auth.{CaptchaService, IpBlockInfo, SecretTokenService, UserDetailsImpl}
import ru.org.linux.email.EmailService
import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.scalikejdbc.Transaction.given
import ru.org.linux.spring.SiteConfig
import ru.org.linux.test.TransactionalTestSupport
import ru.org.linux.topic.TopicIntegrationTestConfiguration

@Configuration
class LostPasswordControllerIntegrationTestConfiguration:
  /** Настоящий EmailService отправляет письмо через Transport.send на localhost, где SMTP в тестах нет. */
  @Bean
  def emailService: EmailService = mock(classOf[EmailService])

  @Bean
  def lostPasswordController(
      userService: UserService,
      emailService: EmailService,
      userPermissionService: UserPermissionService,
      secretTokenService: SecretTokenService,
      captchaService: CaptchaService,
      scheduler: Scheduler,
      siteConfig: SiteConfig): LostPasswordController =
    LostPasswordController(
      userService,
      emailService,
      userPermissionService,
      secretTokenService,
      captchaService,
      scheduler,
      siteConfig)

  @Bean
  def resetPasswordController(
      userDao: UserDao,
      userService: UserService,
      secretTokenService: SecretTokenService,
      userPermissionService: UserPermissionService): ResetPasswordController =
    ResetPasswordController(userDao, userService, secretTokenService, userPermissionService)
end LostPasswordControllerIntegrationTestConfiguration

/** Выход модератора из «сброшен пароль — нет входа»: пока он вошёл, он сам запрашивает письмо с кодом на свой email
  * (пароль модератора сбрасывается по email только по запросу вошедшего модератора) и сбрасывает пароль по коду из
  * письма. Отказы чужим проверяет PasswordResetWebTest.
  */
@WebAppConfiguration
@ContextConfiguration(classes = Array(
  classOf[TopicIntegrationTestConfiguration],
  classOf[PekkoConfiguration],
  classOf[LostPasswordControllerIntegrationTestConfiguration]))
class LostPasswordControllerIntegrationTest extends FunSuite with TransactionalTestSupport:
  private val Password = "passwd"
  private val NewPasswordPrefix = "Ваш новый пароль: "
  private val ResetSentMessage = "Инструкция по сбросу пароля была отправлена на ваш email"

  @Autowired
  var wac: WebApplicationContext = scala.compiletime.uninitialized

  @Autowired
  var userService: UserService = scala.compiletime.uninitialized

  @Autowired
  var userDao: UserDao = scala.compiletime.uninitialized

  @Autowired
  var secretTokenService: SecretTokenService = scala.compiletime.uninitialized

  @Autowired
  var passwordEncoder: PasswordEncoder = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  /** Подмена из LostPasswordControllerIntegrationTestConfiguration: письмо не уходит, код из него забирает тест. */
  @Autowired
  var emailService: EmailService = scala.compiletime.uninitialized

  private var mockMvc: MockMvc = scala.compiletime.uninitialized
  private var moderator: User = scala.compiletime.uninitialized

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)

    // мок общий на весь кешируемый контекст
    reset(emailService)

    moderator = createModerator()

    val defaultReq = get("/")
    defaultReq.requestAttr("currentUser", userService.getAnonymous)
    defaultReq.requestAttr("ipBlockInfo", IpBlockInfo("127.0.0.1"))
    // Атрибут ставит CommonContextFilter — для анонимов и IP, отмеченных модераторами. Тест посылает запросы от
    // вошедшего модератора, но @RequestAttribute обязателен: без атрибута ответ 400
    defaultReq.requestAttr("captchaRequired", false)

    val builder = webAppContextSetup(wac)
    builder.defaultRequest(defaultReq)
    mockMvc = builder.build()
  end beforeEach

  override def afterEach(context: AfterEach): Unit =
    SecurityContextHolder.clearContext()
    super.afterEach(context)

  /** Активированный модератор (без прав администратора) с email: в demo.db у модераторов среза нет email, тест заводит
    * своего — в транзакции, которая откатывается.
    */
  private def createModerator(): User =
    val nick = s"modreset${System.nanoTime().toString.takeRight(10)}"
    val (id, _) = userService.createUser(
      nick,
      Password,
      new InternetAddress(s"$nick@example.com"),
      "127.0.0.1",
      None,
      None)

    springDB.localTx:
      sql"UPDATE users SET activated = true, canmod = true WHERE id = $id".update.apply()

    userService.getUser(nick)

  /** Вход модератором: ROLE_MODERATOR выдаётся при activated && canmod (UserDetailsServiceImpl). */
  private def loginAsModerator(): Unit =
    val authorities = java
      .util
      .List
      .of[GrantedAuthority](new SimpleGrantedAuthority("ROLE_ANONYMOUS"), new SimpleGrantedAuthority("ROLE_MODERATOR"))
    val details = new UserDetailsImpl(moderator, authorities, Profile.DEFAULT)

    SecurityContextHolder
      .getContext
      .setAuthentication(new UsernamePasswordAuthenticationToken(details, null, authorities))

  /** Страница показывает новый пароль экранированным (StringUtil.escapeHtml) — здесь обратная замена. */
  private def unescapeHtml(escaped: String): String =
    List("&lt;" -> "<", "&gt;" -> ">", "&quot;" -> "\"", "&#39;" -> "'", "&amp;" -> "&").foldLeft(escaped):
      case (text, (entity, char)) =>
        text.replace(entity, char)

  test("модератор запрашивает письмо с кодом и сбрасывает пароль по коду из него"):
    loginAsModerator()

    // Контроллер отвечает CompletionStage, и ответ разбирается повторным запросом asyncDispatch. Этот контекст читает
    // только config.properties.dist (TopicIntegrationTestConfiguration), а не config-test.properties, поэтому ответ
    // задерживается на 1–3 с (LoginDelayMin/Max): asyncDispatch ждёт результат — это не зависание
    val started =
      mockMvc
        .perform(post("/lostpwd.jsp").param("email", moderator.email))
        .andExpect(request().asyncStarted())
        .andReturn

    val sent =
      mockMvc.perform(asyncDispatch(started)).andExpect(status().isOk).andExpect(view().name("action-done")).andReturn

    assertEquals(sent.getModelAndView.getModel.get("message"), ResetSentMessage)

    val code = ArgumentCaptor.forClass(classOf[String])

    verify(emailService).sendPasswordReset(any[User](), code.capture())

    val resetDate = userDao.getResetDate(moderator)

    assert(
      secretTokenService.verifyResetCode(moderator.nick, moderator.email, resetDate, code.getValue),
      "код в письме должен подходить к дате сброса")

    val reset =
      mockMvc
        .perform(post("/reset-password").param("nick", moderator.nick).param("code", code.getValue))
        .andExpect(status().isOk)
        .andExpect(view().name("action-done"))
        .andReturn

    val bigMessage = reset.getModelAndView.getModel.get("bigMessage").toString

    assert(bigMessage.startsWith(NewPasswordPrefix), bigMessage)

    val newPassword = unescapeHtml(bigMessage.stripPrefix(NewPasswordPrefix))

    assert(passwordEncoder.matches(newPassword, userService.getUser(moderator.nick).password), "новый пароль сохранён")
end LostPasswordControllerIntegrationTest
