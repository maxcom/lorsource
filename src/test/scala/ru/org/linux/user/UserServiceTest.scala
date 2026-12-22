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

import java.nio.file.{Files, Path}

import munit.FunSuite
import org.mockito.Mockito.{mock, when}

import ru.org.linux.spring.SiteConfig
import ru.org.linux.util.StringUtil

/** Выбор аватара (UserService.getUserpic) — без базы: пользователь и каталог загрузки задаются на месте. */
class UserServiceTest extends FunSuite:
  private val Email = "user@example.org"
  private val AnonymousEmail = "anonymous@linux.org.ru"

  private def user(
      id: Int = 100,
      canmod: Boolean = false,
      candel: Boolean = false,
      photo: String = null,
      email: String = Email,
      anonymous: Boolean = false): User =
    User(
      nick = "user",
      id = id,
      canmod = canmod,
      candel = candel,
      anonymous = anonymous,
      corrector = false,
      blocked = false,
      password = "",
      score = 100,
      maxScore = 100,
      photo = photo,
      email = email,
      fullName = null,
      unreadEvents = 0,
      frozenUntil = null,
      activated = true
    )

  /** getUserpic не обращается к базе и к шине realtime, поэтому остальные зависимости не нужны. */
  private def userService(uploadPath: String): UserService =
    val siteConfig = mock(classOf[SiteConfig])
    when(siteConfig.getUploadPath).thenReturn(uploadPath)

    UserService(
      siteConfig = siteConfig,
      userDao = null,
      ignoreListDao = null,
      userInvitesDao = null,
      userLogDao = null,
      userAgentDao = null,
      profileDao = null,
      springDB = null,
      passwordEncoder = null,
      realtimeHubWS = null
    )

  private def gravatarUrl(email: String, style: String): String =
    s"https://secure.gravatar.com/avatar/${StringUtil.gravatarHash(email)}?s=150&r=g&d=$style&f=y"

  /** Аватар не запрашивается у Gravatar: в его адресе нет ни хоста, ни хеша email. */
  private def assertNotGravatar(userpic: Userpic, email: String): Unit =
    assert(!userpic.url.contains("gravatar"), s"аватар запрашивается у Gravatar: ${userpic.url}")
    assert(!userpic.url.contains(StringUtil.gravatarHash(email)), s"в адресе аватара хеш email: ${userpic.url}")

  private def size(userpic: Userpic): (Int, Int) = (userpic.width, userpic.height)

  test("mm: пользователь без фотографии получает картинку сайта"):
    val userpic = userService("").getUserpic(user(), avatarStyle = "empty", misteryMan = true)

    assertEquals(userpic, UserService.NoPhotoUserpic)
    assertEquals(size(userpic), (150, 150))
    assertNotGravatar(userpic, Email)

  test("mm: анонимус получает картинку сайта"):
    val userpic = userService("").getUserpic(user(anonymous = true), avatarStyle = "empty", misteryMan = true)

    assertEquals(userpic, UserService.NoPhotoUserpic)
    assertNotGravatar(userpic, AnonymousEmail)

  test("identicon и retro: картинка Gravatar, посеянная из хеша email"):
    for style <- Seq("identicon", "retro") do
      val userpic = userService("").getUserpic(user(), avatarStyle = style, misteryMan = true)

      assertEquals(userpic.url, gravatarUrl(Email, style))
      assertEquals(size(userpic), (150, 150))

  test("identicon у анонимуса посеян из подставного email"):
    val userpic = userService("").getUserpic(user(anonymous = true), avatarStyle = "identicon", misteryMan = true)

    assertEquals(userpic.url, gravatarUrl(AnonymousEmail, "identicon"))

  test("empty без misteryMan (комментарии): пустая заглушка"):
    val userpic = userService("").getUserpic(user(), avatarStyle = "empty", misteryMan = false)

    assertEquals(userpic, UserService.DisabledUserpic)

  test("без email — пустая заглушка при любом стиле"):
    assertEquals(
      userService("").getUserpic(user(email = null), avatarStyle = "empty", misteryMan = true),
      UserService.DisabledUserpic)
    assertEquals(
      userService("").getUserpic(user(email = null), avatarStyle = "identicon", misteryMan = true),
      UserService.DisabledUserpic)

  test("фотография важнее заглушки"):
    val uploadPath = Files.createTempDirectory("lor-userpic-test")
    val photo = uploadPath.resolve("photos/100:1.png")

    try
      Files.createDirectories(photo.getParent)
      Files.copy(Path.of("src/main/webapp/img/twitter.png"), photo)

      val userpic = userService(uploadPath.toString).getUserpic(
        user(photo = "100:1.png"),
        avatarStyle = "empty",
        misteryMan = true)

      assertEquals(userpic.url, "/photos/100:1.png")
      assertEquals(size(userpic), (32, 32))
    finally
      Files.deleteIfExists(photo)
      Files.deleteIfExists(photo.getParent)
      Files.deleteIfExists(uploadPath)

  test("картинка сайта лежит в webapp по адресу из константы и имеет заявленный размер"):
    val file = Path.of(s"src/main/webapp${UserService.NoPhotoUserpic.url}")

    assert(Files.isRegularFile(file), s"файла нет: $file")

    val svg = Files.readString(file)

    assert(
      svg.contains(s"""viewBox="0 0 ${UserService.NoPhotoUserpic.width} ${UserService.NoPhotoUserpic.height}\""""),
      s"размер viewBox не совпадает с размером Userpic: $file"
    )
  test("служебные записи нельзя заблокировать даже администратору"):
    val admin = user(id = 10, canmod = true, candel = true)
    val service = userService("")

    assert(!service.isBlockable(user(id = UserService.DeletedUserId), admin), "Deleted")
    assert(!service.isBlockable(user(id = UserService.AnonymousUserId), admin), "anonymous")

  test("право блокировать обычных пользователей не изменилось"):
    val moderator = user(id = 11, canmod = true)
    val admin = user(id = 10, canmod = true, candel = true)
    val plain = user(id = 12)
    val service = userService("")

    assert(service.isBlockable(plain, moderator), "модератор блокирует обычного пользователя")
    assert(!service.isBlockable(moderator, moderator), "модератор не блокирует модератора")
    assert(service.isBlockable(moderator, admin), "администратор блокирует модератора")
    assert(service.isBlockable(plain, admin), "администратор блокирует обычного пользователя")
    assert(!service.isBlockable(plain, plain), "обычный пользователь никого не блокирует")
end UserServiceTest
