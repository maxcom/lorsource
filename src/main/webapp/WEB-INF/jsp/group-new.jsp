<%@ page session="false" %>
<%@ page info="last active topics" %>
<%@ page contentType="text/html; charset=utf-8" %>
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
<%--@elvariable id="topicsList" type="java.util.List<ru.org.linux.group.TopicsListItem>"--%>
<%--@elvariable id="group" type="ru.org.linux.group.Group"--%>
<%--@elvariable id="section" type="ru.org.linux.section.Section"--%>
<%--@elvariable id="firstPage" type="java.lang.Boolean"--%>
<%--@elvariable id="groupList" type="java.util.List<ru.org.linux.group.Group>"--%>
<%--@elvariable id="lastmod" type="java.lang.Boolean"--%>
<%--@elvariable id="addable" type="java.lang.Boolean"--%>
<%--@elvariable id="offset" type="java.lang.Integer"--%>
<%--@elvariable id="showDeleted" type="java.lang.Boolean"--%>
<%--@elvariable id="template" type="ru.org.linux.site.Template"--%>
<%--@elvariable id="year" type="java.lang.Integer"--%>
<%--@elvariable id="month" type="java.lang.Integer"--%>
<%--@elvariable id="url" type="java.lang.String"--%>
<%--@elvariable id="groupInfo" type="ru.org.linux.group.PreparedGroupInfo"--%>
<%--@elvariable id="hasNext" type="java.lang.Boolean"--%>
<%--@elvariable id="tagTabs" type="java.util.List<ru.org.linux.group.TagTab>"--%>
<%--@elvariable id="tab" type="ru.org.linux.group.TagTab"--%>
<%@ taglib tagdir="/WEB-INF/tags" prefix="lor" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="fn" uri="http://java.sun.com/jsp/jstl/functions" %>
<%@ taglib prefix="l" uri="http://www.linux.org.ru" %>
<%@ taglib prefix="form" uri="http://www.springframework.org/tags/form" %>
<%@ taglib prefix="ftm" uri="http://java.sun.com/jsp/jstl/fmt" %>

<jsp:include page="/WEB-INF/jsp/head.jsp"/>
<script type="text/javascript">
    <!--
    function goto(mySelect) {
        window.location.href = mySelect.options[mySelect.selectedIndex].value;
    }
    -->
</script>

<title>${section.name} — <c:out value="${group.title}"/>
  <c:if test="${year != null}">
    — Архив ${year}, ${l:getMonthName(month)}
  </c:if>

  <c:if test="${tag != null}">
    (тег ${tag.name})
  </c:if>
</title>
<link rel="alternate" href="/section-rss.jsp?section=${group.sectionId}&amp;group=${group.id}" type="application/rss+xml">

<jsp:include page="/WEB-INF/jsp/header.jsp"/>

<h1>
  <%-- со вкладками тегов заголовок — просто текст: выбранный тег и так виден отмеченной вкладкой --%>
  <c:if test="${tag == null || not empty tagTabs}">
    ${section.name} «<c:out value="${group.title}"/>»
  </c:if>

  <c:if test="${tag != null && empty tagTabs}">
    ${section.name}&nbsp;<a href="${group.url}">«<c:out value="${group.title}"/>»</a>
      (тег <a href="${tag.url.get()}">${tagTitle}</a>)
  </c:if>

  <c:if test="${year != null}">
    — Архив ${year}, ${l:getMonthName(month)}
  </c:if>
</h1>

