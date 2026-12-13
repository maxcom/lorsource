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

import munit.FunSuite

/** Unified diff двух текстов, каким его рисует diff2html на странице истории правок ([[TextDiff]]). */
class TextDiffTest extends FunSuite:
  private def lines(from: Int, to: Int): String = (from to to).map(i => s"line $i").mkString("\n") + "\n"

  test("changed line is shown with three lines of context"):
    val diff = TextDiff.unified(lines(1, 8), lines(1, 8).replace("line 4", "LINE 4"), "edit-7")

    assertEquals(
      diff,
      """--- edit-7
        |+++ edit-7
        |@@ -1,7 +1,7 @@
        | line 1
        | line 2
        | line 3
        |-line 4
        |+LINE 4
        | line 5
        | line 6
        | line 7
        |""".stripMargin
    )

  test("changes far apart give a hunk each"):
    val oldText = lines(1, 11)
    val newText = oldText.replace("line 1\n", "LINE 1\n").replace("line 9\n", "LINE 9\n")

    assertEquals(
      TextDiff.unified(oldText, newText, "edit-1"),
      """--- edit-1
        |+++ edit-1
        |@@ -1,4 +1,4 @@
        |-line 1
        |+LINE 1
        | line 2
        | line 3
        | line 4
        |@@ -6,6 +6,6 @@
        | line 6
        | line 7
        | line 8
        |-line 9
        |+LINE 9
        | line 10
        | line 11
        |""".stripMargin
    )

  test("identical texts give an empty diff"):
    assertEquals(TextDiff.unified(lines(1, 4), lines(1, 4), "edit-1"), "")

  test("line endings alone are not a difference"):
    assertEquals(TextDiff.unified("line 1\r\nline 2\r\n", "line 1\nline 2\n", "edit-1"), "")

  test("trailing newline alone is not a difference"):
    assertEquals(TextDiff.unified("line 1\nline 2\n", "line 1\nline 2", "edit-1"), "")

  test("empty old text"):
    assertEquals(
      TextDiff.unified("", "line 1\nline 2\n", "edit-1"),
      """--- edit-1
        |+++ edit-1
        |@@ -0,0 +1,2 @@
        |+line 1
        |+line 2
        |""".stripMargin
    )
end TextDiffTest
