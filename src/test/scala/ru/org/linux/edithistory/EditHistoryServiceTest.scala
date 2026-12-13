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

import java.sql.Timestamp

import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.mockito.Mockito

import ru.org.linux.comment.Comment
import ru.org.linux.gallery.{Image, ImageDao, ImageService}
import ru.org.linux.markup.{MarkupType, MessageTextService}
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.poll.{Poll, PollDao, PollVariant}
import ru.org.linux.reaction.Reactions
import ru.org.linux.tag.TagRef
import ru.org.linux.topic.{PreparedImage, Topic, TopicTagService}
import ru.org.linux.user.UserService
import ru.org.linux.util.image.ImageInfo

/** Юнит-тесты для routing'а изображений в истории редактирования ([[EditHistoryService]]).
  *
  * Проверяет, что legacy-правки основного изображения (колонка `edit_info.oldimage`) маршрутизируются в
  * `addedMainImage`/`removedMainImage` (а не в обычные `addedImages`/`removedImages`), и что при отсутствии файла
  * попадают в `*MainMissingImage` плейсхолдеры; что правка, менявшая текст, несёт unified diff текста ([[TextDiff]]), а
  * прочие правки — нет; что правка заголовка либо тегов несёт отметки `<del>`/`<ins>` в них ([[InlineDiff]]); и что
  * правка опроса несёт отметки добавленных, удалённых и переименованных вариантов и переключённого мультивыбора
  * ([[PollDiff]])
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

  // stubCommon даёт текущему заголовку значение "test", текущим тегам — пусто
  test("titleEditCarriesMarkedTitle"):
    val t = topic(107)
    stubCommon(t, Seq.empty)

    val dto = EditHistoryRecord(
      id = 8,
      msgid = 107,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtitle = Some("old title"))

    Mockito.when(editHistoryDao.getEditInfo(107, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(edit.title, "test")
    // два слова против одного — удаляется вся фраза, пары не получается
    assertEquals(edit.titleDiff, "<del>old title</del> <ins>test</ins>")
    assertEquals(edit.getTitleHtml, "<del>old title</del> <ins>test</ins>")
    assert(edit.hasInlineDiff)
    // текст и теги правка не меняла
    assertEquals(edit.diff, null)
    assertEquals(edit.tags, null)
    assertEquals(edit.addedTags, null)
    assertEquals(edit.removedTags, null)

  test("titleEditThatChangedOnlySpacesIsNotMarked"):
    val t = topic(108)
    stubCommon(t, Seq.empty)

    // заголовки в БД различаются — правка записана, — но типографированные совпадают
    val dto = EditHistoryRecord(
      id = 9,
      msgid = 108,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtitle = Some(" test "))

    Mockito.when(editHistoryDao.getEditInfo(108, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(edit.titleDiff, null)
    assertEquals(edit.getTitleHtml, "test")
    assert(!edit.hasInlineDiff)

  test("titleWithoutMarksIsEscaped"):
    val t = topic(109).copy(rawTitle = """a <b> & "c"""")
    stubCommon(t, Seq.empty)

    val dto = EditHistoryRecord(
      id = 10,
      msgid = 109,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldmessage = Some("old text"))

    Mockito.when(editHistoryDao.getEditInfo(109, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val original = service.prepareEditInfo(t).last

    assertEquals(original.titleDiff, null)
    // заголовок показывается типографированным: кавычки расставил makeTitle
    assertEquals(original.getTitleHtml, "a &lt;b&gt; &amp; «c»")

  test("tagsEditCarriesAddedAndRemovedTags"):
    val t = topic(110)
    stubCommon(t, Seq.empty)
    Mockito.when(topicTagService.getTagRefs(t)).thenReturn(Seq(TagRef("foo", None), TagRef("kernel", None)))

    val dto = EditHistoryRecord(
      id = 11,
      msgid = 110,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtags = Some(Seq("bar", "foo")))

    Mockito.when(editHistoryDao.getEditInfo(110, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    // удалённый тег стоит там, где стоял до правки; добавленный — в конце
    assertEquals(edit.tags.asScala.map(_.name).toList, List("bar", "foo", "kernel"))
    assertEquals(edit.addedTags.asScala.toSet, Set("kernel"))
    assertEquals(edit.removedTags.asScala.toSet, Set("bar"))
    assertEquals(edit.titleDiff, null)
    assert(edit.hasInlineDiff)

  // порядок тегам задаёт база, и при en_US.utf8 (postgres:16 в CI) он не совпадает с порядком строк в Java: `-20`
  // стоит после `1984`
  test("removedTagStandsWhereItStoodBeforeTheEdit"):
    val t = topic(112)
    stubCommon(t, Seq.empty)
    Mockito
      .when(topicTagService.getTagRefs(t))
      .thenReturn(Seq(TagRef("1984", Some("/tags/1984")), TagRef("32-bit", Some("/tags/32-bit"))))

    val dto = EditHistoryRecord(
      id = 13,
      msgid = 112,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtags = Some(Seq("1984", "-20")))

    Mockito.when(editHistoryDao.getEditInfo(112, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(edit.tags.asScala.map(_.name).toList, List("1984", "-20", "32-bit"))
    // оставшийся тег — ссылка, как был; удалённый — без ссылки
    assertEquals(edit.tags.asScala.map(_.url).toList, List(Some("/tags/1984"), None, Some("/tags/32-bit")))
    assertEquals(edit.addedTags.asScala.toSet, Set("32-bit"))
    assertEquals(edit.removedTags.asScala.toSet, Set("-20"))

  test("addedTagStandsLast"):
    val t = topic(113)
    stubCommon(t, Seq.empty)
    // база ставит bar перед foo
    Mockito
      .when(topicTagService.getTagRefs(t))
      .thenReturn(Seq(TagRef("bar", Some("/tags/bar")), TagRef("foo", Some("/tags/foo"))))

    val dto = EditHistoryRecord(
      id = 14,
      msgid = 113,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtags = Some(Seq("foo")))

    Mockito.when(editHistoryDao.getEditInfo(113, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(edit.tags.asScala.map(_.name).toList, List("foo", "bar"))
    assertEquals(edit.addedTags.asScala.toSet, Set("bar"))
    assertEquals(edit.removedTags.asScala.toSet, Set.empty)

  test("tagsEditThatChangedNothingMarksNothing"):
    val t = topic(111)
    stubCommon(t, Seq.empty)
    Mockito.when(topicTagService.getTagRefs(t)).thenReturn(Seq(TagRef("foo", None)))

    // тег, записанный раньше с прописной буквы, — тот же тег
    val dto = EditHistoryRecord(
      id = 12,
      msgid = 111,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtags = Some(Seq("FOO")))

    Mockito.when(editHistoryDao.getEditInfo(111, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(edit.tags.asScala.map(_.name).toList, List("foo"))
    assertEquals(edit.addedTags.asScala.toSet, Set.empty)
    assertEquals(edit.removedTags.asScala.toSet, Set.empty)
    assert(!edit.hasInlineDiff, "отмечать нечего — легенда не нужна")

  /** Опрос после всех правок — каким он в базе; опросы до каждой правки записаны в oldpoll */
  private def stubPoll(t: Topic, variants: PollVariant*): Unit =
    Mockito.when(pollDao.getPollByTopicId(t.id)).thenReturn(Poll(7, t.id, multiSelect = false, variants.toVector))

  private def variant(id: Int, label: String): PollVariant = PollVariant(id, label)

  private def variantsOf(edit: PreparedEditHistory): List[(Int, String)] =
    edit.poll.getVariants.asScala.map(variant => (variant.id, variant.label)).toList

  test("pollEditCarriesMarks"):
    val t = topic(114)
    stubCommon(t, Seq.empty)

    // после правки: варианта 2 нет, вариант 3 называется иначе, добавлен вариант 4, мультивыбор включён
    Mockito
      .when(pollDao.getPollByTopicId(t.id))
      .thenReturn(
        Poll(7, 114, multiSelect = true, Seq(variant(1, "Вариант А"), variant(3, "KDE Plasma"), variant(4, "GNOME"))))

    val dto = EditHistoryRecord(
      id = 15,
      msgid = 114,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldPoll = Some(
        Poll(7, 114, multiSelect = false, Seq(variant(1, "Вариант А"), variant(2, "Вариант Б"), variant(3, "KDE"))))
    )

    Mockito.when(editHistoryDao.getEditInfo(114, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val history = service.prepareEditInfo(t)

    val edit = history.head

    // варианты стоят как до правки — удалённый на своём месте, — а добавленный идёт после них
    assertEquals(variantsOf(edit), List((1, "Вариант А"), (2, "Вариант Б"), (3, "KDE Plasma"), (4, "GNOME")))
    assert(edit.poll.multiSelect, "запись показывает опрос после правки")

    assertEquals(edit.pollDiff.added.asScala.map(_.toInt).toSet, Set(4))
    assertEquals(edit.pollDiff.removed.asScala.map(_.toInt).toSet, Set(2))

    // у переименованного варианта отмечены изменившиеся слова подписи
    assertEquals(
      edit.pollDiff.renamed.asScala.map((id, label) => id.toInt -> label).toMap,
      Map(3 -> "KDE <ins>Plasma</ins>"))

    assertEquals(edit.pollDiff.oldMultiSelect, java.lang.Boolean.FALSE)
    assert(edit.hasInlineDiff, "легенда поясняет и отметки опроса")

    // исходная версия — опрос, каким он был вначале, без отметок
    val original = history(1)

    assert(original.original)
    assertEquals(variantsOf(original), List((1, "Вариант А"), (2, "Вариант Б"), (3, "KDE")))
    assert(!original.poll.multiSelect)
    assertEquals(original.pollDiff, null)

  test("eachPollEditIsComparedWithThePollBeforeIt"):
    val t = topic(117)
    stubCommon(t, Seq.empty)
    stubPoll(t, variant(1, "Вариант А"), variant(3, "Вариант В"))

    // сначала добавили вариант 3, затем удалили вариант 2; в базе записи идут от свежей к исходной
    val later = EditHistoryRecord(
      id = 17,
      msgid = 117,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldPoll = Some(
        Poll(
          7,
          117,
          multiSelect = false,
          Seq(variant(1, "Вариант А"), variant(2, "Вариант Б"), variant(3, "Вариант В"))))
    )

    val earlier = EditHistoryRecord(
      id = 16,
      msgid = 117,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldPoll = Some(Poll(7, 117, multiSelect = false, Seq(variant(1, "Вариант А"), variant(2, "Вариант Б"))))
    )

    Mockito.when(editHistoryDao.getEditInfo(117, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(later, earlier))

    val history = service.prepareEditInfo(t)

    // поздняя правка удалила вариант 2: он зачёркнут там, где стоял
    assertEquals(variantsOf(history(0)), List((1, "Вариант А"), (2, "Вариант Б"), (3, "Вариант В")))
    assertEquals(history(0).pollDiff.removed.asScala.map(_.toInt).toSet, Set(2))
    assertEquals(history(0).pollDiff.added.asScala.map(_.toInt).toSet, Set.empty)

    // ранняя правка добавила вариант 3: он отмечен после вариантов, которые были до неё
    assertEquals(variantsOf(history(1)), List((1, "Вариант А"), (2, "Вариант Б"), (3, "Вариант В")))
    assertEquals(history(1).pollDiff.added.asScala.map(_.toInt).toSet, Set(3))
    assertEquals(history(1).pollDiff.removed.asScala.map(_.toInt).toSet, Set.empty)

    assertEquals(variantsOf(history(2)), List((1, "Вариант А"), (2, "Вариант Б")))
    assertEquals(history(2).pollDiff, null)

  test("pollEditThatChangedNothingMarksNothing"):
    val t = topic(115)
    stubCommon(t, Seq.empty)
    stubPoll(t, variant(1, "Вариант А"), variant(2, "Вариант Б"))

    // опрос записан, но правка его не изменила
    val dto = EditHistoryRecord(
      id = 18,
      msgid = 115,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldPoll = Some(Poll(7, 115, multiSelect = false, Seq(variant(1, "Вариант А"), variant(2, "Вариант Б"))))
    )

    Mockito.when(editHistoryDao.getEditInfo(115, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(variantsOf(edit), List((1, "Вариант А"), (2, "Вариант Б")))
    assertEquals(edit.pollDiff, null)
    assert(!edit.hasInlineDiff, "отмечать нечего — легенда не нужна")

  test("renamedPollVariantThatChangedOnlySpacesIsNotMarked"):
    val t = topic(116)
    stubCommon(t, Seq.empty)
    stubPoll(t, variant(1, "KDE Plasma"))

    // подписи в базе различаются — правка записана, — но отличаются только пробелом
    val dto = EditHistoryRecord(
      id = 19,
      msgid = 116,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldPoll = Some(Poll(7, 116, multiSelect = false, Seq(variant(1, "KDE  Plasma")))))

    Mockito.when(editHistoryDao.getEditInfo(116, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(variantsOf(edit), List((1, "KDE Plasma")))
    assertEquals(edit.pollDiff, null)
    assert(!edit.hasInlineDiff)

  test("editWithoutPollChangeShowsNoPoll"):
    val t = topic(118)
    stubCommon(t, Seq.empty)

    val dto = EditHistoryRecord(
      id = 20,
      msgid = 118,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.TOPIC,
      oldtitle = Some("old title"))

    Mockito.when(editHistoryDao.getEditInfo(118, EditHistoryObjectTypeEnum.TOPIC)).thenReturn(Seq(dto))

    val edit = service.prepareEditInfo(t).head

    assertEquals(edit.poll, null)
    assertEquals(edit.pollDiff, null)

  test("commentTitleEditCarriesMarkedTitle"):
    val comment = Comment.buildNew(None, 500, 503, 1, "").copy(title = "New title")
    Mockito.when(msgbaseDao.getMessageText(503)).thenReturn(MessageText("text", MarkupType.Markdown))

    // заголовка у комментария не было: правка его добавила
    val dto = EditHistoryRecord(
      id = 13,
      msgid = 503,
      editor = 2,
      objectType = EditHistoryObjectTypeEnum.COMMENT,
      oldtitle = Some(""))

    Mockito.when(editHistoryDao.getEditInfo(503, EditHistoryObjectTypeEnum.COMMENT)).thenReturn(Seq(dto))

    val history = service.prepareEditInfo(comment)

    assertEquals(history.map(_.titleDiff), Seq("<ins>New title</ins>", null))
    assertEquals(history.map(_.getTitleHtml), Seq("<ins>New title</ins>", null))
    assertEquals(history.map(_.tags), Seq(null, null))
end EditHistoryServiceTest
