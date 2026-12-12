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

package ru.org.linux.util.markdown

import munit.FunSuite
import org.mockito.Mockito.{mock, when}
import ru.org.linux.comment.CommentDao
import ru.org.linux.spring.SiteConfig
import ru.org.linux.topic.TopicDao
import ru.org.linux.util.LorURI
import ru.org.linux.user.UserService
import ru.org.linux.util.formatter.ToHtmlFormatter
import ru.org.linux.util.URLUtil

class MarkdownFormatterTest extends FunSuite:
  private val Text1 =
    """|# First header 
       |
       |## Second Header
       |
       |```sql
       |select id from table1;
       |```
       |
       |Вот такой должно получиться
       |
       |И это тоже должно работать""".stripMargin

  private val Text1Result =
    """|<h1>First header</h1>
       |<h2>Second Header</h2>
       |<div class="code"><pre><code class="language-sql">select id from table1;
       |</code></pre>
       |</div>
       |<p>Вот такой должно получиться</p>
       |<p>И это тоже должно работать</p>
       |""".stripMargin

  private lazy val markdownFormatter = initFormatter()

  private def initFormatter(): MarkdownFormatter =
    val siteConfig = mock(classOf[SiteConfig])
    val mainURI = LorURI.parse("http://www.linux.org.ru/")
    val secureURI = LorURI.parse("https://www.linux.org.ru/")

    val topicDao = mock(classOf[TopicDao])
    val commentDao = mock(classOf[CommentDao])

    when(siteConfig.getMainURI).thenReturn(mainURI)
    when(siteConfig.getSecureURI).thenReturn(secureURI)

    new FlexmarkMarkdownFormatter(siteConfig, topicDao, commentDao, mock(classOf[UserService]), new ToHtmlFormatter)

  test("testMarkdownFormatter"):
    assertEquals(Text1Result, markdownFormatter.renderToHtml(Text1, false))

  // таблица оборачивается в прокручиваемый div, сама разметка таблицы не меняется
  test("testTableIsWrappedForHorizontalScrolling"):
    val table =
      """|A|B|
         |:--|--:|
         |1|2|
         |""".stripMargin

    val expected =
      """|<div class="table-scroll">
         |<table>
         |<thead>
         |<tr><th align="left">A</th><th align="right">B</th></tr>
         |</thead>
         |<tbody>
         |<tr><td align="left">1</td><td align="right">2</td></tr>
         |</tbody>
         |</table>
         |</div>
         |""".stripMargin

    assertEquals(expected, markdownFormatter.renderToHtml(table, false))
    assertEquals(expected, markdownFormatter.renderToHtml(table, true))
    assertEquals(expected, markdownFormatter.renderWithMinimizedCut(table, false, "https://www.linux.org.ru/x"))
    assertEquals("A B 1 2", markdownFormatter.renderToText(table))

  test("testLinkText"):
    assertEquals("https://www.linux.org.ru/", markdownFormatter.renderToText("https://www.linux.org.ru/"))

    assertEquals("test https://www.linux.org.ru/", markdownFormatter.renderToText("[test](https://www.linux.org.ru/)"))

    assertEquals(
      "X".repeat(100) + "test https://www.linux.org.ru/ 1234",
      markdownFormatter.renderToText("X".repeat(100) + "[test](https://www.linux.org.ru/) 1234"))

    assertEquals(
      "@ (linux.org.ru) https://www.linux.org.ru/",
      markdownFormatter.renderToText("[@](https://www.linux.org.ru/)"))

    assertEquals("@ (---) http://#$#@$@QW", markdownFormatter.renderToText("[@](http://#$#@$@QW)"))

  test("testUnsafeLinkSchemesSuppressed"):
    for url <- Seq(
        "javascript:alert(1)",
        "JaVaScRiPt:alert(document.cookie)",
        "JAVASCRIPT:alert(1)",
        "vbscript:msgbox(1)",
        "VBScript:msgbox(1)",
        "data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==",
        "DATA:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg=="
      )
    do
      val rendered = markdownFormatter.renderToHtml(s"[x]($url)", false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assertEquals("<p>x</p>\n", rendered)

  test("testUnsafeLinkSchemesInImagesSuppressed"):
    for url <- Seq(
        "javascript:alert(1)",
        "JaVaScRiPt:alert(1)",
        "data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==")
    do
      val rendered = markdownFormatter.renderToHtml(s"![alt]($url)", false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assertEquals("<p>alt</p>\n", rendered)

  test("testUnsafeLinkSchemeDoubleEntityEncodedInImageSuppressed"):
    for url <- Seq(
        "javascript&amp;#58;alert(1)",
        "javascript&amp;#x3a;alert(1)",
        "javascript&amp;colon;alert(1)")
    do
      val rendered = markdownFormatter.renderToHtml(s"![alt]($url)", false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assertEquals("<p>alt</p>\n", rendered)

  test("testUnsafeLinkSchemeInReferenceLinkSuppressed"):
    val rendered = markdownFormatter.renderToHtml("[x][r]\n\n[r]: JAVASCRIPT:alert(1)", false)

    assert(!rendered.contains("<a"), s"expected no anchor: $rendered")
    assertEquals("<p>x</p>\n", rendered)

  test("testNonAllowlistedSchemeInReferenceLinkSuppressed"):
    for url <- Seq(
        "file:///etc/passwd",
        "tel:+79990001100",
        "magnet:?xt=urn:btih:deadbeef")
    do
      val rendered = markdownFormatter.renderToHtml(s"[x][r]\n\n[r]: $url", false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assertEquals("<p>x</p>\n", rendered)

  test("testUnsafeLinkSchemeEntityEncodedSuppressed"):
    for url <- Seq(
        "java&Tab;script:alert(1)",
        "javascript&colon;alert(1)",
        "jav&NewLine;ascript:alert(1)",
        "java&#115;cript:alert(origin)",
        "&#106;avascript:alert(document.domain)")
    do
      val rendered = markdownFormatter.renderToHtml(s"[x]($url)", false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assertEquals("<p>x</p>\n", rendered)

  test("testUnsafeLinkSchemeDoubleEntityEncodedSuppressed"):
    for url <- Seq(
        "javascript&amp;#58;alert(1)",
        "javascript&amp;#x3a;alert(1)",
        "javascript&amp;colon;alert(1)",
        "java&amp;#115;cript:alert(1)",
        "java&amp;#10;script:alert(1)")
    do
      val rendered = markdownFormatter.renderToHtml(s"[x]($url)", false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assertEquals("<p>x</p>\n", rendered)

  test("testUnsafeLinkSchemeEntityEncodedInReferenceLinkSuppressed"):
    val rendered = markdownFormatter.renderToHtml("[x][r]\n\n[r]: javascript&colon;alert(1)", false)

    assert(!rendered.contains("<a"), s"expected no anchor: $rendered")
    assertEquals("<p>x</p>\n", rendered)

  test("testUnsafeLinkSchemeDoubleEntityEncodedInReferenceLinkSuppressed"):
    for url <- Seq(
        "javascript&amp;#58;alert(1)",
        "javascript&amp;colon;alert(1)")
    do
      val rendered = markdownFormatter.renderToHtml(s"[x][r]\n\n[r]: $url", false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assertEquals("<p>x</p>\n", rendered)

  test("testSafeSchemeInReferenceLinkAllowed"):
    val rendered = markdownFormatter.renderToHtml("[x][r]\n\n[r]: https://linux.org.ru/", false)

    assert(rendered.contains("<a href="), s"expected anchor: $rendered")

  test("testUnsafeLinkSchemeInAutolinkSuppressed"):
    for url <- Seq(
        "<javascript:alert(1)>",
        "<JaVaScRiPt:alert(1)>",
        "<data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==>")
    do
      val rendered = markdownFormatter.renderToHtml(url, false)

      assert(!rendered.contains("<a"), s"expected no anchor for $url: $rendered")
      assert(!rendered.contains("href"), s"expected no href for $url: $rendered")

  test("testSafeLinkSchemesAllowed"):
    for url <- Seq(
        "https://linux.org.ru/",
        "http://example.com/a",
        "ftp://ftp.example.com/pub/",
        "mailto:user@example.com",
        "news:comp.lang.linux",
        "/forum/linux-org-ru/",
        "//example.com/x",
        "#anchor"
      )
    do
      val rendered = markdownFormatter.renderToHtml(s"[x]($url)", false)

      assert(rendered.contains("<a href="), s"expected anchor for $url: $rendered")
      assert(!rendered.contains("javascript") && !rendered.contains("data:"), s"unexpected scheme in $url: $rendered")

  test("testLinksWithAmpersandInQueryAllowed"):
    for url <- Seq(
        "https://example.com/?a=1&b=2",
        "/forum?a=b&c=d")
    do
      val rendered = markdownFormatter.renderToHtml(s"[x]($url)", false)

      assert(rendered.contains("<a href="), s"expected anchor for $url: $rendered")

  test("testUrlUtilIsSafeLinkUrl"):
    assert(!URLUtil.isSafeLinkUrl("javascript:alert(1)"))
    assert(!URLUtil.isSafeLinkUrl("jav\tascript:alert(1)"))
    assert(!URLUtil.isSafeLinkUrl(" javascript:alert(1)"))
    assert(!URLUtil.isSafeLinkUrl("JavaScript:alert(1)"))
    assert(!URLUtil.isSafeLinkUrl("data:text/html,x"))
    assert(!URLUtil.isSafeLinkUrl("vbscript:x"))
    assert(!URLUtil.isSafeLinkUrl("javascript&#58;alert(1)"))
    assert(!URLUtil.isSafeLinkUrl("javascript&#x3a;alert(1)"))
    assert(!URLUtil.isSafeLinkUrl("javascript&colon;alert(1)"))
    assert(!URLUtil.isSafeLinkUrl("java&#115;cript:alert(1)"))
    assert(!URLUtil.isSafeLinkUrl("https&#58;//evil.example/"))
    assert(URLUtil.isSafeLinkUrl("https://linux.org.ru/"))
    assert(URLUtil.isSafeLinkUrl("HTTPS://linux.org.ru/"))
    assert(URLUtil.isSafeLinkUrl("mailto:a@b.ru"))
    assert(URLUtil.isSafeLinkUrl("/forum?a=b:c"))
    assert(URLUtil.isSafeLinkUrl("/forum?a=b&c=d"))
    assert(URLUtil.isSafeLinkUrl("https://example.com/?a=1&b=2"))
    assert(URLUtil.isSafeLinkUrl("#a:b"))
    assert(URLUtil.isSafeLinkUrl("//example.com/x"))
    assert(URLUtil.isSafeLinkUrl("no-scheme-text"))

  // упоминание пользователя через @ должно подсвечиваться, даже если оно
  // стоит в начале строки внутри абзаца (после мягкого переноса \n или \r\n).
  // См. https://127.0.0.1:8080/forum/linux-org-ru/1948702?cid=1949491
  test("testMentionAfterSoftLineBreak"):
    val lf = "@Aceler\n@Aceler"
    val crlf = "@Aceler\r\n@Aceler\r\n@Aceler"

    val renderedLf = markdownFormatter.renderToHtml(lf, false)
    val renderedCrlf = markdownFormatter.renderToHtml(crlf, false)

    // несуществующий в моке пользователь рендерится в <s>@nick</s>;
    // каждое обнаруженное упоминание даёт такой блок
    val countLf = countOccurrences(renderedLf, "<s>@Aceler</s>")
    val countCrlf = countOccurrences(renderedCrlf, "<s>@Aceler</s>")

    assertEquals(2, countLf)
    assertEquals(3, countCrlf)

  private def countOccurrences(haystack: String, needle: String): Int =
    var count = 0
    var idx = 0
    while {
      idx = haystack.indexOf(needle, idx);
      idx != -1
    } do
      count += 1
      idx += needle.length
    count
