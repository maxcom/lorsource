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
package ru.org.linux.topic

import java.time.{ZonedDateTime, ZoneId}

class TopicListToolsTest extends munit.FunSuite:
  test("partitionOf should return correct partitions for Europe/Moscow") {
    val timezone = ZoneId.of("Europe/Moscow")
    val now = ZonedDateTime.of(2023, 10, 15, 12, 0, 0, 0, timezone).toInstant

    // Today
    val today = ZonedDateTime.of(2023, 10, 15, 8, 0, 0, 0, timezone).toInstant
    assertEquals(TopicListTools.partitionOf(today, timezone, now), "Сегодня")

    // Yesterday
    val yesterday = ZonedDateTime.of(2023, 10, 14, 23, 59, 0, 0, timezone).toInstant
    assertEquals(TopicListTools.partitionOf(yesterday, timezone, now), "Вчера")

    // Within a year
    val lastMonth = ZonedDateTime.of(2023, 9, 15, 12, 0, 0, 0, timezone).toInstant
    assertEquals(TopicListTools.partitionOf(lastMonth, timezone, now), "Сентябрь 2023")

    // More than a year ago
    val yearAgo = ZonedDateTime.of(2022, 9, 15, 12, 0, 0, 0, timezone).toInstant
    assertEquals(TopicListTools.partitionOf(yearAgo, timezone, now), "2022")
  }
end TopicListToolsTest
