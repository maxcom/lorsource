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

package ru.org.linux.user

import java.sql.{ResultSet, Timestamp}

import scala.beans.{BeanProperty, BooleanBeanProperty}

import org.jspecify.annotations.Nullable

case class User(
    @BeanProperty
    nick: String,
    @BeanProperty
    id: Int,
    @BooleanBeanProperty
    canmod: Boolean,
    @BooleanBeanProperty
    candel: Boolean,
    @BooleanBeanProperty
    anonymous: Boolean,
    @BooleanBeanProperty
    corrector: Boolean,
    @BooleanBeanProperty
    blocked: Boolean,
    @BeanProperty
    password: String,
    score: Int,
    maxScore: Int,
    @Nullable @BeanProperty
    photo: String,
    @Nullable @BeanProperty
    email: String,
    @Nullable @BeanProperty
    fullName: String,
    @BeanProperty
    unreadEvents: Int,
    @Nullable @BeanProperty
    frozenUntil: Timestamp,
    @BooleanBeanProperty
    activated: Boolean):
  import User.*

  def isFrozen: Boolean =
    if frozenUntil == null then
      false
    else
      frozenUntil.after(new Timestamp(System.currentTimeMillis()))

  def isModerator: Boolean = canmod

  def isAdministrator: Boolean = candel

  def canCorrect: Boolean = corrector && !isFrozen

  def getScore: Int =
    if anonymous then
      0
    else
      score

  def getMaxScore: Int =
    if anonymous then
      0
    else
      maxScore

  @deprecated("Use field access or User.getStars(score, maxScore, html) instead", since = "2026")
  def getStars: String = User.getStars(score, maxScore, true)

  def getStatus: String =
    val text: String =
      if score < AnonymousLevelScore then
        "анонимный"
      else if score < 100 && maxScore < 100 then
        "новый пользователь"
      else
        ""

    if maxScore >= 100 && text.isEmpty then
      User.getStars(score, maxScore, true)
    else if maxScore >= 100 then
      s"$text ${User.getStars(score, maxScore, true)}"
    else
      text

  def isAnonymousScore: Boolean = anonymous || blocked || score < AnonymousLevelScore

  def getGreenStars: Int = User.getGreenStars(score)

  def hasEmail: Boolean = email != null

  @Nullable
  def getName: String = fullName

  override def equals(o: Any): Boolean =
    o match
      case user: User =>
        id == user.id
      case _ =>
        false

  override def hashCode: Int = id
end User

object User:
  val AnonymousLevelScore = 50

  def fromResultSet(rs: ResultSet): User =
    val id = rs.getInt("id")
    val nick = rs.getString("nick")
    val canmod = rs.getBoolean("canmod")
    val candel = rs.getBoolean("candel")
    val corrector = rs.getBoolean("corrector")
    val activated = rs.getBoolean("activated")
    val blocked = rs.getBoolean("blocked")
    val score = rs.getInt("score")
    val maxScore = rs.getInt("max_score")
    val fullName = rs.getString("name")
    var pwd = rs.getString("passwd")
    if pwd == null then
      pwd = ""
    val anonymous = pwd.isEmpty
    val password = pwd
    val photo = rs.getString("photo")
    val email = rs.getString("email")
    val unreadEvents = rs.getInt("unread_events")
    val frozenUntil = rs.getTimestamp("frozen_until")

    new User(
      nick = nick,
      id = id,
      canmod = canmod,
      candel = candel,
      anonymous = anonymous,
      corrector = corrector,
      blocked = blocked,
      password = password,
      score = score,
      maxScore = maxScore,
      photo = photo,
      email = email,
      fullName = fullName,
      unreadEvents = unreadEvents,
      frozenUntil = frozenUntil,
      activated = activated
    )
  end fromResultSet

  def getGreenStars(score: Int): Int =
    var s =
      if score < 0 then
        0
      else
        score
    if s >= 600 then
      s = 599
    Math.floor(s / 100.0).toInt

  private def getGreyStars(score: Int, maxScore: Int): Int =
    var ms =
      if maxScore < 0 then
        0
      else
        maxScore
    if ms < score then
      ms = score
    if ms >= 600 then
      ms = 599
    val stars = getGreenStars(score)
    Math.floor(ms / 100.0).toInt - stars

  def getStars(score: Int, maxScore: Int, html: Boolean): String =
    val out = new StringBuilder

    val stars = getGreenStars(score)
    val greyStars = getGreyStars(score, maxScore)

    if html then
      out.append("<span class=\"stars\">")

    out.append("★" * Math.max(0, stars))
    out.append("☆" * Math.max(0, greyStars))

    if html then
      out.append("</span>")

    out.toString
end User
