/*
 * Copyright 2025 The Android Open Source Project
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
package androidx.media3.exoplayer;

import static androidx.media3.exoplayer.RendererCapabilities.ADAPTIVE_NOT_SEAMLESS;
import static androidx.media3.exoplayer.RendererCapabilities.TUNNELING_SUPPORTED;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.sample;
import static androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_DURATION_US;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.play;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.Looper;
import android.util.Pair;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Player.PositionInfo;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.image.ExternallyLoadedImageDecoder;
import androidx.media3.exoplayer.image.ImageDecoder;
import androidx.media3.exoplayer.image.ImageOutput;
import androidx.media3.exoplayer.image.ImageRenderer;
import androidx.media3.exoplayer.mediacodec.ForwardingMediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.video.VideoFrameMetadataListener;
import androidx.media3.test.utils.ExoPlayerTestRunner;
import androidx.media3.test.utils.FakeAudioRenderer;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaPeriod.TrackDataFactory;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeRenderer;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.FakeVideoRenderer;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.media3.test.utils.robolectric.IdlingMediaCodecAdapterFactory;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.truth.Expect;
import com.google.common.util.concurrent.Futures;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.robolectric.annotation.Config;

/** Tests for {@linkplain ExoPlayer#setScrubbingModeEnabled(boolean) scrubbing mode}. */
@RunWith(AndroidJUnit4.class)
public final class ExoPlayerScrubbingTest {

  @Rule
  public ShadowMediaCodecConfig shadowMediaCodecConfig =
      ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

  @Rule public Expect expect = Expect.create();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Test
  public void scrubbingMode_getterWorks() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();

