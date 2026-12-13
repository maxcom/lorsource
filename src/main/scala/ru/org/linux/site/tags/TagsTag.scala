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
package ru.org.linux.site.tags

import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util

import scala.jdk.CollectionConverters.*

import jakarta.servlet.jsp.JspException
import jakarta.servlet.jsp.tagext.{Tag, TagSupport}

import ru.org.linux.tag.TagRef
import ru.org.linux.util.StringUtil

/** tags tag
  */
class TagsTag extends TagSupport:
  private var list: Seq[TagRef] = scala.compiletime.uninitialized
  private var deletable: Boolean = false

  /** Имена тегов, добавленных и удалённых правкой (страница истории правок): в списке они стоят без ссылок —
    * добавленные как <ins>, удалённые как <del>
    */
  private var added: Set[String] = Set.empty
  private var removed: Set[String] = Set.empty

  def setList(list: util.List[TagRef]): Unit = this.list = list.asScala.toSeq

  def setDeletable(value: Boolean): Unit = deletable = value

  def setAdded(added: util.Set[String]): Unit = this.added = Option(added).map(_.asScala.toSet).getOrElse(Set.empty)

  def setRemoved(removed: util.Set[String]): Unit =
    this.removed = Option(removed).map(_.asScala.toSet).getOrElse(Set.empty)

  @throws[JspException]
  override def doStartTag(): Int =
    val out = pageContext.getOut

    if list != null then
      try
        val buf = new StringBuilder("<p class=\"tags\"><i class=\"icon-tag\"></i>&nbsp;")

        buf.append(
          list
            .map { el =>
              val name = StringUtil.escapeHtml(el.name)

              (
                if removed.contains(el.name) then
                  s"""<del class=tag>$name</del>"""
                else if added.contains(el.name) then
                  s"""<ins class=tag>$name</ins>"""
                else if el.url.isDefined then
                  s"""<a class=tag rel=tag href="${el.url.get}">$name</a>"""
                else
                  s"""<span class=tag>$name</span>"""
              )
              + (
                if deletable then
                  s""" [<a href="/tags/delete?tagName=${URLEncoder.encode(el.name, StandardCharsets.UTF_8)}">X</a>]"""
                else
                  ""
              )
            }
            .mkString(", "))

        buf.append("</p>")

        out.append(buf)
      catch
        case e: IOException =>
          throw new JspException("Error:" + e.getMessage)
    end if

    Tag.SKIP_BODY
  end doStartTag
end TagsTag
