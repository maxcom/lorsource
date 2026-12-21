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

package ru.org.linux.search

import java.util.Date

import scala.beans.BeanProperty

import ru.org.linux.tag.TagRef
import ru.org.linux.user.User

case class SearchServiceResponse(
    hits: Seq[SearchItem],
    sectionFacet: Option[Seq[FacetItem]],
    groupFacet: Option[Seq[FacetItem]],
    foundTags: Option[Seq[TagRef]],
    totalHits: Long,
    took: Long)

case class SearchItem(
    @BeanProperty
    title: String,
    @BeanProperty
    postdate: Date,
    @BeanProperty
    user: User,
    @BeanProperty
    message: String,
    @BeanProperty
    url: String,
    @BeanProperty
    score: Float,
    @BeanProperty
    comment: Boolean,
    @BeanProperty
    tags: java.util.List[TagRef])

case class FacetItem(
    @BeanProperty
    key: String,
    @BeanProperty
    label: String)
