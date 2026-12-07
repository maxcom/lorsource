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

package ru.org.linux.auth

import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import munit.FunSuite

/** Пароль, который sql/make-demo-db.sql устанавливает пользователям demo.db (кроме anonymous), должен приниматься
  * кодировщиком приложения.
  */
class DemoPasswordTest extends FunSuite:
  private val SqlFile = Path.of("sql/make-demo-db.sql")

  test("demo.db password hash matches 'passwd'"):
    val hash = Files
      .readAllLines(SqlFile)
      .asScala
      .collectFirst {
        case line if line.startsWith("\\set passwd_hash '") =>
          line.split('\'')(1)
      }
      .getOrElse(fail("make-demo-db.sql does not define passwd_hash"))

    val encoder = new PasswordEncoderImpl

    assert(encoder.matches("passwd", hash), s"unexpected hash: $hash")
    assert(!encoder.matches("wrong", hash))
