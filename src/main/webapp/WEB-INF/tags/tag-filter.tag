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
<%@ tag pageEncoding="utf-8" %>
<%@ attribute name="tabs" required="true" type="java.util.List<ru.org.linux.group.TagTab>" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="fn" uri="http://java.sun.com/jsp/jstl/functions" %>
<%-- фильтр списка тем по тегу (список группы форума, ленты раздела, группы и форума): на всех страницах списка, каждая
     кнопка ведёт на первую страницу, сохраняя вид списка (filter, lastmod, showignored); кнопки прокрутки по краям
     добавляет tag-filter.js. Пустой tabs — фильтра нет: активные теги пусты --%>
<c:if test="${not empty tabs}">
  <nav class="tag-filter" aria-label="Фильтр по тегам">
    <ul class="tag-filter__nav">
      <c:forEach items="${tabs}" var="tab">
        <li class="tag-filter__item">
          <a class="btn btn-small<c:if test="${tab.current}"> btn-selected</c:if><c:if test="${not tab.current}"> btn-default</c:if>"
             href="${fn:escapeXml(tab.url)}"<c:if test="${tab.current}"> aria-current="page"</c:if>><c:out value="${tab.label}"/></a>
        </li>
      </c:forEach>
    </ul>
  </nav>
</c:if>
