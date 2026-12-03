/*
 * Copyright 2023 The Android Open Source Project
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
package androidx.media3.exoplayer.source;

import static androidx.media3.exoplayer.source.SampleStream.FLAG_HAS_PREROLL;
import static androidx.media3.exoplayer.source.SampleStream.FLAG_MAYBE_HAS_PREROLL;
import static androidx.media3.exoplayer.source.SampleStream.FLAG_STRICT_DURATION;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.lang.Math.max;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.TrackGroup;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.robolectric.RobolectricUtil;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link ClippingMediaPeriod}. */
@RunWith(AndroidJUnit4.class)
public class ClippingMediaPeriodTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private static final Format VIDEO_FORMAT =
      new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build();
  private static final Format AUDIO_FORMAT_ALL_SYNC_SAMPLES =
      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build();
  private static final TrackGroup VIDEO_TRACK_GROUP = new TrackGroup(VIDEO_FORMAT);
  private static final TrackGroup AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES =
      new TrackGroup(AUDIO_FORMAT_ALL_SYNC_SAMPLES);

  @Test
  public void fastLoadingStreamAfterFirstRead_canBeReadFully() throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    // Set up MediaPeriod with no samples and only add samples after the first SampleStream read.
    FakeMediaPeriod mediaPeriod =
        new FakeMediaPeriod(
            trackGroups,
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(
                    /* windowIndex= */ 0,
                    new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* deferOnPrepared= */ false) {
          @Override
          protected FakeSampleStream createSampleStream(
              Allocator allocator,
              MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              Format initialFormat,
              List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
            return new FakeSampleStream(
                allocator,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                initialFormat,
                /* fakeSampleStreamItems= */ ImmutableList.of()) {
              private boolean addedSamples = false;

              @Override
              public int readData(
                  FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
                int result = super.readData(formatHolder, buffer, readFlags);
                if (!addedSamples) {
                  append(
                      ImmutableList.of(
                          oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 400, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
                          oneByteSample(/* timeUs= */ 800, C.BUFFER_FLAG_KEY_FRAME),
                          END_OF_STREAM_ITEM));
                  writeData(/* startPositionUs= */ 0);
                  addedSamples = true;
                }
                return result;
              }
            };
          }
        };
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            mediaPeriod,
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    ArrayList<Long> readSamples = new ArrayList<>();

    int result;
    do {
      result = sampleStreams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (result == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        readSamples.add(buffer.timeUs);
      }
    } while (result != C.RESULT_BUFFER_READ || !buffer.isEndOfStream());

    assertThat(readSamples).containsExactly(0L, 200L, 400L).inOrder();
  }

  @Test
  public void readDiscontinuity_prepareFromNonZero_returnsPreparePosition() throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(sampleStreams[0]).isNotNull();
    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    // The clip only sets an end position, so the wrapped period's report of its own preroll is
    // passed through rather than being replaced by the enable-position heuristic.
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(250);
  }

  @Test
  public void readDiscontinuity_prepareFromNonZeroClipStartPosition_returnsPreparePosition()
      throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_HAS_PREROLL | FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(250);
  }

  @Test
  public void
      readDiscontinuity_prepareFromNonZeroClipStartPositionWithUnseekableStream_returnsPreparePosition()
          throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getUnseekableFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_HAS_PREROLL | FLAG_STRICT_DURATION);
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_HAS_PREROLL | FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(250);
  }

  @Test
  public void readDiscontinuity_prepareFromZero_returnsUnset() throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void readDiscontinuity_withSyncSamplesOnly_returnsUnset() throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void readDiscontinuity_repeatedCalls_returnsUnset() throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    long unused = clippingMediaPeriod.readDiscontinuity();
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    // The clip only sets an end position, so the wrapped period's report of its own preroll is
    // passed through rather than being replaced by the enable-position heuristic.
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void readDiscontinuity_withInitialDiscontinuityDisabled_returnsUnset() throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void readDiscontinuity_afterInitialSeek_returnsUnset() throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    clippingMediaPeriod.seekToUs(400);
    long discontinuityPositionUs = clippingMediaPeriod.readDiscontinuity();

    // The clip only sets an end position, so the wrapped period's report of its own preroll is
    // passed through rather than being replaced by the enable-position heuristic.
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(discontinuityPositionUs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void seekTo_withUnseekableMedia_returnsAtLeastStartPositionUs() throws Exception {
    TrackGroupArray trackGroups =
        new TrackGroupArray(AUDIO_TRACK_GROUP_ALL_SYNC_SAMPLES, VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getUnseekableFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 300,
            /* endUs= */ 500);
    prepareMediaPeriodAndSelectTracks(
        clippingMediaPeriod, /* preparePositionUs= */ 400, trackGroups);

    long seekPositionUs = clippingMediaPeriod.seekToUs(350);

    assertThat(seekPositionUs).isAtLeast(300);
  }

  private static SampleStream[] prepareMediaPeriodAndSelectTracks(
      MediaPeriod mediaPeriod, long preparePositionUs, TrackGroupArray trackGroups)
      throws TimeoutException {
    AtomicBoolean periodPrepared = new AtomicBoolean();
    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
          }
        },
        preparePositionUs);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
    SampleStream[] sampleStreams = new SampleStream[trackGroups.length];
    ExoTrackSelection[] trackSelections = new ExoTrackSelection[trackGroups.length];
    for (int i = 0; i < trackGroups.length; i++) {
      trackSelections[i] = new FixedTrackSelection(trackGroups.get(i), /* track= */ 0);
    }
    mediaPeriod.selectTracks(
        trackSelections,
        /* mayRetainStreamFlags= */ new boolean[trackGroups.length],
        sampleStreams,
        /* streamResetFlags= */ new boolean[trackGroups.length],
        preparePositionUs);
    return sampleStreams;
  }

  private static FakeMediaPeriod getFakeMediaPeriod(TrackGroupArray trackGroups) {
    return getFakeMediaPeriod(trackGroups, ImmutableList.of(END_OF_STREAM_ITEM));
  }

  private static FakeMediaPeriod getFakeMediaPeriod(
      TrackGroupArray trackGroups,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems) {
    return getFakeMediaPeriod(
        trackGroups, sampleStreamItems, /* bufferedPositionUs= */ C.TIME_UNSET);
  }

  private static FakeMediaPeriod getFakeMediaPeriod(
      TrackGroupArray trackGroups,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems,
      long bufferedPositionUs) {
    return getFakeMediaPeriod(trackGroups, sampleStreamItems, () -> bufferedPositionUs);
  }

  private static FakeMediaPeriod getFakeMediaPeriod(
      TrackGroupArray trackGroups,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems,
      LongSupplier bufferedPositionUsSupplier) {
    return new FakeMediaPeriod(
        trackGroups,
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
        /* trackDataFactory= */ (format, mediaPeriodId) -> sampleStreamItems,
        new MediaSourceEventListener.EventDispatcher()
            .withParameters(
                /* windowIndex= */ 0, new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher(),
        /* deferOnPrepared= */ false) {
      @Override
      public long getBufferedPositionUs() {
        long bufferedPositionUs = bufferedPositionUsSupplier.getAsLong();
        return bufferedPositionUs != C.TIME_UNSET
            ? bufferedPositionUs
            : super.getBufferedPositionUs();
      }
    };
  }

  private static FakeMediaPeriod getUnseekableFakeMediaPeriod(TrackGroupArray trackGroups) {
    return new FakeMediaPeriod(
        trackGroups,
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
        /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
        new MediaSourceEventListener.EventDispatcher()
            .withParameters(
                /* windowIndex= */ 0, new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher(),
        /* deferOnPrepared= */ false) {
      @Override
      public long seekToUs(long positionUs) {
        return super.seekToUs(/* positionUs= */ 0);
      }

      @Override
      public long selectTracks(
          @Nullable ExoTrackSelection[] selections,
          boolean[] mayRetainStreamFlags,
          @Nullable SampleStream[] streams,
          boolean[] streamResetFlags,
          long positionUs) {
        return super.selectTracks(
            selections, mayRetainStreamFlags, streams, streamResetFlags, /* positionUs= */ 0);
      }
    };
  }

  @Test
  public void selectTracks_withClippedEndPosition_setsStrictDurationFlag() throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);

    assertThat(sampleStreams[0].getFlags()).isEqualTo(SampleStream.FLAG_STRICT_DURATION);
  }

  @Test
  public void selectTracks_withoutClippedEndPosition_doesNotSetStrictDurationFlag()
      throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ C.TIME_END_OF_SOURCE);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);

    assertThat(sampleStreams[0].getFlags()).isEqualTo(0);
  }

  @Test
  public void updateClipping_updatesFlags() throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ C.TIME_END_OF_SOURCE);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    int initialFlags = sampleStreams[0].getFlags();

    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ 500);

    assertThat(initialFlags).isEqualTo(0);
    assertThat(sampleStreams[0].getFlags()).isEqualTo(SampleStream.FLAG_STRICT_DURATION);
  }

  @Test
  public void selectTracks_withChildStreamFlagsWithoutClipping_includesChildStreamFlags()
      throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod mediaPeriod =
        new FakeMediaPeriod(
            trackGroups,
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(
                    /* windowIndex= */ 0,
                    new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* deferOnPrepared= */ false) {
          @Override
          protected FakeSampleStream createSampleStream(
              Allocator allocator,
              MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              Format initialFormat,
              List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
            return new FakeSampleStream(
                allocator,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                initialFormat,
                fakeSampleStreamItems) {
              @Override
              public int getFlags() {
                return SampleStream.FLAG_STRICT_DURATION;
              }
            };
          }
        };
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            mediaPeriod,
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ C.TIME_END_OF_SOURCE);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);

    assertThat(sampleStreams[0].getFlags()).isEqualTo(SampleStream.FLAG_STRICT_DURATION);
  }

  @Test
  public void selectTracks_withEndClippingAndChildStreamMaybeHasPreroll_passesThroughChildFlags()
      throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod mediaPeriod =
        new FakeMediaPeriod(
            trackGroups,
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(
                    /* windowIndex= */ 0,
                    new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* deferOnPrepared= */ false) {
          @Override
          protected FakeSampleStream createSampleStream(
              Allocator allocator,
              MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              Format initialFormat,
              List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
            return new FakeSampleStream(
                allocator,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                initialFormat,
                fakeSampleStreamItems) {
              @Override
              public int getFlags() {
                return FLAG_MAYBE_HAS_PREROLL;
              }
            };
          }
        };
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            mediaPeriod,
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);

    // The clip only sets an end position, so it adds no preroll of its own and the child's
    // FLAG_MAYBE_HAS_PREROLL must survive. The flag tells the player to defer the reading period
    // transition until the child resolves its preroll, instead of resetting the renderer now.
    assertThat(sampleStreams[0].getFlags())
        .isEqualTo(FLAG_MAYBE_HAS_PREROLL | FLAG_STRICT_DURATION);
  }

  @Test
  public void selectTracks_withStartAndEndClippingAndChildStreamMaybeHasPreroll_setsFlagHasPreroll()
      throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod mediaPeriod =
        new FakeMediaPeriod(
            trackGroups,
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(
                    /* windowIndex= */ 0,
                    new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* deferOnPrepared= */ false) {
          @Override
          protected FakeSampleStream createSampleStream(
              Allocator allocator,
              MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              Format initialFormat,
              List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
            return new FakeSampleStream(
                allocator,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                initialFormat,
                fakeSampleStreamItems) {
              @Override
              public int getFlags() {
                return FLAG_MAYBE_HAS_PREROLL;
              }
            };
          }
        };
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            mediaPeriod,
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);

    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);

    // The clip sets a non-zero start position, so it introduces preroll and overrides the child's
    // FLAG_MAYBE_HAS_PREROLL with FLAG_HAS_PREROLL.
    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_HAS_PREROLL | FLAG_STRICT_DURATION);
  }

  @Test
  public void setUsesStreamPrerollFlags_afterSelectTracks_clearsInitialDiscontinuity()
      throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(250).build());

    boolean isReadyBefore = sampleStreams[0].isReady();
    clippingMediaPeriod.setUsesStreamPrerollFlags();

    assertThat(isReadyBefore).isFalse();
    assertThat(sampleStreams[0].isReady()).isTrue();
    assertThat(clippingMediaPeriod.supportsStreamPrerollFlags()).isTrue();
    assertThat(clippingMediaPeriod.readDiscontinuity()).isEqualTo(C.TIME_UNSET);
    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_HAS_PREROLL | FLAG_STRICT_DURATION);
  }

  @Test
  public void selectTracks_calledAgainAfterSetUsesStreamPrerollFlags_preservesPrerollFlags()
      throws Exception {
    TrackGroup secondVideoTrackGroup = new TrackGroup(VIDEO_FORMAT);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP, secondVideoTrackGroup);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);
    AtomicBoolean periodPrepared = new AtomicBoolean();
    clippingMediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 250);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
    SampleStream[] sampleStreams = new SampleStream[2];
    ExoTrackSelection[] initialSelections =
        new ExoTrackSelection[] {new FixedTrackSelection(VIDEO_TRACK_GROUP, /* track= */ 0), null};
    clippingMediaPeriod.selectTracks(
        initialSelections,
        /* mayRetainStreamFlags= */ new boolean[2],
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 250);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(250).build());

    clippingMediaPeriod.selectTracks(
        initialSelections,
        /* mayRetainStreamFlags= */ new boolean[] {true, false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 250);
    boolean isReadyBeforeSetUsesStreamPrerollFlags = sampleStreams[0].isReady();
    clippingMediaPeriod.setUsesStreamPrerollFlags();
    ExoTrackSelection[] updatedSelections =
        new ExoTrackSelection[] {
          initialSelections[0], new FixedTrackSelection(secondVideoTrackGroup, /* track= */ 0)
        };
    clippingMediaPeriod.selectTracks(
        updatedSelections,
        /* mayRetainStreamFlags= */ new boolean[] {true, false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 250);
    int firstStreamFlagsBeforeDiscontinuity = sampleStreams[0].getFlags();
    int secondStreamFlagsBeforeDiscontinuity = sampleStreams[1].getFlags();
    long discontinuityUs = clippingMediaPeriod.readDiscontinuity();
    clippingMediaPeriod.selectTracks(
        updatedSelections,
        /* mayRetainStreamFlags= */ new boolean[] {false, false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 350);

    assertThat(isReadyBeforeSetUsesStreamPrerollFlags).isFalse();
    assertThat(firstStreamFlagsBeforeDiscontinuity)
        .isEqualTo(FLAG_HAS_PREROLL | FLAG_STRICT_DURATION);
    assertThat(secondStreamFlagsBeforeDiscontinuity)
        .isEqualTo(FLAG_HAS_PREROLL | FLAG_STRICT_DURATION);
    assertThat(discontinuityUs).isEqualTo(C.TIME_UNSET);
    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
  }

  @Test
  public void
      selectTracks_withRetainedStreamAfterReadDiscontinuity_doesNotReportInitialDiscontinuity()
          throws Exception {
    TrackGroup secondVideoTrackGroup = new TrackGroup(VIDEO_FORMAT);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP, secondVideoTrackGroup);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);
    AtomicBoolean periodPrepared = new AtomicBoolean();
    clippingMediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 250);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
    SampleStream[] sampleStreams = new SampleStream[2];
    ExoTrackSelection[] initialSelections =
        new ExoTrackSelection[] {new FixedTrackSelection(VIDEO_TRACK_GROUP, /* track= */ 0), null};
    clippingMediaPeriod.selectTracks(
        initialSelections,
        /* mayRetainStreamFlags= */ new boolean[2],
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 250);
    long initialDiscontinuityUs = clippingMediaPeriod.readDiscontinuity();

    ExoTrackSelection[] updatedSelections =
        new ExoTrackSelection[] {
          initialSelections[0], new FixedTrackSelection(secondVideoTrackGroup, /* track= */ 0)
        };
    clippingMediaPeriod.selectTracks(
        updatedSelections,
        /* mayRetainStreamFlags= */ new boolean[] {true, false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 350);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(350).build());
    long discontinuityAfterReselectionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(initialDiscontinuityUs).isEqualTo(250);
    assertThat(discontinuityAfterReselectionUs).isEqualTo(C.TIME_UNSET);
    assertThat(sampleStreams[0].isReady()).isTrue();
    assertThat(sampleStreams[1].isReady()).isTrue();
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
  }

  @Test
  public void selectTracks_withRetainedStreamAfterInitialSeek_doesNotReportInitialDiscontinuity()
      throws Exception {
    TrackGroup secondVideoTrackGroup = new TrackGroup(VIDEO_FORMAT);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP, secondVideoTrackGroup);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(trackGroups),
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);
    AtomicBoolean periodPrepared = new AtomicBoolean();
    clippingMediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 250);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
    SampleStream[] sampleStreams = new SampleStream[2];
    ExoTrackSelection[] initialSelections =
        new ExoTrackSelection[] {new FixedTrackSelection(VIDEO_TRACK_GROUP, /* track= */ 0), null};
    clippingMediaPeriod.selectTracks(
        initialSelections,
        /* mayRetainStreamFlags= */ new boolean[2],
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 250);
    long unusedSeekPositionUs = clippingMediaPeriod.seekToUs(350);

    ExoTrackSelection[] updatedSelections =
        new ExoTrackSelection[] {
          initialSelections[0], new FixedTrackSelection(secondVideoTrackGroup, /* track= */ 0)
        };
    clippingMediaPeriod.selectTracks(
        updatedSelections,
        /* mayRetainStreamFlags= */ new boolean[] {true, false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[2],
        /* positionUs= */ 350);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(350).build());
    long discontinuityAfterReselectionUs = clippingMediaPeriod.readDiscontinuity();

    assertThat(discontinuityAfterReselectionUs).isEqualTo(C.TIME_UNSET);
    assertThat(sampleStreams[0].isReady()).isTrue();
    assertThat(sampleStreams[1].isReady()).isTrue();
    assertThat(sampleStreams[1].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
  }

  @Test
  public void
      supportsStreamPrerollFlags_whenWrappedPeriodDoesNotSupportStreamPrerollFlags_returnsFalse()
          throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod mediaPeriod = getFakeMediaPeriod(trackGroups);
    mediaPeriod.setSupportsStreamPrerollFlags(false);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            mediaPeriod,
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 250,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 250, trackGroups);

    boolean supportsStreamPrerollFlags = clippingMediaPeriod.supportsStreamPrerollFlags();

    assertThat(supportsStreamPrerollFlags).isFalse();
    assertThat(sampleStreams[0].getFlags()).isEqualTo(FLAG_STRICT_DURATION);
  }

  @Test
  public void requestSampleAvailableNotification_emptyChild_notifiesOnWrite() throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod childPeriod =
        getFakeMediaPeriod(
            trackGroups,
            ImmutableList.of(oneByteSample(/* timeUs= */ 100, C.BUFFER_FLAG_KEY_FRAME)));
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    SampleStream.Listener listener = mock(SampleStream.Listener.class);

    boolean registered = sampleStreams[0].requestSampleAvailableNotification(listener);
    boolean unusedContinue =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());

    assertThat(registered).isTrue();
    verify(listener).onSampleAvailable();
  }

  @Test
  public void requestSampleAvailableNotification_afterSentEos_returnsFalse() throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod childPeriod =
        getFakeMediaPeriod(
            trackGroups,
            ImmutableList.of(oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME)),
            /* bufferedPositionUs= */ 100);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unusedContinue =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    while (!buffer.isEndOfStream()) {
      buffer.clear();
      int unusedRead = sampleStreams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    }

    boolean registered = sampleStreams[0].requestSampleAvailableNotification(() -> {});

    assertThat(registered).isFalse();
  }

  @Test
  public void requestSampleAvailableNotification_bufferedPastEndUs_returnsFalse() throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod childPeriod =
        getFakeMediaPeriod(trackGroups, ImmutableList.of(), /* bufferedPositionUs= */ 600);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);

    boolean registered = sampleStreams[0].requestSampleAvailableNotification(() -> {});

    assertThat(registered).isFalse();
  }

  @Test
  public void requestSampleAvailableNotification_bufferedPastEndUs_clearsPendingListener()
      throws Exception {
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    AtomicLong bufferedPositionUs = new AtomicLong(100);
    FakeMediaPeriod childPeriod =
        getFakeMediaPeriod(
            trackGroups,
            ImmutableList.of(oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME)),
            bufferedPositionUs::get);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    SampleStream.Listener firstListener = mock(SampleStream.Listener.class);
    boolean firstRegistered = sampleStreams[0].requestSampleAvailableNotification(firstListener);
    bufferedPositionUs.set(600);

    boolean secondRegistered = sampleStreams[0].requestSampleAvailableNotification(() -> {});
    boolean unusedContinue =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());

    assertThat(firstRegistered).isTrue();
    assertThat(secondRegistered).isFalse();
    verify(firstListener, never()).onSampleAvailable();
  }

  @Test
  public void requestSampleAvailableNotification_periodClippingEndPosition_delegatesToChild()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    FakeMediaPeriod childPeriod =
        new FakeMediaPeriod(
            trackGroups,
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) ->
                ImmutableList.of(oneByteSample(/* timeUs= */ 100, C.BUFFER_FLAG_KEY_FRAME)),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(
                    /* windowIndex= */ 0,
                    new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* deferOnPrepared= */ false) {
          @Override
          public long setEndPositionUs(long endPositionUs) {
            return endPositionUs;
          }

          @Override
          public long getBufferedPositionUs() {
            return C.TIME_END_OF_SOURCE;
          }
        };
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    SampleStream.Listener listener = mock(SampleStream.Listener.class);

    boolean registered = sampleStreams[0].requestSampleAvailableNotification(listener);
    boolean unusedContinue =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());

    assertThat(registered).isTrue();
    verify(listener).onSampleAvailable();
  }

  @Test
  public void updateClipping_extendingEndPositionAfterEos_clearsSentEos() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    AppendableFakeMediaPeriod childPeriod =
        new AppendableFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 400, C.BUFFER_FLAG_KEY_FRAME)),
            /* minBufferedPositionUs= */ 600);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    List<Long> initialTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    childPeriod.appendSamples(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 800, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ 1000);
    List<Long> extendedTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    assertThat(initialTimestamps).containsExactly(0L, 200L, 400L).inOrder();
    assertThat(extendedTimestamps).containsExactly(600L, 800L).inOrder();
  }

  @Test
  public void updateClipping_extendingToEndOfSourceAfterEos_clearsSentEos() throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    AppendableFakeMediaPeriod childPeriod =
        new AppendableFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 400, C.BUFFER_FLAG_KEY_FRAME)),
            /* minBufferedPositionUs= */ 600);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    List<Long> initialTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    childPeriod.appendSamples(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 800, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ C.TIME_END_OF_SOURCE);
    List<Long> extendedTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    assertThat(initialTimestamps).containsExactly(0L, 200L, 400L).inOrder();
    assertThat(extendedTimestamps).containsExactly(600L, 800L).inOrder();
  }

  @Test
  public void updateClipping_toEndOfSourceThenFiniteAfterEos_clearsSentEos() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    AppendableFakeMediaPeriod childPeriod =
        new AppendableFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 400, C.BUFFER_FLAG_KEY_FRAME)),
            /* minBufferedPositionUs= */ 600);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    List<Long> initialTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    childPeriod.appendSamples(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 800, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ C.TIME_END_OF_SOURCE);
    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ 1200);
    List<Long> extendedTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    assertThat(initialTimestamps).containsExactly(0L, 200L, 400L).inOrder();
    assertThat(extendedTimestamps).containsExactly(600L, 800L).inOrder();
  }

  @Test
  public void updateClipping_reducingEndPositionAfterEos_keepsSentEos() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(
                trackGroups,
                ImmutableList.of(
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 300, /* flags= */ 0),
                    END_OF_STREAM_ITEM)),
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    List<Long> initialTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ 400);
    buffer.clear();
    int resultAfterReduce = sampleStreams[0].readData(formatHolder, buffer, /* readFlags= */ 0);

    assertThat(initialTimestamps).containsExactly(0L);
    assertThat(resultAfterReduce).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isTrue();
  }

  @Test
  public void updateClipping_reducingThenRaisingBelowSentEos_keepsSentEos() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(
                trackGroups,
                ImmutableList.of(
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 300, /* flags= */ 0),
                    END_OF_STREAM_ITEM)),
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    List<Long> initialTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ 400);
    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ 450);
    buffer.clear();
    int resultAfterRaise = sampleStreams[0].readData(formatHolder, buffer, /* readFlags= */ 0);

    assertThat(initialTimestamps).containsExactly(0L);
    assertThat(resultAfterRaise).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isTrue();
  }

  @Test
  public void readData_peekAtEndPosition_doesNotSetSentEos() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    AppendableFakeMediaPeriod childPeriod =
        new AppendableFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME)),
            /* minBufferedPositionUs= */ 600);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    List<Long> initialTimestamps =
        readSampleTimestamps(sampleStreams[0], formatHolder, buffer, /* maxCount= */ 2);

    buffer.clear();
    int peekResult = sampleStreams[0].readData(formatHolder, buffer, SampleStream.FLAG_PEEK);
    boolean peekIsEndOfStream = buffer.isEndOfStream();
    childPeriod.appendSamples(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 400, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    List<Long> remainingTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    assertThat(initialTimestamps).containsExactly(0L, 200L).inOrder();
    assertThat(peekResult).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(peekIsEndOfStream).isTrue();
    assertThat(remainingTimestamps).containsExactly(400L);
  }

  @Test
  public void readData_peekAtSamplePastEndThenExtend_readsPeekedSample() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            getFakeMediaPeriod(
                trackGroups,
                ImmutableList.of(
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 600, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 800, C.BUFFER_FLAG_KEY_FRAME),
                    END_OF_STREAM_ITEM)),
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);
    SampleStream[] sampleStreams =
        prepareMediaPeriodAndSelectTracks(
            clippingMediaPeriod, /* preparePositionUs= */ 0, trackGroups);
    boolean unused =
        clippingMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    List<Long> initialTimestamps =
        readSampleTimestamps(sampleStreams[0], formatHolder, buffer, /* maxCount= */ 2);

    buffer.clear();
    int peekResult = sampleStreams[0].readData(formatHolder, buffer, SampleStream.FLAG_PEEK);
    boolean peekIsEndOfStream = buffer.isEndOfStream();
    clippingMediaPeriod.updateClipping(/* startUs= */ 0, /* endUs= */ 1000);
    List<Long> remainingTimestamps =
        readSamplesUntilEndOfStream(sampleStreams[0], formatHolder, buffer);

    assertThat(initialTimestamps).containsExactly(0L, 200L).inOrder();
    assertThat(peekResult).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(peekIsEndOfStream).isTrue();
    assertThat(remainingTimestamps).containsExactly(600L, 800L).inOrder();
  }

  @Test
  public void constructor_defaultParamAndFlagEnabled_callsSetEndPositionUs() {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ArrayList<Long> setEndPositionUsCalls = new ArrayList<>();
    FakeMediaPeriod childPeriod =
        createSetEndPositionRecordingFakeMediaPeriod(trackGroups, setEndPositionUsCalls);

    ClippingMediaPeriod unused =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);

    assertThat(setEndPositionUsCalls).containsExactly(500L);
  }

  @Test
  public void constructor_defaultParamAndFlagDisabled_doesNotCallSetEndPositionUs() {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ArrayList<Long> setEndPositionUsCalls = new ArrayList<>();
    FakeMediaPeriod childPeriod =
        createSetEndPositionRecordingFakeMediaPeriod(trackGroups, setEndPositionUsCalls);

    ClippingMediaPeriod unused =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500);

    assertThat(setEndPositionUsCalls).isEmpty();
  }

  @Test
  public void constructor_paramFalseAndFlagEnabled_callsSetEndPositionUs() {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ArrayList<Long> setEndPositionUsCalls = new ArrayList<>();
    FakeMediaPeriod childPeriod =
        createSetEndPositionRecordingFakeMediaPeriod(trackGroups, setEndPositionUsCalls);

    ClippingMediaPeriod unused =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500,
            /* enableClippingInMediaPeriod= */ false);

    assertThat(setEndPositionUsCalls).containsExactly(500L);
  }

  @Test
  public void constructor_paramTrueAndFlagDisabled_callsSetEndPositionUs() {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ArrayList<Long> setEndPositionUsCalls = new ArrayList<>();
    FakeMediaPeriod childPeriod =
        createSetEndPositionRecordingFakeMediaPeriod(trackGroups, setEndPositionUsCalls);

    ClippingMediaPeriod unused =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500,
            /* enableClippingInMediaPeriod= */ true);

    assertThat(setEndPositionUsCalls).containsExactly(500L);
  }

  @Test
  public void constructor_paramFalseAndFlagDisabled_doesNotCallSetEndPositionUs() {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    TrackGroupArray trackGroups = new TrackGroupArray(VIDEO_TRACK_GROUP);
    ArrayList<Long> setEndPositionUsCalls = new ArrayList<>();
    FakeMediaPeriod childPeriod =
        createSetEndPositionRecordingFakeMediaPeriod(trackGroups, setEndPositionUsCalls);

    ClippingMediaPeriod unused =
        new ClippingMediaPeriod(
            childPeriod,
            /* enableInitialDiscontinuity= */ false,
            /* startUs= */ 0,
            /* endUs= */ 500,
            /* enableClippingInMediaPeriod= */ false);

    assertThat(setEndPositionUsCalls).isEmpty();
  }

  private static FakeMediaPeriod createSetEndPositionRecordingFakeMediaPeriod(
      TrackGroupArray trackGroups, List<Long> setEndPositionUsCalls) {
    return new FakeMediaPeriod(
        trackGroups,
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
        /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
        new MediaSourceEventListener.EventDispatcher()
            .withParameters(
                /* windowIndex= */ 0, new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher(),
        /* deferOnPrepared= */ false) {
      @Override
      public long setEndPositionUs(long endPositionUs) {
        setEndPositionUsCalls.add(endPositionUs);
        return endPositionUs;
      }
    };
  }

  private static final class AppendableFakeMediaPeriod extends FakeMediaPeriod {
    private final long minBufferedPositionUs;
    private @Nullable FakeSampleStream sampleStream;

    private AppendableFakeMediaPeriod(
        List<FakeSampleStream.FakeSampleStreamItem> initialItems, long minBufferedPositionUs) {
      super(
          new TrackGroupArray(VIDEO_TRACK_GROUP),
          new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
          /* trackDataFactory= */ (format, mediaPeriodId) -> initialItems,
          new MediaSourceEventListener.EventDispatcher()
              .withParameters(
                  /* windowIndex= */ 0,
                  new MediaSource.MediaPeriodId(/* periodUid= */ new Object())),
          DrmSessionManager.DRM_UNSUPPORTED,
          new DrmSessionEventListener.EventDispatcher(),
          /* deferOnPrepared= */ false);
      this.minBufferedPositionUs = minBufferedPositionUs;
    }

    public void appendSamples(List<FakeSampleStream.FakeSampleStreamItem> items) {
      checkNotNull(sampleStream).append(items);
    }

    @Override
    protected FakeSampleStream createSampleStream(
        Allocator allocator,
        MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
        DrmSessionManager drmSessionManager,
        DrmSessionEventListener.EventDispatcher drmEventDispatcher,
        Format initialFormat,
        List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
      FakeSampleStream created =
          super.createSampleStream(
              allocator,
              mediaSourceEventDispatcher,
              drmSessionManager,
              drmEventDispatcher,
              initialFormat,
              fakeSampleStreamItems);
      sampleStream = created;
      return created;
    }

    @Override
    public long getBufferedPositionUs() {
      long bufferedPositionUs = super.getBufferedPositionUs();
      return bufferedPositionUs == C.TIME_END_OF_SOURCE
          ? C.TIME_END_OF_SOURCE
          : max(minBufferedPositionUs, bufferedPositionUs);
    }
  }

  private static List<Long> readSampleTimestamps(
      SampleStream sampleStream,
      FormatHolder formatHolder,
      DecoderInputBuffer buffer,
      int maxCount) {
    ArrayList<Long> timestampsUs = new ArrayList<>();
    while (timestampsUs.size() < maxCount) {
      buffer.clear();
      int result = sampleStream.readData(formatHolder, buffer, /* readFlags= */ 0);
      if (result == C.RESULT_BUFFER_READ) {
        if (buffer.isEndOfStream()) {
          break;
        }
        timestampsUs.add(buffer.timeUs);
      } else if (result == C.RESULT_NOTHING_READ) {
        break;
      }
    }
    return timestampsUs;
  }

  private static List<Long> readSamplesUntilEndOfStream(
      SampleStream sampleStream, FormatHolder formatHolder, DecoderInputBuffer buffer) {
    List<Long> timestampsUs =
        readSampleTimestamps(sampleStream, formatHolder, buffer, /* maxCount= */ Integer.MAX_VALUE);
    assertThat(buffer.isEndOfStream()).isTrue();
    return timestampsUs;
  }
}
