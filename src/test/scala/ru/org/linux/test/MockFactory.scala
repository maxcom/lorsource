/*
 * Copyright 1998-2027 Linux.org.ru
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
package ru.org.linux.test

import org.mockito.Mockito

/** Моки как бины Spring в тестовых XML-контекстах: `class="ru.org.linux.test.MockFactory" factory-method="mock"`, класс
  * — именем в `constructor-arg`.
  *
  * Перегрузки `Mockito.mock` для этого не годятся: Spring выбирает фабричный метод по типам аргументов, и строка
  * одинаково хорошо ложится в `mock(Class[T])` и в `mock(T*)` — пустой varargs, через который Mockito с 4.10 выводит
  * тип. При равном весе Spring берет первый по порядку, а `mock(T*)` с непустым varargs бросает исключение
  */
object MockFactory:
  def mock[T](classToMock: Class[T]): T = Mockito.mock(classToMock)
