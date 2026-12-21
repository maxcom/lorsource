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

package ru.org.linux.realtime

import java.io.IOException
import java.nio.channels.ClosedChannelException

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.*
import scala.util.control.NonFatal

import com.typesafe.scalalogging.StrictLogging
import org.apache.pekko.Done
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.typed.*
import org.apache.pekko.actor.typed.scaladsl.AskPattern.Askable
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.util.Timeout
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.{Bean, Configuration}
import org.springframework.security.authentication.RememberMeAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.socket.{CloseStatus, PingMessage, TextMessage, WebSocketSession}
import org.springframework.web.socket.config.annotation.{EnableWebSocket, WebSocketConfigurer, WebSocketHandlerRegistry}
import org.springframework.web.socket.handler.TextWebSocketHandler

import ru.org.linux.auth.UserDetailsImpl
import ru.org.linux.comment.CommentReadService
import ru.org.linux.realtime.RealtimeEventHub.*
import ru.org.linux.spring.SiteConfig
import ru.org.linux.topic.TopicDao
import ru.org.linux.user.IgnoreListDao

object RealtimeEventHub:
  sealed trait SessionProtocol

  sealed trait Protocol

  case class NewComment(msgid: Int, cid: Int) extends Protocol
  case class NewCommentOnly(cid: Int) extends SessionProtocol

  /** Комментарии, добавленные пока клиент не был подписан; доставляются одним агрегированным фреймом */
  case class MissedComments(comments: Seq[Int]) extends SessionProtocol
  case class RefreshEvents(users: Set[Int]) extends SessionProtocol with Protocol
  case class CloseUserSessions(user: Int) extends Protocol
  private[realtime] case object Tick extends SessionProtocol with Protocol

  private[realtime] case class SessionStarted(
      session: WebSocketSession,
      user: Option[Int],
      replyTo: ActorRef[Done.type])
      extends Protocol
  private[realtime] case class SubscribeTopic(
      session: WebSocketSession,
      topic: Int,
      missedComments: Seq[Int],
      replyTo: ActorRef[Done.type])
      extends Protocol
  private[realtime] case class SessionTerminated(session: String) extends Protocol

  private[realtime] case object TerminateSession extends SessionProtocol

  private[realtime] def notifyComment(session: WebSocketSession, comment: Int): Unit =
    session.sendMessage(new TextMessage(s"comment $comment"))

  /** Агрегированный бэклог: id самого старого пропущенного комментария и их количество */
  private[realtime] def notifyComments(session: WebSocketSession, firstComment: Int, count: Int): Unit =
    session.sendMessage(new TextMessage(s"comments $firstComment $count"))

  private[realtime] def notifyEvent(session: WebSocketSession): Unit =
    session.sendMessage(new TextMessage(s"events-refresh"))

  def notifyEvents(realtimeEventHub: ActorRef[RefreshEvents], users: Set[Int]): Unit =
    realtimeEventHub ! RefreshEvents(users)

  def closeUserSessions(realtimeEventHub: ActorRef[Protocol], userId: Int): Unit =
    realtimeEventHub ! CloseUserSessions(userId)

  def behavior(ignoreListDao: IgnoreListDao): Behavior[Protocol] =
    Behaviors.setup { context =>
      val topicSubscriptions: mutable.MultiDict[Int, ActorRef[SessionProtocol]] = mutable.MultiDict[Int, ActorRef[
        SessionProtocol]]()
      val userSubscriptions: mutable.MultiDict[Int, ActorRef[SessionProtocol]] = mutable.MultiDict[Int, ActorRef[
        SessionProtocol]]()
      val sessions = new mutable.HashMap[String, ActorRef[SessionProtocol]]
      var maxDataSize: Int = 0

      Behaviors.withTimers { timers =>
        timers.startTimerWithFixedDelay(Tick, Tick, 5.minutes)

        Behaviors
          .receiveMessagePartial[Protocol] {
            case SessionStarted(session, user, replyTo) if !sessions.contains(session.getId) =>
              val actor: ActorRef[SessionProtocol] = context.spawnAnonymous(
                RealtimeSessionActor.behavior(ignoreListDao, session, user))

              context.watch(actor)

              sessions += (session.getId -> actor)

              user.foreach { user =>
                userSubscriptions += (user -> actor)
              }

              val dataSize = context.children.size

              if dataSize > maxDataSize then
                maxDataSize = dataSize

              replyTo ! Done

              Behaviors.same
            case SubscribeTopic(session, topic, missed, replyTo) if sessions.contains(session.getId) =>
              val actor = sessions(session.getId)

              topicSubscriptions += (topic -> actor)

              if missed.nonEmpty then
                context.log.debug(s"Sending ${missed.size} missed comments")
                actor ! MissedComments(missed)

              replyTo ! Done

              Behaviors.same
            case SessionTerminated(id) =>
              sessions.get(id) foreach { actor =>
                context.log.debug("Session was terminated, stopping actor")

                actor ! TerminateSession
              }

              Behaviors.same
            case NewComment(msgid, cid) =>
              context.log.debug(s"New comment in topic $msgid")

              topicSubscriptions
                .sets
                .getOrElse(msgid, Set.empty)
                .foreach {
                  _ ! NewCommentOnly(cid)
                }

              Behaviors.same
            case msg @ RefreshEvents(users) =>
              users.foreach { user =>
                userSubscriptions
                  .sets
                  .getOrElse(user, Set.empty)
                  .foreach {
                    _ ! msg
                  }
              }

              Behaviors.same
            case CloseUserSessions(user) =>
              context.log.debug(s"Closing websocket sessions of user $user")

              userSubscriptions
                .sets
                .getOrElse(user, Set.empty)
                .foreach {
                  _ ! TerminateSession
                }

              Behaviors.same
            case Tick =>
              context.log.info(s"Realtime hub: maximum number connections was $maxDataSize")
              maxDataSize = 0

              Behaviors.same
          }
          .receiveSignal { case (context, Terminated(deadRef)) =>
            val actorRef: ActorRef[SessionProtocol] = deadRef.unsafeUpcast
            context.log.debug(s"RealtimeSessionActor $actorRef terminated")

            topicSubscriptions
              .sets
              .find(_._2.contains(actorRef))
              .foreach { case (msgid, _) =>
                topicSubscriptions -= (msgid -> actorRef)
              }

            userSubscriptions
              .sets
              .find(_._2.contains(actorRef))
              .foreach { case (user, _) =>
                userSubscriptions -= (user -> actorRef)
              }

            sessions
              .find(_._2 == actorRef)
              .foreach { f =>
                context.log.debug(s"Removed $actorRef")
                sessions.remove(f._1)
              }

            Behaviors.same
          }
      }
    }
