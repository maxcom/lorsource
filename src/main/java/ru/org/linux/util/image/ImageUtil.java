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
package ru.org.linux.util.image;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Transparency;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import javax.imageio.IIOException;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.plugins.jpeg.JPEGImageWriteParam;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import org.imgscalr.Scalr;
import org.w3c.dom.Node;
import ru.org.linux.util.BadImageException;

/**
 */
public class ImageUtil {
  private static final Set<String> GalleryFormats = Set.of("JPEG", "gif", "png", "webp", "AVIF");
  private static final Set<String> UserpicFormats = Set.of("JPEG", "gif", "png");

  private static final int FileTypeBox = 0x66747970; // ftyp
  private static final int AvifBrand = 0x61766966; // avif
  private static final int AvifSequenceBrand = 0x61766973; // avis

  private static final byte[] ExifHeader = "Exif\0\0".getBytes(StandardCharsets.US_ASCII);
  private static final int ExifOrientationTag = 0x0112;
  private static final int ExifTypeShort = 3;
  private static final float JpegQuality = 0.85f;

  /** Reads the dimensions of a gallery original without decoding pixels or counting animation frames. */
  public static ImageParam imageInfo(File file) throws BadImageException, IOException {
    return readImageInfo(file, GalleryFormats, false);
  }

  /** Checks the formats allowed for user pictures and detects animation before normalization. */
  public static ImageParam imageCheck(File file) throws BadImageException, IOException {
    return readImageInfo(file, UserpicFormats, true);
  }

