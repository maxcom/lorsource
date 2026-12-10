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

package ru.org.linux.util

import java.nio.charset.StandardCharsets
import java.security.{GeneralSecurityException, MessageDigest, SecureRandom}
import java.util.HexFormat
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

import com.google.common.hash.Hashing
import com.google.common.html.HtmlEscapers

import ru.org.linux.util.formatter.RuTypoChanger

object StringUtil:
  private val random = new SecureRandom()

  private val LoginCheckRe: Pattern = Pattern.compile("[a-z][a-z0-9_-]*")

  def checkLoginName(login: String): Boolean =
    val lower = login.toLowerCase

    lower.nonEmpty && lower.length < 80 && LoginCheckRe.matcher(lower).matches

  // Кавычки, угловые скобки и пробельные символы запрещены даже в local-part:
  // strict-парсер angus-mail пропускает их внутри quoted-string
  // (например, "<img src=x onerror=...>"@example.com), а на выводе адрес
  // оказывается в href="mailto:..." и в тексте ссылки страницы профиля.
  private val UnsafeEmailCharsRe: Pattern = Pattern.compile("[\\s\"'<>]")

  /** Проверка email при записи: адрес не должен содержать символов, опасных при выводе в HTML. Экранирование на выводе
    * (fn:escapeXml) при этом остаётся обязательным.
    *
    * @param email
    *   адрес, приведённый к каноническому виду (InternetAddress.getAddress)
    * @return
    *   true, если адрес безопасен
    */
  def checkEmail(email: String): Boolean = !UnsafeEmailCharsRe.matcher(email).find

  /** Замена двойного минуса на тире. Символы, а не HTML-сущности: заголовки хранятся в исходном (raw) виде,
    * экранирование выполняется на этапе отображения (JSP c:out). См. также ToHtmlFormatter.MDASH_* для текстов
    * сообщений.
    */
  private val MdashRegex = " -- "
  private val MdashReplace = "\u00A0\u2014 "

  /** Единая типографика заголовков: обрезка пробелов, длинное тире и кавычки.
    *
    * @param title
    *   сырой заголовок
    * @return
    *   типографированный заголовок в виде символов (не HTML), либо "Без заглавия"
    */
  def makeTitle(title: String): String =
    Option(title).map(_.trim).filter(_.nonEmpty) match
      case Some(raw) =>
        new RuTypoChanger()
          .format(raw.replaceAll(MdashRegex, MdashReplace))
          // Вставленные RuTypoChanger HTML-сущности декодируем обратно в символы.
          .replace("&quot;", "\"")
          .replace("&#171;", "«")
          .replace("&#187;", "»")
          .replace("&#8222;", "„")
          .replace("&#8220;", "“")
          .replace("&#8221;", "”")
      case None =>
        "Без заглавия"

  /** Идентификатор Gravatar по спецификации сервиса (https://docs.gravatar.com/rest/hash/): обрезка пробелов, нижний
    * регистр, SHA-256. MD5 Gravatar больше не рекомендует.
    */
  def gravatarHash(email: String): String =
    Hashing.sha256().hashString(email.strip.toLowerCase, StandardCharsets.UTF_8).toString

  def hmacSha256(key: String, message: String): String =
    try
      val secretKey = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256")
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(secretKey)
      HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)))
    catch
      case e: GeneralSecurityException =>
        throw new RuntimeException("Failed to compute HMAC-SHA256", e)

  def verifyHash(expected: String, actual: String): Boolean =
    if expected == null || actual == null then
      false
    else
      try
        MessageDigest.isEqual(HexFormat.of().parseHex(expected), HexFormat.of().parseHex(actual))
      catch
        case _: IllegalArgumentException =>
          false

  def generatePassword: String = (1 to 12).map(_ => (33 + random.nextInt().abs % (126 - 33)).toChar).mkString

  /** Экранируем управляющие html символьные последовательности,
    *
    * @param str
    *   сырая строка
    * @return
    *   экранированная строка
    */
  def escapeHtml(str: String): String = HtmlEscapers.htmlEscaper().escape(str)

  def isUnsignedPositiveNumber(s: String): Boolean = s.matches("\\d+")

  // http://stackoverflow.com/questions/4237625/removing-invalid-xml-characters-from-a-string-in-java
  private val InvalidXml: Pattern =
    Pattern.compile("[^" + "\u0009\r\n" + "\u0020-\uD7FF" + "\uE000-\uFFFD" + "\ud800\udc00-\udbff\udfff" + "]")

  def removeInvalidXmlChars(str: String): String = InvalidXml.matcher(str).replaceAll("")
end StringUtil
