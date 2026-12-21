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

package ru.org.linux.email

import java.io.{PrintWriter, StringWriter}
import java.net.URLEncoder
import java.sql.Timestamp
import java.time.ZoneId
import java.util.{Date, Properties}

import scala.jdk.CollectionConverters.*

import com.google.common.net.HttpHeaders
import com.typesafe.scalalogging.StrictLogging
import jakarta.mail.{Message, MessagingException, Session, Transport}
import jakarta.mail.internet.{InternetAddress, MimeMessage}
import jakarta.servlet.RequestDispatcher
import jakarta.servlet.http.HttpServletRequest
import org.apache.pekko.actor.ActorRef
import org.jspecify.annotations.Nullable
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service

import ru.org.linux.auth.SecretTokenService
import ru.org.linux.email.EmailService.createMessage
import ru.org.linux.exception.ExceptionMailingActor
import ru.org.linux.site.DateFormats
import ru.org.linux.spring.SiteConfig
import ru.org.linux.user.User

@Service
class EmailService(
    siteConfig: SiteConfig,
    @Qualifier("exceptionMailingActor")
    exceptionMailingActor: ActorRef,
    secretTokenService: SecretTokenService)
    extends StrictLogging:
  def sendRegistrationEmail(nick: String, email: String, regdate: Timestamp, isNew: Boolean): Unit =
    val regcode = secretTokenService.getActivationCode(nick, email, regdate)

    val text = new StringBuilder
    text.append("""
                  |Здравствуйте!
                  |
      """.stripMargin)

    if isNew then
      text.append("На форуме по адресу https://www.linux.org.ru/ появилась регистрационная запись,\n")
    else
      text.append("На форуме по адресу https://www.linux.org.ru/ была изменена регистрационная запись,\n")

    text.append(s"""
                   |в которой был указан ваш электронный адрес (e-mail).
                   |
                   |При заполнении регистрационной формы было указано следующее имя пользователя: '$nick'
                   |
                   |Если вы не понимаете, о чем идет речь - просто проигнорируйте это сообщение!
                   |
       """.stripMargin)

    if isNew then
      text.append("""
                    |Если же именно вы решили зарегистрироваться на форуме по адресу https://www.linux.org.ru/,
                    |то вам следует подтвердить свою регистрацию и тем самым активировать вашу учетную запись.
                    |
        """.stripMargin)
    else
      text.append("""
                    |Если же именно вы решили изменить свою регистрационную запись https://www.linux.org.ru/,
                    |то вам следует подтвердить свое изменение.
                    |
        """.stripMargin)

    text.append(s"""
                   |Для активации перейдите по ссылке:
                   |
                   |https://www.linux.org.ru/activate?nick=$nick&activation=${URLEncoder.encode(regcode, "utf-8")}
                   |
                   |(код активации: $regcode)
                   |
                   |Благодарим за регистрацию!
                   |
       """.stripMargin)

    sendRegistrationMail(email, text.toString())
  end sendRegistrationEmail

  private def sendRegistrationMail(email: String, text: String): Unit =
    val emailMessage = EmailService.createMessage
    emailMessage.setFrom(new InternetAddress("no-reply@linux.org.ru"))
    emailMessage.addRecipient(Message.RecipientType.TO, new InternetAddress(email))
    emailMessage.setSubject("Регистрация на Linux.org.ru")
    emailMessage.setSentDate(new Date)
    emailMessage.setText(text, "UTF-8")
    Transport.send(emailMessage)

    logger.info(s"Sent new/update registration email to $email")

  /** Отсылка E-mail администраторам.
    *
    * @param request
    *   данные запроса от web-клиента
    * @param exception
    *   исключение
    * @return
    *   Строку, содержащую состояние отсылки письма
    */
  def sendExceptionReport(
      request: HttpServletRequest,
      exception: Exception,
      @Nullable
      currentUser: User): String =
    val text = new StringBuilder

    if exception.getMessage == null then
      text.append(exception.getClass.getName)
    else
      text.append(exception.getMessage)

    text.append("\n\n")
    val attributeUrl = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI)
    if attributeUrl != null then
      text.append(s"Attribute URL: $attributeUrl\n")
    val forwardUrl = request.getAttribute(RequestDispatcher.FORWARD_REQUEST_URI)
    if forwardUrl != null then
      text.append(s"Forward URL: $forwardUrl\n")
    val mainUrl = siteConfig.getSecureUrlWithoutSlash
    text.append(s"${request.getMethod}: $mainUrl${request.getServletPath}")
    if request.getQueryString != null then
      text.append(s"?${request.getQueryString}")
    text.append('\n')
    text.append(s"IP: ${request.getRemoteAddr}\n")

    if currentUser != null then
      text.append(s"Current user: ${currentUser.nick}\n")

    text.append("Headers: ")

    for
      name <- request.getHeaderNames.asScala
      if !name.equalsIgnoreCase(HttpHeaders.COOKIE)
    do
      text.append(s"\n         $name: ${request.getHeader(name)}")

    text.append("\n\n")

    val exceptionStackTrace = new StringWriter
    exception.printStackTrace(new PrintWriter(exceptionStackTrace))
    text.append(exceptionStackTrace.toString)

    exceptionMailingActor ! ExceptionMailingActor.Report(exception.getClass, text.toString())

    "Произошла непредвиденная ошибка. Администраторы получили об этом сигнал."
  end sendExceptionReport

  @throws[MessagingException]
  def sendPasswordReset(user: User, resetCode: String): Unit =
    val msg = createMessage
    msg.setFrom(new InternetAddress("no-reply@linux.org.ru"))
    msg.addRecipient(Message.RecipientType.TO, new InternetAddress(user.email))
    msg.setSubject("Your password @linux.org.ru")
    msg.setSentDate(new Date)

    msg.setText(s"""Здравствуйте!
                   |
                   |Для сброса вашего пароля перейдите по ссылке https://www.linux.org.ru/reset-password
                   |
                   |Ваш ник ${user.nick}, код подтверждения: $resetCode
                   |
                   |Если это были не вы, то просто игнорируйте это письмо.
                   |
                   |Удачи!""".stripMargin)

    Transport.send(msg)

  /** Уведомление пользователя о новой аутентификации в его учётную запись.
    *
    * Администраторам письмо отправляется без ссылки на форму сброса пароля, т.к. сброс пароля по email для
    * администраторов запрещён (см. UserPermissionService.canResetPasswordByCode).
    *
    * @param user
    *   пользователь, выполнивший вход (должен иметь email)
    * @param ip
    *   IP-адрес, с которого выполнен вход
    * @param timezone
    *   часовой пояс пользователя для форматирования даты (из cookie "tz")
    */
  @throws[MessagingException]
  def sendLoginNotification(user: User, ip: String, timezone: ZoneId): Unit =
    val when = DateFormats.formatDefault(timezone, new Date)
    val loginInfo =
      s"""Здравствуйте!
         |
         |На форуме Linux.org.ru выполнен вход в учётную запись с вашим ником:
         |  ник: ${user.nick}
         |  дата: $when
         |  IP-адрес: $ip
         |
         |Если это были вы — проигнорируйте данное письмо.
         |""".stripMargin

    val footer =
      if user.isAdministrator then
        s"""
           |Если вход выполнен не вами, обратитесь к администрации сайта
           |для блокировки учётной записи и перевыпуска учётных данных.
           |
           |Удачи!""".stripMargin
      else
        s"""
           |Если вход выполнен не вами, рекомендуем немедленно сменить пароль.
           |Перейдите по ссылке, чтобы сбросить пароль:
           |  ${siteConfig.getSecureUrlWithoutSlash}/lostpwd.jsp
           |
           |Удачи!""".stripMargin

    val text = loginInfo + footer

    val msg = createMessage
    msg.setFrom(new InternetAddress("no-reply@linux.org.ru"))
    msg.addRecipient(Message.RecipientType.TO, new InternetAddress(user.email))
    msg.setSubject("Вход в учётную запись Linux.org.ru")
    msg.setSentDate(new Date)
    msg.setText(text, "UTF-8")

    Transport.send(msg)

    logger.info(s"Sent login notification to ${user.nick} (ip=$ip)")
  end sendLoginNotification
end EmailService

object EmailService:
  def createMessage: MimeMessage =
    val props = new Properties
    props.put("mail.smtp.host", "localhost")
    new MimeMessage(Session.getDefaultInstance(props, null))
