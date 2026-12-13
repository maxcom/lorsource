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

import java.util.regex.Pattern

import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*

import com.github.difflib.DiffUtils
import com.github.difflib.patch.AbstractDelta

import ru.org.linux.util.StringUtil

/** Пословенная разница двух коротких текстов — заголовка до правки и после неё — как HTML: неизменённое стоит как было,
  * удалённое — в `<del>`, добавленное — в `<ins>`. Отметки ставит сервер, и страница показывает их без JavaScript;
  * построчный diff текста считает [[TextDiff]].
  *
  * Сравниваются только слова: пробелы в diff не участвуют, иначе библиотека выравнивает правки по первому попавшемуся
  * пробелу (`Foo: bar` → `Foo - baz` превращалось в `<del>:bar</del>`). Пробелы между словами берутся из нового
  * заголовка, поэтому одни лишь пробелы (два вместо одного, неразрывный вместо обычного) изменения не дают.
  */
object InlineDiff:
  /** Слово — буквы, цифры и знаки внутри него (`6.12`, `x86_64`, `what's`); всякий другой знак — сам по себе, чтобы
    * замена кавычки или скобки не захватывала слово рядом с ней
    */
  private val Word: Pattern = Pattern.compile("""[\p{L}\p{N}_]+(?:[.+'/-][\p{L}\p{N}_]+)*|.""", Pattern.DOTALL)

  private val Space: Pattern = Pattern.compile("""[\p{Z}\s]+""")

  /** Слово вместе с пробелами перед ним: по ним видно, какие слова склеены */
  private case class Cell(space: String, word: String)

  /** Кусок результата */
  private enum Piece:
    case Plain(value: String)

    /** spaceBefore / spaceAfter: в старом заголовке перед удалённым и после него стоял пробел — сам он в результат не
      * попадает, но слова не должны склеиться
      */
    case Deleted(value: String, spaceBefore: Boolean, spaceAfter: Boolean)
    case Inserted(value: String)

    def text: String =
      this match
        case Plain(value) =>
          value
        case Deleted(value, _, _) =>
          value
        case Inserted(value) =>
          value

    def marked: Boolean =
      this match
        case _: Deleted | _: Inserted =>
          text.nonEmpty
        case _ =>
          false

    def html: String =
      this match
        case Plain(value) =>
          StringUtil.escapeHtml(value)
        case Deleted(value, _, _) =>
          s"<del>${StringUtil.escapeHtml(value)}</del>"
        case Inserted(value) =>
          s"<ins>${StringUtil.escapeHtml(value)}</ins>"
  end Piece

  private def isSpace(token: String): Boolean = Space.matcher(token).matches()

  private def isSpace(codePoint: Int): Boolean = Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)

  private def cells(text: String): Vector[Cell] =
    val matcher = Word.matcher(text)
    val result = Vector.newBuilder[Cell]
    var space = ""

    while matcher.find() do
      val token = matcher.group()

      if isSpace(token) then
        space += token
      else
        result += Cell(space, token)
        space = ""

    result.result()

  /** Слова кусками: новый кусок начинается там, где перед словом стоит пробел (`Foo:` — один кусок, `Foo: bar` — два)
    */
  private def chunks(cells: Vector[Cell]): Vector[Vector[Cell]] =
    cells
      .tail
      .foldLeft(Vector(Vector(cells.head))): (result, cell) =>
        if cell.space.isEmpty then
          result.init :+ (result.last :+ cell)
        else
          result :+ Vector(cell)

  /** Кусок как текст: без пробелов перед первым словом */
  private def words(cells: Seq[Cell]): String =
    cells.head.word + cells.tail.map(cell => cell.space + cell.word).mkString

  /** @return
    *   HTML с экранированным текстом; None, если видимых различий нет — тексты равны или отличаются только пробелами
    */
  def html(oldText: String, newText: String): Option[String] =
    val oldCells = cells(oldText)
    val newCells = cells(newText)

    // getDeltas возвращает правки не по порядку
    val deltas = DiffUtils
      .diff(oldCells.map(_.word).asJava, newCells.map(_.word).asJava)
      .getDeltas
      .asScala
      .toVector
      .sortBy(_.getSource.getPosition)

    val parts = pieces(oldCells, newCells, deltas)

    Option.when(parts.exists(_.marked))(render(parts))
  end html

  private def adjacent(before: AbstractDelta[String], after: AbstractDelta[String]): Boolean =
    after.getSource.getPosition == before.getSource.getPosition + before.getSource.size &&
      after.getTarget.getPosition == before.getTarget.getPosition + before.getTarget.size

  private def pieces(
      oldCells: Vector[Cell],
      newCells: Vector[Cell],
      deltas: Vector[AbstractDelta[String]]): Vector[Piece] =
    val result = ListBuffer.empty[Piece]
    var newPos = 0
    var index = 0

    while index < deltas.length do
      val newStart = deltas(index).getTarget.getPosition

      // неизменная часть — из нового заголовка
      result += Piece.Plain(newCells.slice(newPos, newStart).map(cell => cell.space + cell.word).mkString)

      // правки, между которыми нет неизменённых слов, — одна замена
      var group = Vector(deltas(index))
      while index + group.length < deltas.length && adjacent(group.last, deltas(index + group.length)) do
        group :+= deltas(index + group.length)

      val oldStart = group.head.getSource.getPosition
      val oldEnd = group.last.getSource.getPosition + group.last.getSource.size
      val newEnd = group.last.getTarget.getPosition + group.last.getTarget.size

      result ++=
        change(
          oldCells.slice(oldStart, oldEnd),
          newCells.slice(newStart, newEnd),
          oldCells.lift(oldEnd).exists(_.space.nonEmpty))

      newPos = newEnd
      index += group.length
    end while

    result += Piece.Plain(newCells.drop(newPos).map(cell => cell.space + cell.word).mkString)

    result.toVector
  end pieces

  /** Одна замена: удалённое — в `<del>`, добавленное — в `<ins>`. Слова заменены по одному — поровну и не склеены —
    * тогда каждая пара стоит отдельно; иначе удаляется одна фраза и добавляется другая. Пробелы остаются вне отметок:
    * перед добавленным словом — из нового заголовка, перед удалённым — из старого. Пробелы старого заголовка рядом с
    * удалённым, которым не нашлось места, в результат не попадают, но слова из-за них не склеиваются
    *
    * @param spaceAfterDeletion
    *   в старом заголовке после удалённого стоял пробел
    */
  private def change(deleted: Vector[Cell], inserted: Vector[Cell], spaceAfterDeletion: Boolean): Vector[Piece] =
    if inserted.isEmpty then
      Vector(Piece.Deleted(words(deleted), deleted.head.space.nonEmpty, spaceAfterDeletion))
    else if deleted.isEmpty then
      Vector(Piece.Plain(inserted.head.space), Piece.Inserted(words(inserted)))
    else
      val delChunks = chunks(deleted)
      val insChunks = chunks(inserted)

      val pairs: Vector[(Vector[Cell], Vector[Cell])] =
        if delChunks.sizeIs > 1 && delChunks.size == insChunks.size then
          delChunks.zip(insChunks)
        else
          Vector(deleted -> inserted)

      pairs
        .zipWithIndex
        .flatMap:
          case ((del, ins), index) =>
            val separator =
              if index == 0 then
                Vector.empty
              else
                Vector(Piece.Plain(del.head.space))

            separator ++
              Vector(
                Piece.Deleted(
                  words(del),
                  spaceBefore = index == 0 && deleted.head.space.nonEmpty,
                  spaceAfter = index == pairs.length - 1 && spaceAfterDeletion),
                Piece.Plain(ins.head.space),
                Piece.Inserted(words(ins))
              )
  end change

  /** Между кусками нужен пробел, если без него склеятся два слова, либо если в старом заголовке здесь стоял пробел, не
    * попавший в результат: рядом с удалённым куском
    */
  private def spaceAfter(before: Piece, after: Piece): Boolean =
    val last = before.text.codePointBefore(before.text.length)
    val first = after.text.codePointAt(0)

    val spaceBeforeDeletion =
      after.match
        case Piece.Deleted(_, spaceBefore, _) =>
          spaceBefore
        case _ =>
          false

    val spaceAfterDeletion =
      before.match
        case Piece.Deleted(_, _, spaceAfter) =>
          spaceAfter
        case _ =>
          false

    !isSpace(last) && !isSpace(first) &&
    ((Character.isLetterOrDigit(last) && Character.isLetterOrDigit(first)) || spaceBeforeDeletion || spaceAfterDeletion)
  end spaceAfter

  private def render(pieces: Vector[Piece]): String =
    val result = new StringBuilder
    // предыдущий непустой кусок: между ним и следующим не должны склеиться два слова
    var previous: Option[Piece] = None

    for piece <- pieces do
      if piece.text.nonEmpty then
        if previous.exists(spaceAfter(_, piece)) then
          result.append(' ')

        result.append(piece.html)
        previous = Some(piece)

    result.toString
  end render
end InlineDiff
