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

/** Страница постраничного списка: её строки и признак того, что за ней есть ещё. */
final case class Page[+A](items: Seq[A], hasMore: Boolean)

object Page:
  /** Страница из выборки, сделанной с запасом в одну строку сверх `pageSize`: строка сверх страницы означает, что
    * следующая страница существует. Заполненная страница об этом не говорит — последняя страница может быть заполнена
    * целиком, и ссылка «следующие» с неё вела бы на пустой список или на 404.
    */
  def of[A](rows: Seq[A], pageSize: Int): Page[A] = Page(rows.take(pageSize), rows.sizeIs > pageSize)
end Page
