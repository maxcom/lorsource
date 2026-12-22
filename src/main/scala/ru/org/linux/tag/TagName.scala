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

package ru.org.linux.tag

import org.springframework.validation.Errors

import ru.org.linux.user.UserErrorException

object TagName:
  val MaxTagsPerTopic = 10
  private val MinTagLength = 1
  private val MaxTagLength = 32

  private val tagRE = """(?i)([\p{L}\d-](?:[.\p{L}\d \+-]*[\p{L}\d\+-])?)""".r.pattern

  private val firstLetterRE = """[\p{L}\d-]""".r.pattern

  def isGoodTag(tag: String): Boolean =
    tag != null && tagRE.matcher(tag).matches() && tag.length() >= MinTagLength && tag.length() <= MaxTagLength

  /** Проверка фильтра «первая буква» для списков тегов: пустая строка или один допустимый первый символ тега.
    */
  def isGoodFirstLetter(firstLetter: String): Boolean =
    firstLetter.isEmpty || (firstLetter.length == 1 && firstLetterRE.matcher(firstLetter).matches())

  @throws[UserErrorException]
  def checkTag(tag: String): Unit =
    // обработка тега: только буквы/цифры/пробелы, никаких спецсимволов, запятых, амперсандов и <>
    if !isGoodTag(tag) then
      throw new UserErrorException(s"Некорректный тег: '$tag'")

  /** Теги разделяются пайпом или запятой; пустые пропускаются, пробелы по краям обрезаются */
  private def splitTags(tags: String): Array[String] =
    tags.replaceAll("\\|", ",").split(",").map(_.trim).filterNot(_.isEmpty)

  def parseTags(tags: String): Set[String] =
    if tags == null then
      Set.empty[String]
    else
      splitTags(tags).map(_.toLowerCase).toSet

  /** Разбор строки тегов. Error при ошибках
    *
    * @param tags
    *   список тегов через запятую
    * @param errors
    *   класс для ошибок валидации (параметр 'tags')
    * @return
    *   список тегов
    */
  def parseAndValidateTags(tags: String, errors: Errors, maxTags: Int): Seq[String] =
    val (goodTags, badTags) = parseTags(tags).partition(isGoodTag)

    for tag <- badTags do
      // обработка тега: только буквы/цифры/пробелы, никаких спецсимволов, запятых, амперсандов и <>
      if tag.length() > MaxTagLength then
        errors.rejectValue("tags", null, "Слишком длинный тег: '" + tag + "\' (максимум " + MaxTagLength + " символов)")
      else if !isGoodTag(tag) then
        errors.rejectValue("tags", null, "Некорректный тег: '" + tag + '\'')

    if goodTags.sizeIs > maxTags then
      errors.rejectValue("tags", null, "Слишком много тегов (максимум " + maxTags + ')')

    if !errors.hasErrors && goodTags.isEmpty then
      errors.rejectValue("tags", null, "Установите теги")

    goodTags.toVector

  /** Разбор строки тегов. Игнорируем некорректные теги
    *
    * Теги идут в том же порядке, что и в строке: edit_info.oldtags хранит их в порядке, в котором их отсортировала база
    *
    * @param tags
    *   список тегов через запятую
    * @return
    *   список тегов
    */
  def parseAndSanitizeTags(tags: String): Seq[String] =
    if tags == null then
      Vector.empty
    else
      splitTags(tags).map(_.toLowerCase).distinct.filter(isGoodTag).toVector
end TagName
