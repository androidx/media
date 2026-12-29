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
package androidx.media3.extractor.mp4;

import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link TrackSampleTable}. */
@RunWith(AndroidJUnit4.class)
public final class TrackSampleTableTest {

  @Test
  public void getIndexOfLaterOrEqualSynchronizationSample_onlySyncPastLast_returnsUnset() {
    TrackSampleTable sampleTable =
        createSampleTable(
            /* timestampsUs= */ new long[] {100, 200, 300},
            /* syncSampleIndices= */ new int[0],
            /* hasOnlySyncSamples= */ true);

    int index = sampleTable.getIndexOfLaterOrEqualSynchronizationSample(/* timeUs= */ 301);

    assertThat(index).isEqualTo(C.INDEX_UNSET);
  }

  @Test
  public void getIndexOfLaterOrEqualSynchronizationSample_onlySyncAtLast_returnsLastIndex() {
    TrackSampleTable sampleTable =
        createSampleTable(
            /* timestampsUs= */ new long[] {100, 200, 300},
            /* syncSampleIndices= */ new int[0],
            /* hasOnlySyncSamples= */ true);

    int index = sampleTable.getIndexOfLaterOrEqualSynchronizationSample(/* timeUs= */ 300);

    assertThat(index).isEqualTo(2);
  }

  @Test
  public void getIndexOfLaterOrEqualSynchronizationSample_sparseSyncPastLast_returnsUnset() {
    TrackSampleTable sampleTable =
        createSampleTable(
            /* timestampsUs= */ new long[] {100, 200, 300},
            /* syncSampleIndices= */ new int[] {0, 2},
            /* hasOnlySyncSamples= */ false);

    int index = sampleTable.getIndexOfLaterOrEqualSynchronizationSample(/* timeUs= */ 301);

    assertThat(index).isEqualTo(C.INDEX_UNSET);
  }

  @Test
  public void getIndexOfEarlierOrEqualSynchronizationSample_onlySyncBeforeFirst_returnsUnset() {
    TrackSampleTable sampleTable =
        createSampleTable(
            /* timestampsUs= */ new long[] {100, 200, 300},
            /* syncSampleIndices= */ new int[0],
            /* hasOnlySyncSamples= */ true);

    int index = sampleTable.getIndexOfEarlierOrEqualSynchronizationSample(/* timeUs= */ 99);

    assertThat(index).isEqualTo(C.INDEX_UNSET);
  }

  private static TrackSampleTable createSampleTable(
      long[] timestampsUs, int[] syncSampleIndices, boolean hasOnlySyncSamples) {
    int sampleCount = timestampsUs.length;
    long[] offsets = new long[sampleCount];
    int[] sizes = new int[sampleCount];
    int[] flags = new int[sampleCount];
    if (hasOnlySyncSamples) {
      Arrays.fill(flags, C.BUFFER_FLAG_KEY_FRAME);
    } else {
      for (int syncSampleIndex : syncSampleIndices) {
        flags[syncSampleIndex] = C.BUFFER_FLAG_KEY_FRAME;
      }
    }
    Track track = new Track.Builder().setFormat(new Format.Builder().build()).build();
    return new TrackSampleTable(
        track,
        offsets,
        sizes,
        /* maximumSize= */ 0,
        timestampsUs,
        flags,
        syncSampleIndices,
        hasOnlySyncSamples,
        /* durationUs= */ timestampsUs[sampleCount - 1],
        sampleCount);
  }
}
