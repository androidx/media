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
package androidx.media3.extractor.ts;

import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.C;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit test for {@link TsDurationReader}. */
@RunWith(AndroidJUnit4.class)
public final class TsDurationReaderTest {

  private TsDurationReader tsDurationReader;
  private PositionHolder seekPositionHolder;

  @Before
  public void setUp() {
    tsDurationReader = new TsDurationReader(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES);
    seekPositionHolder = new PositionHolder();
  }

  @Test
  public void isDurationReadPending_returnFalseByDefault() {
    assertThat(tsDurationReader.isDurationReadFinished()).isFalse();
  }

  @Test
  public void readDuration_returnsCorrectDuration() throws IOException, InterruptedException {
    FakeExtractorInput input =
        new FakeExtractorInput.Builder()
            .setData(
                TestUtil.getByteArray(
                    ApplicationProvider.getApplicationContext(), "media/ts/bbb_2500ms.ts"))
            .setSimulateIOErrors(false)
            .setSimulateUnknownLength(false)
            .setSimulatePartialReads(false)
            .build();

    while (!tsDurationReader.isDurationReadFinished()) {
      int result = tsDurationReader.readDuration(input, seekPositionHolder, /* pcrPid= */ 256);
      if (result == Extractor.RESULT_END_OF_INPUT) {
        break;
      }
      if (result == Extractor.RESULT_SEEK) {
        input.setPosition((int) seekPositionHolder.position);
      }
    }
    assertThat(tsDurationReader.getDurationUs() / 1000).isEqualTo(2500);
  }

  @Test
  public void readDuration_midStream_returnsCorrectDuration() throws IOException {
    FakeExtractorInput input =
        new FakeExtractorInput.Builder()
            .setData(
                TestUtil.getByteArray(
                    ApplicationProvider.getApplicationContext(), "media/ts/bbb_2500ms.ts"))
            .setSimulateIOErrors(false)
            .setSimulateUnknownLength(false)
            .setSimulatePartialReads(false)
            .build();

    input.setPosition(1234);
    while (!tsDurationReader.isDurationReadFinished()) {
      int result = tsDurationReader.readDuration(input, seekPositionHolder, /* pcrPid= */ 256);
      if (result == Extractor.RESULT_END_OF_INPUT) {
        break;
      }
      if (result == Extractor.RESULT_SEEK) {
        input.setPosition((int) seekPositionHolder.position);
      }
    }
    assertThat(tsDurationReader.getDurationUs() / 1000).isEqualTo(2500);
  }

  @Test
  public void readDuration_firstPcrBeyondFirstSearchWindow_returnsCorrectDuration()
      throws IOException {
    // The first PCR is more than TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES into the stream.
    int leadingPacketCount =
        2 * TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES / TsExtractor.TS_PACKET_SIZE;
    FakeExtractorInput input = createInputWithLeadingNullPackets(leadingPacketCount);

    readDurationUntilFinished(input, /* pcrPid= */ 256);

    assertThat(tsDurationReader.getDurationUs() / 1000).isEqualTo(2500);
  }

  @Test
  public void readDuration_firstPcrStraddlesSearchWindowBoundary_returnsCorrectDuration()
      throws IOException {
    // The first PCR packet in bbb_2500ms.ts starts at byte 564. With 69 packets prepended it starts
    // at byte 13536, so a search window of 13544 bytes ends 8 bytes into it and cuts the PCR in
    // half. The next PCR is much later, so the PCR is only found if consecutive windows overlap.
    FakeExtractorInput input = createInputWithLeadingNullPackets(/* packetCount= */ 69);
    tsDurationReader = new TsDurationReader(/* timestampSearchBytes= */ 13544);

    readDurationUntilFinished(input, /* pcrPid= */ 256);

    assertThat(tsDurationReader.getDurationUs() / 1000).isEqualTo(2500);
  }

  @Test
  public void readDuration_firstPcrBeyondMaxSearchRange_finishesWithUnsetDuration()
      throws IOException {
    // The search for the first PCR is bounded, so a PCR 9 windows into the stream isn't found.
    int leadingPacketCount =
        9 * TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES / TsExtractor.TS_PACKET_SIZE;
    FakeExtractorInput input = createInputWithLeadingNullPackets(leadingPacketCount);

    readDurationUntilFinished(input, /* pcrPid= */ 256);

    assertThat(tsDurationReader.isDurationReadFinished()).isTrue();
    assertThat(tsDurationReader.getDurationUs()).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void readDuration_pcrPidNeverPresent_finishesWithUnsetDuration() throws IOException {
    FakeExtractorInput input = createInputWithLeadingNullPackets(/* packetCount= */ 0);

    readDurationUntilFinished(input, /* pcrPid= */ 300);

    assertThat(tsDurationReader.isDurationReadFinished()).isTrue();
    assertThat(tsDurationReader.getDurationUs()).isEqualTo(C.TIME_UNSET);
  }

  private void readDurationUntilFinished(FakeExtractorInput input, int pcrPid) throws IOException {
    // Bound the number of calls so a reader that never finishes fails the test instead of hanging.
    for (int i = 0; i < 10_000 && !tsDurationReader.isDurationReadFinished(); i++) {
      int result = tsDurationReader.readDuration(input, seekPositionHolder, pcrPid);
      if (result == Extractor.RESULT_END_OF_INPUT) {
        break;
      }
      if (result == Extractor.RESULT_SEEK) {
        input.setPosition((int) seekPositionHolder.position);
      }
    }
  }

  /**
   * Returns an input with {@code packetCount} TS null packets prepended to {@code
   * media/ts/bbb_2500ms.ts}, which delays the first PCR (on PID 256) by that many packets.
   */
  private static FakeExtractorInput createInputWithLeadingNullPackets(int packetCount)
      throws IOException {
    byte[] content =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), "media/ts/bbb_2500ms.ts");
    byte[] nullPacket = new byte[TsExtractor.TS_PACKET_SIZE];
    Arrays.fill(nullPacket, (byte) 0xFF);
    nullPacket[0] = TsExtractor.TS_SYNC_BYTE;
    nullPacket[1] = 0x1F; // PID 0x1FFF (null packet), no error or payload start indicator.
    nullPacket[2] = (byte) 0xFF;
    nullPacket[3] = 0x10; // Payload only, continuity counter 0.
    byte[] data = new byte[packetCount * TsExtractor.TS_PACKET_SIZE + content.length];
    for (int i = 0; i < packetCount; i++) {
      System.arraycopy(
          nullPacket, 0, data, i * TsExtractor.TS_PACKET_SIZE, TsExtractor.TS_PACKET_SIZE);
    }
    System.arraycopy(content, 0, data, packetCount * TsExtractor.TS_PACKET_SIZE, content.length);
    return new FakeExtractorInput.Builder()
        .setData(data)
        .setSimulateIOErrors(false)
        .setSimulateUnknownLength(false)
        .setSimulatePartialReads(false)
        .build();
  }
}
