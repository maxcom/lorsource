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

import java.awt.Color
import java.awt.color.{ColorSpace, ICC_Profile}
import java.awt.image.BufferedImage
import java.io.{ByteArrayOutputStream, DataOutputStream, File}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.CRC32
import javax.imageio.ImageIO

import munit.FunSuite

import ru.org.linux.util.BadImageException

object ImageUtilTest:
  private val MaxDimension = 300

  private val ExifFixture = new File("src/test/resources/images/exif.jpg")
  private val GifFixture = new File("src/main/webapp/img/linux-banner5.gif")
  private val SmallPngFixture = new File("src/main/webapp/tango/img/android.png")
  // cwebp -lossless -resize 1280 720 sql/demo-images/screenshot/original.png -o screenshot.webp
  private val WebpFixture = new File("src/test/resources/images/screenshot.webp")
  // magick sql/demo-images/screenshot/original.png -resize 1280x720 -depth 8 -strip -quality 70 screenshot.avif
  private val AvifFixture = new File("src/test/resources/images/screenshot.avif")

class ImageUtilTest extends FunSuite:
  import ImageUtilTest.*

  private def withTempFile[T](prefix: String)(body: File => T): T =
    val file = Files.createTempFile(prefix, "").toFile
    try body(file)
    finally file.delete()

  private def normalize[T](source: File)(body: (ImageParam, File) => T): T =
    withTempFile("userpic-") { target =>
      body(ImageUtil.normalizeImage(source, target, MaxDimension), target)
    }

  for (extension, fixture) <- Seq("webp" -> WebpFixture, "avif" -> AvifFixture) do
    test(s"$extension разрешён для топиков и сохраняет размеры при чтении оригинала"):
      val param = ImageUtil.imageInfo(fixture)
      assertEquals(param.getExtension, extension)
      assertEquals((param.getWidth, param.getHeight), (1280, 720))

      val info = new ImageInfo(fixture.getPath)
      assertEquals((info.getWidth, info.getHeight), (1280, 720))
      assertEquals(info.getSize.toLong, fixture.length)

      intercept[BadImageException](ImageUtil.imageCheck(fixture))

  test("HEIC нельзя загрузить как AVIF через общий ImageIO-плагин"):
    // magick -size 400x400 xc:gray -type TrueColor -depth 8 -strip -quality 60 square.heic
    val heic = new File("src/test/resources/images/square.heic")
    intercept[BadImageException](ImageUtil.imageInfo(heic))

  test("AVIF с основной маркой mif1 и совместимой маркой avif разрешён"):
    withTempFile("avif-") { file =>
      val bytes = Files.readAllBytes(AvifFixture.toPath)
      // В ftyp тестового файла avif указана и как основная марка, и в списке совместимых.
      "mif1".getBytes(StandardCharsets.US_ASCII).copyToArray(bytes, 8)
      Files.write(file.toPath, bytes)
      assertEquals(ImageUtil.imageInfo(file).getExtension, "avif")
      assertEquals(ImageUtil.readGalleryImage(file).getWidth, 1280)
    }

  test("AVIF с оборванным заголовком отклоняется при проверке и при декодировании"):
    withTempFile("avif-") { file =>
      Files.write(file.toPath, Files.readAllBytes(AvifFixture.toPath).take(64))
      intercept[BadImageException](ImageUtil.imageInfo(file))
      intercept[BadImageException](ImageUtil.readGalleryImage(file))
    }

  test("оборванный WebP отклоняется при проверке заголовка или при декодировании"):
    val bytes = Files.readAllBytes(WebpFixture.toPath)
    withTempFile("webp-") { file =>
      Files.write(file.toPath, bytes.take(20))
      intercept[BadImageException](ImageUtil.imageInfo(file))

      Files.write(file.toPath, bytes.take(30))
      assertEquals(ImageUtil.imageInfo(file).getWidth, 1280)
      intercept[BadImageException](ImageUtil.readGalleryImage(file))
    }

  test("WebP с повреждённым ICC-профилем даёт ошибку изображения при чтении заголовка и декодировании"):
    withTempFile("webp-") { file =>
      Files.write(file.toPath, webpWithIcc(ICC_Profile.getInstance(ColorSpace.CS_sRGB).getData))
      assertEquals(ImageUtil.imageInfo(file).getWidth, 1280)
      assertEquals(ImageUtil.readGalleryImage(file).getHeight, 720)

      // В первом профиле обрезан заголовок, во втором отсутствует сигнатура ICC.
      for size <- Seq(64, 128) do
        Files.write(file.toPath, webpWithIcc(new Array[Byte](size)))
        intercept[BadImageException](ImageUtil.imageInfo(file))
        intercept[BadImageException](ImageUtil.readGalleryImage(file))
    }

  test("большой JPEG уменьшается до квадрата и очищается от метаданных"):
    assert(!ImageUtil.imageCheck(ExifFixture).isAnimated, "дополненный MPF-превью JPEG — не анимация")

    normalize(ExifFixture) { (param, target) =>
      assertEquals(param.getFormatName, "JPEG")
      assertEquals(param.getExtension, "jpg")
      assertEquals((param.getWidth, param.getHeight), (300, 225))
      assertEquals(param.getSize, target.length)

      assert(ImageTestUtil.jpegMetadataMarkers(target).isEmpty, "остались маркеры метаданных")

      val image = ImageIO.read(target)
      assertEquals((image.getWidth, image.getHeight), (300, 225))
      assert(image.getColorModel.getColorSpace.isCS_sRGB, "цветовое пространство не sRGB")
      assertEquals(frameCount(target), 1, "MPF-превью не должно переноситься в результат")
    }

  test("EXIF-ориентация применяется для всех восьми вариантов"):
    // ориентация -> (размер результата, угол с красным квадратом)
    val expected = Map(
      1 -> ((200, 100), "top-left"),
      2 -> ((200, 100), "top-right"),
      3 -> ((200, 100), "bottom-right"),
      4 -> ((200, 100), "bottom-left"),
      5 -> ((100, 200), "top-left"),
      6 -> ((100, 200), "top-right"),
      7 -> ((100, 200), "bottom-right"),
      8 -> ((100, 200), "bottom-left")
    )

    val sample = sampleJpeg()

    // EXIF допускает оба порядка байтов
    val byteOrders = Seq("MM" -> false, "II" -> true)

    for (order, littleEndian) <- byteOrders do
      expected
        .toSeq
        .sortBy(_._1)
        .foreach { case (orientation, (size, corner)) =>
          withTempFile("userpic-exif-") { source =>
            Files.write(source.toPath, jpegWithExifOrientation(sample, orientation, littleEndian))
            assertEquals(
              ImageUtil.readExifOrientation(source),
              orientation,
              s"чтение ориентации $orientation, порядок байт $order")

            normalize(source) { (_, target) =>
              val image = ImageIO.read(target)
              assertEquals((image.getWidth, image.getHeight), size, s"размер для ориентации $orientation, $order")
              assertEquals(redCorners(image), Set(corner), s"красный угол для ориентации $orientation, $order")
            }
          }
        }

  test("EXIF-ориентация читается и после XMP-сегмента"):
    // XMP-сегмент может стоять перед EXIF
    withTempFile("userpic-exif-") { source =>
      Files.write(source.toPath, jpegWithXmp(jpegWithExifOrientation(sampleJpeg(), 6, littleEndian = true)))
      assertEquals(ImageUtil.readExifOrientation(source), 6)

      normalize(source) { (_, target) =>
        val image = ImageIO.read(target)
        assertEquals((image.getWidth, image.getHeight), (100, 200))
        assertEquals(redCorners(image), Set("top-right"))
      }
    }

  test("портретное изображение уменьшается по высоте"):
    val out = ByteArrayOutputStream()
    ImageIO.write(new BufferedImage(200, 400, BufferedImage.TYPE_INT_RGB), "png", out)

    withTempFile("userpic-portrait-") { source =>
      Files.write(source.toPath, out.toByteArray)

      normalize(source) { (param, _) =>
        assertEquals((param.getWidth, param.getHeight), (150, 300))
      }
    }

  test("уменьшенное изображение поворачивается по EXIF"):
    // 400x200 с ориентацией 6 -> 300x150 -> 150x300
    withTempFile("userpic-exif-") { source =>
      Files.write(source.toPath, jpegWithExifOrientation(sampleJpeg(400, 200), 6, littleEndian = false))

      normalize(source) { (_, target) =>
        val image = ImageIO.read(target)
        assertEquals((image.getWidth, image.getHeight), (150, 300))
        assertEquals(redCorners(image), Set("top-right"))
      }
    }

  test("изображение с ICC-профилем преобразуется в sRGB"):
    // линейный RGB: середина шкалы (128) в sRGB даёт 188; без конвертации осталось бы 128, при двойной — 223
    val gray = new BufferedImage(400, 100, BufferedImage.TYPE_INT_RGB)
    for
      y <- 0 until 100;
      x <- 0 until 400
    do
      gray.setRGB(x, y, 0x808080)
    val out = ByteArrayOutputStream()
    ImageIO.write(gray, "jpeg", out)

    withTempFile("userpic-icc-") { source =>
      Files.write(source.toPath, jpegWithLinearIcc(out.toByteArray))
      assert(ImageTestUtil.jpegMarkers(source).contains(0xe2), "в исходнике должен быть ICC-профиль")

      normalize(source) { (_, target) =>
        val r = (ImageIO.read(target).getRGB(150, 40) >> 16) & 0xff
        assert(r >= 180 && r <= 196, s"ожидается sRGB-код середины шкалы ~188, получено $r")
        assert(ImageTestUtil.jpegMetadataMarkers(target).isEmpty, "ICC-профиль должен уйти")
      }
    }

  test("PNG сохраняет прозрачность и теряет служебные chunk'и"):
    val image = new BufferedImage(400, 100, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics
    try
      g.setColor(new Color(0, 200, 0))
      g.fillRect(200, 0, 200, 100) // правая половина непрозрачная, левая остаётся прозрачной
    finally
      g.dispose()

    val out = ByteArrayOutputStream()
    ImageIO.write(image, "png", out)

    withTempFile("userpic-png-") { source =>
      Files.write(source.toPath, pngWithTextChunk(out.toByteArray))
      assert(ImageTestUtil.pngChunkTypes(source).contains("tEXt"), "в исходнике должен быть tEXt")

      normalize(source) { (param, target) =>
        assertEquals(param.getExtension, "png")
        assertEquals((param.getWidth, param.getHeight), (300, 75))
        assertEquals(ImageTestUtil.pngChunkTypes(target), Seq("IHDR", "IDAT", "IEND"))

        val decoded = ImageIO.read(target)
        assert(decoded.getColorModel.hasAlpha, "альфа потеряна")
        assertEquals(alpha(decoded, 10, 10), 0, "левая половина должна остаться прозрачной")
        assertEquals(alpha(decoded, 250, 50), 255, "правая половина должна остаться непрозрачной")
      }
    }

  test("маленькое изображение не увеличивается"):
    normalize(SmallPngFixture) { (param, target) =>
      assertEquals(param.getExtension, "png")
      assertEquals((param.getWidth, param.getHeight), (64, 64))
      assertEquals(ImageTestUtil.pngChunkTypes(target), Seq("IHDR", "IDAT", "IEND"))
    }

  test("GIF конвертируется в PNG"):
    normalize(GifFixture) { (param, target) =>
      assertEquals(param.getExtension, "png")
      assertEquals((param.getWidth, param.getHeight), (300, 38))
      assertEquals(ImageTestUtil.pngChunkTypes(target), Seq("IHDR", "IDAT", "IEND"))
    }

  test("мусор вместо изображения отвергается"):
    withTempFile("userpic-garbage-") { source =>
      Files.write(source.toPath, Array[Byte](1, 2, 3, 4, 5))
      intercept[BadImageException](normalize(source)((_, _) => ()))
    }

  test("обрезанный JPEG отвергается"):
    withTempFile("userpic-truncated-") { source =>
      Files.write(source.toPath, Files.readAllBytes(ExifFixture.toPath).take(200))
      intercept[BadImageException](normalize(source)((_, _) => ()))
    }

  /** Добавляет к скриншоту заголовок VP8X и блок ICCP, сохраняя исходный блок VP8L. */
  private def webpWithIcc(profile: Array[Byte]): Array[Byte] =
    val image = Files.readAllBytes(WebpFixture.toPath).drop(12) // пропускаем заголовок RIFF … WEBP
    val bytes = ByteArrayOutputStream()
    val out = DataOutputStream(bytes)
    out.writeBytes("RIFF")
    writeUint32(out, 4 + 18 + 8 + profile.length + image.length, littleEndian = true)
    out.writeBytes("WEBPVP8X")
    writeUint32(out, 10, littleEndian = true)
    writeUint32(out, 0x20, littleEndian = true) // флаг ICC и три зарезервированных байта
    for dimension <- Seq(1280, 720) do
      writeUint16(out, dimension - 1, littleEndian = true)
      out.writeByte(0) // старший байт 24-битного размера
    out.writeBytes("ICCP")
    writeUint32(out, profile.length, littleEndian = true)
    out.write(profile)
    out.write(image)
    bytes.toByteArray

  /** JPEG с синим фоном и красным квадратом 40x40 в левом верхнем углу. */
  private def sampleJpeg(width: Int = 200, height: Int = 100): Array[Byte] =
    val image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics
    try
      g.setColor(Color.BLUE)
      g.fillRect(0, 0, width, height)
      g.setColor(Color.RED)
      g.fillRect(0, 0, 40, 40)
    finally
      g.dispose()

    val out = ByteArrayOutputStream()
    ImageIO.write(image, "jpeg", out)
    out.toByteArray

  /** Вставляет EXIF APP1-сегмент с заданной ориентацией сразу после SOI. */
  private def jpegWithExifOrientation(jpeg: Array[Byte], orientation: Int, littleEndian: Boolean): Array[Byte] =
    val app1 = ByteArrayOutputStream()
    val out = DataOutputStream(app1)
    out.writeShort(0xffe1)
    out.writeShort(2 + 6 + 8 + 2 + 12 + 4)
    out.write("Exif\u0000\u0000".getBytes(StandardCharsets.US_ASCII))
    out.writeBytes(
      if littleEndian then
        "II"
      else
        "MM")
    writeUint16(out, 42, littleEndian)
    writeUint32(out, 8, littleEndian) // IFD0 сразу после заголовка TIFF
    writeUint16(out, 1, littleEndian) // одна запись
    writeUint16(out, 0x0112, littleEndian) // Orientation
    writeUint16(out, 3, littleEndian) // SHORT
    writeUint32(out, 1, littleEndian) // count
    writeUint16(out, orientation, littleEndian)
    writeUint16(out, 0, littleEndian) // остаток четырёхбайтового поля значения
    writeUint32(out, 0, littleEndian) // следующего IFD нет
    out.close()

    insertAfterSoi(jpeg, app1.toByteArray)
  end jpegWithExifOrientation

  /** Вставляет XMP APP1-сегмент сразу после SOI. */
  private def jpegWithXmp(jpeg: Array[Byte]): Array[Byte] =
    val xmp = "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>".getBytes(StandardCharsets.US_ASCII)
    val app1 = ByteArrayOutputStream()
    val out = DataOutputStream(app1)
    out.writeShort(0xffe1)
    out.writeShort(2 + xmp.length)
    out.write(xmp)
    out.close()

    insertAfterSoi(jpeg, app1.toByteArray)

  /** Вставляет APP2 ICC_PROFILE с профилем linear RGB сразу после SOI (writer'ы JDK профили не встраивают). */
  private def jpegWithLinearIcc(jpeg: Array[Byte]): Array[Byte] =
    val profile = ICC_Profile.getInstance(ColorSpace.CS_LINEAR_RGB).getData
    val app2 = ByteArrayOutputStream()
    val out = DataOutputStream(app2)
    out.writeShort(0xffe2)
    out.writeShort(2 + 12 + 2 + profile.length)
    out.write("ICC_PROFILE\u0000".getBytes(StandardCharsets.US_ASCII))
    out.writeByte(1) // номер сегмента
    out.writeByte(1) // всего сегментов
    out.write(profile)
    out.close()

    insertAfterSoi(jpeg, app2.toByteArray)

  private def insertAfterSoi(jpeg: Array[Byte], segment: Array[Byte]): Array[Byte] =
    val result = new Array[Byte](jpeg.length + segment.length)
    System.arraycopy(jpeg, 0, result, 0, 2)
    System.arraycopy(segment, 0, result, 2, segment.length)
    System.arraycopy(jpeg, 2, result, 2 + segment.length, jpeg.length - 2)
    result

  private def writeUint16(out: DataOutputStream, value: Int, littleEndian: Boolean): Unit =
    if littleEndian then
      out.write(value & 0xff)
      out.write((value >> 8) & 0xff)
    else
      out.writeShort(value)

  private def writeUint32(out: DataOutputStream, value: Int, littleEndian: Boolean): Unit =
    if littleEndian then
      for i <- 0 until 4 do
        out.write((value >> (8 * i)) & 0xff)
    else
      out.writeInt(value)

  /** Вставляет tEXt-chunk сразу после IHDR. */
  private def pngWithTextChunk(png: Array[Byte]): Array[Byte] =
    val ihdrEnd = 8 + 4 + 4 + 13 + 4 // подпись + длина + тип + данные IHDR + CRC
    val text = "Comment\u0000secret".getBytes(StandardCharsets.ISO_8859_1)

    val chunk = ByteArrayOutputStream()
    val out = DataOutputStream(chunk)
    out.writeInt(text.length)
    out.writeBytes("tEXt")
    out.write(text)
    val crc = new CRC32
    crc.update("tEXt".getBytes(StandardCharsets.US_ASCII))
    crc.update(text)
    out.writeInt(crc.getValue.toInt)
    out.close()

    val chunkBytes = chunk.toByteArray
    val result = new Array[Byte](png.length + chunkBytes.length)
    System.arraycopy(png, 0, result, 0, ihdrEnd)
    System.arraycopy(chunkBytes, 0, result, ihdrEnd, chunkBytes.length)
    System.arraycopy(png, ihdrEnd, result, ihdrEnd + chunkBytes.length, png.length - ihdrEnd)
    result
  end pngWithTextChunk

  private def redCorners(image: BufferedImage): Set[String] =
    val w = image.getWidth
    val h = image.getHeight

    val corners = Map(
      "top-left" -> (5, 5),
      "top-right" -> (w - 6, 5),
      "bottom-left" -> (5, h - 6),
      "bottom-right" -> (w - 6, h - 6))

    corners
      .collect {
        case (name, (x, y)) if isRed(image.getRGB(x, y)) =>
          name
      }
      .toSet

  private def isRed(argb: Int): Boolean =
    val r = (argb >> 16) & 0xff
    val g = (argb >> 8) & 0xff
    val b = argb & 0xff
    r > 200 && g < 60 && b < 60

  private def alpha(image: BufferedImage, x: Int, y: Int): Int = (image.getRGB(x, y) >>> 24) & 0xff

  /** Число изображений в потоке: дописанный после EOI второй JPEG считается отдельно. */
  private def frameCount(file: File): Int =
    val input = ImageIO.createImageInputStream(file)
    val reader = ImageIO.getImageReaders(input).next()
    try
      reader.setInput(input)
      reader.getNumImages(true)
    finally
      reader.dispose()
      input.close()
end ImageUtilTest
