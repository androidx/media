/*
 * Copyright 2024 The Android Open Source Project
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
package androidx.media3.transformer;

import static androidx.media3.exoplayer.source.SampleStream.FLAG_HAS_PREROLL;
import static androidx.media3.exoplayer.source.SampleStream.FLAG_REQUIRE_FORMAT;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.TestUtil.assertSubclassOverridesAllMethods;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.TruthJUnit.assume;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaItem.ClippingConfiguration;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Period;
import androidx.media3.common.Timeline.Window;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.audio.SpeedProvider;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.SpeedProviderUtil.SpeedProviderMapper;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.source.ClippingMediaSource;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.source.MediaSourceEventListener.EventDispatcher;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.TestSpeedProvider;
import androidx.media3.transformer.SpeedChangingMediaSource.SpeedProviderMediaPeriod;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit test for {@link SpeedProviderMediaPeriod}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class SpeedProviderMediaPeriodTest {

  private static final SpeedProvider SPEED_PROVIDER =
      TestSpeedProvider.createWithStartTimes(
          new long[] {0, 1_000_000, 2_000_000}, new float[] {0.5f, 1f, 2f});

  @TestParameter({"0", "500_000"})
  private long clipStartUs;

  @Test
  public void mediaPeriod_overridesAllMethods() throws Exception {
    assertSubclassOverridesAllMethods(MediaPeriod.class, SpeedProviderMediaPeriod.class);
  }

  @Test
  public void selectTracks_createsSampleStreamAdjustingTimes() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 500_000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            fakeMediaPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ clipStartUs);
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer inputBuffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    ImmutableList.Builder<Integer> readResults = ImmutableList.builder();

    SampleStream sampleStream =
        selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);
    readResults.add(sampleStream.readData(formatHolder, inputBuffer, FLAG_REQUIRE_FORMAT));
    readResults.add(sampleStream.readData(formatHolder, inputBuffer, /* readFlags= */ 0));
    long readBufferTimeUs = inputBuffer.timeUs;
    readResults.add(sampleStream.readData(formatHolder, inputBuffer, /* readFlags= */ 0));
    boolean readEndOfStreamBuffer = inputBuffer.isEndOfStream();

    assertThat(readResults.build())
        .containsExactly(C.RESULT_FORMAT_READ, C.RESULT_BUFFER_READ, C.RESULT_BUFFER_READ);
    assertThat(readBufferTimeUs).isEqualTo(1_000_000 + clipStartUs);
    assertThat(readEndOfStreamBuffer).isTrue();
  }

  @Test
  public void setEndPositionUs_isForwardedWithTimeOffset() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 0);

    assertThat(speedProviderMediaPeriod.setEndPositionUs(250_000 + clipStartUs))
        .isEqualTo(250_000 + clipStartUs);
    verify(spyPeriod).setEndPositionUs(125_000L + clipStartUs);
  }

  @Test
  public void getBufferedPositionUs_returnsAdjustedPosition() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 500_000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_500_000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME)));
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            fakeMediaPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    assertThat(speedProviderMediaPeriod.getBufferedPositionUs()).isEqualTo(2_500_000 + clipStartUs);
  }

  @Test
  public void getBufferedPositionUs_atEndOfStream_returnsEndOfStream() throws Exception {
    assume().that(clipStartUs).isEqualTo(0);
    FakeMediaPeriod fakeMediaPeriod = createFakeMediaPeriod(ImmutableList.of(END_OF_STREAM_ITEM));
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            fakeMediaPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    assertThat(speedProviderMediaPeriod.getBufferedPositionUs()).isEqualTo(C.TIME_END_OF_SOURCE);
  }

  @Test
  public void getNextLoadPositionUs_returnsAdjustedPosition() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 1_000_000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 2_500_000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME)));
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            fakeMediaPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    assertThat(speedProviderMediaPeriod.getNextLoadPositionUs()).isEqualTo(3_250_000 + clipStartUs);
  }

  @Test
  public void getNextLoadPositionUs_atEndOfStream_returnsEndOfStream() throws Exception {
    assume().that(clipStartUs).isEqualTo(0);
    FakeMediaPeriod fakeMediaPeriod = createFakeMediaPeriod(ImmutableList.of(END_OF_STREAM_ITEM));
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            fakeMediaPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    assertThat(speedProviderMediaPeriod.getNextLoadPositionUs()).isEqualTo(C.TIME_END_OF_SOURCE);
  }

  @Test
  public void prepare_isForwardedWithAdjustedTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 100_000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);

    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 250_000 + clipStartUs);

    verify(spyPeriod).prepare(any(), eq(125_000L + clipStartUs));
  }

  @Test
  public void discardBuffer_isForwardedWithAdjustedTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 3_250_000 + clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    speedProviderMediaPeriod.discardBuffer(
        /* positionUs= */ 3_250_000 + clipStartUs, /* toKeyframe= */ true);

    verify(spyPeriod).discardBuffer(2_500_000 + clipStartUs, /* toKeyframe= */ true);
  }

  @Test
  public void discardBuffer_positionIsZero_isForwardedWithAdjustedTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    speedProviderMediaPeriod.discardBuffer(/* positionUs= */ clipStartUs, /* toKeyframe= */ true);

    verify(spyPeriod).discardBuffer(/* positionUs= */ clipStartUs, /* toKeyframe= */ true);
  }

  @Test
  public void readDiscontinuity_isForwardedWithAdjustedTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeMediaPeriod.setDiscontinuityPositionUs(1_000_000 + clipStartUs);
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 500_000 + clipStartUs);
    SampleStream sampleStream =
        selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    assertThat(speedProviderMediaPeriod.readDiscontinuity()).isEqualTo(2_000_000 + clipStartUs);
    assertThat(sampleStream.getFlags()).isEqualTo(FLAG_HAS_PREROLL);
    verify(spyPeriod).readDiscontinuity();
  }

  @Test
  public void readDiscontinuity_withNoDiscontinuity_returnsTimeUnset() throws Exception {
    assume().that(clipStartUs).isEqualTo(0);
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 500_000 + clipStartUs);
    SampleStream sampleStream =
        selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    assertThat(speedProviderMediaPeriod.readDiscontinuity()).isEqualTo(C.TIME_UNSET);
    assertThat(sampleStream.getFlags()).isEqualTo(0);
    verify(spyPeriod).readDiscontinuity();
  }

  @Test
  public void seekTo_isForwardedWithAdjustedTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 2_000_000 + clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    long seekResultTimeUs =
        speedProviderMediaPeriod.seekToUs(/* positionUs= */ 3_000_000 + clipStartUs);

    verify(spyPeriod).seekToUs(2_000_000 + clipStartUs);
    assertThat(seekResultTimeUs).isEqualTo(3_000_000 + clipStartUs);
  }

  @Test
  public void getAdjustedSeekPosition_isForwardedWithAdjustedTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeMediaPeriod.setSeekToUsOffset(2000);
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 2_000_000 + clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    long adjustedSeekPositionUs =
        speedProviderMediaPeriod.getAdjustedSeekPositionUs(
            /* positionUs= */ 2_000_000 + clipStartUs, SeekParameters.DEFAULT);

    verify(spyPeriod).getAdjustedSeekPositionUs(1_000_000 + clipStartUs, SeekParameters.DEFAULT);
    assertThat(adjustedSeekPositionUs).isEqualTo(2_002_000 + clipStartUs);
  }

  @Test
  public void continueLoading_isForwardedWithOriginalTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 3_250_000 + clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    speedProviderMediaPeriod.continueLoading(
        new LoadingInfo.Builder().setPlaybackPositionUs(3_250_000 + clipStartUs).build());

    verify(spyPeriod)
        .continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(2_500_000 + clipStartUs).build());
  }

  @Test
  public void continueLoading_withUnsetPlaybackPosition_forwardsTimeUnset() {
    assume().that(clipStartUs).isEqualTo(0);
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);

    speedProviderMediaPeriod.continueLoading(
        new LoadingInfo.Builder().setPlaybackPositionUs(C.TIME_UNSET).build());

    verify(spyPeriod)
        .continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(C.TIME_UNSET).build());
  }

  @Test
  public void reevaluateBuffer_isForwardedWithOriginalTime() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 8000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    MediaPeriod spyPeriod = spy(fakeMediaPeriod);
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            spyPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ 3_250_000 + clipStartUs);
    selectTracksOnMediaPeriodAndTriggerLoading(speedProviderMediaPeriod);

    speedProviderMediaPeriod.reevaluateBuffer(/* positionUs= */ 3_250_000 + clipStartUs);

    verify(spyPeriod).reevaluateBuffer(/* positionUs= */ 2_500_000 + clipStartUs);
  }

  @Test
  public void speedChangingMediaSource_withClippedTimeline_adjustsWindowAndPeriodDurations()
      throws Exception {
    assume().that(clipStartUs).isEqualTo(500_000);
    SpeedProvider speedProvider =
        TestSpeedProvider.createWithStartTimes(
            new long[] {0L, 2_000_000L, 4_000_000L}, new float[] {2f, 4f, 5f});

    Timeline singlePeriodTimeline =
        new SinglePeriodTimeline(
            /* durationUs= */ 3_000_000,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.EMPTY);

    FakeMediaSource fakeMediaSource = new FakeMediaSource(singlePeriodTimeline);
    ClippingMediaSource clippingMediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource).setStartPositionUs(clipStartUs).build();

    SpeedChangingMediaSource source =
        new SpeedChangingMediaSource(
            clippingMediaSource,
            speedProvider,
            new ClippingConfiguration.Builder().setStartPositionUs(clipStartUs).build());

    ConditionVariable latch = new ConditionVariable();
    AtomicReference<Timeline> adjustedTimeline = new AtomicReference<>();

    source.prepareSource(
        (unused, timeline) -> {
          adjustedTimeline.set(timeline);
          latch.open();
        },
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    latch.block(1000);

    Window adjustedWindow = adjustedTimeline.get().getWindow(0, new Window());
    // Duration of speed adjusted window is the speed adjusted clipped duration (2.5s -> 1.125s).
    assertThat(adjustedWindow.durationUs).isEqualTo(1_125_000);
    assertThat(adjustedWindow.positionInFirstPeriodUs).isEqualTo(500_000);

    Period adjustedPeriod = adjustedTimeline.get().getPeriod(0, new Period());
    // Duration of period is not affected by clipping.
    assertThat(adjustedPeriod.durationUs).isEqualTo(1_625_000);
    assertThat(adjustedPeriod.positionInWindowUs).isEqualTo(-500_000);
  }

  @Test
  public void speedChangingMediaSource_adjustsWindowAndPeriodDurations() throws Exception {
    assume().that(clipStartUs).isEqualTo(0);
    Timeline singlePeriodTimeline =
        new SinglePeriodTimeline(
            /* durationUs= */ 2_000_000,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.EMPTY);

    SpeedChangingMediaSource source =
        new SpeedChangingMediaSource(
            new FakeMediaSource(singlePeriodTimeline), SPEED_PROVIDER, ClippingConfiguration.UNSET);

    ConditionVariable latch = new ConditionVariable();
    AtomicReference<Timeline> adjustedTimeline = new AtomicReference<>();

    source.prepareSource(
        (unused, timeline) -> {
          adjustedTimeline.set(timeline);
          latch.open();
        },
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    assertThat(latch.block(1000)).isTrue();

    assertThat(adjustedTimeline.get().getWindow(0, new Window()).durationUs).isEqualTo(3_000_000);
    assertThat(adjustedTimeline.get().getPeriod(0, new Period()).durationUs).isEqualTo(3_000_000);
  }

  @Test
  public void speedProviderMapper_withInvalidSpeedProvider_throws() {
    assume().that(clipStartUs).isEqualTo(0);
    SpeedProvider speedProvider =
        new SpeedProvider() {
          @Override
          public float getSpeed(long timeUs) {
            if (timeUs >= 1_000_000) {
              return 2f;
            }
            return 0.5f;
          }

          @Override
          public long getNextSpeedChangeTimeUs(long timeUs) {
            // If timeUs is a speed change, the next speed change time should point to the following
            // speed change. However, the next speed change at 1_000_000 points to itself, causing
            // an infinite loop.
            if (timeUs > 1_000_000) {
              return C.TIME_UNSET;
            }
            return 1_000_000;
          }
        };

    assertThrows(IllegalStateException.class, () -> new SpeedProviderMapper(speedProvider));
  }

  @Test
  public void requestSampleAvailableNotification_forwardsToChildStream() throws Exception {
    FakeMediaPeriod fakeMediaPeriod =
        createFakeMediaPeriod(
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 500_000 + clipStartUs, C.BUFFER_FLAG_KEY_FRAME)));
    SpeedProviderMediaPeriod speedProviderMediaPeriod =
        new SpeedProviderMediaPeriod(
            fakeMediaPeriod, new SpeedProviderMapper(SPEED_PROVIDER), clipStartUs);
    prepareMediaPeriodSync(speedProviderMediaPeriod, /* positionUs= */ clipStartUs);
    SampleStream[] sampleStreams = new SampleStream[1];
    long unusedPositionUs =
        speedProviderMediaPeriod.selectTracks(
            new ExoTrackSelection[] {
              new FixedTrackSelection(
                  speedProviderMediaPeriod.getTrackGroups().get(0), /* track= */ 0)
            },
            /* mayRetainStreamFlags= */ new boolean[] {false},
            sampleStreams,
            /* streamResetFlags= */ new boolean[] {true},
            /* positionUs= */ 0);
    SampleStream.Listener listener = mock(SampleStream.Listener.class);

    boolean registered = sampleStreams[0].requestSampleAvailableNotification(listener);
    boolean unusedContinue =
        speedProviderMediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(0).build());

    assertThat(registered).isTrue();
    verify(listener).onSampleAvailable();
  }

  private static FakeMediaPeriod createFakeMediaPeriod(
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems) {
    EventDispatcher eventDispatcher =
        new EventDispatcher()
            .withParameters(/* windowIndex= */ 0, new MediaPeriodId(/* periodUid= */ new Object()));
    return new FakeMediaPeriod(
        new TrackGroupArray(new TrackGroup(new Format.Builder().build())),
        new DefaultAllocator(/* trimOnReset= */ false, /* individualAllocationSize= */ 1024),
        (unusedFormat, unusedMediaPeriodId) -> sampleStreamItems,
        eventDispatcher,
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher(),
        /* deferOnPrepared= */ false) {
      @Override
      public long setEndPositionUs(long endPositionUs) {
        return endPositionUs;
      }
    };
  }

  private static void prepareMediaPeriodSync(MediaPeriod mediaPeriod, long positionUs)
      throws Exception {
    CountDownLatch prepareCountDown = new CountDownLatch(1);
    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            prepareCountDown.countDown();
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
          }
        },
        positionUs);
    prepareCountDown.await();
  }

  private static SampleStream selectTracksOnMediaPeriodAndTriggerLoading(MediaPeriod mediaPeriod) {
    ExoTrackSelection selection =
        new FixedTrackSelection(mediaPeriod.getTrackGroups().get(0), /* track= */ 0);
    SampleStream[] streams = new SampleStream[1];
    mediaPeriod.selectTracks(
        /* selections= */ new ExoTrackSelection[] {selection},
        /* mayRetainStreamFlags= */ new boolean[] {false},
        streams,
        /* streamResetFlags= */ new boolean[] {false},
        /* positionUs= */ 0);
    mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    return streams[0];
  }
}
