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

import com.typesafe.scalalogging.StrictLogging
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.RedirectView
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriTemplate
import ru.org.linux.auth.AuthUtil.AuthorizedOnly
import ru.org.linux.csrf.CSRFProtectionService
import ru.org.linux.rights.EditProfileChecker
import ru.org.linux.spring.SiteConfig
import ru.org.linux.util.BadImageException
import ru.org.linux.util.image.ImageUtil

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Random

private object UserpicController:
  private val ProfileUriTemplate = new UriTemplate("/people/{nick}/profile")

@Controller
class UserpicController(siteConfig: SiteConfig, userService: UserService,
                        editProfileChecker: EditProfileChecker) extends StrictLogging {
  @RequestMapping(value = Array("/addphoto.jsp"), method = Array(RequestMethod.GET))
  def showForm: ModelAndView = AuthorizedOnly { implicit currentUser =>
    editProfileChecker.checkLoadUserpic.checkOrThrow()
    
    new ModelAndView("addphoto")
  }

  @RequestMapping(value = Array("/addphoto.jsp"), method = Array(RequestMethod.POST))
  def addPhoto(@RequestParam("file") file: MultipartFile, request: HttpServletRequest,
               response: HttpServletResponse): ModelAndView = AuthorizedOnly { implicit currentUser =>
    editProfileChecker.checkLoadUserpic.checkOrThrow()

    if (!CSRFProtectionService.checkCSRF(request)) {
      response.setStatus(HttpServletResponse.SC_BAD_REQUEST)
      new ModelAndView("addphoto", "error", "сбой добавления, попробуйте еще раз")
    } else if (file == null || file.isEmpty) {
      new ModelAndView("addphoto", "error", "изображение не задано")
    } else {
      val uploadedFile = Files.createTempFile("userpic-", "")
      val normalizedFile = Files.createTempFile("userpic-normalized-", "")

      try {
        file.transferTo(uploadedFile)

        userService.checkUserPic(uploadedFile.toFile)

        val normalized = ImageUtil.normalizeImage(uploadedFile.toFile, normalizedFile.toFile, UserService.MaxImageSize)
        val extension = normalized.getExtension

        val random = new Random

        var photoname: String = null
        var photofile: File = null

        var done: Boolean = false

        while (!done) {
          photoname = s"${currentUser.user.id}:${random.nextInt}.$extension"
          photofile = new File(siteConfig.getUploadPath + "/photos", photoname)
          done = !photofile.exists()
        }

        Files.move(normalizedFile, photofile.toPath)
        photofile.setReadable(true, false)

        userService.setPhoto(currentUser.user, photoname)

        logger.info("Установлена фотография пользователем {}", currentUser.user.nick)

        val profileUri =
          UriComponentsBuilder
            .fromUri(UserpicController.ProfileUriTemplate.expand(currentUser.user.nick))
            .queryParam("nocache", Integer.toString(random.nextInt))
            .build
            .encode
            .toString

        new ModelAndView(new RedirectView(profileUri))
      } catch {
        case ex@(_: BadImageException | _: UserErrorException) =>
          response.setStatus(HttpServletResponse.SC_BAD_REQUEST)
          new ModelAndView("addphoto", "error", ex.getMessage)
        case ex: IOException =>
          logger.warn("Ошибка загрузки фотографии", ex)
          response.setStatus(HttpServletResponse.SC_BAD_REQUEST)
          new ModelAndView("addphoto", "error", "Сбой загрузки изображения")
      } finally {
        Files.deleteIfExists(uploadedFile)
        Files.deleteIfExists(normalizedFile)
      }
    }
  }
}