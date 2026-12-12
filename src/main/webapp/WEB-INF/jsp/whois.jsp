<%@ page session="false" %>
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
<%@ page import="java.time.ZonedDateTime" %>
<%@ page import="ru.org.linux.user.UserService$" %>
<%@ page contentType="text/html; charset=utf-8" %>
<%@ taglib tagdir="/WEB-INF/tags" prefix="lor" %>
<%@ taglib prefix="l" uri="http://www.linux.org.ru" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="fn" uri="http://java.sun.com/jsp/jstl/functions" %>
<%@ taglib prefix="spring" uri="http://www.springframework.org/tags" %>
<%--@elvariable id="user" type="ru.org.linux.user.User"--%>
<%--@elvariable id="userpic" type="ru.org.linux.user.Userpic"--%>
<%--@elvariable id="userInfo" type="ru.org.linux.user.UserInfo"--%>
<%--@elvariable id="userStat" type="ru.org.linux.user.UserStats"--%>
<%--@elvariable id="template" type="ru.org.linux.site.Template"--%>
<%--@elvariable id="viewByOwner" type="java.lang.Boolean"--%>
<%--@elvariable id="ignored" type="java.lang.Boolean"--%>
<%--@elvariable id="moderatorOrCurrentUser" type="java.lang.Boolean"--%>
<%--@elvariable id="banInfo" type="ru.org.linux.user.BanInfo"--%>
<%--@elvariable id="remark" type="ru.org.linux.user.Remark"--%>
<%--@elvariable id="hasRemarks" type="java.lang.Boolean"--%>
<%--@elvariable id="userlog" type="java.util.List<ru.org.linux.user.PreparedUserLogItem>"--%>
<%--@elvariable id="otherUsers" type="java.util.List<ru.org.linux.user.User>"--%>
<%--@elvariable id="currentUser" type="ru.org.linux.user.User"--%>
<%--@elvariable id="deletedTopicsPresent" type="java.lang.Boolean"--%>
<%--@elvariable id="deletedCommentsPresent" type="java.lang.Boolean"--%>

<jsp:include page="/WEB-INF/jsp/head.jsp"/>

<title>Информация о пользователе ${user.nick}</title>

<script type="text/javascript">
    $script(['/webjars/d3/d3.min.js'], 'd3');

    $script.ready('d3', function () {
        $script('/webjars/cal-heatmap/cal-heatmap.js', 'heatmap');
    });

    $script.ready(['heatmap', 'jquery', 'plugins'], function () {
        $(function () {
            moment.locale("ru");

            var size = 8;

            if (window.matchMedia("(min-width: 1024px)").matches) {
                size = 10;
            }

            var cal = new CalHeatMap();
            var params = {
                 data: "/people/${user.nick}/profile?year-stats",
                 domain: "month",
                 subDomain: "day",
                 domainDynamicDimension: false,
                 displayLegend: false,
                 legend: [8, 32, 64, 128],
                 cellSize: size,
                 tooltip: true,
                 domainLabelFormat: function (date) {
                     return moment(date).format("MMMM");
                 },
                 subDomainDateFormat: function (date) {
                     return moment(date).format("LL");
                 },
                 subDomainTitleFormat: {
                     empty: "{date}",
                     filled: "{date}<br>сообщений: {count}"
                 },
                 onClick: function (date, count) {
                     if (count > 0) {
                         window.location.href = '/search.jsp?dt=' + date.getTime() + '&user=${user.nick}';
                     }
                 }
            };

            if (window.matchMedia("(min-width: 768px)").matches) {
                params['range'] = 12;
                params['start'] = new Date("<%= ZonedDateTime.now().minusMonths(11).toInstant().toString() %>")
            } else {
                params['range'] = 6;
                params['start'] = new Date("<%= ZonedDateTime.now().minusMonths(5).toInstant().toString() %>")
            }

            cal.init(params);
        });
    });

    function change(dest, source) {
        dest.value = source.options[source.selectedIndex].value;
    }
</script>

<c:if test="${userInfo.url != null}">
    <c:if test="${user.score >= 100 && not user.blocked && user.activated}">
        <link rel="me" href="${fn:escapeXml(userInfo.url)}">
    </c:if>
</c:if>

<jsp:include page="header.jsp"/>

