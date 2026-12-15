/*
 * Copyright (C) 2026 The Android Open Source Project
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
package androidx.media3.extractor;

import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.C;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

/** Tests for DTS core timing. */
public final class DtsUtilTest {
  @Test
  public void parseDtsAudioSampleCount_atNonZeroPosition_ignoresPreviousExtension() {
    ByteBuffer data = ByteBuffer.allocate(14);
    data.putInt(0x25205864).put(coreHeader()).flip();
    data.position(4);
    assertThat(ExtractorUtil.getFramesPerEncodedSample(C.ENCODING_DTS_HD, data)).isEqualTo(512);
    assertThat(data.position()).isEqualTo(4);
  }

  @Test
  public void parseDtsCoreSampleRate_coreFirstHd_countAndRateHaveSameTimeBase() {
    ByteBuffer data = ByteBuffer.allocate(132);
    data.put(coreHeader()).position(128);
    data.putInt(0x64582025).flip();
    int count = ExtractorUtil.getFramesPerEncodedSample(C.ENCODING_DTS_HD, data);
    int rate = DtsUtil.parseDtsCoreSampleRate(data);
    assertThat(rate).isEqualTo(48000);
    assertThat(count).isEqualTo(512);
    // The same core duration corresponds to 1024 samples at 96 kHz or 512 at 48 kHz.
    assertThat(count * 96000L).isEqualTo(1024L * rate);
    assertThat(count * 48000L).isEqualTo(512L * rate);
    assertThat(data.position()).isEqualTo(0);
  }

  @Test
  public void parseDtsCoreSampleRate_coreOnly_handlesBothWordOrdersAndPackingModes() {
    byte[] packed = {0x1f, (byte) 0xff, (byte) 0xe8, 0, 4, 0, 0x3c, 7, 0x3c, 0x0d};
    for (byte[] header : new byte[][] {coreHeader(), packed}) {
      for (int swap = 0; swap < 2; swap++) {
        ByteBuffer data = ByteBuffer.allocateDirect(11);
        data.put((byte) 0);
        for (int i = 0; i < header.length; i++) {
          data.put(header[i ^ swap]);
        }
        data.flip();
        data.position(1);
        for (ByteOrder order : new ByteOrder[] {ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN}) {
          data.order(order);
          assertThat(DtsUtil.parseDtsCoreSampleRate(data)).isEqualTo(48000);
          assertThat(ExtractorUtil.getFramesPerEncodedSample(C.ENCODING_DTS, data)).isEqualTo(512);
          assertThat(data.position()).isEqualTo(1);
          assertThat(data.order()).isEqualTo(order);
        }
      }
    }
  }

  @Test
  public void parseDtsCoreSampleRate_reusedBuffer_readsNewHeader() {
    ByteBuffer data = ByteBuffer.wrap(coreHeader());
    assertThat(DtsUtil.parseDtsCoreSampleRate(data)).isEqualTo(48000);
    data.clear();
    data.put(8, (byte) (8 << 2));
    assertThat(DtsUtil.parseDtsCoreSampleRate(data)).isEqualTo(44100);
  }

  @Test
  public void parseDtsCoreSampleRate_truncatedReservedOrCoreless_returnsUnset() {
    ByteBuffer data = ByteBuffer.wrap(coreHeader());
    for (int limit = 0; limit < data.capacity(); limit++) {
      data.limit(limit);
      assertThat(DtsUtil.parseDtsCoreSampleRate(data)).isEqualTo(C.RATE_UNSET_INT);
    }
    data.clear();
    data.put(8, (byte) 0);
    assertThat(DtsUtil.parseDtsCoreSampleRate(data)).isEqualTo(C.RATE_UNSET_INT);
    data.putInt(0, 0x64582025);
    data.put(8, (byte) 0x34);
    assertThat(DtsUtil.parseDtsCoreSampleRate(data)).isEqualTo(C.RATE_UNSET_INT);
  }

  @Test
  public void getFramesPerEncodedSample_otherEncodings_unchanged() {
    ByteBuffer data = ByteBuffer.wrap(coreHeader());
    assertThat(ExtractorUtil.getFramesPerEncodedSample(C.ENCODING_AAC_LC, data)).isEqualTo(1024);
    assertThat(data.position()).isEqualTo(0);
  }

  @Test
  public void parseDtsHdAudioSampleCount_coreFirst_countsInRequestedClock() {
    for (boolean wide : new boolean[] {false, true}) {
      for (int rate : new int[] {44100, 48000}) {
        ByteBuffer data = losslessUnit(wide, rate);
        for (ByteOrder order : new ByteOrder[] {ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN}) {
          data.order(order);
          assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, rate)).isEqualTo(512);
          assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, rate * 2)).isEqualTo(1024);
          assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, rate * 4)).isEqualTo(2048);
          assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, rate * 3)).isEqualTo(512);
          assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, C.RATE_UNSET_INT)).isEqualTo(512);
          assertThat(data.position()).isEqualTo(3);
          assertThat(data.limit()).isEqualTo(163);
          assertThat(data.order()).isEqualTo(order);
        }
      }
    }
  }

  @Test
  public void parseDtsHdAudioSampleCount_truncatedOrUnrecognised_doesNotScale() {
    ByteBuffer data = losslessUnit(false, 48000);
    for (int limit = data.position(); limit < data.capacity(); limit++) {
      data.limit(limit);
      assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, 96000)).isAtMost(512);
    }
    data.limit(data.capacity());
    for (int offset : new int[] {0, 8, 128, 133, 135, 140}) {
      ByteBuffer corrupt = losslessUnit(false, 48000);
      corrupt.put(3 + offset, (byte) 0xff);
      assertThat(DtsUtil.parseDtsHdAudioSampleCount(corrupt, 96000))
          .isEqualTo(DtsUtil.parseDtsAudioSampleCount(corrupt));
    }
  }

  @Test
  public void parseDtsHdAudioSampleCount_coreless_keepsLegacyCount() {
    ByteBuffer data = losslessUnit(false, 48000).order(ByteOrder.LITTLE_ENDIAN);
    data.position(131);
    assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, 96000)).isEqualTo(4096);
  }

  @Test
  public void parseDtsHdAudioSampleCount_newBlockCount_doesNotReusePreviousCount() {
    ByteBuffer data = losslessUnit(false, 48000);
    assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, 96000)).isEqualTo(1024);
    data.put(8, (byte) 0x7c);
    assertThat(DtsUtil.parseDtsHdAudioSampleCount(data, 96000)).isEqualTo(2048);
  }

  private static ByteBuffer losslessUnit(boolean wide, int rate) {
    // Synthetic framing only. Prefix the AU with three unrelated bytes.
    ByteBuffer data = ByteBuffer.allocateDirect(163);
    data.position(3);
    data.put(coreHeader()).put(11, (byte) ((rate == 44100 ? 8 : 13) << 2));
    data.position(131);
    data.putInt(0x64582025).put((byte) 0);
    if (wide) {
      data.putShort((short) (0x2000 | (11 << 1))).put((byte) 0).put((byte) 3).put((byte) 0xe0);
    } else {
      data.putInt((11 << 21) | (31 << 5));
    }
    data.position(143);
    data.putInt(0x41a29547);
    data.position(3);
    return data;
  }

  private static byte[] coreHeader() {
    // Synthetic prefix with NBLKS = 15, FSIZE = 127 and SFREQ = 13.
    return new byte[] {0x7f, (byte) 0xfe, (byte) 0x80, 1, 0, 0x3c, 7, (byte) 0xf0, 0x34, 0};
  }
}
