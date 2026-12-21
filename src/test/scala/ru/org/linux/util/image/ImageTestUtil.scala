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
package ru.org.linux.util.image

import java.io.{DataInputStream, File, FileInputStream}
import java.nio.charset.StandardCharsets
import java.util.Arrays

/** Разбор структуры файлов JPEG и PNG без ImageIO — чтобы проверять, какие метаданные остались в файле. */
object ImageTestUtil:
  private val JpegSignature = 0xffd8

  private val PngSignature: Array[Byte] = Array(0x89.toByte, 'P'.toByte, 'N'.toByte, 'G'.toByte, 13, 10, 26, 10)

  /** Маркеры, которые стандартный writer пишет в JPEG без метаданных: JFIF, таблицы и кадр. */
  private val PlainJpegMarkers = Set(0xe0, 0xdb, 0xc0, 0xc1, 0xc2, 0xc4, 0xdd)

  /** Коды всех маркеров JPEG до начала данных (SOS не включается). */
  def jpegMarkers(file: File): Seq[Int] =
    val in = DataInputStream(FileInputStream(file))
    try
      assert(in.readUnsignedShort() == JpegSignature, s"not a JPEG: $file")

      val markers = List.newBuilder[Int]
      var done = false

      while !done do
        var marker = in.read()
        while marker == 0xff do
          marker = in.read()

        if marker == 0xda || marker == 0xd9 then
          done = true
        else
          markers += marker
          val length = in.readUnsignedShort()
          in.skipBytes(length - 2)

      markers.result()
    finally
      in.close()
    end try
  end jpegMarkers

  def jpegMetadataMarkers(file: File): Seq[Int] = jpegMarkers(file).filterNot(PlainJpegMarkers.contains)

  /** Типы chunk'ов PNG в порядке следования. */
  def pngChunkTypes(file: File): Seq[String] =
    val in = DataInputStream(FileInputStream(file))
    try
      val signature = new Array[Byte](PngSignature.length)
      in.readFully(signature)
      assert(Arrays.equals(signature, PngSignature), s"not a PNG: $file")

      val types = List.newBuilder[String]
      var done = false

      while !done do
        val length = in.readInt()
        val kind = new Array[Byte](4)
        in.readFully(kind)
        in.skipBytes(length + 4) // данные + CRC

        val name = String(kind, StandardCharsets.US_ASCII)
        types += name
        done = name == "IEND"

      types.result()
    finally
      in.close()
    end try
  end pngChunkTypes
end ImageTestUtil