<nav>
  <%-- адреса с тегом собираются через c:param: spring:param оставляет в имени тега «+» как есть («c++»), и по адресу
       тег не находится --%>
  <c:url value="${group.url}" var="newUrl">
    <c:if test="${tag!=null}">
      <c:param name="tag" value="${tag.name}"/>
    </c:if>
  </c:url>

  <c:url value="${group.url}" var="activeUrl">
    <c:param name="lastmod" value="true"/>
    <c:if test="${tag!=null}">
      <c:param name="tag" value="${tag.name}"/>
    </c:if>
  </c:url>

  <c:url value="add.jsp" var="addUrl">
    <c:param name="group" value="${group.id}"/>
    <c:if test="${tag!=null}">
      <c:param name="tags" value="${tag.name}"/>
    </c:if>
  </c:url>

  <c:if test="${year!=null}">
    <a class="btn btn-default" href="${newUrl}">Новые</a>
    <a class="btn btn-default" href="${activeUrl}">Активные</a>
    <a href="${group.url}archive" class="btn btn-selected">Архив</a>
  </c:if>
  <c:if test="${year==null}">
    <c:if test="${!lastmod}">
      <a class="btn btn-selected" href="${newUrl}">Новые</a>
      <a class="btn btn-default" href="${activeUrl}">Активные</a>
    </c:if>
    <c:if test="${lastmod}">
      <a class="btn btn-default" href="${newUrl}">Новые</a>
      <a class="btn btn-selected" href="${activeUrl}">Активные</a>
    </c:if>
    <a href="${group.url}archive" class="btn btn-default">Архив</a>
  </c:if>

  <c:if test="${template.moderatorSession}">
    <a href="groupmod.jsp?group=${group.id}" class="btn btn-default">Настройки</a>
  </c:if>
  <c:if test="${addable}">
    <a href="${addUrl}" class="btn btn-primary">Добавить</a>
  </c:if>
  <c:if test="${not addable}">
    <a class="btn btn-primary disabled" title="${fn:escapeXml(addableReason)}"><i class="icon-lock"></i> Добавить</a>
  </c:if>

  <div class="nav-buttons">
    <form>
    <select name=group onchange="goto(this);" title="Быстрый переход" class="btn btn-default">
      <c:forEach items="${groupList}" var="item">
        <c:if test="${item.id == group.id}">
          <c:if test="${lastmod}">
            <option value="${item.url}?lastmod=true" selected><c:out value="${item.title}"/></option>
          </c:if>
          <c:if test="${not lastmod}">
            <option value="${item.url}" selected><c:out value="${item.title}"/></option>
          </c:if>
        </c:if>
        <c:if test="${item.id != group.id}">
          <c:if test="${lastmod}">
            <option value="${item.url}?lastmod=true"><c:out value="${item.title}"/></option>
          </c:if>
          <c:if test="${not lastmod}">
            <option value="${item.url}"><c:out value="${item.title}"/></option>
          </c:if>
        </c:if>
      </c:forEach>
    </select>
    </form>
  </div>
</nav>

<c:if test="${year == null && offset==0}">
  <%-- со вкладками тегов строка «Активные теги» в описании не нужна --%>
  <c:choose>
    <c:when test="${empty tagTabs}">
      <lor:groupinfo group="${groupInfo}" activeTags="${activeTags}"/>
    </c:when>
    <c:otherwise>
      <%-- пустой список обязателен: без атрибута тег возьмёт activeTags из модели — одноимённый атрибут запроса --%>
      <lor:groupinfo group="${groupInfo}" activeTags="${[]}"/>
    </c:otherwise>
  </c:choose>
</c:if>

<%-- фильтр списка тем по тегу: на всех страницах списка, каждая кнопка ведёт на первую страницу, сохраняя вид
     («Активные») и фильтр игнорируемых; кнопки прокрутки по краям добавляет tag-filter.js --%>
<c:if test="${not empty tagTabs}">
  <nav class="tag-filter" aria-label="Фильтр по тегам">
    <ul class="tag-filter__nav">
      <c:forEach items="${tagTabs}" var="tab">
        <li class="tag-filter__item">
          <a class="btn btn-small<c:if test="${tab.current}"> btn-selected</c:if><c:if test="${not tab.current}"> btn-default</c:if>"
             href="${fn:escapeXml(tab.url)}"<c:if test="${tab.current}"> aria-current="page"</c:if>><c:out value="${tab.label}"/></a>
        </li>
      </c:forEach>
    </ul>
  </nav>
</c:if>

