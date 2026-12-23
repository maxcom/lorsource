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
<%@ tag import="ru.org.linux.gallery.Image" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ tag pageEncoding="UTF-8"%>
<%@ attribute name="title" required="true" type="java.lang.String" %>
<%@ attribute name="classes" required="false" type="java.lang.String" %>
<%@ attribute name="images" required="true" type="java.util.List<ru.org.linux.topic.PreparedImage>" %>
<%@ attribute name="heightLimit" required="false" type="java.lang.String" %>
<%@ attribute name="sizes" required="false" type="java.lang.String" %>

<c:set var="main" value="${images[0]}"/>
<c:set var="heightLimitValue" value="${(empty heightLimit) ? '90vh' : heightLimit}" />
<c:set var="sizesValue" value="${(empty sizes) ? '100vw' : sizes}" />
<div class="slider-parent" style="width: min(var(--image-width), calc(${heightLimitValue} * ${main.mediumInfo.width} / ${main.mediumInfo.height}))">
  <div class="swiffy-slider slider-indicators-round ${classes} slider-item-ratio slider-item-ratio-contain"
       style="--swiffy-slider-item-ratio: ${main.fullInfo.width}/${main.fullInfo.height}">
    <div class="slider-container">
      <c:forEach var="image" items="${images}">
        <%-- без скрипта ссылка открывает оригинал, со скриптом — окно на весь экран (image-lightbox.js); размеры
             оригинала нужны окну, чтобы маленький не растягивался --%>
        <a href="${image.fullName}" class="image-full" data-original-width="${image.fullInfo.width}"
           data-original-height="${image.fullInfo.height}">
          <img
            src="${image.mediumName}"
            alt="<c:out value="${title}"/>"
            srcset="${image.srcset}"
            sizes="${sizesValue}"
            style="max-width: 100%; height: auto; max-height: 100%; top: 50%; transform: translateY(-50%)"
            ${image.loadingCode}
            ${image.mediumInfo.code}>
        </a>
      </c:forEach>
    </div>

    <button type="button" class="slider-nav"></button>
    <button type="button" class="slider-nav slider-nav-next"></button>

    <div class="slider-indicators">
      <c:forEach var="image" items="${images}" varStatus="loop">
        <c:if test="${loop.index == 0}">
          <a href="${image.fullName}" class="active"></a>
        </c:if>
        <c:if test="${loop.index != 0}">
          <a href="${image.fullName}"></a>
        </c:if>
      </c:forEach>
    </div>
  </div>
</div>