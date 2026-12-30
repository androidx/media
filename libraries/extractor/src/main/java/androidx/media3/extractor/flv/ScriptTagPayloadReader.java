/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.extractor.flv;

import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.Math.min;

import androidx.media3.common.C;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.DiscardingTrackOutput;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Parses Script Data tags from an FLV stream and extracts metadata information. */
/* package */ final class ScriptTagPayloadReader extends TagPayloadReader {

  private static final String NAME_METADATA = "onMetaData";
  private static final String KEY_DURATION = "duration";
  private static final String KEY_KEY_FRAMES = "keyframes";
  private static final String KEY_FILE_POSITIONS = "filepositions";
  private static final String KEY_TIMES = "times";

  // AMF object types
  private static final int AMF_TYPE_NUMBER = 0;
  private static final int AMF_TYPE_BOOLEAN = 1;
  private static final int AMF_TYPE_STRING = 2;
  private static final int AMF_TYPE_OBJECT = 3;
  private static final int AMF_TYPE_NULL = 5;
  private static final int AMF_TYPE_UNDEFINED = 6;
  private static final int AMF_TYPE_ECMA_ARRAY = 8;
  private static final int AMF_TYPE_END_MARKER = 9;
  private static final int AMF_TYPE_STRICT_ARRAY = 10;
  private static final int AMF_TYPE_DATE = 11;
  private static final int AMF_TYPE_UNSUPPORTED = 13;

  // Arbitrary limit matching FFmpeg's FLV demuxer to prevent StackOverflowError on deeply nested
  // AMF containers.
  private static final int MAX_AMF_RECURSION_DEPTH = 16;

  private long durationUs;
  private long[] keyFrameTimesUs;
  private long[] keyFrameTagPositions;

  public ScriptTagPayloadReader() {
    super(new DiscardingTrackOutput());
    durationUs = C.TIME_UNSET;
    keyFrameTimesUs = new long[0];
    keyFrameTagPositions = new long[0];
  }

  public long getDurationUs() {
    return durationUs;
  }

  public long[] getKeyFrameTimesUs() {
    return keyFrameTimesUs;
  }

  public long[] getKeyFrameTagPositions() {
    return keyFrameTagPositions;
  }

  @Override
  public void seek() {
    // Do nothing.
  }

  @Override
  protected boolean parseHeader(ParsableByteArray data) {
    return true;
  }

  @Override
  protected boolean parsePayload(ParsableByteArray data, long timeUs) {
    if (data.bytesLeft() == 0) {
      return false;
    }
    int nameType = readAmfType(data);
    if (nameType != AMF_TYPE_STRING) {
      // Ignore segments with unexpected name type.
      return false;
    }
    @Nullable String name = readAmfString(data);
    if (!NAME_METADATA.equals(name)) {
      // We're only interested in metadata.
      return false;
    }
    if (data.bytesLeft() == 0) {
      // The metadata script tag has no value.
      return false;
    }
    int type = readAmfType(data);
    if (type != AMF_TYPE_ECMA_ARRAY) {
      // We're not interested in this metadata.
      return false;
    }
    @Nullable Map<String, Object> metadata = readAmfEcmaArray(data, /* depth= */ 0);
    if (metadata == null) {
      return false;
    }
    // Set the duration to the value contained in the metadata, if present.
    @Nullable Object durationSecondsObj = metadata.get(KEY_DURATION);
    if (durationSecondsObj instanceof Double) {
      double durationSeconds = (double) durationSecondsObj;
      if (durationSeconds > 0.0) {
        durationUs = (long) (durationSeconds * C.MICROS_PER_SECOND);
      }
    }
    // Set the key frame times and positions to the value contained in the metadata, if present.
    @Nullable Object keyFramesObj = metadata.get(KEY_KEY_FRAMES);
    if (keyFramesObj instanceof Map) {
      Map<?, ?> keyFrames = (Map<?, ?>) keyFramesObj;
      @Nullable Object positionsObj = keyFrames.get(KEY_FILE_POSITIONS);
      @Nullable Object timesSecondsObj = keyFrames.get(KEY_TIMES);
      if (positionsObj instanceof List && timesSecondsObj instanceof List) {
        List<?> positions = (List<?>) positionsObj;
        List<?> timesSeconds = (List<?>) timesSecondsObj;
        int keyFrameCount = min(timesSeconds.size(), positions.size());
        if (areAllDoubles(timesSeconds, positions, keyFrameCount)) {
          keyFrameTimesUs = new long[keyFrameCount];
          keyFrameTagPositions = new long[keyFrameCount];
          for (int i = 0; i < keyFrameCount; i++) {
            keyFrameTimesUs[i] =
                (long) (((Double) checkNotNull(timesSeconds.get(i))) * C.MICROS_PER_SECOND);
            keyFrameTagPositions[i] = ((Double) checkNotNull(positions.get(i))).longValue();
          }
        } else {
          keyFrameTimesUs = new long[0];
          keyFrameTagPositions = new long[0];
        }
      }
    }
    return false;
  }

  private static boolean areAllDoubles(List<?> timesSeconds, List<?> positions, int count) {
    for (int i = 0; i < count; i++) {
      if (!(timesSeconds.get(i) instanceof Double) || !(positions.get(i) instanceof Double)) {
        return false;
      }
    }
    return true;
  }

  private static int readAmfType(ParsableByteArray data) {
    return data.readUnsignedByte();
  }

  /**
   * Reads a boolean from an AMF encoded buffer.
   *
   * @param data The buffer from which to read.
   * @return The value read from the buffer, or {@code null} if the buffer is truncated.
   */
  private static @Nullable Boolean readAmfBoolean(ParsableByteArray data) {
    if (data.bytesLeft() < 1) {
      return null;
    }
    return data.readUnsignedByte() == 1;
  }

  /**
   * Reads a double number from an AMF encoded buffer.
   *
   * @param data The buffer from which to read.
   * @return The value read from the buffer, or {@code null} if the buffer is truncated.
   */
  private static @Nullable Double readAmfDouble(ParsableByteArray data) {
    if (data.bytesLeft() < 8) {
      data.setPosition(data.limit());
      return null;
    }
    return data.readDouble();
  }

  /**
   * Reads a string from an AMF encoded buffer.
   *
   * @param data The buffer from which to read.
   * @return The value read from the buffer, or {@code null} if the buffer is truncated.
   */
  private static @Nullable String readAmfString(ParsableByteArray data) {
    if (data.bytesLeft() < 2) {
      data.setPosition(data.limit());
      return null;
    }
    int size = data.readUnsignedShort();
    if (data.bytesLeft() < size) {
      data.setPosition(data.limit());
      return null;
    }
    return data.readString(size);
  }

  /**
   * Reads an array from an AMF encoded buffer.
   *
   * @param data The buffer from which to read.
   * @param depth The current AMF container nesting depth.
   * @return The list of values read from the buffer, or {@code null} if the array header is
   *     truncated or has a negative count.
   */
  private static @Nullable List<@Nullable Object> readAmfStrictArray(
      ParsableByteArray data, int depth) {
    if (data.bytesLeft() < 4) {
      data.setPosition(data.limit());
      return null;
    }
    int count = data.readInt();
    if (count < 0) {
      data.setPosition(data.limit());
      return null;
    }
    List<@Nullable Object> list = new ArrayList<>();
    for (int i = 0; i < count && data.bytesLeft() > 0; i++) {
      int type = readAmfType(data);
      @Nullable Object value = readAmfData(data, type, depth + 1);
      if (value != null
          || type == AMF_TYPE_NULL
          || type == AMF_TYPE_UNDEFINED
          || type == AMF_TYPE_UNSUPPORTED) {
        list.add(value);
      }
    }
    return list;
  }

  /**
   * Reads an object from an AMF encoded buffer.
   *
   * @param data The buffer from which to read.
   * @param maxEntries The maximum number of entries to read.
   * @param depth The current AMF container nesting depth.
   * @return The map of entries read from the buffer.
   */
  private static Map<String, Object> readAmfObject(
      ParsableByteArray data, int maxEntries, int depth) {
    Map<String, Object> array = new HashMap<>();
    for (int i = 0; i < maxEntries && data.bytesLeft() > 0; i++) {
      @Nullable String key = readAmfString(data);
      if (key == null || data.bytesLeft() == 0) {
        return array;
      }
      int type = readAmfType(data);
      if (type == AMF_TYPE_END_MARKER) {
        return array;
      }
      @Nullable Object value = readAmfData(data, type, depth + 1);
      if (value != null) {
        array.put(key, value);
      }
    }
    // Spec-compliant ECMA arrays terminate with the 3-byte 0x00 0x00 0x09 object-end marker after
    // their declared entry count. Check here (rather than in readAmfEcmaArray) so an early return
    // on an in-loop end marker cannot double-consume an enclosing object's terminator.
    if (data.bytesLeft() >= 3 && data.peekUnsignedInt24() == AMF_TYPE_END_MARKER) {
      data.skipBytes(3);
    }
    return array;
  }

  /**
   * Reads an ECMA array from an AMF encoded buffer.
   *
   * @param data The buffer from which to read.
   * @param depth The current AMF container nesting depth.
   * @return The map of entries read from the buffer, or {@code null} if the array header is
   *     truncated or has a negative count.
   */
  private static @Nullable Map<String, Object> readAmfEcmaArray(ParsableByteArray data, int depth) {
    if (data.bytesLeft() < 4) {
      data.setPosition(data.limit());
      return null;
    }
    int count = data.readInt();
    if (count < 0) {
      data.setPosition(data.limit());
      return null;
    }
    return readAmfObject(data, count, depth);
  }

  /**
   * Reads a date from an AMF encoded buffer.
   *
   * @param data The buffer from which to read.
   * @return The value read from the buffer, or {@code null} if the buffer is truncated.
   */
  private static @Nullable Date readAmfDate(ParsableByteArray data) {
    if (data.bytesLeft() < 10) {
      data.setPosition(data.limit());
      return null;
    }
    Date date = new Date((long) data.readDouble());
    data.skipBytes(2); // Skip reserved bytes.
    return date;
  }

  private static @Nullable Object readAmfData(ParsableByteArray data, int type, int depth) {
    if (depth >= MAX_AMF_RECURSION_DEPTH) {
      data.setPosition(data.limit());
      return null;
    }
    switch (type) {
      case AMF_TYPE_NUMBER:
        return readAmfDouble(data);
      case AMF_TYPE_BOOLEAN:
        return readAmfBoolean(data);
      case AMF_TYPE_STRING:
        return readAmfString(data);
      case AMF_TYPE_OBJECT:
        return readAmfObject(data, /* maxEntries= */ Integer.MAX_VALUE, depth);
      case AMF_TYPE_ECMA_ARRAY:
        return readAmfEcmaArray(data, depth);
      case AMF_TYPE_STRICT_ARRAY:
        return readAmfStrictArray(data, depth);
      case AMF_TYPE_DATE:
        return readAmfDate(data);
      case AMF_TYPE_NULL:
      case AMF_TYPE_UNDEFINED:
      case AMF_TYPE_UNSUPPORTED:
        // These AMF0 types have no payload bytes.
        return null;
      default:
        // Unknown or unsupported multi-byte type; we cannot advance past its payload safely.
        data.setPosition(data.limit());
        return null;
    }
  }
}
