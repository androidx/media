/*
 * Copyright 2026 The Android Open Source Project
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
package androidx.media3.exoplayer.video;

import androidx.media3.common.C;
import androidx.media3.container.NalUnitUtil;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * Removes redundant SPS and PPS NAL units that follow the last slice of H.264 samples.
 *
 * <p>Parameter sets are only removed while every SPS and PPS passed to the decoder is identical to
 * the only one of its type in the initialization data. Once a different one is seen, a later
 * parameter set that matches the initialization data may be needed to restore the original value.
 * Nothing more is then removed for the lifetime of the decoder instance.
 *
 * <p>An instance must be used for a single decoder instance, and must be passed every sample that
 * is queued to it, in order.
 */
/* package */ final class H264TrailingParameterSetRemover {

  private static final int START_CODE_LENGTH = 3;

  private boolean parameterSetsMayDiffer;

  /**
   * Processes a sample that is about to be queued to the decoder, reducing the limit of the {@link
   * ByteBuffer} if there are redundant trailing parameter sets.
   *
   * @param sample The H.264 sample with Annex B start codes.
   * @param initializationData The initialization data of the sample's format.
   */
  public void processSample(ByteBuffer sample, List<byte[]> initializationData) {
    if (parameterSetsMayDiffer) {
      return;
    }
    int limit = sample.limit();
    boolean hasSlice = false;
    int trailingParameterSetsOffset = C.INDEX_UNSET;
    int startCodeOffset = findStartCode(sample, sample.position(), limit);
    while (startCodeOffset < limit) {
      int nalUnitOffset = startCodeOffset + START_CODE_LENGTH;
      int nextStartCodeOffset = findStartCode(sample, nalUnitOffset, limit);
      int nalUnitType =
          nalUnitOffset < limit
              ? sample.get(nalUnitOffset) & 0x1F
              : NalUnitUtil.H264_NAL_UNIT_TYPE_UNSPECIFIED;
      if (nalUnitType == NalUnitUtil.H264_NAL_UNIT_TYPE_SPS
          || nalUnitType == NalUnitUtil.H264_NAL_UNIT_TYPE_PPS) {
        if (!isOnlyParameterSetOfType(
            initializationData, sample, nalUnitOffset, nextStartCodeOffset)) {
          parameterSetsMayDiffer = true;
          return;
        }
        if (hasSlice && trailingParameterSetsOffset == C.INDEX_UNSET) {
          trailingParameterSetsOffset = startCodeOffset;
        }
      } else {
        hasSlice |=
            nalUnitType >= NalUnitUtil.H264_NAL_UNIT_TYPE_NON_IDR
                && nalUnitType <= NalUnitUtil.H264_NAL_UNIT_TYPE_IDR;
        trailingParameterSetsOffset = C.INDEX_UNSET;
      }
      startCodeOffset = nextStartCodeOffset;
    }
    if (trailingParameterSetsOffset != C.INDEX_UNSET) {
      // Also remove zeros before the start code, which are not part of the previous NAL unit.
      sample.limit(skipTrailingZeros(sample, sample.position(), trailingParameterSetsOffset));
    }
  }

  /**
   * Must be called instead of {@link #processSample} for samples that can't be read, for example
   * because they are encrypted.
   */
  public void onUnreadableSample() {
    parameterSetsMayDiffer = true;
  }

  /**
   * Returns whether the initialization data contains the given parameter set, and no different
   * parameter set of the same type.
   */
  private static boolean isOnlyParameterSetOfType(
      List<byte[]> initializationData, ByteBuffer buffer, int offset, int limit) {
    int length = skipTrailingZeros(buffer, offset, limit) - offset;
    int nalUnitType = buffer.get(offset) & 0x1F;
    boolean found = false;
    for (int i = 0; i < initializationData.size(); i++) {
      byte[] data = initializationData.get(i);
      int dataOffset = getNalUnitOffset(data);
      if (dataOffset == data.length || (data[dataOffset] & 0x1F) != nalUnitType) {
        continue;
      }
      if (!isNalUnitEqual(data, dataOffset, buffer, offset, length)) {
        return false;
      }
      found = true;
    }
    return found;
  }

  /** Returns the offset after the start code, or the array length if there is no NAL unit. */
  private static int getNalUnitOffset(byte[] data) {
    int offset = 0;
    while (offset < data.length && data[offset] == 0) {
      offset++;
    }
    return offset >= 2 && offset < data.length && data[offset] == 1 ? offset + 1 : data.length;
  }

  private static boolean isNalUnitEqual(
      byte[] data, int dataOffset, ByteBuffer buffer, int bufferOffset, int length) {
    int dataLimit = data.length;
    while (dataLimit > dataOffset && data[dataLimit - 1] == 0) {
      dataLimit--;
    }
    if (dataLimit - dataOffset != length) {
      return false;
    }
    for (int i = 0; i < length; i++) {
      if (data[dataOffset + i] != buffer.get(bufferOffset + i)) {
        return false;
      }
    }
    return true;
  }

  private static int skipTrailingZeros(ByteBuffer buffer, int offset, int limit) {
    while (limit > offset && buffer.get(limit - 1) == 0) {
      limit--;
    }
    return limit;
  }

  /** Returns the offset of the next 3-byte start code, or {@code limit} if there isn't one. */
  private static int findStartCode(ByteBuffer buffer, int offset, int limit) {
    int i = offset;
    while (i + 2 < limit) {
      int lastByte = buffer.get(i + 2);
      if (lastByte == 0) {
        i++;
      } else if (lastByte == 1 && buffer.get(i) == 0 && buffer.get(i + 1) == 0) {
        return i;
      } else {
        // The byte at i + 2 can't be one of the zeros in a start code, so skip past it.
        i += 3;
      }
    }
    return limit;
  }
}
