/*
 * Copyright 1998-2026 Linux.org.ru
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */
package ru.org.linux.rights

import ru.org.linux.auth.AnySession
import ru.org.linux.group.Group
import ru.org.linux.topic.Topic

/** Отметка темы как решённой: ResolveController и пункт меню топика (TopicPrepareService.getTopicMenu). */
object ResolveChecker:
  def check(group: Group, topic: Topic)(using session: AnySession): Permission =
    assert(topic.groupId == group.id)

    Unrestricted
      .restrict(topic.deleted, "нельзя помечать удаленные темы как решенные")
      .restrict(!group.resolvable, "в данной группе нельзя помечать темы как решенные")
      .restrict(FrozenUserChecker.checkChain)
      .restrict(IpBlockChecker.checkChain)
      .restrict(!session.moderator && session.user.id != topic.authorUserId, "только для автора или модератора")
      .seal
