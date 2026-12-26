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

import munit.FunSuite

class PageTest extends FunSuite:
  private val PageSize = 20
  private val Rows: Seq[Int] = 1 to 25

  test("строка сверх страницы — следующая страница существует, в страницу она не попадает"):
    val page = Page.of(Rows.take(PageSize + 1), PageSize)

    assertEquals(page.items, Rows.take(PageSize))
    assert(page.hasMore)

  test("заполненная страница без строки сверх неё — последняя"):
    val page = Page.of(Rows.take(PageSize), PageSize)

    assertEquals(page.items, Rows.take(PageSize))
    assert(!page.hasMore)

  test("неполная страница — последняя"):
    val page = Page.of(Rows.take(PageSize - 1), PageSize)

    assertEquals(page.items, Rows.take(PageSize - 1))
    assert(!page.hasMore)

  test("строк сверх страницы больше одной — следующая страница существует"):
    val page = Page.of(Rows, PageSize)

    assertEquals(page.items, Rows.take(PageSize))
    assert(page.hasMore)

  test("пустая выборка — пустая последняя страница"):
    val page = Page.of(Seq.empty[Int], PageSize)

    assert(page.items.isEmpty)
    assert(!page.hasMore)
end PageTest
