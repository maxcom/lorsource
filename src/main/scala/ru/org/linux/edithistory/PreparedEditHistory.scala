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
package ru.org.linux.edithistory

import java.util
import java.util.Date

import scala.beans.{BeanProperty, BooleanBeanProperty}

import org.jspecify.annotations.Nullable

import ru.org.linux.gallery.Image
import ru.org.linux.poll.Poll
import ru.org.linux.tag.TagRef
import ru.org.linux.topic.PreparedImage
import ru.org.linux.user.User
import ru.org.linux.util.StringUtil

case class PreparedEditHistory(
    @BooleanBeanProperty
    original: Boolean,
    @BeanProperty
    editor: User,
    @BeanProperty
    message: String,
    @BooleanBeanProperty
    current: Boolean,
    @BeanProperty
    title: String,
    @BeanProperty
    tags: util.List[TagRef],
    @BeanProperty
    url: String,
    @BeanProperty
    linktext: String,
    @Nullable @BeanProperty
    minor: java.lang.Boolean,
    @BeanProperty
    editDate: Date,
    /** Опрос записи: у правки — каким он стал после неё, у исходной версии — первоначальный; null, если правка опрос не
      * меняла. Варианты стоят как до правки — оставшиеся с подписями после неё, удалённые как были, — а добавленные
      * идут после них. Что правка изменила, рассказывает [[PollDiff]]
      */
    @BeanProperty
    poll: Poll,
    @BeanProperty
    restoreFrom: java.lang.Integer,
    @BeanProperty
    addedImages: util.List[PreparedImage],
    @BeanProperty
    removedImages: util.List[PreparedImage],
    @BeanProperty
    addedMainImage: util.List[PreparedImage],
    @BeanProperty
    removedMainImage: util.List[PreparedImage],
    @BeanProperty
    addedMissingImages: util.List[Image],
    @BeanProperty
    removedMissingImages: util.List[Image],
    @BeanProperty
    addedMainMissingImage: util.List[Image],
    @BeanProperty
    removedMainMissingImage: util.List[Image],
    /** Unified diff текста, которым закончилась правка, с текстом до неё ([[TextDiff]]); null, если текст правка не
      * меняла
      */
    @Nullable @BeanProperty
    diff: String,
    /** Заголовок после правки целиком; изменившиеся слова — в `<del>` (удалённые) и `<ins>` (добавленные),
      * ([[InlineDiff]]); null, если правка заголовок не меняла либо различий не видно — например, изменились только
      * пробелы
      */
    @Nullable @BeanProperty
    titleDiff: String,
    /** Имена тегов, добавленных правкой; null, если правка теги не меняла. Сами теги стоят в `tags` — после тегов,
      * которые были до правки
      */
    @Nullable @BeanProperty
    addedTags: util.Set[String],
    /** Имена тегов, удалённых правкой; null, если правка теги не меняла. Они тоже стоят в `tags` — там, где стояли до
      * правки
      */
    @Nullable @BeanProperty
    removedTags: util.Set[String],
    /** Отметки правки опроса; null, если правка опрос не меняла либо не изменила в нём ничего видимого. Отмеченные
      * варианты и строка о мультивыборе стоят в `poll`
      */
    @Nullable @BeanProperty
    pollDiff: PollDiff):
  /** Отметки `<del>`/`<ins>` у заголовка, тегов или опроса записи; панель с diff текста — отдельное поле. Правка тегов
    * или опроса, не изменившая ничего видимого, отметок не даёт
    */
  def hasInlineDiff: Boolean =
    titleDiff != null || addedTags != null && (!addedTags.isEmpty || !removedTags.isEmpty) || pollDiff != null

  /** Заголовок для страницы: с отметками, если правка его меняла, иначе экранированный текст; без заголовка — null */
  def getTitleHtml: String =
    if titleDiff != null then
      titleDiff
    else
      Option(title).map(StringUtil.escapeHtml).orNull
end PreparedEditHistory
