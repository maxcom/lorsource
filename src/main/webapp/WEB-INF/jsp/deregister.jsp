<%@ page session="false" %>
<%@ page contentType="text/html; charset=utf-8"%>
<%@ taglib tagdir="/WEB-INF/tags" prefix="lor" %>
<%@ taglib uri="http://java.sun.com/jsp/jstl/core" prefix="c" %>
<%@ taglib prefix="form" uri="http://www.springframework.org/tags/form" %>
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

<title>Блокировка аккаунта</title>

<jsp:include page="header.jsp"/>

<nav>
  <a href="/people/${currentUser.nick}/edit" class="btn btn-default">Профиль</a>
  <a href="/people/${currentUser.nick}/settings" class="btn btn-default">Настройки</a>
  <a href="/deregister.jsp" class="btn btn-selected">Блокировка учетной записи</a>
</nav>

<p>
  После блокировки аккаунта он будет не доступен для входа. Данные профиля будут очищены и страница профиля
  перестанет открываться.
</p>

<form:form modelAttribute="form" method="POST" action="deregister.jsp" id="registerForm">
    <form:errors element="div" cssClass="error"/>

  <div class="control-group">
    <label for="password">Подтвердите действие вводом пароля</label>
    <form:password path="password" size="40" required="required" cssErrorClass="error"/>
    <form:errors path="password" element="span" cssClass="error help-inline" for="password"/>
  </div>

  <div class="control-group">
    <lor:captcha forced="true"/>
  </div>

  <div class="control-group">
    <label>
      <form:checkbox path="acceptBlock" value="true" required="required" cssErrorClass="error"/>
      Заблокировать мой аккаунт
    </label>
    <label>
      <form:checkbox path="acceptOneway" value="true" required="required" cssErrorClass="error"/>
      Согласен с невозможностью восстановления
    </label>
  </div>

  <div class="form-actions">
    <button type=submit class="btn btn-danger">Заблокировать аккаунт</button>
  </div>
</form:form>
<jsp:include page="footer.jsp"/>
