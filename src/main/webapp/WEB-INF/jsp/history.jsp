<%@ page session="false" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="fn" uri="http://java.sun.com/jsp/jstl/functions" %>
<%@ taglib prefix="l" uri="http://www.linux.org.ru" %>
<%@ page contentType="text/html; charset=utf-8"%>
<%@ taglib tagdir="/WEB-INF/tags" prefix="lor" %>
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
<%--@elvariable id="message" type="ru.org.linux.topic.Topic"--%>
<%--@elvariable id="editHistories" type="java.util.List<ru.org.linux.edithistory.PreparedEditHistory>"--%>
<%--@elvariable id="hasDiff" type="java.lang.Boolean"--%>
<%--@elvariable id="hasTextDiff" type="java.lang.Boolean"--%>
<%-- Изменения текста в каждой записи: панель с diff и свёрнутый текст версии; изменения заголовка, тегов и опроса
     отмечает сервер прямо в них (doc/history-diff.md) --%>
<%-- head.jsp выводит doctype: до него ничего, кроме директив, быть не должно — иначе страница разбирается
     в quirks mode --%>
<jsp:include page="/WEB-INF/jsp/head.jsp"/>
<meta name="robots" content="noindex">
<title>История изменений</title>
<script type="text/javascript">
  // history-diff.js начинает рисовать, как только загрузится: ему нужен уже загруженный diff2html
  $script('/js/diff2html.min.js?<lor:assetVersion/>', function () {
    $script('/js/history-diff.js?<lor:assetVersion/>');
  });
</script>
<noscript>
  <style>
    /* без JavaScript diff остаётся таким, каким его прислал сервер */
    .history-diff-source[hidden] { display: block; }
  </style>
</noscript>
<jsp:include page="/WEB-INF/jsp/header.jsp"/>
<h1>История изменений</h1>
<c:if test="${hasDiff}">
<%-- Легенда поясняет отметки и в панели с diff, и в заголовке с тегами. Обе рисует сервер, поэтому легенда видна и
     без JavaScript. Переключатель формата показывает history-diff.js: без JavaScript переключать нечего. Он нужен,
     только если на странице есть панели с diff --%>
<div class="history-toolbar">
  <c:if test="${hasTextDiff}">
  <div id="historyButtonBar" class="history-format-group" role="radiogroup" aria-labelledby="history-format-label" hidden>
    <span id="history-format-label">Сравнение</span>
    <label><input type="radio" name="history-format" value="line-by-line" checked>Построчно</label>
    <label><input type="radio" name="history-format" value="side-by-side">В две колонки</label>
  </div>
  </c:if>
  <div class="history-legend">
    <span class="history-swatch history-swatch-del">- удалено</span>
    <span class="history-swatch history-swatch-ins">+ добавлено</span>
  </div>
