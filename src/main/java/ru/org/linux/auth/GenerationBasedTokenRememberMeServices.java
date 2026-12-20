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

package ru.org.linux.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.codec.Hex;
import org.springframework.security.crypto.codec.Utf8;
import org.springframework.security.web.authentication.rememberme.InvalidCookieException;
import org.springframework.security.web.authentication.rememberme.TokenBasedRememberMeServices;
import org.springframework.util.StringUtils;
import ru.org.linux.user.UserDao;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Date;

/**
 * Remember-me cookie — единственный носитель аутентификации: сайт без сессий, поэтому cookie выдаётся при каждом
 * входе. Какой вход выбран, решает флажок «Запомнить меня на этом устройстве» ({@link #loginSuccess(HttpServletRequest,
 * HttpServletResponse, Authentication, boolean)}):
 *
 * <ul>
 *   <li>постоянный — cookie на {@code tokenValiditySeconds}, токен {@code username:expiry:SHA256:signature};</li>
 *   <li>сессионный — cookie без Max-Age, браузер сотрёт её в конце сеанса; токен
 *       {@code username:expiry:SHA256:session:signature}, срок в нём —
 *       {@value #SessionTokenValiditySeconds} секунд.</li>
 * </ul>
 *
 * Флаг {@code session} входит в подпись: Max-Age входящей cookie серверу не виден, а смене пароля нужно перевыпустить
 * cookie того же вида. Выдача и проверка постоянного входа — код Spring, он не менялся: cookie, выданные до появления
 * флажка, остаются постоянными.
 */
public class GenerationBasedTokenRememberMeServices extends TokenBasedRememberMeServices {
  /** Флаг сессионного входа — четвёртый токен; замыкает подписанные данные */
  public static final String SessionToken = "session";

  /** Срок в токене сессионного входа, секунды: те же две недели, что ставит Spring сессионной cookie (SEC-949) */
  public static final int SessionTokenValiditySeconds = TWO_WEEKS_S;

  private static final RememberMeTokenAlgorithm EncodingAlgorithm = RememberMeTokenAlgorithm.SHA256;

  /** Атрибут запроса: выбор формы входа, передаваемый из loginSuccess(.., rememberMe) в onLoginSuccess */
  private static final String RememberMeAttribute =
          GenerationBasedTokenRememberMeServices.class.getName() + ".rememberMe";

  private final UserDao userDao;

  public GenerationBasedTokenRememberMeServices(String key, UserDetailsService userDetailsService, UserDao userDao) {
    super(key, userDetailsService, EncodingAlgorithm);

    this.userDao = userDao;

    // SameSite=Lax: браузер не присылает cookie с межсайтовыми POST, fetch и iframe — второй слой защиты
    // от CSRF после проверки источника запроса (doc/csrf.md). Ставит только выдающая cookie ветка
    // AbstractRememberMeServices.setCookie; стирающая (cancelCookie) остаётся без атрибута — он не входит
    // в идентичность cookie, удаление работает и так
    setCookieCustomizer(cookie -> cookie.setAttribute("SameSite", "Lax"));
  }

  /**
   * Выдаёт cookie после входа. rememberMe — состояние флажка «Запомнить меня на этом устройстве»: true — постоянная
   * cookie, false — сессионная. Точкой входа приложения является этот метод; {@code loginSuccess} без признака
   * выдаёт постоянную cookie.
   */
  public void loginSuccess(HttpServletRequest request, HttpServletResponse response,
                           Authentication successfulAuthentication, boolean rememberMe) {
    request.setAttribute(RememberMeAttribute, rememberMe);

    try {
      loginSuccess(request, response, successfulAuthentication);
    } finally {
      request.removeAttribute(RememberMeAttribute);
    }
  }

  /**
   * Вход по cookie запроса — сессионный. Флаг читается без проверки подписи: метод вызывает обработчик, до которого
   * запрос доходит только после автоавторизации, а RememberMeAuthenticationFilter проверил подпись этой же cookie
   * вместе с флагом. Без cookie и с постоянной — false.
   */
  public boolean isSessionLogin(HttpServletRequest request) {
    String cookieValue = extractRememberMeCookie(request);

    if (cookieValue == null || cookieValue.isEmpty()) {
      return false;
    }

    try {
      return isSessionTokens(decodeCookie(cookieValue));
    } catch (InvalidCookieException | IllegalArgumentException ex) {
      // не Base64 — InvalidCookieException; URLDecoder внутри decodeCookie — IllegalArgumentException на неверном %xx
      return false;
    }
  }

