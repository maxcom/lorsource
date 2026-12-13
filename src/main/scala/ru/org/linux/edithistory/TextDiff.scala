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

import java.io.StringWriter
import java.util.List as JList
import java.util.function.Function

import com.github.difflib.DiffUtils
import com.github.difflib.unifieddiff.{UnifiedDiff, UnifiedDiffFile, UnifiedDiffWriter}

/** Unified diff двух версий текста — в том виде, в каком его рисует diff2html на странице истории правок. */
object TextDiff:
  /** Сколько неизменённых строк показывать до и после изменения */
  private val ContextSize = 3

  /** @param name
    *   имя в заголовке diff. diff2html строит по нему id блока, поэтому на странице оно должно быть уникальным;
    *   расширения в нём быть не должно — по нему diff2html угадывает язык для подсветки
    * @return
    *   unified diff; пустая строка, если построчно тексты не различаются (например, изменились только концы строк)
    */
  def unified(oldText: String, newText: String, name: String): String =
    val oldLines = lines(oldText)
    val originalLines: Function[String, JList[String]] = _ => oldLines

    val file = UnifiedDiffFile.from(name, name, DiffUtils.diff(oldLines, lines(newText)))
    val out = new StringWriter()

    UnifiedDiffWriter.write(UnifiedDiff.from(null, null, file), originalLines, out, ContextSize)

    out.toString

  // lines() не возвращает пустую строку после последнего перевода: иначе она попала бы в diff как лишняя пустая
  // строка. Концы строк (\n, \r\n) тоже не попадают в diff — изменение одних только концов строк не показывается
  private def lines(text: String): JList[String] = text.lines().toList()
end TextDiff
