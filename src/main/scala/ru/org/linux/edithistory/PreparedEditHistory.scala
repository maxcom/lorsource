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
package ru.org.linux.edithistory

import ru.org.linux.gallery.Image
import ru.org.linux.poll.Poll
import ru.org.linux.tag.TagRef
import ru.org.linux.topic.PreparedImage
import ru.org.linux.user.User

import java.util
import java.util.Date
import org.jspecify.annotations.Nullable
import scala.beans.{BeanProperty, BooleanBeanProperty}

case class PreparedEditHistory(
    @BooleanBeanProperty
    original: Boolean,
    @BeanProperty
    editor: User,
    @BeanProperty
    message: String,
    @BooleanBeanProperty
    current: Boolean,
    @BeanProperty
    title: String,
    @BeanProperty
    tags: util.List[TagRef],
    @BeanProperty
    url: String,
    @BeanProperty
    linktext: String,
    @Nullable @BeanProperty
    minor: java.lang.Boolean,
    @BeanProperty
    editDate: Date,
    @BeanProperty
    poll: Poll,
    @BeanProperty
    restoreFrom: java.lang.Integer,
    @BeanProperty
    addedImages: util.List[PreparedImage],
    @BeanProperty
    removedImages: util.List[PreparedImage],
    @BeanProperty
    addedMainImage: util.List[PreparedImage],
    @BeanProperty
    removedMainImage: util.List[PreparedImage],
    @BeanProperty
    addedMissingImages: util.List[Image],
    @BeanProperty
    removedMissingImages: util.List[Image],
    @BeanProperty
    addedMainMissingImage: util.List[Image],
    @BeanProperty
    removedMainMissingImage: util.List[Image],
    /** Unified diff текста, которым закончилась правка, с текстом до неё ([[TextDiff]]); null, если текст правка не
      * меняла
      */
    @Nullable @BeanProperty
    diff: String)