end RealtimeEventHub

object RealtimeSessionActor:
  def behavior(
      ignoreListDao: IgnoreListDao,
      session: WebSocketSession,
      userId: Option[Int]): Behavior[SessionProtocol] =
    Behaviors.setup { context =>
      Behaviors.withTimers { timers =>
        timers.startTimerWithFixedDelay(Tick, Tick, initialDelay = 5.seconds, delay = 1.minute)

        def handleExceptions: PartialFunction[Throwable, Behavior[SessionProtocol]] = {
          case ex: (IOException | IllegalStateException) =>
            context.log.debug(s"Terminated by ${ex.toString}")
            Behaviors.stopped
        }

        // максимальный id доставленного комментария; live-события с меньшим id — дубликаты бэклога
        var lastCid = 0

        Behaviors
          .receiveMessage[SessionProtocol] {
            case MissedComments(comments) =>
              try {
                lastCid = math.max(lastCid, comments.maxOption.getOrElse(0))

                val visible = comments.filterNot(cid => userId.exists(ignoreListDao.isIgnored(_, cid)))

                if visible.nonEmpty then
                  notifyComments(session, visible.head, visible.size)

                Behaviors.same
              } catch handleExceptions

            case NewCommentOnly(cid) =>
              try {
                if cid > lastCid then
                  lastCid = cid

                  if userId.isEmpty || !ignoreListDao.isIgnored(userId.get, cid) then
                    notifyComment(session, cid)

                Behaviors.same
              } catch handleExceptions

            case RefreshEvents(_) =>
              try {
                notifyEvent(session)
                Behaviors.same
              } catch handleExceptions
            case Tick =>
              //      log.debug("Sending keepalive")
              try {
                session.sendMessage(new PingMessage())
                Behaviors.same
              } catch handleExceptions
            case TerminateSession =>
              Behaviors.stopped
          }
          .receiveSignal { case (_, PostStop) =>
            try
              session.close()
            catch
              case _: ClosedChannelException =>

            Behaviors.same
          }
      }
    }
