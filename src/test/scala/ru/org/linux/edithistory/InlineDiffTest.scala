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

/** Пословенный diff заголовка, каким его получает страница истории правок ([[InlineDiff]]). */
class InlineDiffTest extends FunSuite:
  private def html(oldText: String, newText: String): String =
    InlineDiff.html(oldText, newText).getOrElse(fail(s"различий не найдено: «$oldText» → «$newText»"))

  private def withoutSpaces(text: String): String = text.replaceAll("[\\p{Z}\\s]+", "")

  /** Текст результата без отметок `without`: без `del` остаётся новый заголовок, без `ins` — старый. Пробелы не
    * считаются: не попавшие в результат пробелы рядом с удалённым и разделитель между удалённым и добавленным словом
    * тут значения не имеют
    */
  private def text(result: String, without: String): String =
    val kept = result.replaceAll(s"<$without>.*?</$without>", "").replaceAll("<[^>]+>", "")

    withoutSpaces(
      kept
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&"))

  private val cases =
    List(
      ("Вышел Linux 6.12", "Вышел Linux 6.13"),
      ("foo bar", "foo baz bar"),
      ("foo baz bar", "foo bar"),
      ("Foo bar baz", "Foo bar qux"),
      ("Foo: bar", "Foo - baz"),
      ("Foo bar", "Baz qux quux"),
      ("Foo", "Foo!"),
      ("Foo:", "Foo"),
      ("foo (bar)", "foo"),
      ("foo bar .", "foo."),
      ("(испр) текст", "текст"),
      ("текст", "(испр) текст"),
      ("«Foo»", "\"Foo\""),
      ("old title", "new one"),
      ("linux", "Linux"),
      ("", "New title"),
      ("New title", ""),
      ("a b c", "a bc"),
      ("a  b c", "a bc d"),
      ("a <b> & \"c\"", "a <i> & \"c\""),
      ("a 😀 b", "a 😎 b")
    )

  test("a replaced word is deleted and inserted in its place"):
    assertEquals(html("Вышел Linux 6.12", "Вышел Linux 6.13"), "Вышел Linux <del>6.12</del> <ins>6.13</ins>")

  test("an inserted word is marked, the words around it are not"):
    assertEquals(html("foo bar", "foo baz bar"), "foo <ins>baz</ins> bar")

  test("a deleted word is struck out between its neighbours"):
    assertEquals(html("foo baz bar", "foo bar"), "foo <del>baz</del> bar")

  test("a sign is a word of its own: it does not swallow the word next to it"):
    assertEquals(html("Foo", "Foo!"), "Foo<ins>!</ins>")
    assertEquals(html("Foo:", "Foo"), "Foo<del>:</del>")
    assertEquals(html("«Foo»", "\"Foo\""), "<del>«</del><ins>&quot;</ins>Foo<del>»</del><ins>&quot;</ins>")

  test("words replaced one by one stand in pairs"):
    assertEquals(html("Foo: bar", "Foo - baz"), "Foo<del>:</del> <ins>-</ins> <del>bar</del> <ins>baz</ins>")

  test("a phrase replaced with another is deleted and inserted whole"):
    assertEquals(html("Foo bar", "Baz qux quux"), "<del>Foo bar</del> <ins>Baz qux quux</ins>")

  test("spaces stay outside the marks"):
    assertEquals(html("(испр) текст", "текст"), "<del>(испр)</del> текст")
    assertEquals(html("текст", "(испр) текст"), "<ins>(испр)</ins> текст")
    assertEquals(html("foo (bar)", "foo"), "foo <del>(bar)</del>", "пробел перед удалённым не склеивает слова")
    assertEquals(html("foo bar .", "foo."), "foo <del>bar</del> .", "пробел после удалённого слова остаётся на месте")

  test("a case change is a replacement"):
    assertEquals(html("linux", "Linux"), "<del>linux</del> <ins>Linux</ins>")

  test("a title that appears or disappears is only inserted or only deleted"):
    assertEquals(html("", "New title"), "<ins>New title</ins>")
    assertEquals(html("New title", ""), "<del>New title</del>")

  test("a removed space between words is a change"):
    assertEquals(html("a b c", "a bc"), "a <del>b c</del> <ins>bc</ins>")

  test("the text of the titles is escaped, the marks are the only tags"):
    assertEquals(
      html("""a <b> & "c" """, """a <i> & "c" """),
      "a &lt;<del>b</del> <ins>i</ins>&gt; &amp; &quot;c&quot;")
    assertEquals(html("<ins>", "<del>"), "&lt;<del>ins</del> <ins>del</ins>&gt;")

  test("emoji are compared whole, not by halves"):
    assertEquals(html("a 😀 b", "a 😎 b"), "a <del>😀</del> <ins>😎</ins> b")

  test("equal titles and titles differing only in spaces give no marks"):
    for (oldText, newText) <- List(
        ("Foo bar", "Foo bar"),
        ("Foo  bar", "Foo bar"),
        ("Foo\tbar", "Foo bar"),
        ("Foo bar ", "Foo bar"),
        (" Foo bar", "Foo bar"),
        ("Foo\u00A0bar", "Foo bar"))
    do
      assertEquals(InlineDiff.html(oldText, newText), None, s"«$oldText» → «$newText»")

  test("without del the result is the new title"):
    for (oldText, newText) <- cases do
      assertEquals(text(html(oldText, newText), "del"), withoutSpaces(newText), s"«$oldText» → «$newText»")

  test("without ins the result is the old title"):
    for (oldText, newText) <- cases do
      assertEquals(text(html(oldText, newText), "ins"), withoutSpaces(oldText), s"«$oldText» → «$newText»")

  test("spaces do not get into the marks"):
    for (oldText, newText) <- cases do
      val result = html(oldText, newText)

      assert(!result.matches("(?s).*<(?:del|ins)>\\s.*"), s"пробел в начале отметки: $result")
      assert(!result.matches("(?s).*\\s</(?:del|ins)>.*"), s"пробел в конце отметки: $result")
end InlineDiffTest