</div>
</c:if>
<div class="messages">
  <c:forEach items="${editHistories}" var="editHistory">
    <p>
      <c:if test="${editHistory.original}">
        Исходная версия
      </c:if>

      <c:if test="${not editHistory.original}">
        Исправление
      </c:if>

      <lor:user link="true" user="${editHistory.editor}"/>,
      <lor:dateinterval date="${editHistory.editDate}"/>

      <c:if test="${editHistory.restoreFrom!=null && canRestore}">
        [<a href="/edit.jsp?msgid=${message.id}&fromHistory=${editHistory.restoreFrom}">Восстановить текст</a>]
      </c:if>

      <c:if test="${editHistory.current}">
        (текущая версия)
      </c:if>:
    </p>
    <div class="msg">
      <div class="msg-container">
      <%-- Заголовок целиком: изменившиеся слова в нём отмечены. history-header нужен стилям отметок в заголовке
           и в тегах --%>
      <div class="msg_header history-header">
        <h2><c:out value="${editHistory.titleHtml}" escapeXml="false"/></h2>

        <c:if test="${editHistory.tags != null}">
            <l:tags list="${editHistory.tags}" added="${editHistory.addedTags}" removed="${editHistory.removedTags}"/>
        </c:if>
      </div>
      <%-- Панель с изменениями стоит рядом с .msg_body, а не внутри неё: тема задаёт таблицам внутри .msg_body
           рамку, а их ячейкам — поля --%>
      <c:if test="${editHistory.diff != null}">
        <div class="history-diff">
          <pre class="history-diff-source" hidden><c:out value="${editHistory.diff}"/></pre>
        </div>
      </c:if>
      <div class="msg_body">
        <c:if test="${not empty editHistory.addedImages or not empty editHistory.addedMissingImages}">
          <c:if test="${not editHistory.original}">
            Добавлены изображения:
          </c:if>
          <c:forEach var="image" items="${editHistory.addedImages}">
            <lor:image title="additional image" image="${image}" enableSchema="true"/>
          </c:forEach>
          <c:forEach var="image" items="${editHistory.addedMissingImages}">
            <span class="missing-image">Изображение удалено (id=<c:out value="${image.id}"/>)</span>
          </c:forEach>
        </c:if>

        <c:if test="${not empty editHistory.addedMainImage or not empty editHistory.addedMainMissingImage}">
          Основное изображение добавлено:
          <c:forEach var="image" items="${editHistory.addedMainImage}">
            <lor:image title="main image" image="${image}" enableSchema="true"/>
          </c:forEach>
          <c:forEach var="image" items="${editHistory.addedMainMissingImage}">
            <span class="missing-image">Изображение удалено (id=<c:out value="${image.id}"/>)</span>
          </c:forEach>
        </c:if>

        <c:if test="${not empty editHistory.removedImages or not empty editHistory.removedMissingImages}">
          Удалены изображения:
          <c:forEach var="image" items="${editHistory.removedImages}">
            <lor:image title="additional image" image="${image}" enableSchema="true"/>
          </c:forEach>
          <c:forEach var="image" items="${editHistory.removedMissingImages}">
            <span class="missing-image">Изображение удалено (id=<c:out value="${image.id}"/>)</span>
          </c:forEach>
        </c:if>

        <c:if test="${not empty editHistory.removedMainImage or not empty editHistory.removedMainMissingImage}">
          Удалено основное изображение:
          <c:forEach var="image" items="${editHistory.removedMainImage}">
            <lor:image title="main image" image="${image}" enableSchema="true"/>
          </c:forEach>
          <c:forEach var="image" items="${editHistory.removedMainMissingImage}">
            <span class="missing-image">Изображение удалено (id=<c:out value="${image.id}"/>)</span>
          </c:forEach>
        </c:if>

        <%-- Правка с diff: текст после неё виден и в diff, целиком он свёрнут и раскрывается по желанию;
             details работает и без JavaScript. Исходная версия — текст целиком. Прочие правки текст не
             меняли (или записаны иначе, но построчно совпадают: diff у них пуст) --%>
        <c:choose>
          <c:when test="${editHistory.diff != null}">
            <details class="history-fulltext">
              <summary>Текст после правки целиком</summary>
              <div class="msg_text">${editHistory.message}</div>
            </details>
          </c:when>
          <c:when test="${editHistory.original}">
            ${editHistory.message}
          </c:when>
          <c:otherwise>
            <p class="history-note">Текст не менялся.</p>
          </c:otherwise>
        </c:choose>

      <%-- Опрос записи. Правка, менявшая его, отмечена в вариантах: добавленный вариант, удалённый и переименованный —
           отметки ставит сервер в history-poll --%>
      <c:if test="${editHistory.poll != null}">
        <lor:history-poll poll="${editHistory.poll}" diff="${editHistory.pollDiff}"/>
      </c:if>
      </div>
      <div class="msg_footer">
        <c:if test="${(editHistory.linktext != null) || (editHistory.url != null)}">
          <p>&gt;&gt;&gt; <a href="${editHistory.url==null ? '#' : fn:escapeXml(editHistory.url)}"><c:out value="${editHistory.linktext==null ? '(текст ссылки не изменен)' : editHistory.linktext}"/></a>
        </c:if>
        <c:if test="${editHistory.minor != null}">
            <em>Мини-новость: ${editHistory.minor}</em>
        </c:if>
      </div>
      </div>
    </div>
</c:forEach>
</div>

<jsp:include page="/WEB-INF/jsp/footer.jsp"/>
