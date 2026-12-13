<%@ tag pageEncoding="UTF-8" %>
<%--
  ~ Copyright 1998-2026 Linux.org.ru
  ~    Licensed under the Apache License, Version 2.0 (the "License");
  ~    you may not use this file except in compliance with the License.
  ~    You may obtain a copy of the License at
  ~
  ~        http://www.apache.org/licenses/LICENSE-2.0
  ~
  ~    Unless required by applicable law or agreed to in writing, software
  ~    distributed under the License is distributed on an "AS IS" BASIS,
  ~    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  ~    See the License for the specific language governing permissions and
  ~    limitations under the License.
  --%>
<%@ taglib uri="http://java.sun.com/jsp/jstl/core" prefix="c" %>
<%@ taglib uri="http://java.sun.com/jsp/jstl/functions" prefix="fn" %>
<%-- Опрос записи на странице истории правок (history.jsp): выключенные переключатели и подписи вариантов. Правка,
     менявшая опрос, отмечена в них (diff): добавленный вариант — ins, удалённый — del там, где он стоял до правки,
     у переименованного отмечены изменившиеся слова подписи. Отметки ставит сервер, JavaScript не нужен.
     Отметки обёртывают только подпись: ins и del не должны содержать переключатель --%>
<%@ attribute name="poll" required="true" type="ru.org.linux.poll.Poll" %>
<%@ attribute name="diff" required="false" type="ru.org.linux.edithistory.PollDiff" %>

<c:set var="control" value="${poll.multiSelect ? 'checkbox' : 'radio'}"/>
<div class="history-poll">
<c:forEach var="variant" items="${poll.variants}">
  <div class="${control}">
    <label>
      <input type="${control}" disabled name="vote" value="${variant.id}">
      <c:choose>
        <c:when test="${not empty diff && diff.renamed[variant.id] != null}">
          <c:out value="${diff.renamed[variant.id]}" escapeXml="false"/>
        </c:when>
        <c:when test="${not empty diff && diff.removed.contains(variant.id)}">
          <del>${fn:escapeXml(variant.label)}</del>
        </c:when>
        <c:when test="${not empty diff && diff.added.contains(variant.id)}">
          <ins>${fn:escapeXml(variant.label)}</ins>
        </c:when>
        <c:otherwise>${fn:escapeXml(variant.label)}</c:otherwise>
      </c:choose>
    </label>
  </div>
</c:forEach>
<%-- Строка о мультивыборе — только у правки, которая его переключила. В остальных записях единственный или
     множественный выбор виден по переключателю --%>
<c:if test="${not empty diff && diff.oldMultiSelect != null}">
  <p class="history-poll-multiselect">Мультивыбор: <del>${diff.oldMultiSelect ? 'да' : 'нет'}</del> <ins>${poll.multiSelect ? 'да' : 'нет'}</ins></p>
</c:if>
</div>
