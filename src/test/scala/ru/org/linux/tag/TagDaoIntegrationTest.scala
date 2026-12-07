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

package ru.org.linux.tag

import munit.FunSuite
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.{ContextConfiguration, ContextHierarchy}

import ru.org.linux.scalikejdbc.SpringDB
import ru.org.linux.test.TransactionalTestSupport

@ContextHierarchy(
  Array(
    new ContextConfiguration(value = Array("classpath:database.xml")),
    new ContextConfiguration(classes = Array(classOf[TagIntegrationTestConfiguration]))))
class TagDaoIntegrationTest extends FunSuite with TransactionalTestSupport:

  @Autowired
  var tagDao: TagDao = scala.compiletime.uninitialized

  @Autowired
  var springDB: SpringDB = scala.compiletime.uninitialized

  test("tagNotFound"):
    val fetch = tagDao.getTagId("fdsfsdfdsfsdfs", false)
    assert(fetch.isEmpty)

  test("createAndGetTest"):
    val id = springDB.localTx {
      tagDao.createTag("test-tag")
    }
    val fetchId = tagDao.getTagId("test-tag", false)
    assertEquals(fetchId, Some(id))

  /** Приставка, которой нет в словаре demo.db: на фиксированную («ze») уже могут начинаться теги слепка. */
  private def UniquePrefix: String = s"z${System.nanoTime()}"

  test("prefixSearchExactTest"):
    val prefix = UniquePrefix

    springDB.localTx {
      tagDao.createTag(s"${prefix}st")
    }
    springDB.localTx {
      tagDao.createTag(s"${prefix}sd")
    }

    assertEquals(tagDao.getTagsByPrefix(s"${prefix}st", 0).size, 1)

  test("prefixTopSearchExactTest"):
    val prefix = UniquePrefix

    springDB.localTx {
      tagDao.createTag(s"${prefix}st")
    }
    springDB.localTx {
      tagDao.createTag(s"${prefix}sd")
    }

    assertEquals(tagDao.getTopTagsByPrefix(s"${prefix}st", 0, 20).size, 1)

  test("prefixSearchSimpleTest"):
    val prefix = UniquePrefix

    val zest = springDB.localTx {
      tagDao.createTag(s"${prefix}st")
    }
    val zesd = springDB.localTx {
      tagDao.createTag(s"${prefix}sd")
    }

    val tags = tagDao.getTagsByPrefix(prefix, 0)
    assertEquals(tags.size, 2)
    assertEquals(tags(0).id, zesd)
    assertEquals(tags(1).id, zest)

  test("prefixSearchEscapeTest"):
    val prefix = UniquePrefix

    springDB.localTx {
      tagDao.createTag(s"${prefix}xtest")
    }

    assertEquals(tagDao.getTagsByPrefix(s"${prefix}_", 0).size, 0)
    assertEquals(tagDao.getTagsByPrefix(s"${prefix}%", 0).size, 0)
end TagDaoIntegrationTest
