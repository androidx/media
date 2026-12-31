/*
 * Copyright (C) 2018 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.extractor.text.pgs;

import static java.lang.Math.min;

import android.graphics.Bitmap;
import android.util.SparseArray;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.Format.CueReplacementBehavior;
import androidx.media3.common.text.Cue;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.SubtitleParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.Inflater;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;

/** A {@link SubtitleParser} for PGS subtitles. */
@UnstableApi
public final class PgsParser implements SubtitleParser {

  /**
   * The {@link CueReplacementBehavior} for consecutive {@link CuesWithTiming} emitted by this
   * implementation.
   */
  public static final @CueReplacementBehavior int CUE_REPLACEMENT_BEHAVIOR =
      Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE;

  private static final int SECTION_TYPE_PALETTE = 0x14;
  private static final int SECTION_TYPE_BITMAP_PICTURE = 0x15;
  private static final int SECTION_TYPE_IDENTIFIER = 0x16;
  private static final int SECTION_TYPE_END = 0x80;

  private final ParsableByteArray buffer;
  private final CueBuilder cueBuilder;
  private @MonotonicNonNull ParsableByteArray inflatedBuffer;
  private @Nullable Inflater inflater;

  public PgsParser() {
    buffer = new ParsableByteArray();
    cueBuilder = new CueBuilder();
  }

  @Override
  public @CueReplacementBehavior int getCueReplacementBehavior() {
    return CUE_REPLACEMENT_BEHAVIOR;
  }

  @Override
  public void reset() {
    buffer.reset(Util.EMPTY_BYTE_ARRAY);
    if (inflatedBuffer != null) {
      inflatedBuffer.reset(Util.EMPTY_BYTE_ARRAY);
    }
    cueBuilder.reset();
    if (inflater != null) {
      inflater.end();
      inflater = null;
    }
  }

  @Override
  public void parse(
      byte[] data,
      int offset,
      int length,
      OutputOptions outputOptions,
      Consumer<CuesWithTiming> output) {
    buffer.reset(data, /* limit= */ offset + length);
    buffer.setPosition(offset);
    if (!Flags.isEnabled(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION)) {
      if (inflatedBuffer == null) {
        inflatedBuffer = new ParsableByteArray();
      }
      if (inflater == null) {
        inflater = new Inflater();
      }
      if (Util.maybeInflate(buffer, inflatedBuffer, inflater)) {
        buffer.reset(inflatedBuffer.getData(), inflatedBuffer.limit());
      }
    }
    ArrayList<Cue> cues = new ArrayList<>();
    try {
      while (buffer.bytesLeft() >= 3) {
        readNextSection(buffer, cueBuilder, cues);
      }
    } finally {
      buffer.reset(Util.EMPTY_BYTE_ARRAY);
      cueBuilder.finishDisplaySet();
    }
    output.accept(
        new CuesWithTiming(cues, /* startTimeUs= */ C.TIME_UNSET, /* durationUs= */ C.TIME_UNSET));
  }

  private static void readNextSection(
      ParsableByteArray buffer, CueBuilder cueBuilder, List<Cue> cues) {
    int limit = buffer.limit();
    int sectionType = buffer.readUnsignedByte();
    int sectionLength = buffer.readUnsignedShort();

    int nextSectionPosition = buffer.getPosition() + sectionLength;
    if (nextSectionPosition > limit) {
      buffer.setPosition(limit);
      return;
    }

    switch (sectionType) {
      case SECTION_TYPE_PALETTE:
        cueBuilder.parsePaletteSection(buffer, sectionLength);
        break;
      case SECTION_TYPE_BITMAP_PICTURE:
        cueBuilder.parseBitmapSection(buffer, sectionLength);
        break;
      case SECTION_TYPE_IDENTIFIER:
        cueBuilder.parseIdentifierSection(buffer, sectionLength);
        break;
      case SECTION_TYPE_END:
        cueBuilder.addCues(cues);
        if (nextSectionPosition < buffer.limit()) {
          // Another display set may follow in this sample.
          cueBuilder.finishDisplaySet();
        }
        break;
      default:
        break;
    }

    buffer.setPosition(nextSectionPosition);
  }

  private static final class CueBuilder {

    // PGS resources may be referenced again within the same epoch. Keep only encoded pixels
    // between display sets and bound how much data a stream can retain.
    private static final int MAX_OBJECTS = 64;
    private static final int MAX_PALETTES = 8;
    private static final int MAX_RETAINED_BYTES = 16 * 1024 * 1024;

