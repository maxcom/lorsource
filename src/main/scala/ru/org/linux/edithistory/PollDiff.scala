/*
 * Copyright 1998-2026 Linux.org.ru
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */
package ru.org.linux.edithistory

import java.util

import scala.beans.BeanProperty

import org.jspecify.annotations.Nullable

/** Что правка изменила в опросе: отметки вариантов опроса записи истории ([[PreparedEditHistory.poll]]). Варианты
  * сопоставляются по id. Варианта с тем же id нет в опросе после правки — он удалён; вариант с id, которого не было,
  * добавлен; вариант с другой подписью переименован, и его подпись после правки — с отметками на изменившихся словах
  * ([[InlineDiff]]). Признак мультивыбора — единственное, что правка меняет в опросе целиком
  */
case class PollDiff(
    /** id вариантов, добавленных правкой. В опросе записи они стоят после вариантов, которые были до правки */
    @BeanProperty
    added: util.Set[Integer],
    /** id вариантов, удалённых правкой. В опросе записи они стоят там, где стояли до правки */
    @BeanProperty
    removed: util.Set[Integer],
    /** id переименованного варианта и его подпись после правки — HTML с `<del>`/`<ins>` на изменившихся словах, текст
      * экранирован. Подпись, отличающаяся только пробелами, сюда не попадает: видимых отличий нет
      */
    @BeanProperty
    renamed: util.Map[Integer, String],
    /** Мультивыбор до правки; null, если правка его не меняла */
    @Nullable @BeanProperty
    oldMultiSelect: java.lang.Boolean):
  /** Есть ли что отмечать. Правка записана как менявшая опрос, но видимых отличий может не быть — например, подписи
    * вариантов различаются только пробелами
    */
  def hasMarks: Boolean = !added.isEmpty || !removed.isEmpty || !renamed.isEmpty || oldMultiSelect != null
end PollDiff
