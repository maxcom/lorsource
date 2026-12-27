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
import java.sql.Timestamp
import java.time.{Duration, Period, ZonedDateTime}
import java.time.temporal.TemporalAmount
import java.util.concurrent.ThreadLocalRandom

import scala.collection.immutable.ListMap
import scala.collection.mutable
import scala.jdk.CollectionConverters.{ListHasAsScala, MapHasAsJava}

import com.typesafe.scalalogging.StrictLogging
import jakarta.mail.internet.{AddressException, InternetAddress}
import org.springframework.stereotype.Controller
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView

import ru.org.linux.auth.AccessViolationException
import ru.org.linux.auth.AuthUtil.{AdministratorOnly, AuthorizedOnly, ModeratorOnly}
import ru.org.linux.comment.DeleteService
import ru.org.linux.search.SearchQueueSender
import ru.org.linux.util.StringUtil

@Controller
object UserModificationController:
  private def redirectToProfile(user: User) = new ModelAndView(new RedirectView(getNoCacheLinkToProfile(user)))

  private def getNoCacheLinkToProfile(user: User) =
    "/people/" + URLEncoder.encode(user.nick, StandardCharsets.UTF_8) + "/profile?nocache=" +
      ThreadLocalRandom.current().nextInt

  // get 'now', add the duration and returns result;
  // the duration can be negative
  private def getUntil(shift: String): Timestamp =
    val d = AllDurations(shift)
    val now = ZonedDateTime.now().plus(d)

    Timestamp.from(now.toInstant)

  val FreezeDurations: ListMap[String, TemporalAmount] =
    ListMap(
      "30 минут" -> Duration.ofMinutes(30),
      "час" -> Duration.ofHours(1),
      "2 часа" -> Duration.ofHours(2),
      "3 часа" -> Duration.ofHours(3),
      "6 часов" -> Duration.ofHours(6),
      "9 часов" -> Duration.ofHours(9),
      "12 часов" -> Duration.ofHours(12),
      "сутки" -> Period.ofDays(1),
      "двое суток" -> Period.ofDays(2),
      "3 дня" -> Period.ofDays(3),
      "5 дней" -> Period.ofDays(5),
      "неделя" -> Period.ofWeeks(1),
      "две недели" -> Period.ofWeeks(2)
    )

  val LongFreezeDurations: ListMap[String, TemporalAmount] =
    FreezeDurations ++
      ListMap("месяц" -> Period.ofMonths(1), "2 месяца" -> Period.ofMonths(2), "3 месяца" -> Period.ofMonths(3))

  val Unfreeze: ListMap[String, TemporalAmount] = ListMap("Разморозить" -> Duration.ZERO)

  private val AllDurations: Map[String, TemporalAmount] = FreezeDurations ++ LongFreezeDurations ++ Unfreeze
end UserModificationController

