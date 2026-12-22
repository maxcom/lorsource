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
import scala.beans.{BeanProperty, BooleanBeanProperty}

import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Controller
import org.springframework.validation.{Errors, Validator}
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.{InitBinder, ModelAttribute, RequestMapping, RequestMethod}
import org.springframework.web.servlet.ModelAndView

import ru.org.linux.auth.AuthUtil.AuthorizedOnly
import ru.org.linux.auth.CaptchaService
import ru.org.linux.rights.DeregisterChecker
import ru.org.linux.util.ExceptionBindingErrorProcessor

@Controller
class DeregisterController(userService: UserService, captcha: CaptchaService, deregisterChecker: DeregisterChecker):
  @RequestMapping(value = Array("/deregister.jsp"), method = Array(RequestMethod.GET, RequestMethod.HEAD))
  def show(
      @unused @ModelAttribute("form")
      form: DeregisterRequest): ModelAndView =
    AuthorizedOnly { currentUser =>
      deregisterChecker.check(using currentUser).checkOrThrow("Блокировка аккаунта недоступна")

      new ModelAndView("deregister")
    }

  @RequestMapping(value = Array("/deregister.jsp"), method = Array(RequestMethod.POST))
  def deregister(
      @Validated @ModelAttribute("form")
      form: DeregisterRequest,
      errors: Errors,
      request: HttpServletRequest): ModelAndView =
    AuthorizedOnly { currentUser =>
      deregisterChecker.check(using currentUser).checkOrThrow("Блокировка аккаунта недоступна")

      import currentUser.user

      if !userService.matchPassword(user, form.password) then
        errors.rejectValue("password", null, "Неверный пароль")

      captcha.checkCaptcha(request, errors)

      if errors.hasErrors then
        new ModelAndView("deregister")
      else
        userService.deregister(user)

        new ModelAndView("action-done", "message", "Удаление пользователя прошло успешно.")
    }

  @InitBinder(Array("form"))
  def requestValidator(binder: WebDataBinder): Unit =
    binder.setValidator(new DeregisterRequestValidator)
    binder.setBindingErrorProcessor(new ExceptionBindingErrorProcessor)
end DeregisterController

class DeregisterRequest(
    @BeanProperty
    var password: String,
    @BooleanBeanProperty
    var acceptBlock: Boolean,
    @BooleanBeanProperty
    var acceptOneway: Boolean):
  def this() = this(password = null, acceptBlock = false, acceptOneway = false)

class DeregisterRequestValidator extends Validator:
  override def supports(aClass: Class[?]): Boolean = classOf[DeregisterRequest] == aClass

  override def validate(o: AnyRef, errors: Errors): Unit =
    val form = o.asInstanceOf[DeregisterRequest]

    if !form.acceptBlock then
      errors.reject("acceptBlock", null, "Вы не согласились с блокировкой аккаунта")

    if !form.acceptOneway then
      errors.reject("acceptOneway", null, "Вы не согласились с невозможностью восстановления аккаунта")
