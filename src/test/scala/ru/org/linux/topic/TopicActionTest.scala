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
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, EITHER EXPRESS OR
 *    IMPLIED.  See the License for the specific language governing
 *    permissions and limitations under the License.
 */
package ru.org.linux.topic

import munit.FunSuite

/** Тексты уведомлений TOPIC ([[TopicAction]]): действия одной правки перечисляются в одном уведомлении. */
class TopicActionTest extends FunSuite:
  private val Moved = TopicAction.Moved(from = "Новости: KDE", to = "Форум: General")

  test("single action"):
    assertEquals(TopicAction.message(TopicAction.Edited), "Топик отредактирован")
    assertEquals(TopicAction.describe(Seq(TopicAction.Published)), Some("Топик опубликован"))
    assertEquals(TopicAction.describe(Seq(Moved)), Some("Топик перенесён из «Новости: KDE» в «Форум: General»"))

  test("commit names the bonus, zero included"):
    assertEquals(TopicAction.describe(Seq(TopicAction.Committed(3))), Some("Топик подтверждён, бонус +3"))
    assertEquals(TopicAction.describe(Seq(TopicAction.Committed(0))), Some("Топик подтверждён, бонус +0"))

  test("two actions of one edit are joined with «и»"):
    assertEquals(
      TopicAction.describe(Seq(TopicAction.Edited, TopicAction.Committed(3))),
      Some("Топик отредактирован и подтверждён, бонус +3"))

  test("three and more actions are enumerated"):
    assertEquals(
      TopicAction.describe(Seq(TopicAction.Edited, Moved, TopicAction.Committed(3))),
      Some("Топик отредактирован, перенесён из «Новости: KDE» в «Форум: General» и подтверждён, бонус +3")
    )

    assertEquals(
      TopicAction.describe(Seq(TopicAction.Edited, TopicAction.Published, Moved)),
      Some("Топик отредактирован, опубликован и перенесён из «Новости: KDE» в «Форум: General»")
    )

  test("no action — no notification"):
    assertEquals(TopicAction.describe(Seq.empty[TopicAction]), None)

  test("place is «Раздел: Группа» as in the move form"):
    assertEquals(TopicAction.place("Новости", "KDE"), "Новости: KDE")
end TopicActionTest
