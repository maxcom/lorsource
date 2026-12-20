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

import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64

import jakarta.servlet.http.Cookie
import munit.FunSuite
import org.mockito.Mockito.{mock, when}
import org.springframework.mock.web.{MockHttpServletRequest, MockHttpServletResponse}
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.userdetails.{User, UserDetailsService}

import ru.org.linux.user.UserDao

class GenerationBasedTokenRememberMeServicesTest extends FunSuite:
  private val Key = "test-key"
  private val Username = "testuser"
  private val PasswordHash = "bcrypt-hash"
  private val Expiry = System.currentTimeMillis() + 86400000L
  private val SessionLifetimeMillis = GenerationBasedTokenRememberMeServices.SessionTokenValiditySeconds * 1000L

  private val userDao = mock(classOf[UserDao])
  when(userDao.getTokenGeneration(Username)).thenReturn(0)

  private val userDetailsService: UserDetailsService =
    username =>
      assertEquals(username, Username)
      User.withUsername(username).password(PasswordHash).roles("USER").build()

  private val services = new GenerationBasedTokenRememberMeServices(Key, userDetailsService, userDao)

  services.setCookieName("remember_me")
  // как в springapp-security.xml: сайт без сессий, cookie выдаётся при каждом входе
  services.setAlwaysRemember(true)

  /** Подпись токена; у сессионного входа флаг session замыкает подписанные данные */
  private def signature(algorithm: String, expiry: Long, session: Boolean = false): String =
    val digest = MessageDigest.getInstance(algorithm)

    val flag =
      if session then
        s":${GenerationBasedTokenRememberMeServices.SessionToken}"
      else
        ""

    digest.digest(s"$Username:$expiry:$PasswordHash:$Key$flag".getBytes).map(b => f"$b%02x").mkString

  /** Запрос с cookie remember_me из токенов; encodeCookie убирает завершающие '=' кодировщика Base64 */
  private def requestWith(parts: String*): MockHttpServletRequest =
    val request = new MockHttpServletRequest
    val encoded = Base64.getEncoder.encodeToString(parts.mkString(":").getBytes).stripSuffix("=")

    request.setCookies(new Cookie("remember_me", encoded))
    request

  private def autoLogin(parts: String*): (Authentication, MockHttpServletResponse) =
    val response = new MockHttpServletResponse

    services.autoLogin(requestWith(parts*), response) -> response

  private def assertCancelled(response: MockHttpServletResponse): Unit =
    val cancelled = response.getCookie("remember_me")

    assert(cancelled != null, "expected remember_me cookie to be cancelled")
    assertEquals(cancelled.getMaxAge, 0)

  /** Cookie, выданная после входа; rememberMe — состояние флажка «Запомнить меня на этом устройстве» */
  private def login(rememberMe: Boolean): Cookie =
    val response = new MockHttpServletResponse

    services.loginSuccess(
      new MockHttpServletRequest,
      response,
      new UsernamePasswordAuthenticationToken(Username, PasswordHash),
      rememberMe)

    val cookie = response.getCookie("remember_me")

    assert(cookie != null, "expected remember_me cookie to be set")
    cookie

  /** Токены выданной cookie — decodeCookie делит по ':' и раскодирует каждый токен */
  private def tokens(cookie: Cookie): Array[String] =
    val value = cookie.getValue
    val padded = value + "=" * ((4 - value.length % 4) % 4)

    new String(Base64.getDecoder.decode(padded)).split(":", -1).toSeq.map(URLDecoder.decode(_, "UTF-8")).toArray

  test("accepts valid SHA-256 cookie"):
    val (auth, response) = autoLogin(Username, Expiry.toString, "SHA256", signature("SHA-256", Expiry))

    assert(auth != null)
    assertEquals(auth.getName, Username)
    assert(response.getCookie("remember_me") == null)

  test("rejects legacy MD5 four-token cookie"):
    val (auth, response) = autoLogin(Username, Expiry.toString, "MD5", signature("MD5", Expiry))

    assert(auth == null)
    assertCancelled(response)

  test("rejects legacy three-token cookie"):
    val (auth, response) = autoLogin(Username, Expiry.toString, signature("MD5", Expiry))

    assert(auth == null)
    assertCancelled(response)

  test("rejects unknown algorithm without throwing"):
    val (auth, response) = autoLogin(Username, Expiry.toString, "FOO", signature("SHA-256", Expiry))

    assert(auth == null)
    assertCancelled(response)

  test("accepts session cookie"):
    val (auth, response) = autoLogin(
      Username,
      Expiry.toString,
      "SHA256",
      GenerationBasedTokenRememberMeServices.SessionToken,
      signature("SHA-256", Expiry, session = true))

    assert(auth != null)
    assertEquals(auth.getName, Username)
    assert(response.getCookie("remember_me") == null)

  test("rejects expired session cookie"):
    val expired = System.currentTimeMillis() - 1000L

    val (auth, response) = autoLogin(
      Username,
      expired.toString,
      "SHA256",
      GenerationBasedTokenRememberMeServices.SessionToken,
      signature("SHA-256", expired, session = true))

    assert(auth == null)
    assertCancelled(response)

  test("session flag is signed: persistent signature with the flag is rejected"):
    val (auth, response) = autoLogin(
      Username,
      Expiry.toString,
      "SHA256",
      GenerationBasedTokenRememberMeServices.SessionToken,
      signature("SHA-256", Expiry))

    assert(auth == null)
    assertCancelled(response)

  test("session flag is signed: session signature without the flag is rejected"):
    val (auth, response) = autoLogin(Username, Expiry.toString, "SHA256", signature("SHA-256", Expiry, session = true))

    assert(auth == null)
    assertCancelled(response)

  test("rejects unknown flag without throwing"):
    val (auth, response) = autoLogin(Username, Expiry.toString, "SHA256", "forever", signature("SHA-256", Expiry))

    assert(auth == null)
    assertCancelled(response)

  test("loginSuccess with rememberMe=true issues persistent cookie without the flag"):
    val cookie = login(rememberMe = true)

    assert(cookie.getMaxAge > 0, "expected persistent remember_me cookie")
    assertEquals(Option(cookie.getAttribute("SameSite")), Some("Lax"))
    assertEquals(tokens(cookie).length, 4)
    assert(!services.isSessionLogin(requestWith(tokens(cookie)*)))

  test("loginSuccess with rememberMe=false issues session cookie with the signed flag"):
    val cookie = login(rememberMe = false)

    assertEquals(cookie.getMaxAge, -1, "session cookie carries no Max-Age")
    assertEquals(Option(cookie.getAttribute("SameSite")), Some("Lax"))

    val issued = tokens(cookie)

    assertEquals(issued.length, 5)
    assertEquals(issued(0), Username)
    assertEquals(issued(2), "SHA256")
    assertEquals(issued(3), GenerationBasedTokenRememberMeServices.SessionToken)

    // the token lives two weeks: longer than that a restored session cookie does not authorize
    val lifetime = issued(1).toLong - System.currentTimeMillis()
    assert(lifetime > 0 && lifetime <= SessionLifetimeMillis, s"token lifetime: $lifetime ms")

    assert(services.isSessionLogin(requestWith(issued*)))

  test("issued session cookie authorizes"):
    val response = new MockHttpServletResponse

    val auth = services.autoLogin(requestWith(tokens(login(rememberMe = false))*), response)

    assert(auth != null)
    assertEquals(auth.getName, Username)
    assert(response.getCookie("remember_me") == null)

  test("isSessionLogin is false without cookie and for persistent cookie"):
    assert(!services.isSessionLogin(new MockHttpServletRequest))
    assert(!services.isSessionLogin(requestWith(tokens(login(rememberMe = true))*)))

  test("isSessionLogin is false for a cookie that is not Base64"):
    val request = new MockHttpServletRequest

    request.setCookies(new Cookie("remember_me", "not base64!"))

    assert(!services.isSessionLogin(request))

  test("isSessionLogin is false for a cookie with a bad URL escape"):
    // decodeCookie раскодирует токены URLDecoder'ом: неверная последовательность %xx даёт IllegalArgumentException
    val request = new MockHttpServletRequest

    request.setCookies(new Cookie("remember_me", Base64.getEncoder.encodeToString("%zz".getBytes)))

    assert(!services.isSessionLogin(request))

  test("loginSuccess without the flag issues persistent cookie"):
    val response = new MockHttpServletResponse

    services.loginSuccess(
      new MockHttpServletRequest,
      response,
      new UsernamePasswordAuthenticationToken(Username, PasswordHash))

    val cookie = response.getCookie("remember_me")

    assert(cookie != null, "expected remember_me cookie to be set")
    assert(cookie.getMaxAge > 0, "expected persistent remember_me cookie")
    assertEquals(tokens(cookie).length, 4)

end GenerationBasedTokenRememberMeServicesTest