@Controller
class UserModificationController(
    searchQueueSender: SearchQueueSender,
    userDao: UserDao,
    commentService: DeleteService,
    userService: UserService)
    extends StrictLogging:
  import UserModificationController.*

  /** Контроллер блокировки пользователя
    *
    * @param user
    *   блокируемый пользователь
    * @param reason
    *   причина блокировки
    * @return
    *   возвращаемся в профиль
    */
  @RequestMapping(value = Array("/usermod.jsp"), method = Array(RequestMethod.POST), params = Array("action=block"))
  def blockUser(
      @RequestParam("id")
      user: User,
      @RequestParam(value = "reason", required = false)
      reason: String): ModelAndView =
    ModeratorOnly { moderator =>
      if !userService.isBlockable(user = user, by = moderator.user) then
        throw new AccessViolationException(s"Пользователя ${user.nick} нельзя заблокировать")

      if user.blocked then
        throw new UserErrorException("Пользователь уже блокирован")

      userService.block(user, moderator.user, reason)

      logger.info(s"User ${user.nick} blocked by ${moderator.user.nick}")

      redirectToProfile(user)
    }

  /** Выставляем score=50 для пользователей у которых score меньше
    *
    * @param user
    *   кому ставим score
    * @return
    *   возвращаемся в профиль
    */
  @RequestMapping(value = Array("/usermod.jsp"), method = Array(RequestMethod.POST), params = Array("action=score50"))
  def score50(
      @RequestParam("id")
      user: User): ModelAndView =
    ModeratorOnly { moderator =>
      if user.blocked || user.anonymous || user.getScore > 50 then
        throw new AccessViolationException(s"Нельзя выставить score=50 пользователю ${user.nick}")

      userService.score50(user, moderator.user)

      redirectToProfile(user)
    }

  /** Контроллер разблокировки пользователя
    *
    * @param user
    *   разблокируемый пользователь
    * @return
    *   возвращаемся в профиль
    */
  @RequestMapping(value = Array("/usermod.jsp"), method = Array(RequestMethod.POST), params = Array("action=unblock"))
  def unblockUser(
      @RequestParam("id")
      user: User): ModelAndView =
    ModeratorOnly { moderator =>
      if !userService.isBlockable(user = user, by = moderator.user) then
        throw new AccessViolationException(s"Пользователя ${user.nick} нельзя разблокировать")

      userService.unblock(user, moderator.user)

      logger.info(s"User ${user.nick} unblocked by ${moderator.user.nick}")

      redirectToProfile(user)
    }

  /** Контроллер блокирования и полного удаления комментариев и топиков пользователя
    *
    * @param user
    *   блокируемый пользователь
    * @return
    *   возвращаемся в профиль
    */
  @RequestMapping(
    value = Array("/usermod.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("action=block-n-delete-comments"))
  def blockAndMassiveDeleteCommentUser(
      @RequestParam("id")
      user: User,
      @RequestParam(value = "reason", required = false)
      reason: String): ModelAndView =
    ModeratorOnly { implicit moderator =>
      if !userService.isBlockable(user = user, by = moderator.user) then
        throw new AccessViolationException(s"Пользователя ${user.nick} нельзя заблокировать")

      if user.blocked then
        throw new UserErrorException("Пользователь уже блокирован")

      val deleteResult = commentService.deleteAllAndBlock(user, reason)

      logger.info(s"User ${user.nick} blocked by ${moderator.user.nick}")

      deleteResult
        .getDeletedTopicIds
        .asScala
        .foreach { topicId =>
          searchQueueSender.updateMessage(topicId, true)
        }

      searchQueueSender.updateComment(deleteResult.getDeletedCommentIds)

      val params = new mutable.HashMap[String, AnyRef]

      params.put("topics", Integer.valueOf(deleteResult.getDeletedTopicIds.size))
      params.put("comments", Integer.valueOf(deleteResult.getDeletedCommentIds.size))
      params.put("skipped", deleteResult.getSkippedComments)

      logger.info(
        "Deleted {} by moderator {}: topic={}; comments={}",
        user.nick,
        moderator.user.nick,
        deleteResult.getDeletedTopicIds.size,
        deleteResult.getDeletedCommentIds.size
      )

      new ModelAndView("delip", params.asJava)
    }

  /** Контроллер смена признака корректора
    *
    * @param user
    *   блокируемый пользователь
    * @return
    *   возвращаемся в профиль
    */
  @RequestMapping(
    value = Array("/usermod.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("action=toggle_corrector"))
  def toggleUserCorrector(
      @RequestParam("id")
      user: User): ModelAndView =
    ModeratorOnly { moderator =>
      if user.getScore < UserService.CorrectorScore then
        throw new AccessViolationException(s"Пользователя ${user.nick} нельзя сделать корректором")

      userService.toggleCorrector(user, moderator.user)

      logger.info(s"Toggle corrector ${user.nick} by ${moderator.user.nick}")

      redirectToProfile(user)
    }

  /** Сброс пароля пользователю
    *
    * @param user
    *   пользователь, которому сбрасываем пароль
    * @return
    *   сообщение об успешности сброса
    */
  @RequestMapping(
    value = Array("/usermod.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("action=reset-password"))
  def resetPassword(
      @RequestParam("id")
      user: User): ModelAndView =
    ModeratorOnly { moderator =>
      if user.anonymous then
        throw new AccessViolationException(s"Пользователю ${user.nick} нельзя сбросить пароль")

      ResetPasswordController.requireNotSelf(user, moderator.user)

      userService.resetPassword(user, moderator.user)

      logger.info(s"Пароль ${user.nick} сброшен модератором ${moderator.user.nick}")

      val mv = new ModelAndView("action-done")

      mv.getModel.put("link", getNoCacheLinkToProfile(user))
      mv.getModel.put("message", "Пароль сброшен")

      mv
    }

  /** Смена email администратором
    *
    * @param user
    *   пользователь, которому меняем email
    * @param email
    *   новый email
    * @return
    *   возвращаемся в профиль
    */
  @RequestMapping(value = Array("/usermod.jsp"), method = Array(RequestMethod.POST), params = Array("action=set_email"))
  def setEmail(
      @RequestParam("id")
      user: User,
      @RequestParam("email")
      email: String): ModelAndView =
    AdministratorOnly { administrator =>
      if user.anonymous then
        throw new AccessViolationException(s"Пользователю ${user.nick} нельзя изменить email")

      if user.id == administrator.user.id then
        throw new AccessViolationException("Свой email меняется через настройки профиля")

      val newEmail = parseEmail(email)

      val existingUser = userDao.getByEmail(newEmail, searchBlocked = false)
      if existingUser != 0 && existingUser != user.id then
        throw UserErrorException("такой email уже используется")

      userService.setEmail(user, newEmail, administrator.user)

      logger.info(s"Email ${user.nick} изменен администратором ${administrator.user.nick}")

      redirectToProfile(user)
    }

  private def parseEmail(email: String): String =
    try
      val address = new InternetAddress(email, true).getAddress.toLowerCase

      if !StringUtil.checkEmail(address) then
        throw UserErrorException("Некорректный e-mail")

      address
    catch
      case e: AddressException =>
        throw UserErrorException("Некорректный e-mail: " + e.getMessage)

  /** Контроллер отчистки дополнительной информации в профиле
    */
  @RequestMapping(
    value = Array("/usermod.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("action=remove_userinfo"))
  def removeUserInfo(
      @RequestParam("id")
      user: User): ModelAndView =
    ModeratorOnly { moderator =>
      if user.anonymous then
        throw new AccessViolationException(s"Пользователю ${user.nick} нельзя удалить сведения")

      userService.removeUserInfo(user, moderator.user)

      UserModificationController.redirectToProfile(user)
    }

  /** Контроллер отчистки поля город
    */
  @RequestMapping(
    value = Array("/usermod.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("action=remove_town"))
  def removeTown(
      @RequestParam("id")
      user: User): ModelAndView =
    ModeratorOnly { moderator =>
      if user.anonymous then
        throw new AccessViolationException(s"Пользователю ${user.nick} нельзя удалить сведения")

      userService.removeTown(user, moderator.user)

      redirectToProfile(user)
    }

  @RequestMapping(
    value = Array("/usermod.jsp"),
    method = Array(RequestMethod.POST),
    params = Array("action=remove_url"))
  def removeUrl(
      @RequestParam("id")
      user: User): ModelAndView =
    ModeratorOnly { moderator =>
      if user.anonymous then
        throw new AccessViolationException(s"Пользователю ${user.nick} нельзя удалить сведения")

      userService.removeUrl(user, moderator.user)

      redirectToProfile(user)
    }

  @RequestMapping(value = Array("/remove-userpic.jsp"), method = Array(RequestMethod.POST))
  def removeUserpic(
      @RequestParam("id")
      user: User): ModelAndView =
    AuthorizedOnly { currentUser =>
      // Не модератор не может удалять чужие аватары
      if !currentUser.moderator && currentUser.user.id != user.id then
        throw new AccessViolationException("Not permitted")

      if userService.resetUserpic(user, currentUser.user) then
        logger.info(s"Clearing ${user.nick} userpic by ${currentUser.user.nick}")

      redirectToProfile(user)
    }

  /** Контроллер заморозки и разморозки пользователя
    *
    * @param user
    *   блокируемый пользователь
    * @param reason
    *   причина заморозки, общедоступна в дальнейшем
    * @param shift
    *   отсчёт времени от текущей точки, может быть отрицательным, в в результате даёт until, отрицательное значение
    *   используется для разморозки
    * @return
    *   возвращаемся в профиль
    */
  @RequestMapping(value = Array("/usermod.jsp"), method = Array(RequestMethod.POST), params = Array("action=freeze"))
  def freezeUser(
      @RequestParam(name = "id")
      user: User,
      @RequestParam(name = "reason")
      reason: String,
      @RequestParam(name = "shift")
      shift: String): ModelAndView =
    ModeratorOnly { moderator =>
      if reason.length > 255 then
        throw new UserErrorException("Причина слишком длиная, максимум 255 байт")

      val until = UserModificationController.getUntil(shift)

      if !userService.isFreezable(user = user, by = moderator.user) then
        throw new AccessViolationException(s"Пользователя ${user.nick} нельзя заморозить")

      if user.blocked then
        throw new UserErrorException("Пользователь блокирован, его нельзя заморозить")

      userService.freezeUser(user, moderator.user, reason, until)

      logger.info(s"Freeze ${user.nick} by ${moderator.user.nick} until $until")

      redirectToProfile(user)
    }

  @RequestMapping(value = Array("/people/{nick}/profile/wipe"), method = Array(RequestMethod.GET, RequestMethod.HEAD))
  def wipe(
      @PathVariable
      nick: String): ModelAndView =
    ModeratorOnly { moderator =>
      val user = userService.getUser(nick)

      if !userService.isBlockable(user = user, by = moderator.user) then
        throw new AccessViolationException("Пользователя нельзя заблокировать")

      if user.blocked then
        throw new UserErrorException("Пользователь уже блокирован")

      val mv = new ModelAndView("wipe-user")

      mv.getModel.put("user", user)
      mv.getModel.put("commentCount", userDao.getExactCommentCount(user))

      mv
    }

  @InitBinder
  def initBinder(binder: WebDataBinder): Unit =
    binder.registerCustomEditor(classOf[User], new UserIdPropertyEditor(userService))
end UserModificationController