<c:if test="${viewByOwner}">
    <nav>
        <a href="/people/${user.nick}/edit" class="btn btn-default">Редактировать профиль</a>
        <a href="/people/${user.nick}/settings" class="btn btn-default">Настройки</a>

        <form action="logout" method="POST" style="display: inline-block">
            <lor:csrf/>
            <button type="submit" class="btn btn-danger">Выйти</button>
        </form>

        <form action="logout_all_sessions" method="POST" style="display: inline-block">
            <lor:csrf/>
            <button type="submit" class="btn btn-danger">Выйти со всех устройств</button>
        </form>
    </nav>
</c:if>

<c:if test="${not viewByOwner}">
<h1>Информация о пользователе ${user.nick}</h1>
</c:if>

<c:if test="${moderatorOrCurrentUser}">
  <c:if test="${slowMode}">
    <div class="infoblock">
      ⚠️${' '} Для учетной записи был автоматически установлен медленный режим: <c:out value="${slowModeReason}" escapeXml="true"/>.
    </div>
  </c:if>

  <c:if test="${isFrozen}">
    <div class="infoblock">
      ⚠️${' '} Для учетной записи установлен режим только для чтения до <lor:date date="${user.frozenUntil}"/>.
    </div>
  </c:if>
</c:if>

<div id="whois_userpic">
    <l:userpic userpic="${userpic}"/>
    <c:if test="${moderatorOrCurrentUser}">
        <span>
        <c:if test="${user.photo != null}">
            <form name='f_remove_userpic' method='post' action='remove-userpic.jsp'>
                <lor:csrf/>
                <input type='hidden' name='id' value='${user.id}'>
                <button type="submit" class="btn btn-danger btn-small">Удалить</button>
            </form>
        </c:if>
        <c:if test="${viewByOwner && canLoadUserpic}">
            <form method="get" action="addphoto.jsp">
                <button type="submit" class="btn btn-default btn-small">Изменить</button>
            </form>
        </c:if>
        <c:if test="${viewByOwner && not canLoadUserpic}">
            <a class="btn btn-default btn-small disabled" title="${fn:escapeXml(canLoadUserpicReason)}"><i class="icon-lock"></i> Изменить</a>
        </c:if>
        </span>
    </c:if>
</div>
<div>

<div class="vcard">
    <b>Nick:</b> <span class="nickname">
        ${user.nick}
        <c:if test="${isFrozen}"> <span title="заморозка">❄</span></c:if>
        <c:if test="${slowMode}"> <span title="медленный режим">&#x1F40C;</span></c:if>
    </span><br>
    <c:if test="${not empty user.name}">
        <b>Имя:</b> <span class="fn"><c:out value="${user.name}" escapeXml="true"/></span><br>
    </c:if>
    <b>ID:</b> ${user.id}<br>
    <c:if test="${template.sessionAuthorized and !viewByOwner}">
        <br><b>Комментарий:</b> <c:out value="${remark.text}" escapeXml="true"/>
        [<a href="/people/${user.nick}/remark">Изменить</a>]
    </c:if>
    <br>

    <c:if test="${not empty userInfo.url and (template.sessionAuthorized or user.maxScore>=50)}">
        <b>URL:</b>

        <c:choose>
            <c:when test="${user.score < 100 || user.blocked || not user.activated || user.frozen}">
                <a class="url" href="${fn:escapeXml(userInfo.url)}" rel="nofollow">${fn:escapeXml(userInfo.url)}</a>
            </c:when>
            <c:otherwise>
                <a class="url" href="${fn:escapeXml(userInfo.url)}">${fn:escapeXml(userInfo.url)}</a>
            </c:otherwise>
        </c:choose>

        <c:if test="${template.moderatorSession}">
            &nbsp;
            <form method='post' action='usermod.jsp' style="display: inline-block">
                <lor:csrf/>
                <input type='hidden' name='id' value='${user.id}'>
                <input type='hidden' name='action' value='remove_url'>
                <button type='submit' class="btn btn-danger btn-small">Удалить URL</button>
            </form>
        </c:if>

        <br>
    </c:if>

    <c:if test="${not empty userInfo.town}">
        <b>Город:</b> <c:out value="${userInfo.town}" escapeXml="true"/>

        <c:if test="${template.moderatorSession}">
            &nbsp;
            <form method='post' action='usermod.jsp' style="display: inline-block">
                <lor:csrf/>
                <input type='hidden' name='id' value='${user.id}'>
                <input type='hidden' name='action' value='remove_town'>
                <button type='submit' class="btn btn-danger btn-small">Удалить город</button>
            </form>
        </c:if>
        <br>
    </c:if>
    <c:if test="${not empty userInfo.registrationDate}">
        <b>Дата регистрации:</b> <lor:date date="${userInfo.registrationDate}"/><br>
    </c:if>
    <c:if test="${userInfo.lastLogin != null}">
        <b>Последнее посещение:</b>
        <c:choose>
            <c:when test="${not empty lastLoginFuzzy}"><c:out value="${lastLoginFuzzy}"/></c:when>
            <c:otherwise><lor:date date="${userInfo.lastLogin}"/></c:otherwise>
        </c:choose><br>
    </c:if>

    <b>Статус:</b> ${user.status}
    <c:if test="${user.moderator}"> (модератор)</c:if>
    <c:if test="${user.administrator}"> (администратор)</c:if>
    <c:if test="${user.corrector}"> (корректор)</c:if>
    <c:if test="${user.blocked}"> (заблокирован)</c:if>

    <c:if test="${isFrozen && !viewByOwner}">
      <br>
        <b>Заморожен</b> до <lor:date date="${user.frozenUntil}"/>
          <c:if test="${template.sessionAuthorized && !currentUser.frozen}">
            модератором <lor:user link="true" user="${freezer}"/>
            по причине <c:out escapeXml="true" value="${userInfo.freezingReason}"/>
          </c:if>
      <br>
    </c:if>

    <br>
    <c:if test="${banInfo != null}">
        Блокирован <lor:date date="${banInfo.date}"/>
            <c:if test="${bannedBy.id != user.id}">
                модератором <lor:user link="true" user="${bannedBy}"/>
            </c:if>
            по причине: <c:out escapeXml="true" value="${banInfo.reason}"/>
    </c:if>