  @Override
  public void onLoginSuccess(HttpServletRequest request, HttpServletResponse response,
                             Authentication successfulAuthentication) {
    if (!Boolean.FALSE.equals(request.getAttribute(RememberMeAttribute))) {
      super.onLoginSuccess(request, response, successfulAuthentication); // постоянный вход — токен и cookie прежние
      return;
    }

    String username = retrieveUserName(successfulAuthentication);
    String password = retrievePassword(successfulAuthentication);

    if (!StringUtils.hasLength(username)) {
      this.logger.debug("Unable to retrieve username");
      return;
    }

    if (!StringUtils.hasLength(password)) {
      password = getUserDetailsService().loadUserByUsername(username).getPassword();

      if (!StringUtils.hasLength(password)) {
        this.logger.debug("Unable to obtain password for user: " + username);
        return;
      }
    }

    long expiryTime = System.currentTimeMillis() + 1000L * SessionTokenValiditySeconds;

    // maxAge < 0 — сессионная cookie: контейнер не пишет ни Max-Age, ни Expires
    setCookie(new String[] { username, Long.toString(expiryTime), EncodingAlgorithm.name(), SessionToken,
            makeTokenSignature(expiryTime, username, password, EncodingAlgorithm, true) },
            -1, request, response);
  }

  @Override
  protected UserDetails processAutoLoginCookie(String[] cookieTokens, HttpServletRequest request,
                                               HttpServletResponse response) {
    if (isSessionTokens(cookieTokens)) {
      return processSessionCookie(cookieTokens);
    }

    if (cookieTokens.length != 4 || !EncodingAlgorithm.name().equals(cookieTokens[2])) {
      throw new InvalidCookieException("Cookie token did not contain a SHA-256 signature (token count: "
          + cookieTokens.length + ")");
    }

    return super.processAutoLoginCookie(cookieTokens, request, response); // постоянный вход — проверяет Spring
  }

  /**
   * Проверка та же, что у {@code TokenBasedRememberMeServices.processAutoLoginCookie}, только флаг входит в подпись:
   * cookie с добавленным флагом Spring отвергает по подписи (она постоянная), с убранным — этот метод.
   */
  private UserDetails processSessionCookie(String[] cookieTokens) {
    long tokenExpiryTime;

    try {
      tokenExpiryTime = Long.parseLong(cookieTokens[1]);
    } catch (NumberFormatException ex) {
      throw new InvalidCookieException(
              "Cookie token[1] did not contain a valid number (contained '" + cookieTokens[1] + "')");
    }

    if (isTokenExpired(tokenExpiryTime)) {
      throw new InvalidCookieException("Cookie token[1] has expired (expired on '" + new Date(tokenExpiryTime)
              + "'; current time is '" + new Date() + "')");
    }

    // Check the user exists. Defer lookup until after expiry time checked, to possibly avoid expensive database call.
    UserDetails userDetails = getUserDetailsService().loadUserByUsername(cookieTokens[0]);

    String actualTokenSignature = cookieTokens[4];
    String expectedTokenSignature = makeTokenSignature(tokenExpiryTime, userDetails.getUsername(),
            userDetails.getPassword(), EncodingAlgorithm, true);

    // Constant time comparison to prevent against timing attacks.
    if (!Utf8.isEqual(expectedTokenSignature, actualTokenSignature)) {
      throw new InvalidCookieException("Cookie contained signature '" + actualTokenSignature + "' but expected '"
              + expectedTokenSignature + "'");
    }

    return userDetails;
  }

  private static boolean isSessionTokens(String[] cookieTokens) {
    return cookieTokens.length == 5 && EncodingAlgorithm.name().equals(cookieTokens[2])
            && SessionToken.equals(cookieTokens[3]);
  }

  @Override
  protected String makeTokenSignature(long tokenExpiryTime, String username, String password,
                                      RememberMeTokenAlgorithm algorithm) {
    return makeTokenSignature(tokenExpiryTime, username, password, algorithm, false); // так подписан постоянный вход
  }

  private String makeTokenSignature(long tokenExpiryTime, String username, String password,
                                    RememberMeTokenAlgorithm algorithm, boolean session) {
    String data = username + ":" + tokenExpiryTime + ":" + password + ":" + getKey();

    int tokenGeneration = userDao.getTokenGeneration(username);
    if (tokenGeneration > 0) { // zero means user does not use close all sessions ever
      data += ":" + String.format("%d", tokenGeneration);
    }

    if (session) {
      data += ":" + SessionToken;
    }

    try {
      MessageDigest digest = MessageDigest.getInstance(algorithm.getDigestAlgorithm());
      return new String(Hex.encode(digest.digest(data.getBytes())));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("No " + algorithm.name() + " algorithm available!");
    }
  }
}
