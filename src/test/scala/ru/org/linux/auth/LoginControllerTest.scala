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
package ru.org.linux.auth

import java.util.Properties
import java.util.concurrent.{ExecutionException, TimeUnit}

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import munit.FunSuite
import org.apache.pekko.actor.Scheduler
import org.mockito.Mockito

import ru.org.linux.spring.SiteConfig

class LoginControllerTest extends FunSuite:
  test("safeRedirectUrl keeps same-site relative paths") {
    assertEquals(LoginController.safeRedirectUrl("/"), "/")
    assertEquals(LoginController.safeRedirectUrl("/news/"), "/news/")
    assertEquals(LoginController.safeRedirectUrl("/people/foo/profile"), "/people/foo/profile")
    assertEquals(LoginController.safeRedirectUrl("/forum/general?lastmod=true"), "/forum/general?lastmod=true")
    // percent-encoded control characters are not stripped by browsers, so they stay same-origin
    assertEquals(LoginController.safeRedirectUrl("/%09/evil.com"), "/%09/evil.com")
  }

  test("safeRedirectUrl rejects protocol-relative urls") {
    assertEquals(LoginController.safeRedirectUrl("//evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("//evil.com/path"), "/")
  }

  test("safeRedirectUrl rejects backslash protocol-relative bypass") {
    assertEquals(LoginController.safeRedirectUrl("/\\evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("/\\/evil.com"), "/")
  }

  test("safeRedirectUrl rejects tab/newline stripping bypass and other control characters") {
    // browsers strip tab/CR/LF from URLs before parsing, so "/<TAB>/evil.com" becomes "//evil.com"
    assertEquals(LoginController.safeRedirectUrl("/\t/evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("/\n/evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("/\r/evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("/\t\t/evil.com"), "/")
    // raw control characters are never legitimate in a redirect target
    assertEquals(LoginController.safeRedirectUrl("/\u0000/evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("/\u000c/evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("/\u007f/evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("/news\t"), "/")
  }

  test("safeRedirectUrl rejects absolute urls") {
    assertEquals(LoginController.safeRedirectUrl("https://evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("http://evil.com"), "/")
    assertEquals(LoginController.safeRedirectUrl("javascript:alert(1)"), "/")
  }

  test("safeRedirectUrl rejects empty, null and non-path values") {
    assertEquals(LoginController.safeRedirectUrl(""), "/")
    assertEquals(LoginController.safeRedirectUrl(null), "/")
    assertEquals(LoginController.safeRedirectUrl("news/"), "/")
    assertEquals(LoginController.safeRedirectUrl("~/news/"), "/")
  }

  private def siteConfig(loginDelayMin: String = null, loginDelayMax: String = null): SiteConfig =
    val properties = new Properties()
    properties.setProperty("MainUrl", "http://test-lor:8080/")
    if loginDelayMin != null then
      properties.setProperty("LoginDelayMin", loginDelayMin)
    if loginDelayMax != null then
      properties.setProperty("LoginDelayMax", loginDelayMax)
    new SiteConfig(properties)

  test("SiteConfig reads the login delay bounds from the properties") {
    val config = siteConfig("10", "20")
    assertEquals(config.loginDelayMinMillis, 10)
    assertEquals(config.loginDelayMaxMillis, 20)
  }

  test("SiteConfig keeps the default login delay when the keys are missing") {
    val config = siteConfig()
    assertEquals(config.loginDelayMinMillis, SiteConfig.DefaultLoginDelayMinMillis)
    assertEquals(config.loginDelayMaxMillis, SiteConfig.DefaultLoginDelayMaxMillis)
  }

  test("SiteConfig rejects an invalid login delay range") {
    intercept[IllegalArgumentException](siteConfig("3000", "1000"))
    intercept[IllegalArgumentException](siteConfig("-1", "1000"))
  }

  test("delayMillis is fixed when the range is empty") {
    assertEquals(LoginController.delayMillis(0, 0), 0)
    assertEquals(LoginController.delayMillis(500, 500), 500)
  }

  test("delayMillis stays within the inclusive range and varies") {
    val delays = (1 to 1000).map(_ => LoginController.delayMillis(1000, 3000))
    assert(delays.forall(d => d >= 1000 && d <= 3000))
    assert(delays.distinct.size > 1)
  }

  test("delayResponse completes immediately without the scheduler when the delay is zero") {
    val scheduler = Mockito.mock(classOf[Scheduler])

    val result = LoginController.delayResponse(scheduler, 0, 0)(42).toCompletableFuture

    assert(result.isDone)
    assertEquals(result.getNow(0), 42)
    Mockito.verifyZeroInteractions(scheduler)
  }

  test("delayResponse fails the stage with the original exception when the delay is zero") {
    val scheduler = Mockito.mock(classOf[Scheduler])
    val failure = new IllegalStateException("boom")

    val result = LoginController.delayResponse[Int](scheduler, 0, 0)(throw failure).toCompletableFuture

    assert(result.isCompletedExceptionally)
    assertEquals(intercept[ExecutionException](result.get()).getCause, failure)
    Mockito.verifyZeroInteractions(scheduler)
  }

  test("delayResponse delivers the result only when the scheduler runs the deferred completion") {
    val scheduler = Mockito.mock(classOf[Scheduler])

    val result = LoginController.delayResponse(scheduler, 20, 20)(42).toCompletableFuture

    // мок не запускает отложенное завершение, поэтому проверка ниже не зависит от времени
    val scheduled = Mockito
      .mockingDetails(scheduler)
      .getInvocations
      .asScala
      .find(_.getMethod.getName == "scheduleOnce")
      .getOrElse(fail("delayResponse did not schedule the completion"))
    assertEquals(scheduled.getArgument[FiniteDuration](0), 20.millis)
    assertEquals(result.isDone, false)

    scheduled.getArgument[Function0[Unit]](1)()

    assertEquals(result.get(5, TimeUnit.SECONDS), 42)
  }
end LoginControllerTest