</div>
<c:if test="${template.moderatorSession}">
    <b>Score:</b> ${user.score}${' '}MaxScore: ${user.maxScore}
</c:if>
<c:if test="${viewByOwner and not template.moderatorSession}">
    <b>Score:</b> ${user.score}
</c:if>
<c:if test="${moderatorOrCurrentUser}">
  <div>
    <c:if test="${template.moderatorSession and user.score<50 and not user.anonymous}">
      <form action="/usermod.jsp" method="POST" style="display: inline">
        <lor:csrf/>
        <input type="hidden" name="id" value="${user.id}">
        <input type='hidden' name='action' value='score50'>
        <button type="submit" class="btn btn-small btn-default">Установить score=50</button>
      </form>
    </c:if>
    <br>

    <c:if test="${not empty user.email}">
      <b>Email:</b> <a
            href="mailto:${fn:escapeXml(user.email)}">${fn:escapeXml(user.email)}</a> (виден только вам и модераторам)

      <form action="/lostpwd.jsp" method="POST" style="display: inline">
        <lor:csrf/>
        <input type="hidden" name="email" value="${fn:escapeXml(user.email)}">
        <button type="submit" class="btn btn-small btn-default">Получить забытый пароль</button>
      </form>
    </c:if>

    <c:if test="${template.moderatorSession and not user.anonymous}">
        <a href="/people/${user.nick}/profile?reset-password" class="btn btn-small btn-danger">Сбросить пароль</a>
    </c:if>

    <c:if test="${template.moderatorSession and not empty otherUsers}">
      <br>Другие пользователи с этим email адресом:
      <c:forEach items="${otherUsers}" var="u">
          <lor:user user="${u}" link="true"/><c:out value=" "/>
      </c:forEach>
    </c:if>

    <br>

    <c:if test="${template.administratorSession and not user.anonymous and not viewByOwner}">
      <form method="post" action="usermod.jsp" style="display: inline-block">
        <lor:csrf/>
        <input type="hidden" name="id" value="${user.id}">
        <input type="hidden" name="action" value="set_email">
        <input type="email" name="email" required placeholder="user@example.org">
        <button type="submit" class="btn btn-small btn-default">Изменить email</button>
      </form>
      <br>
    </c:if>


    <c:if test="${not empty invitedUsers}">
      <b>Приглашенные пользователи: </b>
        <c:forEach items="${invitedUsers}" var="u">
          <lor:user user="${u}" link="true"/><c:out value=" "/>
        </c:forEach>
      <br>
    </c:if>

    <c:if test="${not viewByOwner && template.moderatorSession}">
      <b>Игнорируется:</b> ${userStat.ignoreCount}<br>
    </c:if>
  </div>
