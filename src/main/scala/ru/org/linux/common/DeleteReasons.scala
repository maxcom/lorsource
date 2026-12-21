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
package ru.org.linux.common

object DeleteReasons:
  val DeleteReasons: Seq[String] =
    Seq(
      "3.1 Дубль",
      "3.2 Неверная кодировка",
      "3.3 Некорректное форматирование",
      "3.4 Пустое сообщение",
      "4.1 Офтопик",
      "4.2 Вызывающе неверная информация",
      "4.3 Провокация flame",
      "4.4 Обсуждение действий модераторов",
      "4.5 Тестовые сообщения",
      "4.6 Спам",
      "4.7 Флуд",
      "4.8 Дискуссия не на русском языке",
      "4.9 Офтопик-лист, п. ",
      "4.10 Нейрослоп и использование ИИ ботов",
      "5.1 Нецензурные выражения",
      "5.2 Оскорбление участников дискуссии",
      "5.3 Национальные/политические/религиозные споры",
      "5.4 Личная переписка",
      "5.5 Преднамеренное нарушение правил русского языка",
      "6 Нарушение copyright",
      "6.2 Warez",
      "7.1 Ответ на некорректное сообщение",
      "7.2 Чрезмерно исправленное сообщение"
    )

  def replyBonusAndReason(dropScore: Boolean, depth: Int): (Int, String) =
    if dropScore then
      depth match
        case 0 =>
          (-2, "7.1 Ответ на некорректное сообщение (авто, уровень 0)")
        case 1 =>
          (-1, "7.1 Ответ на некорректное сообщение (авто, уровень 1)")
        case _ =>
          (0, "7.1 Ответ на некорректное сообщение (авто, уровень >1)")
    else
      (0, "7.1 Ответ на некорректное сообщение (авто)")
end DeleteReasons
