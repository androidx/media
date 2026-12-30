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

import static androidx.media3.test.utils.TestUtil.createByteArray;
import static com.google.common.truth.Truth.assertThat;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.Bytes;
import java.nio.ByteBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Tests for {@link H264TrailingParameterSetRemover}. */
@RunWith(AndroidJUnit4.class)
public final class H264TrailingParameterSetRemoverTest {

  private static final byte[] SPS = createByteArray(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0xAC);
  private static final byte[] OTHER_SPS = createByteArray(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x29, 0xAC);
  private static final byte[] PPS = createByteArray(0, 0, 0, 1, 0x68, 0xEB, 0xE3, 0xCB, 0x22, 0xC0);
  private static final byte[] PPS_SHORT_START_CODE =
      createByteArray(0, 0, 1, 0x68, 0xEB, 0xE3, 0xCB, 0x22, 0xC0);
  private static final byte[] OTHER_PPS = createByteArray(0, 0, 0, 1, 0x68, 0xEB, 0xEC, 0xB2, 0x2C);
  private static final byte[] PPS_ID_1 = createByteArray(0, 0, 0, 1, 0x68, 0x5B, 0xE3, 0xCB);
  private static final byte[] SEI = createByteArray(0, 0, 0, 1, 0x06, 0x05, 0x01, 0xAA, 0x80);
  private static final byte[] SLICE = createByteArray(0, 0, 0, 1, 0x41, 0x9A, 0x24, 0x6C);
  private static final byte[] END_OF_SEQUENCE = createByteArray(0, 0, 0, 1, 0x0A);
  private static final ImmutableList<byte[]> INITIALIZATION_DATA = ImmutableList.of(SPS, PPS);

  private final H264TrailingParameterSetRemover remover = new H264TrailingParameterSetRemover();

  @Test
  public void processSample_withTrailingPps_removesPps() {
    assertThat(process(SEI, SLICE, PPS)).isEqualTo(Bytes.concat(SEI, SLICE));
  }

  @Test
  public void processSample_withTrailingSpsAndPps_removesBoth() {
    assertThat(process(SLICE, SLICE, SPS, PPS)).isEqualTo(Bytes.concat(SLICE, SLICE));
  }

  @Test
  public void processSample_withRepeatedTrailingParameterSets_removesAll() {
    assertThat(process(SLICE, SPS, PPS, SPS, PPS)).isEqualTo(SLICE);
  }

  @Test
  public void processSample_withMixedStartCodeLengths_removesPps() {
    assertThat(process(SLICE, SPS, PPS_SHORT_START_CODE)).isEqualTo(SLICE);
  }

  @Test
  public void processSample_withZerosAfterTrailingPps_removesPps() {
    assertThat(process(SLICE, PPS, new byte[3])).isEqualTo(SLICE);
  }

  @Test
  public void processSample_withParameterSetsBeforeAndAfterSlice_removesOnlyTrailing() {
    assertThat(process(SPS, PPS, SLICE, PPS)).isEqualTo(Bytes.concat(SPS, PPS, SLICE));
  }

  @Test
  public void processSample_withDuplicateInitializationData_removesTrailing() {
    ByteBuffer sample = buffer(SLICE, SPS, PPS);

    remover.processSample(sample, ImmutableList.of(SPS, PPS, SPS, PPS_SHORT_START_CODE));

    assertThat(getRemaining(sample)).isEqualTo(SLICE);
  }

  @Test
  public void processSample_withConflictingPpsInInitializationData_doesNotModifySample() {
    ByteBuffer sample = buffer(SLICE, PPS);

    remover.processSample(sample, ImmutableList.of(SPS, PPS, OTHER_PPS));

    assertThat(getRemaining(sample)).isEqualTo(Bytes.concat(SLICE, PPS));
  }

  @Test
  public void processSample_withConflictingSpsInInitializationData_doesNotModifySample() {
    ByteBuffer sample = buffer(SLICE, SPS);

    remover.processSample(sample, ImmutableList.of(OTHER_SPS, SPS, PPS));

    assertThat(getRemaining(sample)).isEqualTo(Bytes.concat(SLICE, SPS));
  }

  @Test
  public void processSample_withMultiplePpsIdsInInitializationData_doesNotModifySample() {
    ByteBuffer sample = buffer(SLICE, PPS_ID_1, PPS);

    remover.processSample(sample, ImmutableList.of(SPS, PPS, PPS_ID_1));

    assertThat(getRemaining(sample)).isEqualTo(Bytes.concat(SLICE, PPS_ID_1, PPS));
  }