    private final List<CompositionObject> compositionObjects;
    private final SparseArray<BitmapObject> bitmapObjects;
    private final SparseArray<int[]> palettes;

    private int paletteId;
    private int planeWidth;
    private int planeHeight;

    public CueBuilder() {
      compositionObjects = new ArrayList<>();
      bitmapObjects = new SparseArray<>();
      palettes = new SparseArray<>();
    }

    private void parsePaletteSection(ParsableByteArray buffer, int sectionLength) {
      if ((sectionLength % 5) != 2) {
        // Section must be two bytes then a whole number of (index, Y, Cr, Cb, alpha) entries.
        return;
      }
      int id = buffer.readUnsignedByte();
      buffer.skipBytes(1); // Palette version.
      int[] colors = palettes.get(id);
      if (colors == null) {
        if (palettes.size() >= MAX_PALETTES) {
          return;
        }
        colors = new int[256];
        palettes.put(id, colors);
      }
      // Palette updates may change just a subset of the entries.
      int entryCount = sectionLength / 5;
      for (int i = 0; i < entryCount; i++) {
        int index = buffer.readUnsignedByte();
        int y = buffer.readUnsignedByte();
        int cr = buffer.readUnsignedByte();
        int cb = buffer.readUnsignedByte();
        int a = buffer.readUnsignedByte();
        int r = (int) (y + (1.40200 * (cr - 128)));
        int g = (int) (y - (0.34414 * (cb - 128)) - (0.71414 * (cr - 128)));
        int b = (int) (y + (1.77200 * (cb - 128)));
        colors[index] =
            (a << 24)
                | (Util.constrainValue(r, 0, 255) << 16)
                | (Util.constrainValue(g, 0, 255) << 8)
                | Util.constrainValue(b, 0, 255);
      }
    }

    private void parseBitmapSection(ParsableByteArray buffer, int sectionLength) {
      if (sectionLength < 4) {
        return;
      }
      int objectId = buffer.readUnsignedShort();
      buffer.skipBytes(1); // Version.
      boolean isBaseSection = (0x80 & buffer.readUnsignedByte()) != 0;
      sectionLength -= 4;

      if (isBaseSection) {
        if (sectionLength < 7) {
          return;
        }
        int totalLength = buffer.readUnsignedInt24();
        if (totalLength < 4) {
          return;
        }
        int width = buffer.readUnsignedShort();
        int height = buffer.readUnsignedShort();
        if (bitmapObjects.size() >= MAX_OBJECTS && bitmapObjects.get(objectId) == null) {
          return;
        }
        bitmapObjects.put(objectId, new BitmapObject(width, height, totalLength - 4));
        sectionLength -= 7;
      }

      BitmapObject object = bitmapObjects.get(objectId);
      if (object != null) {
        object.append(buffer, sectionLength);
      }
    }

    private void parseIdentifierSection(ParsableByteArray buffer, int sectionLength) {
      compositionObjects.clear();
      if (sectionLength < 11) {
        return;
      }
      planeWidth = buffer.readUnsignedShort();
      planeHeight = buffer.readUnsignedShort();
      buffer.skipBytes(3); // Frame rate and composition number.
      int compositionState = buffer.readUnsignedByte() >> 6;
      if (compositionState != 0) {
        // Only normal compositions can refer to resources from preceding display sets.
        clearResources();
      }
      buffer.skipBytes(1); // Palette update flag.
      paletteId = buffer.readUnsignedByte();
      int objectCount = buffer.readUnsignedByte();
      sectionLength -= 11;
      for (int i = 0; i < objectCount; i++) {
        if (sectionLength < 8) {
          return;
        }
        int objectId = buffer.readUnsignedShort();
        buffer.skipBytes(1); // Window id.
        boolean cropped = (buffer.readUnsignedByte() & 0x80) != 0;
        int x = buffer.readUnsignedShort();
        int y = buffer.readUnsignedShort();
        sectionLength -= 8;
        if (cropped) {
          if (sectionLength < 8) {
            return;
          }
          buffer.skipBytes(8); // Cropping rectangle.
          sectionLength -= 8;
        }
        compositionObjects.add(new CompositionObject(objectId, x, y));
      }
    }