    assertThat(player.isScrubbingModeEnabled()).isFalse();
    player.setScrubbingModeEnabled(true);
    assertThat(player.isScrubbingModeEnabled()).isTrue();
    player.setScrubbingModeEnabled(false);
    assertThat(player.isScrubbingModeEnabled()).isFalse();
    player.release();
  }

  @Test
  public void scrubbingMode_pendingSeekIsNotPreempted() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckPlayingDetectionTimeoutMs(Integer.MAX_VALUE)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setMediaSource(create30Fps2sGop10sDurationVideoSource());
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AtomicInteger frameRenderCounter = new AtomicInteger();
    VideoFrameMetadataListener videoFrameMetadataListener =
        spy(
            new VideoFrameMetadataListener() {
              @Override
              public void onVideoFrameAboutToBeRendered(
                  long presentationTimeUs,
                  long releaseTimeNs,
                  Format format,
                  @Nullable MediaFormat mediaFormat) {
                frameRenderCounter.getAndIncrement();
              }
            });
    player.addVideoFrameMetadataListener(videoFrameMetadataListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(2500);
    player.seekTo(3000);
    player.seekTo(3500);
    // Allow the 2500 and 3500 seeks to complete (the 3000 seek should be dropped).
    advance(player).untilBackgroundThreadCondition(() -> frameRenderCounter.get() > 1);
    // The dropped seek won't be reported immediately, only after exiting scrubbing mode.
    verify(mockAnalyticsListener, never()).onDroppedSeeksWhileScrubbing(any(), anyInt());

    player.seekTo(4000);
    player.seekTo(4500);
    // Disabling scrubbing mode should immediately execute the last received seek (pre-empting a
    // previous one), so we expect the 4500 seek to be resolved and the 4000 seek to be dropped.
    player.setScrubbingModeEnabled(false);
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 4500);
    player.removeVideoFrameMetadataListener(videoFrameMetadataListener);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();
    surface.release();

    ArgumentCaptor<Long> presentationTimeUsCaptor = ArgumentCaptor.forClass(Long.class);
    verify(videoFrameMetadataListener, atLeastOnce())
        .onVideoFrameAboutToBeRendered(presentationTimeUsCaptor.capture(), anyLong(), any(), any());
    assertThat(presentationTimeUsCaptor.getAllValues())
        .containsExactly(2_500_000L, 3_500_000L, 4_500_000L)
        .inOrder();

    // Confirm that even though we dropped some intermediate seeks, every seek request still
    // resulted in a position discontinuity callback.
    ArgumentCaptor<PositionInfo> newPositionCaptor = ArgumentCaptor.forClass(PositionInfo.class);
    verify(mockListener, atLeastOnce())
        .onPositionDiscontinuity(
            /* oldPosition= */ any(),
            newPositionCaptor.capture(),
            eq(Player.DISCONTINUITY_REASON_SEEK));
    assertThat(newPositionCaptor.getAllValues().stream().map(p -> p.positionMs))
        .containsExactly(2500L, 3000L, 3500L, 4000L, 4500L)
        .inOrder();

    // Check the dropped 3000 and 4000 seeks are reported
    verify(mockAnalyticsListener).onDroppedSeeksWhileScrubbing(any(), eq(2));
  }

  @Test
  public void scrubbingMode_withSeeksToDifferentMediaItems_pendingSeekIsNotPreempted()
      throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckPlayingDetectionTimeoutMs(Integer.MAX_VALUE)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setMediaSources(
        ImmutableList.of(
            create30Fps2sGop10sDurationVideoSource(),
            create30Fps2sGop10sDurationVideoSource(),
            create30Fps2sGop10sDurationVideoSource()));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AtomicInteger frameRenderCounter = new AtomicInteger();
    VideoFrameMetadataListener videoFrameMetadataListener =
        spy(
            new VideoFrameMetadataListener() {
              @Override
              public void onVideoFrameAboutToBeRendered(
                  long presentationTimeUs,
                  long releaseTimeNs,
                  Format format,
                  @Nullable MediaFormat mediaFormat) {
                frameRenderCounter.getAndIncrement();
              }
            });
    player.addVideoFrameMetadataListener(videoFrameMetadataListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(0, 2000);
    player.seekTo(2, 3000);
    player.seekTo(1, 4000);
    // Allow the 2000 and 4000 seeks to complete (the 3000 seek should be dropped).
    advance(player).untilBackgroundThreadCondition(() -> frameRenderCounter.get() > 1);
    // The dropped seek won't be reported immediately, only after exiting scrubbing mode.
    verify(mockAnalyticsListener, never()).onDroppedSeeksWhileScrubbing(any(), anyInt());

    player.seekTo(2, 5000);
    player.seekTo(6000);
    // Disabling scrubbing mode should immediately execute the last received seek (pre-empting a
    // previous one), so we expect the 6000 seek to be resolved and the 5000 seek to be dropped.
    player.setScrubbingModeEnabled(false);
    advance(player).untilPosition(/* mediaItemIndex= */ 2, /* positionMs= */ 6000);
    player.removeVideoFrameMetadataListener(videoFrameMetadataListener);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();
    surface.release();

    ArgumentCaptor<Long> presentationTimeUsCaptor = ArgumentCaptor.forClass(Long.class);
    verify(videoFrameMetadataListener, atLeastOnce())
        .onVideoFrameAboutToBeRendered(presentationTimeUsCaptor.capture(), anyLong(), any(), any());
    assertThat(presentationTimeUsCaptor.getAllValues())
        .containsExactly(2_000_000L, 4_000_000L, 6_000_000L)
        .inOrder();

    // Confirm that even though we dropped some intermediate seeks, every seek request still
    // resulted in a position discontinuity callback.
    ArgumentCaptor<PositionInfo> newPositionCaptor = ArgumentCaptor.forClass(PositionInfo.class);
    verify(mockListener, atLeastOnce())
        .onPositionDiscontinuity(
            /* oldPosition= */ any(),
            newPositionCaptor.capture(),
            eq(Player.DISCONTINUITY_REASON_SEEK));
    assertThat(newPositionCaptor.getAllValues().stream().map(p -> p.positionMs))
        .containsExactly(2000L, 3000L, 4000L, 5000L, 6000L)
        .inOrder();

    verify(mockListener, times(1))
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    verify(mockListener, times(3))
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK));

    shadowOf(Looper.getMainLooper()).idle();
    // Check the dropped 3000 and 5000 seeks are reported
    verify(mockAnalyticsListener).onDroppedSeeksWhileScrubbing(any(), eq(2));
  }

  @Test
  public void scrubbingMode_seekAfterDisablingScrubbingMode_preemptsActiveSeek() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckPlayingDetectionTimeoutMs(Integer.MAX_VALUE)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setMediaSources(
        ImmutableList.of(
            create30Fps2sGop10sDurationVideoSource(), create30Fps2sGop10sDurationVideoSource()));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AtomicInteger frameRenderCounter = new AtomicInteger();
    VideoFrameMetadataListener videoFrameMetadataListener =
        spy(
            new VideoFrameMetadataListener() {
              @Override
              public void onVideoFrameAboutToBeRendered(
                  long presentationTimeUs,
                  long releaseTimeNs,
                  Format format,
                  @Nullable MediaFormat mediaFormat) {
                frameRenderCounter.getAndIncrement();
              }
            });

    player.addVideoFrameMetadataListener(videoFrameMetadataListener);

    player.pause();
    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(0, 2000);
    player.seekTo(0, 3000);
    player.setScrubbingModeEnabled(false);
    player.seekTo(1, 4000);
    // The 2000 and 3000 seeks should be dropped.
    advance(player).untilBackgroundThreadCondition(() -> frameRenderCounter.get() > 0);
    player.removeVideoFrameMetadataListener(videoFrameMetadataListener);
    play(player).untilState(Player.STATE_ENDED);
    player.release();
    surface.release();

    ArgumentCaptor<Long> presentationTimeUsCaptor = ArgumentCaptor.forClass(Long.class);
    verify(videoFrameMetadataListener, atLeastOnce())
        .onVideoFrameAboutToBeRendered(presentationTimeUsCaptor.capture(), anyLong(), any(), any());
    assertThat(presentationTimeUsCaptor.getAllValues()).containsExactly(4_000_000L);

    // Confirm that even though we dropped some intermediate seeks, every seek request still
    // resulted in a position discontinuity callback.
    ArgumentCaptor<PositionInfo> newPositionCaptor = ArgumentCaptor.forClass(PositionInfo.class);
    verify(mockListener, atLeastOnce())
        .onPositionDiscontinuity(
            /* oldPosition= */ any(),
            newPositionCaptor.capture(),
            eq(Player.DISCONTINUITY_REASON_SEEK));
    assertThat(newPositionCaptor.getAllValues().stream().map(p -> p.positionMs))
        .containsExactly(2000L, 3000L, 4000L)
        .inOrder();

    verify(mockListener, times(1))
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    verify(mockListener, times(1))
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK));

    shadowOf(Looper.getMainLooper()).idle();
    // The 2000 seek was dropped when disabling scrubbing mode so it should be reported(the 3000
    // seek was dropped after).
    verify(mockAnalyticsListener).onDroppedSeeksWhileScrubbing(any(), eq(1));
  }

  /**
   * TODO: b/451939261- Adjust expected test behavior when skip intermittent seeks is supported for
   * scrubbing image playback.
   */
  @Test
  public void scrubbingMode_withThumbnails_pendingSeekIsPreempted() throws Exception {
    List<Pair<Long, Bitmap>> renderedBitmaps = new ArrayList<>();
    ImageDecoder.Factory fakeDecoderFactory =
        new ExternallyLoadedImageDecoder.Factory(request -> {
          /*
           * Thumbnail grid image is as depicted below.
           *    0 1 2 3 4 5 6 7 8
           *    -----------------
           * 0 | T0  | T1  | T2  |
           * 1 |     |     |     |
           *    -----------------
           * 2 | T3  | T4  | T5  |
           * 3 |     |     |     |
           *    -----------------
           */
          Bitmap bm = Bitmap.createBitmap(/* width= */ 9, /* height= */ 4, Bitmap.Config.ARGB_8888);
          bm.setPixel(1, 2, Color.rgb(100, 0, 0));
          bm.setPixel(4, 3, Color.rgb(0, 100, 0));
          return Futures.immediateFuture(bm);
        });
    ImageOutput queuingImageOutput =
        new ImageOutput() {
          @Override
          public void onImageAvailable(long presentationTimeUs, Bitmap bitmap) {
            renderedBitmaps.add(Pair.create(presentationTimeUs, bitmap));
          }

          @Override
          public void onDisabled() {
            // Do nothing.
          }
        };
    ImageRenderer renderer = new ImageRenderer(fakeDecoderFactory, queuingImageOutput);
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            // Set to retain back buffer else thumbnail will be discarded after successful render as
            // FakeMediaPeriod does not "reload".
            .setLoadControl(new DefaultLoadControl.Builder().setBackBuffer(0, true).build())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .setRenderers(renderer)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setMediaSource(create60sDurationImageSource());
    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> !renderedBitmaps.isEmpty());

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(10_000L);
    player.seekTo(20_000L);
    player.seekTo(30_000L);

    // Wait for 10s and 30s seeks to complete.
    advance(player).untilBackgroundThreadCondition(() -> renderedBitmaps.size() > 2);

    player.seekTo(40_000L);
    player.seekTo(50_000L);
    // Disabling scrubbing mode should immediately execute the last received seek (pre-empting a
    // previous one), so we expect the 50s seek to be resolved and the 40s seek to be dropped.
    player.setScrubbingModeEnabled(false);
    advance(player).untilBackgroundThreadCondition(() -> renderedBitmaps.size() > 2);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();
    surface.release();

    assertThat(renderedBitmaps).hasSize(4);
    assertThat(renderedBitmaps.get(1).first).isEqualTo(10_000_000L);
    assertThat(renderedBitmaps.get(2).first).isEqualTo(30_000_000L);
    assertThat(renderedBitmaps.get(3).first).isEqualTo(50_000_000L);

    // Confirm every seek request still resulted in a position discontinuity callback.
    ArgumentCaptor<PositionInfo> newPositionCaptor = ArgumentCaptor.forClass(PositionInfo.class);
    verify(mockListener, atLeastOnce())
        .onPositionDiscontinuity(
            /* oldPosition= */ any(),
            newPositionCaptor.capture(),
            eq(Player.DISCONTINUITY_REASON_SEEK));
    assertThat(newPositionCaptor.getAllValues().stream().map(p -> p.positionMs))
        .containsExactly(10_000L, 20_000L, 30_000L, 40_000L, 50_000L)
        .inOrder();

    // Check the dropped 20000 and 40000 seeks are reported.
    verify(mockAnalyticsListener).onDroppedSeeksWhileScrubbing(any(), eq(2));
  }

  @Test
  public void scrubbingMode_disablesAudioTrack_masksTrackSelectionParameters() throws Exception {
    Timeline timeline = new FakeTimeline();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    TrackSelectionParameters trackSelectionParametersBeforeScrubbingMode =
        player.getTrackSelectionParameters();
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    verify(mockAnalyticsListener).onAudioDisabled(any(), any());
    verify(mockAnalyticsListener)
        .onRendererReadyChanged(any(), anyInt(), eq(C.TRACK_TYPE_AUDIO), eq(false));
    assertThat(player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    assertThat(player.getTrackSelectionParameters())
        .isEqualTo(trackSelectionParametersBeforeScrubbingMode);

    player.setScrubbingModeEnabled(false);
    // Audio remains logically selected synchronously as suppression clears on scrubbing exit.
    assertThat(player.getPlaybackSuppressionReason())
        .isEqualTo(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    assertThat(player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    advance(player).untilPendingCommandsAreFullyHandled();
    verify(mockAnalyticsListener).onAudioEnabled(any(), any());
    verify(mockAnalyticsListener)
        .onRendererReadyChanged(any(), anyInt(), eq(C.TRACK_TYPE_AUDIO), eq(true));
    assertThat(player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    assertThat(player.getTrackSelectionParameters())
        .isEqualTo(trackSelectionParametersBeforeScrubbingMode);
    verify(mockAnalyticsListener, never()).onTracksChanged(any(), any());
    verify(mockAnalyticsListener, never()).onTrackSelectionParametersChanged(any(), any());

    player.release();
    surface.release();
  }

  @Test
  public void scrubbingMode_flagDisabled_updatesTracksOnScrubbingTransitions() throws Exception {
    Flags.disableFlag(Flags.FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING);
    Timeline timeline = new FakeTimeline();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    TrackSelectionParameters trackSelectionParametersBeforeScrubbingMode =
        player.getTrackSelectionParameters();
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    verify(mockAnalyticsListener).onAudioDisabled(any(), any());
    verify(mockAnalyticsListener)
        .onRendererReadyChanged(any(), anyInt(), eq(C.TRACK_TYPE_AUDIO), eq(false));
    verify(mockAnalyticsListener)
        .onTracksChanged(any(), argThat(t -> !t.isTypeSelected(C.TRACK_TYPE_AUDIO)));
    assertThat(player.getTrackSelectionParameters())
        .isEqualTo(trackSelectionParametersBeforeScrubbingMode);

    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    verify(mockAnalyticsListener).onAudioEnabled(any(), any());
    verify(mockAnalyticsListener)
        .onRendererReadyChanged(any(), anyInt(), eq(C.TRACK_TYPE_AUDIO), eq(true));
    verify(mockAnalyticsListener)
        .onTracksChanged(any(), argThat(t -> t.isTypeSelected(C.TRACK_TYPE_AUDIO)));
    assertThat(player.getTrackSelectionParameters())
        .isEqualTo(trackSelectionParametersBeforeScrubbingMode);
    verify(mockAnalyticsListener, never()).onTrackSelectionParametersChanged(any(), any());

    player.release();
    surface.release();
  }

  @Test
  public void enableAudioDuringScrubbing_updatesTracksAndEnablesAudioOnExit() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build());
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();

    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean audioSelectedDuringScrub = player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
    verify(mockAnalyticsListener, never()).onAudioEnabled(any(), any());
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean audioSelectedAfterScrub = player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
    player.release();
    surface.release();

    assertThat(audioSelectedDuringScrub).isTrue();
    assertThat(audioSelectedAfterScrub).isTrue();
    ArgumentCaptor<Tracks> tracksCaptor = ArgumentCaptor.forClass(Tracks.class);
    verify(mockAnalyticsListener).onTracksChanged(any(), tracksCaptor.capture());
    assertThat(tracksCaptor.getValue().isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    verify(mockAnalyticsListener).onAudioEnabled(any(), any());
  }

  @Test
  public void scrubbingMode_seekToVideoOnlyItem_updatesCurrentTracks() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 500);
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean videoSelectedOnVideoOnlyItem =
        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO);
    boolean audioSelectedOnVideoOnlyItem =
        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    assertThat(videoSelectedOnVideoOnlyItem).isTrue();
    assertThat(audioSelectedOnVideoOnlyItem).isFalse();
    verify(mockAnalyticsListener, times(1))
        .onTracksChanged(
            any(),
            argThat(t ->
                t.isTypeSelected(C.TRACK_TYPE_VIDEO) && !t.isTypeSelected(C.TRACK_TYPE_AUDIO)));
    verify(mockAnalyticsListener, never()).onAudioEnabled(any(), any());
  }

  @Test
  public void scrubbingMode_enabledBeforePrepare_keepsAudioSelectedInTracks() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setScrubbingModeEnabled(true);

    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean audioSelectedWhileScrubbing =
        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
    verify(mockAnalyticsListener, never()).onAudioEnabled(any(), any());
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    assertThat(audioSelectedWhileScrubbing).isTrue();
    ArgumentCaptor<Tracks> tracksCaptor = ArgumentCaptor.forClass(Tracks.class);
    verify(mockAnalyticsListener).onTracksChanged(any(), tracksCaptor.capture());
    assertThat(tracksCaptor.getValue().isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    verify(mockAnalyticsListener).onAudioEnabled(any(), any());
  }

  @Test
  public void scrubbingMode_customTrackSelector_disablesAudioTrack() throws Exception {
    DefaultTrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext()) {
          @Override
          public boolean isSetParametersSupported() {
            return false;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setTrackSelector(trackSelector)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean audioSelectedWhileScrubbing =
        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    assertThat(audioSelectedWhileScrubbing).isTrue();
    verify(mockAnalyticsListener).onAudioDisabled(any(), any());
    verify(mockAnalyticsListener).onAudioEnabled(any(), any());
    verify(mockAnalyticsListener, never()).onTracksChanged(any(), any());
  }

  @Test
  public void scrubbingMode_doesNotSelectAudioStreamInMediaPeriod() throws Exception {
    List<Boolean> audioStreamSelectedCalls = new ArrayList<>();
    FakeMediaSource mediaSource =
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT) {
          @Override
          protected FakeMediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                /* singleSampleTimeUs= */ 0,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              public long selectTracks(
                  @Nullable ExoTrackSelection[] selections,
                  boolean[] mayRetainStreamFlags,
                  @Nullable SampleStream[] streams,
                  boolean[] streamResetFlags,
                  long positionUs) {
                boolean hasAudioSelection = false;
                for (@Nullable ExoTrackSelection selection : selections) {
                  if (selection != null
                      && MimeTypes.isAudio(selection.getFormat(/* index= */ 0).sampleMimeType)) {
                    hasAudioSelection = true;
                  }
                }
                audioStreamSelectedCalls.add(hasAudioSelection);
                return super.selectTracks(
                    selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs);
              }
            };
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(mediaSource);
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean audioSelectedAfterDisableDuringScrub =
        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean audioSelectedAfterEnableDuringScrub =
        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    assertThat(audioSelectedAfterDisableDuringScrub).isFalse();
    assertThat(audioSelectedAfterEnableDuringScrub).isTrue();
    assertThat(audioStreamSelectedCalls).containsExactly(true, false, false, false, true).inOrder();
  }

  @Test
  public void scrubbingMode_tunnelingEnabled_disablesVideoTunneling() throws Exception {
    List<Boolean> videoTunnelingStates = new ArrayList<>();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public @Capabilities int supportsFormat(Format format) {
            return MimeTypes.isVideo(format.sampleMimeType)
                ? RendererCapabilities.create(
                    C.FORMAT_HANDLED, ADAPTIVE_NOT_SEAMLESS, TUNNELING_SUPPORTED)
                : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
          }

          @Override
          protected void onEnabled(boolean joining, boolean mayRenderStartOfStream) {
            videoTunnelingStates.add(getConfiguration().tunneling);
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public @Capabilities int supportsFormat(Format format) {
            return MimeTypes.isAudio(format.sampleMimeType)
                ? RendererCapabilities.create(
                    C.FORMAT_HANDLED, ADAPTIVE_NOT_SEAMLESS, TUNNELING_SUPPORTED)
                : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
          }
        };
    DefaultTrackSelector trackSelector =
        new DefaultTrackSelector(ApplicationProvider.getApplicationContext());
    trackSelector.setParameters(
        trackSelector.buildUponParameters().setTunnelingEnabled(true).build());
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setRenderers(videoRenderer, audioRenderer)
            .setTrackSelector(trackSelector)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(videoTunnelingStates).containsExactly(true, false, true).inOrder();
  }

  @Test
  public void setScrubbingModeEnabledFalse_queuedSeekThrows_reEnablesAudioOnReprepare()
      throws Exception {
    AtomicBoolean throwOnQueuedSeekReset = new AtomicBoolean();
    AtomicInteger resetsBeforeThrow = new AtomicInteger();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onPositionReset(
              long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
              throws ExoPlaybackException {
            if (throwOnQueuedSeekReset.get()
                && resetsBeforeThrow.getAndDecrement() == 0
                && throwOnQueuedSeekReset.compareAndSet(true, false)) {
              throw ExoPlaybackException.createForRenderer(
                  new IllegalStateException("Queued scrub seek failure"),
                  getName(),
                  /* rendererIndex= */ 0,
                  /* rendererFormat= */ null,
                  C.FORMAT_HANDLED,
                  /* mediaPeriodId= */ null,
                  /* isRecoverable= */ false,
                  PlaybackException.ERROR_CODE_UNSPECIFIED);
            }
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
          }
        };
    FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setRenderers(videoRenderer, audioRenderer)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(audioRenderer.getState()).isEqualTo(Renderer.STATE_DISABLED);

    resetsBeforeThrow.set(1);
    throwOnQueuedSeekReset.set(true);
    player.seekTo(/* positionMs= */ 2000);
    player.seekTo(/* positionMs= */ 3000);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPlayerError();
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    assertThat(audioRenderer.getState()).isEqualTo(Renderer.STATE_STARTED);
    player.release();
  }

  @Test
  public void
      disableTracksDuringScrubbingMode_typeThatIsDisabledByScrubbing_staysDisabledAfterScrubbing()
          throws Exception {
    Timeline timeline = new FakeTimeline();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    // Use InOrder so we can 'consume' verifications (see never() comment below).
    InOrder analyticsListenerInOrder = inOrder(mockAnalyticsListener);
    analyticsListenerInOrder.verify(mockAnalyticsListener).onAudioDisabled(any(), any());
    // Manually disable the audio track which is already temporarily disabled by scrubbing mode.
    // The logical track selection updates immediately, and the audio track stays disabled after
    // scrubbing mode ends.
    TrackSelectionParameters newTrackSelectionParameters =
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build();
    player.setTrackSelectionParameters(newTrackSelectionParameters);
    assertThat(player.getTrackSelectionParameters()).isEqualTo(newTrackSelectionParameters);
    analyticsListenerInOrder
        .verify(mockAnalyticsListener)
        .onTrackSelectionParametersChanged(any(), eq(newTrackSelectionParameters));
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO)).isFalse();
    analyticsListenerInOrder
        .verify(mockAnalyticsListener)
        .onTracksChanged(any(), argThat(t -> !t.isTypeSelected(C.TRACK_TYPE_AUDIO)));

    player.setScrubbingModeEnabled(false);
    assertThat(player.getTrackSelectionParameters()).isEqualTo(newTrackSelectionParameters);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO)).isFalse();
    // This is never() because the InOrder verification above already 'consumed' the
    // expected onTrackSelectionParametersChanged call above, and we want to assert it's not fired
    // again when we leave scrubbing mode.
    analyticsListenerInOrder
        .verify(mockAnalyticsListener, never())
        .onTrackSelectionParametersChanged(any(), any());
    analyticsListenerInOrder.verify(mockAnalyticsListener, never()).onTracksChanged(any(), any());
    analyticsListenerInOrder.verify(mockAnalyticsListener, never()).onAudioEnabled(any(), any());

    player.release();
    surface.release();
  }

  @Test
  public void
      disableTracksDuringScrubbingMode_typeThatIsNotDisabledByScrubbing_immediatelyDisabled()
          throws Exception {
    Timeline timeline = new FakeTimeline();
    TestExoPlayerBuilder playerBuilder =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE);
    ExoPlayer player =
        playerBuilder
            .setRenderersFactory(
                (eventHandler,
                    videoRendererEventListener,
                    audioRendererEventListener,
                    textRendererOutput,
                    metadataRendererOutput) -> {
                  HandlerWrapper clockAwareHandler =
                      playerBuilder
                          .getClock()
                          .createHandler(eventHandler.getLooper(), /* callback= */ null);
                  return new Renderer[] {
                    new FakeVideoRenderer(clockAwareHandler, videoRendererEventListener),
                    new FakeAudioRenderer(clockAwareHandler, audioRendererEventListener),
                    new FakeRenderer(C.TRACK_TYPE_TEXT)
                  };
                })
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    Format textFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.TEXT_VTT)
            .setLanguage("en")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build();
    player.setMediaSource(
        new FakeMediaSource(
            timeline,
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            textFormat));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    // Use InOrder so we can 'consume' verifications (see never() comment below).
    InOrder analyticsListenerInOrder = inOrder(mockAnalyticsListener);
    verify(mockAnalyticsListener).onAudioDisabled(any(), any());
    // Manually disable the text track. This should be immediately disabled, and remain disabled
    // after scrubbing mode ends.
    TrackSelectionParameters newTrackSelectionParameters =
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build();
    player.setTrackSelectionParameters(newTrackSelectionParameters);
    assertThat(player.getTrackSelectionParameters()).isEqualTo(newTrackSelectionParameters);
    analyticsListenerInOrder
        .verify(mockAnalyticsListener)
        .onTrackSelectionParametersChanged(any(), eq(newTrackSelectionParameters));
    advance(player).untilPendingCommandsAreFullyHandled();
    analyticsListenerInOrder
        .verify(mockAnalyticsListener)
        .onRendererReadyChanged(any(), anyInt(), eq(C.TRACK_TYPE_TEXT), eq(false));

    player.setScrubbingModeEnabled(false);
    assertThat(player.getTrackSelectionParameters()).isEqualTo(newTrackSelectionParameters);
    advance(player).untilPendingCommandsAreFullyHandled();
    // This is never() because the InOrder verification above already 'consumed' the
    // expected onTrackSelectionParametersChanged call above, and we want to assert it's not fired
    // again when we leave scrubbing mode.
    analyticsListenerInOrder
        .verify(mockAnalyticsListener, never())
        .onTrackSelectionParametersChanged(any(), any());
    analyticsListenerInOrder.verify(mockAnalyticsListener).onAudioEnabled(any(), any());

    player.release();
    surface.release();
  }

  @Test
  public void customizeDisabledTracks_beforeScrubbingModeEnabled() throws Exception {
    Timeline timeline = new FakeTimeline();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    // Prevent any tracks being disabled during scrubbing
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder().setDisabledTrackTypes(ImmutableSet.of()).build();
    player.setScrubbingModeParameters(scrubbingModeParameters);
    assertThat(player.getScrubbingModeParameters()).isEqualTo(scrubbingModeParameters);
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    TrackSelectionParameters initialParameters = player.getTrackSelectionParameters();

    player.setScrubbingModeEnabled(true);
    TrackSelectionParameters parametersDuringScrubbing = player.getTrackSelectionParameters();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(parametersDuringScrubbing).isEqualTo(initialParameters);
    verify(mockAnalyticsListener, never()).onAudioDisabled(any(), any());

    player.release();
    surface.release();
  }

  @Test
  public void customizeDisabledTracks_duringScrubbingMode() throws Exception {
    Timeline timeline = new FakeTimeline();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();

    // Prevent any tracks being disabled during scrubbing
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder().setDisabledTrackTypes(ImmutableSet.of()).build();
    player.setScrubbingModeParameters(scrubbingModeParameters);

    assertThat(player.getScrubbingModeParameters()).isEqualTo(scrubbingModeParameters);
    advance(player).untilPendingCommandsAreFullyHandled();
    // Check that the audio track gets re-enabled, because the parameters changed to configure this.
    verify(mockAnalyticsListener).onAudioEnabled(any(), any());
    verify(mockAnalyticsListener, never()).onTracksChanged(any(), any());

    player.release();
    surface.release();
  }

  @Test
  public void fractionalSeekTolerance_isPropagated() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckPlayingDetectionTimeoutMs(Integer.MAX_VALUE)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    player.setScrubbingModeParameters(
        new ScrubbingModeParameters.Builder()
            .setFractionalSeekTolerance(/* toleranceBefore= */ 0.1, /* toleranceAfter= */ 0.1)
            .build());
    player.setMediaSource(create30Fps2sGop10sDurationVideoSource());
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    VideoFrameMetadataListener mockVideoFrameMetadataListener =
        mock(VideoFrameMetadataListener.class);
    player.addVideoFrameMetadataListener(mockVideoFrameMetadataListener);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(2500);
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 2000);
    player.setScrubbingModeEnabled(false);
    player.removeVideoFrameMetadataListener(mockVideoFrameMetadataListener);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();
    surface.release();

    verify(mockVideoFrameMetadataListener)
        .onVideoFrameAboutToBeRendered(eq(2_000_000L), anyLong(), any(), any());
  }

  @Test
  @Config(minSdk = 29) // TODO: b/511134574 - Get this test passing on all API levels.
  public void operatingRateOverride_propagatedToMediaCodec() throws Exception {
    AtomicReference<MediaCodecAdapter> spyVideoMediaCodecAdapter = new AtomicReference<>();
    ExoPlayer player = createPlayerWithSpyVideoCodecAdapter(spyVideoMediaCodecAdapter);
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    AtomicLong lastRenderedFrameTimeUs = new AtomicLong(C.TIME_UNSET);
    player.addVideoFrameMetadataListener((presentationTimeUs, releaseTimeNs, format, mediaFormat) ->
        lastRenderedFrameTimeUs.set(presentationTimeUs));
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 800);
    advance(player).untilBackgroundThreadCondition(() -> lastRenderedFrameTimeUs.get() >= 800_000L);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    ArgumentCaptor<Bundle> codecParametersCaptor = ArgumentCaptor.forClass(Bundle.class);
    verify(spyVideoMediaCodecAdapter.get(), times(2))
        .setParameters(codecParametersCaptor.capture());
    List<Bundle> mediaCodecParameters = codecParametersCaptor.getAllValues();
    assertThat(mediaCodecParameters.get(0).containsKey(MediaFormat.KEY_OPERATING_RATE)).isTrue();
    assertThat(mediaCodecParameters.get(0).getFloat(MediaFormat.KEY_OPERATING_RATE)).isEqualTo(960);
    assertThat(mediaCodecParameters.get(1).containsKey(MediaFormat.KEY_OPERATING_RATE)).isTrue();
    assertThat(mediaCodecParameters.get(1).getFloat(MediaFormat.KEY_OPERATING_RATE))
        .isWithin(0.01f)
        .of(29.97f);
  }

  @Test
  public void operatingRateIncreaseDisabled() throws Exception {
    AtomicReference<MediaCodecAdapter> spyVideoMediaCodecAdapter = new AtomicReference<>();
    ExoPlayer player = createPlayerWithSpyVideoCodecAdapter(spyVideoMediaCodecAdapter);
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    AtomicLong lastRenderedFrameTimeUs = new AtomicLong(C.TIME_UNSET);
    player.addVideoFrameMetadataListener((presentationTimeUs, releaseTimeNs, format, mediaFormat) ->
        lastRenderedFrameTimeUs.set(presentationTimeUs));
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.setScrubbingModeParameters(
        player
            .getScrubbingModeParameters()
            .buildUpon()
            .setShouldIncreaseCodecOperatingRate(false)
            .build());
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 800);
    advance(player).untilBackgroundThreadCondition(() -> lastRenderedFrameTimeUs.get() >= 800_000L);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    verify(spyVideoMediaCodecAdapter.get(), never())
        .setParameters(argThat(b -> b.containsKey(MediaFormat.KEY_OPERATING_RATE)));
  }

  @Test
  public void dynamicSchedulingInScrubbingMode_renderCalledMoreFrequentlyThan10ms()
      throws Exception {
    Flags.disableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Context context = ApplicationProvider.getApplicationContext();
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_VIDEO),
            /* durationToProgressUs= */ 2_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 500);
    renderCounter.set(0);
    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 800);

    // With dynamic scheduling enabled in scrubbing mode, the 2ms renderer duration should be used
    // (150 render calls in 300ms).
    assertThat(renderCounter.get()).isEqualTo(150);

    player.release();
  }

  @Test
  public void dynamicSchedulingDisabledInScrubbingMode_usesDefaultIdleSchedulingInterval()
      throws Exception {
    Flags.disableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Context context = ApplicationProvider.getApplicationContext();
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_VIDEO),
            /* durationToProgressUs= */ 2_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.setScrubbingModeParameters(
        new ScrubbingModeParameters.Builder().setShouldEnableDynamicScheduling(false).build());
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 1000);
    renderCounter.set(0);
    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 4000);

    // Dynamic scheduling is disabled, so the 2ms renderer duration is ignored and the default
    // static idle scheduling interval (1000ms) is used (3 render calls in 3000ms).
    assertThat(renderCounter.get()).isEqualTo(3);

    player.release();
  }

  @Test
  @Config(sdk = 34)
  public void decodeOnlyInScrubbingMode_fewerOutputBuffers() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Clock clock = new FakeClock(/* isAutoAdvancing= */ true);
    MediaCodecAdapter.Factory codecAdapterFactory =
        new IdlingMediaCodecAdapterFactory(context, clock);
    AtomicReference<BufferCountingCodecAdapter> bufferCountingCodecAdapter =
        new AtomicReference<>();
    DefaultRenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected MediaCodecAdapter.Factory getCodecAdapterFactory() {
            return configuration -> {
              MediaCodecAdapter codecAdapter = codecAdapterFactory.createAdapter(configuration);
              if (MimeTypes.isVideo(configuration.codecInfo.mimeType)) {
                codecAdapter = new BufferCountingCodecAdapter(codecAdapter);
                checkState(
                    bufferCountingCodecAdapter.compareAndSet(
                        /* expectedValue= */ null,
                        /* newValue= */ (BufferCountingCodecAdapter) codecAdapter));
              }
              return codecAdapter;
            };
          }
        };
    // This test needs to include MCVR, so we don't use TestExoPlayerBuilder (which uses
    // FakeVideoRenderer).
    ExoPlayer player = new ExoPlayer.Builder(context, renderersFactory).setClock(clock).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(create30Fps2sGop10sDurationVideoSource());
    AtomicBoolean firstFrameRendered = new AtomicBoolean();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onRenderedFirstFrame() {
            firstFrameRendered.set(true);
          }
        });
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilBackgroundThreadCondition(firstFrameRendered::get);
    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    firstFrameRendered.set(false);
    bufferCountingCodecAdapter.get().inputBufferQueuedCount.set(0);
    bufferCountingCodecAdapter.get().outputBufferDequeuedCount.set(0);
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 1900);
    advance(player).untilBackgroundThreadCondition(firstFrameRendered::get);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    expect.that(bufferCountingCodecAdapter.get().inputBufferQueuedCount.get()).isWithin(2).of(58);
    expect.that(bufferCountingCodecAdapter.get().outputBufferDequeuedCount.get()).isLessThan(4);
  }

  @Test
  @Config(sdk = 34)
  public void decodeOnlyInScrubbingMode_seekToEnd_lastFrameRendered() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Clock clock = new FakeClock(/* isAutoAdvancing= */ true);
    MediaCodecAdapter.Factory codecAdapterFactory =
        new IdlingMediaCodecAdapterFactory(context, clock);
    DefaultRenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected MediaCodecAdapter.Factory getCodecAdapterFactory() {
            return codecAdapterFactory;
          }
        };
    // This test needs to include MCVR, so we don't use TestExoPlayerBuilder (which uses
    // FakeVideoRenderer).
    ExoPlayer player = new ExoPlayer.Builder(context, renderersFactory).setClock(clock).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(create30Fps2sGop10sDurationVideoSource());
    AtomicBoolean firstFrameRendered = new AtomicBoolean();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onRenderedFirstFrame() {
            firstFrameRendered.set(true);
          }
        });
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilBackgroundThreadCondition(firstFrameRendered::get);

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    firstFrameRendered.set(false);
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ player.getDuration());
    advance(player).untilBackgroundThreadCondition(firstFrameRendered::get);
    player.release();
    surface.release();
  }

  @Test
  public void decodeOnlyDisabledInScrubbingMode_similarInputAndOutputBufferCount()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Clock clock = new FakeClock(/* isAutoAdvancing= */ true);
    MediaCodecAdapter.Factory codecAdapterFactory =
        new IdlingMediaCodecAdapterFactory(context, clock);
    AtomicReference<BufferCountingCodecAdapter> bufferCountingCodecAdapter =
        new AtomicReference<>();
    DefaultRenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected MediaCodecAdapter.Factory getCodecAdapterFactory() {
            return configuration -> {
              MediaCodecAdapter codecAdapter = codecAdapterFactory.createAdapter(configuration);
              if (MimeTypes.isVideo(configuration.codecInfo.mimeType)) {
                codecAdapter = new BufferCountingCodecAdapter(codecAdapter);
                checkState(
                    bufferCountingCodecAdapter.compareAndSet(
                        /* expectedValue= */ null,
                        /* newValue= */ (BufferCountingCodecAdapter) codecAdapter));
              }
              return codecAdapter;
            };
          }
        };
    // This test needs to include MCVR, so we don't use TestExoPlayerBuilder (which uses
    // FakeVideoRenderer).
    ExoPlayer player = new ExoPlayer.Builder(context, renderersFactory).setClock(clock).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    player.setMediaSource(create30Fps2sGop10sDurationVideoSource());
    player.setScrubbingModeParameters(
        new ScrubbingModeParameters.Builder().setUseDecodeOnlyFlag(false).build());
    AtomicBoolean firstFrameRendered = new AtomicBoolean();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onRenderedFirstFrame() {
            firstFrameRendered.set(true);
          }
        });
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilBackgroundThreadCondition(firstFrameRendered::get);
    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    firstFrameRendered.set(false);
    bufferCountingCodecAdapter.get().inputBufferQueuedCount.set(0);
    bufferCountingCodecAdapter.get().outputBufferDequeuedCount.set(0);
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 1900);
    advance(player).untilBackgroundThreadCondition(firstFrameRendered::get);
    player.setScrubbingModeEnabled(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface.release();

    expect.that(bufferCountingCodecAdapter.get().inputBufferQueuedCount.get()).isWithin(2).of(58);
    expect
        .that(bufferCountingCodecAdapter.get().outputBufferDequeuedCount.get())
        .isWithin(2)
        .of(58);
  }

  @Test
  public void
      scrubbingMode_seekIntoAudioOnlyPortionOfMergingMediaSource_doesNotHangSubsequentSeeks()
          throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setStuckPlayingDetectionTimeoutMs(Integer.MAX_VALUE)
            .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
            .build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));
    player.setVideoSurface(surface);
    // Create a source where the video track ends early to provide an 'audio-only' portion.
    FakeMediaSource audioSource =
        createFakeMediaSource(ExoPlayerTestRunner.AUDIO_FORMAT, /* durationUs= */ 1_000_000L);
    FakeMediaSource videoSource1 =
        createFakeMediaSource(ExoPlayerTestRunner.VIDEO_FORMAT, /* durationUs= */ 1_000_000L);
    FakeMediaSource videoSource2 =
        createFakeMediaSource(ExoPlayerTestRunner.VIDEO_FORMAT, /* durationUs= */ 500_000L);
    MergingMediaSource mergingSource1 =
        new MergingMediaSource(
            /* adjustPeriodTimeOffsets= */ false,
            /* clipDurations= */ false,
            videoSource1,
            audioSource);
    MergingMediaSource mergingSource2 =
        new MergingMediaSource(
            /* adjustPeriodTimeOffsets= */ false,
            /* clipDurations= */ false,
            videoSource2,
            audioSource);
    player.setMediaSources(ImmutableList.of(mergingSource1, mergingSource2));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    List<Long> renderedFrames = new ArrayList<>();
    player.addVideoFrameMetadataListener((presentationTimeUs, releaseTimeNs, format, mediaFormat) ->
        renderedFrames.add(presentationTimeUs));

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 800);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 500);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilBackgroundThreadCondition(() -> renderedFrames.contains(500_000L));

    player.release();
    surface.release();
  }

  private static ExoPlayer createPlayerWithSpyVideoCodecAdapter(
      AtomicReference<MediaCodecAdapter> spyVideoMediaCodecAdapter) {
    Context context = ApplicationProvider.getApplicationContext();
    Clock clock = new FakeClock(/* isAutoAdvancing= */ true);
    MediaCodecAdapter.Factory codecAdapterFactory =
        new IdlingMediaCodecAdapterFactory(context, clock);
    DefaultRenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected MediaCodecAdapter.Factory getCodecAdapterFactory() {
            return configuration -> {
              MediaCodecAdapter codecAdapter = codecAdapterFactory.createAdapter(configuration);
              if (MimeTypes.isVideo(configuration.codecInfo.mimeType)) {
                codecAdapter = mock(MediaCodecAdapter.class, delegatesTo(codecAdapter));
                checkState(
                    spyVideoMediaCodecAdapter.compareAndSet(
                        /* expectedValue= */ null, /* newValue= */ codecAdapter));
              }
              return codecAdapter;
            };
          }
        };
    // These tests need to include MCVR, so we don't use TestExoPlayerBuilder (which uses
    // FakeVideoRenderer). Disable stuck buffering detection because loading asset media uses a
    // background Loader thread while FakeClock auto-advances.
    return new ExoPlayer.Builder(context, renderersFactory)
        .setClock(clock)
        .setStuckBufferingDetectionTimeoutMs(Integer.MAX_VALUE)
        .setStuckSuppressedDetectionTimeoutMs(Integer.MAX_VALUE)
        .build();
  }

  private static FakeMediaSource createFakeMediaSource(Format format, long durationUs) {
    return new FakeMediaSource.Builder()
        .setTimeline(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setWindowPositionInFirstPeriodUs(0)
                    .setDurationUs(durationUs)
                    .build()))
        .setFormats(format)
        .setTrackDataFactory(
            TrackDataFactory.samplesWithRateDurationAndKeyframeInterval(
                /* initialSampleTimeUs= */ 0,
                /* sampleRate= */ 30,
                /* durationUs= */ durationUs,
                /* keyFrameInterval= */ 1))
        .build();
  }

  private static FakeMediaSource create30Fps2sGop10sDurationVideoSource() {
    return new FakeMediaSource.Builder()
        .setTimeline(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder().setWindowPositionInFirstPeriodUs(0).build()))
        .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
        .setTrackDataFactory(
            TrackDataFactory.samplesWithRateDurationAndKeyframeInterval(
                /* initialSampleTimeUs= */ 0,
                /* sampleRate= */ 30,
                /* durationUs= */ DEFAULT_WINDOW_DURATION_US,
                /* keyFrameInterval= */ 60))
        .setSyncSampleTimesUs(new long[] {0, 2_000_000, 4_000_000, 6_000_000, 8_000_000})
        .build();
  }

  private static FakeMediaSource create60sDurationImageSource() {
    return new FakeMediaSource.Builder()
        .setTimeline(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setWindowPositionInFirstPeriodUs(0)
                    .setDurationUs(60_000_000)
                    .build()))
        .setFormats(
            new Format.Builder()
                .setSampleMimeType(MimeTypes.APPLICATION_EXTERNALLY_LOADED_IMAGE)
                .setTileCountVertical(2)
                .setTileCountHorizontal(3)
                .build())
        .setTrackDataFactory((unusedFormat, unusedMediaPeriodId) ->
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0L, /* flags= */ C.BUFFER_FLAG_KEY_FRAME),
                sample(/* timeUs= */ 10_000_000L, /* flags= */ 0, new byte[] {}),
                sample(/* timeUs= */ 20_000_000L, /* flags= */ 0, new byte[] {}),
                sample(/* timeUs= */ 30_000_000L, /* flags= */ 0, new byte[] {}),
                sample(/* timeUs= */ 40_000_000L, /* flags= */ 0, new byte[] {}),
                sample(/* timeUs= */ 50_000_000L, /* flags= */ 0, new byte[] {}),
                END_OF_STREAM_ITEM))
        .setSyncSampleTimesUs(new long[] {0})
        .build();
  }

  private static class ForwardingDurationToProgressRenderer extends ForwardingRenderer {
    private final long durationToProgressUs;
    private final AtomicInteger renderCounter;

    private ForwardingDurationToProgressRenderer(
        Renderer renderer, long durationToProgressUs, AtomicInteger renderCounter) {
      super(renderer);
      this.durationToProgressUs = durationToProgressUs;
      this.renderCounter = renderCounter;
    }

    @Override
    public long getDurationToProgressUs(long positionUs, long elapsedRealtimeUs) {
      return durationToProgressUs;
    }

    @Override
    public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
      super.render(positionUs, elapsedRealtimeUs);
      renderCounter.getAndIncrement();
    }
  }

  private static final class BufferCountingCodecAdapter extends ForwardingMediaCodecAdapter {

    private final AtomicInteger inputBufferQueuedCount;
    private final AtomicInteger outputBufferDequeuedCount;

    private BufferCountingCodecAdapter(MediaCodecAdapter delegate) {
      super(delegate);
      inputBufferQueuedCount = new AtomicInteger();
      outputBufferDequeuedCount = new AtomicInteger();
    }

    @Override
    public void queueInputBuffer(
        int index, int offset, int size, long presentationTimeUs, int flags) {
      super.queueInputBuffer(index, offset, size, presentationTimeUs, flags);
      inputBufferQueuedCount.incrementAndGet();
    }

    @Override
    public @Nullable ByteBuffer getOutputBuffer(int index) {
      ByteBuffer result = super.getOutputBuffer(index);
      outputBufferDequeuedCount.incrementAndGet();
      return result;
    }
  }
}
