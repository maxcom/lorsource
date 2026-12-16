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

package ru.org.linux.csrf

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

import munit.FunSuite

/** Фильтр подключён к цепочке springapp-security.xml. Запросы web-тестов идут как из браузера (WebHelper ставит
  * Origin), поэтому по остальным тестам отсутствие фильтра незаметно: проверку источника они прошли бы и без него.
  * Отказ без заголовков проверяет RequestOriginWebTest, а место в цепочке — эта проверка по самому файлу конфигурации:
  * сразу после CsrfFilter фильтр оставляет запрос с неверным токеном за проверкой токена и её сообщением.
  */
class RequestOriginWiringTest extends FunSuite:
  private val SecurityNamespace = "http://www.springframework.org/schema/security"
  private val BeansNamespace = "http://www.springframework.org/schema/beans"

  private lazy val document =
    val factory = DocumentBuilderFactory.newInstance()

    factory.setNamespaceAware(true)
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)

    factory.newDocumentBuilder().parse(File("src/main/webapp/WEB-INF/springapp-security.xml"))

  test("RequestOriginFilter стоит в основной цепочке сразу после CsrfFilter"):
    // основная цепочка — единственная, где включён <csrf>; статика обходится цепочками security="none"
    val http = elements(document.getElementsByTagNameNS(SecurityNamespace, "http")).filter: chain =>
      chain.getElementsByTagNameNS(SecurityNamespace, "csrf").getLength > 0

    assertEquals(http.size, 1, "цепочка с <csrf>")

    val placement = elements(http.head.getElementsByTagNameNS(SecurityNamespace, "custom-filter"))
      .filter(_.getAttribute("ref") == "requestOriginFilter")
      .map(chain => (chain.getAttribute("position"), chain.getAttribute("after")))

    assertEquals(placement, List(("", "CSRF_FILTER")))

  test("requestOriginFilter — фильтр проверки источника запроса"):
    val classes = elements(document.getElementsByTagNameNS(BeansNamespace, "bean"))
      .filter(_.getAttribute("id") == "requestOriginFilter")
      .map(_.getAttribute("class"))

    assertEquals(classes, List("ru.org.linux.csrf.RequestOriginFilter"))

  private def elements(nodes: org.w3c.dom.NodeList): List[org.w3c.dom.Element] = (0 until nodes.getLength)
    .map(nodes.item)
    .toList
    .collect { case element: org.w3c.dom.Element =>
      element
    }
end RequestOriginWiringTest
