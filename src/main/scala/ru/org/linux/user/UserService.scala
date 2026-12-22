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

import java.io.{File, FileNotFoundException, IOException}
import java.sql.Timestamp
import java.time.{Duration, Instant}
import java.util.concurrent.{CompletionException, TimeUnit}

import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try}

import com.github.benmanes.caffeine.cache.{Caffeine, LoadingCache}
import com.typesafe.scalalogging.StrictLogging
import jakarta.mail.internet.InternetAddress
import org.apache.pekko.actor.typed.ActorRef
import org.jspecify.annotations.Nullable
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service

import ru.org.linux.gallery.Image
import ru.org.linux.markup.MarkupType
import ru.org.linux.msgbase.UserAgentDao
import ru.org.linux.realtime.RealtimeEventHub
import ru.org.linux.scalikejdbc.{SpringDB, Transaction}
import ru.org.linux.site.DefaultProfile
import ru.org.linux.spring.SiteConfig
import ru.org.linux.user.UserService.*
import ru.org.linux.util.{BadImageException, StringUtil}
import ru.org.linux.util.image.{ImageInfo, ImageParam, ImageUtil}

object UserService:
  val MinImageSize = 50

  /** Сторона сохраняемой аватарки не превышает этого значения: большее изображение уменьшается, меньшее — нет. */
  val MaxImageSize = 300

  val DisabledUserpic: Userpic = Userpic("/img/p.gif", 1, 1)

  /** Аватар пользователя без фотографии там, где место под аватар нужно занять (страница топика, профиль), когда
    * зритель не выбрал автосгенерированный стиль: бюст Tux. Изображение одно для всех, поэтому его отдаёт сайт.
    */
  val NoPhotoUserpic: Userpic = Userpic("/img/no-photo.svg", 150, 150)

  val AnonymousUserId = 2

  /** Специальный пользователь «Deleted», которому принадлежат сообщения удалённых аккаунтов. */
  val DeletedUserId = 3

  private val NameCacheSize = 50000
  private val UserCacheSize = 20000

  val CorrectorScore = 200
end UserService

