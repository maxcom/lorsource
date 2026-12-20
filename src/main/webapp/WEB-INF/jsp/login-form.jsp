<%@ page session="false" %>
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<%@ taglib uri="http://java.sun.com/jsp/jstl/core" prefix="c" %>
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
<%--@elvariable id="configuration" type="ru.org.linux.spring.SiteConfig"--%>
<%--@elvariable id="loginForm" type="ru.org.linux.auth.LoginForm"--%>
<%@ taglib prefix="form" uri="http://www.springframework.org/tags/form" %>
<%@ taglib tagdir="/WEB-INF/tags" prefix="lor" %>

<jsp:include page="/WEB-INF/jsp/head.jsp"/>
<title>Login</title>
<jsp:include page="/WEB-INF/jsp/header.jsp"/>

<h1>Вход</h1>

<form:form modelAttribute="loginForm" method="POST" action="${configuration.secureUrlWithoutSlash}/login_process">
  <form:errors element="div" cssClass="error"/>

  <form:hidden path="redirectUrl"/>
  <label>Имя/email:<br><form:input path="nick" size="40" autofocus="autofocus" autocapitalize="off"/></label>
  <label>Пароль:<br><form:password path="passwd" size="40"/></label>
  <lor:remember-me checked="${loginForm.rememberMe}"/>

  <c:if test="${requireCaptcha}">
    <lor:captcha forced="true"/>
  </c:if>

  <div class="form-actions">
    <button type=submit class="btn btn-primary">Вход</button>
  </div>
</form:form>

<div style="font-size: smaller">
(<a href="register.jsp">Регистрация</a> | <a href="lostpwd.jsp">Получить забытый пароль</a>)
</div>

<jsp:include page="/WEB-INF/jsp/footer.jsp"/>