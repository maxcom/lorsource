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
package ru.org.linux.group

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

import scala.beans.{BeanProperty, BooleanBeanProperty}

import ru.org.linux.tag.{TagInfo, TagRef}

/** Вкладка фильтра списка тем по тегу (tag-filter.tag): подпись, адрес и признак текущей */
case class TagTab(
    @BeanProperty
    label: String,
    @BeanProperty
    url: String,
    @BooleanBeanProperty
    current: Boolean)

object TagTab:
  private val AllTopicsTab = "все"

  /** Вкладки фильтра списка тем по тегу — «все» и активные теги. None — вкладок нет: активные теги пусты.
    *
    * Каждая вкладка ведёт на первую страницу списка; `params` — включённые параметры его адреса (filter, lastmod,
    * showignored), они сохраняются в адресах вкладок.
    *
    * Тег из адреса, которого нет среди активных, показываем последней вкладкой: иначе ни одна вкладка не отмечена и не
    * видно, чем отфильтрован список.
    */
  def tabs(
      baseUrl: String,
      activeTags: Seq[TagRef],
      currentTag: Option[TagInfo],
      params: Seq[(String, String)]): Option[Seq[TagTab]] =
    if activeTags.isEmpty then
      None
    else
      val tags =
        activeTags ++
          currentTag.filterNot(tag => activeTags.exists(_.name == tag.name)).map(tag => TagRef(tag.name, None))

      Some(
        TagTab(AllTopicsTab, filterUrl(baseUrl, None, params), currentTag.isEmpty) +:
          tags.map { tag =>
            TagTab(tag.name, filterUrl(baseUrl, Some(tag.name), params), currentTag.exists(_.name == tag.name))
          })

  /** Адрес первой страницы списка с фильтром по тегу и включёнными параметрами `params`.
    *
    * Имя тега кодируется как в форме («c++» → c%2B%2B): `<spring:param>` оставляет плюс как есть, и контейнер
    * превращает его в пробел — по такой ссылке тег не находится.
    */
  def filterUrl(baseUrl: String, tag: Option[String], params: Seq[(String, String)]): String =
    val query = (tag.map("tag" -> _).toSeq ++ params)
      .map((name, value) => s"$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}")
      .mkString("&")

    if query.isEmpty then
      baseUrl
    else
      s"$baseUrl?$query"
  end filterUrl
end TagTab