  private static ImageParam readImageInfo(File file, Set<String> formats, boolean checkAnimation)
      throws BadImageException, IOException {
    try (ImageInputStream input = ImageIO.createImageInputStream(file)) {
      if (input == null) {
        throw new BadImageException("Invalid image");
      }

      Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) {
        throw new BadImageException("Invalid image");
      }

      ImageReader reader = readers.next();
      try {
        String format = reader.getFormatName();
        if (!formats.contains(format)) {
          throw new BadImageException("Unsupported format " + format);
        }
        if ("AVIF".equals(format) && !hasAvifBrand(input, file.length())) {
          throw new BadImageException("Expected AVIF");
        }

        reader.setInput(input);
        // Several JPEGs in one stream can be an MPF preview appended by a phone camera.
        boolean animated = checkAnimation && !"JPEG".equals(format)
            && (hasAnimatedPng(reader) || reader.getNumImages(true) > 1);
        return new ImageParam(format, animated, reader.getHeight(0), reader.getWidth(0), file.length());
      } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException ex) {
        // The WebP reader can reject a malformed ICC profile with IllegalArgumentException even in getHeight().
        throw new BadImageException("Invalid image", ex);
      } finally {
        reader.dispose();
      }
    }
  }

  /**
   * NightMonkeys reports AVIF for HEIC too. Require an AVIF major or compatible brand in the
   * ISO BMFF file type box before accepting the original for serving as image/avif.
   */
  private static boolean hasAvifBrand(ImageInputStream input, long fileSize) throws IOException {
    input.mark();
    try {
      long size = input.readUnsignedInt();
      if (input.readInt() != FileTypeBox) {
        return false;
      }
      if (size == 1) {
        size = input.readLong(); // extended box size
      }
      long brandsStart = input.getStreamPosition();
      if (size < brandsStart + 8 || size > fileSize || size % 4 != 0) {
        return false;
      }
      for (long position = brandsStart; position < size; position += 4) {
        int brand = input.readInt();
        // The second field is a minor version, not a brand.
        if (position != brandsStart + 4 && (brand == AvifBrand || brand == AvifSequenceBrand)) {
          return true;
        }
      }
      return false;
    } finally {
      input.reset();
    }
  }

  private static boolean hasAnimatedPng(ImageReader reader) throws IOException {
    if(! "png".equals(reader.getFormatName())) {
      return false;
    }
    try {
      IIOMetadata metadata = reader.getImageMetadata(0);
      XPath xPath = XPathFactory.newInstance().newXPath();

      for(String name : metadata.getMetadataFormatNames()) {
        Node root = metadata.getAsTree(name);
        if((Boolean)xPath.evaluate("//UnknownChunk[@type='acTL'] | //UnknownChunk[@type='fcTL']", root, XPathConstants.BOOLEAN)) {
          return true;
        }
      }
    } catch (XPathExpressionException e) {
      throw new IOException(e.getMessage());
    }
    return false;
  }

  private static BufferedImage removeTransparency(BufferedImage image) {
    BufferedImage outImage = new BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_RGB);
    Graphics2D g = outImage.createGraphics();
    g.drawImage(image, 0, 0, outImage.getWidth(), outImage.getHeight(), Color.WHITE, null);
    return outImage;
  }

  /** Decodes the first frame once for all preview sizes, after the dimension checks. */
  public static BufferedImage readGalleryImage(File file) throws BadImageException {
    try {
      BufferedImage source = ImageIO.read(file);
      if (source == null) {
        throw new BadImageException("Invalid image");
      }
      return source;
    } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException ex) {
      throw new BadImageException("Can't decode image", ex);
    }
  }

  /** Writes a JPEG preview of the requested width, compositing transparent pixels onto white. */
  public static void resizeImage(BufferedImage source, File target, int size) throws IOException, BadImageException {
    try {
      BufferedImage destination = Scalr.resize(source, Scalr.Method.QUALITY, Scalr.Mode.FIT_TO_WIDTH, size);
      ImageIO.write(removeTransparency(destination), "JPEG", target);
    } catch (IIOException ex) {
      throw new BadImageException("Can't resize image", ex);
    }
  }

  /**
   * Prepares an uploaded image for storing: scales it down to fit into {@code maxDimension}x{@code maxDimension}
   * (smaller images keep their size), applies the EXIF orientation and re-encodes it without metadata
   * (EXIF, XMP, IPTC, ICC profile). JPEG is written back as JPEG, other supported formats as PNG;
   * transparency is preserved.
   *
   * @param target       overwritten if exists
   * @return parameters of the written image
   */
  public static ImageParam normalizeImage(File source, File target, int maxDimension)
      throws BadImageException, IOException {
    Files.deleteIfExists(target.toPath());

    ImageInputStream iis = ImageIO.createImageInputStream(source);

    if (iis == null) {
      throw new BadImageException("Invalid image");
    }

    BufferedImage result;
    String formatName;

    try {
      Iterator<ImageReader> iter = ImageIO.getImageReaders(iis);

      if (!iter.hasNext()) {
        throw new BadImageException("Invalid image");
      }

      ImageReader reader = iter.next();

      try {
        reader.setInput(iis, true, true);
        formatName = reader.getFormatName();

        BufferedImage image;

        try {
          image = reader.read(0, null);
        } catch (IOException ex) {
          BadImageException bad = new BadImageException("Can't decode image");

          bad.initCause(ex);

          throw bad;
        }

        if (image == null) {
          throw new BadImageException("Can't decode image");
        }

        BufferedImage scaled = image;
        int width = image.getWidth();
        int height = image.getHeight();

        if (Math.max(width, height) > maxDimension) {
          // FIT_TO_WIDTH keeps the width of a landscape image within the box, FIT_TO_HEIGHT the height of a portrait one
          scaled = Scalr.resize(image, Scalr.Method.QUALITY,
              width >= height ? Scalr.Mode.FIT_TO_WIDTH : Scalr.Mode.FIT_TO_HEIGHT, maxDimension);
        }

        // the orientation is applied after scaling: orient() copies its input, and a copy of a full-size
        // phone photo would double the peak memory of the request
        result = orient(scaled, readExifOrientation(source));
      } finally {
        reader.dispose();
      }
    } finally {
      iis.close();
    }

    boolean jpeg = "JPEG".equals(formatName);

    write(result, jpeg ? "jpeg" : "png", target);

    return new ImageParam(jpeg ? "JPEG" : "png", false, result.getHeight(), result.getWidth(), target.length());
  }

  private static void write(BufferedImage image, String formatName, File target) throws IOException {
    Iterator<ImageWriter> iter = ImageIO.getImageWritersByFormatName(formatName);

    if (!iter.hasNext()) {
      throw new IOException("No writer for " + formatName);
    }

    ImageWriter writer = iter.next();
    ImageOutputStream ios = ImageIO.createImageOutputStream(target);

    if (ios == null) {
      throw new IOException("Can't write " + target);
    }

    try (ios) {
      writer.setOutput(ios);
      // null metadata: nothing from the source (EXIF, XMP, IPTC, ICC profile) is carried over
      writer.write(null, new IIOImage(image, null, null), writeParam(formatName));
    } finally {
      writer.dispose();
    }
  }

  private static ImageWriteParam writeParam(String formatName) {
    if (!"jpeg".equals(formatName)) {
      return null;
    }

    JPEGImageWriteParam param = new JPEGImageWriteParam(Locale.ROOT);

    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
    param.setCompressionQuality(JpegQuality);

    return param;
  }

  /**
   * Rotates or mirrors the image as the EXIF orientation prescribes and converts it to plain sRGB,
   * so the ICC profile of the source is no longer needed.
   */
  private static BufferedImage orient(BufferedImage image, int orientation) {
    int width = image.getWidth();
    int height = image.getHeight();
    int type = image.getColorModel().getTransparency() == Transparency.OPAQUE
        ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB;

    AffineTransform transform = switch (orientation) {
      case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);        // mirror horizontally
      case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);  // rotate 180
      case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);       // mirror vertically
      case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);             // transpose
      case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);       // rotate 90 clockwise
      case 7 -> new AffineTransform(0, -1, -1, 0, height, width);  // transverse
      case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);        // rotate 270 clockwise
      default -> new AffineTransform();
    };

    boolean swapped = orientation >= 5 && orientation <= 8;

    BufferedImage result = new BufferedImage(swapped ? height : width, swapped ? width : height, type);

    Graphics2D g = result.createGraphics();

    try {
      g.drawImage(image, transform, null);
    } finally {
      g.dispose();
    }

    return result;
  }

  /**
   * Reads the EXIF orientation tag of a JPEG file.
   *
   * @return orientation 1..8; 1 if the file is not JPEG, has no EXIF or the tag is absent or corrupt
   */
  static int readExifOrientation(File file) throws IOException {
    try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
      if (in.readUnsignedShort() != 0xFFD8) {  // SOI
        return 1;
      }

      while (true) {
        int marker;

        do {
          marker = in.read();
        } while (marker == 0xFF);  // fill bytes

        if (marker == 0xDA || marker == 0xD9) {  // SOS, EOI: EXIF could only precede them
          return 1;
        }

        if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {  // TEM, RSTn: no length field
          continue;
        }

        if (marker < 0) {
          throw new EOFException();
        }

        int length = in.readUnsignedShort();

        if (length < 2) {  // corrupt segment: no payload
          return 1;
        }

        if (marker == 0xE1) {
          byte[] data = new byte[length - 2];

          in.readFully(data);

          if (startsWith(data, ExifHeader)) {
            return parseExifOrientation(data, ExifHeader.length);
          }
        } else if (in.skipBytes(length - 2) != length - 2) {
          throw new EOFException();
        }
      }
    } catch (EOFException ex) {
      return 1;
    }
  }

  private static int parseExifOrientation(byte[] exif, int tiffStart) {
    if (exif.length < tiffStart + 8) {
      return 1;
    }

    boolean littleEndian = exif[tiffStart] == 'I' && exif[tiffStart + 1] == 'I';
    boolean bigEndian = exif[tiffStart] == 'M' && exif[tiffStart + 1] == 'M';

    if (!littleEndian && !bigEndian) {
      return 1;
    }

    if (readUint16(exif, tiffStart + 2, littleEndian) != 42) {
      return 1;
    }

    int ifd = tiffStart + readInt32(exif, tiffStart + 4, littleEndian);

    if (ifd < tiffStart || ifd + 2 > exif.length) {
      return 1;
    }

    int entries = readUint16(exif, ifd, littleEndian);

    for (int i = 0; i < entries; i++) {
      int entry = ifd + 2 + i * 12;

      if (entry + 12 > exif.length) {
        break;
      }

      if (readUint16(exif, entry, littleEndian) == ExifOrientationTag
          && readUint16(exif, entry + 2, littleEndian) == ExifTypeShort) {
        int orientation = readUint16(exif, entry + 8, littleEndian);

        return orientation >= 1 && orientation <= 8 ? orientation : 1;
      }
    }

    return 1;
  }

  private static int readUint16(byte[] data, int offset, boolean littleEndian) {
    if (littleEndian) {
      return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
  }

  private static int readInt32(byte[] data, int offset, boolean littleEndian) {
    if (littleEndian) {
      return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8)
          | ((data[offset + 2] & 0xFF) << 16) | ((data[offset + 3] & 0xFF) << 24);
    }

    return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16)
        | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
  }

  private static boolean startsWith(byte[] data, byte[] prefix) {
    if (data.length < prefix.length) {
      return false;
    }

    for (int i = 0; i < prefix.length; i++) {
      if (data[i] != prefix[i]) {
        return false;
      }
    }

    return true;
  }
}

