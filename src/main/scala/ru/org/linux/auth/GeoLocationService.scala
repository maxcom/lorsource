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

import com.google.common.net.InetAddresses
import com.typesafe.scalalogging.StrictLogging
import io.circe.Decoder
import io.circe.generic.semiauto.*
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import sttp.client4.*

case class GeoLocation(
    country: Option[String],
    region: Option[String],
    city: Option[String],
    connection: Option[Connection])

case class Connection(org: Option[String])

case class IpWhoIsResponse(
    success: Boolean,
    message: Option[String],
    country: Option[String],
    region: Option[String],
    city: Option[String],
    connection: Option[Connection])

object Connection:
  given Decoder[Connection] = deriveDecoder[Connection]

object IpWhoIsResponse:
  given Decoder[IpWhoIsResponse] = deriveDecoder[IpWhoIsResponse]

object GeoLocation:
  given Decoder[GeoLocation] = deriveDecoder[GeoLocation]

@Service
class GeoLocationService(
    @Qualifier("directBackend")
    httpClient: SyncBackend)
    extends StrictLogging:
  def getLocation(ip: String): Either[String, GeoLocation] =
    if !InetAddresses.isInetAddress(ip) then
      Left(s"Invalid IP address: $ip")
    else
      val response = basicRequest.get(uri"https://ipwho.is/$ip").followRedirects(false).send(httpClient)

      response.body match
        case Right(body) =>
          io.circe.parser.decode[IpWhoIsResponse](body) match
            case Right(apiResponse) =>
              if !apiResponse.success then
                val message = apiResponse.message.getOrElse("Unknown error")
                logger.warn(s"IP geolocation API error for $ip: $message")
                Left(message)
              else
                val location = GeoLocation(
                  country = apiResponse.country,
                  region = apiResponse.region,
                  city = apiResponse.city,
                  connection = apiResponse.connection)
                Right(location)
            case Left(error) =>
              logger.warn(s"Failed to parse IP geolocation for $ip: $error")
              Left(s"Parse error: $error")
        case Left(error) =>
          logger.warn(s"IP geolocation request failed for $ip: $error")
          Left(s"Request error: $error")
      end match
end GeoLocationService