    public void addCues(List<Cue> cues) {
      int[] colors = palettes.get(paletteId);
      if (planeWidth == 0 || planeHeight == 0 || colors == null) {
        return;
      }
      // Bitmap sections may arrive in a different order from the composition objects.
      for (int i = 0; i < compositionObjects.size(); i++) {
        CompositionObject object = compositionObjects.get(i);
        BitmapObject bitmapObject = bitmapObjects.get(object.id);
        if (bitmapObject == null) {
          continue;
        }
        Bitmap bitmap = bitmapObject.getBitmap(colors);
        if (bitmap == null) {
          continue;
        }
        cues.add(
            new Cue.Builder()
                .setBitmap(bitmap)
                .setPosition((float) object.x / planeWidth)
                .setPositionAnchor(Cue.ANCHOR_TYPE_START)
                .setLine((float) object.y / planeHeight, Cue.LINE_TYPE_FRACTION)
                .setLineAnchor(Cue.ANCHOR_TYPE_START)
                .setSize((float) bitmap.getWidth() / planeWidth)
                .setBitmapHeight((float) bitmap.getHeight() / planeHeight)
                .build());
      }
    }

    public void reset() {
      clearResources();
      finishDisplaySet();
    }

    private void clearResources() {
      bitmapObjects.clear();
      palettes.clear();
    }

    private void finishDisplaySet() {
      planeWidth = 0;
      planeHeight = 0;
      compositionObjects.clear();
      int remainingBytes = MAX_RETAINED_BYTES;
      for (int i = bitmapObjects.size() - 1; i >= 0; i--) {
        BitmapObject object = bitmapObjects.valueAt(i);
        // A later composition may select a different palette for the same encoded pixels.
        object.bitmap = null;
        int bytes = object.bitmapData.capacity();
        if (object.bitmapData.limit() != object.dataLength || bytes > remainingBytes) {
          bitmapObjects.removeAt(i);
        } else {
          remainingBytes -= bytes;
        }
      }
    }
  }

  private static final class CompositionObject {
    public final int id;
    public final int x;
    public final int y;

    public CompositionObject(int id, int x, int y) {
      this.id = id;
      this.x = x;
      this.y = y;
    }
  }

  private static final class BitmapObject {
    private final int bitmapWidth;
    private final int bitmapHeight;
    private final int dataLength;
    private final ParsableByteArray bitmapData;
    private @Nullable Bitmap bitmap;

    public BitmapObject(int width, int height, int dataLength) {
      bitmapWidth = width;
      bitmapHeight = height;
      this.dataLength = dataLength;
      bitmapData = new ParsableByteArray();
    }

    public void append(ParsableByteArray buffer, int length) {
      // Allocate only for data received, as several objects may be incomplete at once.
      int offset = bitmapData.limit();
      int bytesToRead = min(length, dataLength - offset);
      int newLimit = offset + bytesToRead;
      if (newLimit > bitmapData.capacity()) {
        bitmapData.ensureCapacity(min(dataLength, Math.max(newLimit, 2 * offset)));
      }
      buffer.readBytes(bitmapData.getData(), offset, bytesToRead);
      bitmapData.setLimit(newLimit);
    }

    public @Nullable Bitmap getBitmap(int[] colors) {
      if (bitmap != null) {
        return bitmap;
      }
      if (bitmapWidth == 0
          || bitmapHeight == 0
          || dataLength == 0
          || bitmapData.limit() != dataLength) {
        return null;
      }
      bitmapData.setPosition(0);
      int[] argbBitmapData = new int[bitmapWidth * bitmapHeight];
      int argbBitmapDataIndex = 0;
      while (argbBitmapDataIndex < argbBitmapData.length) {
        int colorIndex = bitmapData.readUnsignedByte();
        if (colorIndex != 0) {
          argbBitmapData[argbBitmapDataIndex++] = colors[colorIndex];
        } else {
          int switchBits = bitmapData.readUnsignedByte();
          if (switchBits != 0) {
            int runLength =
                (switchBits & 0x40) == 0
                    ? (switchBits & 0x3F)
                    : (((switchBits & 0x3F) << 8) | bitmapData.readUnsignedByte());
            int color =
                (switchBits & 0x80) == 0 ? colors[0] : colors[bitmapData.readUnsignedByte()];
            Arrays.fill(
                argbBitmapData, argbBitmapDataIndex, argbBitmapDataIndex + runLength, color);
            argbBitmapDataIndex += runLength;
          }
        }
      }
      bitmap =
          Bitmap.createBitmap(argbBitmapData, bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888);
      return bitmap;
    }
  }
}