<div class=tracker>
    <c:forEach var="msg" items="${topicsList}">
      <c:if test="${lastmod}">
        <c:set var="topicUrl" value="${msg.lastPageUrl}"/>
      </c:if>

      <c:if test="${!lastmod}">
        <c:set var="topicUrl" value="${msg.firstPageUrl}"/>
      </c:if>

      <a href="${topicUrl}" class="group-item">
        <div class="tracker-count">
          <p>
          <c:choose>
            <c:when test="${msg.commentCount==0}">
              -
            </c:when>
            <c:otherwise>
              <i class="icon-comment"></i> ${msg.commentCount}
            </c:otherwise>
          </c:choose>
          </p>
        </div>

        <div class="tracker-title">
          <p>
            <c:if test="${msg.deleted}">
              <img src="/img/del.png" alt="[X]" width="15" height="15">
            </c:if>
            <c:if test="${msg.sticky and not msg.deleted}">
              <i class="icon-pin icon-pin-color" title="Прикрепленная тема"></i>
            </c:if>
            <c:if test="${msg.commentsClosed and not msg.deleted}">
              <i class="icon-lock"></i>
            </c:if>
            <c:if test="${msg.resolved}">
              <i class="icon-check" title="решено"></i>
            </c:if>

            <c:out value="${msg.title}"/>
            <span class="group-author"> (<lor:user user="${msg.topicAuthor}"/>)</span>
          </p>
        </div>

        <div class="tracker-tags">
          <p>
          <c:forEach var="tag" items="${msg.tags}">
            <span class="tag">${tag}</span>
          </c:forEach>
          </p>
        </div>

        <div class="tracker-last">
          <p>
          <c:choose><c:when test="${msg.commitLast}">подтверждён</c:when><c:otherwise><lor:user user="${msg.author}"/></c:otherwise></c:choose>, <lor:dateinterval date="${msg.postdate}" compact="true"/>
          </p>
        </div>
      </a>
    </c:forEach>
</div>

<c:if test="${not showDeleted}">
  <div class="nav">
    <div style="float: left">
      <c:if test="${prevPage>=0}">
        <c:url value="${url}" var="prevUrl">
          <c:if test="${lastmod}">
            <c:param name="lastmod" value="true"/>
          </c:if>
          <c:if test="${showIgnored}">
            <c:param name="showignored" value="true"/>
          </c:if>
          <c:if test="${prevPage > 0}">
            <c:param name="offset" value="${prevPage}"/>
          </c:if>
          <c:if test="${tag!=null}">
            <c:param name="tag" value="${tag.name}"/>
          </c:if>
        </c:url>

        <a rel="prev" href="${prevUrl}">← предыдущие</a>
      </c:if>
    </div>
    <div style="float: right">
      <c:if test="${hasNext}">
        <c:url value="${url}" var="nextUrl">
          <c:if test="${lastmod}">
            <c:param name="lastmod" value="true"/>
          </c:if>
          <c:if test="${showIgnored}">
            <c:param name="showignored" value="true"/>
          </c:if>
          <c:if test="${tag!=null}">
            <c:param name="tag" value="${tag.name}"/>
          </c:if>

          <c:param name="offset" value="${nextPage}"/>
        </c:url>

        <a rel="next" href="${nextUrl}">следующие →</a>
      </c:if>
      <c:if test="${not hasNext}">
        <a href="${group.url}archive">архив</a>
      </c:if>
    </div>
  </div>
</c:if>

<hr>

<form action="${url}" method="GET" style="font-weight: normal; display: inline;">
  <c:if test="${lastmod}">
    <input type="hidden" name="lastmod" value="true">
  </c:if>
  <label>фильтр:
    <select name="showignored" onchange="submit();">
      <option value="true" <c:if test="${showIgnored}">selected</c:if> >все темы</option>
      <option value="false" <c:if test="${not showIgnored}">selected</c:if> >без игнорируемых</option>
    </select> [<a style="text-decoration: underline" href="<c:url value="/user-filter"/>">настроить</a>]
  </label>
</form>

<hr>

<c:if test="${showDeletedButton && !showDeleted}">
  <form action="${url}" method=POST>
    <input type=hidden name=showDeleted value=true>
    <input type=submit class="btn btn-default" value="Показать удаленные сообщения">
  </form>
  <hr>
</c:if>
<c:if test="${showDeleted and showDeletedButton and hasNext}">
  <hr>
  <form action="${url}" method=POST>
    <input type=hidden name=showDeleted value=true>
    <input type=hidden name=offset value="${nextPage}">
    <input type=submit class="btn btn-default" value="Показать еще удаленные">
  </form>
  <hr>
</c:if>

<c:if test="${template.sessionAuthorized && currentUser.frozen}">
  <div class="infoblock">
    ⚠️${' '} Для вашей учетной записи установлен режим только для чтения до <lor:date date="${currentUser.frozenUntil}"/>.
  </div>
</c:if>

<p>
  <i class="icon-rss"></i>
  <a href="section-rss.jsp?section=${group.sectionId}&amp;group=${group.id}">
    RSS-подписка на новые темы
  </a>
</p>

<jsp:include page="/WEB-INF/jsp/footer.jsp"/>