  @Test
  public void processSample_withoutTrailingParameterSets_doesNotModifySample() {
    assertUnmodified(SPS, PPS, SLICE);
  }

  @Test
  public void processSample_withoutSlice_doesNotModifySample() {
    assertUnmodified(SPS, PPS);
  }

  @Test
  public void processSample_withOtherNalUnitAfterPps_doesNotModifySample() {
    assertUnmodified(SLICE, PPS, END_OF_SEQUENCE);
  }

  @Test
  public void processSample_withTruncatedStartCodeAfterPps_doesNotModifySample() {
    assertUnmodified(SLICE, PPS, new byte[] {0, 0, 1});
  }

  @Test
  public void processSample_withPpsBytesButNoStartCode_doesNotModifySample() {
    assertUnmodified(SLICE, createByteArray(0x68, 0xEB, 0xE3, 0xCB, 0x22, 0xC0));
  }

  @Test
  public void processSample_withEmptySample_doesNotModifySample() {
    assertUnmodified();
  }

  @Test
  public void processSample_withDifferentTrailingPps_doesNotModifySample() {
    assertUnmodified(SLICE, OTHER_PPS);
  }

  @Test
  public void processSample_withDifferentAndMatchingTrailingPps_doesNotModifySample() {
    assertUnmodified(SLICE, PPS, OTHER_PPS, PPS);
  }

  @Test
  public void processSample_withDifferentPpsBeforeSlice_doesNotRemoveTrailingPps() {
    assertUnmodified(OTHER_PPS, SLICE, PPS);
  }

  @Test
  public void processSample_afterPpsChange_doesNotRemovePpsThatRestoresOriginal() {
    assertUnmodified(SLICE, OTHER_PPS);
    assertUnmodified(SLICE);
    assertUnmodified(SLICE, PPS);
    assertUnmodified(SLICE, PPS);
  }

  @Test
  public void processSample_afterSpsChange_doesNotRemoveSpsThatRestoresOriginal() {
    assertUnmodified(OTHER_SPS, PPS, SLICE);
    assertUnmodified(SLICE);
    assertUnmodified(SLICE, SPS, PPS);
  }

  @Test
  public void processSample_afterUnreadableSample_doesNotModifySample() {
    remover.onUnreadableSample();

    assertUnmodified(SLICE, PPS);
  }

  @Test
  public void processSample_withUnusableInitializationData_doesNotModifySample() {
    ImmutableList<ImmutableList<byte[]>> unusableInitializationData =
        ImmutableList.of(
            ImmutableList.of(),
            ImmutableList.of(new byte[0]),
            ImmutableList.of(new byte[] {0, 0, 1}),
            ImmutableList.of(Bytes.concat(SPS, PPS)));
    for (ImmutableList<byte[]> initializationData : unusableInitializationData) {
      ByteBuffer sample = buffer(SLICE, PPS);

      new H264TrailingParameterSetRemover().processSample(sample, initializationData);

      assertThat(getRemaining(sample)).isEqualTo(Bytes.concat(SLICE, PPS));
    }
  }

  @Test
  public void processSample_withDirectBufferAndRestrictedRange_removesPpsWithinRange() {
    byte[] data = Bytes.concat(new byte[] {1, 2, 3}, SLICE, PPS, SLICE);
    ByteBuffer sample = ByteBuffer.allocateDirect(data.length);
    sample.put(data);
    sample.position(3);
    sample.limit(3 + SLICE.length + PPS.length);

    remover.processSample(sample, INITIALIZATION_DATA);

    assertThat(sample.position()).isEqualTo(3);
    assertThat(getRemaining(sample)).isEqualTo(SLICE);
  }

  private void assertUnmodified(byte[]... nalUnits) {
    assertThat(process(nalUnits)).isEqualTo(Bytes.concat(nalUnits));
  }

  private byte[] process(byte[]... nalUnits) {
    ByteBuffer sample = buffer(nalUnits);
    remover.processSample(sample, INITIALIZATION_DATA);
    return getRemaining(sample);
  }

  private static ByteBuffer buffer(byte[]... nalUnits) {
    return ByteBuffer.wrap(Bytes.concat(nalUnits));
  }

  private static byte[] getRemaining(ByteBuffer buffer) {
    byte[] data = new byte[buffer.remaining()];
    buffer.duplicate().get(data);
    return data;
  }
}
