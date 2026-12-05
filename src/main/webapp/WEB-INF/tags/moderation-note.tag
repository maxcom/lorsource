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
<%@ tag pageEncoding="UTF-8" trimDirectiveWhitespaces="true" %>
<%--
  Предупреждение автору, открывшему своё сообщение, удалённое модератором: страница удалённого комментария
  (view-deleted.jsp) и страница удалённого топика постмодерируемого раздела (view-topic.jsp).
  Показывать ли предупреждение, решают контроллеры (showModerationNote).
--%>
<div class="infoblock">
  <p>
  ⚠️${' '} Ваше сообщение было удалено модератором. Пожалуйста, прочитайте еще раз
  <a href="/help/rules.md">правила</a> сайта.
  </p>

  <p>
    Обсуждение действий модераторов запрещено на всем сайте, за исключением специальной группы
    форума «<a href="/forum/linux-org-ru/">Linux-org-ru</a>».
  </p>

  <p>
    Повторная отправка удаленного сообщения, а также другие нарушения правил сайта, могут привести
    к блокировке учетной записи или переводу ее в режим только для чтения.
  </p>
</div>
