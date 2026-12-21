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
import jakarta.mail.internet.{AddressException, InternetAddress}
import org.springframework.validation.Errors

import ru.org.linux.user.RegisterRequestValidator.{MaxNameLength, MaxTownLength, MinPasswordLength}
import ru.org.linux.util.URLUtil

class EditProfileRequestValidator(emailDomainsBlockDao: EmailDomainsBlockDao)
    extends RegisterRequestValidator(emailDomainsBlockDao):

  override def supports(clazz: Class[?]): Boolean = classOf[EditProfileRequest] == clazz

  override def validate(target: AnyRef, errors: Errors): Unit =
    val form = target.asInstanceOf[EditProfileRequest]

    if !Strings.isNullOrEmpty(form.getTown) then
      // город хранится в БД в исходном (raw) виде — ограничение по длине считается по raw-строке
      if form.getTown.length > MaxTownLength then
        errors.rejectValue("town", null, s"Слишком длинное название города (максимум ${MaxTownLength} символов)")

    if !Strings.isNullOrEmpty(form.getName) && form.getName.length > MaxNameLength then
      errors.rejectValue("name", null, s"Слишком длинное имя (максимум ${MaxNameLength} символов)")

    if !Strings.isNullOrEmpty(form.getUrl) && !URLUtil.isUrl(form.getUrl) then
      errors.rejectValue("url", null, "Некорректный URL")

    if form.getPassword2 != null && form.getPassword != null && !form.getPassword.equals(form.getPassword2) then
      errors.reject(null, "введенные пароли не совпадают")

    if !Strings.isNullOrEmpty(form.getPassword) && form.getPassword.length < MinPasswordLength then
      errors.reject(null, s"слишком короткий пароль, минимальная длина: $MinPasswordLength")

    if Strings.isNullOrEmpty(form.getEmail) then
      errors.rejectValue("email", null, "Не указан e-mail")
    else
      try
        val mail = new InternetAddress(form.getEmail, true)
        checkEmail(mail, errors)
      catch
        case e: AddressException =>
          errors.rejectValue("email", null, "Некорректный e-mail: " + e.getMessage)
  end validate
end EditProfileRequestValidator
