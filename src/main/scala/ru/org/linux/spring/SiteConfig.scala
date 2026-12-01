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

package ru.org.linux.spring

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import ru.org.linux.util.LorURI

import java.util.Properties

/** Конфигурация
  */
@Service
class SiteConfig(
    @Qualifier("properties")
    properties: Properties):
  val mainURI: LorURI =
    try
      LorURI.parse(properties.getProperty("MainUrl"))
    catch
      case e: Exception =>
        throw new RuntimeException(SiteConfig.ErrMsg + e.getMessage)

  if !mainURI.isAbsolute then
    throw new RuntimeException(SiteConfig.ErrMsg + "URI not absolute path")

  val secureURI: LorURI =
    try
      LorURI.parse(properties.getProperty("SecureUrl", mainURI.toString.replaceFirst("http", "https")))
    catch
      case e: Exception =>
        throw new RuntimeException(SiteConfig.ErrMsg + e.getMessage)

  def getSecureUrlWithoutSlash: String = getSecureUrl.replaceFirst("/$", "")

  def getSecureUrl: String = secureURI.toString

  def getSecureURI: LorURI = secureURI

  def getWSUrl: String = properties.getProperty("WSUrl")

  def getMainURI: LorURI = mainURI

  def getElasticsearch: String = properties.getProperty("Elasticsearch")

  def getHTMLPathPrefix: String = properties.getProperty("HTMLPathPrefix")

  def getUploadPath: String = properties.getProperty("upload.path")

  def getCaptchaPublicKey: String = properties.getProperty("captcha.public")

  def getCaptchaPrivateKey: String = properties.getProperty("captcha.private")

  def getSecret: String = properties.getProperty("Secret")

  def getAdminEmailAddress: String = properties.getProperty("admin.emailAddress")

  /** Нижняя граница случайной задержки ответа при входе и восстановлении пароля, защита от перебора и тайминг-атак.
    * Диапазон включительный. При отсутствии ключа берётся значение по умолчанию: потеря настройки не должна снимать
    * защиту.
    */
  val loginDelayMinMillis: Int =
    properties.getProperty("LoginDelayMin", SiteConfig.DefaultLoginDelayMinMillis.toString).toInt

  /** Верхняя граница задержки. */
  val loginDelayMaxMillis: Int =
    properties.getProperty("LoginDelayMax", SiteConfig.DefaultLoginDelayMaxMillis.toString).toInt

  require(
    loginDelayMinMillis >= 0 && loginDelayMaxMillis >= loginDelayMinMillis,
    s"Invalid login delay: LoginDelayMin=$loginDelayMinMillis, LoginDelayMax=$loginDelayMaxMillis"
  )

  /** Разрешено ли модераторам править чужие комментарии.
    *
    * @return
    *   true если разрешено, иначе false
    */
  def isModeratorAllowedToEditComments: Boolean =
    val property = properties.getProperty("comment.isModeratorAllowedToEdit")
    if property == null then
      false
    else
      property.toBoolean

  /** Добавление заголовков Strict-Transport-Security.
    *
    * @return
    *   true если разрешено, иначе false
    */
  def enableHsts(): Boolean =
    val property = properties.getProperty("EnableHsts")
    if property == null then
      false
    else
      property.toBoolean

  /** По истечении какого времени с момента добавления комментарий нельзя будет изменять.
    *
    * @return
    *   время в минутах
    */
  def getCommentExpireMinutesForEdit: Int =
    val property = properties.getProperty("comment.expireMinutesForEdit")
    property.toInt

  /** Разрешено ли редактировать комментарии, если есть ответы.
    *
    * @return
    *   true если разрешено, иначе false
    */
  def isCommentEditingAllowedIfAnswersExists: Boolean =
    val property = properties.getProperty("comment.isEditingAllowedIfAnswersExists")
    if property == null then
      false
    else
      property.toBoolean

  /** какое минимальное значение скора должно быть, чтобы пользователь мог редактировать комментарии.
    *
    * @return
    *   минимальное значение скора
    */
  def getCommentScoreValueForEditing: Int =
    val property = properties.getProperty("comment.scoreValueForEditing")
    property.toInt

  def getTelegramToken: String = properties.getProperty("telegram.token")

  def getFallbackProxyHost: String = properties.getProperty("fallback.proxy.host")

  def getFallbackProxyPort: Int = properties.getProperty("fallback.proxy.port").toInt

  /** Удалять ли физически старые аватарки пользователей.
    *
    * @return
    *   true если разрешено удалять, иначе false (только логгирование)
    */
  def cleanOldUserpics: Boolean =
    val property = properties.getProperty("cleanOldUserpics")
    if property == null then
      false
    else
      property.toBoolean

  /** Удалять ли физически файлы старых удалённых изображений (раз в день).
    *
    * @return
    *   true если разрешено удалять, иначе false (по умолчанию выключено)
    */
  def cleanOldImages: Boolean =
    val property = properties.getProperty("cleanOldImages")
    if property == null then
      false
    else
      property.toBoolean

  /** Удалять ли неактивных пользователей без активности: заблокированных более 3 лет назад и не заходивших более 10 лет
    * (раз в день ночью).
    *
    * @return
    *   true если разрешено удалять, иначе false (только логгирование кандидатов)
    */
  def cleanInactiveUsers: Boolean =
    val property = properties.getProperty("cleanInactiveUsers")
    if property == null then
      false
    else
      property.toBoolean

  /** Удалять ли физически старые удалённые комментарии неактивных пользователей (раз в день ночью).
    *
    * @return
    *   true если разрешено удалять, иначе false (только логгирование кандидатов)
    */
  def cleanOldDeletedComments: Boolean =
    val property = properties.getProperty("cleanOldDeletedComments")
    if property == null then
      false
    else
      property.toBoolean

  /** Удалять ли физически старые удалённые топики без комментариев неактивных пользователей (раз в день ночью).
    *
    * @return
    *   true если разрешено удалять, иначе false (только логгирование кандидатов)
    */
  def cleanOldDeletedTopics: Boolean =
    val property = properties.getProperty("cleanOldDeletedTopics")
    if property == null then
      false
    else
      property.toBoolean

  /** Удалять ли неиспользуемые записи словаря user_agents (раз в день, по умолчанию выключено).
    *
    * @return
    *   true если разрешено удалять, иначе false (только логгирование кандидатов)
    */
  def cleanUserAgents: Boolean =
    val property = properties.getProperty("cleanUserAgents")
    if property == null then
      false
    else
      property.toBoolean

object SiteConfig:
  private val ErrMsg = "Invalid MainUrl property: "

  val DefaultLoginDelayMinMillis = 1000
  val DefaultLoginDelayMaxMillis = 3000