end RealtimeSessionActor

@Service
class RealtimeWebsocketHandler(
    @Qualifier("realtimeHubWS")
    hub: ActorRef[Protocol],
    topicDao: TopicDao,
    commentService: CommentReadService,
    actorSystem: ActorSystem)
    extends TextWebSocketHandler
    with StrictLogging:

  private given Timeout: Timeout = 30.seconds

  import org.apache.pekko.actor.typed.scaladsl.adapter.*

  private given Scheduler = actorSystem.toTyped.scheduler

  override def afterConnectionEstablished(session: WebSocketSession): Unit =
    try
      val currentUser = Option(session.getPrincipal)
        .collect {
          case token: RememberMeAuthenticationToken if token.isAuthenticated =>
            token.getPrincipal
        }
        .collect { case user: UserDetailsImpl =>
          user.getUser
        }

      logger.debug(s"Connected! currentUser=${currentUser.map(_.nick)}")

      val result = hub.ask(SessionStarted(session, currentUser.map(_.id), _))

      Await.result(result, 10.seconds)
    catch
      case NonFatal(e) =>
        logger.warn("WS request failed", e)
        session.close(CloseStatus.SERVER_ERROR)

  override def handleTextMessage(session: WebSocketSession, message: TextMessage): Unit =
    try
      val request = message.getPayload

      val (topicId, maybeComment) =
        request.split(" ", 2) match
          case Array(t) =>
            t.toInt -> None
          case Array(t, comment) =>
            t.toInt -> Some(comment.toInt)

      val topic = topicDao.getById(topicId)

      val last = maybeComment.getOrElse(0)

      val comments =
        if !topic.isCommentsHidden && !topic.deleted then
          commentService.getCommentList(topic, showDeleted = false).comments
        else
          Seq.empty

      val missed = comments.map(_.id).dropWhile(_ <= last).toVector

      val result = hub.ask(SubscribeTopic(session, topic.id, missed, _))

      Await.result(result, 10.seconds)
    catch
      case NonFatal(e) =>
        logger.warn("WS request failed", e)
        session.close(CloseStatus.SERVER_ERROR)

  override def afterConnectionClosed(session: WebSocketSession, status: CloseStatus): Unit =
    logger.debug(s"Session terminated with status $status")

    hub ! SessionTerminated(session.getId)
end RealtimeWebsocketHandler

@Configuration
class RealtimeConfigurationBeans(actorSystem: ActorSystem):
  @Bean(Array("realtimeHubWS"))
  def hub(ignoreListDao: IgnoreListDao): ActorRef[Protocol] =
    import org.apache.pekko.actor.typed.scaladsl.adapter.*

    actorSystem.spawn(RealtimeEventHub.behavior(ignoreListDao), "realtimeHubWS")

@Configuration @EnableWebSocket
class RealtimeConfigurationWS(handler: RealtimeWebsocketHandler, config: SiteConfig) extends WebSocketConfigurer:
  override def registerWebSocketHandlers(registry: WebSocketHandlerRegistry): Unit =
    registry.addHandler(handler, "/ws").setAllowedOrigins(config.getSecureUrl)
