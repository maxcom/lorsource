<%@ page session="false" %>
<%@ page import="ru.org.linux.gallery.Image" %>
<%@ page import="ru.org.linux.user.UserService" %>
<%@ page pageEncoding="utf-8" contentType="text/html; charset=utf-8"%>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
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
<%@ taglib tagdir="/WEB-INF/tags" prefix="lor" %>

<jsp:include page="/WEB-INF/jsp/head.jsp"/>

<title>Загрузка фотографии</title>
<jsp:include page="/WEB-INF/jsp/header.jsp"/>

<h1>Загрузка фотографии</h1>
<nav>
  <a href="/people/${currentUser.nick}/edit" class="btn btn-default">Редактировать профиль</a>
  <a class="btn btn-selected" href="/addphoto.jsp">Добавить фотографию</a>
  <a href="/people/${currentUser.nick}/settings" class="btn btn-default">Настройки</a>
</nav>

<p>
Изображение должно соответствовать <a href="/help/rules.md">правилам</a> сайта.
</p>
<p>
  Технические требования к изображению:
  <ul>
    <li>Ширина x Высота: от <%= UserService.MinImageSize() %>x<%= UserService.MinImageSize() %> до <%= Image.MaxDimension() %>x<%= Image.MaxDimension() %> пикселей</li>
    <li>Изображение крупнее <%= UserService.MaxImageSize() %>x<%= UserService.MaxImageSize() %> пикселей будет уменьшено до этого размера</li>
    <li>Тип: jpeg, gif, png без анимации</li>
    <li>Размер не более <%= Image.MaxFileSize() / 1024 / 1024 %> МБ</li>
    <li>Метаданные изображения (EXIF, включая сведения о съёмке и местоположении) удаляются</li>
  </ul>
</p>

<form action="addphoto.jsp" method="POST" enctype="multipart/form-data">
<lor:csrf/>
<c:if test="${error!=null}">
  <div class="error">
    Ошибка! ${error}
  </div>
</c:if>
  <input type="file" name="file" accept="image/jpeg,image/png,image/gif">
  <div class="form-actions">
    <button class="btn btn-primary" type="submit">Отправить</button>
  </div>
</form>

<jsp:include page="/WEB-INF/jsp/footer.jsp"/>
