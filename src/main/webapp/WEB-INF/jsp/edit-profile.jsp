<%@ page session="false" %>
<%@ page contentType="text/html; charset=utf-8"%>
<%@ taglib tagdir="/WEB-INF/tags" prefix="lor" %>
<%@ taglib uri="http://java.sun.com/jsp/jstl/core" prefix="c" %>
<%@ taglib prefix="form" uri="http://www.springframework.org/tags/form" %>
<%@ taglib prefix="fn" uri="http://java.sun.com/jsp/jstl/functions" %>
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
<jsp:include page="head.jsp"/>

<title>Редактирование профиля</title>
<script type="text/javascript">
$script(['/js/markup-editor.js?<lor:assetVersion/>', '/js/add-form.js?<lor:assetVersion/>'], 'markup-editor');
$script.ready('markup-editor', function() {
  initPreviewTabs(document.getElementById('editRegForm'), false);
});
$script.ready("plugins", function() {
  $(function() {
    $("#editRegForm").validate({
      rules : {
        password2: {
          equalTo: "#password"
        }
      }
    });
  });
});
</script>

<jsp:include page="header.jsp"/>

<nav>
  <a href="/people/${currentUser.nick}/edit" class="btn btn-selected">Профиль</a>
  <a class="btn btn-default" href="/people/${form.nick}/settings">Настройки</a>

  <c:if test="${canLoadUserpic}">
    <a class="btn btn-default" href="/addphoto.jsp">Фото</a>
  </c:if>
  <c:if test="${not canLoadUserpic}">
    <a class="btn btn-default disabled" title="${fn:escapeXml(canLoadUserpicReason)}"><i class="icon-lock"></i> Фото</a>
  </c:if>

  <c:if test="${canDeregister}">
    <a href="/deregister.jsp" class="btn btn-danger">Блокировка учетной записи</a>
  </c:if>
  <c:if test="${not canDeregister}">
    <a class="btn btn-danger disabled" title="${fn:escapeXml(canDeregisterReason)}"><i class="icon-lock"></i> Блокировка учетной записи</a>
  </c:if>
</nav>

<form:form modelAttribute="form" method="POST" action="/people/${form.nick}/edit" id="editRegForm">
    <form:errors element="label" cssClass="error"/>

    <c:if test="${not canEditInfo}">
    <div class="infoblock">
      Редактирование данных профиля не возможно: ${canEditInfoReason}. Сейчас доступна только смена пароля и email.
    </div>
    </c:if>

    <dl>
        <dt><label for="name">Имя</label></dt>
        <dd>
            <form:input readonly="${not canEditInfo}" path="name" cssErrorClass="error" maxlength="255"/>
            <form:errors path="name" element="label" cssClass="error" for="name"/>
            <span class="help-block">&nbsp;</span>
        </dd>

        <dt><label for="password">Новый пароль</label></dt>
        <dd>
            <form:password path="password" cssErrorClass="error" />
            <form:errors path="password" element="label" cssClass="error" for="password"/>
            <span class="help-block">не заполняйте если не хотите менять пароль</span>
        </dd>

        <dt><label for="password2">Подтвердите новый пароль</label></dt>
        <dd>
            <form:password path="password2" cssErrorClass="error" />
            <form:errors path="password2" element="label" cssClass="error" for="password2"/>
            <span class="help-block">не заполняйте если не хотите менять пароль</span>
        </dd>

        <dt><label for="url">URL</label></dt>
        <dd>
            <form:input readonly="${not canEditInfo}" path="url" cssErrorClass="error" maxlength="255"/>
            <form:errors path="url" element="label" cssClass="error" for="url"/>
            <span class="help-block">не забудьте добавить <i>http://</i></span>
        </dd>

        <dt><label for="email">E-mail</label></dt>
        <dd>
            <form:input path="email" type="email" cssClass="email" cssErrorClass="email error" />
            <form:errors path="email" element="label" cssClass="error" for="email"/>
            <span class="help-block">виден только вам и модераторам</span>
        </dd>

        <dt><label for="town">Город</label></dt>
        <dd>
            <form:input readonly="${not canEditInfo}" path="town" cssErrorClass="error" maxlength="100"/>
            <form:errors path="town" element="label" cssClass="error" for="town"/>
            <span class="help-block">просьба писать русскими буквами без сокращений, например: Москва, Нижний Новгород, Троицк (Московская область)</span>
        </dd>

        <dt><label for="info">Дополнительная информация</label></dt>
        <dd>
            <div class="control-group" data-format-mode="${infoMarkupFormId}">
                <div class="markup-tabs">
                    <ul class="markup-tabs__nav">
                        <li class="markup-tabs__tab active" data-tab="editor">${infoMarkupTitle}</li>
                    </ul>
                    <div class="markup-tabs__content">
                        <div class="markup-tabs__panel active" data-panel="editor">
                            <form:textarea readonly="${not canEditInfo}" path="info"/>
                        </div>
                    </div>
                </div>
                <div class="help-block">
                    <lor:markup-help mode="${infoMarkupFormId}"/>
                </div>
            </div>
            <input type="hidden" name="infoMarkup" value="${infoMarkupFormId}"/>
            <form:errors path="info" element="label" cssClass="error" for="info"/>
        </dd>

        <dt><label for="oldpass">Пароль</label></dt>
        <dd>
            <form:password path="oldpass" cssErrorClass="error" required="required"/>
            <form:errors path="oldpass" element="label" cssClass="error" for="oldpass"/>
            <span class="help-block">&nbsp;</span>
        </dd>
    </dl>
    <button type="submit" class="btn btn-primary">Применить изменения</button>
</form:form>

<jsp:include page="footer.jsp"/>