</c:if>

<c:if test="${fn:length(favoriteTags)>0}">
    <b>Избранные теги:</b>
    <c:forEach var="tagName" items="${favoriteTags}" varStatus="status">
        <spring:url value="/tag/{tag}" var="tagLink">
            <spring:param name="tag" value="${tagName}"/>
        </spring:url>
        <a class="tag" href="${tagLink}">${tagName}</a><c:if test="${not status.last}">, </c:if>
    </c:forEach>

    <c:if test="${viewByOwner}">
        &emsp;<a href="<c:url value="/user-filter"/>">изменить</a>
    </c:if>
    <br>
</c:if>
<c:if test="${moderatorOrCurrentUser && fn:length(ignoreTags)>0}">
    <b>Игнорированные теги:</b>
    <c:forEach var="tagName" items="${ignoreTags}" varStatus="status">
        <spring:url value="/tag/{tag}" var="tagLink">
            <spring:param name="tag" value="${tagName}"/>
        </spring:url>
        <a class="tag" href="${tagLink}">${tagName}</a><c:if test="${not status.last}">, </c:if>
    </c:forEach>
    <br>
</c:if>

<c:if test="${template.sessionAuthorized and !viewByOwner and not user.moderator}">
    <c:if test="${ignored}">
        <form name='i_unblock' method='post' action='<c:url value="/user-filter/ignore-user"/>'>
            <lor:csrf/>
            <input type='hidden' name='id' value='${user.id}'>
            Вы игнорируете этого пользователя &nbsp;
            <button type='submit' class="btn btn-small btn-default" name='del'>не игнорировать</button>
        </form>
    </c:if>

    <c:if test="${not ignored}">
        <form name='i_block' method='post' action='<c:url value="/user-filter/ignore-user"/>'>
            <lor:csrf/>
            <input type='hidden' name='nick' value='${user.nick}'>
            Вы не игнорируете этого пользователя &nbsp;
            <button type='submit' class="btn btn-small btn-default" name='add'>игнорировать</button>
        </form>
    </c:if>
</c:if>

<!-- ability to freeze a user temporary -->
<c:if test="${freezable}">
    <br />
    <div style="border: 1px dotted; padding: 1em;">
        <span>Заморозить, разморозить, изменить время заморозки.</span>
        <form method='post' action='usermod.jsp'>
            <lor:csrf/>
            <input type='hidden' name='id' value='${user.id}'>

            <!-- reason -->
            <div class="control-group">
                <label class="control-label" for="reason-input">Причина</label>
                <div class="controls">
                    <select name=reason_select
                        onChange="change(reason,reason_select);">

                        <option value=""></option>
                        <option value="3.1 Дубль">3.1 Дубль</option>
                        <option value="3.2 Неверная кодировка">
                            3.2 Неверная кодировка
                        </option>
                        <option value="3.3 Некорректное форматирование">
                            3.3 Некорректное форматирование
                        </option>
                        <option value="3.4 Пустое сообщение">
                            3.4 Пустое сообщение
                        </option>
                        <option value="4.1 Offtopic">
                            4.1 Офтопик
                        </option>
                        <option value="4.2 Вызывающе неверная информация">
                            4.2 Вызывающе неверная информация
                        </option>
                        <option value="4.3 Провокация flame">
                            4.3 Провокация flame
                        </option>
                        <option value="4.4 Обсуждение действий модераторов">
                            4.4 Обсуждение действий модераторов
                        </option>
                        <option value="4.5 Тестовые сообщения">
                            4.5 Тестовые сообщения
                        </option>
                        <option value="4.6 Спам">4.6 Спам</option>
                        <option value="4.7 Флуд">4.7 Флуд</option>
                        <option value="4.8 Дискуссия не на русском языке">
                            4.8 Дискуссия не на русском языке
                        </option>
                        <option value="4.9 Офтопик-лист, п. ">
                            4.9 Офтопик-лист, п. 
                        </option>
                        <option value="5.1 Нецензурные выражения">
                            5.1 Нецензурные выражения
                        </option>
                        <option value="5.2 Оскорбление участников дискуссии">
                            5.2 Оскорбление участников дискуссии
                        </option>
                        <option value="5.3 Национальные/политические/религиозные споры">
                            5.3 Национальные/политические/религиозные споры
                        </option>
                        <option value="5.4 Личная переписка">
                            5.4 Личная переписка
                        </option>
                        <option value="5.5 Преднамеренное нарушение правил русского языка">
                            5.5 Преднамеренное нарушение правил русского языка
                        </option>
                        <option value="6 Нарушение copyright">
                            6 Нарушение copyright
                        </option>
                        <option value="6.2 Warez">
                            6.2 Warez
                        </option>
                        <option value="7.1 Ответ на некорректное сообщение">
                            7.1 Ответ на некорректное сообщение
                        </option>
                        <option value="7.2 Чрезмерно исправленное сообщение">
                            7.2 Чрезмерно исправленное сообщение
                        </option>
                    </select>
                    <input id="reason-input" type="text" name="reason" required
                        placeholder="Остудись" value="" />
                </div>
            </div>

            <!-- until (duration) -->
            <div class="control-group">
                <label class="control-label" for="shift">
                    Период
                </label>

                <div class="controls">
                    <select name="shift">
                        <c:forEach items="${freezeDurations}" var="shift">
                            <option value="${shift}">${shift}</option>
                        </c:forEach>
                    </select>
                </div>
            </div>

            <div class="control-group">
              <div class="controls">
                <button type="submit" name="action" value="freeze">
                     Отправить
                </button>
              </div>
            </div>
        </form>
    </div>
