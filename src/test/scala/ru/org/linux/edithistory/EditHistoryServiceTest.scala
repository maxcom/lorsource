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

import munit.FunSuite
import org.mockito.Mockito
import ru.org.linux.comment.Comment
import ru.org.linux.gallery.{Image, ImageDao, ImageService}
import ru.org.linux.markup.{MarkupType, MessageTextService}
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.poll.PollDao
import ru.org.linux.reaction.Reactions
import ru.org.linux.tag.TagRef
import ru.org.linux.topic.{PreparedImage, Topic, TopicTagService}
import ru.org.linux.user.UserService
import ru.org.linux.util.image.ImageInfo

import java.sql.Timestamp

/** Юнит-тесты для routing'а изображений в истории редактирования ([[EditHistoryService]]).
  *
  * Проверяет, что legacy-правки основного изображения (колонка `edit_info.oldimage`) маршрутизируются в
  * `addedMainImage`/`removedMainImage` (а не в обычные `addedImages`/`removedImages`), и что при отсутствии файла
  * попадают в `*MainMissingImage` плейсхолдеры; и что правка, менявшая текст, несёт unified diff текста ([[TextDiff]]),
  * а прочие правки — нет.
  */
class EditHistoryServiceTest extends FunSuite:
  private val topicTagService = Mockito.mock(classOf[TopicTagService])
  private val userService = Mockito.mock(classOf[UserService])
  private val textService = Mockito.mock(classOf[MessageTextService])
  private val msgbaseDao = Mockito.mock(classOf[MsgbaseDao])
  private val editHistoryDao = Mockito.mock(classOf[EditHistoryDao])
  private val imageDao = Mockito.mock(classOf[ImageDao])
  private val imageService = Mockito.mock(classOf[ImageService])
  private val pollDao = Mockito.mock(classOf[PollDao])

  private val service =
    EditHistoryService(
      topicTagService,
      userService,
      textService,
      msgbaseDao,
      editHistoryDao,
      imageDao,
      imageService,
      pollDao)

  private def topic(id: Int): Topic =
    Topic(
      id = id,
      postscore = 0,
      sticky = false,
      linktext = null,
      url = null,
      rawTitle = "test",
      authorUserId = 1,
      groupId = 1,
      deleted = false,
      expired = false,
      commitby = 1,
      postdate = new Timestamp(System.currentTimeMillis()),
      commitDate = null,
      groupUrl = "test",
      lastModified = new Timestamp(System.currentTimeMillis()),
      sectionId = 1,
      commentCount = 0,
      commited = true,
      notop = false,
      userAgentId = 0,
      postIP = "",
      resolved = false,
      minor = false,
      draft = false,
      allowAnonymous = false,
      reactions = Reactions.empty,
      expireDate = null,
      openWarnings = 0
    )

  private def preparedImage(image: Image): PreparedImage =
    PreparedImage(
      mediumName = "images/" + image.id + "/1000px.jpg",
      mediumInfo = Mockito.mock(classOf[ImageInfo]),
      fullName = "images/" + image.id + "/original.jpg",
      fullInfo = Mockito.mock(classOf[ImageInfo]),
      image = image,
      lazyLoad = false
    )

  private def stubCommon(t: Topic, currentImages: Seq[Image]): Unit =
    Mockito.when(msgbaseDao.getMessageText(t.id)).thenReturn(MessageText("text", MarkupType.Markdown))
    Mockito.when(topicTagService.getTagRefs(t)).thenReturn(Seq.empty[TagRef])
    Mockito.when(imageService.allImagesForTopic(t)).thenReturn(currentImages)
    currentImages.foreach { img =>
      Mockito.when(imageService.prepareImage(img)).thenReturn(Some(preparedImage(img)))
      Mockito.when(imageService.prepareImage(img, false)).thenReturn(Some(preparedImage(img)))
    }

  test("legacyMainImageAddedRoutesToAddedMainImage"):
    val t = topic(100)
    val img = Image(id = 7, topicId = 100, original = "images/7/original.jpg", deleted = false, purged = false)
    stubCommon(t, Seq(img))

    val dto = EditHistoryRecord(
      id = 1,
      msgid = 100,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      legacyMainImage = Some(0))

    Mockito.when(editHistoryDao.getEditInfo(100, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val result = service.prepareEditInfo(t)

    assertEquals(result.size, 2)
    val edit = result.head
    // legacy main-image edit must populate addedMainImage, not regular addedImages
    assert(edit.addedMainImage != null, "addedMainImage must be populated for legacy main-image add")
    assert(!edit.addedMainImage.isEmpty, "addedMainImage must be non-empty")
    assertEquals(edit.addedImages, null, "addedImages must be null for legacy main-image add")
    // missing variant empty (not null) because file (mock) present
    assert(edit.addedMainMissingImage.isEmpty, "addedMainMissingImage must be empty when file present")

  test("legacyMainImageRemovedRoutesToRemovedMainImage"):
    val t = topic(101)
    // current images do not contain xId=9
    stubCommon(t, Seq.empty)
    val removedImg = Image(id = 9, topicId = 101, original = "images/9/original.jpg", deleted = false, purged = false)
    Mockito.when(imageDao.getImage(9)).thenReturn(removedImg)
    Mockito.when(imageService.prepareImage(removedImg)).thenReturn(Some(preparedImage(removedImg)))
    Mockito.when(imageService.prepareImage(removedImg, false)).thenReturn(Some(preparedImage(removedImg)))

    val dto = EditHistoryRecord(
      id = 1,
      msgid = 101,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      legacyMainImage = Some(9))

    Mockito.when(editHistoryDao.getEditInfo(101, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val result = service.prepareEditInfo(t)

    assertEquals(result.size, 2)
    val edit = result.head
    assert(edit.removedMainImage != null, "removedMainImage must be populated for legacy main-image remove")
    assert(!edit.removedMainImage.isEmpty, "removedMainImage must be non-empty")
    assertEquals(edit.removedImages, null, "removedImages must be null for legacy main-image remove")
    assert(edit.removedMainMissingImage.isEmpty, "removedMainMissingImage must be empty when file present")

  test("legacyMainImageRemovedPurgedRoutesToRemovedMainMissingImage"):
    val t = topic(102)
    stubCommon(t, Seq.empty)
    val purgedImg = Image(id = 11, topicId = 102, original = "images/11/original.jpg", deleted = true, purged = true)
    Mockito.when(imageDao.getImage(11)).thenReturn(purgedImg)
    // purged → prepareImage returns None (real guard) — emulate by returning None
    Mockito.when(imageService.prepareImage(purgedImg)).thenReturn(None)
    Mockito.when(imageService.prepareImage(purgedImg, false)).thenReturn(None)

    val dto = EditHistoryRecord(
      id = 1,
      msgid = 102,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      legacyMainImage = Some(11))

    Mockito.when(editHistoryDao.getEditInfo(102, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val result = service.prepareEditInfo(t)

    assertEquals(result.size, 2)
    val edit = result.head
    assert(edit.removedMainImage.isEmpty, "removedMainImage must be empty when purged")
    assert(edit.removedMainMissingImage != null, "removedMainMissingImage must be populated when purged")
    assert(!edit.removedMainMissingImage.isEmpty, "removedMainMissingImage must be non-empty")
    assertEquals(edit.removedMainMissingImage.get(0).id, 11)

  test("oldaddimagesRoutesToRegularBuckets"):
    val t = topic(103)
    val img = Image(id = 20, topicId = 103, original = "images/20/original.jpg", deleted = false, purged = false)
    stubCommon(t, Seq(img))
    val removedImg = Image(id = 21, topicId = 103, original = "images/21/original.jpg", deleted = false, purged = false)
    Mockito.when(imageDao.getImage(21)).thenReturn(removedImg)
    Mockito.when(imageService.prepareImage(removedImg)).thenReturn(Some(preparedImage(removedImg)))
    Mockito.when(imageService.prepareImage(removedImg, false)).thenReturn(Some(preparedImage(removedImg)))

    val dto = EditHistoryRecord(
      id = 1,
      msgid = 103,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldaddimages = Some(Seq(21))
    ) // 21 not in current → removed; current 20 → added

    Mockito.when(editHistoryDao.getEditInfo(103, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val result = service.prepareEditInfo(t)

    assertEquals(result.size, 2)
    val edit = result.head
    assert(edit.addedImages != null, "addedImages must be populated for oldaddimages edit")
    assert(!edit.addedImages.isEmpty)
    assert(edit.removedImages != null, "removedImages must be populated for oldaddimages edit")
    assert(!edit.removedImages.isEmpty)
    assertEquals(edit.addedMainImage, null, "addedMainImage must be null for oldaddimages edit")
    assertEquals(edit.removedMainImage, null, "removedMainImage must be null for oldaddimages edit")

  // stubCommon даёт текущему тексту значение "text"
  test("textEditCarriesDiffWithTextBeforeIt"):
    val t = topic(104)
    stubCommon(t, Seq.empty)

    val dto = EditHistoryRecord(
      id = 5,
      msgid = 104,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldmessage = Some("old text"))

    Mockito.when(editHistoryDao.getEditInfo(104, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val result = service.prepareEditInfo(t)

    assertEquals(result.size, 2)
    assertEquals(result.head.diff, "--- edit-5\n+++ edit-5\n@@ -1,1 +1,1 @@\n-old text\n+text\n")
    // исходная версия — не правка, сравнивать её не с чем
    assert(result(1).original)
    assertEquals(result(1).diff, null)

  test("commentTextEditCarriesDiff"):
    val comment = Comment.buildNew(None, 500, 501, 1, "")
    Mockito.when(msgbaseDao.getMessageText(501)).thenReturn(MessageText("text", MarkupType.Markdown))

    val dto = EditHistoryRecord(
      id = 9,
      msgid = 501,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.COMMENT,
      oldmessage = Some("old text"))

    Mockito.when(editHistoryDao.getEditInfo(501, EditHistoryObjectTypeEnum.COMMENT)).thenReturn(Seq(dto))

    val result = service.prepareEditInfo(comment)

    assertEquals(result.map(_.diff), Seq("--- edit-9\n+++ edit-9\n@@ -1,1 +1,1 @@\n-old text\n+text\n", null))

  test("editWithoutTextChangeHasNoDiff"):
    val t = topic(105)
    stubCommon(t, Seq.empty)

    val dto = EditHistoryRecord(
      id = 6,
      msgid = 105,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtitle = Some("old title"))

    Mockito.when(editHistoryDao.getEditInfo(105, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val result = service.prepareEditInfo(t)

    assertEquals(result.head.message, null)
    assertEquals(result.head.diff, null)

  test("editThatChangedOnlyLineEndingsHasNoDiff"):
    val t = topic(106)
    stubCommon(t, Seq.empty)

    // oldmessage хранится — текст записан иначе, — но построчно тексты совпадают
    val dto = EditHistoryRecord(
      id = 7,
      msgid = 106,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldmessage = Some("text\r\n"))

    Mockito.when(editHistoryDao.getEditInfo(106, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    assertEquals(service.prepareEditInfo(t).head.diff, null)
