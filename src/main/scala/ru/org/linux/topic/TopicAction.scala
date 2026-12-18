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

/** Действие с топиком, о котором оповещается его автор ([[ru.org.linux.user.UserEventFilterEnum.TOPIC]]). `text` —
  * сказуемое к подлежащему «Топик»: действия одной правки перечисляются в одном уведомлении ([[TopicAction.describe]]).
  */
enum TopicAction(val text: String):
  case Edited extends TopicAction("отредактирован")
  case Published extends TopicAction("опубликован")
  case Moved(from: String, to: String) extends TopicAction(s"перенесён из «$from» в «$to»")
  case Committed(bonus: Int) extends TopicAction(s"подтверждён, бонус +$bonus")

object TopicAction:
  /** Уведомления о действиях, которые совершаются отдельно от правки и не сочетаются с другими */
  val UncommittedMessage = "Подтверждение топика отменено"
  val UndeletedMessage = "Топик восстановлен"

  /** Место топика — «Раздел: Группа», как в форме переноса (mtn.jsp) */
  def place(section: String, group: String): String = s"$section: $group"

  def message(action: TopicAction): String = s"Топик ${action.text}"

  /** Текст одного уведомления о нескольких действиях: «Топик отредактирован и подтверждён, бонус +3».
    *
    * @return
    *   None, если действия не было
    */
  def describe(actions: Seq[TopicAction]): Option[String] =
    actions match
      case Seq() =>
        None
      case Seq(single) =>
        Some(message(single))
      case init :+ last =>
        Some(s"Топик ${init.map(_.text).mkString(", ")} и ${last.text}")
end TopicAction