</c:if>

<c:if test="${blockable}">
    <br>

    <div style="border: 1px dotted; padding: 1em;">
        <form method='post' action='usermod.jsp'>
            <lor:csrf/>
            <input type='hidden' name='id' value='${user.id}'>
            <c:if test="${user.blocked}">
                <button type='submit' name='action' value="unblock">разблокировать</button>
            </c:if>
            <c:if test="${not user.blocked}">
                <label>Причина: <input type="text" name="reason" size="40" required></label>
                <button type='submit' name='action' value="block">заблокировать</button><br>

                [<a href="/people/${user.nick}/profile/wipe">перейти к блокировке с удалением сообщений</a>]
            </c:if>
        </form>
    </div>
</c:if>
<p>
    <c:if test="${template.sessionAuthorized or user.maxScore>=50}">
    <div>
            ${userInfoText}
    </div>
    </c:if>

    <c:if test="${template.moderatorSession}">

<p>

<c:if test="${not user.anonymous and not empty userInfoText}">
<form name='f_remove_userinfo' method='post' action='usermod.jsp'>
    <lor:csrf/>
    <input type='hidden' name='id' value='${user.id}'>
    <input type='hidden' name='action' value='remove_userinfo'>
    <button type='submit' class="btn btn-danger">Удалить текст</button>
</form>
</c:if>

<p>

    <c:if test="${user.corrector or user.score > UserService$.MODULE$.CorrectorScore()}">

<form name='f_toggle_corrector' method='post' action='usermod.jsp'>
    <lor:csrf/>
    <input type='hidden' name='id' value='${user.id}'>
    <input type='hidden' name='action' value='toggle_corrector'>
    <c:choose>
        <c:when test="${user.corrector}">
            <button type='submit'>Убрать права корректора</button>
        </c:when>
        <c:otherwise>
            <button type='submit'>Сделать корректором</button>
        </c:otherwise>
    </c:choose>
</form>
</c:if>
</c:if>

<c:if test="${viewByOwner}">
    <h2>Действия</h2>
    <ul>
        <li><a href="<c:url value="/user-filter"/>">Настройка фильтрации сообщений</a></li>
        <c:if test="${hasRemarks}">
            <li>
                <a href="/people/${user.nick}/remarks">Просмотр заметок о пользователях</a>
            </li>
        </c:if>
    </ul>
</c:if>

<h2>Статистика</h2>

<div id="cal-heatmap"></div>

<c:if test="${userStat.incomplete}">
  <div class="infoblock">
  Внимание! Статистику пользователя не удалось полностью загрузить. Попробуйте обновить страницу позже.
  </div>