@Service
class UserService(
    siteConfig: SiteConfig,
    userDao: UserDao,
    ignoreListDao: IgnoreListDao,
    userInvitesDao: UserInvitesDao,
    userLogDao: UserLogDao,
    userAgentDao: UserAgentDao,
    profileDao: ProfileDao,
    springDB: SpringDB,
    passwordEncoder: PasswordEncoder,
    @Qualifier("realtimeHubWS")
    realtimeHubWS: ActorRef[RealtimeEventHub.Protocol])
    extends StrictLogging:
  private val nameToIdCache: LoadingCache[String, Int] =
    Caffeine.newBuilder().maximumSize(UserService.NameCacheSize).build((nick: String) => userDao.findUserId(nick))

  // при массовом удалении сообщений кеш инвалидируется внутри
  // транзакции, из-за чего инвалидация не всегда достигает нужного результата.
  // По этому держим в кеше не больше 5 минут
  private[user] val idToUserCache: LoadingCache[Int, User] =
    Caffeine
      .newBuilder()
      .maximumSize(UserService.UserCacheSize)
      .expireAfterWrite(5, TimeUnit.MINUTES)
      .build((id: Int) => userDao.getUser(id))

  def matchPassword(user: User, password: String): Boolean = passwordEncoder.matches(password, user.password)

  def updateEncodedPassword(user: User, encodedPassword: String): Unit =
    springDB.localTx {
      userDao.updatePasswordHash(user, encodedPassword)
    }
    idToUserCache.invalidate(user.id)

  /** Лимиты загружаемого файла — те же, что у изображений в темах ([[ru.org.linux.gallery.Image]]). */
  @throws(classOf[UserErrorException]) @throws(classOf[IOException]) @throws(classOf[BadImageException])
  def checkUserPic(file: File): ImageParam =
    if !file.isFile then
      throw new UserErrorException("Сбой загрузки изображения: не файл")

    if file.length > Image.MaxFileSize then
      throw new UserErrorException("Сбой загрузки изображения: слишком большой файл")

    val param = ImageUtil.imageCheck(file)

    if param.isAnimated then
      throw new UserErrorException("Сбой загрузки изображения: анимация не допустима")

    if param.getHeight < UserService.MinImageSize || param.getHeight > Image.MaxDimension then
      throw new UserErrorException("Сбой загрузки изображения: недопустимые размеры фотографии")

    if param.getWidth < UserService.MinImageSize || param.getWidth > Image.MaxDimension then
      throw new UserErrorException("Сбой загрузки изображения: недопустимые размеры фотографии")

    param
  end checkUserPic

  def isIgnoring(userId: Int, ignoredUserId: Int): Boolean = ignoreListDao.get(userId).contains(ignoredUserId)

  private def gravatar(email: String, avatarStyle: String, size: Int): String =
    val nonExist: String =
      if "empty" == avatarStyle then
        "blank"
      else
        avatarStyle

    val emailHash = StringUtil.gravatarHash(email)

    s"https://secure.gravatar.com/avatar/$emailHash?s=$size&r=g&d=$nonExist&f=y"

  /** Аватар пользователя без фотографии. В режиме «mm» (зритель со стилем «empty») изображение от email не зависит, и
    * сайт отдаёт своё: хеш email — устойчивый идентификатор пользователя, и в Gravatar он уходит только там, где без
    * него картинку не построить (identicon и retro сеются из хеша).
    */
  private def noPhotoUserpic(email: String, avatarMode: String): Userpic =
    if avatarMode == "mm" then
      UserService.NoPhotoUserpic
    else
      Userpic(gravatar(email, avatarMode, 150), 150, 150)

  def getUserpic(user: User, avatarStyle: String, misteryMan: Boolean): Userpic =
    val avatarMode =
      if misteryMan && ("empty" == avatarStyle) then
        "mm"
      else
        avatarStyle

    val userpic =
      if user.anonymous && misteryMan then
        Some(noPhotoUserpic("anonymous@linux.org.ru", avatarMode))
      else if user.photo != null && user.photo.nonEmpty then
        Try {
          val info = new ImageInfo(s"${siteConfig.getUploadPath}/photos/${user.photo}").scale(150)

          Userpic(s"/photos/${user.photo}", info.getWidth, info.getHeight)
        } match
          case Failure(e: FileNotFoundException) =>
            logger.warn(s"Userpic not found for ${user.nick}: ${e.getMessage}")
            None
          case Failure(e) =>
            logger.warn(s"Bad userpic for ${user.nick}", e)
            None
          case Success(u) =>
            Some(u)
      else
        None

    userpic.getOrElse {
      if avatarMode == "empty" || !user.hasEmail then
        UserService.DisabledUserpic
      else
        noPhotoUserpic(user.email, avatarMode)
    }
  end getUserpic

  def updateResetDate(forUser: User, byUser: User, email: String, now: Instant): Unit =
    springDB.localTx {
      userDao.updateResetDate(forUser, now)
      userLogDao.logSentPasswordReset(forUser, byUser, email)
    }

  def getUsersCached(ids: Iterable[Int]): Seq[User] = ids.view.map(x => getUserCached(x)).toVector

  def getUsersCachedMap(userIds: Iterable[Int]): Map[Int, User] =
    getUsersCached(userIds.toSet).view.map(u => u.id -> u).toMap

  def getNewUsers: Seq[User] = getUsersCached(userDao.getNewUserIds)

  def getNewUsersByUAIp(
      ip: Option[String],
      @Nullable
      userAgent: Integer): Seq[(User, Timestamp, Timestamp)] =
    userDao
      .getNewUsersByIP(ip.orNull, userAgent)
      .map { case (id, regdate, lastlogin) =>
        (getUserCached(id), regdate, lastlogin)
      }

  private def prepareUserWithActivity(users: Seq[(Int, Option[Instant])], activityDays: Int) =
    val recentSeenDate = Instant.now().minus(Duration.ofDays(activityDays))

    users.map { case (userId, lastlogin) =>
      val user = getUserCached(userId)
      (user, lastlogin.exists(_.isAfter(recentSeenDate)))
    }

  def getFrozenUsers: Seq[(User, Boolean)] = prepareUserWithActivity(userDao.getFrozenUserIds, activityDays = 1)

  def getUnFrozenUsers: Seq[(User, Boolean)] = prepareUserWithActivity(userDao.getUnFrozenUserIds, activityDays = 1)

  def getRecentlyBlocked: Seq[User] = getUsersCached(userLogDao.getRecentlyHasEvent(UserLogAction.BlockUser))

  def getRecentlyUnBlocked: Seq[User] = getUsersCached(userLogDao.getRecentlyHasEvent(UserLogAction.UnblockUser))

  def getModerators: Seq[(User, Boolean)] = prepareUserWithActivity(userDao.getModerators, activityDays = 30)

  /** Идентификаторы модераторов, заходивших на сайт за последние 30 суток */
  def getActiveModeratorIds: Set[Int] =
    getModerators
      .collect {
        case (user, active) if active =>
          user.id
      }
      .toSet

  def getCorrectors: Seq[(User, Boolean)] = prepareUserWithActivity(userDao.getCorrectors, activityDays = 30)

  def getRecentUserpics: Seq[(User, Userpic)] =
    val userIds = userLogDao.getRecentlyHasEvent(UserLogAction.SetUserpic).distinct

    getUsersCached(userIds)
      .map { user =>
        user -> getUserpic(user, "empty", misteryMan = false)
      }
      .filterNot(_._2 == DisabledUserpic)

  private def findUserIdCached(nick: String): Int =
    try
      nameToIdCache.get(nick)
    catch
      case ex: CompletionException =>
        throw ex.getCause

  def getUserCached(nick: String): User = getUserCached(findUserIdCached(nick))

  def findUserCached(nick: String): Option[User] =
    try
      Some(getUserCached(findUserIdCached(nick)))
    catch
      case _: UserNotFoundException =>
        None

  def getUserCached(id: Int): User =
    try
      idToUserCache.get(id)
    catch
      case ex: CompletionException =>
        throw ex.getCause

  def getUser(nick: String): User =
    val user = userDao.getUser(findUserIdCached(nick))

    idToUserCache.put(user.id, user)

    user

  def getAnonymous: User =
    try
      getUserCached(UserService.AnonymousUserId)
    catch
      case e: UserNotFoundException =>
        throw new RuntimeException("Anonymous not found!?", e)

  def createUser(
      nick: String,
      password: String,
      mail: InternetAddress,
      ip: String,
      userAgent: Option[String],
      language: Option[String]): (Int, Timestamp) =
    val (result, regdate) = springDB.localTx {
      val (newUserId, regdate) = userDao.createUser("", nick, passwordEncoder.encode(password), null, mail, null)

      val userAgentId = userAgent.map(userAgentDao.createOrGetId).getOrElse(0)

      userLogDao.logRegister(userid = newUserId, ip = ip, userAgent = userAgentId, language = language)

      (newUserId, regdate)
    }

    // обновляет кеш на случай, если пользователь был заново зарегистрирован с тем же ником после неудачи с активацией
    nameToIdCache.put(nick, result)

    (result, regdate)
  end createUser

  def getAllInvitedUsers(user: User): Seq[User] = userInvitesDao.getAllInvitedUsers(user).map(getUserCached)

  def wasRecentlyBlocker(user: User): Boolean =
    userLogDao.hasRecentModerationEvent(user, Duration.ofDays(14), UserLogAction.BlockUser)

  def removeUserInfo(user: User, moderator: User): Unit =
    springDB.localTx {
      val userInfo = userDao.getUserInfo(user)

      if (userInfo.text != null) && userInfo.text.trim.nonEmpty then
        userDao.resetUserInfo(user.id)
        userDao.changeScore(user.id, -10)
        userLogDao.logResetInfo(user, moderator, userInfo.text, -10)
    }

    idToUserCache.invalidate(user.id)

  def removeTown(user: User, moderator: User): Unit =
    springDB.localTx {
      val userInfo = userDao.getUserInfo(user)

      if userInfo.town != null && userInfo.town.trim.nonEmpty then
        userDao.removeTown(user)
        userLogDao.logResetTown(user, moderator, userInfo.town, -10)
        userDao.changeScore(user.id, -10)
    }

    idToUserCache.invalidate(user.id)

  def removeUrl(user: User, moderator: User): Unit =
    springDB.localTx {
      val userInfo = userDao.getUserInfo(user)

      if userInfo.url != null || userInfo.url.trim.nonEmpty then
        userDao.removeUrl(user)
        userLogDao.logResetUrl(user, moderator, userInfo.url, 0)
        userDao.changeScore(user.id, 0)
    }

    idToUserCache.invalidate(user.id)

  def updateUser(
      user: User,
      name: String,
      url: String,
      newEmail: Option[String],
      town: String,
      password: Option[String],
      info: String,
      infoMarkup: MarkupType,
      ip: String): Unit =
    springDB.localTx {
      val changed = mutable.Map[String, String]()

      if userDao.updateName(user, name) then
        changed += "name" -> name

      if userDao.updateUrl(user, url) then
        changed += "url" -> url

      if userDao.updateTown(user, town) then
        changed += "town" -> town

      if userDao.updateUserInfo(user.id, info, infoMarkup) then
        changed += "info" -> info

      updateEmailPasswdTx(user, newEmail, password, ip)

      if changed.nonEmpty then
        userLogDao.logSetUserInfo(user, changed.asJava)
    }

    idToUserCache.invalidate(user.id)

    if password.isDefined then
      RealtimeEventHub.closeUserSessions(realtimeHubWS, user.id)
  end updateUser

  def updateEmailPasswd(user: User, newEmail: Option[String], password: Option[String], ip: String): Unit =
    springDB.localTx {
      updateEmailPasswdTx(user, newEmail, password, ip)
    }

    idToUserCache.invalidate(user.id)

    if password.isDefined then
      RealtimeEventHub.closeUserSessions(realtimeHubWS, user.id)

  private def updateEmailPasswdTx(user: User, newEmail: Option[String], password: Option[String], ip: String)(using
      Transaction): Unit =
    password.foreach { password =>
      userDao.setPassword(user, passwordEncoder.encode(password))
      userLogDao.logSetPassword(user, ip)
    }

    newEmail.foreach(userDao.setNewEmail(user, _))

  /** Модератор может заблокировать пользователя; служебные записи ([[UserDao.SpecialUserIds]]) не блокируются никогда.
    */
  def isBlockable(user: User, by: User): Boolean =
    !UserDao.SpecialUserIds.contains(user.id) && !user.anonymous && by.isModerator &&
      (!user.isModerator || by.isAdministrator)

  def isFreezable(user: User, by: User): Boolean = by.isModerator && !user.isModerator

  def getUsersWithAgent(ip: Option[String], userAgent: Option[Int], limit: Int): Seq[UserAndAgent] =
    userDao.getUsersWithAgent(ip, userAgent, limit)

  def deregister(user: User): Unit =
    springDB.localTx {
      userDao.resetUserpic(user)

      userDao.updateName(user, "")
      userDao.updateUrl(user, "")
      userDao.updateTown(user, "")
      userDao.updateUserInfo(user.id, "", Profile.DEFAULT.formatMode)

      userDao.block(user, user, "самостоятельная блокировка аккаунта")
      userLogDao.logBlockUser(user, user, "самостоятельная блокировка аккаунта")
    }

    idToUserCache.invalidate(user.id)

    RealtimeEventHub.closeUserSessions(realtimeHubWS, user.id)

  def getProfile(user: User): Profile =
    val profile = profileDao.readProfile(user.id)

    val mode = profile.formatMode

    val modeFixed =
      if UserPermissionService.allowedFormats(user).contains(mode) then
        mode
      else
        MarkupType.ofFormId(DefaultProfile.defaultProfile.get("format.mode").asInstanceOf[String])

    profile.copy(formatMode = modeFixed)

  def freezeUser(user: User, moderator: User, reason: String, until: Timestamp): Unit =
    springDB.localTx {
      userDao.freezeUser(user, moderator, reason, until)
      userLogDao.logFreezeUser(user, moderator, reason, until.toInstant)
    }

    idToUserCache.invalidate(user.id)

  def setPhoto(user: User, photo: String): Unit =
    springDB.localTx {
      userDao.setPhoto(user, photo)
      userLogDao.logSetUserpic(user, photo)
    }

    idToUserCache.invalidate(user.id)

  def changeScore(userId: Int, delta: Int): Unit =
    springDB.localTx {
      userDao.changeScore(userId, delta)
    }

    idToUserCache.invalidate(userId)

  def block(user: User, moderator: User, reason: String): Unit =
    springDB.localTx {
      userDao.block(user, moderator, reason)
      userLogDao.logBlockUser(user, moderator, reason)
    }

    idToUserCache.invalidate(user.id)

    RealtimeEventHub.closeUserSessions(realtimeHubWS, user.id)

  def blockLowScoreUsers(): Seq[Int] =
    val blocked = userDao.blockLowScoreUsers()

    blocked.foreach { userId =>
      RealtimeEventHub.closeUserSessions(realtimeHubWS, userId)
    }

    blocked

  def invalidateCache(user: User): Unit = idToUserCache.invalidate(user.id)

  def score50(user: User, moderator: User): Unit =
    springDB.localTx {
      if userDao.score50(user) then
        userLogDao.logScore50(user, moderator)
    }

    idToUserCache.invalidate(user.id)

  def unblock(user: User, moderator: User): Unit =
    springDB.localTx {
      userDao.unblock(user)
      userLogDao.logUnblockUser(user, moderator)
    }

    idToUserCache.invalidate(user.id)

  def toggleCorrector(user: User, moderator: User): Unit =
    if user.corrector then
      springDB.localTx {
        userDao.unsetCorrector(user)
        userLogDao.unsetCorrector(user, moderator)
      }
    else
      springDB.localTx {
        userDao.setCorrector(user)
        userLogDao.setCorrector(user, moderator)
      }

    idToUserCache.invalidate(user.id)

  def resetPassword(user: User): String =
    val newPassword = springDB.localTx {
      val newPassword = StringUtil.generatePassword

      userDao.setPassword(user, passwordEncoder.encode(newPassword))
      userLogDao.logResetPassword(user, user)

      newPassword
    }

    RealtimeEventHub.closeUserSessions(realtimeHubWS, user.id)

    newPassword

  def resetPassword(user: User, moderator: User): Unit =
    springDB.localTx {
      userDao.setPassword(user, passwordEncoder.encode(StringUtil.generatePassword))
      userLogDao.logResetPassword(user, moderator)
    }

    RealtimeEventHub.closeUserSessions(realtimeHubWS, user.id)

  def activateUser(user: User): Unit =
    springDB.localTx {
      userDao.activateUser(user)
    }

    idToUserCache.invalidate(user.id)

  def acceptNewEmail(user: User, newEmail: String): Unit =
    springDB.localTx {
      userDao.acceptNewEmail(user, newEmail)
      userLogDao.logAcceptNewEmail(user, newEmail)
    }

    idToUserCache.invalidate(user.id)

  def setEmail(user: User, newEmail: String, admin: User): Unit =
    springDB.localTx {
      userDao.acceptNewEmail(user, newEmail)
      userLogDao.logSetEmail(user, newEmail, admin)
    }

    idToUserCache.invalidate(user.id)

  def resetUserpic(user: User, cleaner: User): Boolean =
    val result = springDB.localTx {
      val cleaned = userDao.resetUserpic(user)

      if cleaned then
        // Обрезать score у пользователя если его чистит модератор и пользователь не модератор
        if cleaner.isModerator && cleaner.id != user.id && !user.isModerator then
          changeScore(user.id, -10)
          userLogDao.logResetUserpic(user, cleaner, -10)
        else
          userLogDao.logResetUserpic(user, cleaner, 0)

      cleaned
    }

    idToUserCache.invalidate(user.id)

    result

  def getByEmail(email: String, searchBlocked: Boolean): Option[User] =
    val id = userDao.getByEmail(email, searchBlocked)

    if id != 0 then
      Some(getUserCached(id))
    else
      None

  def getAllByEmail(email: String): Seq[User] =
    if email == null || email.isEmpty then
      Seq.empty
    else
      getUsersCached(userDao.getAllByEmail(email))

  def updateLastLogin(user: User, force: Boolean, ip: String): Unit =
    if userDao.updateLastlogin(user, force, ip) then
      idToUserCache.invalidate(user.id)

  def sameNetworkAsLastLogin(user: User, ip: String): Boolean = userDao.sameNetworkAsLastLogin(user, ip)
end UserService
