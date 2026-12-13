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
import java.util

import scala.jdk.CollectionConverters.*

import cats.data.Chain
import org.springframework.stereotype.Service

import ru.org.linux.comment.Comment
import ru.org.linux.gallery.{Image, ImageDao, ImageService}
import ru.org.linux.markup.{MarkupType, MessageTextService}
import ru.org.linux.msgbase.{MessageText, MsgbaseDao}
import ru.org.linux.poll.{Poll, PollDao, PollNotFoundException, PollVariant}
import ru.org.linux.scalikejdbc.Transaction
import ru.org.linux.tag.{TagRef, TagService}
import ru.org.linux.topic.{PreparedImage, Topic, TopicTagService}
import ru.org.linux.user.{User, UserService}
import ru.org.linux.util.StringUtil

@Service
class EditHistoryService(
    topicTagService: TopicTagService,
    userService: UserService,
    textService: MessageTextService,
    msgbaseDao: MsgbaseDao,
    editHistoryDao: EditHistoryDao,
    imageDao: ImageDao,
    imageService: ImageService,
    pollDao: PollDao):

  /** Разделить изображения на подготовленные (файл есть на диске) и отсутствующие (purged или файл потерян).
    * Отсутствующие остаются как `Image`-ряды, чтобы история рендерила плейсхолдер «Изображение удалено» без обращения к
    * файлу.
    */
  private def preparedOr(images: Seq[Image]): (List[PreparedImage], List[Image]) =
    val present = List.newBuilder[PreparedImage]
    val missing = List.newBuilder[Image]
    images.foreach { img =>
      imageService.prepareImage(img) match
        case Some(p) =>
          present += p
        case None =>
          missing += img
    }
    (present.result(), missing.result())

  /** Unified diff текста правки (текст до неё → после); null, если построчно тексты не различаются */
  private def textDiff(oldMessage: String, message: String, editId: Int): String =
    Option(TextDiff.unified(oldMessage, message, s"edit-$editId")).filter(_.nonEmpty).orNull

  /** Заголовок после правки с `<del>`/`<ins>` на изменившихся словах ([[InlineDiff]]); null, если различий не видно —
    * изменились только пробелы. Заголовки передаются такими, какими их показывает страница
    */
  private def inlineTitleDiff(oldTitle: String, title: String): String =
    InlineDiff.html(Option(oldTitle).getOrElse(""), Option(title).getOrElse("")).orNull

  /** Заголовок комментария — в БД и в истории он хранится в исходном виде (raw) — таким, каким его показывает страница:
    * типографированным; без заголовка — null, а не «Без заглавия»: у комментария заголовка может не быть
    */
  private def commentTitle(title: String): String =
    Option(title).map(_.trim).filter(_.nonEmpty).map(StringUtil.makeTitle).orNull

  /** Теги записи правки и то, что правка в них изменила. Теги — множество, поэтому изменение сводится к добавленным и
    * удалённым. В tags они стоят как до правки — оставшиеся со своими ссылками, удалённые без ссылки, — а добавленные
    * идут после них. Порядок до правки известен из oldtags и в Java не пересчитывается: теги топика сортирует база, и
    * её порядок зависит от collation (при en_US.utf8 `-20` стоит после `1984`), то есть отличается от порядка строк
    */
  private case class TagDiff(tags: Seq[TagRef], added: Set[String], removed: Set[String])

  private def tagDiff(oldTags: Seq[String], tags: util.List[TagRef]): TagDiff =
    val current = tags.asScala.toSeq

    // имена сравниваются без учёта регистра: записанные раньше теги могли быть с прописных букв
    val oldNames = oldTags.map(_.toLowerCase)
    val currentNames = current.map(_.name.toLowerCase)

    val removed = oldTags.filterNot(name => currentNames.contains(name.toLowerCase))
    val added = current.filterNot(tag => oldNames.contains(tag.name.toLowerCase))

    val keptAndRemoved = oldTags.map: name =>
      current.find(_.name.toLowerCase == name.toLowerCase).getOrElse(TagRef(name, None))

    TagDiff(keptAndRemoved ++ added, added.map(_.name).toSet, removed.toSet)
  end tagDiff

  /** Опрос записи правки и то, что правка в нём изменила. Варианты стоят как до правки — оставшиеся с подписями после
    * неё, удалённые как были, — а добавленные идут после них. Порядок до правки известен из oldpoll (варианты читаются
    * из базы по id) и в Java не пересчитывается — как у тегов
    */
  private case class PollChange(poll: Poll, diff: Option[PollDiff])

  private def pollDiff(oldPoll: Poll, poll: Poll): PollChange =
    def afterEdit(old: PollVariant): Option[PollVariant] = poll.variants.find(_.id == old.id)

    val keptAndRemoved = oldPoll.variants.map(old => afterEdit(old).getOrElse(old))
    val added = poll.variants.filterNot(variant => oldPoll.variants.exists(_.id == variant.id))
    val removed = oldPoll.variants.filterNot(old => afterEdit(old).isDefined)

    // подпись изменившегося варианта — с отметками на изменившихся словах; совпадающая либо различающаяся только
    // пробелами отметок не даёт
    val renamed: Map[Integer, String] =
      oldPoll
        .variants
        .flatMap: old =>
          afterEdit(old)
            .toList
            .flatMap: variant =>
              InlineDiff
                .html(Option(old.label).getOrElse(""), Option(variant.label).getOrElse(""))
                .map(label => Integer.valueOf(old.id) -> label)
        .toMap

    val diff = PollDiff(
      added = added.map(variant => Integer.valueOf(variant.id)).toSet.asJava,
      removed = removed.map(variant => Integer.valueOf(variant.id)).toSet.asJava,
      renamed = renamed.asJava,
      oldMultiSelect = Option.when(oldPoll.multiSelect != poll.multiSelect)(Boolean.box(oldPoll.multiSelect)).orNull
    )

    PollChange(poll.copy(variants = keptAndRemoved ++ added), Option(diff).filter(_.hasMarks))
  end pollDiff

  private case class TopicEditHistoryState(
      message: String,
      markup: MarkupType,
      title: String,
      url: String,
      linktext: String,
      tags: util.List[TagRef],
      minor: Boolean,
      lastId: Integer,
      poll: Poll,
      first: Boolean,
      images: Seq[Image]):
    def next(dto: EditHistoryRecord): TopicEditHistoryState =
      val images: Seq[Image] = dto
        .oldaddimages
        .map { ids =>
          ids.map(imageDao.getImage)
        }
        .getOrElse(this.images)

      val (message, lastId) = dto
        .oldmessage
        .map { oldmessage =>
          (oldmessage, Integer.valueOf(dto.id))
        }
        .getOrElse((this.message, this.lastId))

      // oldtitle хранится в БД в исходном виде (raw) — типографируем для отображения
      val title = dto.oldtitle.map(StringUtil.makeTitle).getOrElse(this.title)
      val url = dto.oldurl.getOrElse(this.url)
      val linktext = dto.oldlinktext.getOrElse(this.linktext)
      val tags = dto.oldtags.map(_.map(TagService.tagRef).asJava).getOrElse(this.tags)
      val minor = dto.oldminor.getOrElse(this.minor)
      val poll = dto.oldPoll.getOrElse(this.poll)

      this.copy(
        message = message,
        lastId = lastId,
        title = title,
        url = url,
        linktext = linktext,
        tags = tags,
        minor = minor,
        poll = poll,
        first = false,
        images = images)
    end next

    def build(dto: EditHistoryRecord): PreparedEditHistory =
      val (
        addedImages,
        addedMissing,
        removedImages,
        removedMissing,
        addedMainImage,
        addedMainMissing,
        removedMainImage,
        removedMainMissing) =
        if dto.oldaddimages.isDefined then
          val currentIds = this.images.map(_.id).toSet

          val added: Seq[Image] = this.images.filterNot(img => dto.oldaddimages.get.contains(img.id))
          val removed: Seq[Image] = dto.oldaddimages.get.filterNot(currentIds.contains).map(imageDao.getImage)

          val (addedPresent, addedAbsent) = preparedOr(added)
          val (removedPresent, removedAbsent) = preparedOr(removed)

          (addedPresent.asJava, addedAbsent.asJava, removedPresent.asJava, removedAbsent.asJava, null, null, null, null)

        else if dto.legacyMainImage.contains(0) then
          val (addedPresent, addedAbsent) =
            this.images.headOption match
              case Some(_) =>
                preparedOr(this.images.take(1))
              case None =>
                (Nil, Nil)

          (null, null, null, null, addedPresent.asJava, addedAbsent.asJava, null, null)

        else if dto.legacyMainImage.isDefined && dto.legacyMainImage.get > 0 then
          val xId = dto.legacyMainImage.get
          val (removedPresent, removedAbsent) =
            if this.images.exists(_.id == xId) then
              (Nil, Nil)
            else
              preparedOr(Seq(imageDao.getImage(xId)))

          (null, null, null, null, null, null, removedPresent.asJava, removedAbsent.asJava)

        else
          (null, null, null, null, null, null, null, null)

      val (message, restoreFrom, diff) =
        if dto.oldmessage.isDefined then
          // oldmessage хранится, только если правка меняла текст: this.message — текст после неё
          (
            textService.renderCommentText(MessageText(this.message, this.markup), false),
            this.lastId,
            textDiff(dto.oldmessage.get, this.message, dto.id))
        else
          (null, null, null)

      // заголовок и теги до правки известны, только если правка их меняла
      val markedTitle = dto.oldtitle.map(old => inlineTitleDiff(StringUtil.makeTitle(old), this.title)).orNull
      val tagChange = dto.oldtags.map(oldTags => tagDiff(oldTags, this.tags))

      // опрос до правки известен, только если правка его меняла; опроса после неё может уже не быть
      val pollChange = dto.oldPoll.flatMap(oldPoll => Option(this.poll).map(pollDiff(oldPoll, _)))

      PreparedEditHistory(
        original = false,
        editor = userService.getUserCached(dto.editor),
        message = message,
        current = this.first,
        title =
          if dto.oldtitle.isDefined then
            this.title
          else
            null
        ,
        tags = tagChange.map(_.tags.asJava).orNull,
        url =
          if dto.oldurl.isDefined then
            this.url
          else
            null
        ,
        linktext =
          if dto.oldlinktext.isDefined then
            this.linktext
          else
            null
        ,
        minor =
          if dto.oldminor.isDefined then
            this.minor
          else
            null
        ,
        editDate = new Timestamp(dto.editdate.toEpochMilli),
        poll = pollChange.map(_.poll).orNull,
        restoreFrom = restoreFrom,
        addedImages = addedImages,
        removedImages = removedImages,
        addedMainImage = addedMainImage,
        removedMainImage = removedMainImage,
        addedMissingImages = addedMissing,
        removedMissingImages = removedMissing,
        addedMainMissingImage = addedMainMissing,
        removedMainMissingImage = removedMainMissing,
        diff = diff,
        titleDiff = markedTitle,
        addedTags = tagChange.map(_.added.asJava).orNull,
        removedTags = tagChange.map(_.removed.asJava).orNull,
        pollDiff = pollChange.flatMap(_.diff).orNull
      )
    end build

    def buildLast(topic: Topic): PreparedEditHistory =
      val (addedPresent, addedAbsent) = preparedOr(this.images)

      PreparedEditHistory(
        original = true,
        editor = userService.getUserCached(topic.authorUserId),
        message = textService.renderCommentText(MessageText(this.message, this.markup), false),
        current = false,
        title = this.title,
        tags =
          if !tags.isEmpty then
            this.tags
          else
            null
        ,
        url = this.url,
        linktext = this.linktext,
        minor = null,
        editDate = topic.postdate,
        poll = this.poll,
        restoreFrom = this.lastId,
        addedImages = addedPresent.asJava,
        removedImages = null,
        addedMainImage = null,
        removedMainImage = null,
        addedMissingImages = addedAbsent.asJava,
        removedMissingImages = null,
        addedMainMissingImage = null,
        removedMainMissingImage = null,
        diff = null,
        titleDiff = null,
        addedTags = null,
        removedTags = null,
        pollDiff = null
      )
    end buildLast
  end TopicEditHistoryState

  private object TopicEditHistoryState:
    def fromTopic(topic: Topic): TopicEditHistoryState =
      val messageText: MessageText = msgbaseDao.getMessageText(topic.id)
      val images: Seq[Image] = imageService.allImagesForTopic(topic)

      TopicEditHistoryState(
        message = messageText.text,
        markup = messageText.markup,
        title = topic.title,
        url = topic.url,
        linktext = topic.linktext,
        tags = topicTagService.getTagRefs(topic).asJava,
        minor = topic.minor,
        lastId = null,
        poll =
          try
            pollDao.getPollByTopicId(topic.id)
          catch
            case _: PollNotFoundException =>
              null
        ,
        first = true,
        images = images
      )
    end fromTopic
  end TopicEditHistoryState

  private case class CommentEditHistoryState(message: String, markup: MarkupType, title: String, first: Boolean):
    def next(dto: EditHistoryRecord): CommentEditHistoryState =
      val message = dto.oldmessage.getOrElse(this.message)
      val title = dto.oldtitle.map(commentTitle).getOrElse(this.title)

      this.copy(first = false, message = message, title = title)

    def build(dto: EditHistoryRecord): PreparedEditHistory =
      val (message, diff) =
        if dto.oldmessage.isDefined then
          // oldmessage хранится, только если правка меняла текст: this.message — текст после неё
          (
            textService.renderCommentText(MessageText(this.message, this.markup), false),
            textDiff(dto.oldmessage.get, this.message, dto.id))
        else
          (null, null)

      PreparedEditHistory(
        original = false,
        editor = userService.getUserCached(dto.editor),
        message = message,
        current = this.first,
        title =
          if dto.oldtitle.isDefined then
            this.title
          else
            null
        ,
        tags = null,
        url = null,
        linktext = null,
        minor = null,
        editDate = new Timestamp(dto.editdate.toEpochMilli),
        poll = null,
        restoreFrom = null,
        addedImages = null,
        removedImages = null,
        addedMainImage = null,
        removedMainImage = null,
        addedMissingImages = null,
        removedMissingImages = null,
        addedMainMissingImage = null,
        removedMainMissingImage = null,
        diff = diff,
        titleDiff = dto.oldtitle.map(old => inlineTitleDiff(commentTitle(old), this.title)).orNull,
        addedTags = null,
        removedTags = null,
        pollDiff = null
      )
    end build

    def buildLast(comment: Comment): PreparedEditHistory =
      PreparedEditHistory(
        original = true,
        editor = userService.getUserCached(comment.userid),
        message = textService.renderCommentText(MessageText(this.message, this.markup), false),
        current = false,
        title = this.title,
        tags = null,
        url = null,
        linktext = null,
        minor = null,
        editDate = comment.postdate,
        poll = null,
        restoreFrom = null,
        addedImages = null,
        removedImages = null,
        addedMainImage = null,
        removedMainImage = null,
        addedMissingImages = null,
        removedMissingImages = null,
        addedMainMissingImage = null,
        removedMainMissingImage = null,
        diff = null,
        titleDiff = null,
        addedTags = null,
        removedTags = null,
        pollDiff = null
      )
  end CommentEditHistoryState

  private object CommentEditHistoryState:
    def fromComment(comment: Comment): CommentEditHistoryState =
      val messageText = msgbaseDao.getMessageText(comment.id)

      CommentEditHistoryState(
        markup = messageText.markup,
        message = messageText.text,
        title = commentTitle(comment.title),
        first = true)

  /** Получить историю изменений топика
    */
  def prepareEditInfo(topic: Topic): Seq[PreparedEditHistory] =
    val editInfoDTOs = editHistoryDao.getEditInfo(topic.id, EditHistoryObjectTypeEnum.TOPIC)

    if editInfoDTOs.nonEmpty then
      val initial = (TopicEditHistoryState.fromTopic(topic), Chain.empty[PreparedEditHistory])

      val (current, editHistories) =
        editInfoDTOs.foldLeft(initial) { case ((current, editHistories), dto) =>
          (current.next(dto), editHistories :+ current.build(dto))
        }

      (editHistories :+ current.buildLast(topic)).toVector
    else
      Vector.empty

  def prepareEditInfo(comment: Comment): Seq[PreparedEditHistory] =
    val editInfoDTOs = editHistoryDao.getEditInfo(comment.id, EditHistoryObjectTypeEnum.COMMENT)

    if editInfoDTOs.nonEmpty then
      val initial = (CommentEditHistoryState.fromComment(comment), Chain.empty[PreparedEditHistory])

      val (current, editHistories) =
        editInfoDTOs.foldLeft(initial) { case ((current, editHistories), dto) =>
          (current.next(dto), editHistories :+ current.build(dto))
        }

      (editHistories :+ current.buildLast(comment)).toVector
    else
      Vector.empty

  def getEditInfo(id: Int, objectTypeEnum: EditHistoryObjectTypeEnum): Seq[EditHistoryRecord] =
    editHistoryDao.getEditInfo(id, objectTypeEnum)

  def editCount(id: Int, objectTypeEnum: EditHistoryObjectTypeEnum): Int =
    // TODO replace with count() SQL query
    editHistoryDao.getEditInfo(id, objectTypeEnum).size

  def insert(editHistoryRecord: EditHistoryRecord)(using Transaction): Unit = editHistoryDao.insert(editHistoryRecord)

  def getEditorUsers(message: Topic, editInfoList: Seq[EditHistoryRecord]): Set[User] =
    val editors = editInfoList.view.map(_.editor).filterNot(_ == message.authorUserId).toSet

    userService.getUsersCached(editors).toSet

  def editInfoSummary(id: Int, objectTypeEnum: EditHistoryObjectTypeEnum): Option[EditInfoSummary] =
    val history = editHistoryDao.getBriefEditInfo(id, objectTypeEnum)

    history.headOption.map(v => EditInfoSummary(history.size, v))

  def getEditHistoryRecord(topic: Topic, recordId: Int): EditHistoryRecord =
    editHistoryDao.getEditRecord(topic.id, recordId, EditHistoryObjectTypeEnum.TOPIC)
end EditHistoryService