</c:if>

<c:if test="${userStat.firstTopic != null}">
    <b>Первый созданный топик:</b> <lor:date date="${userStat.firstTopic}"/><br>
    <b>Последний созданный топик:</b> <lor:date date="${userStat.lastTopic}"/><br>
</c:if>
<c:if test="${userStat.firstComment != null}">
    <b>Первый комментарий:</b> <lor:date date="${userStat.firstComment}"/><br>
    <b>Последний комментарий:</b> <lor:date date="${userStat.lastComment}"/><br>
</c:if>
<c:if test="${userStat.commentCount>0}">
    <b>Число комментариев:</b> ${userStat.commentCount}
</c:if>
<p>

<c:if test="${not user.anonymous || template.moderatorSession}">

<c:if test="${not empty userStat.topicsBySection}">

<div class="forum">
    <table class="message-table" style="width: auto">
        <thead>
        <tr>
            <th>Раздел</th>
            <th>Число топиков</th>
        </tr>
        <tbody>
        <c:forEach items="${userStat.topicsBySection}" var="i">
        <tr>
            <td>${i.section.name}</td>
            <td><a href="/people/${user.nick}/?section=${i.section.id}">${i.count}</a></td>
        </tr>
        </c:forEach>
    </table>
</div>
</c:if>

<h2>Сообщения пользователя</h2>
<ul>
    <c:if test="${not empty userStat.topicsBySection || moderatorOrCurrentUser}">
        <li>
            <c:choose>
                <c:when test="${not empty userStat.topicsBySection}">
                    <a href="/people/${user.nick}/">Топики</a>
                </c:when>
                <c:otherwise>
                    Топики
                </c:otherwise>
            </c:choose>
            <c:if test="${moderatorOrCurrentUser && deletedTopicsPresent}">
                (<a href="/people/${user.nick}/deleted-topics">удаленные</a>)
            </c:if>
        </li>
    </c:if>

    <c:if test="${userStat.commentCount>0 || template.moderatorSession}">
        <li>
          <c:choose>
              <c:when test="${userStat.commentCount>0}">
                  <a href="search.jsp?range=COMMENTS&user=${user.nick}&sort=DATE">Комментарии</a>
              </c:when>
              <c:otherwise>
                  Комментарии
              </c:otherwise>
          </c:choose>

            <c:if test="${template.moderatorSession && deletedCommentsPresent}">
            (<a href="/people/${user.nick}/deleted-comments">удаленные</a>)
          </c:if>
        </li>
    </c:if>

    <c:if test="${moderatorOrCurrentUser}">
        <li>
            <a href="show-replies.jsp?nick=${user.nick}">Уведомления</a>
        </li>
        <c:if test="${watchPresent}">
            <li>
                <a href="/people/${user.nick}/tracked">Отслеживаемые топики</a>
            </li>
        </c:if>
    </c:if>
    <c:if test="${favPresent}">
        <li>
            <a href="/people/${user.nick}/favs">Избранные топики</a>
        </li>
    </c:if>
    <c:if test="${draftsCount > 0}">
        <li>
            <a href="/people/${user.nick}/drafts">Черновики</a> (${draftsCount})
        </li>
    </c:if>
    <c:if test="${moderatorOrCurrentUser}">
        <li>
            <a href="/people/${user.nick}/reactions">Реакции</a>
        </li>
    </c:if>
</ul>
</c:if>

<c:if test="${not empty userlog}">
    <h2>Журнал действий</h2>

    <div class=forum>
        <table class="message-table" width="100%">
            <tbody>

            <c:forEach items="${userlog}" var="item">

            <tr>
                <td>
                    <strong>${item.item.action.description}</strong>
                    <c:if test="${not item.self}">
                        &emsp;@<lor:user user="${item.actionUser}"/>
                    </c:if><br>
                    <c:if test="${not empty item.options}">
                        <c:forEach items="${item.options}" var="option">
                            ${option.key}: ${option.value}<br>
                        </c:forEach>
                    </c:if>
                </td>

                <td>
                    <lor:dateinterval date="${item.actionDate}"/>
                </td>
            </tr>
            </c:forEach>
        </table>
    </div>
</c:if>
</div>
<jsp:include page="footer.jsp"/>
