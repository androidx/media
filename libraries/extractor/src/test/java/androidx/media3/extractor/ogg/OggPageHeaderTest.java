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
package androidx.media3.extractor.ogg;

import static androidx.media3.test.utils.TestUtil.getByteArray;
import static com.google.common.truth.Truth.assertThat;
import static java.lang.Math.min;

import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorInput.SimulatedIOException;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.primitives.Bytes;
import java.io.IOException;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit test for {@link OggPageHeader}. */
@RunWith(AndroidJUnit4.class)
public final class OggPageHeaderTest {

  private final Random random;

  public OggPageHeaderTest() {
    this.random = new Random(/* seed= */ 0);
  }

  @Test
  public void skipToNextPage_success() throws Exception {
    FakeExtractorInput input =
        createInput(
            Bytes.concat(
                TestUtil.buildTestData(20, random),
                new byte[] {'O', 'g', 'g', 'S'},
                TestUtil.buildTestData(20, random)),
            /* simulateUnknownLength= */ false);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> oggHeader.skipToNextPage(input));

    assertThat(result).isTrue();
    assertThat(input.getPosition()).isEqualTo(20);
  }

  @Test
  public void skipToNextPage_noPage_returnsFalse() throws Exception {
    FakeExtractorInput input =
        createInput(
            Bytes.concat(TestUtil.buildTestData(20, random)), /* simulateUnknownLength= */ false);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> oggHeader.skipToNextPage(input));

    assertThat(result).isFalse();
    assertThat(input.getPosition()).isEqualTo(20);
  }

  @Test
  public void skipToNextPage_respectsLimit() throws Exception {
    FakeExtractorInput input =
        createInput(
            Bytes.concat(
                TestUtil.buildTestData(20, random),
                new byte[] {'O', 'g', 'g', 'S'},
                TestUtil.buildTestData(20, random)),
            /* simulateUnknownLength= */ false);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> oggHeader.skipToNextPage(input, 10));

    assertThat(result).isFalse();
    assertThat(input.getPosition()).isEqualTo(10);
  }

  @Test
  public void skipToNextPage_patternBeyondFirstChunk_findsPattern() throws Exception {
    int patternOffset = OggPageHeader.MAX_SEGMENT_COUNT * 2 + 37;
    FakeExtractorInput input =
        createInput(
            Bytes.concat(new byte[patternOffset], new byte[] {'O', 'g', 'g', 'S'}, new byte[20]),
            /* simulateUnknownLength= */ false);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> oggHeader.skipToNextPage(input));

    assertThat(result).isTrue();
    assertThat(input.getPosition()).isEqualTo(patternOffset);
    assertThat(input.getPeekPosition()).isEqualTo(patternOffset);
  }

  // Exercises capture patterns starting at every overlap offset across the 255-byte chunk boundary,
  // including a false 'Ogg' prefix immediately before the real pattern.
  @Test
  public void skipToNextPage_patternStraddlingChunkBoundary_findsPattern() throws Exception {
    for (int offset = OggPageHeader.MAX_SEGMENT_COUNT - 4;
        offset <= OggPageHeader.MAX_SEGMENT_COUNT;
        offset++) {
      byte[] prefix = new byte[offset];
      prefix[offset - 3] = 'O';
      prefix[offset - 2] = 'g';
      prefix[offset - 1] = 'g';
      FakeExtractorInput input =
          createInput(
              Bytes.concat(prefix, new byte[] {'O', 'g', 'g', 'S'}, new byte[10]),
              /* simulateUnknownLength= */ false);
      OggPageHeader oggHeader = new OggPageHeader();

      boolean result = retrySimulatedIOException(() -> oggHeader.skipToNextPage(input));

      assertThat(result).isTrue();
      assertThat(input.getPosition()).isEqualTo(offset);
      assertThat(input.getPeekPosition()).isEqualTo(offset);
    }
  }

  @Test
  public void skipToNextPage_patternEndingAtLimit_returnsFalse() throws Exception {
    int patternOffset = OggPageHeader.MAX_SEGMENT_COUNT + 10;
    FakeExtractorInput input =
        createInput(
            Bytes.concat(new byte[patternOffset], new byte[] {'O', 'g', 'g', 'S'}, new byte[10]),
            /* simulateUnknownLength= */ false);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result =
        retrySimulatedIOException(
            () -> oggHeader.skipToNextPage(input, /* limit= */ patternOffset + 4));

    assertThat(result).isFalse();
    assertThat(input.getPosition()).isEqualTo(patternOffset + 4);
    assertThat(input.getPeekPosition()).isEqualTo(patternOffset + 4);
  }

  @Test
  public void skipToNextPage_patternJustBeforeLimit_findsPattern() throws Exception {
    int patternOffset = OggPageHeader.MAX_SEGMENT_COUNT + 10;
    FakeExtractorInput input =
        createInput(
            Bytes.concat(new byte[patternOffset], new byte[] {'O', 'g', 'g', 'S'}, new byte[10]),
            /* simulateUnknownLength= */ false);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result =
        retrySimulatedIOException(
            () -> oggHeader.skipToNextPage(input, /* limit= */ patternOffset + 5));

    assertThat(result).isTrue();
    assertThat(input.getPosition()).isEqualTo(patternOffset);
    assertThat(input.getPeekPosition()).isEqualTo(patternOffset);
  }

  @Test
  public void skipToNextPage_largeGap_readsInChunks() throws Exception {
    int gapLength = 4096;
    byte[] data = Bytes.concat(new byte[gapLength], new byte[] {'O', 'g', 'g', 'S'}, new byte[20]);
    AtomicInteger readCount = new AtomicInteger();
    DataReader countingReader =
        new DataReader() {
          private int position;

          @Override
          public int read(byte[] buffer, int offset, int length) {
            readCount.incrementAndGet();
            if (position >= data.length) {
              return C.RESULT_END_OF_INPUT;
            }
            int bytesToRead = min(length, data.length - position);
            System.arraycopy(data, position, buffer, offset, bytesToRead);
            position += bytesToRead;
            return bytesToRead;
          }
        };
    DefaultExtractorInput input =
        new DefaultExtractorInput(countingReader, /* position= */ 0, data.length);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result = oggHeader.skipToNextPage(input);

    assertThat(result).isTrue();
    assertThat(input.getPosition()).isEqualTo(gapLength);
    assertThat(input.getPeekPosition()).isEqualTo(gapLength);
    assertThat(readCount.get()).isAtMost(gapLength / (OggPageHeader.MAX_SEGMENT_COUNT - 3) + 2);
  }

  @Test
  public void skipToNextPage_patternAtStart_doesNotReadPastPattern() throws Exception {
    byte[] pattern = new byte[] {'O', 'g', 'g', 'S'};
    AtomicInteger readCount = new AtomicInteger();
    DataReader singleChunkReader =
        (buffer, offset, length) -> {
          if (readCount.incrementAndGet() > 1) {
            throw new AssertionError("Unexpected extra read when capture pattern already peeked");
          }
          int bytesToRead = min(length, pattern.length);
          System.arraycopy(pattern, 0, buffer, offset, bytesToRead);
          return bytesToRead;
        };
    DefaultExtractorInput input =
        new DefaultExtractorInput(singleChunkReader, /* position= */ 0, C.LENGTH_UNSET);
    OggPageHeader oggHeader = new OggPageHeader();

    boolean result = oggHeader.skipToNextPage(input);

    assertThat(result).isTrue();
    assertThat(input.getPosition()).isEqualTo(0);
    assertThat(input.getPeekPosition()).isEqualTo(0);
    assertThat(readCount.get()).isEqualTo(1);
  }

  @Test
  public void populatePageHeader_success() throws Exception {
    byte[] data =
        getByteArray(ApplicationProvider.getApplicationContext(), "media/ogg/page_header");

    FakeExtractorInput input = createInput(data, /* simulateUnknownLength= */ true);
    OggPageHeader header = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> header.populate(input, /* quiet= */ false));

    assertThat(result).isTrue();
    assertThat(header.type).isEqualTo(0x01);
    assertThat(header.headerSize).isEqualTo(27 + 2);
    assertThat(header.bodySize).isEqualTo(4);
    assertThat(header.pageSegmentCount).isEqualTo(2);
    assertThat(header.granulePosition).isEqualTo(123456);
    assertThat(header.pageSequenceNumber).isEqualTo(4);
    assertThat(header.streamSerialNumber).isEqualTo(0x1000);
    assertThat(header.pageChecksum).isEqualTo(0x100000);
    assertThat(header.revision).isEqualTo(0);
  }

  @Test
  public void populatePageHeader_withLessThan27Bytes_returnFalseWithoutException()
      throws Exception {
    FakeExtractorInput input =
        createInput(TestUtil.createByteArray(2, 2), /* simulateUnknownLength= */ false);
    OggPageHeader header = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> header.populate(input, /* quiet= */ true));

    assertThat(result).isFalse();
  }

  @Test
  public void populatePageHeader_withNotOgg_returnFalseWithoutException() throws Exception {
    byte[] data =
        getByteArray(ApplicationProvider.getApplicationContext(), "media/ogg/page_header");
    // change from 'O' to 'o'
    data[0] = 'o';
    FakeExtractorInput input = createInput(data, /* simulateUnknownLength= */ false);
    OggPageHeader header = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> header.populate(input, /* quiet= */ true));

    assertThat(result).isFalse();
  }

  @Test
  public void populatePageHeader_withWrongRevision_returnFalseWithoutException() throws Exception {
    byte[] data =
        getByteArray(ApplicationProvider.getApplicationContext(), "media/ogg/page_header");
    // change revision from 0 to 1
    data[4] = 0x01;
    FakeExtractorInput input = createInput(data, /* simulateUnknownLength= */ false);
    OggPageHeader header = new OggPageHeader();

    boolean result = retrySimulatedIOException(() -> header.populate(input, /* quiet= */ true));

    assertThat(result).isFalse();
  }

  private static FakeExtractorInput createInput(byte[] data, boolean simulateUnknownLength) {
    return new FakeExtractorInput.Builder()
        .setData(data)
        .setSimulateIOErrors(true)
        .setSimulateUnknownLength(simulateUnknownLength)
        .setSimulatePartialReads(true)
        .build();
  }

  private static <T> T retrySimulatedIOException(ThrowingSupplier<T, IOException> supplier)
      throws IOException {
    while (true) {
      try {
        return supplier.get();
      } catch (SimulatedIOException e) {
        // ignored
      }
    }
  }

  private interface ThrowingSupplier<S, E extends Throwable> {
    S get() throws E;
  }
}
