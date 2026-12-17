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
package androidx.media3.exoplayer.audio;

import static androidx.media3.exoplayer.audio.TrueHdTestUtil.IEC61937_TRUEHD_PREAMBLE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_END_CODE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_END_CODE_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_FIRST_DATA_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_MIDDLE_CODE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_MIDDLE_CODE_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_START_CODE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_START_CODE_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.slice;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.toBigEndianBytes;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link MatPacket}. */
@RunWith(AndroidJUnit4.class)
public final class MatPacketTest {

  private static final int PAYLOAD_SECTION_BYTES = 30_688;
  private static final int TOTAL_PAYLOAD_BYTES = 2 * PAYLOAD_SECTION_BYTES;
  private static final int ZERO_BUFFER_BYTES = 192_000 * 8 * 2 / 1200 * 4;
  private static final int IEC61937_MAT_FRAME_SIZE = 61_440;
  private static final byte[] IEC61937_HEADER =
      PassthroughAudioOutputProvider.getIec61937Header(
          TrueHdMatAudioOutput.TYPE_TRUEHD, (short) MatPacket.MAT_PACKET_SIZE);
  private static final byte[] IEC61937_FOOTER = new byte[8];

  @Test
  public void initialState_reportsExpectedSizeCapacityEmptyAndUnsetPts() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);

    assertThat(packet.size()).isEqualTo(IEC61937_MAT_FRAME_SIZE);
    assertThat(packet.isEmpty()).isTrue();
    assertThat(packet.hasRemaining()).isTrue();
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES);
    assertThat(packet.getPtsUs()).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void constructor_customHeaderAndFooter_populatesStructureInBigEndianOrder() {
    byte[] header = new byte[] {0x11, 0x22, 0x33, 0x44};
    byte[] footer = new byte[] {0x55, 0x66, 0x77, (byte) 0x88, (byte) 0x99, (byte) 0xAA};
    MatPacket packet = new MatPacket(header, footer);

    assertThat(packet.size()).isEqualTo(header.length + MatPacket.MAT_PACKET_SIZE + footer.length);

    // Fill packet completely with zeros so getByteBuffer() returns the full packet.
    fillWithZeroPadding(packet);
    byte[] bigEndian = toBigEndianBytes(packet.getByteBuffer());

    assertThat(slice(bigEndian, 0, header.length)).isEqualTo(header);
    assertThat(slice(bigEndian, header.length, MAT_START_CODE.length)).isEqualTo(MAT_START_CODE);
    int middleOffset = header.length + MAT_START_CODE.length + PAYLOAD_SECTION_BYTES;
    assertThat(slice(bigEndian, middleOffset, MAT_MIDDLE_CODE.length)).isEqualTo(MAT_MIDDLE_CODE);
    int endOffset = middleOffset + MAT_MIDDLE_CODE.length + PAYLOAD_SECTION_BYTES;
    byte[] matEndOnly = slice(MAT_END_CODE, 0, 16);
    assertThat(slice(bigEndian, endOffset, matEndOnly.length)).isEqualTo(matEndOnly);
    assertThat(slice(bigEndian, endOffset + matEndOnly.length, footer.length)).isEqualTo(footer);
  }

  @Test
  public void appendByteBuffer_withinFirstPayload_countsHeaderAndStartCodeOnFirstWriteOnly() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    ByteBuffer first = createPatternBuffer(100, (byte) 0x10);
    ByteBuffer second = createPatternBuffer(50, (byte) 0x40);

    int firstBytes = packet.append(first);
    int secondBytes = packet.append(second);

    assertThat(firstBytes).isEqualTo(IEC61937_HEADER.length + MAT_START_CODE.length + 100);
    assertThat(secondBytes).isEqualTo(50);
    assertThat(first.hasRemaining()).isFalse();
    assertThat(second.hasRemaining()).isFalse();
    assertThat(packet.isEmpty()).isFalse();
    assertThat(packet.hasRemaining()).isTrue();
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES - 150);
  }

  @Test
  public void appendByteBuffer_bigAndLittleEndianInputs_produceIdenticalPacketBytes() {
    byte[] pattern = new byte[] {0x12, 0x34, 0x56, 0x78, (byte) 0x9A, (byte) 0xBC};
    MatPacket bigEndianPacket = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    MatPacket littleEndianPacket = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);

    ByteBuffer bigEndianInput = ByteBuffer.wrap(pattern).order(ByteOrder.BIG_ENDIAN);
    ByteBuffer littleEndianInput = ByteBuffer.wrap(pattern).order(ByteOrder.LITTLE_ENDIAN);

    bigEndianPacket.append(bigEndianInput);
    littleEndianPacket.append(littleEndianInput);
    fillWithZeroPadding(bigEndianPacket);
    fillWithZeroPadding(littleEndianPacket);

    byte[] bigEndianOutput = toBigEndianBytes(bigEndianPacket.getByteBuffer());
    byte[] littleEndianOutput = toBigEndianBytes(littleEndianPacket.getByteBuffer());
    assertThat(littleEndianOutput).isEqualTo(bigEndianOutput);
    assertThat(slice(bigEndianOutput, MAT_FIRST_DATA_OFFSET, pattern.length)).isEqualTo(pattern);
  }

  @Test
  public void appendByteBuffer_crossingMiddleCodeBoundary_countsMiddleCodeAndPreservesData() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    padExact(packet, PAYLOAD_SECTION_BYTES - 4);
    byte[] straddling = new byte[] {0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A};

    int bytesUsed = packet.append(ByteBuffer.wrap(straddling));

    assertThat(bytesUsed).isEqualTo(straddling.length + MAT_MIDDLE_CODE.length);
    assertThat(packet.remaining()).isEqualTo(PAYLOAD_SECTION_BYTES - 6);

    fillWithZeroPadding(packet);
    byte[] full = toBigEndianBytes(packet.getByteBuffer());
    assertThat(slice(full, MAT_MIDDLE_CODE_OFFSET - 4, 4)).isEqualTo(slice(straddling, 0, 4));
    assertThat(slice(full, MAT_MIDDLE_CODE_OFFSET, MAT_MIDDLE_CODE.length))
        .isEqualTo(MAT_MIDDLE_CODE);
    assertThat(slice(full, MAT_MIDDLE_CODE_OFFSET + MAT_MIDDLE_CODE.length, 6))
        .isEqualTo(slice(straddling, 4, 6));
  }

  @Test
  public void appendByteBuffer_exactPayloadSectionBoundaries_countsAllStructuralBytes() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);

    int firstHalfBytes = packet.append(createPatternBuffer(PAYLOAD_SECTION_BYTES, (byte) 0x22));
    int secondHalfBytes = packet.append(createPatternBuffer(PAYLOAD_SECTION_BYTES, (byte) 0x33));

    assertThat(firstHalfBytes)
        .isEqualTo(
            IEC61937_HEADER.length
                + MAT_START_CODE.length
                + PAYLOAD_SECTION_BYTES
                + MAT_MIDDLE_CODE.length);
    assertThat(secondHalfBytes).isEqualTo(PAYLOAD_SECTION_BYTES + MAT_END_CODE.length);
    assertThat(firstHalfBytes + secondHalfBytes).isEqualTo(IEC61937_MAT_FRAME_SIZE);
    assertThat(packet.hasRemaining()).isFalse();
    assertThat(packet.remaining()).isEqualTo(0);
  }

  @Test
  public void appendByteBuffer_largerThanCapacity_fillsPacketAndLeavesRemainderInBuffer() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    ByteBuffer oversized = createPatternBuffer(TOTAL_PAYLOAD_BYTES + 24, (byte) 0x5A);

    int bytesUsed = packet.append(oversized);

    assertThat(bytesUsed).isEqualTo(IEC61937_MAT_FRAME_SIZE);
    assertThat(oversized.position()).isEqualTo(TOTAL_PAYLOAD_BYTES);
    assertThat(oversized.remaining()).isEqualTo(24);
    assertThat(packet.hasRemaining()).isFalse();
    assertThat(packet.remaining()).isEqualTo(0);

    // Further appends to a full packet consume nothing.
    assertThat(packet.append(oversized)).isEqualTo(0);
    assertThat(oversized.remaining()).isEqualTo(24);
  }

  @Test
  public void appendShortBuffer_emptyBuffer_returnsZeroAndKeepsPacketEmpty() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    ShortBuffer empty = ByteBuffer.allocate(0).asShortBuffer();

    assertThat(packet.append(empty)).isEqualTo(0);
    assertThat(packet.isEmpty()).isTrue();
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES);
  }

  @Test
  public void pad_capsAtZeroBufferSizePerCallAndWritesZerosWithIntactStructure() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);

    int firstPad = packet.pad(40_000);
    assertThat(firstPad)
        .isEqualTo(IEC61937_HEADER.length + MAT_START_CODE.length + ZERO_BUFFER_BYTES);
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES - ZERO_BUFFER_BYTES);

    int secondPad = packet.pad(40_000);
    assertThat(secondPad).isEqualTo(ZERO_BUFFER_BYTES);
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES - 2 * ZERO_BUFFER_BYTES);

    // Third call finishes the first payload section, crosses the middle code, and enters the second.
    int thirdPad = packet.pad(40_000);
    assertThat(thirdPad).isEqualTo(ZERO_BUFFER_BYTES + MAT_MIDDLE_CODE.length);
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES - 3 * ZERO_BUFFER_BYTES);

    int totalBytes = firstPad + secondPad + thirdPad;
    while (packet.hasRemaining()) {
      totalBytes += packet.pad(packet.remaining());
    }
    assertThat(totalBytes).isEqualTo(IEC61937_MAT_FRAME_SIZE);
    assertThat(packet.hasRemaining()).isFalse();

    byte[] full = toBigEndianBytes(packet.getByteBuffer());
    assertThat(full).hasLength(IEC61937_MAT_FRAME_SIZE);
    assertThat(slice(full, 0, IEC61937_TRUEHD_PREAMBLE.length)).isEqualTo(IEC61937_TRUEHD_PREAMBLE);
    assertThat(slice(full, MAT_START_CODE_OFFSET, MAT_START_CODE.length)).isEqualTo(MAT_START_CODE);
    assertThat(slice(full, MAT_FIRST_DATA_OFFSET, PAYLOAD_SECTION_BYTES))
        .isEqualTo(new byte[PAYLOAD_SECTION_BYTES]);
    assertThat(slice(full, MAT_MIDDLE_CODE_OFFSET, MAT_MIDDLE_CODE.length))
        .isEqualTo(MAT_MIDDLE_CODE);
    assertThat(slice(full, MAT_MIDDLE_CODE_OFFSET + MAT_MIDDLE_CODE.length, PAYLOAD_SECTION_BYTES))
        .isEqualTo(new byte[PAYLOAD_SECTION_BYTES]);
    assertThat(slice(full, MAT_END_CODE_OFFSET, MAT_END_CODE.length)).isEqualTo(MAT_END_CODE);
  }

  @Test
  public void pad_oddByteCount_roundsDownToEvenNumberOfBytes() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);

    assertThat(packet.pad(0)).isEqualTo(0);
    assertThat(packet.pad(1)).isEqualTo(0);
    assertThat(packet.isEmpty()).isTrue();

    int bytesUsed = packet.pad(11);

    assertThat(bytesUsed).isEqualTo(IEC61937_HEADER.length + MAT_START_CODE.length + 10);
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES - 10);
  }

  @Test
  public void getByteBuffer_whenIncomplete_throwsIllegalStateException() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    assertThrows(IllegalStateException.class, packet::getByteBuffer);

    packet.pad(100);
    assertThrows(IllegalStateException.class, packet::getByteBuffer);

    // Fill past the middle code into the second payload, leaving 2 bytes remaining.
    padExact(packet, TOTAL_PAYLOAD_BYTES - 102);
    assertThat(packet.remaining()).isEqualTo(2);
    assertThrows(IllegalStateException.class, packet::getByteBuffer);
  }

  @Test
  public void getByteBuffer_whenFull_returnsReadOnlyDirectNativeOrderBufferAndPreservesPosition() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    fillWithZeroPadding(packet);

    ByteBuffer full = packet.getByteBuffer();
    assertThat(full.isReadOnly()).isTrue();
    assertThat(full.isDirect()).isTrue();
    assertThat(full.order()).isEqualTo(ByteOrder.nativeOrder());
    assertThat(full.limit()).isEqualTo(IEC61937_MAT_FRAME_SIZE);
    assertThat(full.position()).isEqualTo(0);

    // Position is preserved across calls until clear().
    full.position(1024);
    assertThat(packet.getByteBuffer().position()).isEqualTo(1024);
  }

  @Test
  public void setAndGetPtsUs_andClear_resetsStateForReuse() {
    MatPacket packet = new MatPacket(IEC61937_HEADER, IEC61937_FOOTER);
    packet.setPtsUs(1_234_567L);
    assertThat(packet.getPtsUs()).isEqualTo(1_234_567L);

    packet.append(createPatternBuffer(TOTAL_PAYLOAD_BYTES, (byte) 0x44));
    ByteBuffer firstRead = packet.getByteBuffer();
    firstRead.position(firstRead.limit());

    packet.clear();
    assertThat(packet.isEmpty()).isTrue();
    assertThat(packet.hasRemaining()).isTrue();
    assertThat(packet.remaining()).isEqualTo(TOTAL_PAYLOAD_BYTES);
    assertThat(packet.getPtsUs()).isEqualTo(C.TIME_UNSET);
    assertThrows(IllegalStateException.class, packet::getByteBuffer);

    // Reuse with new payload and verify position reset and structural codes remain intact.
    byte[] secondPayload = new byte[64];
    Arrays.fill(secondPayload, (byte) 0x66);
    packet.append(ByteBuffer.wrap(secondPayload));
    fillWithZeroPadding(packet);

    ByteBuffer reusedBuffer = packet.getByteBuffer();
    assertThat(reusedBuffer.position()).isEqualTo(0);
    byte[] reused = toBigEndianBytes(reusedBuffer);
    assertThat(slice(reused, 0, IEC61937_TRUEHD_PREAMBLE.length))
        .isEqualTo(IEC61937_TRUEHD_PREAMBLE);
    assertThat(slice(reused, MAT_FIRST_DATA_OFFSET, secondPayload.length)).isEqualTo(secondPayload);
    assertThat(slice(reused, MAT_END_CODE_OFFSET, MAT_END_CODE.length)).isEqualTo(MAT_END_CODE);
  }

  @Test
  public void slice_slicesFromCurrentPositionAndPreservesOriginalLimit() {
    ShortBuffer source = ShortBuffer.allocate(20);
    for (short i = 0; i < 20; i++) {
      source.put(i, i);
    }
    source.position(5);
    source.limit(18);

    ShortBuffer sliced = MatPacket.slice(source, 6);

    assertThat(source.position()).isEqualTo(5);
    assertThat(source.limit()).isEqualTo(18);
    assertThat(sliced.capacity()).isEqualTo(6);
    assertThat(sliced.remaining()).isEqualTo(6);
    for (int i = 0; i < 6; i++) {
      assertThat(sliced.get(i)).isEqualTo((short) (5 + i));
    }
  }

  private static ByteBuffer createPatternBuffer(int length, byte value) {
    byte[] bytes = new byte[length];
    Arrays.fill(bytes, value);
    return ByteBuffer.wrap(bytes);
  }

  private static void padExact(MatPacket packet, int payloadBytes) {
    int targetRemaining = packet.remaining() - payloadBytes;
    while (packet.remaining() > targetRemaining) {
      packet.pad(packet.remaining() - targetRemaining);
    }
  }

  private static void fillWithZeroPadding(MatPacket packet) {
    while (packet.hasRemaining()) {
      packet.pad(packet.remaining());
    }
  }
}
