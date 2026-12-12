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

import java.util

import scala.jdk.CollectionConverters.*

import com.vladsch.flexmark.ext.tables.TableBlock
import com.vladsch.flexmark.html.HtmlRenderer
import com.vladsch.flexmark.html.renderer.{NodeRenderer, NodeRenderingHandler}
import com.vladsch.flexmark.util.data.MutableDataHolder

// Таблицы оборачиваются в div.table-scroll со скроллингом (стили в _base.scss):
// таблица шире экрана прокручивается внутри обёртки и не растягивает страницу.
// Сам вывод таблицы остаётся встроенным — render вызывает перекрытый обработчик.
class ScrollableTableExtension extends HtmlRenderer.HtmlRendererExtension:
  override def rendererOptions(options: MutableDataHolder): Unit = {}

  override def extend(rendererBuilder: HtmlRenderer.Builder, rendererType: String): Unit =
    if rendererBuilder.isRendererType("HTML") then
      rendererBuilder.nodeRendererFactory(_ => new ScrollableTableRenderer)

class ScrollableTableRenderer extends NodeRenderer:
  override def getNodeRenderingHandlers: util.Set[NodeRenderingHandler[?]] =
    Set(
      new NodeRenderingHandler[TableBlock](
        classOf[TableBlock],
        (_, context, html) =>
          html.withAttr().attr("class", "table-scroll").tagLineIndent("div", () => context.delegateRender()))).asJava
