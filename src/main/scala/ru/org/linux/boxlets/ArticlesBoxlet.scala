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
package ru.org.linux.boxlets

import scala.jdk.CollectionConverters.*

import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.servlet.ModelAndView

import ru.org.linux.auth.AuthUtil
import ru.org.linux.section.{Section, SectionService}
import ru.org.linux.topic.BoxletTopicDao

@Controller
class ArticlesBoxlet(topTenDao: BoxletTopicDao, sectionService: SectionService) extends AbstractBoxlet:
  @RequestMapping(path = Array("/articles.boxlet"))
  override protected def getData(request: HttpServletRequest): ModelAndView =
    AuthUtil.MaybeAuthorized { session =>
      val list = topTenDao.articles(session.profile.messages)

      new ModelAndView(
        "boxlets/topiclist",
        Map(
          "messages" -> list.asJava,
          "name" -> "Статьи",
          "link" -> sectionService.getSection(Section.Articles).getSectionLink,
          "title" -> "Новые статьи").asJava
      )
    }
