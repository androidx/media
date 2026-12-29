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
package androidx.media3.exoplayer;

import static androidx.media3.common.Player.COMMAND_ADJUST_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS;
import static androidx.media3.common.Player.COMMAND_CHANGE_MEDIA_ITEMS;
import static androidx.media3.common.Player.COMMAND_GET_AUDIO_ATTRIBUTES;
import static androidx.media3.common.Player.COMMAND_GET_CURRENT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_GET_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_GET_METADATA;
import static androidx.media3.common.Player.COMMAND_GET_TEXT;
import static androidx.media3.common.Player.COMMAND_GET_TIMELINE;
import static androidx.media3.common.Player.COMMAND_GET_TRACKS;
import static androidx.media3.common.Player.COMMAND_GET_VOLUME;
import static androidx.media3.common.Player.COMMAND_PLAY_PAUSE;
import static androidx.media3.common.Player.COMMAND_PREPARE;
import static androidx.media3.common.Player.COMMAND_RELEASE;
import static androidx.media3.common.Player.COMMAND_SEEK_BACK;
import static androidx.media3.common.Player.COMMAND_SEEK_FORWARD;
import static androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_DEFAULT_POSITION;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SET_AUDIO_ATTRIBUTES;
import static androidx.media3.common.Player.COMMAND_SET_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS;
import static androidx.media3.common.Player.COMMAND_SET_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SET_PLAYLIST_METADATA;
import static androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE;
import static androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE;
import static androidx.media3.common.Player.COMMAND_SET_SPEED_AND_PITCH;
import static androidx.media3.common.Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS;
import static androidx.media3.common.Player.COMMAND_SET_VIDEO_SURFACE;
import static androidx.media3.common.Player.COMMAND_SET_VOLUME;
import static androidx.media3.common.Player.COMMAND_STOP;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.format;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.FakeTimeline.FAKE_MEDIA_ITEM;
import static androidx.media3.test.utils.TestUtil.assertTimelinesSame;
import static androidx.media3.test.utils.TestUtil.timelinesAreSame;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.play;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.runUntilError;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.Iterables.getLast;
import static com.google.common.truth.Truth.assertThat;
import static java.util.Arrays.stream;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;
import static org.mockito.AdditionalMatchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PersistableBundle;
import android.util.Pair;
import android.view.Surface;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Player.DiscontinuityReason;
import androidx.media3.common.Player.Listener;
import androidx.media3.common.Player.PlayWhenReadyChangeReason;
import androidx.media3.common.Player.PlaybackSuppressionReason;
import androidx.media3.common.Player.PositionInfo;
import androidx.media3.common.PriorityTaskManager;
import androidx.media3.common.StreamKey;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Window;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.StuckPlayerException;
import androidx.media3.common.util.SystemClock;
import androidx.media3.common.util.ThrowingRunnable;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.TransferListener;
import androidx.media3.decoder.CryptoInfo;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.ExoPlayer.PreloadConfiguration;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioOutputProvider;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException;
import androidx.media3.exoplayer.metadata.MetadataOutput;
import androidx.media3.exoplayer.source.ClippingMediaSource;
import androidx.media3.exoplayer.source.ConcatenatingMediaSource;
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2;
import androidx.media3.exoplayer.source.ForwardingTimeline;
import androidx.media3.exoplayer.source.MaskingMediaSource;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.ShuffleOrder;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.source.WrappingMediaSource;
import androidx.media3.exoplayer.source.ads.AdTimeline;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocation;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.exoplayer.upstream.Loader;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.extractor.metadata.id3.BinaryFrame;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import androidx.media3.test.utils.ActionSchedule;
import androidx.media3.test.utils.ActionSchedule.PlayerRunnable;
import androidx.media3.test.utils.ActionSchedule.PlayerTarget;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.EmptyMediaSource;
import androidx.media3.test.utils.ExoPlayerTestRunner;
import androidx.media3.test.utils.FakeAdaptiveDataSet;
import androidx.media3.test.utils.FakeAdaptiveMediaSource;
import androidx.media3.test.utils.FakeAudioRenderer;
import androidx.media3.test.utils.FakeChunkSource;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeDataSource;
import androidx.media3.test.utils.FakeMediaClockRenderer;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeMediaSourceFactory;
import androidx.media3.test.utils.FakeMultiPeriodLiveTimeline;
import androidx.media3.test.utils.FakeRenderer;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem;
import androidx.media3.test.utils.FakeShuffleOrder;
import androidx.media3.test.utils.FakeSuitableOutputChecker;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.FakeTrackSelection;
import androidx.media3.test.utils.FakeTrackSelector;
import androidx.media3.test.utils.FakeVideoRenderer;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.ReleaseListener;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.media3.test.utils.robolectric.IdlingMediaCodecAdapterFactory;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import com.google.common.collect.Range;
import com.google.common.collect.Sets;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.robolectric.ParameterizedRobolectricTestRunner;
import org.robolectric.ParameterizedRobolectricTestRunner.Parameter;
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;

/** Unit test for {@link ExoPlayer}. */
@RunWith(ParameterizedRobolectricTestRunner.class)
public final class ExoPlayerTest {

  private static final String TAG = "ExoPlayerTest";

  /**
   * For tests that rely on the player transitioning to the ended state, the duration in
   * milliseconds after starting the player before the test will time out. This is to catch cases
   * where the player under test is not making progress, in which case the test should fail.
   */
  private static final int TIMEOUT_MS = 10_000;

  private static final String SAMPLE_URI = "asset://android_asset/media/mp4/sample.mp4";

  @Parameters(name = "preload={0} perStream={1}")
  public static List<Object[]> params() {
    return Sets.cartesianProduct(ImmutableSet.of(false, true), ImmutableSet.of(false, true))
        .stream()
        .map(List::toArray)
        .collect(Collectors.toList());
  }

  public static final List<PreloadConfiguration> preloadConfigurationsList =
      ImmutableList.of(
          new PreloadConfiguration(C.TIME_UNSET), new PreloadConfiguration(5_000_000L));

  @Rule
  public ShadowMediaCodecConfig mediaCodecConfig =
      ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Parameter(0)
  public boolean isPreloadEnabled;

  // TODO: b/510217604 - Remove parameterization.
  @Parameter(1)
  @BindFlag(Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION)
  public boolean perStreamMediaProgressionEnabled;

  private Context context;
  private Timeline placeholderTimeline;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    placeholderTimeline =
        new MaskingMediaSource.PlaceholderTimeline(FAKE_MEDIA_ITEM.buildUpon().setTag(0).build());
    Flags.enableFlag(Flags.FLAG_ENABLE_STUCK_PLAYING_DETECTION);
    Flags.disableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
  }

  private TestExoPlayerBuilder parameterizeTestExoPlayerBuilder(TestExoPlayerBuilder builder) {
    return builder.setPreloadConfiguration(preloadConfigurationsList.get(isPreloadEnabled ? 1 : 0));
  }

  private ExoPlayerTestRunner.Builder parameterizeExoPlayerTestRunnerBuilder(
      ExoPlayerTestRunner.Builder builder) {
    return builder.setPreloadConfiguration(preloadConfigurationsList.get(isPreloadEnabled ? 1 : 0));
  }

  /**
   * Tests playback of a source that exposes an empty timeline. Playback is expected to end without
   * error.
   */
  @SuppressWarnings("deprecation") // Testing deprecated listener call.
  @Test
  public void playEmptyTimeline() throws Exception {
    Timeline timeline = Timeline.EMPTY;
    Timeline expectedMaskingTimeline =
        new MaskingMediaSource.PlaceholderTimeline(FakeMediaSource.FAKE_MEDIA_ITEM);
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_UNKNOWN);

    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);

    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onTimelineChanged(
            argThat(noUid(expectedMaskingTimeline)),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockListener)
        .onTimelineChanged(
            argThat(noUid(timeline)), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(renderer.getFormatsRead()).isEmpty();
    assertThat(renderer.sampleBufferReadCount).isEqualTo(0);
    assertThat(renderer.isEnded).isFalse();

    player.release();
  }

  /** Tests playback of a source that exposes a single period. */
  @SuppressWarnings("deprecation") // Testing deprecated listener call.
  @Test
  public void playSinglePeriodTimeline() throws Exception {
    Timeline timeline = new FakeTimeline();
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);

    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onTimelineChanged(
            argThat(noUid(placeholderTimeline)),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockListener)
        .onTimelineChanged(
            argThat(noUid(timeline)), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder
        .verify(mockListener)
        .onTracksChanged(
            eq(
                new Tracks(
                    ImmutableList.of(
                        new Tracks.Group(
                            new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT),
                            /* adaptiveSupported= */ false,
                            new int[] {C.FORMAT_HANDLED},
                            /* trackSelected= */ new boolean[] {true})))));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(renderer.getFormatsRead()).containsExactly(ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(renderer.sampleBufferReadCount).isEqualTo(1);
    assertThat(renderer.isEnded).isTrue();

    player.release();
  }

  /** Tests playback of a source that exposes three periods. */
  @Test
  public void playMultiPeriodTimeline() throws Exception {
    Timeline timeline = new FakeTimeline(/* windowCount= */ 3);
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);

    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = Mockito.inOrder(mockPlayerListener);
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(new FakeMediaSource.InitialTimeline(timeline))),
            eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(timeline)), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder
        .verify(mockPlayerListener, times(2))
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    assertThat(renderer.getFormatsRead())
        .containsExactly(
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(renderer.sampleBufferReadCount).isEqualTo(3);
    assertThat(renderer.isEnded).isTrue();

    player.release();
  }

  @Test
  public void play_audioVideoAudioVideoTransition_videoSizeChangedCalledCorrectly()
      throws Exception {
    Timeline timeline = new FakeTimeline(/* windowCount= */ 1);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 0));
    player.setVideoSurface(surface);
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    ReleaseListener releaseListener = new ReleaseListener();
    player.addAnalyticsListener(releaseListener);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();
    List<VideoSize> videoSizesFromGetter = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onVideoSizeChanged(VideoSize videoSize) {
            videoSizesFromGetter.add(player.getVideoSize());
          }
        });

    player.play();
    advance(player).untilState(Player.STATE_READY);
    // Get the video size right after the first audio item was prepared.
    videoSizesFromGetter.add(player.getVideoSize());
    advance(player).untilState(Player.STATE_ENDED);
    videoSizesFromGetter.add(player.getVideoSize());
    // Release and wait for release callbacks to fully arrive on the main thread.
    player.release();
    surface.release();
    runMainLooperUntil(releaseListener::isReleased);

    InOrder playerListenerOrder = inOrder(mockPlayerListener);
    playerListenerOrder.verify(mockPlayerListener).onVideoSizeChanged(new VideoSize(1280, 720));
    playerListenerOrder.verify(mockPlayerListener).onVideoSizeChanged(VideoSize.UNKNOWN);
    playerListenerOrder.verify(mockPlayerListener).onVideoSizeChanged(new VideoSize(1280, 720));
    playerListenerOrder.verify(mockPlayerListener).onPlaybackStateChanged(Player.STATE_ENDED);
    verify(mockPlayerListener, times(3)).onVideoSizeChanged(any());
    // Verify calls to analytics listener.
    verify(mockAnalyticsListener, times(2)).onVideoEnabled(any(), any());
    verify(mockAnalyticsListener, times(2)).onVideoDisabled(any(), any());
    verify(mockAnalyticsListener).onAudioEnabled(any(), any());
    verify(mockAnalyticsListener).onAudioDisabled(any(), any());
    InOrder inOrder = Mockito.inOrder(mockAnalyticsListener);
    inOrder.verify(mockAnalyticsListener).onAudioEnabled(any(), any());
    inOrder.verify(mockAnalyticsListener).onVideoEnabled(any(), any());
    inOrder.verify(mockAnalyticsListener).onVideoSizeChanged(any(), eq(new VideoSize(1280, 720)));
    inOrder.verify(mockAnalyticsListener).onVideoDisabled(any(), any());
    inOrder.verify(mockAnalyticsListener).onVideoSizeChanged(any(), eq(VideoSize.UNKNOWN));
    inOrder.verify(mockAnalyticsListener).onVideoEnabled(any(), any());
    inOrder.verify(mockAnalyticsListener).onVideoSizeChanged(any(), eq(new VideoSize(1280, 720)));
    inOrder.verify(mockAnalyticsListener).onVideoDisabled(any(), any());
    inOrder.verify(mockAnalyticsListener).onAudioDisabled(any(), any());
    verify(mockAnalyticsListener, times(3)).onVideoSizeChanged(any(), any());
    // Verify video sizes from getter.
    assertThat(videoSizesFromGetter)
        .containsExactly(
            VideoSize.UNKNOWN, // When first item starts playing
            new VideoSize(1280, 720), // When onVideoSizeChanged() called
            VideoSize.UNKNOWN, // When onVideoSizeChanged() called
            new VideoSize(1280, 720), // When onVideoSizeChanged() called
            new VideoSize(1280, 720)) // In STATE_ENDED
        .inOrder();
  }

  /** Tests playback of periods with very short duration. */
  @Test
  public void playShortDurationPeriods() throws Exception {
    // TimelineWindowDefinition.DEFAULT_WINDOW_DURATION_US / 100 = 1000 us per period.
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setPeriodCount(100).build());
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);

    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(mockPlayerListener);
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(placeholderTimeline)),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(timeline)), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder
        .verify(mockPlayerListener, times(99))
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    assertThat(renderer.getFormatsRead()).hasSize(100);
    assertThat(renderer.sampleBufferReadCount).isEqualTo(100);
    assertThat(renderer.isEnded).isTrue();

    player.release();
  }

  @Test
  public void renderersLifecycle_renderersThatAreNeverEnabled_areNotReset() throws Exception {
    Timeline timeline = new FakeTimeline();
    final FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    final FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();

    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioRenderer.enabledCount).isEqualTo(1);
    assertThat(audioRenderer.resetCount).isEqualTo(1);
    assertThat(videoRenderer.enabledCount).isEqualTo(0);
    assertThat(videoRenderer.resetCount).isEqualTo(0);
  }

  @Test
  public void renderersLifecycle_setForegroundMode_resetsDisabledRenderersThatHaveBeenEnabled()
      throws Exception {
    Timeline timeline = new FakeTimeline();
    final FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    final FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    final FakeRenderer textRenderer = new FakeRenderer(C.TRACK_TYPE_TEXT);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, audioRenderer, textRenderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(
                timeline, ExoPlayerTestRunner.AUDIO_FORMAT, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setForegroundMode(/* foregroundMode= */ true);
    // Only the video renderer that is disabled in the second media item has been reset.
    assertThat(audioRenderer.resetCount).isEqualTo(0);
    assertThat(videoRenderer.resetCount).isEqualTo(1);

    advance(player).untilState(Player.STATE_ENDED);
    player.release();
    // After release the audio renderer is reset as well.
    assertThat(audioRenderer.enabledCount).isEqualTo(1);
    assertThat(audioRenderer.resetCount).isEqualTo(1);
    assertThat(videoRenderer.enabledCount).isEqualTo(1);
    assertThat(videoRenderer.resetCount).isEqualTo(1);
    assertThat(textRenderer.enabledCount).isEqualTo(0);
    assertThat(textRenderer.resetCount).isEqualTo(0);
  }

  @Test
  public void renderersLifecycle_selectTextTracksWhilePlaying_textRendererEnabledAndReset()
      throws Exception {
    Timeline timeline = new FakeTimeline();
    final FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    final FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    final FakeRenderer textRenderer = new FakeRenderer(C.TRACK_TYPE_TEXT);
    Format textFormat =
        new Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setLanguage("en").build();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, audioRenderer, textRenderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT, textFormat)));
    player.prepare();

    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    // Only the audio renderer enabled so far.
    assertThat(audioRenderer.enabledCount).isEqualTo(1);
    assertThat(textRenderer.enabledCount).isEqualTo(0);
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setPreferredTextLanguage("en").build());
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioRenderer.enabledCount).isEqualTo(1);
    assertThat(audioRenderer.resetCount).isEqualTo(1);
    assertThat(textRenderer.enabledCount).isEqualTo(1);
    assertThat(textRenderer.resetCount).isEqualTo(1);
    assertThat(videoRenderer.enabledCount).isEqualTo(0);
    assertThat(videoRenderer.resetCount).isEqualTo(0);
  }

  @Test
  public void renderersLifecycle_seekTo_resetsDisabledRenderersIfRequired() throws Exception {
    Timeline timeline = new FakeTimeline();
    final FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    final FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    final FakeRenderer textRenderer = new FakeRenderer(C.TRACK_TYPE_TEXT);
    Format textFormat =
        new Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setLanguage("en").build();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, audioRenderer, textRenderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setPreferredTextLanguage("en").build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT, textFormat)));
    player.prepare();

    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    // Disable text renderer by selecting a language that is not available.
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setPreferredTextLanguage("de").build());
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 1000);
    advance(player).untilState(Player.STATE_READY);
    // Expect formerly enabled renderers to be reset after seek.
    assertThat(textRenderer.resetCount).isEqualTo(1);
    assertThat(audioRenderer.resetCount).isEqualTo(0);
    assertThat(videoRenderer.resetCount).isEqualTo(0);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    // Verify that the text renderer has not been reset a second time.
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(audioRenderer.resetCount).isEqualTo(1);
    assertThat(textRenderer.enabledCount).isEqualTo(1);
    assertThat(textRenderer.resetCount).isEqualTo(1);
    assertThat(videoRenderer.enabledCount).isEqualTo(0);
    assertThat(videoRenderer.resetCount).isEqualTo(0);
  }

  @Test
  public void renderersLifecycle_onlyRenderersThatAreEnabled_areSetToFinal() throws Exception {
    AtomicInteger videoStreamSetToFinalCount = new AtomicInteger();
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    ForwardingRenderer forwardingVideoRenderer =
        new ForwardingRenderer(videoRenderer) {
          @Override
          public void setCurrentStreamFinal() {
            super.setCurrentStreamFinal();
            videoStreamSetToFinalCount.getAndIncrement();
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(forwardingVideoRenderer, audioRenderer))
            .build();
    // Use media sources with discontinuities so that enabled streams are set to final. Also ensure
    // to use Formats that are not guaranteed to be only sync samples, so ClippingMediaSource
    // maintains the initial discontinuity.
    Format videoFormat = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_AV1).build();
    Format audioFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS).build();
    ClippingMediaSource clippedFakeAudioSource =
        new ClippingMediaSource.Builder(new FakeMediaSource(new FakeTimeline(), audioFormat))
            .setEndPositionMs(300)
            .build();
    ClippingMediaSource clippedFakeAudioVideoSource =
        new ClippingMediaSource.Builder(
                new FakeMediaSource(new FakeTimeline(), videoFormat, audioFormat))
            .setEndPositionMs(300)
            .build();
    player.setMediaSources(
        ImmutableList.of(
            clippedFakeAudioSource, clippedFakeAudioVideoSource, clippedFakeAudioSource));
    player.prepare();

    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioRenderer.enabledCount).isEqualTo(3);
    assertThat(videoRenderer.enabledCount).isEqualTo(1);
    assertThat(videoStreamSetToFinalCount.get()).isEqualTo(1);
  }

  @Test
  public void trackSelectorLifeCycle_whenReleasedFromApplicationThread_throwsIllegalStateException()
      throws Exception {
    DefaultTrackSelector trackSelector = new DefaultTrackSelector(context);
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();

    advance(player).untilState(Player.STATE_READY);

    assertThrows(IllegalStateException.class, trackSelector::release);
    player.release();
  }

  @Test
  public void trackSelectorLifeCycle_usedBySecondPlayerBeforeRelease_throwsIllegalStateException() {
    DefaultTrackSelector trackSelector = new DefaultTrackSelector(context);
    ExoPlayer firstPlayer =
        new ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();

    assertThrows(
        IllegalStateException.class,
        () ->
            new ExoPlayer.Builder(context)
                .setTrackSelector(trackSelector)
                .setClock(new FakeClock(/* isAutoAdvancing= */ true))
                .build());
    firstPlayer.release();
  }

  @Test
  public void trackSelectorLifeCycle_usedBySecondPlayerAfterRelease_worksAsExpected() {
    DefaultTrackSelector trackSelector = new DefaultTrackSelector(context);
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();

    player.release();

    ExoPlayer secondPlayer =
        new ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();
    secondPlayer.release();
  }

  /**
   * Tests that the player does not unnecessarily reset renderers when playing a multi-period
   * source.
   */
  @Test
  public void readAheadToEndDoesNotResetRenderer() throws Exception {
    // Use sufficiently short periods to ensure the player attempts to read all at once.
    TimelineWindowDefinition windowDefinition0 =
        new TimelineWindowDefinition.Builder().setSeekable(false).setDurationUs(100_000).build();

    TimelineWindowDefinition windowDefinition1 = windowDefinition0.buildUpon().setUid(1).build();
    TimelineWindowDefinition windowDefinition2 = windowDefinition0.buildUpon().setUid(2).build();
    Timeline timeline = new FakeTimeline(windowDefinition0, windowDefinition1, windowDefinition2);
    final FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeMediaClockRenderer audioRenderer =
        new FakeMediaClockRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public long getPositionUs() {
            // Simulate the playback position lagging behind the reading position: the renderer
            // media clock position will be the start of the timeline until the stream is set to be
            // final, at which point it jumps to the end of the timeline allowing the playing period
            // to advance.
            return isCurrentStreamFinal() ? 30 : 0;
          }

          @Override
          public void setPlaybackParameters(PlaybackParameters playbackParameters) {}

          @Override
          public PlaybackParameters getPlaybackParameters() {
            return PlaybackParameters.DEFAULT;
          }

          @Override
          public boolean isEnded() {
            return videoRenderer.isEnded();
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);

    player.setMediaSource(
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(mockPlayerListener);
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(new FakeMediaSource.InitialTimeline(timeline))),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(timeline)), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder
        .verify(mockPlayerListener, times(2))
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    assertThat(audioRenderer.positionResetCount).isEqualTo(1);
    assertThat(videoRenderer.isEnded).isTrue();
    assertThat(audioRenderer.isEnded).isTrue();

    player.release();
  }

  @Test
  public void
      playWithAds_withPerStreamMediaProgressionEnabled_doesNotAdvanceReadingPeriodPerStream()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }

    AtomicBoolean blockVideoRenderer = new AtomicBoolean(false);
    AtomicBoolean hasRenderedFirstFrame = new AtomicBoolean(false);
    long periodDurationUs = 100_000;
    AdPlaybackState adPlaybackState =
        FakeTimeline.createAdPlaybackState(
            /* adsPerAdGroup= */ 1, /* adGroupTimesUs...= */ periodDurationUs);

    Timeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(periodDurationUs * 2)
                .setWindowPositionInFirstPeriodUs(0)
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState))
                .build());

    FakeRenderer blockedVideoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected boolean shouldProcessBuffer(long bufferTimeUs, long playbackPositionUs) {
            if (blockVideoRenderer.get()) {
              return false;
            }
            if (!hasRenderedFirstFrame.get()) {
              blockVideoRenderer.set(true);
              hasRenderedFirstFrame.set(true);
            }
            return bufferTimeUs < 50_000;
          }
        };

    AtomicBoolean audioRendererAdvancedToAd = new AtomicBoolean(false);
    FakeRenderer audioRenderer =
        new FakeAudioRenderer(
            /* handler= */ mock(HandlerWrapper.class),
            /* eventListener= */ mock(AudioRendererEventListener.class)) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (mediaPeriodId.isAd()) {
              audioRendererAdvancedToAd.set(true);
            }
          }
        };

    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(blockedVideoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource =
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSource(mediaSource);
    player.prepare();
    player.play();

    advance(player).untilState(Player.STATE_READY);

    runMainLooperUntil(audioRenderer::hasReadStreamToEnd);
    blockVideoRenderer.set(false);
    hasRenderedFirstFrame.set(false);
    runMainLooperUntil(hasRenderedFirstFrame::get);

    assertThat(audioRendererAdvancedToAd.get()).isFalse();
    assertThat(audioRenderer.hasReadStreamToEnd()).isTrue();
    assertThat(blockedVideoRenderer.hasReadStreamToEnd()).isFalse();

    player.release();
  }

  @Test
  public void
      rendererError_withPerStreamMediaProgressionEnabledAndNullMediaPeriodId_setsCorrectMediaPeriodOnError()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }

    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              // Video Renderer: Block from ending to keep playing period on Item 1.
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                public boolean isEnded() {
                  return false;
                }
              },
              // Audio Renderer: Throw error with null mediaPeriodId when transitioning to Item 2.
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  int periodIndex = getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid);
                  if (periodIndex == 1) {
                    throw ExoPlaybackException.createForRenderer(
                        new Exception("fake audio error on Item 2"),
                        getName(),
                        getIndex(),
                        formats[0],
                        C.FORMAT_HANDLED,
                        /* mediaPeriodId= */ null, // We want this to be null!
                        /* isRecoverable= */ false,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                  }
                }
              }
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    MediaSource mediaSource =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource, mediaSource));
    player.prepare();
    player.play();
    // Run main looper until player fails with error.
    ExoPlaybackException error = runUntilError(player);
    // Verify player playing period was advanced to Item 2 (index 1) despite video being blocked.
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    // Verify error is associated with Item 2's period UID.
    Timeline currentTimeline = player.getCurrentTimeline();
    Object item2PeriodUid = currentTimeline.getUidOfPeriod(/* periodIndex= */ 1);
    assertThat(error.mediaPeriodId).isNotNull();
    assertThat(error.mediaPeriodId.periodUid).isEqualTo(item2PeriodUid);
    player.release();
  }

  @Test
  public void
      rendererError_inAdvancedPeriodWithPerStreamMediaProgressionEnabled_doesNotDisruptCurrentPlayback()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }

    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicInteger audioPeriod2ErrorCount = new AtomicInteger(0);
    Format textFormat = new Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build();
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              // Video Renderer remains active on Period 1 until allowVideoEndOfStream is true.
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                public boolean isEnded() {
                  return allowVideoEndOfStream.get() && super.isEnded();
                }
              },
              // Text Renderer finishes Period 1 at 0ms and advances early to Period 2.
              new FakeRenderer(C.TRACK_TYPE_TEXT),
              // Audio Renderer throws an error when its reading period advances to Period 2.
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  int periodIndex = getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid);
                  if (periodIndex == 1) {
                    audioPeriod2ErrorCount.incrementAndGet();
                    throw ExoPlaybackException.createForRenderer(
                        new Exception("Audio error while reading ahead into Period 2"),
                        getName(),
                        getIndex(),
                        formats[0],
                        C.FORMAT_HANDLED,
                        mediaPeriodId,
                        /* isRecoverable= */ false,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                  }
                }
              }
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    // Period 1: Text and Audio reach end-of-stream immediately at 0ms, while Video stays active in
    // Period 1 until allowVideoEndOfStream is set to true.
    TrackGroupArray trackGroupArray =
        new TrackGroupArray(
            new TrackGroup(ExoPlayerTestRunner.AUDIO_FORMAT),
            new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT),
            new TrackGroup(textFormat));
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(),
            DrmSessionManager.DRM_UNSUPPORTED,
            /* trackDataFactory= */ null,
            /* syncSampleTimesUs= */ null,
            trackGroupArray) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              TransferListener transferListener) {
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(0),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              protected FakeSampleStream createSampleStream(
                  Allocator allocator,
                  MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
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
                  public boolean isReady() {
                    return true;
                  }

                  @Override
                  public int readData(
                      FormatHolder formatHolder,
                      DecoderInputBuffer buffer,
                      @ReadFlags int readFlags) {
                    int result = super.readData(formatHolder, buffer, readFlags);
                    if (MimeTypes.isVideo(initialFormat.sampleMimeType)
                        && !allowVideoEndOfStream.get()
                        && result == C.RESULT_BUFFER_READ
                        && buffer.isEndOfStream()) {
                      buffer.clear();
                      return C.RESULT_NOTHING_READ;
                    }
                    return result;
                  }
                };
              }
            };
          }
        };
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            textFormat);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    player.play();

    // Wait until Audio advances early to Period 2 and throws the error, which rolls back the
    // early-reading streams without disrupting Period 1's active video playback.
    runMainLooperUntil(() -> audioPeriod2ErrorCount.get() >= 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(audioPeriod2ErrorCount.get()).isEqualTo(1);

    // Period 1 playback continues uninterrupted in STATE_READY.
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getPlayerError()).isNull();
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);

    // Once Video finishes reading Period 1, all streams advance to Period 2 and the error on
    // Period 2 is reported at the transition point.
    allowVideoEndOfStream.set(true);
    ExoPlaybackException error = runUntilError(player);
    assertThat(audioPeriod2ErrorCount.get()).isEqualTo(2);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(error.errorCode).isEqualTo(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);

    player.release();
  }

  @Test
  public void
      rendererError_inThirdPeriodWhileEarliestReadingPeriodIsSecondPeriod_doesNotDisruptFirstOrSecondPeriodPlayback()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }

    AtomicBoolean allowPeriod2VideoEndOfStream = new AtomicBoolean(false);
    AtomicInteger audioPeriod3ErrorCount = new AtomicInteger(0);
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener),
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  int periodIndex = getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid);
                  if (periodIndex == 2) {
                    audioPeriod3ErrorCount.incrementAndGet();
                    throw ExoPlaybackException.createForRenderer(
                        new Exception("Audio error while reading ahead into Period 3"),
                        getName(),
                        getIndex(),
                        formats[0],
                        C.FORMAT_HANDLED,
                        mediaPeriodId,
                        /* isRecoverable= */ false,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                  }
                }
              }
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    TrackGroupArray trackGroupArray =
        new TrackGroupArray(
            new TrackGroup(ExoPlayerTestRunner.AUDIO_FORMAT),
            new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT));
    // Period 1 (5s): Both Video and Audio reach end-of-stream immediately at 0ms and advance their
    // reading periods to Period 2 while Period 1 is still playing.
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setDurationUs(5 * C.MICROS_PER_SECOND)
                    .build()),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT);
    // Period 2 (2s): Audio reaches end-of-stream immediately and advances to Period 3 (at 7s,
    // within the 10s reading-ahead threshold), while Video stays reading Period 2 until
    // allowPeriod2VideoEndOfStream is set to true.
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setDurationUs(2 * C.MICROS_PER_SECOND)
                    .build()),
            DrmSessionManager.DRM_UNSUPPORTED,
            /* trackDataFactory= */ null,
            /* syncSampleTimesUs= */ null,
            trackGroupArray) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              TransferListener transferListener) {
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(0),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              protected FakeSampleStream createSampleStream(
                  Allocator allocator,
                  MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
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
                  public boolean isReady() {
                    return true;
                  }

                  @Override
                  public int readData(
                      FormatHolder formatHolder,
                      DecoderInputBuffer buffer,
                      @ReadFlags int readFlags) {
                    int result = super.readData(formatHolder, buffer, readFlags);
                    if (MimeTypes.isVideo(initialFormat.sampleMimeType)
                        && !allowPeriod2VideoEndOfStream.get()
                        && result == C.RESULT_BUFFER_READ
                        && buffer.isEndOfStream()) {
                      buffer.clear();
                      return C.RESULT_NOTHING_READ;
                    }
                    return result;
                  }
                };
              }
            };
          }
        };
    MediaSource mediaSource3 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));
    player.prepare();
    player.play();

    // Wait until Audio advances to Period 3 and throws the error while Period 1 is still playing
    // and Video is reading Period 2 (earliestReadingPeriod == Period 2).
    runMainLooperUntil(() -> audioPeriod3ErrorCount.get() >= 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(audioPeriod3ErrorCount.get()).isEqualTo(1);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getPlayerError()).isNull();
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);

    // Playback transitions smoothly from Period 1 to Period 2 without error.
    runMainLooperUntil(() -> player.getCurrentMediaItemIndex() == 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getPlayerError()).isNull();
    assertThat(audioPeriod3ErrorCount.get()).isEqualTo(1);

    // Once Video finishes reading Period 2, all streams advance to Period 3 and report the error.
    allowPeriod2VideoEndOfStream.set(true);
    ExoPlaybackException error = runUntilError(player);
    assertThat(audioPeriod3ErrorCount.get()).isEqualTo(2);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(2);
    assertThat(error.errorCode).isEqualTo(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);

    player.release();
  }

  @Test
  public void rendererError_inAdvancedPeriodWhenDisableAndResetThrow_recoversCleanly()
      throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean failPeriod2Once = new AtomicBoolean(true);
    AtomicBoolean throwOnStopDisableAndReset = new AtomicBoolean(false);
    AtomicBoolean onStoppedThrew = new AtomicBoolean(false);
    AtomicBoolean onDisabledThrew = new AtomicBoolean(false);
    AtomicBoolean onResetThrew = new AtomicBoolean(false);
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                public boolean isEnded() {
                  return allowVideoEndOfStream.get() && super.isEnded();
                }
              },
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  int periodIndex = getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid);
                  if (periodIndex == 1 && failPeriod2Once.compareAndSet(true, false)) {
                    throwOnStopDisableAndReset.set(true);
                    throw ExoPlaybackException.createForRenderer(
                        new Exception("Transient decoder error on Period 2"),
                        getName(),
                        getIndex(),
                        formats[0],
                        C.FORMAT_HANDLED,
                        mediaPeriodId,
                        /* isRecoverable= */ false,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                  }
                }

                @Override
                protected void onStopped() {
                  super.onStopped();
                  if (throwOnStopDisableAndReset.get()) {
                    onStoppedThrew.set(true);
                    throw new IllegalStateException("Simulated sink pause failure");
                  }
                }

                @Override
                protected void onDisabled() {
                  super.onDisabled();
                  if (throwOnStopDisableAndReset.get()) {
                    onDisabledThrew.set(true);
                    throw new IllegalStateException("Simulated codec release failure");
                  }
                }

                @Override
                protected void onReset() {
                  super.onReset();
                  if (throwOnStopDisableAndReset.compareAndSet(true, false)) {
                    onResetThrew.set(true);
                    throw new IllegalStateException("Simulated renderer reset failure");
                  }
                }
              }
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    runMainLooperUntil(onResetThrew::get);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(onStoppedThrew.get()).isTrue();
    assertThat(onDisabledThrew.get()).isTrue();
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getPlayerError()).isNull();
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);

    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  @Test
  public void rendererError_inAdvancedPeriod_keepsRendererDrainingPlayingPeriod() throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean allowTextEndOfStream = new AtomicBoolean(false);
    AtomicBoolean failAudioOnPeriod2Once = new AtomicBoolean(true);
    AtomicBoolean audioFailedOnPeriod2 = new AtomicBoolean(false);
    AtomicBoolean textDisabledWhileDrainingPeriod1 = new AtomicBoolean(false);
    Format textFormat = new Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build();
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                public boolean isEnded() {
                  return allowVideoEndOfStream.get() && super.isEnded();
                }
              },
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  int periodIndex = getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid);
                  if (periodIndex == 1 && failAudioOnPeriod2Once.compareAndSet(true, false)) {
                    audioFailedOnPeriod2.set(true);
                    throw ExoPlaybackException.createForRenderer(
                        new Exception("Transient decoder error on Period 2"),
                        getName(),
                        getIndex(),
                        formats[0],
                        C.FORMAT_HANDLED,
                        mediaPeriodId,
                        /* isRecoverable= */ false,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                  }
                }
              },
              new FakeRenderer(C.TRACK_TYPE_TEXT) {
                @Override
                public boolean isEnded() {
                  return allowTextEndOfStream.get() && super.isEnded();
                }

                @Override
                protected void onDisabled() {
                  super.onDisabled();
                  if (!allowTextEndOfStream.get()) {
                    textDisabledWhileDrainingPeriod1.set(true);
                  }
                }
              }
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT,
            textFormat);
    // Period 2 omits the text track so the text renderer advances its reading period to Period 2
    // with its stream marked final while still draining Period 1.
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setSelectUndeterminedTextLanguage(true)
            .build());
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    runMainLooperUntil(audioFailedOnPeriod2::get);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(textDisabledWhileDrainingPeriod1.get()).isFalse();
    assertThat(player.getRenderer(/* index= */ 2).getState()).isEqualTo(Renderer.STATE_STARTED);
    assertThat(player.getPlayerError()).isNull();

    allowTextEndOfStream.set(true);
    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  @Test
  public void rendererError_inPlayingPeriodWhileReadingAhead_keepsPlayingPeriodPosition()
      throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    AtomicBoolean triggerVideoErrorOnPeriod1 = new AtomicBoolean(false);
    AtomicBoolean videoErrorThrown = new AtomicBoolean(false);
    AtomicLong period1OffsetUs = new AtomicLong(C.TIME_UNSET);
    AtomicLong recoveryResetPeriodPositionUs = new AtomicLong(C.TIME_UNSET);
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 0) {
                    period1OffsetUs.set(offsetUs);
                  }
                }

                @Override
                protected void onPositionReset(
                    long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
                    throws ExoPlaybackException {
                  super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
                  if (videoErrorThrown.get()
                      && getTimeline().getIndexOfPeriod(checkNotNull(getMediaPeriodId()).periodUid)
                          == 0) {
                    recoveryResetPeriodPositionUs.compareAndSet(
                        C.TIME_UNSET, positionUs - period1OffsetUs.get());
                  }
                }

                @Override
                public void render(long positionUs, long elapsedRealtimeUs)
                    throws ExoPlaybackException {
                  super.render(positionUs, elapsedRealtimeUs);
                  if (triggerVideoErrorOnPeriod1.compareAndSet(true, false)) {
                    videoErrorThrown.set(true);
                    throw ExoPlaybackException.createForRenderer(
                        new Exception("Recoverable video error on Period 1"),
                        getName(),
                        getIndex(),
                        ExoPlayerTestRunner.VIDEO_FORMAT,
                        C.FORMAT_HANDLED,
                        /* mediaPeriodId= */ null,
                        /* isRecoverable= */ true,
                        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED);
                  }
                }
              },
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
                    audioAdvancedToPeriod2.set(true);
                  }
                }
              }
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            videoErrorThrown, ExoPlayerTestRunner.AUDIO_FORMAT, ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    runMainLooperUntil(audioAdvancedToPeriod2::get);
    advance(player).untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 2_000);
    triggerVideoErrorOnPeriod1.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(videoErrorThrown.get()).isTrue();
    assertThat(recoveryResetPeriodPositionUs.get()).isAtLeast(2_000_000L);
    verify(listener, times(1))
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    player.release();
  }

  @Test
  public void
      setTrackSelectionParameters_changesQueuedPeriodWhileAudioReadAhead_doesNotDisableVideo()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    AtomicReference<Format> lastAudioFormatOnPeriod2 = new AtomicReference<>();
    Format englishAudioFormat =
        ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setLanguage("en").build();
    Format spanishAudioFormat =
        ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setLanguage("es").build();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return allowVideoEndOfStream.get() && super.isEnded();
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
              audioAdvancedToPeriod2.set(true);
              lastAudioFormatOnPeriod2.set(formats[0]);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream, englishAudioFormat, ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            englishAudioFormat,
            spanishAudioFormat);
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setPreferredAudioLanguage("en").build());
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    runMainLooperUntil(audioAdvancedToPeriod2::get);
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setPreferredAudioLanguage("es").build());
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(videoRenderer.enabledCount).isEqualTo(1);
    assertThat(videoRenderer.positionResetCount).isEqualTo(1);
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);

    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(lastAudioFormatOnPeriod2.get()).isEqualTo(spanishAudioFormat);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  @Test
  public void
      setTrackSelectionParameters_changesPlayingPeriodVideoWhileAudioReadAhead_updatesVideoAndAudio()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    AtomicReference<Format> lastVideoFormatOnPeriod1 = new AtomicReference<>();
    Format h264VideoFormat =
        ExoPlayerTestRunner.VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .build();
    Format h265VideoFormat =
        ExoPlayerTestRunner.VIDEO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .build();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return allowVideoEndOfStream.get() && super.isEnded();
          }

          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 0) {
              lastVideoFormatOnPeriod1.set(formats[0]);
            }
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
              audioAdvancedToPeriod2.set(true);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            h264VideoFormat,
            h265VideoFormat);
    MediaSource mediaSource2 =
        new FakeMediaSource(new FakeTimeline(), h264VideoFormat, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
            .build());
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    runMainLooperUntil(audioAdvancedToPeriod2::get);
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setPreferredVideoMimeType(MimeTypes.VIDEO_H265)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(videoRenderer.enabledCount).isEqualTo(2);
    assertThat(lastVideoFormatOnPeriod1.get()).isEqualTo(h265VideoFormat);
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);

    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  @Test
  public void seekTo_inPlayingPeriodWhileAudioReadAhead_doesNotDisableVideoRenderer()
      throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return allowVideoEndOfStream.get() && super.isEnded();
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
              audioAdvancedToPeriod2.set(true);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(audioAdvancedToPeriod2::get);
    player.seekTo(/* positionMs= */ 1_000);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(videoRenderer.enabledCount).isEqualTo(1);
    assertThat(videoRenderer.positionResetCount).isEqualTo(2);
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(player.getCurrentPosition()).isAtLeast(1_000L);

    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  // In-period seek after read-ahead audio was disabled for period 2 re-enables audio without
  // disabling video.
  @Test
  public void seekTo_readAheadAudioDisabled_reenablesOnlyAudio() throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean audioDisabled = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return allowVideoEndOfStream.get() && super.isEnded();
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onDisabled() {
            super.onDisabled();
            audioDisabled.set(true);
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(audioDisabled::get);
    player.seekTo(/* positionMs= */ 1_000);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(videoRenderer.enabledCount).isEqualTo(1);
    assertThat(videoRenderer.positionResetCount).isEqualTo(2);
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);

    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  // In-period seek while audio's reading period has advanced (e.g., due to preroll on period 2)
  // but audio is still draining period 1 resets both renderers in place without disabling either.
  @Test
  public void seekTo_audioDrainingPlayingPeriod_disablesNoRenderers() throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean allowAudioEndOfStream = new AtomicBoolean(false);
    AtomicBoolean audioReadPeriod1ToEnd = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return allowVideoEndOfStream.get() && super.isEnded();
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            super.render(positionUs, elapsedRealtimeUs);
            if (hasReadStreamToEnd()) {
              audioReadPeriod1ToEnd.set(true);
            }
          }

          @Override
          public boolean isEnded() {
            return allowAudioEndOfStream.get() && super.isEnded();
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource mediaSource2 = createMediaSourceWithPrerollFlag(C.TRACK_TYPE_AUDIO);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> audioReadPeriod1ToEnd.get() && audioRenderer.isCurrentStreamFinal());
    player.seekTo(/* positionMs= */ 1_000);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(videoRenderer.enabledCount).isEqualTo(1);
    assertThat(videoRenderer.positionResetCount).isEqualTo(2);
    assertThat(audioRenderer.enabledCount).isEqualTo(1);
    assertThat(audioRenderer.positionResetCount).isEqualTo(2);
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);

    allowAudioEndOfStream.set(true);
    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  @Test
  public void seekTo_scrubbingWhileStreamFinal_resetsSampleStreamToKeyFrame() throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean videoReadPeriod1ToEnd = new AtomicBoolean(false);
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    AtomicBoolean videoResetWithKeyFrameReset = new AtomicBoolean(false);
    AtomicBoolean seekStarted = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            super.render(positionUs, elapsedRealtimeUs);
            if (hasReadStreamToEnd()) {
              videoReadPeriod1ToEnd.set(true);
            }
          }

          @Override
          public boolean supportsResetPositionWithoutKeyFrameReset(long positionUs) {
            return true;
          }

          @Override
          protected void onPositionReset(
              long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
              throws ExoPlaybackException {
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
            if (seekStarted.get()) {
              videoResetWithKeyFrameReset.set(sampleStreamIsResetToKeyFrame);
            }
          }

          @Override
          public boolean isEnded() {
            return allowVideoEndOfStream.get() && super.isEnded();
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
              audioAdvancedToPeriod2.set(true);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(),
            DrmSessionManager.DRM_UNSUPPORTED,
            /* trackDataFactory= */ null,
            /* syncSampleTimesUs= */ new long[] {0L},
            new TrackGroupArray(
                new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT),
                new TrackGroup(ExoPlayerTestRunner.AUDIO_FORMAT))) {};
    MediaSource mediaSource2 = createMediaSourceWithPrerollFlag(C.TRACK_TYPE_VIDEO);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            videoReadPeriod1ToEnd.get()
                && videoRenderer.isCurrentStreamFinal()
                && audioAdvancedToPeriod2.get());

    player.setScrubbingModeEnabled(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    // Wait for video to reach EOS again after setScrubbingModeEnabled reselects tracks.
    advance(player).untilBackgroundThreadCondition(videoRenderer::isCurrentStreamFinal);
    int videoEnabledCountBeforeSeek = videoRenderer.enabledCount;
    seekStarted.set(true);
    player.seekTo(/* positionMs= */ 1_000);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(videoResetWithKeyFrameReset.get()).isTrue();
    assertThat(videoRenderer.isCurrentStreamFinal()).isFalse();
    assertThat(videoRenderer.enabledCount).isEqualTo(videoEnabledCountBeforeSeek);

    player.setScrubbingModeEnabled(false);
    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  private static MediaSource createMediaSourceWithPrerollFlag(@C.TrackType int trackType) {
    return new FakeMediaSource(
        new FakeTimeline(),
        DrmSessionManager.DRM_UNSUPPORTED,
        /* trackDataFactory= */ null,
        /* syncSampleTimesUs= */ null,
        new TrackGroupArray(
            new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT),
            new TrackGroup(ExoPlayerTestRunner.AUDIO_FORMAT))) {
      @Override
      protected MediaPeriod createMediaPeriod(
          MediaPeriodId id,
          TrackGroupArray trackGroupArray,
          Allocator allocator,
          MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
          DrmSessionManager drmSessionManager,
          DrmSessionEventListener.EventDispatcher drmEventDispatcher,
          TransferListener transferListener) {
        return new FakeMediaPeriod(
            trackGroupArray,
            allocator,
            FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(0),
            mediaSourceEventDispatcher,
            drmSessionManager,
            drmEventDispatcher,
            /* deferOnPrepared= */ false) {
          @Override
          public boolean supportsStreamPrerollFlags() {
            return true;
          }

          @Override
          protected FakeSampleStream createSampleStream(
              Allocator allocator,
              MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              Format initialFormat,
              List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
            FakeSampleStream sampleStream =
                super.createSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    fakeSampleStreamItems);
            if (MimeTypes.getTrackType(initialFormat.sampleMimeType) == trackType) {
              sampleStream.setFlags(SampleStream.FLAG_HAS_PREROLL);
            }
            return sampleStream;
          }
        };
      }
    };
  }

  // Per-stream reading-period advancement waits until within 3s of the next period.
  @Test
  public void play_perStreamMoreThan3sLeft_advancesAudioOnlyWithin3s() throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return allowVideoEndOfStream.get() && super.isEnded();
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
              audioAdvancedToPeriod2.set(true);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        createMediaSourceHoldingVideoEndOfStream(
            allowVideoEndOfStream,
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 6_000);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(audioAdvancedToPeriod2.get()).isFalse();

    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 7_500);
    advance(player).untilBackgroundThreadCondition(audioAdvancedToPeriod2::get);

    assertThat(audioAdvancedToPeriod2.get()).isTrue();
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(player.getCurrentPosition()).isLessThan(9_000L);

    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  // Unified reading-period advancement when all renderers finish still uses the 10s threshold.
  @Test
  public void play_allRenderersFinishedMoreThan3sLeft_advancesWithin10s() throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    AtomicBoolean videoAdvancedToPeriod2 = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
              videoAdvancedToPeriod2.set(true);
            }
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats,
              long startPositionUs,
              long offsetUs,
              MediaSource.MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
              audioAdvancedToPeriod2.set(true);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 5_000);
    advance(player)
        .untilBackgroundThreadCondition(
            () -> audioAdvancedToPeriod2.get() && videoAdvancedToPeriod2.get());

    assertThat(audioAdvancedToPeriod2.get()).isTrue();
    assertThat(videoAdvancedToPeriod2.get()).isTrue();
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(player.getCurrentPosition()).isLessThan(7_000L);

    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  private static MediaSource createMediaSourceHoldingVideoEndOfStream(
      AtomicBoolean allowVideoEndOfStream, Format... formats) {
    TrackGroup[] trackGroups = new TrackGroup[formats.length];
    for (int i = 0; i < formats.length; i++) {
      trackGroups[i] = new TrackGroup(formats[i]);
    }
    return new FakeMediaSource(
        new FakeTimeline(),
        DrmSessionManager.DRM_UNSUPPORTED,
        /* trackDataFactory= */ null,
        /* syncSampleTimesUs= */ null,
        new TrackGroupArray(trackGroups)) {
      @Override
      protected MediaPeriod createMediaPeriod(
          MediaPeriodId id,
          TrackGroupArray trackGroupArray,
          Allocator allocator,
          MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
          DrmSessionManager drmSessionManager,
          DrmSessionEventListener.EventDispatcher drmEventDispatcher,
          TransferListener transferListener) {
        return new FakeMediaPeriod(
            trackGroupArray,
            allocator,
            FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(0),
            mediaSourceEventDispatcher,
            drmSessionManager,
            drmEventDispatcher,
            /* deferOnPrepared= */ false) {
          @Override
          protected FakeSampleStream createSampleStream(
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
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
              public boolean isReady() {
                return true;
              }

              @Override
              public int readData(
                  FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
                int result = super.readData(formatHolder, buffer, readFlags);
                if (MimeTypes.isVideo(initialFormat.sampleMimeType)
                    && !allowVideoEndOfStream.get()
                    && result == C.RESULT_BUFFER_READ
                    && buffer.isEndOfStream()) {
                  buffer.clear();
                  return C.RESULT_NOTHING_READ;
                }
                return result;
              }
            };
          }
        };
      }
    };
  }

  @Test
  public void
      play_withNonPreparedPeriodAndPartialRendererTransitionBeforePrepared_enablesAllRenderersOncePrepared()
          throws Exception {
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicReference<FakeAudioRenderer> audioRendererRef = new AtomicReference<>();
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) -> {
          FakeVideoRenderer videoRenderer =
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                public boolean isEnded() {
                  return allowVideoEndOfStream.get() && super.isEnded();
                }
              };
          FakeAudioRenderer audioRenderer =
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener);
          audioRendererRef.set(audioRenderer);
          return new Renderer[] {videoRenderer, audioRenderer};
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    mediaSource2.setPeriodDefersOnPreparedCallback(true);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    player.play();

    // Advance until Period 1 reaches its end position (10s) and Audio renderer has ended and been
    // disabled while Period 2 is still unprepared and Video renderer has not yet reported
    // isEnded().
    advance(player).untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 10_000);
    runMainLooperUntil(() -> audioRendererRef.get().getState() == Renderer.STATE_DISABLED);
    FakeMediaPeriod deferredPeriod2 =
        (FakeMediaPeriod) mediaSource2.getLastCreatedActiveMediaPeriod();

    // Complete preparation of Period 2 while playingPeriod is still Period 1.
    deferredPeriod2.setPreparationComplete();
    advance(player).untilPendingCommandsAreFullyHandled();

    // Allow Video renderer to finish Period 1 so playback transitions to Period 2.
    allowVideoEndOfStream.set(true);
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);

    // Verify that the Audio renderer (which ended and disabled while Period 2 was unprepared) is
    // properly re-enabled for Period 2.
    assertThat(audioRendererRef.get().getState()).isNotEqualTo(Renderer.STATE_DISABLED);
    assertThat(audioRendererRef.get().getStream()).isNotNull();
    assertThat(audioRendererRef.get().enabledCount).isEqualTo(2);

    advance(player).untilState(Player.STATE_ENDED);

    player.release();
  }

  @Test
  public void
      play_withNonPreparedPeriodAndCompleteRendererTransitionBeforePrepared_enablesAllRenderersOncePrepared()
          throws Exception {
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicReference<FakeAudioRenderer> audioRendererRef = new AtomicReference<>();
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) -> {
          FakeVideoRenderer videoRenderer =
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                public boolean isEnded() {
                  return allowVideoEndOfStream.get() && super.isEnded();
                }
              };
          FakeAudioRenderer audioRenderer =
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener);
          audioRendererRef.set(audioRenderer);
          return new Renderer[] {videoRenderer, audioRenderer};
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    mediaSource2.setPeriodDefersOnPreparedCallback(true);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    player.play();

    // Advance until Period 1 reaches its end position (10s) and Audio renderer has ended and been
    // disabled while Period 2 is still unprepared and Video renderer has not yet reported
    // isEnded().
    advance(player).untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 10_000);
    runMainLooperUntil(() -> audioRendererRef.get().getState() == Renderer.STATE_DISABLED);
    FakeMediaPeriod deferredPeriod2 =
        (FakeMediaPeriod) mediaSource2.getLastCreatedActiveMediaPeriod();

    // Now allow Video renderer to also finish Period 1 while Period 2 is STILL unprepared.
    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_BUFFERING);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);

    // Complete preparation of Period 2 after playingPeriod has already advanced to Period 2.
    deferredPeriod2.setPreparationComplete();
    advance(player).untilState(Player.STATE_READY);

    // Verify that the Audio renderer is properly re-enabled for Period 2.
    assertThat(audioRendererRef.get().getState()).isNotEqualTo(Renderer.STATE_DISABLED);
    assertThat(audioRendererRef.get().getStream()).isNotNull();
    assertThat(audioRendererRef.get().enabledCount).isEqualTo(2);

    advance(player).untilState(Player.STATE_ENDED);

    player.release();
  }

  @Test
  public void
      playLiveStreams_withPerStreamMediaProgressionEnabled_doesNotAdvanceReadingPeriodPerStream()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }

    AtomicBoolean blockVideoRenderer = new AtomicBoolean(false);
    AtomicBoolean hasRenderedFirstFrame = new AtomicBoolean(false);
    long periodDurationUs = 100_000;

    TimelineWindowDefinition window0 =
        new FakeTimeline.TimelineWindowDefinition.Builder()
            .setDurationUs(periodDurationUs)
            .setLive(true)
            .build();
    TimelineWindowDefinition window1 =
        new FakeTimeline.TimelineWindowDefinition.Builder()
            .setDurationUs(periodDurationUs)
            .setLive(true)
            .build();
    Timeline timeline = new FakeTimeline(window0, window1);

    FakeRenderer blockedVideoRenderer =
        new FakeVideoRenderer(
            /* handler= */ mock(HandlerWrapper.class),
            /* eventListener= */ mock(VideoRendererEventListener.class)) {
          @Override
          protected boolean shouldProcessBuffer(long bufferTimeUs, long playbackPositionUs) {
            if (blockVideoRenderer.get()) {
              return false;
            }
            if (!hasRenderedFirstFrame.get()) {
              blockVideoRenderer.set(true);
              hasRenderedFirstFrame.set(true);
            }
            return bufferTimeUs < 50_000;
          }
        };

    AtomicInteger audioRendererAdvancedToNextPeriodCounter = new AtomicInteger(0);
    FakeRenderer audioRenderer =
        new FakeAudioRenderer(
            /* handler= */ mock(HandlerWrapper.class),
            /* eventListener= */ mock(AudioRendererEventListener.class)) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            audioRendererAdvancedToNextPeriodCounter.getAndIncrement();
          }
        };

    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(blockedVideoRenderer, audioRenderer))
            .build();

    MediaSource mediaSource =
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSource(mediaSource);
    player.prepare();
    player.play();

    advance(player).untilState(Player.STATE_READY);

    runMainLooperUntil(audioRenderer::hasReadStreamToEnd);
    blockVideoRenderer.set(false);
    hasRenderedFirstFrame.set(false);
    runMainLooperUntil(hasRenderedFirstFrame::get);

    assertThat(audioRendererAdvancedToNextPeriodCounter.get()).isEqualTo(1);
    assertThat(audioRenderer.hasReadStreamToEnd()).isTrue();
    assertThat(blockedVideoRenderer.hasReadStreamToEnd()).isFalse();

    player.release();
  }

  @Test
  public void resettingMediaSourcesGivesFreshSourceInfo() throws Exception {
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    Timeline firstTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setDurationUs(1_000_000_000).build());
    MediaSource firstSource = new FakeMediaSource(firstTimeline, ExoPlayerTestRunner.VIDEO_FORMAT);
    AtomicBoolean secondSourcePrepared = new AtomicBoolean();
    MediaSource secondSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          public synchronized void prepareSourceInternal(
              @Nullable TransferListener mediaTransferListener) {
            super.prepareSourceInternal(mediaTransferListener);
            secondSourcePrepared.set(true);
          }
        };
    Timeline thirdTimeline = new FakeTimeline();
    MediaSource thirdSource = new FakeMediaSource(thirdTimeline, ExoPlayerTestRunner.VIDEO_FORMAT);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);

    player.setMediaSource(firstSource);
    player.prepare();
    player.play();
    advance(player).untilTimelineChanges();
    player.setMediaSource(secondSource);
    runMainLooperUntil(secondSourcePrepared::get);
    player.setMediaSource(thirdSource);
    advance(player).untilState(Player.STATE_ENDED);

    // The first source's preparation completed with a real timeline. When the second source was
    // prepared, it immediately exposed a placeholder timeline, but the source info refresh from the
    // second source was suppressed as we replace it with the third source before the update
    // arrives.
    InOrder inOrder = inOrder(mockPlayerListener);
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(placeholderTimeline)),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(firstTimeline)), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(placeholderTimeline)),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockPlayerListener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(placeholderTimeline)),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockPlayerListener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(mockPlayerListener)
        .onTimelineChanged(
            argThat(noUid(thirdTimeline)), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder
        .verify(mockPlayerListener)
        .onTracksChanged(
            eq(
                new Tracks(
                    ImmutableList.of(
                        new Tracks.Group(
                            new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT),
                            /* adaptiveSupported= */ false,
                            new int[] {C.FORMAT_HANDLED},
                            /* trackSelected= */ new boolean[] {true})))));
    assertThat(renderer.isEnded).isTrue();

    player.release();
  }

  @Test
  public void repeatModeChanges() throws Exception {
    Timeline timeline = new FakeTimeline(/* windowCount= */ 3);
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilTimelineChanges();

    play(player).untilMediaItemIndex(/* mediaItemIndex= */ 1);
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    advance(player).untilMediaItemIndex(/* mediaItemIndex= */ 2);
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_ALL);
    advance(player).untilMediaItemIndex(/* mediaItemIndex= */ 0);
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    ArgumentCaptor<AnalyticsListener.EventTime> eventTimes =
        ArgumentCaptor.forClass(AnalyticsListener.EventTime.class);
    verify(mockAnalyticsListener, times(10))
        .onMediaItemTransition(eventTimes.capture(), any(), anyInt());
    assertThat(
            eventTimes.getAllValues().stream()
                .map(eventTime -> eventTime.currentWindowIndex)
                .collect(Collectors.toList()))
        .containsExactly(0, 1, 1, 2, 2, 0, 0, 0, 1, 2)
        .inOrder();
    assertThat(renderer.isEnded).isTrue();
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void shuffleModeEnabledChanges() throws Exception {
    Timeline fakeTimeline = new FakeTimeline();
    MediaSource[] fakeMediaSources = {
      new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
      new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
      new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT)
    };
    ConcatenatingMediaSource mediaSource =
        new ConcatenatingMediaSource(false, new FakeShuffleOrder(3), fakeMediaSources);
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    ArrayList<Integer> reportedDiscontinuityReasons = new ArrayList<>();
    ArrayList<Integer> reportedDiscontinuityPeriodIndices = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onPositionDiscontinuity(
              PositionInfo oldPosition,
              PositionInfo newPosition,
              @Player.DiscontinuityReason int reason) {
            reportedDiscontinuityReasons.add(reason);
            reportedDiscontinuityPeriodIndices.add(newPosition.periodIndex);
          }
        });
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.setRepeatMode(Player.REPEAT_MODE_ALL);

    play(player).untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setShuffleModeEnabled(true);
    play(player).untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    play(player).untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    play(player).untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setShuffleModeEnabled(false);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(reportedDiscontinuityPeriodIndices).containsExactly(1, 0, 2, 1, 2).inOrder();
    assertThat(reportedDiscontinuityReasons)
        .containsExactly(
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    assertThat(renderer.isEnded).isTrue();
  }

  @Test
  public void periodHoldersReleasedAfterSeekWithRepeatModeAll() throws Exception {
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .setRepeatMode(Player.REPEAT_MODE_ALL)
            .waitForPositionDiscontinuity()
            .seek(0) // Seek with repeat mode set to Player.REPEAT_MODE_ALL.
            .waitForPositionDiscontinuity()
            .setRepeatMode(Player.REPEAT_MODE_OFF) // Turn off repeat so that playback can finish.
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setRenderers(renderer)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(renderer.isEnded).isTrue();
  }

  @Test
  public void seekTo_indexLargerThanPlaylist_isIgnored() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaItem(MediaItem.fromUri("http://test"));

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 1000);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
    player.release();
  }

  @Test
  public void addMediaItems_indexLargerThanPlaylist_addsToEndOfPlaylist() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaItem(MediaItem.fromUri("http://test"));
    ImmutableList<MediaItem> addedItems =
        ImmutableList.of(MediaItem.fromUri("http://new1"), MediaItem.fromUri("http://new2"));

    player.addMediaItems(/* index= */ 5000, addedItems);

    assertThat(player.getMediaItemCount()).isEqualTo(3);
    assertThat(player.getMediaItemAt(1)).isEqualTo(addedItems.get(0));
    assertThat(player.getMediaItemAt(2)).isEqualTo(addedItems.get(1));
    player.release();
  }

  @Test
  public void removeMediaItems_fromIndexLargerThanPlaylist_isIgnored() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaItems(
        ImmutableList.of(MediaItem.fromUri("http://item1"), MediaItem.fromUri("http://item2")));

    player.removeMediaItems(/* fromIndex= */ 5000, /* toIndex= */ 6000);

    assertThat(player.getMediaItemCount()).isEqualTo(2);
    player.release();
  }

  @Test
  public void removeMediaItems_toIndexLargerThanPlaylist_removesUpToEndOfPlaylist()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaItems(
        ImmutableList.of(MediaItem.fromUri("http://item1"), MediaItem.fromUri("http://item2")));

    player.removeMediaItems(/* fromIndex= */ 1, /* toIndex= */ 6000);

    assertThat(player.getMediaItemCount()).isEqualTo(1);
    assertThat(player.getMediaItemAt(0).localConfiguration.uri.toString())
        .isEqualTo("http://item1");
    player.release();
  }

  @Test
  public void moveMediaItems_fromIndexLargerThanPlaylist_isIgnored() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ImmutableList<MediaItem> items =
        ImmutableList.of(MediaItem.fromUri("http://item1"), MediaItem.fromUri("http://item2"));
    player.setMediaItems(items);

    player.moveMediaItems(/* fromIndex= */ 5000, /* toIndex= */ 6000, /* newIndex= */ 0);

    assertThat(player.getMediaItemAt(0)).isEqualTo(items.get(0));
    assertThat(player.getMediaItemAt(1)).isEqualTo(items.get(1));
    player.release();
  }

  @Test
  public void moveMediaItems_toIndexLargerThanPlaylist_movesItemsUpToEndOfPlaylist()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ImmutableList<MediaItem> items =
        ImmutableList.of(MediaItem.fromUri("http://item1"), MediaItem.fromUri("http://item2"));
    player.setMediaItems(items);

    player.moveMediaItems(/* fromIndex= */ 1, /* toIndex= */ 6000, /* newIndex= */ 0);

    assertThat(player.getMediaItemAt(0)).isEqualTo(items.get(1));
    assertThat(player.getMediaItemAt(1)).isEqualTo(items.get(0));
    player.release();
  }

  @Test
  public void moveMediaItems_newIndexLargerThanPlaylist_movesItemsUpToEndOfPlaylist()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ImmutableList<MediaItem> items =
        ImmutableList.of(MediaItem.fromUri("http://item1"), MediaItem.fromUri("http://item2"));
    player.setMediaItems(items);

    player.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 1, /* newIndex= */ 5000);

    assertThat(player.getMediaItemAt(0)).isEqualTo(items.get(1));
    assertThat(player.getMediaItemAt(1)).isEqualTo(items.get(0));
    player.release();
  }

  @Test
  public void seekDiscontinuity() throws Exception {
    FakeTimeline timeline = new FakeTimeline(1);
    ActionSchedule actionSchedule = new ActionSchedule.Builder(TAG).seek(10).build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(timeline)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilEnded(TIMEOUT_MS);
    testRunner.assertPositionDiscontinuityReasonsEqual(Player.DISCONTINUITY_REASON_SEEK);
  }

  @Test
  public void seekDiscontinuityWithAdjustment() throws Exception {
    FakeTimeline timeline = new FakeTimeline(1);
    FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            FakeMediaPeriod mediaPeriod =
                new FakeMediaPeriod(
                    trackGroupArray,
                    allocator,
                    TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    /* deferOnPrepared= */ false);
            mediaPeriod.setSeekToUsOffset(10);
            return mediaPeriod;
          }
        };
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .seek(10)
            .play()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(mediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilEnded(TIMEOUT_MS);
    testRunner.assertPositionDiscontinuityReasonsEqual(
        Player.DISCONTINUITY_REASON_SEEK, Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT);
  }

  @Test
  public void internalDiscontinuityAtNewPosition() throws Exception {
    FakeTimeline timeline = new FakeTimeline();
    FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                mediaSourceEventDispatcher) {
              @Override
              public long selectTracks(
                  @Nullable ExoTrackSelection[] selections,
                  boolean[] mayRetainStreamFlags,
                  @Nullable SampleStream[] streams,
                  boolean[] streamResetFlags,
                  long positionUs) {
                long result =
                    super.selectTracks(
                        selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs);
                setDiscontinuityPositionUs(10);
                return result;
              }
            };
          }
        };
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(mediaSource);
    player.prepare();

    player.play();
    // Assert we reach the reported internal discontinuity.
    advance(player).untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_INTERNAL);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();
  }

  @Test
  public void internalDiscontinuityAtInitialPosition() throws Exception {
    FakeTimeline timeline = new FakeTimeline();
    FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                mediaSourceEventDispatcher) {
              @Override
              public long selectTracks(
                  @Nullable ExoTrackSelection[] selections,
                  boolean[] mayRetainStreamFlags,
                  @Nullable SampleStream[] streams,
                  boolean[] streamResetFlags,
                  long positionUs) {
                long result =
                    super.selectTracks(
                        selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs);
                // Set a discontinuity at the position this period is supposed to start at
                // anyway.
                setDiscontinuityPositionUs(
                    timeline.getWindow(/* windowIndex= */ 0, new Window()).positionInFirstPeriodUs);
                return result;
              }
            };
          }
        };
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context).setMediaSources(mediaSource))
            .build()
            .start()
            .blockUntilEnded(TIMEOUT_MS);
    // If the position is unchanged we do not expect the discontinuity to be reported externally.
    testRunner.assertNoPositionDiscontinuities();
  }

  @Test
  public void allActivatedTrackSelectionAreReleasedForSinglePeriod() throws Exception {
    MediaSource mediaSource =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    FakeTrackSelector trackSelector = new FakeTrackSelector();

    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setRenderers(videoRenderer, audioRenderer)
                .setTrackSelector(trackSelector))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    List<FakeTrackSelection> createdTrackSelections = trackSelector.getAllTrackSelections();
    int numSelectionsEnabled = 0;
    // Assert that all tracks selection are disabled at the end of the playback.
    for (FakeTrackSelection trackSelection : createdTrackSelections) {
      assertThat(trackSelection.isEnabled).isFalse();
      numSelectionsEnabled += trackSelection.enableCount;
    }
    // There are 2 renderers, and track selections are made once (1 period).
    assertThat(createdTrackSelections).hasSize(2);
    assertThat(numSelectionsEnabled).isEqualTo(2);
  }

  @Test
  public void setTrackSelectionParameters_rapidUpdate_notifiesSequentially() throws Exception {
    MediaSource mediaSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT);
    List<DefaultTrackSelector.Parameters> parameterHistory = new ArrayList<>();
    FakeTrackSelector trackSelector =
        new FakeTrackSelector() {
          @Override
          protected void selectAllTracks(
              ExoTrackSelection.@Nullable Definition[] definitions,
              MappedTrackInfo mappedTrackInfo,
              int[][][] rendererFormatSupports,
              int[] rendererMixedMimeTypeAdaptationSupports,
              Parameters params) {
            super.selectAllTracks(
                definitions,
                mappedTrackInfo,
                rendererFormatSupports,
                rendererMixedMimeTypeAdaptationSupports,
                params);
            parameterHistory.add(params);
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setTrackSelector(trackSelector))
            .build();
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    // Initial track selection happens during prepare/ready. Clear history to focus on updates.
    parameterHistory.clear();
    // Trigger two parameter changes in rapid succession on the application thread.
    DefaultTrackSelector.Parameters params1 =
        trackSelector.buildUponParameters().setPreferredAudioLanguage("eng").build();
    DefaultTrackSelector.Parameters params2 =
        trackSelector.buildUponParameters().setPreferredAudioLanguage("deu").build();

    player.setTrackSelectionParameters(params1);
    player.setTrackSelectionParameters(params2);

    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    assertThat(parameterHistory).containsExactly(params1, params2).inOrder();
  }

  @Test
  public void allActivatedTrackSelectionAreReleasedForMultiPeriods() throws Exception {
    Timeline timeline = new FakeTimeline(/* windowCount= */ 2);
    MediaSource mediaSource =
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    FakeTrackSelector trackSelector = new FakeTrackSelector();

    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setRenderers(videoRenderer, audioRenderer)
                .setTrackSelector(trackSelector))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    List<FakeTrackSelection> createdTrackSelections = trackSelector.getAllTrackSelections();
    int numSelectionsEnabled = 0;
    // Assert that all tracks selection are disabled at the end of the playback.
    for (FakeTrackSelection trackSelection : createdTrackSelections) {
      assertThat(trackSelection.isEnabled).isFalse();
      numSelectionsEnabled += trackSelection.enableCount;
    }
    // There are 2 renderers, and track selections are made twice (2 periods).
    assertThat(createdTrackSelections).hasSize(4);
    assertThat(numSelectionsEnabled).isEqualTo(4);
  }

  @Test
  public void allActivatedTrackSelectionAreReleasedWhenTrackSelectionsAreRemade() throws Exception {
    MediaSource mediaSource =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    final FakeTrackSelector trackSelector = new FakeTrackSelector();
    ActionSchedule disableTrackAction =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .disableRenderer(0)
            .play()
            .build();

    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setRenderers(videoRenderer, audioRenderer)
                .setTrackSelector(trackSelector)
                .setActionSchedule(disableTrackAction))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    List<FakeTrackSelection> createdTrackSelections = trackSelector.getAllTrackSelections();
    int numSelectionsEnabled = 0;
    // Assert that all tracks selection are disabled at the end of the playback.
    for (FakeTrackSelection trackSelection : createdTrackSelections) {
      assertThat(trackSelection.isEnabled).isFalse();
      numSelectionsEnabled += trackSelection.enableCount;
    }
    // There are 2 renderers, and track selections are made twice. The second time one renderer is
    // disabled, so only one out of the two track selections is enabled.
    assertThat(createdTrackSelections).hasSize(3);
    assertThat(numSelectionsEnabled).isEqualTo(3);
  }

  @Test
  public void allActivatedTrackSelectionAreReleasedWhenTrackSelectionsAreReused() throws Exception {
    MediaSource mediaSource =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    final FakeTrackSelector trackSelector =
        new FakeTrackSelector(/* mayReuseTrackSelection= */ true);
    ActionSchedule disableTrackAction =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .disableRenderer(0)
            .play()
            .build();

    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setRenderers(videoRenderer, audioRenderer)
                .setTrackSelector(trackSelector)
                .setActionSchedule(disableTrackAction))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    List<FakeTrackSelection> createdTrackSelections = trackSelector.getAllTrackSelections();
    int numSelectionsEnabled = 0;
    // Assert that all tracks selection are disabled at the end of the playback.
    for (FakeTrackSelection trackSelection : createdTrackSelections) {
      assertThat(trackSelection.isEnabled).isFalse();
      numSelectionsEnabled += trackSelection.enableCount;
    }
    // There are 2 renderers, and track selections are made twice. The second time one renderer is
    // disabled, and the selector re-uses the previous selection for the enabled renderer. So we
    // expect two track selections, one of which will have been enabled twice.
    assertThat(createdTrackSelections).hasSize(2);
    assertThat(numSelectionsEnabled).isEqualTo(3);
  }

  @Test
  public void setTrackSelectionParameters_onlyAffectingReadingPeriodMediaItem_selectsCorrectTracks()
      throws Exception {
    Format audioFormat1 =
        ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setAverageBitrate(50_000).build();
    Format audioFormat2 = audioFormat1.buildUpon().setAverageBitrate(100_000).build();
    Format audioFormat3 = audioFormat1.buildUpon().setAverageBitrate(60_000).build();
    DefaultTrackSelector defaultTrackSelector = new DefaultTrackSelector(context);
    defaultTrackSelector.setParameters(
        defaultTrackSelector
            .buildUponParameters()
            .setExceedAudioConstraintsIfNecessary(false)
            .build());
    Timeline timeline = new FakeTimeline();
    AtomicInteger createMediaPeriodCounter = new AtomicInteger();
    AtomicReference<ExoTrackSelection[]> exoTrackSelectionAtomicReferenceMediaItem1 =
        new AtomicReference<>();
    AtomicReference<ExoTrackSelection[]> exoTrackSelectionAtomicReferenceMediaItem2 =
        new AtomicReference<>();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setTrackSelector(defaultTrackSelector))
            .build();
    player.addMediaSources(
        ImmutableList.of(
            new FakeMediaSource(timeline, audioFormat1) {
              @Override
              public MediaPeriod createPeriod(
                  MediaPeriodId id, Allocator allocator, long startPositionUs) {
                return new ForwardingMediaPeriod(
                    super.createPeriod(id, allocator, startPositionUs),
                    exoTrackSelectionAtomicReferenceMediaItem1);
              }

              @Override
              public void releasePeriod(MediaPeriod mediaPeriod) {
                if (mediaPeriod instanceof ForwardingMediaPeriod) {
                  super.releasePeriod(((ForwardingMediaPeriod) mediaPeriod).mediaPeriod);
                } else {
                  super.releasePeriod(mediaPeriod);
                }
              }
            },
            new FakeMediaSource(timeline, audioFormat2, audioFormat3) {
              @Override
              public MediaPeriod createPeriod(
                  MediaPeriodId id, Allocator allocator, long startPositionUs) {
                createMediaPeriodCounter.getAndIncrement();
                return new ForwardingMediaPeriod(
                    super.createPeriod(id, allocator, startPositionUs),
                    exoTrackSelectionAtomicReferenceMediaItem2);
              }

              @Override
              public void releasePeriod(MediaPeriod mediaPeriod) {
                if (mediaPeriod instanceof ForwardingMediaPeriod) {
                  super.releasePeriod(((ForwardingMediaPeriod) mediaPeriod).mediaPeriod);
                } else {
                  super.releasePeriod(mediaPeriod);
                }
              }
            }));
    player.prepare();

    play(player).untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 500);
    assertThat(exoTrackSelectionAtomicReferenceMediaItem2.get()[1]).isNotNull();
    assertThat(exoTrackSelectionAtomicReferenceMediaItem2.get()[1].getFormat(0))
        .isEqualTo(audioFormat2);
    // Alter track selection parameters to invalidate track selection on second media item only.
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setMaxAudioBitrate(70_000).build());
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(createMediaPeriodCounter.get()).isEqualTo(2);
    assertThat(exoTrackSelectionAtomicReferenceMediaItem1.get()[1]).isNotNull();
    assertThat(exoTrackSelectionAtomicReferenceMediaItem1.get()[1].getFormat(0))
        .isEqualTo(audioFormat1);
    assertThat(exoTrackSelectionAtomicReferenceMediaItem2.get()[1]).isNotNull();
    assertThat(exoTrackSelectionAtomicReferenceMediaItem2.get()[1].getFormat(0))
        .isEqualTo(audioFormat3);
  }

  @Test
  public void
      trackReselection_withPerStreamMediaProgressionAndReadingAhead_recreatesReadingPeriods()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }

    AtomicInteger item2CreateCounter = new AtomicInteger();
    AtomicInteger item3CreateCounter = new AtomicInteger();
    AtomicInteger item3OnStreamChangedCount = new AtomicInteger();
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(10_000).build());

    MediaSource mediaItem1 =
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);

    // Video renderer is blocked from finishing this period.
    Format mediaItem2AudioFormat =
        ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setAverageBitrate(50_000).build();
    MediaSource mediaItem2 =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT, mediaItem2AudioFormat) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            item2CreateCounter.incrementAndGet();
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              protected FakeSampleStream createSampleStream(
                  Allocator allocator,
                  MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  Format initialFormat,
                  List<FakeSampleStreamItem> fakeSampleStreamItems) {
                return new FakeSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    fakeSampleStreamItems) {
                  @Override
                  public int readData(
                      FormatHolder formatHolder,
                      DecoderInputBuffer buffer,
                      @ReadFlags int readFlags) {
                    if (MimeTypes.isVideo(initialFormat.sampleMimeType)) {
                      int result = super.readData(formatHolder, buffer, readFlags);
                      // Hold video reading period here by preventing it from seeing EOS.
                      return result == C.RESULT_BUFFER_READ && buffer.isEndOfStream()
                          ? C.RESULT_NOTHING_READ
                          : result;
                    }
                    return super.readData(formatHolder, buffer, readFlags);
                  }
                };
              }
            };
          }
        };

    Format mediaItem3AudioFormat1 =
        ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setAverageBitrate(100_000).build();
    Format mediaItem3AudioFormat2 =
        ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setAverageBitrate(60_000).build();
    MediaSource mediaItem3 =
        new FakeMediaSource(new FakeTimeline(), mediaItem3AudioFormat1, mediaItem3AudioFormat2) {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            item3CreateCounter.incrementAndGet();
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };

    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              // Video Renderer: Prevent reporting isEnded() to keep playing period on Item 1.
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener) {
                @Override
                public boolean isEnded() {
                  return false;
                }
              },
              new FakeAudioRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  audioListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaSource.MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  item3OnStreamChangedCount.incrementAndGet();
                }
              }
            };

    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    player.setMediaSources(ImmutableList.of(mediaItem1, mediaItem2, mediaItem3));
    player.prepare();
    player.play();

    // Wait until the audio renderer has transitioned to reading mediaItem3.
    runMainLooperUntil(() -> item3OnStreamChangedCount.get() > 2);

    // Verify playing period is still Item 1.
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);

    // Trigger reselection that affects Item 3 (bitrate constraint 75k affects item 3's 100k).
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setMaxAudioBitrate(75_000).build());

    runMainLooperUntil(() -> item3OnStreamChangedCount.get() > 4);
    advance(player).untilPendingCommandsAreFullyHandled();

    // Verify both Item 2 (video reading) and Item 3 (audio reading) were recreated (count = 2).
    assertThat(item2CreateCounter.get()).isEqualTo(2);
    assertThat(item3CreateCounter.get()).isEqualTo(2);

    player.release();
  }

  @Test
  public void dynamicTimelineChangeReason() throws Exception {
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setSeekable(false)
                .setDurationUs(100000)
                .build());
    final Timeline timeline2 =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setSeekable(false).setDurationUs(20000).build());
    final FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForTimelineChanged(
                timeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .executeRunnable(() -> mediaSource.setNewSourceInfo(timeline2))
            .waitForTimelineChanged(
                timeline2, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .play()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(mediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilEnded(TIMEOUT_MS);
    testRunner.assertTimelinesSame(placeholderTimeline, timeline, timeline2);
    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void resetMediaSourcesWithPositionResetAndShufflingUsesFirstPeriod() throws Exception {
    Timeline fakeTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100000).build());
    ConcatenatingMediaSource firstMediaSource =
        new ConcatenatingMediaSource(
            /* isAtomic= */ false,
            new FakeShuffleOrder(/* length= */ 2),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    ConcatenatingMediaSource secondMediaSource =
        new ConcatenatingMediaSource(
            /* isAtomic= */ false,
            new FakeShuffleOrder(/* length= */ 2),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    AnalyticsListener mockAnalyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockAnalyticsListener);
    player.setMediaSource(firstMediaSource);
    player.prepare();

    // Wait for first preparation and enable shuffling. Plays period 0.
    advance(player).untilState(Player.STATE_READY);
    player.setShuffleModeEnabled(true);
    player.setMediaSource(secondMediaSource, /* resetPosition= */ true);
    // Set the second media source (with position reset).
    // Plays period 1 and 0 because of the reversed fake shuffle order.
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    ArgumentCaptor<AnalyticsListener.EventTime> eventTimes =
        ArgumentCaptor.forClass(AnalyticsListener.EventTime.class);
    verify(mockAnalyticsListener, times(3))
        .onMediaItemTransition(eventTimes.capture(), any(), anyInt());
    assertThat(eventTimes.getAllValues().stream().map(eventTime -> eventTime.currentWindowIndex))
        .containsExactly(0, 1, 0)
        .inOrder();
  }

  @Test
  public void setPlaybackSpeedBeforePreparationCompletesSucceeds() throws Exception {
    // Test that no exception is thrown when playback parameters are updated between creating a
    // period and preparation of the period completing.
    CountDownLatch createPeriodCalledCountDownLatch = new CountDownLatch(1);
    FakeMediaPeriod[] fakeMediaPeriodHolder = new FakeMediaPeriod[1];
    MediaSource mediaSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            // Defer completing preparation of the period until playback parameters have been set.
            fakeMediaPeriodHolder[0] =
                new FakeMediaPeriod(
                    trackGroupArray,
                    allocator,
                    TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    /* deferOnPrepared= */ true);
            createPeriodCalledCountDownLatch.countDown();
            return fakeMediaPeriodHolder[0];
          }
        };
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(mediaSource);
    player.prepare();

    // Block until createPeriod has been called on the fake media source.
    player.getClock().onThreadBlocked();
    createPeriodCalledCountDownLatch.await();
    // Set playback speed (while the fake media period is not yet prepared).
    player.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2f));
    // Complete preparation of the fake media period.
    fakeMediaPeriodHolder[0].setPreparationComplete();
    advance(player).untilState(Player.STATE_READY);
    player.release();
  }

  @Test
  public void seekBeforePreparationCompletes_seeksToCorrectPosition() throws Exception {
    CountDownLatch createPeriodCalledCountDownLatch = new CountDownLatch(1);
    FakeMediaPeriod[] fakeMediaPeriodHolder = new FakeMediaPeriod[1];
    FakeMediaSource mediaSource =
        new FakeMediaSource(/* timeline= */ null, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            // Defer completing preparation of the period until seek has been sent.
            fakeMediaPeriodHolder[0] =
                new FakeMediaPeriod(
                    trackGroupArray,
                    allocator,
                    TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    /* deferOnPrepared= */ true);
            createPeriodCalledCountDownLatch.countDown();
            return fakeMediaPeriodHolder[0];
          }
        };
    AtomicLong positionWhenReady = new AtomicLong();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            // Ensure we use the MaskingMediaPeriod by delaying the initial timeline update.
            .delay(1)
            .executeRunnable(() -> mediaSource.setNewSourceInfo(new FakeTimeline()))
            .waitForTimelineChanged()
            // Block until createPeriod has been called on the fake media source.
            .executeRunnable(() -> {
              try {
                createPeriodCalledCountDownLatch.await();
              } catch (InterruptedException e) {
                throw new IllegalStateException(e);
              }
            })
            // Seek before preparation completes.
            .seek(5000)
            // Complete preparation of the fake media period.
            .executeRunnable(() -> fakeMediaPeriodHolder[0].setPreparationComplete())
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    positionWhenReady.set(player.getCurrentPosition());
                  }
                })
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .initialSeek(/* mediaItemIndex= */ 0, /* positionMs= */ 2000)
                .setMediaSources(mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(positionWhenReady.get()).isAtLeast(5000);
  }

  @Test
  public void stop_correctMasking() throws Exception {
    int[] currentMediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    long[] currentPosition = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    long[] bufferedPosition = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    long[] totalBufferedDuration = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    final FakeMediaSource mediaSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ 1000)
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndex[0] = player.getCurrentMediaItemIndex();
                    currentPosition[0] = player.getCurrentPosition();
                    bufferedPosition[0] = player.getBufferedPosition();
                    totalBufferedDuration[0] = player.getTotalBufferedDuration();
                    player.stop();
                    currentMediaItemIndex[1] = player.getCurrentMediaItemIndex();
                    currentPosition[1] = player.getCurrentPosition();
                    bufferedPosition[1] = player.getBufferedPosition();
                    totalBufferedDuration[1] = player.getTotalBufferedDuration();
                  }
                })
            .waitForPlaybackState(Player.STATE_IDLE)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndex[2] = player.getCurrentMediaItemIndex();
                    currentPosition[2] = player.getCurrentPosition();
                    bufferedPosition[2] = player.getBufferedPosition();
                    totalBufferedDuration[2] = player.getTotalBufferedDuration();
                  }
                })
            .build();

    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(mediaSource, mediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    testRunner.assertPositionDiscontinuityReasonsEqual(Player.DISCONTINUITY_REASON_SEEK);

    assertThat(currentMediaItemIndex[0]).isEqualTo(1);
    assertThat(currentPosition[0]).isEqualTo(1000);
    assertThat(bufferedPosition[0]).isEqualTo(10000);
    assertThat(totalBufferedDuration[0]).isEqualTo(9000);

    assertThat(currentMediaItemIndex[1]).isEqualTo(1);
    assertThat(currentPosition[1]).isEqualTo(1000);
    assertThat(bufferedPosition[1]).isEqualTo(1000);
    assertThat(totalBufferedDuration[1]).isEqualTo(0);

    assertThat(currentMediaItemIndex[2]).isEqualTo(1);
    assertThat(currentPosition[2]).isEqualTo(1000);
    assertThat(bufferedPosition[2]).isEqualTo(1000);
    assertThat(totalBufferedDuration[2]).isEqualTo(0);
  }

  @Test
  public void stopWhileLoading_correctMaskingIsLoading() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setMediaSource(new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1)));
    player.prepare();
    advance(player).untilLoadingIs(true);

    assertThat(player.isLoading()).isTrue();
    player.stop();
    assertThat(player.isLoading()).isFalse();

    player.release();
  }

  @Test
  public void stop_releasesMediaSource() throws Exception {
    Timeline timeline = new FakeTimeline();
    final FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG).waitForPlaybackState(Player.STATE_READY).stop().build();

    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    mediaSource.assertReleased();
  }

  @Test
  public void stop_withLiveStream_currentPeriodIsPlaceholder() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    FakeTimeline fakeTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setLive(true).build());
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(fakeTimeline)));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    assertThat(
            player
                .getCurrentTimeline()
                .getPeriod(player.getCurrentPeriodIndex(), new Timeline.Period())
                .isPlaceholder)
        .isFalse();

    player.stop();

    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(
            player
                .getCurrentTimeline()
                .getPeriod(player.getCurrentPeriodIndex(), new Timeline.Period())
                .isPlaceholder)
        .isTrue();
    player.release();
  }

  @Test
  public void stop_withVodStream_currentPeriodIsPlaceholder() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource()));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    assertThat(
            player
                .getCurrentTimeline()
                .getPeriod(player.getCurrentPeriodIndex(), new Timeline.Period())
                .isPlaceholder)
        .isFalse();

    player.stop();

    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(
            player
                .getCurrentTimeline()
                .getPeriod(player.getCurrentPeriodIndex(), new Timeline.Period())
                .isPlaceholder)
        .isTrue();
    player.release();
  }

  @Test
  public void playbackError_withLiveStream_currentPeriodIsPlaceholder() throws TimeoutException {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    FakeTimeline fakeTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setLive(true).build());
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource(fakeTimeline) {
          @Override
          public Timeline getInitialTimeline() {
            return fakeTimeline;
          }

          @Override
          public synchronized void prepareSourceInternal(
              @Nullable TransferListener mediaTransferListener) {
            super.prepareSourceInternal(mediaTransferListener);
            throw new IllegalArgumentException();
          }
        };
    player.addMediaSources(ImmutableList.of(fakeMediaSource));
    player.prepare();
    assertThat(
            player
                .getCurrentTimeline()
                .getPeriod(player.getCurrentPeriodIndex(), new Timeline.Period())
                .isPlaceholder)
        .isFalse();

    advance(player).untilPlayerError();

    assertThat(
            player
                .getCurrentTimeline()
                .getPeriod(player.getCurrentPeriodIndex(), new Timeline.Period())
                .isPlaceholder)
        .isTrue();
    player.release();
  }

  @Test
  public void release_correctMasking() throws Exception {
    int[] currentMediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    long[] currentPosition = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    long[] bufferedPosition = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    long[] totalBufferedDuration = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    final FakeMediaSource mediaSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ 1000)
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndex[0] = player.getCurrentMediaItemIndex();
                    currentPosition[0] = player.getCurrentPosition();
                    bufferedPosition[0] = player.getBufferedPosition();
                    totalBufferedDuration[0] = player.getTotalBufferedDuration();
                    player.release();
                    currentMediaItemIndex[1] = player.getCurrentMediaItemIndex();
                    currentPosition[1] = player.getCurrentPosition();
                    bufferedPosition[1] = player.getBufferedPosition();
                    totalBufferedDuration[1] = player.getTotalBufferedDuration();
                  }
                })
            .waitForPlaybackState(Player.STATE_IDLE)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndex[2] = player.getCurrentMediaItemIndex();
                    currentPosition[2] = player.getCurrentPosition();
                    bufferedPosition[2] = player.getBufferedPosition();
                    totalBufferedDuration[2] = player.getTotalBufferedDuration();
                  }
                })
            .build();

    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource, mediaSource)
                .setExpectedPlayerEndedCount(0)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(currentMediaItemIndex[0]).isEqualTo(1);
    assertThat(currentPosition[0]).isGreaterThan(0);
    assertThat(bufferedPosition[0]).isEqualTo(10000);
    assertThat(totalBufferedDuration[0]).isEqualTo(10000 - currentPosition[0]);

    assertThat(currentMediaItemIndex[1]).isEqualTo(1);
    assertThat(currentPosition[1]).isEqualTo(currentPosition[0]);
    assertThat(bufferedPosition[1]).isEqualTo(1000);
    assertThat(totalBufferedDuration[1]).isEqualTo(0);

    assertThat(currentMediaItemIndex[2]).isEqualTo(1);
    assertThat(currentPosition[2]).isEqualTo(currentPosition[0]);
    assertThat(bufferedPosition[2]).isEqualTo(1000);
    assertThat(totalBufferedDuration[2]).isEqualTo(0);
  }

  @Test
  public void releaseWhileLoading_correctMaskingIsLoading() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setMediaSource(new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1)));
    player.prepare();
    advance(player).untilLoadingIs(true);

    assertThat(player.isLoading()).isTrue();
    player.release();
    assertThat(player.isLoading()).isFalse();
  }

  @Test
  public void settingNewStartPositionPossibleAfterStopAndClearMediaItems() throws Exception {
    Timeline timeline = new FakeTimeline();
    Timeline secondTimeline = new FakeTimeline(/* windowCount= */ 2);
    MediaSource secondSource =
        new FakeMediaSource(secondTimeline, ExoPlayerTestRunner.VIDEO_FORMAT);
    AtomicInteger mediaItemIndexAfterStop = new AtomicInteger();
    AtomicLong positionAfterStop = new AtomicLong();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_READY)
            .stop()
            .clearMediaItems()
            .waitForPlaybackState(Player.STATE_IDLE)
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ 1000)
            .setMediaSources(secondSource)
            .prepare()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    mediaItemIndexAfterStop.set(player.getCurrentMediaItemIndex());
                    positionAfterStop.set(player.getCurrentPosition());
                  }
                })
            .waitForPlaybackState(Player.STATE_READY)
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(timeline)
                    .setActionSchedule(actionSchedule)
                    .setExpectedPlayerEndedCount(2))
            .build()
            .start()
            .blockUntilEnded(TIMEOUT_MS);
    testRunner.assertPlaybackStatesEqual(
        Player.STATE_BUFFERING,
        Player.STATE_READY,
        Player.STATE_IDLE,
        Player.STATE_BUFFERING,
        Player.STATE_READY,
        Player.STATE_ENDED);
    testRunner.assertTimelinesSame(
        placeholderTimeline,
        timeline,
        Timeline.EMPTY,
        new FakeMediaSource.InitialTimeline(secondTimeline),
        secondTimeline);
    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED, // stop(true)
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    assertThat(mediaItemIndexAfterStop.get()).isEqualTo(1);
    assertThat(positionAfterStop.get()).isAtLeast(1000L);
    testRunner.assertPlayedPeriodIndices(0, 1);
  }

  @Test
  public void resetPlaylistWithPreviousPosition() throws Exception {
    Object firstWindowId = new Object();
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(firstWindowId).build());
    Timeline firstExpectedMaskingTimeline =
        new MaskingMediaSource.PlaceholderTimeline(
            FAKE_MEDIA_ITEM.buildUpon().setTag(firstWindowId).build());
    Object secondWindowId = new Object();
    Timeline secondTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(secondWindowId).build());
    Timeline secondExpectedMaskingTimeline =
        new MaskingMediaSource.PlaceholderTimeline(
            FAKE_MEDIA_ITEM.buildUpon().setTag(secondWindowId).build());
    MediaSource secondSource = new FakeMediaSource(secondTimeline);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Timeline> reportedTimelines = new ArrayList<>();
    ArrayList<Integer> reportedReasons = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelines.add(timeline);
            reportedReasons.add(reason);
          }
        });
    player.setMediaSource(new FakeMediaSource(timeline));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    play(player).untilPositionAtLeast(2000);
    player.setMediaSource(secondSource, /* startPositionMs= */ 2000);
    advance(player).untilTimelineChanges();
    long positionAfterReprepare = player.getCurrentPosition();
    player.release();

    assertTimelinesSame(
        reportedTimelines,
        ImmutableList.of(
            firstExpectedMaskingTimeline, timeline, secondExpectedMaskingTimeline, secondTimeline));
    assertThat(reportedReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        .inOrder();
    assertThat(positionAfterReprepare).isAtLeast(2000L);
  }

  @Test
  public void resetPlaylistStartsFromDefaultPosition() throws Exception {
    Object firstWindowId = new Object();
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(firstWindowId).build());
    Timeline firstExpectedPlaceholderTimeline =
        new MaskingMediaSource.PlaceholderTimeline(
            FAKE_MEDIA_ITEM.buildUpon().setTag(firstWindowId).build());
    Object secondWindowId = new Object();
    Timeline secondTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(secondWindowId).build());
    Timeline secondExpectedPlaceholderTimeline =
        new MaskingMediaSource.PlaceholderTimeline(
            FAKE_MEDIA_ITEM.buildUpon().setTag(secondWindowId).build());
    MediaSource secondSource = new FakeMediaSource(secondTimeline);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Timeline> reportedTimelines = new ArrayList<>();
    ArrayList<Integer> reportedReasons = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelines.add(timeline);
            reportedReasons.add(reason);
          }
        });
    player.setMediaSource(new FakeMediaSource(timeline));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    play(player).untilPositionAtLeast(2000);
    player.setMediaSource(secondSource, /* resetPosition= */ true);
    advance(player).untilTimelineChanges();
    long positionAfterReprepare = player.getCurrentPosition();
    player.release();

    assertTimelinesSame(
        reportedTimelines,
        ImmutableList.of(
            firstExpectedPlaceholderTimeline,
            timeline,
            secondExpectedPlaceholderTimeline,
            secondTimeline));
    assertThat(reportedReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        .inOrder();
    assertThat(positionAfterReprepare).isEqualTo(0L);
  }

  @Test
  public void resetPlaylistWithoutResettingPositionStartsFromOldPosition() throws Exception {
    Object firstWindowId = new Object();
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(firstWindowId).build());
    Timeline firstExpectedPlaceholderTimeline =
        new MaskingMediaSource.PlaceholderTimeline(
            FAKE_MEDIA_ITEM.buildUpon().setTag(firstWindowId).build());
    Object secondWindowId = new Object();
    Timeline secondTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(secondWindowId).build());
    Timeline secondExpectedPlaceholderTimeline =
        new MaskingMediaSource.PlaceholderTimeline(
            FAKE_MEDIA_ITEM.buildUpon().setTag(secondWindowId).build());
    MediaSource secondSource = new FakeMediaSource(secondTimeline);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Timeline> reportedTimelines = new ArrayList<>();
    ArrayList<Integer> reportedReasons = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelines.add(timeline);
            reportedReasons.add(reason);
          }
        });
    player.setMediaSource(new FakeMediaSource(timeline));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    play(player).untilPositionAtLeast(2000);
    player.setMediaSource(secondSource, /* resetPosition= */ false);
    advance(player).untilTimelineChanges();
    long positionAfterReprepare = player.getCurrentPosition();
    player.release();

    assertTimelinesSame(
        reportedTimelines,
        ImmutableList.of(
            firstExpectedPlaceholderTimeline,
            timeline,
            secondExpectedPlaceholderTimeline,
            secondTimeline));
    assertThat(reportedReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        .inOrder();
    assertThat(positionAfterReprepare).isAtLeast(2000L);
  }

  @Test
  public void stopAndClearMediaItemsDuringPreparationOverwritesPreparation() throws Exception {
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .stop()
            .clearMediaItems()
            .waitForPendingPlayerCommands()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(new FakeTimeline())
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    testRunner.assertTimelinesSame(placeholderTimeline, Timeline.EMPTY);
    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
  }

  @Test
  public void stopAndSeekAfterStopDoesNotResetTimeline() throws Exception {
    Timeline timeline = new FakeTimeline();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_READY)
            .stop()
            .stop()
            // Wait until the player fully processed the second stop to see that no further
            // callbacks are triggered.
            .waitForPendingPlayerCommands()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(timeline)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    testRunner.assertTimelinesSame(
        placeholderTimeline, timeline, createPlaceholderWrapperTimeline(timeline));
    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void reprepareAfterPlaybackError() throws Exception {
    Timeline timeline = new FakeTimeline();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_READY)
            .throwPlaybackException(
                ExoPlaybackException.createForSource(
                    new IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            .waitForPlaybackState(Player.STATE_IDLE)
            .prepare()
            .waitForPlaybackState(Player.STATE_READY)
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(timeline)
                    .setActionSchedule(actionSchedule))
            .build();
    try {
      testRunner.start().blockUntilActionScheduleFinished(TIMEOUT_MS).blockUntilEnded(TIMEOUT_MS);
      fail();
    } catch (ExoPlaybackException e) {
      // Expected exception.
    }
    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    testRunner.assertTimelinesSame(
        placeholderTimeline, timeline, createPlaceholderWrapperTimeline(timeline), timeline);
  }

  @Test
  public void seekAndReprepareAfterPlaybackError_keepsSeekPositionAndTimeline() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    FakeMediaSource fakeMediaSource = new FakeMediaSource();
    player.setMediaSource(fakeMediaSource);

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player
        .createMessage((type, payload) -> {
          throw ExoPlaybackException.createForSource(
              new IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
        })
        .send();
    advance(player).untilPlayerError();
    player.seekTo(/* positionMs= */ 50);
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAfterSeekHandled = player.getCurrentPosition();
    // Delay re-preparation to force player to use its masking mechanisms.
    fakeMediaSource.setAllowPreparation(false);
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAfterReprepareHandled = player.getCurrentPosition();
    fakeMediaSource.setAllowPreparation(true);
    advance(player).untilState(Player.STATE_READY);
    long positionWhenFullyReadyAfterReprepare = player.getCurrentPosition();
    player.release();

    verify(mockListener, times(4)).onTimelineChanged(any(), anyInt());
    InOrder inOrder = inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder.verify(mockListener).onPlaybackStateChanged(Player.STATE_BUFFERING);
    // Source update at reset after playback exception (isPlaceholder=true)
    inOrder
        .verify(mockListener)
        .onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder.verify(mockListener).onPlaybackStateChanged(Player.STATE_READY);
    // Source update replacing wrapper timeline of reset (isPlaceholder=false)
    inOrder
        .verify(mockListener)
        .onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder.verify(mockListener).onPlaybackStateChanged(Player.STATE_IDLE);
    inOrder.verify(mockListener).onPlaybackStateChanged(Player.STATE_BUFFERING);
    // Source update at second preparation
    inOrder
        .verify(mockListener)
        .onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    inOrder.verify(mockListener).onPlaybackStateChanged(Player.STATE_READY);

    assertThat(positionAfterSeekHandled).isEqualTo(50);
    assertThat(positionAfterReprepareHandled).isEqualTo(50);
    assertThat(positionWhenFullyReadyAfterReprepare).isEqualTo(50);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void restartAfterEmptyTimelineWithShuffleModeEnabledUsesCorrectFirstPeriod()
      throws Exception {
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(/* isAtomic= */ false, new FakeShuffleOrder(0));
    AtomicInteger mediaItemIndexAfterAddingSources = new AtomicInteger();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .setShuffleModeEnabled(true)
            // Preparing with an empty media source will transition to ended state.
            .waitForPlaybackState(Player.STATE_ENDED)
            // Add two sources at once such that the default start position in the shuffled order
            // will be the second source.
            .executeRunnable(() ->
                concatenatingMediaSource.addMediaSources(
                    ImmutableList.of(new FakeMediaSource(), new FakeMediaSource())))
            .waitForTimelineChanged()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    mediaItemIndexAfterAddingSources.set(player.getCurrentMediaItemIndex());
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(concatenatingMediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(mediaItemIndexAfterAddingSources.get()).isEqualTo(1);
  }

  @Test
  public void playbackErrorAndReprepareDoesNotResetPosition() throws Exception {
    final Timeline timeline = new FakeTimeline(/* windowCount= */ 2);
    final long[] positionHolder = new long[3];
    final int[] mediaItemIndexHolder = new int[3];
    final FakeMediaSource firstMediaSource = new FakeMediaSource(timeline);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .playUntilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 500)
            .throwPlaybackException(
                ExoPlaybackException.createForSource(
                    new IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            .waitForPlaybackState(Player.STATE_IDLE)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Position while in error state
                    positionHolder[0] = player.getCurrentPosition();
                    mediaItemIndexHolder[0] = player.getCurrentMediaItemIndex();
                  }
                })
            .prepare()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Position while repreparing.
                    positionHolder[1] = player.getCurrentPosition();
                    mediaItemIndexHolder[1] = player.getCurrentMediaItemIndex();
                  }
                })
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Position after repreparation finished.
                    positionHolder[2] = player.getCurrentPosition();
                    mediaItemIndexHolder[2] = player.getCurrentMediaItemIndex();
                  }
                })
            .play()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(firstMediaSource)
                    .setActionSchedule(actionSchedule))
            .build();
    try {
      testRunner.start().blockUntilActionScheduleFinished(TIMEOUT_MS).blockUntilEnded(TIMEOUT_MS);
      fail();
    } catch (ExoPlaybackException e) {
      // Expected exception.
    }
    assertThat(positionHolder[0]).isAtLeast(500L);
    assertThat(positionHolder[1]).isEqualTo(positionHolder[0]);
    assertThat(positionHolder[2]).isEqualTo(positionHolder[0]);
    assertThat(mediaItemIndexHolder[0]).isEqualTo(1);
    assertThat(mediaItemIndexHolder[1]).isEqualTo(1);
    assertThat(mediaItemIndexHolder[2]).isEqualTo(1);
  }

  @Test
  public void seekAfterPlaybackError() throws Exception {
    final Timeline timeline = new FakeTimeline(/* windowCount= */ 2);
    final long[] positionHolder = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    final int[] mediaItemIndexHolder = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    final FakeMediaSource firstMediaSource = new FakeMediaSource(timeline);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .playUntilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 500)
            .throwPlaybackException(
                ExoPlaybackException.createForSource(
                    new IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            .waitForPlaybackState(Player.STATE_IDLE)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Position while in error state
                    positionHolder[0] = player.getCurrentPosition();
                    mediaItemIndexHolder[0] = player.getCurrentMediaItemIndex();
                  }
                })
            .seek(/* mediaItemIndex= */ 0, /* positionMs= */ C.TIME_UNSET)
            .waitForPendingPlayerCommands()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Position while in error state
                    positionHolder[1] = player.getCurrentPosition();
                    mediaItemIndexHolder[1] = player.getCurrentMediaItemIndex();
                  }
                })
            .prepare()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Position after prepare.
                    positionHolder[2] = player.getCurrentPosition();
                    mediaItemIndexHolder[2] = player.getCurrentMediaItemIndex();
                  }
                })
            .play()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(firstMediaSource)
                    .setActionSchedule(actionSchedule))
            .build();

    assertThrows(
        ExoPlaybackException.class,
        () ->
            testRunner
                .start()
                .blockUntilActionScheduleFinished(TIMEOUT_MS)
                .blockUntilEnded(TIMEOUT_MS));
    assertThat(positionHolder[0]).isAtLeast(500L);
    assertThat(positionHolder[1]).isEqualTo(0L);
    assertThat(positionHolder[2]).isEqualTo(0L);
    assertThat(mediaItemIndexHolder[0]).isEqualTo(1);
    assertThat(mediaItemIndexHolder[1]).isEqualTo(0);
    assertThat(mediaItemIndexHolder[2]).isEqualTo(0);
  }

  @Test
  public void playbackErrorAndReprepareWithPositionResetKeepsWindowSequenceNumber()
      throws Exception {
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .throwPlaybackException(
                ExoPlaybackException.createForSource(
                    new IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            .waitForPlaybackState(Player.STATE_IDLE)
            .seek(0, C.TIME_UNSET)
            .prepare()
            .waitForPlaybackState(Player.STATE_READY)
            .play()
            .build();
    HashSet<Long> reportedWindowSequenceNumbers = new HashSet<>();
    AnalyticsListener listener =
        new AnalyticsListener() {
          @Override
          public void onPlaybackStateChanged(EventTime eventTime, @Player.State int state) {
            if (eventTime.mediaPeriodId != null) {
              reportedWindowSequenceNumbers.add(eventTime.mediaPeriodId.windowSequenceNumber);
            }
          }

          @Override
          public void onPlayWhenReadyChanged(
              EventTime eventTime,
              boolean playWhenReady,
              @Player.PlayWhenReadyChangeReason int reason) {
            if (eventTime.mediaPeriodId != null) {
              reportedWindowSequenceNumbers.add(eventTime.mediaPeriodId.windowSequenceNumber);
            }
          }
        };
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setActionSchedule(actionSchedule)
                    .setAnalyticsListener(listener))
            .build();
    try {
      testRunner.start().blockUntilActionScheduleFinished(TIMEOUT_MS).blockUntilEnded(TIMEOUT_MS);
      fail();
    } catch (ExoPlaybackException e) {
      // Expected exception.
    }
    assertThat(reportedWindowSequenceNumbers).hasSize(1);
  }

  @Test
  public void playbackErrorTwiceStillKeepsTimeline() throws Exception {
    final Timeline timeline = new FakeTimeline();
    final FakeMediaSource mediaSource2 = new FakeMediaSource(timeline);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .throwPlaybackException(
                ExoPlaybackException.createForSource(
                    new IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            .waitForPlaybackState(Player.STATE_IDLE)
            .setMediaSources(/* resetPosition= */ false, mediaSource2)
            .prepare()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .throwPlaybackException(
                ExoPlaybackException.createForSource(
                    new IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            .waitForTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .waitForPlaybackState(Player.STATE_IDLE)
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(timeline)
                    .setActionSchedule(actionSchedule))
            .build();
    try {
      testRunner.start().blockUntilActionScheduleFinished(TIMEOUT_MS).blockUntilEnded(TIMEOUT_MS);
      fail();
    } catch (ExoPlaybackException e) {
      // Expected exception.
    }
    testRunner.assertTimelinesSame(
        placeholderTimeline,
        timeline,
        createPlaceholderWrapperTimeline(timeline),
        placeholderTimeline,
        timeline);
    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void sendMessagesDuringPreparation() throws Exception {
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target, /* positionMs= */ 50)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesAfterPreparation() throws Exception {
    Timeline timeline = new FakeTimeline();
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForTimelineChanged(
                timeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .sendMessage(target, /* positionMs= */ 50)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void multipleSendMessages() throws Exception {
    PositionGrabbingMessageTarget target50 = new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget target80 = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target80, /* positionMs= */ 80)
            .sendMessage(target50, /* positionMs= */ 50)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target50.positionMs).isAtLeast(50L);
    assertThat(target80.positionMs).isAtLeast(80L);
    assertThat(target80.positionMs).isAtLeast(target50.positionMs);
  }

  @Test
  public void sendMessagesFromStartPositionOnlyOnce() throws Exception {
    AtomicInteger counter = new AtomicInteger();
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();

    player
        .createMessage((messageType, payload) -> counter.getAndIncrement())
        .setPosition(2000)
        .setDeleteAfterDelivery(false)
        .send();
    player.seekTo(2000);
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(counter.get()).isEqualTo(1);
  }

  @Test
  public void multipleSendMessagesAtSameTime() throws Exception {
    PositionGrabbingMessageTarget target1 = new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget target2 = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target1, /* positionMs= */ 50)
            .sendMessage(target2, /* positionMs= */ 50)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target1.positionMs).isAtLeast(50L);
    assertThat(target2.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesMultiPeriodResolution() throws Exception {
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setPeriodCount(10).build());
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target, /* positionMs= */ 50)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesAtStartAndEndOfPeriod() throws Exception {
    Timeline timeline = new FakeTimeline(/* windowCount= */ 2);
    PositionGrabbingMessageTarget targetStartFirstPeriod = new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget targetEndMiddlePeriodResolved =
        new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget targetEndMiddlePeriodUnresolved =
        new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget targetStartMiddlePeriod = new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget targetEndLastPeriodResolved = new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget targetEndLastPeriodUnresolved =
        new PositionGrabbingMessageTarget();
    long duration1Ms = timeline.getWindow(0, new Window()).getDurationMs();
    long duration2Ms = timeline.getWindow(1, new Window()).getDurationMs();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .sendMessage(targetStartFirstPeriod, /* mediaItemIndex= */ 0, /* positionMs= */ 0)
            .sendMessage(
                targetEndMiddlePeriodResolved,
                /* mediaItemIndex= */ 0,
                /* positionMs= */ duration1Ms - 1)
            .sendMessage(
                targetEndMiddlePeriodUnresolved,
                /* mediaItemIndex= */ 0,
                /* positionMs= */ C.TIME_END_OF_SOURCE)
            .sendMessage(targetStartMiddlePeriod, /* mediaItemIndex= */ 1, /* positionMs= */ 0)
            .sendMessage(
                targetEndLastPeriodResolved,
                /* mediaItemIndex= */ 1,
                /* positionMs= */ duration2Ms - 1)
            .sendMessage(
                targetEndLastPeriodUnresolved,
                /* mediaItemIndex= */ 1,
                /* positionMs= */ C.TIME_END_OF_SOURCE)
            .waitForMessage(targetEndLastPeriodUnresolved)
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(targetStartFirstPeriod.mediaItemIndex).isEqualTo(0);
    assertThat(targetStartFirstPeriod.positionMs).isAtLeast(0L);
    assertThat(targetEndMiddlePeriodResolved.mediaItemIndex).isEqualTo(0);
    assertThat(targetEndMiddlePeriodResolved.positionMs).isAtLeast(duration1Ms - 1);
    assertThat(targetEndMiddlePeriodUnresolved.mediaItemIndex).isEqualTo(0);
    assertThat(targetEndMiddlePeriodUnresolved.positionMs).isAtLeast(duration1Ms - 1);
    assertThat(targetEndMiddlePeriodResolved.positionMs)
        .isEqualTo(targetEndMiddlePeriodUnresolved.positionMs);
    assertThat(targetStartMiddlePeriod.mediaItemIndex).isEqualTo(1);
    assertThat(targetStartMiddlePeriod.positionMs).isAtLeast(0L);
    assertThat(targetEndLastPeriodResolved.mediaItemIndex).isEqualTo(1);
    assertThat(targetEndLastPeriodResolved.positionMs).isAtLeast(duration2Ms - 1);
    assertThat(targetEndLastPeriodUnresolved.mediaItemIndex).isEqualTo(1);
    assertThat(targetEndLastPeriodUnresolved.positionMs).isAtLeast(duration2Ms - 1);
    assertThat(targetEndLastPeriodResolved.positionMs)
        .isEqualTo(targetEndLastPeriodUnresolved.positionMs);
  }

  @Test
  public void sendMessagesSeekOnDeliveryTimeDuringPreparation() throws Exception {
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target, /* positionMs= */ 50)
            .seek(/* positionMs= */ 50)
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesSeekOnDeliveryTimeAfterPreparation() throws Exception {
    Timeline timeline = new FakeTimeline();
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target, /* positionMs= */ 50)
            .waitForTimelineChanged(
                timeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .seek(/* positionMs= */ 50)
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesSeekAfterDeliveryTimeDuringPreparation() throws Exception {
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target, /* positionMs= */ 50)
            .seek(/* positionMs= */ 51)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void sendMessagesSeekAfterDeliveryTimeAfterPreparation() throws Exception {
    Timeline timeline = new FakeTimeline();
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .sendMessage(target, /* positionMs= */ 50)
            .waitForTimelineChanged(
                timeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .seek(/* positionMs= */ 51)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void sendMessagesRepeatDoesNotRepost() throws Exception {
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target, /* positionMs= */ 50)
            .setRepeatMode(Player.REPEAT_MODE_ALL)
            .play()
            .waitForPositionDiscontinuity()
            .setRepeatMode(Player.REPEAT_MODE_OFF)
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.messageCount).isEqualTo(1);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesRepeatWithoutDeletingDoesRepost() throws Exception {
    AtomicInteger messageCount = new AtomicInteger();
    AtomicLong lastPositionMs = new AtomicLong();
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    PlayerMessage.Target target =
        new PlayerMessage.Target() {
          @Override
          public void handleMessage(@Renderer.MessageType int messageType, @Nullable Object message)
              throws ExoPlaybackException {
            messageCount.incrementAndGet();
            lastPositionMs.set(player.getCurrentPosition());
          }
        };
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.setRepeatMode(Player.REPEAT_MODE_ALL);

    player
        .createMessage(target)
        .setDeleteAfterDelivery(false)
        .setPosition(50)
        .setLooper(Looper.getMainLooper())
        .send();
    play(player).untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(messageCount.get()).isEqualTo(2);
    assertThat(lastPositionMs.get()).isAtLeast(50L);
  }

  @Test
  public void sendMessagesMoveCurrentMediaItemIndex() throws Exception {
    Timeline timeline = new FakeTimeline(new TimelineWindowDefinition.Builder().build());
    final Timeline secondTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setUid(1).build(),
            new TimelineWindowDefinition.Builder().setUid(0).build());
    final FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT);
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForTimelineChanged(
                timeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .sendMessage(target, /* positionMs= */ 50)
            .executeRunnable(() -> mediaSource.setNewSourceInfo(secondTimeline))
            .waitForTimelineChanged(
                secondTimeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isAtLeast(50L);
    assertThat(target.mediaItemIndex).isEqualTo(1);
  }

  @Test
  public void sendMessagesMultiWindowDuringPreparation() throws Exception {
    Timeline timeline = new FakeTimeline(/* windowCount= */ 3);
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .sendMessage(target, /* mediaItemIndex= */ 2, /* positionMs= */ 50)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.mediaItemIndex).isEqualTo(2);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesMultiWindowAfterPreparation() throws Exception {
    Timeline timeline = new FakeTimeline(/* windowCount= */ 3);
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForTimelineChanged(
                timeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .sendMessage(target, /* mediaItemIndex= */ 2, /* positionMs= */ 50)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.mediaItemIndex).isEqualTo(2);
    assertThat(target.positionMs).isAtLeast(50L);
  }

  @Test
  public void sendMessagesMoveMediaItemIndex() throws Exception {
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setUid(0).build(),
            new TimelineWindowDefinition.Builder().setUid(1).build());
    final Timeline secondTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setUid(1).build(),
            new TimelineWindowDefinition.Builder().setUid(0).build());
    final FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT);
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForTimelineChanged(
                timeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .sendMessage(target, /* mediaItemIndex= */ 1, /* positionMs= */ 50)
            .executeRunnable(() -> mediaSource.setNewSourceInfo(secondTimeline))
            .waitForTimelineChanged(
                secondTimeline, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .seek(/* mediaItemIndex= */ 0, /* positionMs= */ 0)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target.positionMs).isAtLeast(50L);
    assertThat(target.mediaItemIndex).isEqualTo(0);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void sendMessagesNonLinearPeriodOrder() throws Exception {
    Timeline fakeTimeline = new FakeTimeline();
    MediaSource[] fakeMediaSources = {
      new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
      new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
      new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT)
    };
    ConcatenatingMediaSource mediaSource =
        new ConcatenatingMediaSource(false, new FakeShuffleOrder(3), fakeMediaSources);
    PositionGrabbingMessageTarget target1 = new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget target2 = new PositionGrabbingMessageTarget();
    PositionGrabbingMessageTarget target3 = new PositionGrabbingMessageTarget();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .sendMessage(target1, /* mediaItemIndex= */ 0, /* positionMs= */ 50)
            .sendMessage(target2, /* mediaItemIndex= */ 1, /* positionMs= */ 50)
            .sendMessage(target3, /* mediaItemIndex= */ 2, /* positionMs= */ 50)
            .setShuffleModeEnabled(true)
            .seek(/* mediaItemIndex= */ 2, /* positionMs= */ 0)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(target1.mediaItemIndex).isEqualTo(0);
    assertThat(target2.mediaItemIndex).isEqualTo(1);
    assertThat(target3.mediaItemIndex).isEqualTo(2);
  }

  @Test
  public void cancelMessageBeforeDelivery() throws Exception {
    PositionGrabbingMessageTarget target = new PositionGrabbingMessageTarget();
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();

    PlayerMessage message = player.createMessage(target).setPosition(/* positionMs= */ 50).send();
    // Ensure the message arrived in the internal player.
    advance(player).untilPendingCommandsAreFullyHandled();
    message.cancel();
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(message.isCanceled()).isTrue();
    assertThat(target.messageCount).isEqualTo(0);
  }

  @Test
  public void cancelRepeatedMessageAfterDelivery() throws Exception {
    CountingMessageTarget target = new CountingMessageTarget();
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();

    PlayerMessage message =
        player
            .createMessage(target)
            .setPosition(/* positionMs= */ 50)
            .setDeleteAfterDelivery(/* deleteAfterDelivery= */ false)
            .send();
    // Play until the message has been delivered.
    play(player).untilPositionAtLeast(/* positionMs= */ 51);
    // Seek back, cancel the message, and play past the same position again.
    player.seekTo(/* positionMs= */ 0);
    message.cancel();
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(message.isCanceled()).isTrue();
    assertThat(target.messageCount).isEqualTo(1);
  }

  @Test
  public void sendMessages_withMediaRemoval_triggersCorrectMessagesAndDoesNotThrow()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    player
        .createMessage((messageType, payload) -> {})
        .setPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 0)
        .setDeleteAfterDelivery(false)
        .send();
    PlayerMessage.Target secondMediaItemTarget = mock(PlayerMessage.Target.class);
    player
        .createMessage(secondMediaItemTarget)
        .setPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 0)
        .setDeleteAfterDelivery(false)
        .send();

    // Play through media once to trigger all messages. This ensures any internally saved message
    // indices are non-zero.
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    verify(secondMediaItemTarget).handleMessage(anyInt(), any());

    // Remove first item and play second item again to check if message is triggered again.
    // After removal, any internally saved message indices are invalid and will throw
    // IndexOutOfBoundsException if used without updating.
    // See https://github.com/google/ExoPlayer/issues/7278.
    player.removeMediaItem(/* index= */ 0);
    player.seekTo(/* positionMs= */ 0);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getPlayerError()).isNull();
    verify(secondMediaItemTarget, times(2)).handleMessage(anyInt(), any());

    player.release();
  }

  @Test
  public void setAndSwitchSurface() throws Exception {
    List<Integer> rendererMessages = new ArrayList<>();
    Renderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public void handleMessage(@MessageType int messageType, @Nullable Object message)
              throws ExoPlaybackException {
            super.handleMessage(messageType, message);
            rendererMessages.add(messageType);
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer))
            .build();
    Surface surface1 = new Surface(new SurfaceTexture(/* texName= */ 0));
    Surface surface2 = new Surface(new SurfaceTexture(/* texName= */ 0));
    player.setMediaSource(new FakeMediaSource());
    player.prepare();

    player.setVideoSurface(surface1);
    player.setVideoSurface(surface2);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();
    surface1.release();
    surface2.release();

    assertThat(Collections.frequency(rendererMessages, Renderer.MSG_SET_VIDEO_OUTPUT)).isEqualTo(2);
  }

  @Test
  public void switchSurfaceOnEndedState() throws Exception {
    Surface surface1 = new Surface(new SurfaceTexture(/* texName= */ 0));
    Surface surface2 = new Surface(new SurfaceTexture(/* texName= */ 1));
    try {
      ActionSchedule.Builder scheduleBuilder =
          new ActionSchedule.Builder(TAG).waitForPlaybackState(Player.STATE_ENDED);
      ActionSchedule waitForEndedAndSwitchSchedule =
          addSurfaceSwitch(scheduleBuilder, surface1, surface2).build();
      parameterizeExoPlayerTestRunnerBuilder(
              new ExoPlayerTestRunner.Builder(context)
                  .setTimeline(Timeline.EMPTY)
                  .setActionSchedule(waitForEndedAndSwitchSchedule))
          .build()
          .start()
          .blockUntilActionScheduleFinished(TIMEOUT_MS)
          .blockUntilEnded(TIMEOUT_MS);
    } finally {
      surface1.release();
      surface2.release();
    }
  }

  @Test
  public void timelineUpdateDropsPrebufferedPeriods() throws Exception {
    Timeline timeline1 =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setUid(1).build(),
            new TimelineWindowDefinition.Builder().setUid(2).build());
    Timeline timeline2 =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setUid(1).build(),
            new TimelineWindowDefinition.Builder().setUid(3).build());
    FakeMediaSource mediaSource = new FakeMediaSource(timeline1, ExoPlayerTestRunner.VIDEO_FORMAT);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Integer> reportedTimelineChangeReasons = new ArrayList<>();
    ArrayList<Integer> playedMediaItemIndices = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelineChangeReasons.add(reason);
          }

          @Override
          public void onMediaItemTransition(
              @Nullable MediaItem mediaItem, @Player.MediaItemTransitionReason int reason) {
            playedMediaItemIndices.add(player.getCurrentMediaItemIndex());
          }
        });
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    // Ensure next period is pre-buffered by playing until almost to the end of the first period.
    play(player)
        .untilPositionAtLeast(
            Util.usToMs(TimelineWindowDefinition.DEFAULT_WINDOW_DURATION_US) - 50);
    player.pause();

    mediaSource.setNewSourceInfo(timeline2);
    advance(player).untilTimelineChanges();
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(reportedTimelineChangeReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        .inOrder();
    assertThat(playedMediaItemIndices).containsExactly(0, 1).inOrder();
    // Assert that the second period was re-created from the new timeline.
    assertThat(mediaSource.getCreatedMediaPeriods()).hasSize(3);
    assertThat(mediaSource.getCreatedMediaPeriods().get(0).periodUid)
        .isEqualTo(timeline1.getUidOfPeriod(/* periodIndex= */ 0));
    assertThat(mediaSource.getCreatedMediaPeriods().get(1).periodUid)
        .isEqualTo(timeline1.getUidOfPeriod(/* periodIndex= */ 1));
    assertThat(mediaSource.getCreatedMediaPeriods().get(2).periodUid)
        .isEqualTo(timeline2.getUidOfPeriod(/* periodIndex= */ 1));
    assertThat(mediaSource.getCreatedMediaPeriods().get(1).windowSequenceNumber)
        .isGreaterThan(mediaSource.getCreatedMediaPeriods().get(0).windowSequenceNumber);
    assertThat(mediaSource.getCreatedMediaPeriods().get(2).windowSequenceNumber)
        .isGreaterThan(mediaSource.getCreatedMediaPeriods().get(1).windowSequenceNumber);
  }

  @Test
  public void timelineUpdateWithNewMidrollAdCuePoint_dropsPrebufferedPeriod() throws Exception {
    Timeline timeline1 = new FakeTimeline(TimelineWindowDefinition.createPlaceholder(/* tag= */ 0));
    AdPlaybackState adPlaybackStateWithMidroll =
        FakeTimeline.createAdPlaybackState(
            /* adsPerAdGroup= */ 1,
            /* adGroupTimesUs...= */ TimelineWindowDefinition
                    .DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                + 5 * C.MICROS_PER_SECOND);
    Timeline timeline2 =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(adPlaybackStateWithMidroll))
                .build());
    FakeMediaSource mediaSource = new FakeMediaSource(timeline1, ExoPlayerTestRunner.VIDEO_FORMAT);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(() -> mediaSource.setNewSourceInfo(timeline2))
            .waitForTimelineChanged(
                timeline2, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .play()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(mediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilEnded(TIMEOUT_MS);

    testRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    testRunner.assertPlayedPeriodIndices(0);
    testRunner.assertPositionDiscontinuityReasonsEqual(
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION, Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    assertThat(mediaSource.getCreatedMediaPeriods()).hasSize(4);
    assertThat(mediaSource.getCreatedMediaPeriods().get(0).nextAdGroupIndex)
        .isEqualTo(C.INDEX_UNSET);
    assertThat(mediaSource.getCreatedMediaPeriods().get(1).nextAdGroupIndex).isEqualTo(0);
    assertThat(mediaSource.getCreatedMediaPeriods().get(2).adGroupIndex).isEqualTo(0);
    assertThat(mediaSource.getCreatedMediaPeriods().get(3).adGroupIndex).isEqualTo(C.INDEX_UNSET);
  }

  @Test
  public void timelineUpdateWithPostroll_transitionToMultiPeriod_doesNotGetStuck()
      throws Exception {
    Object windowId = new Object();
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(
                /* adsId= */ new Object(), /* adGroupTimesUs...= */ C.TIME_END_OF_SOURCE)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://google.com/ad"))
            .withAdDurationsUs(
                /* adGroupIndex= */ 0, /* adDurationsUs...= */ 5 * C.MICROS_PER_SECOND)
            .withAdResumePositionUs(/* adResumePositionUs= */ 0);

    Timeline contentTimeline1 =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setPeriodCount(1)
                .setUid(windowId)
                .setSeekable(true)
                .setDurationUs(C.TIME_UNSET)
                .setPlaceholder(true)
                .build());
    Timeline timeline1 = new AdTimeline(contentTimeline1, adPlaybackState);

    Timeline contentTimeline2 =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setPeriodCount(2)
                .setUid(windowId)
                .setSeekable(true)
                .setDurationUs(10 * C.MICROS_PER_SECOND)
                .build());
    Timeline timeline2 = new AdTimeline(contentTimeline2, adPlaybackState);

    FakeMediaSource mediaSource = new FakeMediaSource(timeline1, ExoPlayerTestRunner.VIDEO_FORMAT);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(() -> mediaSource.setNewSourceInfo(timeline2))
            .waitForTimelineChanged(
                timeline2, /* expectedReason= */ Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .play()
            .build();

    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(mediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start();

    testRunner.blockUntilEnded(TIMEOUT_MS);
    testRunner.assertPlayedPeriodIndices(0, 1);
  }

  @Test
  public void seekPastBufferingMidroll_playsAdAndThenContentFromSeekPosition() throws Exception {
    long adGroupWindowTimeMs = 1_000;
    long seekPositionMs = 95_000;
    long contentDurationMs = 100_000;
    AdPlaybackState adPlaybackState =
        FakeTimeline.createAdPlaybackState(
            /* adsPerAdGroup= */ 1,
            /* adGroupTimesUs...= */ TimelineWindowDefinition
                    .DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                + Util.msToUs(adGroupWindowTimeMs));
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDurationUs(Util.msToUs(contentDurationMs))
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState))
                .build());
    AtomicBoolean hasCreatedAdMediaPeriod = new AtomicBoolean();
    FakeMediaSource mediaSource =
        new FakeMediaSource(timeline) {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            if (id.adGroupIndex == 0) {
              hasCreatedAdMediaPeriod.set(true);
            }
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(mediaSource);
    // Throw on the playback thread if the player position reaches a value that is just less than
    // seek position. This ensures that playback stops and the assertion on the player position
    // below fails, even if a long time passes between detecting the discontinuity and asserting.
    player
        .createMessage((messageType, payload) -> {
          throw new IllegalStateException();
        })
        .setPosition(seekPositionMs - 1)
        .send();
    player.pause();
    player.prepare();

    // Block until the midroll has started buffering, then seek after the midroll before playing.
    runMainLooperUntil(hasCreatedAdMediaPeriod::get);
    player.seekTo(seekPositionMs);
    player.play();

    // When the ad finishes, the player position should be at or after the requested seek position.
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    assertThat(player.getCurrentPosition()).isAtLeast(seekPositionMs);

    player.release();
  }

  @Test
  public void repeatedSeeksToUnpreparedPeriodInSameWindowKeepsWindowSequenceNumber()
      throws Exception {
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setPeriodCount(2).build());
    FakeMediaSource mediaSource = new FakeMediaSource(timeline);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .seek(/* mediaItemIndex= */ 0, /* positionMs= */ 9999)
            // Wait after each seek until the internal player has updated its state.
            .waitForPendingPlayerCommands()
            .seek(/* mediaItemIndex= */ 0, /* positionMs= */ 1)
            .waitForPendingPlayerCommands()
            .seek(/* mediaItemIndex= */ 0, /* positionMs= */ 9999)
            .waitForPendingPlayerCommands()
            .play()
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(mediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilEnded(TIMEOUT_MS);

    testRunner.assertPlayedPeriodIndices(0, 1, 0, 1);
    assertThat(mediaSource.getCreatedMediaPeriods())
        .containsAtLeast(
            new MediaPeriodId(
                timeline.getUidOfPeriod(/* periodIndex= */ 0), /* windowSequenceNumber= */ 0),
            new MediaPeriodId(
                timeline.getUidOfPeriod(/* periodIndex= */ 1), /* windowSequenceNumber= */ 0));
    assertThat(mediaSource.getCreatedMediaPeriods())
        .doesNotContain(
            new MediaPeriodId(
                timeline.getUidOfPeriod(/* periodIndex= */ 1), /* windowSequenceNumber= */ 1));
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void invalidSeekFallsBackToSubsequentPeriodOfTheRemovedPeriod() throws Exception {
    Timeline timeline = new FakeTimeline();
    CountDownLatch sourceReleasedCountDownLatch = new CountDownLatch(/* count= */ 1);
    MediaSource mediaSourceToRemove =
        new FakeMediaSource(timeline) {
          @Override
          protected void releaseSourceInternal() {
            super.releaseSourceInternal();
            sourceReleasedCountDownLatch.countDown();
          }
        };
    ConcatenatingMediaSource mediaSource =
        new ConcatenatingMediaSource(mediaSourceToRemove, new FakeMediaSource(timeline));
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    mediaSource.removeMediaSource(/* index= */ 0);
    // Wait until the source to be removed is released on the playback thread. So the timeline in
    // EPII has one window only, but the update here in EPI is not updated yer. So when seeking
    // below, we will seek in the timeline which still has two windows in EPI, but when the seek
    // arrives in EPII the actual timeline has one window only. Hence it tries to find the
    // subsequent period of the removed period and finds it.
    player.getClock().onThreadBlocked();
    sourceReleasedCountDownLatch.await();
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 1000L);
    advance(player).untilPendingCommandsAreFullyHandled();
    int windowCount = player.getCurrentTimeline().getWindowCount();
    long position = player.getCurrentPosition();
    player.release();

    // Expect the first window to be the current.
    assertThat(windowCount).isEqualTo(1);
    // Expect the position to be in the default position.
    assertThat(position).isEqualTo(0L);
  }

  @Test
  public void onPlayerErrorChanged_isNotifiedForNullError() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSource(
        new FakeMediaSource(/* timeline= */ null) {
          @Override
          public void maybeThrowSourceInfoRefreshError() throws IOException {
            throw new IOException();
          }
        });
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);

    player.prepare();
    player.play();
    ExoPlaybackException error = advance(player).untilPlayerError();
    // The media source fails preparation, so we expect both methods to be called.
    verify(mockListener).onPlayerErrorChanged(error);
    verify(mockListener).onPlayerError(error);

    reset(mockListener);

    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    // Now the player, which had a playback error, was re-prepared causing the error to be cleared.
    // We expect the change to null to be notified, but not onPlayerError.
    verify(mockListener).onPlayerErrorChanged(ArgumentMatchers.isNull());
    verify(mockListener, never()).onPlayerError(any());

    player.release();
  }

  @Test
  public void recursivePlayerChangesReportConsistentValuesForAllListeners() throws Exception {
    // We add two listeners to the player. The first stops the player as soon as it's ready and both
    // record the state change events they receive.
    final AtomicReference<Player> playerReference = new AtomicReference<>();
    final List<Integer> playerListener1States = new ArrayList<>();
    final List<Integer> playerListener2States = new ArrayList<>();
    final Player.Listener playerListener1 =
        new Player.Listener() {
          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            playerListener1States.add(playbackState);
            if (playbackState == Player.STATE_READY) {
              playerReference.get().stop();
            }
          }
        };
    final Player.Listener playerListener2 =
        new Player.Listener() {
          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            playerListener2States.add(playbackState);
          }
        };
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    playerReference.set(player);
                    player.addListener(playerListener1);
                    player.addListener(playerListener2);
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(playerListener1States)
        .containsExactly(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_IDLE)
        .inOrder();
    assertThat(playerListener2States)
        .containsExactly(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_IDLE)
        .inOrder();
  }

  @Test
  public void recursivePlayerChangesAreReportedInCorrectOrder() throws Exception {
    // The listener stops the player as soon as it's ready (which should report a timeline and state
    // change) and sets playWhenReady to false when the timeline callback is received.
    final AtomicReference<Player> playerReference = new AtomicReference<>();
    final List<Boolean> playerListenerPlayWhenReady = new ArrayList<>();
    final List<Integer> playerListenerStates = new ArrayList<>();
    List<Integer> sequence = new ArrayList<>();
    final Player.Listener playerListener =
        new Player.Listener() {

          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            playerListenerStates.add(playbackState);
            if (playbackState == Player.STATE_READY) {
              playerReference.get().stop();
              playerReference.get().clearMediaItems();
              sequence.add(0);
            }
          }

          @Override
          public void onTimelineChanged(Timeline timeline, int reason) {
            if (timeline.isEmpty()) {
              playerReference.get().pause();
              sequence.add(1);
            }
          }

          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @Player.PlayWhenReadyChangeReason int reason) {
            playerListenerPlayWhenReady.add(playWhenReady);
            sequence.add(2);
          }
        };
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    playerReference.set(player);
                    player.addListener(playerListener);
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(playerListenerStates)
        .containsExactly(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_IDLE)
        .inOrder();
    assertThat(playerListenerPlayWhenReady).containsExactly(false).inOrder();
    assertThat(sequence).containsExactly(0, 1, 2).inOrder();
  }

  @Test
  public void recursiveTimelineChangeInStopAreReportedInCorrectOrder() throws Exception {
    Timeline firstTimeline = new FakeTimeline(/* windowCount= */ 2);
    Timeline secondTimeline = new FakeTimeline(/* windowCount= */ 3);
    final AtomicReference<ExoPlayer> playerReference = new AtomicReference<>();
    FakeMediaSource secondMediaSource = new FakeMediaSource(secondTimeline);
    final Player.Listener playerListener =
        new Player.Listener() {
          @Override
          public void onPlaybackStateChanged(int playbackState) {
            if (playbackState == Player.STATE_IDLE) {
              playerReference.get().setMediaSource(secondMediaSource);
            }
          }
        };
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    playerReference.set(player);
                    player.addListener(playerListener);
                  }
                })
            // Ensure there are no further pending callbacks.
            .delay(1)
            .stop()
            .waitForPlaybackState(Player.STATE_IDLE)
            .prepare()
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setActionSchedule(actionSchedule)
                    .setTimeline(firstTimeline))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    exoPlayerTestRunner.assertTimelinesSame(
        new FakeMediaSource.InitialTimeline(firstTimeline),
        firstTimeline,
        new FakeMediaSource.InitialTimeline(secondTimeline),
        secondTimeline);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void clippedLoopedPeriodsArePlayedFully() throws Exception {
    long startPositionUs = 300_000;
    long expectedDurationUs = 700_000;
    MediaSource mediaSource =
        new ClippingMediaSource.Builder(new FakeMediaSource())
            .setStartPositionUs(startPositionUs)
            .setEndPositionUs(startPositionUs + expectedDurationUs)
            .build();
    Clock clock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicLong positionAtDiscontinuityMs = new AtomicLong(C.TIME_UNSET);
    AtomicLong clockAtStartMs = new AtomicLong(C.TIME_UNSET);
    AtomicLong clockAtDiscontinuityMs = new AtomicLong(C.TIME_UNSET);
    Player.Listener playerListener =
        new Player.Listener() {
          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            if (playbackState == Player.STATE_READY && clockAtStartMs.get() == C.TIME_UNSET) {
              clockAtStartMs.set(clock.elapsedRealtime());
            }
          }

          @Override
          public void onPositionDiscontinuity(
              PositionInfo oldPosition, PositionInfo newPosition, @DiscontinuityReason int reason) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
              positionAtDiscontinuityMs.set(newPosition.positionMs);
              clockAtDiscontinuityMs.set(clock.elapsedRealtime());
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setClock(clock)).build();
    player.addListener(playerListener);
    player.setMediaSource(mediaSource);
    player.prepare();

    player.setRepeatMode(Player.REPEAT_MODE_ALL);
    advance(player).untilState(Player.STATE_READY);
    play(player).untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(positionAtDiscontinuityMs.get()).isAtLeast(0L);
    assertThat(clockAtDiscontinuityMs.get() - clockAtStartMs.get())
        .isAtLeast(Util.usToMs(expectedDurationUs));
  }

  @Test
  public void updateTrackSelectorThenSeekToUnpreparedPeriod_returnsEmptyTrackGroups()
      throws Exception {
    // Use unset duration to prevent pre-loading of the second window.
    Timeline timelineUnsetDuration =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setDurationUs(C.TIME_UNSET).build());
    Timeline timelineSetDuration = new FakeTimeline();
    MediaSource videoSource =
        new FakeMediaSource(timelineUnsetDuration, ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource audioSource =
        new FakeMediaSource(timelineSetDuration, ExoPlayerTestRunner.AUDIO_FORMAT);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ 0)
            .waitForPendingPlayerCommands()
            .play()
            .build();
    List<Tracks> tracksList = new ArrayList<>();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(videoSource, audioSource)
                .setSupportedFormats(
                    ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
                .setActionSchedule(actionSchedule)
                .setPlayerListener(
                    new Player.Listener() {
                      @Override
                      public void onTracksChanged(Tracks tracks) {
                        tracksList.add(tracks);
                      }
                    }))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
    assertThat(tracksList).hasSize(3);
    // First track groups of the 1st period are reported.
    // Then the seek to an unprepared period will result in empty track groups being returned.
    // Then the track groups of the 2nd period are reported.
    assertThat(tracksList.get(0).getGroups().get(0).getTrackFormat(0))
        .isEqualTo(ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(tracksList.get(1)).isEqualTo(Tracks.EMPTY);
    assertThat(tracksList.get(2).getGroups().get(0).getTrackFormat(0))
        .isEqualTo(ExoPlayerTestRunner.AUDIO_FORMAT);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void removingLoopingLastPeriodFromPlaylistDoesNotThrow() throws Exception {
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setDynamic(true).setDurationUs(100_000).build());
    MediaSource mediaSource = new FakeMediaSource(timeline);
    ConcatenatingMediaSource concatenatingMediaSource = new ConcatenatingMediaSource(mediaSource);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_READY)
            // Play almost to end to ensure the current period is fully buffered.
            .playUntilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 90)
            // Enable repeat mode to trigger the creation of new media periods.
            .setRepeatMode(Player.REPEAT_MODE_ALL)
            // Remove the media source.
            .executeRunnable(concatenatingMediaSource::clear)
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(concatenatingMediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void seekToUnpreparedWindowWithNonZeroOffsetInConcatenationStartsAtCorrectPosition()
      throws Exception {
    FakeMediaSource mediaSource = new FakeMediaSource(/* timeline= */ null);
    MediaSource clippedMediaSource =
        new ClippingMediaSource.Builder(mediaSource)
            .setStartPositionUs(3 * C.MICROS_PER_SECOND)
            .build();
    MediaSource concatenatedMediaSource = new ConcatenatingMediaSource(clippedMediaSource);
    AtomicLong positionWhenReady = new AtomicLong();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            // Seek while unprepared and wait until the player handled all updates.
            .seek(/* positionMs= */ 10)
            .waitForPendingPlayerCommands()
            // Finish preparation.
            .executeRunnable(() -> mediaSource.setNewSourceInfo(new FakeTimeline()))
            .waitForTimelineChanged()
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    positionWhenReady.set(player.getContentPosition());
                  }
                })
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(concatenatedMediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(positionWhenReady.get()).isEqualTo(10);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void seekToUnpreparedWindowWithMultiplePeriodsInConcatenationStartsAtCorrectPeriod()
      throws Exception {
    long periodDurationMs = 5000;
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setPeriodCount(2)
                .setUid(new Object())
                .setDurationUs(2 * periodDurationMs * 1000)
                .build());
    FakeMediaSource mediaSource = new FakeMediaSource(/* timeline= */ null);
    MediaSource concatenatedMediaSource = new ConcatenatingMediaSource(mediaSource);
    AtomicInteger periodIndexWhenReady = new AtomicInteger();
    AtomicLong positionWhenReady = new AtomicLong();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            // Seek 10ms into the second period.
            .seek(/* positionMs= */ periodDurationMs + 10)
            .executeRunnable(() -> mediaSource.setNewSourceInfo(timeline))
            .waitForTimelineChanged()
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    periodIndexWhenReady.set(player.getCurrentPeriodIndex());
                    positionWhenReady.set(player.getContentPosition());
                  }
                })
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(concatenatedMediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(periodIndexWhenReady.get()).isEqualTo(1);
    assertThat(positionWhenReady.get()).isEqualTo(periodDurationMs + 10);
  }

  @Test
  public void periodTransitionReportsCorrectBufferedPosition() throws Exception {
    int periodCount = 3;
    long periodDurationUs = 5 * C.MICROS_PER_SECOND;
    long windowDurationUs = periodCount * periodDurationUs;
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setPeriodCount(periodCount)
                .setUid(new Object())
                .setDurationUs(windowDurationUs)
                .build());
    AtomicReference<Player> playerReference = new AtomicReference<>();
    AtomicLong bufferedPositionAtFirstDiscontinuityMs = new AtomicLong(C.TIME_UNSET);
    Player.Listener playerListener =
        new Player.Listener() {
          @Override
          public void onPositionDiscontinuity(
              PositionInfo oldPosition, PositionInfo newPosition, @DiscontinuityReason int reason) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
              if (bufferedPositionAtFirstDiscontinuityMs.get() == C.TIME_UNSET) {
                bufferedPositionAtFirstDiscontinuityMs.set(
                    playerReference.get().getBufferedPosition());
              }
            }
          }
        };
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    playerReference.set(player);
                    player.addListener(playerListener);
                  }
                })
            .pause()
            // Wait until all periods are fully buffered.
            .waitForIsLoading(/* targetIsLoading= */ true)
            .waitForIsLoading(/* targetIsLoading= */ false)
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setTimeline(timeline)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(bufferedPositionAtFirstDiscontinuityMs.get())
        .isEqualTo(Util.usToMs(windowDurationUs));
  }

  @Test
  public void setPlaybackSpeedConsecutivelyNotifiesListenerForEveryChangeOnceAndIsMasked()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    List<Float> maskedPlaybackSpeeds = new ArrayList<>();
    List<Float> reportedPlaybackSpeeds = new ArrayList<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlaybackParametersChanged(PlaybackParameters playbackParameters) {
            reportedPlaybackSpeeds.add(playbackParameters.speed);
          }
        });
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.setPlaybackSpeed(1.1f);
    maskedPlaybackSpeeds.add(player.getPlaybackParameters().speed);
    player.setPlaybackSpeed(1.2f);
    maskedPlaybackSpeeds.add(player.getPlaybackParameters().speed);
    player.setPlaybackSpeed(1.3f);
    maskedPlaybackSpeeds.add(player.getPlaybackParameters().speed);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(reportedPlaybackSpeeds).containsExactly(1.1f, 1.2f, 1.3f).inOrder();
    assertThat(maskedPlaybackSpeeds).isEqualTo(reportedPlaybackSpeeds);
  }

  @Test
  public void
      setUnsupportedPlaybackSpeedConsecutivelyNotifiesListenerForEveryChangeOnceAndResetsOnceHandled()
          throws Exception {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(new AudioClockRendererWithoutSpeedChangeSupport()))
            .build();
    List<PlaybackParameters> reportedPlaybackParameters = new ArrayList<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlaybackParametersChanged(PlaybackParameters playbackParameters) {
            reportedPlaybackParameters.add(playbackParameters);
          }
        });
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.setPlaybackSpeed(1.1f);
    player.setPlaybackSpeed(1.2f);
    player.setPlaybackSpeed(1.3f);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(reportedPlaybackParameters)
        .containsExactly(
            new PlaybackParameters(/* speed= */ 1.1f),
            new PlaybackParameters(/* speed= */ 1.2f),
            new PlaybackParameters(/* speed= */ 1.3f),
            PlaybackParameters.DEFAULT)
        .inOrder();
  }

  @Test
  public void
      setUnsupportedPlaybackSpeedDirectlyFollowedByDisablingTheRendererAndSupportedPlaybackSpeed_keepsCorrectFinalSpeedAndInformsListenersCorrectly()
          throws Exception {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(new AudioClockRendererWithoutSpeedChangeSupport()))
            .build();
    List<PlaybackParameters> reportedPlaybackParameters = new ArrayList<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlaybackParametersChanged(PlaybackParameters playbackParameters) {
            reportedPlaybackParameters.add(playbackParameters);
          }
        });
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.setPlaybackSpeed(2f);
    // We need to do something that reliably triggers a position sync with the renderer, but no
    // further playback progress as we want to test what happens if the parameter reset is still
    // pending when we disable the audio renderer below. Calling play and pause will achieve this.
    player.play();
    player.pause();
    // Disabling the audio renderer and setting a new speed should work, and should not be affected
    // by the still pending parameter reset from above.
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, /* disabled= */ true)
            .build());
    player.setPlaybackSpeed(5f);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(reportedPlaybackParameters)
        .containsExactly(
            new PlaybackParameters(/* speed= */ 2f), new PlaybackParameters(/* speed= */ 5f))
        .inOrder();
  }

  @Test
  public void simplePlaybackHasNoPlaybackSuppression() throws Exception {
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .play()
            .waitForPlaybackState(Player.STATE_READY)
            .pause()
            .play()
            .build();
    AtomicBoolean seenPlaybackSuppression = new AtomicBoolean();
    Player.Listener listener =
        new Player.Listener() {
          @Override
          public void onPlaybackSuppressionReasonChanged(
              @Player.PlaybackSuppressionReason int playbackSuppressionReason) {
            seenPlaybackSuppression.set(true);
          }
        };
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setActionSchedule(actionSchedule)
                .setPlayerListener(listener))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(seenPlaybackSuppression.get()).isFalse();
  }

  @Test
  public void audioFocus_transientLossDuckWhilePlaying_continuesPlaybackWithLowerVolume()
      throws Exception {
    AudioManager audioManager = context.getSystemService(AudioManager.class);
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
    Listener listener = mock(Player.Listener.class);
    AtomicReference<Float> lastAudioVolume = new AtomicReference<>(1.0f);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderers(
                new FakeRenderer(C.TRACK_TYPE_AUDIO) {
                  @Override
                  public void handleMessage(
                      @MessageType int messageType, @Nullable Object message) {
                    if (messageType == Renderer.MSG_SET_VOLUME) {
                      lastAudioVolume.set((Float) message);
                    }
                  }
                })
            .build();
    player.setVolume(0.9f);
    player.setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true);
    player.addListener(listener);
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    triggerAudioFocusChangeListener(player, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean playWhenReady = player.getPlayWhenReady();
    @Player.PlaybackSuppressionReason int suppressionReason = player.getPlaybackSuppressionReason();
    player.release();

    assertThat(playWhenReady).isTrue();
    assertThat(suppressionReason).isEqualTo(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    verify(listener, never()).onPlaybackSuppressionReasonChanged(anyInt());
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    verify(listener, never())
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS);
    assertThat(lastAudioVolume.get()).isLessThan(0.9f);
  }

  @Test
  public void audioFocus_transientLossDuckAndGainWhilePlaying_restoresOriginalVolume()
      throws Exception {
    AudioManager audioManager = context.getSystemService(AudioManager.class);
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
    Listener listener = mock(Player.Listener.class);
    AtomicReference<Float> lastAudioVolume = new AtomicReference<>(1.0f);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderers(
                new FakeRenderer(C.TRACK_TYPE_AUDIO) {
                  @Override
                  public void handleMessage(
                      @MessageType int messageType, @Nullable Object message) {
                    if (messageType == Renderer.MSG_SET_VOLUME) {
                      lastAudioVolume.set((Float) message);
                    }
                  }
                })
            .build();
    player.setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true);
    player.addListener(listener);
    player.setVolume(0.9f);
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    triggerAudioFocusChangeListener(player, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
    advance(player).untilPendingCommandsAreFullyHandled();
    triggerAudioFocusChangeListener(player, AudioManager.AUDIOFOCUS_GAIN);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    verify(listener, never()).onPlaybackSuppressionReasonChanged(anyInt());
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    verify(listener, never())
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS);
    assertThat(lastAudioVolume.get()).isEqualTo(0.9f);
  }

  @Test
  public void audioFocus_transientLossDuckWhilePaused_lowersVolume() throws Exception {
    AudioManager audioManager = context.getSystemService(AudioManager.class);
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
    Listener listener = mock(Player.Listener.class);
    AtomicReference<Float> lastAudioVolume = new AtomicReference<>(1.0f);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderers(
                new FakeRenderer(C.TRACK_TYPE_AUDIO) {
                  @Override
                  public void handleMessage(
                      @MessageType int messageType, @Nullable Object message) {
                    if (messageType == Renderer.MSG_SET_VOLUME) {
                      lastAudioVolume.set((Float) message);
                    }
                  }
                })
            .build();
    player.setVolume(0.9f);
    player.setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true);
    player.addListener(listener);
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.pause();
    triggerAudioFocusChangeListener(player, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean playWhenReady = player.getPlayWhenReady();
    @Player.PlaybackSuppressionReason int suppressionReason = player.getPlaybackSuppressionReason();
    player.release();

    assertThat(playWhenReady).isFalse();
    assertThat(suppressionReason).isEqualTo(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    verify(listener, never()).onPlaybackSuppressionReasonChanged(anyInt());
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    inOrder
        .verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    verify(listener, never())
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS);
    assertThat(lastAudioVolume.get()).isLessThan(0.9f);
  }

  @Test
  public void audioFocus_transientLossDuckAndGainWhilePaused_restoresOriginalVolume()
      throws Exception {
    AudioManager audioManager = context.getSystemService(AudioManager.class);
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
    Listener listener = mock(Player.Listener.class);
    AtomicReference<Float> lastAudioVolume = new AtomicReference<>(1.0f);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderers(
                new FakeRenderer(C.TRACK_TYPE_AUDIO) {
                  @Override
                  public void handleMessage(
                      @MessageType int messageType, @Nullable Object message) {
                    if (messageType == Renderer.MSG_SET_VOLUME) {
                      lastAudioVolume.set((Float) message);
                    }
                  }
                })
            .build();
    player.setVolume(0.9f);
    player.setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true);
    player.addListener(listener);
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.pause();
    triggerAudioFocusChangeListener(player, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
    advance(player).untilPendingCommandsAreFullyHandled();
    triggerAudioFocusChangeListener(player, AudioManager.AUDIOFOCUS_GAIN);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    verify(listener, never()).onPlaybackSuppressionReasonChanged(anyInt());
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    inOrder
        .verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    verify(listener, never())
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS);
    assertThat(lastAudioVolume.get()).isEqualTo(0.9f);
  }

  @Test
  public void audioFocus_lossWhileSleepingForOffload_disablesSleeping() throws Exception {
    AudioManager audioManager = context.getSystemService(AudioManager.class);
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
    FakeClock fakeClock =
        new FakeClock(/* initialTimeMs= */ 987_654_321L, /* isAutoAdvancing= */ true);
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(fakeClock).setRenderers(sleepRenderer))
            .build();
    player.setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true);
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);

    triggerAudioFocusChangeListener(player, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(player.isSleepingForOffload()).isFalse();

    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void delegatingMediaSourceApproach() throws Exception {
    Timeline fakeTimeline = new FakeTimeline(new TimelineWindowDefinition.Builder().build());
    final ConcatenatingMediaSource underlyingSource = new ConcatenatingMediaSource();
    WrappingMediaSource delegatingMediaSource =
        new WrappingMediaSource(underlyingSource) {
          @Override
          public void prepareSourceInternal() {
            underlyingSource.addMediaSource(
                new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT));
            underlyingSource.addMediaSource(
                new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT));
            super.prepareSourceInternal();
          }

          @Override
          public boolean isSingleWindow() {
            return false;
          }

          @Override
          public @Nullable Timeline getInitialTimeline() {
            return Timeline.EMPTY;
          }
        };
    int[] currentMediaItemIndices = new int[1];
    long[] currentPlaybackPositions = new long[1];
    long[] windowCounts = new long[1];
    int seekToMediaItemIndex = 1;
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ 5000)
            .waitForTimelineChanged(
                /* expectedTimeline= */ null, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                    currentPlaybackPositions[0] = player.getCurrentPosition();
                    windowCounts[0] = player.getCurrentTimeline().getWindowCount();
                  }
                })
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(delegatingMediaSource)
                    .setExpectedPlayerEndedCount(2)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    assertArrayEquals(new long[] {2}, windowCounts);
    assertArrayEquals(new int[] {seekToMediaItemIndex}, currentMediaItemIndices);
    assertArrayEquals(new long[] {5_000}, currentPlaybackPositions);
  }

  @SuppressWarnings("deprecation")
  @Test
  public void seekTo_mediaItemIndexIsReset_deprecated() throws Exception {
    FakeTimeline fakeTimeline = new FakeTimeline();
    FakeMediaSource mediaSource = new FakeMediaSource(fakeTimeline);
    final int[] mediaItemIndex = {C.INDEX_UNSET};
    final long[] positionMs = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    final long[] bufferedPositions = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET)
            .playUntilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 3000)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    positionMs[0] = player.getCurrentPosition();
                    bufferedPositions[0] = player.getBufferedPosition();
                    //noinspection deprecation
                    player.prepare(mediaSource);
                    player.seekTo(/* positionMs= */ 7000);
                    positionMs[1] = player.getCurrentPosition();
                    bufferedPositions[1] = player.getBufferedPosition();
                  }
                })
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    mediaItemIndex[0] = player.getCurrentMediaItemIndex();
                    positionMs[2] = player.getCurrentPosition();
                    bufferedPositions[2] = player.getBufferedPosition();
                  }
                })
            .stop()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource, mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isAtLeast(3000L);
    assertThat(positionMs[1]).isEqualTo(7000L);
    assertThat(positionMs[2]).isEqualTo(7000L);
    assertThat(bufferedPositions[0]).isAtLeast(3000L);
    assertThat(bufferedPositions[1]).isEqualTo(7000L);
    assertThat(bufferedPositions[2])
        .isEqualTo(fakeTimeline.getWindow(0, new Window()).getDurationMs());
  }

  @Test
  public void seekTo_mediaItemIndexIsReset() throws Exception {
    FakeTimeline fakeTimeline = new FakeTimeline();
    FakeMediaSource mediaSource = new FakeMediaSource(fakeTimeline);
    final int[] mediaItemIndex = {C.INDEX_UNSET};
    final long[] positionMs = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    final long[] bufferedPositions = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET)
            .playUntilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 3000)
            .pause()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    positionMs[0] = player.getCurrentPosition();
                    bufferedPositions[0] = player.getBufferedPosition();
                    player.setMediaSource(mediaSource, /* startPositionMs= */ 7000);
                    player.prepare();
                    positionMs[1] = player.getCurrentPosition();
                    bufferedPositions[1] = player.getBufferedPosition();
                  }
                })
            .waitForPlaybackState(Player.STATE_READY)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    mediaItemIndex[0] = player.getCurrentMediaItemIndex();
                    positionMs[2] = player.getCurrentPosition();
                    bufferedPositions[2] = player.getBufferedPosition();
                  }
                })
            .stop()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource, mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isAtLeast(3000);
    assertThat(positionMs[1]).isEqualTo(7000);
    assertThat(positionMs[2]).isEqualTo(7000);
    assertThat(bufferedPositions[0]).isAtLeast(3000);
    assertThat(bufferedPositions[1]).isEqualTo(7000);
    assertThat(bufferedPositions[2])
        .isEqualTo(fakeTimeline.getWindow(0, new Window()).getDurationMs());
  }

  @Test
  public void seekTo_singlePeriod_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(9000);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 9200));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isEqualTo(9000);
    assertThat(bufferedPositions[0]).isEqualTo(9200);
    assertThat(totalBufferedDuration[0]).isEqualTo(200);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(9200);
    assertThat(totalBufferedDuration[1]).isEqualTo(200);
  }

  @Test
  public void seekTo_singlePeriod_beyondBufferedData_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(9200);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 9200));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isEqualTo(9200);
    assertThat(bufferedPositions[0]).isEqualTo(9200);
    assertThat(totalBufferedDuration[0]).isEqualTo(0);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(9200);
    assertThat(totalBufferedDuration[1]).isEqualTo(0);
  }

  @Test
  public void seekTo_backwardsSinglePeriod_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(1000);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 9200));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isEqualTo(1000);
    assertThat(bufferedPositions[0]).isEqualTo(1000);
    assertThat(totalBufferedDuration[0]).isEqualTo(0);
  }

  @Test
  public void seekTo_backwardsMultiplePeriods_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(0, 1000);
          }
        },
        /* pauseMediaItemIndex= */ 1,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 9200));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isEqualTo(1000);
    assertThat(bufferedPositions[0]).isEqualTo(1000);
    assertThat(totalBufferedDuration[0]).isEqualTo(0);
  }

  @Test
  public void seekTo_toUnbufferedPeriod_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(2, 1000);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 0));

    assertThat(mediaItemIndex[0]).isEqualTo(2);
    assertThat(positionMs[0]).isEqualTo(1000);
    assertThat(bufferedPositions[0]).isEqualTo(1000);
    assertThat(totalBufferedDuration[0]).isEqualTo(0);

    assertThat(mediaItemIndex[1]).isEqualTo(2);
    assertThat(positionMs[1]).isEqualTo(1000);
    assertThat(bufferedPositions[1]).isEqualTo(1000);
    assertThat(totalBufferedDuration[1]).isEqualTo(0);
  }

  @Test
  public void seekTo_toLoadingPeriod_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(1, 1000);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource());

    assertThat(mediaItemIndex[0]).isEqualTo(1);
    assertThat(positionMs[0]).isEqualTo(1000);
    // TODO(b/160450903): Verify masking of buffering properties when behaviour in EPII is fully
    // covered.
    //    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    //    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[1]).isEqualTo(10_000 - positionMs[1]);
  }

  @Test
  public void seekTo_toLoadingPeriod_withinPartiallyBufferedData_correctMaskingPosition()
      throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(1, 1000);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(1);
    assertThat(positionMs[0]).isEqualTo(1000);
    // TODO(b/160450903): Verify masking of buffering properties when behaviour in EPII is fully
    // covered.
    //    assertThat(bufferedPositions[0]).isEqualTo(1000);
    //    assertThat(totalBufferedDuration[0]).isEqualTo(0);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(4000);
    assertThat(totalBufferedDuration[1]).isEqualTo(3000);
  }

  @Test
  public void seekTo_toLoadingPeriod_beyondBufferedData_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(1, 5000);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(1);
    assertThat(positionMs[0]).isEqualTo(5000);
    assertThat(bufferedPositions[0]).isEqualTo(5000);
    assertThat(totalBufferedDuration[0]).isEqualTo(0);

    assertThat(mediaItemIndex[1]).isEqualTo(1);
    assertThat(positionMs[1]).isEqualTo(5000);
    assertThat(bufferedPositions[1]).isEqualTo(5000);
    assertThat(totalBufferedDuration[1]).isEqualTo(0);
  }

  @Test
  public void seekTo_toInnerFullyBufferedPeriod_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.seekTo(1, 5000);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(1);
    assertThat(positionMs[0]).isEqualTo(5000);
    // TODO(b/160450903): Verify masking of buffering properties when behaviour in EPII is fully
    // covered.
    //    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    //    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[1]).isEqualTo(10_000 - positionMs[1]);
  }

  @Test
  public void addMediaSource_withinBufferedPeriods_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.addMediaSource(
                /* index= */ 1, createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 0));
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isAtLeast(8000);
    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[1]).isEqualTo(10_000 - positionMs[1]);
  }

  @Test
  public void moveMediaItem_behindLoadingPeriod_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.moveMediaItem(/* currentIndex= */ 1, /* newIndex= */ 2);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isAtLeast(8000);
    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[1]).isEqualTo(10_000 - positionMs[1]);
  }

  @Test
  public void moveMediaItem_undloadedBehindPlaying_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.moveMediaItem(/* currentIndex= */ 3, /* newIndex= */ 1);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 0));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isAtLeast(8000);
    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10000);
    assertThat(totalBufferedDuration[1]).isEqualTo(10_000 - positionMs[1]);
  }

  @Test
  public void removeMediaItem_removePlayingWindow_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.removeMediaItem(/* index= */ 0);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isEqualTo(0);
    // TODO(b/160450903): Verify masking of buffering properties when behaviour in EPII is fully
    // covered.
    //    assertThat(bufferedPositions[0]).isEqualTo(4000);
    //    assertThat(totalBufferedDuration[0]).isEqualTo(4000);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(4000);
    assertThat(totalBufferedDuration[1]).isEqualTo(4000);
  }

  @Test
  public void
      removeMediaItem_removeLoadingWindowWithReadingPeriodSingleAdvancement_correctMaskingPosition()
          throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.removeMediaItem(/* index= */ 2);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isAtLeast(8000);
    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[1]).isEqualTo(12_000);
  }

  @Test
  public void
      removeMediaItem_removeLoadingWindowWithReadingPeriodDoubleAdvancement_correctMaskingPosition()
          throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.removeMediaItem(/* index= */ 2);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        // Set small duration for second media source to allow reading to advance to third item.
        new FakeMediaSource(
            new FakeTimeline(
                new FakeTimeline.TimelineWindowDefinition.Builder()
                    .setDurationUs(C.MICROS_PER_SECOND)
                    .build())),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isAtLeast(8000);
    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[1]).isEqualTo(10_000 - positionMs[1]);
  }

  @Test
  public void removeMediaItem_removeInnerFullyBufferedWindow_correctMaskingPosition()
      throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.removeMediaItem(/* index= */ 1);
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isEqualTo(8000);
    assertThat(bufferedPositions[0]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[0]).isEqualTo(10_000 - positionMs[0]);

    assertThat(mediaItemIndex[1]).isEqualTo(0);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(10_000);
    assertThat(totalBufferedDuration[1]).isEqualTo(10_000 - positionMs[0]);
  }

  @Test
  public void clearMediaItems_correctMaskingPosition() throws Exception {
    final int[] mediaItemIndex = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] positionMs = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] bufferedPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] totalBufferedDuration = {C.INDEX_UNSET, C.INDEX_UNSET};

    runPositionMaskingCapturingActionSchedule(
        new PlayerRunnable() {
          @Override
          public void run(ExoPlayer player) {
            player.clearMediaItems();
          }
        },
        /* pauseMediaItemIndex= */ 0,
        mediaItemIndex,
        positionMs,
        bufferedPositions,
        totalBufferedDuration,
        new FakeMediaSource(),
        new FakeMediaSource(),
        createPartiallyBufferedMediaSource(/* maxBufferedPositionMs= */ 4000));

    assertThat(mediaItemIndex[0]).isEqualTo(0);
    assertThat(positionMs[0]).isEqualTo(0);
    assertThat(bufferedPositions[0]).isEqualTo(0);
    assertThat(totalBufferedDuration[0]).isEqualTo(0);

    assertThat(mediaItemIndex[1]).isEqualTo(mediaItemIndex[0]);
    assertThat(positionMs[1]).isEqualTo(positionMs[0]);
    assertThat(bufferedPositions[1]).isEqualTo(bufferedPositions[0]);
    assertThat(totalBufferedDuration[1]).isEqualTo(totalBufferedDuration[0]);
  }

  private void runPositionMaskingCapturingActionSchedule(
      PlayerRunnable actionRunnable,
      int pauseMediaItemIndex,
      int[] mediaItemIndex,
      long[] positionMs,
      long[] bufferedPosition,
      long[] totalBufferedDuration,
      MediaSource... mediaSources)
      throws Exception {
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .playUntilPosition(pauseMediaItemIndex, /* positionMs= */ 8000)
            .executeRunnable(actionRunnable)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    mediaItemIndex[0] = player.getCurrentMediaItemIndex();
                    positionMs[0] = player.getCurrentPosition();
                    bufferedPosition[0] = player.getBufferedPosition();
                    totalBufferedDuration[0] = player.getTotalBufferedDuration();
                  }
                })
            .waitForPendingPlayerCommands()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    mediaItemIndex[1] = player.getCurrentMediaItemIndex();
                    positionMs[1] = player.getCurrentPosition();
                    bufferedPosition[1] = player.getBufferedPosition();
                    totalBufferedDuration[1] = player.getTotalBufferedDuration();
                  }
                })
            .stop()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSources)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
  }

  private static FakeMediaSource createPartiallyBufferedMediaSource(long maxBufferedPositionMs) {
    int windowOffsetInFirstPeriodUs = 1_000_000;
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setUid(1)
                .setSeekable(false)
                .setWindowPositionInFirstPeriodUs(windowOffsetInFirstPeriodUs)
                .build());
    return new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
      @Override
      protected MediaPeriod createMediaPeriod(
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
            /* trackDataFactory= */ (format, mediaPeriodId) ->
                ImmutableList.of(
                    oneByteSample(windowOffsetInFirstPeriodUs, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(
                        windowOffsetInFirstPeriodUs + Util.msToUs(maxBufferedPositionMs),
                        C.BUFFER_FLAG_KEY_FRAME)),
            mediaSourceEventDispatcher,
            drmSessionManager,
            drmEventDispatcher,
            /* deferOnPrepared= */ false);
      }
    };
  }

  @Test
  public void
      nextLoadPositionExceedingLoadControlMaxBuffer_whileCurrentLoadInProgress_doesNotThrowException()
          throws Exception {
    long maxBufferUs = 2 * C.MICROS_PER_SECOND;
    LoadControl loadControlWithMaxBufferUs =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(LoadControl.Parameters parameters) {
            return parameters.bufferedDurationUs < maxBufferUs;
          }

          @Override
          public boolean shouldStartPlayback(LoadControl.Parameters parameters) {
            return true;
          }
        };
    MediaSource mediaSourceWithLoadInProgress =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                mediaSourceEventDispatcher) {
              @Override
              public long getBufferedPositionUs() {
                // Pretend not to have buffered data yet.
                return 0;
              }

              @Override
              public long getNextLoadPositionUs() {
                // Set next load position beyond the maxBufferUs configured in the LoadControl.
                return Long.MAX_VALUE;
              }

              @Override
              public boolean isLoading() {
                return true;
              }
            };
          }
        };
    FakeRenderer rendererWaitingForData =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isReady() {
            return false;
          }
        };

    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(rendererWaitingForData)
                    .setLoadControl(loadControlWithMaxBufferUs))
            .build();
    player.setMediaSource(mediaSourceWithLoadInProgress);
    player.prepare();

    // Wait until the MediaSource is prepared, i.e. returned its timeline, and at least one
    // iteration of doSomeWork after this was run.
    advance(player).untilTimelineChanges();
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(player.getPlayerError()).isNull();

    player.release();
  }

  @Test
  public void moveMediaItem() throws Exception {
    TimelineWindowDefinition firstWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setUid(1)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(1).build())
            .build();
    TimelineWindowDefinition secondWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setUid(2)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(2).build())
            .build();
    Timeline timeline1 = new FakeTimeline(firstWindowDefinition);
    Timeline timeline2 = new FakeTimeline(secondWindowDefinition);
    MediaSource mediaSource1 = new FakeMediaSource(timeline1);
    MediaSource mediaSource2 = new FakeMediaSource(timeline2);

    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Timeline> reportedTimelines = new ArrayList<>();
    ArrayList<Integer> reportedReasons = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelines.add(timeline);
            reportedReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.moveMediaItem(/* currentIndex= */ 0, /* newIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    Timeline expectedPlaceholderTimeline =
        new FakeTimeline(
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 1),
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 2));
    Timeline expectedRealTimeline = new FakeTimeline(firstWindowDefinition, secondWindowDefinition);
    Timeline expectedRealTimelineAfterMove =
        new FakeTimeline(secondWindowDefinition, firstWindowDefinition);
    assertThat(reportedReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        .inOrder();
    assertTimelinesSame(
        reportedTimelines,
        ImmutableList.of(
            expectedPlaceholderTimeline, expectedRealTimeline, expectedRealTimelineAfterMove));
  }

  @Test
  public void removeMediaItem() throws Exception {
    TimelineWindowDefinition firstWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setUid(1)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(1).build())
            .build();
    TimelineWindowDefinition secondWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setUid(2)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(2).build())
            .build();
    TimelineWindowDefinition thirdWindowDefinition =
        firstWindowDefinition
            .buildUpon()
            .setUid(3)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(3).build())
            .build();
    Timeline timeline1 = new FakeTimeline(firstWindowDefinition);
    Timeline timeline2 = new FakeTimeline(secondWindowDefinition);
    Timeline timeline3 = new FakeTimeline(thirdWindowDefinition);
    MediaSource mediaSource1 = new FakeMediaSource(timeline1);
    MediaSource mediaSource2 = new FakeMediaSource(timeline2);
    MediaSource mediaSource3 = new FakeMediaSource(timeline3);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Timeline> reportedTimelines = new ArrayList<>();
    ArrayList<Integer> reportedReasons = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelines.add(timeline);
            reportedReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.removeMediaItem(/* index= */ 0);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    Timeline expectedPlaceholderTimeline =
        new FakeTimeline(
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 1),
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 2),
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 3));
    Timeline expectedRealTimeline =
        new FakeTimeline(firstWindowDefinition, secondWindowDefinition, thirdWindowDefinition);
    Timeline expectedRealTimelineAfterRemove =
        new FakeTimeline(secondWindowDefinition, thirdWindowDefinition);
    assertThat(reportedReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        .inOrder();
    assertTimelinesSame(
        reportedTimelines,
        ImmutableList.of(
            expectedPlaceholderTimeline, expectedRealTimeline, expectedRealTimelineAfterRemove));
  }

  @Test
  public void removeMediaItems() throws Exception {
    TimelineWindowDefinition firstWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setUid(1)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(1).build())
            .build();
    TimelineWindowDefinition secondWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setUid(2)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(2).build())
            .build();
    TimelineWindowDefinition thirdWindowDefinition =
        new TimelineWindowDefinition.Builder()
            .setUid(3)
            .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(3).build())
            .build();
    Timeline timeline1 = new FakeTimeline(firstWindowDefinition);
    Timeline timeline2 = new FakeTimeline(secondWindowDefinition);
    Timeline timeline3 = new FakeTimeline(thirdWindowDefinition);
    MediaSource mediaSource1 = new FakeMediaSource(timeline1);
    MediaSource mediaSource2 = new FakeMediaSource(timeline2);
    MediaSource mediaSource3 = new FakeMediaSource(timeline3);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Timeline> reportedTimelines = new ArrayList<>();
    ArrayList<Integer> reportedReasons = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelines.add(timeline);
            reportedReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.removeMediaItems(/* fromIndex= */ 1, /* toIndex= */ 3);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    Timeline expectedPlaceholderTimeline =
        new FakeTimeline(
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 1),
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 2),
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 3));
    Timeline expectedRealTimeline =
        new FakeTimeline(firstWindowDefinition, secondWindowDefinition, thirdWindowDefinition);
    Timeline expectedRealTimelineAfterRemove = new FakeTimeline(firstWindowDefinition);
    assertThat(reportedReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        .inOrder();
    assertTimelinesSame(
        reportedTimelines,
        ImmutableList.of(
            expectedPlaceholderTimeline, expectedRealTimeline, expectedRealTimelineAfterRemove));
  }

  @Test
  public void clearMediaItems_afterReady_clearsTimelineAndTransitionsToEnded() throws Exception {
    Timeline timeline = new FakeTimeline();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .waitForPlaybackState(Player.STATE_READY)
            .clearMediaItems()
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(timeline)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);

    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED);
    exoPlayerTestRunner.assertTimelinesSame(placeholderTimeline, timeline, Timeline.EMPTY);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* media item set (masked timeline) */,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE /* source prepared */,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* playlist cleared */);
  }

  @Test
  public void multipleModificationWithRecursiveListenerInvocations() throws Exception {
    Timeline timeline = new FakeTimeline();
    MediaSource mediaSource = new FakeMediaSource(timeline);
    Timeline secondTimeline = new FakeTimeline(/* windowCount= */ 2);
    MediaSource secondMediaSource = new FakeMediaSource(secondTimeline);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            .clearMediaItems()
            .setMediaSources(secondMediaSource)
            .waitForTimelineChanged()
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(mediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);

    exoPlayerTestRunner.assertTimelinesSame(
        placeholderTimeline,
        timeline,
        Timeline.EMPTY,
        new FakeMediaSource.InitialTimeline(secondTimeline),
        secondTimeline);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void modifyPlaylistUnprepared_remainsInIdle_needsPrepareForBuffering() throws Exception {
    int[] playbackStates = new int[4];
    int[] timelineWindowCounts = new int[4];
    int[] maskingPlaybackState = {C.INDEX_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForTimelineChanged(
                placeholderTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            .executeRunnable(
                new PlaybackStateCollector(/* index= */ 0, playbackStates, timelineWindowCounts))
            .clearMediaItems()
            .executeRunnable(
                new PlaybackStateCollector(/* index= */ 1, playbackStates, timelineWindowCounts))
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    player.setMediaSource(new FakeMediaSource(), /* startPositionMs= */ 1000);
                    maskingPlaybackState[0] = player.getPlaybackState();
                  }
                })
            .executeRunnable(
                new PlaybackStateCollector(/* index= */ 2, playbackStates, timelineWindowCounts))
            .addMediaSources(new FakeMediaSource())
            .executeRunnable(
                new PlaybackStateCollector(/* index= */ 3, playbackStates, timelineWindowCounts))
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ 2000)
            .prepare()
            // The first expected buffering state arrives after prepare but not before.
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .waitForPlaybackState(Player.STATE_READY)
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(new FakeMediaSource())
                    .setActionSchedule(actionSchedule))
            .build()
            .start(/* doPrepare= */ false)
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);

    assertArrayEquals(
        new int[] {Player.STATE_IDLE, Player.STATE_IDLE, Player.STATE_IDLE, Player.STATE_IDLE},
        playbackStates);
    assertArrayEquals(new int[] {1, 0, 1, 2}, timelineWindowCounts);
    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_BUFFERING /* first buffering state after prepare */,
        Player.STATE_READY,
        Player.STATE_ENDED);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* initial setMediaSources */,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* clear */,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* set media items */,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* add media items */,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE /* source update after prepare */);
    Timeline expectedSecondPlaceholderTimeline =
        new FakeTimeline(
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 0),
            TimelineWindowDefinition.createPlaceholder(/* tag= */ 0));
    Timeline expectedSecondRealTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().build(),
            new TimelineWindowDefinition.Builder().build());
    exoPlayerTestRunner.assertTimelinesSame(
        placeholderTimeline,
        Timeline.EMPTY,
        placeholderTimeline,
        expectedSecondPlaceholderTimeline,
        expectedSecondRealTimeline);
    assertArrayEquals(new int[] {Player.STATE_IDLE}, maskingPlaybackState);
  }

  @Test
  public void addMediaSource_toEndedPlaylist_remainsInEndedAndNeedsSeekForBuffering()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();

    advance(player).untilState(Player.STATE_ENDED);
    player.addMediaSource(new FakeMediaSource());
    int stateAfterAdd = player.getPlaybackState();
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateAfterAddHandled = player.getPlaybackState();
    player.seekTo(100);
    int stateAfterSeek = player.getPlaybackState();
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateAfterSeekHandled = player.getPlaybackState();
    player.release();

    assertThat(stateAfterAdd).isEqualTo(Player.STATE_ENDED);
    assertThat(stateAfterAddHandled).isEqualTo(Player.STATE_ENDED);
    assertThat(stateAfterSeek).isEqualTo(Player.STATE_BUFFERING);
    assertThat(stateAfterSeekHandled).isAnyOf(Player.STATE_BUFFERING, Player.STATE_READY);
  }

  @Test
  public void addMediaSource_toEmptyPreparedPlaylist_startsBuffering() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.prepare();
    player.play();

    int stateAfterPrepare = player.getPlaybackState();
    player.addMediaSource(new FakeMediaSource());
    int stateAfterAdd = player.getPlaybackState();
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateAfterAddHandled = player.getPlaybackState();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(stateAfterPrepare).isEqualTo(Player.STATE_ENDED);
    assertThat(stateAfterAdd).isEqualTo(Player.STATE_BUFFERING);
    assertThat(stateAfterAddHandled).isAnyOf(Player.STATE_BUFFERING, Player.STATE_READY);
  }

  @Test
  public void addMediaSources_afterSeekOnEmptyPreparedPlaylist_startsBufferingAtRequestedPosition()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.prepare();

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000);
    int stateAfterSeek = player.getPlaybackState();
    int mediaItemIndexAfterSeek = player.getCurrentMediaItemIndex();
    long positionAfterSeek = player.getCurrentPosition();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    int stateAfterAdd = player.getPlaybackState();
    int mediaItemIndexAfterAdd = player.getCurrentMediaItemIndex();
    long positionAfterAdd = player.getCurrentPosition();
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateAfterAddHandled = player.getPlaybackState();
    int mediaItemIndexAfterAddHandled = player.getCurrentMediaItemIndex();
    long positionAfterAddHandled = player.getCurrentPosition();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(stateAfterSeek).isEqualTo(Player.STATE_ENDED);
    assertThat(mediaItemIndexAfterSeek).isEqualTo(1);
    assertThat(positionAfterSeek).isEqualTo(5000);
    assertThat(stateAfterAdd).isEqualTo(Player.STATE_BUFFERING);
    assertThat(mediaItemIndexAfterAdd).isEqualTo(1);
    assertThat(positionAfterAdd).isEqualTo(5000);
    assertThat(stateAfterAddHandled).isAnyOf(Player.STATE_BUFFERING, Player.STATE_READY);
    assertThat(mediaItemIndexAfterAddHandled).isEqualTo(1);
    assertThat(positionAfterAddHandled).isEqualTo(5000);
  }

  @Test
  public void addMediaSources_afterInvalidSeekOnEmptyPreparedPlaylist_remainsInEndedState()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.prepare();

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000);
    int stateAfterSeek = player.getPlaybackState();
    int mediaItemIndexAfterSeek = player.getCurrentMediaItemIndex();
    long positionAfterSeek = player.getCurrentPosition();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource()));
    int stateAfterAdd = player.getPlaybackState();
    int mediaItemIndexAfterAdd = player.getCurrentMediaItemIndex();
    long positionAfterAdd = player.getCurrentPosition();
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateAfterAddHandled = player.getPlaybackState();
    int mediaItemIndexAfterAddHandled = player.getCurrentMediaItemIndex();
    long positionAfterAddHandled = player.getCurrentPosition();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(stateAfterSeek).isEqualTo(Player.STATE_ENDED);
    assertThat(mediaItemIndexAfterSeek).isEqualTo(1);
    assertThat(positionAfterSeek).isEqualTo(5000);
    assertThat(stateAfterAdd).isEqualTo(Player.STATE_ENDED);
    assertThat(mediaItemIndexAfterAdd).isEqualTo(0);
    assertThat(positionAfterAdd).isEqualTo(0);
    assertThat(stateAfterAddHandled).isEqualTo(Player.STATE_ENDED);
    assertThat(mediaItemIndexAfterAddHandled).isEqualTo(0);
    assertThat(positionAfterAddHandled).isEqualTo(0);
  }

  @Test
  public void clearMediaItemsAndSeek_inStateEnded_remainsInEnded() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();

    advance(player).untilState(Player.STATE_ENDED);
    player.clearMediaItems();
    int stateAfterClear = player.getPlaybackState();
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateAfterClearHandled = player.getPlaybackState();
    player.seekTo(100);
    int stateAfterSeek = player.getPlaybackState();
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateAfterSeekHandled = player.getPlaybackState();
    player.release();

    assertThat(stateAfterClear).isEqualTo(Player.STATE_ENDED);
    assertThat(stateAfterClearHandled).isEqualTo(Player.STATE_ENDED);
    assertThat(stateAfterSeek).isEqualTo(Player.STATE_ENDED);
    assertThat(stateAfterSeekHandled).isEqualTo(Player.STATE_ENDED);
  }

  @Test
  public void stop_modifyingPlaylistRemainsInIdleState_needsPrepareForBuffering() throws Exception {
    Timeline timeline = new FakeTimeline();
    FakeMediaSource secondMediaSource = new FakeMediaSource(timeline);
    int[] playbackStateHolder = new int[3];
    int[] windowCountHolder = new int[3];
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_READY)
            .stop()
            .executeRunnable(
                new PlaybackStateCollector(/* index= */ 0, playbackStateHolder, windowCountHolder))
            .clearMediaItems()
            .executeRunnable(
                new PlaybackStateCollector(/* index= */ 1, playbackStateHolder, windowCountHolder))
            .addMediaSources(secondMediaSource)
            .executeRunnable(
                new PlaybackStateCollector(/* index= */ 2, playbackStateHolder, windowCountHolder))
            .prepare()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .waitForPlaybackState(Player.STATE_READY)
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setTimeline(timeline)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);

    assertArrayEquals(
        new int[] {Player.STATE_IDLE, Player.STATE_IDLE, Player.STATE_IDLE}, playbackStateHolder);
    assertArrayEquals(new int[] {1, 0, 1}, windowCountHolder);
    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_BUFFERING, // first buffering
        Player.STATE_READY,
        Player.STATE_IDLE, // stop
        Player.STATE_BUFFERING,
        Player.STATE_READY,
        Player.STATE_ENDED);
    exoPlayerTestRunner.assertTimelinesSame(
        placeholderTimeline, timeline, Timeline.EMPTY, placeholderTimeline, timeline);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* media item set (masked timeline) */,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, /* source prepared */
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* clear media items */,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* media item add (masked timeline) */,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE /* source prepared */);
  }

  @Test
  public void prepareWithInvalidInitialSeek_expectEndedImmediately() throws Exception {
    final int[] currentMediaItemIndices = {C.INDEX_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                  }
                })
            .prepare()
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .skipSettingMediaSources()
                    .initialSeek(/* mediaItemIndex= */ 1, C.TIME_UNSET)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);

    exoPlayerTestRunner.assertPlaybackStatesEqual(Player.STATE_ENDED);
    exoPlayerTestRunner.assertTimelinesSame();
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual();
    assertArrayEquals(new int[] {1}, currentMediaItemIndices);
  }

  @Test
  public void prepareWhenAlreadyPreparedIsANoop() throws Exception {
    Timeline timeline = new FakeTimeline();
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Timeline> reportedTimelines = new ArrayList<>();
    ArrayList<Integer> reportedReasons = new ArrayList<>();
    ArrayList<Integer> reportedPlaybackStates = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelines.add(timeline);
            reportedReasons.add(reason);
          }

          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            reportedPlaybackStates.add(playbackState);
          }
        });
    player.setMediaSource(new FakeMediaSource(timeline));
    player.prepare();

    advance(player).untilState(Player.STATE_READY);
    player.prepare();
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(reportedPlaybackStates)
        .containsExactly(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED)
        .inOrder();
    assertTimelinesSame(reportedTimelines, ImmutableList.of(placeholderTimeline, timeline));
    assertThat(reportedReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED /* media item set (masked timeline) */,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE /* source prepared */)
        .inOrder();
  }

  @Test
  public void prepare_preloadingEnabledRepeatModeOne_sameWindowPeriodCreatedForPreloading()
      throws Exception {
    FakeTimeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDurationUs(DefaultLoadControl.DEFAULT_MAX_BUFFER_MS * 2)
                .build());
    List<MediaPeriodId> createdMediaPeriodIds = new ArrayList<>();
    FakeMediaSource mediaSource =
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.AUDIO_FORMAT, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            createdMediaPeriodIds.add(id);
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    ExoPlayer player =
        // Intentionally not using `parameterizeTestExoPlayerBuilder()` for preload specific test.
        new TestExoPlayerBuilder(context)
            .setPreloadConfiguration(
                new ExoPlayer.PreloadConfiguration(/* targetPreloadDurationUs= */ 5_000_000L))
            .build();
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    player.setMediaSource(mediaSource);
    advance(player).untilPendingCommandsAreFullyHandled();

    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(createdMediaPeriodIds).hasSize(2);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    play(player).untilState(Player.STATE_ENDED);
    assertThat(createdMediaPeriodIds).hasSize(2);
    player.release();
  }

  @Test
  public void prepare_withMultiWindowPlaylist_preloadsNextWindowPeriodWhenPreloadingEnabled()
      throws Exception {
    List<MediaPeriodId> createdMediaPeriodIds = new ArrayList<>();
    FakeMediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setDurationUs(DefaultLoadControl.DEFAULT_MAX_BUFFER_MS * 2)
                    .build()),
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            createdMediaPeriodIds.add(id);
            return super.createMediaPeriod(
                id,
                trackGroupArray,
                allocator,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                transferListener);
          }
        };
    List<Long> preloadPreparationPositionUs = new ArrayList<>();
    List<LoadingInfo> preloadLoadingInfos = new ArrayList<>();
    FakeMediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            createdMediaPeriodIds.add(id);
            long positionInWindowUs =
                getTimeline()
                    .getPeriodByUid(id.periodUid, new Timeline.Period())
                    .getPositionInWindowUs();
            long defaultFirstSampleTimeUs = positionInWindowUs >= 0 ? 0 : -positionInWindowUs;
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(defaultFirstSampleTimeUs),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              public synchronized void prepare(Callback callback, long positionUs) {
                preloadPreparationPositionUs.add(positionUs);
                super.prepare(callback, positionUs);
              }

              @Override
              public boolean continueLoading(LoadingInfo loadingInfo) {
                preloadLoadingInfos.add(loadingInfo);
                return super.continueLoading(loadingInfo);
              }
            };
          }
        };
    MediaPeriodId firstMediaPeriodId =
        new MediaPeriodId(/* periodUid= */ new Pair<>(0, 0), /* windowSequenceNumber= */ 0);
    MediaPeriodId secondMediaPeriodId =
        new MediaPeriodId(/* periodUid= */ new Pair<>(0, 0), /* windowSequenceNumber= */ 1);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setLoadControl(
                        new DefaultLoadControl() {
                          @Override
                          public boolean shouldContinuePreloading(
                              PlayerId playerId,
                              Timeline timeline,
                              MediaPeriodId mediaPeriodId,
                              long bufferedDurationUs) {
                            return true;
                          }
                        }))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();

    if (isPreloadEnabled) {
      // Assert both media periods are created, prepared and loaded when paused after preparation.
      assertThat(createdMediaPeriodIds)
          .containsExactly(firstMediaPeriodId, secondMediaPeriodId)
          .inOrder();
      assertThat(preloadPreparationPositionUs).containsExactly(123_000_000L);
      assertThat(preloadLoadingInfos).hasSize(1);
    } else {
      // Assert the media period of the second source isn't created yet.
      assertThat(createdMediaPeriodIds).containsExactly(firstMediaPeriodId);
      assertThat(preloadPreparationPositionUs).isEmpty();
      assertThat(preloadLoadingInfos).isEmpty();
    }

    play(player).untilState(Player.STATE_ENDED);

    // Verify that the second period is used for playback (reusing the preloaded period if enabled).
    assertThat(createdMediaPeriodIds)
        .containsExactly(firstMediaPeriodId, secondMediaPeriodId)
        .inOrder();
    assertThat(preloadPreparationPositionUs).containsExactly(123_000_000L);
    assertThat(preloadLoadingInfos).hasSize(1);
    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void seekToIndexLargerThanNumberOfPlaylistItems() throws Exception {
    Timeline fakeTimeline = new FakeTimeline(new TimelineWindowDefinition.Builder().build());
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(
            /* isAtomic= */ false,
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000);
    player.setMediaSource(concatenatingMediaSource, /* resetPosition= */ false);
    player.prepare();

    advance(player).untilTimelineChanges();
    int currentMediaItemIndex = player.getCurrentMediaItemIndex();
    long currentPlaybackPositionMs = player.getCurrentPosition();
    player.release();

    assertThat(currentMediaItemIndex).isEqualTo(1);
    assertThat(currentPlaybackPositionMs).isEqualTo(5000L);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void seekToIndexWithEmptyMultiWindowMediaSource() throws Exception {
    Timeline fakeTimeline = new FakeTimeline(new TimelineWindowDefinition.Builder().build());
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(/* isAtomic= */ false);
    int[] currentMediaItemIndices = new int[2];
    long[] currentPlaybackPositions = new long[2];
    long[] windowCounts = new long[2];
    int seekToMediaItemIndex = 1;
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                    currentPlaybackPositions[0] = player.getCurrentPosition();
                    windowCounts[0] = player.getCurrentTimeline().getWindowCount();
                  }
                })
            .executeRunnable(() ->
                concatenatingMediaSource.addMediaSources(
                    Arrays.asList(
                        new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
                        new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT))))
            .waitForTimelineChanged()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
                    currentPlaybackPositions[1] = player.getCurrentPosition();
                    windowCounts[1] = player.getCurrentTimeline().getWindowCount();
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(concatenatingMediaSource)
                .setExpectedPlayerEndedCount(2)
                .initialSeek(seekToMediaItemIndex, 5000)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertArrayEquals(new long[] {0, 2}, windowCounts);
    assertArrayEquals(
        new int[] {seekToMediaItemIndex, seekToMediaItemIndex}, currentMediaItemIndices);
    assertArrayEquals(new long[] {5_000, 5_000}, currentPlaybackPositions);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void emptyMultiWindowMediaSource_doesNotEnterBufferState() throws Exception {
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(/* isAtomic= */ false);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG).waitForPlaybackState(Player.STATE_ENDED).build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(concatenatingMediaSource)
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    exoPlayerTestRunner.assertPlaybackStatesEqual(Player.STATE_ENDED);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void seekToIndexWithEmptyMultiWindowMediaSource_usesLazyPreparation() throws Exception {
    Timeline fakeTimeline = new FakeTimeline(new TimelineWindowDefinition.Builder().build());
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(/* isAtomic= */ false);
    int[] currentMediaItemIndices = new int[2];
    long[] currentPlaybackPositions = new long[2];
    long[] windowCounts = new long[2];
    int seekToMediaItemIndex = 1;
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                    currentPlaybackPositions[0] = player.getCurrentPosition();
                    windowCounts[0] = player.getCurrentTimeline().getWindowCount();
                  }
                })
            .executeRunnable(() ->
                concatenatingMediaSource.addMediaSources(
                    Arrays.asList(
                        new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
                        new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT))))
            .waitForTimelineChanged()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
                    currentPlaybackPositions[1] = player.getCurrentPosition();
                    windowCounts[1] = player.getCurrentTimeline().getWindowCount();
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(concatenatingMediaSource)
                .setExpectedPlayerEndedCount(2)
                .setUseLazyPreparation(/* useLazyPreparation= */ true)
                .initialSeek(seekToMediaItemIndex, 5000)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertArrayEquals(new long[] {0, 2}, windowCounts);
    assertArrayEquals(
        new int[] {seekToMediaItemIndex, seekToMediaItemIndex}, currentMediaItemIndices);
    assertArrayEquals(new long[] {5_000, 5_000}, currentPlaybackPositions);
  }

  @Test
  public void
      timelineUpdateInMultiWindowMediaSource_removingPeriod_withUnpreparedMaskingMediaPeriod_doesNotThrow()
          throws Exception {
    TimelineWindowDefinition window1 = new TimelineWindowDefinition.Builder().setUid(1).build();
    TimelineWindowDefinition window2 = new TimelineWindowDefinition.Builder().setUid(2).build();
    FakeMediaSource mediaSource = new FakeMediaSource(/* timeline= */ null);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_BUFFERING)
            // Wait so that the player can create its unprepared MaskingMediaPeriod.
            .waitForPendingPlayerCommands()
            // Let the player assign the unprepared period to window1.
            .executeRunnable(() -> mediaSource.setNewSourceInfo(new FakeTimeline(window1, window2)))
            .waitForTimelineChanged()
            // Remove window1 and assume the update is handled without throwing.
            .executeRunnable(() -> mediaSource.setNewSourceInfo(new FakeTimeline(window2)))
            .waitForTimelineChanged()
            .stop()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    // Assertion is to not throw while running the action schedule above.
  }

  @Test
  public void setPlayWhenReady_keepsCurrentPosition() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();

    advance(player).untilPositionAtLeast(5000);
    player.pause();
    player.play();
    long positionAfterSetPlayWhenReady = player.getCurrentPosition();
    player.release();

    assertThat(positionAfterSetPlayWhenReady).isAtLeast(5000);
  }

  @Test
  public void setPlayWhenReady_correctPositionMasking() throws Exception {
    long[] currentPositionMs = new long[] {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    long[] bufferedPositionMs = new long[] {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .playUntilPosition(0, 5000)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentPositionMs[0] = player.getCurrentPosition();
                    bufferedPositionMs[0] = player.getBufferedPosition();
                    player.setPlayWhenReady(true);
                    currentPositionMs[1] = player.getCurrentPosition();
                    bufferedPositionMs[1] = player.getBufferedPosition();
                    player.setPlayWhenReady(false);
                    currentPositionMs[2] = player.getCurrentPosition();
                    bufferedPositionMs[2] = player.getBufferedPosition();
                  }
                })
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(currentPositionMs[0]).isAtLeast(5000);
    assertThat(currentPositionMs[1]).isEqualTo(currentPositionMs[0]);
    assertThat(currentPositionMs[2]).isEqualTo(currentPositionMs[0]);
    assertThat(bufferedPositionMs[0]).isGreaterThan(currentPositionMs[0]);
    assertThat(bufferedPositionMs[1]).isEqualTo(bufferedPositionMs[0]);
    assertThat(bufferedPositionMs[2]).isEqualTo(bufferedPositionMs[0]);
  }

  @Test
  public void setShuffleMode_correctPositionMasking() throws Exception {
    long[] currentPositionMs = new long[] {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    long[] bufferedPositionMs = new long[] {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .playUntilPosition(0, 5000)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentPositionMs[0] = player.getCurrentPosition();
                    bufferedPositionMs[0] = player.getBufferedPosition();
                    player.setShuffleModeEnabled(true);
                    currentPositionMs[1] = player.getCurrentPosition();
                    bufferedPositionMs[1] = player.getBufferedPosition();
                    player.setShuffleModeEnabled(false);
                    currentPositionMs[2] = player.getCurrentPosition();
                    bufferedPositionMs[2] = player.getBufferedPosition();
                  }
                })
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(currentPositionMs[0]).isAtLeast(5000);
    assertThat(currentPositionMs[1]).isEqualTo(currentPositionMs[0]);
    assertThat(currentPositionMs[2]).isEqualTo(currentPositionMs[0]);
    assertThat(bufferedPositionMs[0]).isGreaterThan(currentPositionMs[0]);
    assertThat(bufferedPositionMs[1]).isEqualTo(bufferedPositionMs[0]);
    assertThat(bufferedPositionMs[2]).isEqualTo(bufferedPositionMs[0]);
  }

  @Test
  public void setShuffleOrder_keepsCurrentPosition() throws Exception {
    FakeShuffleOrder shuffleOrder = new FakeShuffleOrder(/* length= */ 1);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();

    advance(player).untilPositionAtLeast(5000);
    player.pause();
    player.setShuffleOrder(shuffleOrder);
    long positionAfterSetShuffleOrder = player.getCurrentPosition();
    ShuffleOrder shuffleOrderAfterSetShuffleOrder = player.getShuffleOrder();
    player.release();

    assertThat(positionAfterSetShuffleOrder).isAtLeast(5000);
    assertThat(shuffleOrderAfterSetShuffleOrder).isEqualTo(shuffleOrder);
  }

  @Test
  public void setShuffleOrder_notifiesTimelineChanged() throws Exception {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setClock(new FakeClock(/* isAutoAdvancing= */ true)))
            .build();
    // No callback expected for this call, because the (empty) timeline doesn't change. We start
    // with a deterministic shuffle order, to ensure when we call setShuffleOrder again below the
    // order is definitely different (otherwise the test is flaky when the existing shuffle order
    // matches the shuffle order passed in below).
    player.setShuffleOrder(new FakeShuffleOrder(0));
    player.setMediaSources(
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource(), new FakeMediaSource()));
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    player.prepare();
    play(player).untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 5000);
    player.play();
    ShuffleOrder.DefaultShuffleOrder newShuffleOrder =
        new ShuffleOrder.DefaultShuffleOrder(player.getMediaItemCount(), /* randomSeed= */ 5);
    player.setShuffleOrder(newShuffleOrder);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    ArgumentCaptor<Timeline> timelineCaptor = ArgumentCaptor.forClass(Timeline.class);
    verify(mockListener)
        .onTimelineChanged(
            timelineCaptor.capture(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));

    Timeline capturedTimeline = Iterables.getOnlyElement(timelineCaptor.getAllValues());
    List<Integer> newShuffleOrderIndexes = new ArrayList<>(newShuffleOrder.getLength());
    for (int i = newShuffleOrder.getFirstIndex();
        i != C.INDEX_UNSET;
        i = newShuffleOrder.getNextIndex(i)) {
      newShuffleOrderIndexes.add(i);
    }
    List<Integer> capturedTimelineShuffleIndexes = new ArrayList<>(newShuffleOrder.getLength());
    for (int i = capturedTimeline.getFirstWindowIndex(/* shuffleModeEnabled= */ true);
        i != C.INDEX_UNSET;
        i =
            capturedTimeline.getNextWindowIndex(
                i, Player.REPEAT_MODE_OFF, /* shuffleModeEnabled= */ true)) {
      capturedTimelineShuffleIndexes.add(i);
    }
    assertThat(capturedTimelineShuffleIndexes).isEqualTo(newShuffleOrderIndexes);
  }

  @Test
  public void setShuffleOrder_shuffleOrderLengthNotEqualToCurrentPlaylistLength_shouldThrow() {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));

    assertThrows(
        IllegalArgumentException.class, () -> player.setShuffleOrder(new FakeShuffleOrder(3)));
    player.release();
  }

  @Test
  public void setMediaSources_empty_whenEmpty_correctMaskingMediaItemIndex() throws Exception {
    final int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                    List<MediaSource> listOfTwo =
                        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource());
                    player.addMediaSources(/* index= */ 0, listOfTwo);
                    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
                  }
                })
            .prepare()
            .waitForTimelineChanged()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(new EmptyMediaSource())
                .setActionSchedule(actionSchedule))
        .build()
        .start(/* doPrepare= */ false)
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertArrayEquals(new int[] {0, 0, 0}, currentMediaItemIndices);
  }

  @Test
  public void setMediaItems_resetPosition_resetsPosition() throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET};
    long[] currentPositions = {C.INDEX_UNSET, C.INDEX_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 1000);
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    currentPositions[0] = player.getCurrentPosition();
    ImmutableList<MediaItem> listOfTwo =
        ImmutableList.of(MediaItem.fromUri(Uri.EMPTY), MediaItem.fromUri(Uri.EMPTY));
    player.setMediaItems(listOfTwo, /* resetPosition= */ true);
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    currentPositions[1] = player.getCurrentPosition();
    player.release();

    assertArrayEquals(new int[] {1, 0}, currentMediaItemIndices);
    assertArrayEquals(new long[] {1000, 0}, currentPositions);
  }

  @Test
  public void setMediaSources_empty_whenEmpty_validInitialSeek_correctMaskingMediaItemIndex()
      throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    player.setMediaSource(new EmptyMediaSource(), /* resetPosition= */ false);

    advance(player).untilPendingCommandsAreFullyHandled();
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    ImmutableList<MediaSource> listOfTwo =
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource());
    player.addMediaSources(/* index= */ 0, listOfTwo);
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    player.prepare();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    player.release();

    assertArrayEquals(new int[] {1, 1, 1}, currentMediaItemIndices);
  }

  @Test
  public void setMediaSources_empty_whenEmpty_invalidInitialSeek_correctMaskingMediaItemIndex()
      throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.seekToDefaultPosition(/* mediaItemIndex= */ 4);
    player.setMediaSource(new EmptyMediaSource(), /* resetPosition= */ false);

    advance(player).untilPendingCommandsAreFullyHandled();
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    ImmutableList<MediaSource> listOfTwo =
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource());
    player.addMediaSources(/* index= */ 0, listOfTwo);
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    player.prepare();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    player.release();

    assertArrayEquals(new int[] {4, 0, 0}, currentMediaItemIndices);
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void setMediaSources_whenEmpty_correctMaskingMediaItemIndex() throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    // Increase current media item index.
    player.addMediaSource(/* index= */ 0, new FakeMediaSource());
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    // Current media item index is unchanged.
    player.addMediaSource(/* index= */ 2, new FakeMediaSource());
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    // Increase current media item with multi media item source.
    MediaSource mediaSource = new FakeMediaSource();
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(mediaSource, mediaSource, mediaSource);
    player.addMediaSource(/* index= */ 0, concatenatingMediaSource);
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    // Current media item index is unchanged when adding empty source.
    player.addMediaSource(/* index= */ 0, new EmptyMediaSource());
    currentMediaItemIndices[3] = player.getCurrentMediaItemIndex();
    player.release();

    assertArrayEquals(new int[] {1, 1, 4, 4}, currentMediaItemIndices);
  }

  @Test
  public void setMediaSources_whenEmpty_validInitialSeek_correctMasking() throws Exception {
    Timeline firstTimeline = new FakeTimeline(/* windowCount= */ 2);
    MediaSource firstMediaSource = new FakeMediaSource(firstTimeline);
    Timeline secondTimeline = new FakeTimeline(/* windowCount= */ 1, new Object());
    MediaSource secondMediaSource = new FakeMediaSource(secondTimeline);
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    long[] currentPositions = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    long[] bufferedPositions = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 2000);
    player.setMediaSource(firstMediaSource, /* resetPosition= */ false);
    advance(player).untilPendingCommandsAreFullyHandled();

    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    currentPositions[0] = player.getCurrentPosition();
    bufferedPositions[0] = player.getBufferedPosition();
    // Increase current media item index.
    player.addMediaSource(/* index= */ 0, secondMediaSource);
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    currentPositions[1] = player.getCurrentPosition();
    bufferedPositions[1] = player.getBufferedPosition();
    player.prepare();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    currentPositions[2] = player.getCurrentPosition();
    bufferedPositions[2] = player.getBufferedPosition();
    player.release();

    assertArrayEquals(new int[] {1, 2, 2}, currentMediaItemIndices);
    assertArrayEquals(new long[] {2000, 2000, 2000}, currentPositions);
    assertArrayEquals(new long[] {2000, 2000, 2000}, bufferedPositions);
  }

  @Test
  public void setMediaSources_whenEmpty_invalidInitialSeek_correctMasking() throws Exception {
    final int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    final long[] currentPositions = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    final long[] bufferedPositions = {C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            // Wait for initial seek to be fully handled by internal player.
            .waitForPositionDiscontinuity()
            .waitForPendingPlayerCommands()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                    currentPositions[0] = player.getCurrentPosition();
                    bufferedPositions[0] = player.getBufferedPosition();
                    // Increase current media item index.
                    player.addMediaSource(/* index= */ 0, new FakeMediaSource());
                    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
                    currentPositions[1] = player.getCurrentPosition();
                    bufferedPositions[1] = player.getBufferedPosition();
                  }
                })
            .prepare()
            .waitForTimelineChanged()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
                    currentPositions[2] = player.getCurrentPosition();
                    bufferedPositions[2] = player.getBufferedPosition();
                  }
                })
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .initialSeek(/* mediaItemIndex= */ 1, 2000)
                .setMediaSources(new FakeMediaSource())
                .setActionSchedule(actionSchedule))
        .build()
        .start(/* doPrepare= */ false)
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertArrayEquals(new int[] {0, 1, 1}, currentMediaItemIndices);
    assertArrayEquals(new long[] {0, 0, 0}, currentPositions);
    assertArrayEquals(new long[] {0, 0, 0}, bufferedPositions);
  }

  @Test
  public void setMediaSources_correctMaskingMediaItemIndex() throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    // Increase current media item index.
    player.addMediaSource(/* index= */ 0, new FakeMediaSource());
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    player.release();

    assertArrayEquals(new int[] {0, 1, 1}, currentMediaItemIndices);
  }

  @Test
  public void setMediaSources_whenIdle_correctMaskingPlaybackState() throws Exception {
    final int[] maskingPlaybackStates = new int[4];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set empty media item with no seek.
                    player.setMediaSource(new EmptyMediaSource());
                    maskingPlaybackStates[0] = player.getPlaybackState();
                  }
                })
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set media item with an implicit seek to the current position.
                    player.setMediaSource(new FakeMediaSource());
                    maskingPlaybackStates[1] = player.getPlaybackState();
                  }
                })
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set media item with an explicit seek.
                    player.setMediaSource(
                        new FakeMediaSource(), /* startPositionMs= */ C.TIME_UNSET);
                    maskingPlaybackStates[2] = player.getPlaybackState();
                  }
                })
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set empty media item with an explicit seek.
                    player.setMediaSource(
                        new EmptyMediaSource(), /* startPositionMs= */ C.TIME_UNSET);
                    maskingPlaybackStates[3] = player.getPlaybackState();
                  }
                })
            .prepare()
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .skipSettingMediaSources()
                    .setActionSchedule(actionSchedule))
            .build()
            .start(/* doPrepare= */ false)
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    // Expect reset of masking to first media item.
    exoPlayerTestRunner.assertPlaybackStatesEqual(Player.STATE_ENDED);
    assertArrayEquals(
        new int[] {Player.STATE_IDLE, Player.STATE_IDLE, Player.STATE_IDLE, Player.STATE_IDLE},
        maskingPlaybackStates);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
  }

  @Test
  public void setMediaSources_whenIdle_invalidSeek_correctMaskingPlaybackState() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Integer> reportedTimelineChangeReasons = new ArrayList<>();
    ArrayList<Integer> reportedPlaybackStates = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelineChangeReasons.add(reason);
          }

          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            reportedPlaybackStates.add(playbackState);
          }
        });

    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    player.setMediaSource(new EmptyMediaSource(), /* resetPosition= */ false);
    advance(player).untilPendingCommandsAreFullyHandled();
    // Set a media item with an implicit seek to the current position which is
    // invalid in the new timeline.
    player.setMediaSource(new FakeMediaSource());
    int maskingPlaybackState = player.getPlaybackState();
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    // Expect reset of masking to first media item.
    assertThat(reportedPlaybackStates)
        .containsExactly(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED)
        .inOrder();
    assertThat(maskingPlaybackState).isEqualTo(Player.STATE_IDLE);
    assertThat(reportedTimelineChangeReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        .inOrder();
  }

  @Test
  public void setMediaSources_whenIdle_noSeek_correctMaskingPlaybackState() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Integer> reportedTimelineChangeReasons = new ArrayList<>();
    ArrayList<Integer> reportedPlaybackStates = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelineChangeReasons.add(reason);
          }

          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            reportedPlaybackStates.add(playbackState);
          }
        });

    player.setMediaSource(new FakeMediaSource());
    int maskingPlaybackState = player.getPlaybackState();
    player.prepare();
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    // Expect reset of masking to first media item.
    assertThat(reportedPlaybackStates)
        .containsExactly(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED)
        .inOrder();
    assertThat(maskingPlaybackState).isEqualTo(Player.STATE_IDLE);
    assertThat(reportedTimelineChangeReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        .inOrder();
  }

  @Test
  public void setMediaSources_whenIdle_noSeekEmpty_correctMaskingPlaybackState() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    List<Integer> playbackStates = new ArrayList<>();
    List<Integer> timelineChangeReasons = new ArrayList<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlaybackStateChanged(int playbackState) {
            playbackStates.add(playbackState);
          }

          @Override
          public void onTimelineChanged(Timeline timeline, int reason) {
            timelineChangeReasons.add(reason);
          }
        });

    // Set an empty media item with no seek.
    player.setMediaSource(new EmptyMediaSource());
    int maskingPlaybackState = player.getPlaybackState();

    // Set a real media source and prepare.
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    player.play();

    // Wait until ended.
    advance(player).untilState(Player.STATE_ENDED);

    // Expect reset of masking to first media item.
    assertThat(maskingPlaybackState).isEqualTo(Player.STATE_IDLE);
    assertThat(playbackStates)
        .containsExactly(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED)
        .inOrder();
    // The first setMediaSource(EmptyMediaSource) is usually ignored for timeline changes
    // if the player is already empty.
    assertThat(timelineChangeReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        .inOrder();

    player.release();
  }

  @Test
  public void setMediaSources_whenEnded_correctMaskingPlaybackState() throws Exception {
    Timeline firstTimeline = new FakeTimeline(/* windowCount= */ 1, 1L);
    MediaSource firstMediaSource = new FakeMediaSource(firstTimeline);
    Timeline secondTimeline = new FakeTimeline(/* windowCount= */ 1, 2L);
    MediaSource secondMediaSource = new FakeMediaSource(secondTimeline);
    final int[] maskingPlaybackStates = new int[4];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set empty media item with an implicit seek to the current position.
                    player.setMediaSource(new EmptyMediaSource());
                    maskingPlaybackStates[0] = player.getPlaybackState();
                  }
                })
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set empty media item with an explicit seek.
                    player.setMediaSource(
                        new EmptyMediaSource(), /* startPositionMs= */ C.TIME_UNSET);
                    maskingPlaybackStates[1] = player.getPlaybackState();
                  }
                })
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set media item with an implicit seek to the current position.
                    player.setMediaSource(firstMediaSource);
                    maskingPlaybackStates[2] = player.getPlaybackState();
                  }
                })
            .waitForPlaybackState(Player.STATE_READY)
            .clearMediaItems()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set media item with an explicit seek.
                    player.setMediaSource(secondMediaSource, /* startPositionMs= */ C.TIME_UNSET);
                    maskingPlaybackStates[3] = player.getPlaybackState();
                  }
                })
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setExpectedPlayerEndedCount(/* expectedPlayerEndedCount= */ 3)
                    .setMediaSources(new EmptyMediaSource())
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    // Expect reset of masking to first media item.
    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_ENDED,
        Player.STATE_BUFFERING,
        Player.STATE_READY,
        Player.STATE_ENDED,
        Player.STATE_BUFFERING,
        Player.STATE_READY,
        Player.STATE_ENDED);
    assertArrayEquals(
        new int[] {
          Player.STATE_ENDED, Player.STATE_ENDED, Player.STATE_BUFFERING, Player.STATE_BUFFERING
        },
        maskingPlaybackStates);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void setMediaSources_whenEnded_invalidSeek_correctMaskingPlaybackState() throws Exception {
    final int[] maskingPlaybackStates = new int[1];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set media item with an invalid implicit seek to the current position.
                    player.setMediaSource(
                        new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1, 1L)),
                        /* resetPosition= */ false);
                    maskingPlaybackStates[0] = player.getPlaybackState();
                  }
                })
            .waitForTimelineChanged()
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .initialSeek(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET)
                    .setMediaSources(new EmptyMediaSource())
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    // Expect reset of masking to first media item.
    exoPlayerTestRunner.assertPlaybackStatesEqual(Player.STATE_ENDED);
    assertArrayEquals(new int[] {Player.STATE_ENDED}, maskingPlaybackStates);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void setMediaSources_whenEnded_noSeek_correctMaskingPlaybackState() throws Exception {
    final int[] maskingPlaybackStates = new int[1];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_READY)
            .clearMediaItems()
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set media item with no seek (keep current position).
                    player.setMediaSource(new FakeMediaSource(), /* resetPosition= */ false);
                    maskingPlaybackStates[0] = player.getPlaybackState();
                  }
                })
            .waitForTimelineChanged()
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    // Expect reset of masking to first media item.
    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED);
    assertArrayEquals(new int[] {Player.STATE_ENDED}, maskingPlaybackStates);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void setMediaSources_whenEnded_noSeekEmpty_correctMaskingPlaybackState() throws Exception {
    final int[] maskingPlaybackStates = new int[1];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_READY)
            .clearMediaItems()
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Set an empty media item with no seek.
                    player.setMediaSource(new EmptyMediaSource());
                    maskingPlaybackStates[0] = player.getPlaybackState();
                  }
                })
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    // Expect reset of masking to first media item.
    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED);
    assertArrayEquals(new int[] {Player.STATE_ENDED}, maskingPlaybackStates);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
  }

  @Test
  public void setMediaSources_whenPrepared_correctMaskingPlaybackState() throws Exception {
    Timeline firstTimeline = new FakeTimeline(/* windowCount= */ 1, 1L);
    MediaSource firstMediaSource = new FakeMediaSource(firstTimeline);
    Timeline secondTimeline = new FakeTimeline(/* windowCount= */ 1, 2L);
    MediaSource secondMediaSource = new FakeMediaSource(secondTimeline);
    int[] maskingPlaybackStates = new int[4];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Integer> reportedTimelineChangeReasons = new ArrayList<>();
    ArrayList<Integer> reportedPlaybackStates = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(
              Timeline timeline, @Player.TimelineChangeReason int reason) {
            reportedTimelineChangeReasons.add(reason);
          }

          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            reportedPlaybackStates.add(playbackState);
          }
        });
    player.setMediaSource(firstMediaSource);
    player.prepare();
    play(player).untilState(Player.STATE_READY);

    // Set empty media item with an implicit seek to current position.
    player.setMediaSource(new EmptyMediaSource(), /* resetPosition= */ false);
    // Expect masking state is ended.
    maskingPlaybackStates[0] = player.getPlaybackState();
    player.setMediaSource(firstMediaSource);
    play(player).untilState(Player.STATE_READY);
    // Set empty media item with an explicit seek.
    player.setMediaSource(new EmptyMediaSource(), /* startPositionMs= */ C.TIME_UNSET);
    // Expect masking state is ended.
    maskingPlaybackStates[1] = player.getPlaybackState();
    player.setMediaSource(firstMediaSource);
    play(player).untilState(Player.STATE_READY);
    // Set media item with an explicit seek.
    player.setMediaSource(secondMediaSource, /* startPositionMs= */ C.TIME_UNSET);
    // Expect masking state is buffering.
    maskingPlaybackStates[2] = player.getPlaybackState();
    play(player).untilState(Player.STATE_READY);
    player.setMediaSource(firstMediaSource);
    play(player).untilState(Player.STATE_READY);
    // Set media item with an implicit seek to the current position.
    player.setMediaSource(secondMediaSource, /* resetPosition= */ false);
    // Expect masking state is buffering.
    maskingPlaybackStates[3] = player.getPlaybackState();
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    // Expect reset of masking to first media item.
    assertThat(reportedPlaybackStates)
        .containsExactly(
            Player.STATE_BUFFERING,
            Player.STATE_READY, // Ready after initial prepare.
            Player.STATE_ENDED, // Ended after setting empty source without seek.
            Player.STATE_BUFFERING,
            Player.STATE_READY, // Ready again after re-setting source.
            Player.STATE_ENDED, // Ended after setting empty source with seek.
            Player.STATE_BUFFERING,
            Player.STATE_READY, // Ready again after re-setting source.
            Player.STATE_BUFFERING,
            Player.STATE_READY, // Ready after setting media item with seek.
            Player.STATE_BUFFERING,
            Player.STATE_READY, // Ready again after re-setting source without seek.
            Player.STATE_BUFFERING, // Play.
            Player.STATE_READY, // Ready after setting media item without seek.
            Player.STATE_ENDED)
        .inOrder();
    assertArrayEquals(
        new int[] {
          Player.STATE_ENDED, Player.STATE_ENDED, Player.STATE_BUFFERING, Player.STATE_BUFFERING
        },
        maskingPlaybackStates);
    assertThat(reportedTimelineChangeReasons)
        .containsExactly(
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, // Initial source.
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED, // Empty source.
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, // Reset source.
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED, // Empty source.
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, // Reset source.
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, // Set source with seek.
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, // Reset source.
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) // Set source without seek
        .inOrder();
  }

  @Test
  public void setMediaSources_whenPrepared_invalidSeek_correctMaskingPlaybackState()
      throws Exception {
    Timeline firstTimeline = new FakeTimeline(/* windowCount= */ 1, 1L);
    MediaSource firstMediaSource = new FakeMediaSource(firstTimeline);
    final int[] maskingPlaybackStates = new int[1];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // An implicit, invalid seek picking up the position set by the initial seek.
                    player.setMediaSource(firstMediaSource, /* resetPosition= */ false);
                    // Expect masking state is ended,
                    maskingPlaybackStates[0] = player.getPlaybackState();
                  }
                })
            .waitForTimelineChanged()
            .setMediaSources(
                /* mediaItemIndex= */ 0, /* positionMs= */ C.TIME_UNSET, firstMediaSource)
            .waitForPlaybackState(Player.STATE_READY)
            .play()
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setExpectedPlayerEndedCount(/* expectedPlayerEndedCount= */ 2)
                    .initialSeek(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET)
                    .setMediaSources(new EmptyMediaSource())
                    .setActionSchedule(actionSchedule))
            .build()
            .start()
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    // Expect reset of masking to first media item.
    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_ENDED, // Empty source has been prepared.
        Player.STATE_BUFFERING, // After setting another source.
        Player.STATE_READY,
        Player.STATE_ENDED);
    assertArrayEquals(new int[] {Player.STATE_ENDED}, maskingPlaybackStates);
    exoPlayerTestRunner.assertTimelineChangeReasonsEqual(
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE,
        Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void setMediaSourcesWhileLoading_noSeekEmpty_correctMaskingIsLoading() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setMediaSource(new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1)));
    player.prepare();
    advance(player).untilLoadingIs(true);

    assertThat(player.isLoading()).isTrue();
    // Set a media item with empty timeline.
    FakeMediaSource fakeMediaSource =
        new FakeMediaSource(Timeline.EMPTY) {
          @Override
          public @Nullable Timeline getInitialTimeline() {
            return getTimeline();
          }
        };
    player.setMediaSource(fakeMediaSource, /* resetPosition= */ false);
    assertThat(player.isLoading()).isFalse();

    player.release();
  }

  @Test
  public void addMediaSources_whenEmptyInitialSeek_correctPeriodMasking() throws Exception {
    final long[] positions = new long[2];
    Arrays.fill(positions, C.TIME_UNSET);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 2000);
    // Wait for initial seek to be fully handled by internal player.
    advance(player).untilPendingCommandsAreFullyHandled();
    player.addMediaSource(/* index= */ 0, new FakeMediaSource());
    positions[0] = player.getCurrentPosition();
    positions[1] = player.getBufferedPosition();
    player.release();

    assertArrayEquals(new long[] {2000, 2000}, positions);
  }

  @Test
  public void addMediaSources_skipSettingMediaItems_validInitialSeek_correctMasking()
      throws Exception {
    final int[] currentMediaItemIndices = new int[5];
    Arrays.fill(currentMediaItemIndices, C.INDEX_UNSET);
    final long[] currentPositions = new long[3];
    Arrays.fill(currentPositions, C.TIME_UNSET);
    final long[] bufferedPositions = new long[3];
    Arrays.fill(bufferedPositions, C.TIME_UNSET);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 2000);
    // Wait for initial seek to be fully handled by internal player.
    advance(player).untilPendingCommandsAreFullyHandled();
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    // If the timeline is empty masking variables are used.
    currentPositions[0] = player.getCurrentPosition();
    bufferedPositions[0] = player.getBufferedPosition();
    player.addMediaSource(/* index= */ 0, new EmptyMediaSource());
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    player.addMediaSource(
        /* index= */ 0, new FakeMediaSource(new FakeTimeline(/* windowCount= */ 2)));
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    player.addMediaSource(/* index= */ 0, new FakeMediaSource());
    currentMediaItemIndices[3] = player.getCurrentMediaItemIndex();
    // With a non-empty timeline, we mask the periodId in the playback info.
    currentPositions[1] = player.getCurrentPosition();
    bufferedPositions[1] = player.getBufferedPosition();
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    currentMediaItemIndices[4] = player.getCurrentMediaItemIndex();
    // Finally original playbackInfo coming from EPII is used.
    currentPositions[2] = player.getCurrentPosition();
    bufferedPositions[2] = player.getBufferedPosition();
    player.release();

    assertArrayEquals(new int[] {1, 1, 1, 2, 2}, currentMediaItemIndices);
    assertThat(currentPositions[0]).isEqualTo(2000);
    assertThat(currentPositions[1]).isEqualTo(2000);
    assertThat(currentPositions[2]).isAtLeast(2000);
    assertThat(bufferedPositions[0]).isEqualTo(2000);
    assertThat(bufferedPositions[1]).isEqualTo(2000);
    assertThat(bufferedPositions[2]).isAtLeast(2000);
  }

  @Test
  public void
      addMediaSources_skipSettingMediaItems_invalidInitialSeek_correctMaskingMediaItemIndex()
          throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    player.addMediaSource(new FakeMediaSource());
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    player.prepare();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    player.release();

    assertArrayEquals(new int[] {1, 0, 0}, currentMediaItemIndices);
  }

  @Test
  public void moveMediaItems_correctMaskingMediaItemIndex() throws Exception {
    Timeline timeline = new FakeTimeline();
    MediaSource firstMediaSource = new FakeMediaSource(timeline);
    MediaSource secondMediaSource = new FakeMediaSource(timeline);
    MediaSource thirdMediaSource = new FakeMediaSource(timeline);
    int[] currentMediaItemIndices = {
      C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET
    };
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSources(ImmutableList.of(firstMediaSource, secondMediaSource, thirdMediaSource));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    // Move the current item down in the playlist.
    player.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 2, /* newIndex= */ 1);
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    // Move the current item up in the playlist.
    player.moveMediaItems(/* fromIndex= */ 1, /* toIndex= */ 3, /* newIndex= */ 0);
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    player.seekToDefaultPosition(/* mediaItemIndex= */ 2);
    // Move items from before to behind the current item.
    player.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 2, /* newIndex= */ 1);
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    // Move items from behind to before the current item.
    player.moveMediaItems(/* fromIndex= */ 1, /* toIndex= */ 3, /* newIndex= */ 0);
    currentMediaItemIndices[3] = player.getCurrentMediaItemIndex();
    // Move items from before to before the current item.
    // No change in currentMediaItemIndex.
    player.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 1, /* newIndex= */ 1);
    currentMediaItemIndices[4] = player.getCurrentMediaItemIndex();
    player.seekToDefaultPosition(/* mediaItemIndex= */ 0);
    // Move items from behind to behind the current item.
    // No change in currentMediaItemIndex.
    player.moveMediaItems(/* fromIndex= */ 1, /* toIndex= */ 2, /* newIndex= */ 2);
    currentMediaItemIndices[5] = player.getCurrentMediaItemIndex();
    player.release();

    assertArrayEquals(new int[] {1, 0, 0, 2, 2, 0}, currentMediaItemIndices);
  }

  @Test
  public void moveMediaItems_unprepared_correctMaskingMediaItemIndex() throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));

    // Increase current media item index.
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    player.moveMediaItem(/* currentIndex= */ 0, /* newIndex= */ 1);
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    player.prepare();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    player.release();

    assertArrayEquals(new int[] {0, 1, 1}, currentMediaItemIndices);
  }

  @Test
  public void removeMediaItems_correctMaskingMediaItemIndex() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET);
    player.setMediaSources(
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()), /* resetPosition= */ false);
    player.prepare();

    int currentIndexBeforeRemoval = player.getCurrentMediaItemIndex();
    player.removeMediaItem(/* index= */ 0);
    int currentIndexAfterRemoval = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(currentIndexBeforeRemoval).isEqualTo(1);
    assertThat(currentIndexAfterRemoval).isEqualTo(0);
  }

  @Test
  public void removeMediaItems_currentItemRemoved_correctMasking() throws Exception {
    int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET};
    long[] currentPositions = {C.TIME_UNSET, C.TIME_UNSET};
    long[] bufferedPositions = {C.TIME_UNSET, C.TIME_UNSET};
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000);
    player.setMediaSources(
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource(), new FakeMediaSource()),
        /* resetPosition= */ false);
    player.prepare();

    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    currentPositions[0] = player.getCurrentPosition();
    bufferedPositions[0] = player.getBufferedPosition();
    player.removeMediaItem(/* index= */ 1);
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    currentPositions[1] = player.getCurrentPosition();
    bufferedPositions[1] = player.getBufferedPosition();
    player.release();

    assertArrayEquals(new int[] {1, 1}, currentMediaItemIndices);
    assertThat(currentPositions[0]).isAtLeast(5000L);
    assertThat(bufferedPositions[0]).isAtLeast(5000L);
    assertThat(currentPositions[1]).isEqualTo(0);
    assertThat(bufferedPositions[1]).isAtLeast(0);
  }

  @Test
  public void removeMediaItems_currentItemRemovedThatIsTheLast_correctMasking() throws Exception {
    Timeline firstTimeline = new FakeTimeline(/* windowCount= */ 1, 1L);
    MediaSource firstMediaSource = new FakeMediaSource(firstTimeline);
    Timeline secondTimeline = new FakeTimeline(/* windowCount= */ 1, 2L);
    MediaSource secondMediaSource = new FakeMediaSource(secondTimeline);
    Timeline thirdTimeline = new FakeTimeline(/* windowCount= */ 1, 3L);
    MediaSource thirdMediaSource = new FakeMediaSource(thirdTimeline);
    Timeline fourthTimeline = new FakeTimeline(/* windowCount= */ 1, 3L);
    MediaSource fourthMediaSource = new FakeMediaSource(fourthTimeline);
    int[] currentMediaItemIndices = new int[9];
    Arrays.fill(currentMediaItemIndices, C.INDEX_UNSET);
    int[] maskingPlaybackStates = new int[4];
    Arrays.fill(maskingPlaybackStates, C.INDEX_UNSET);
    long[] currentPositions = new long[3];
    Arrays.fill(currentPositions, C.TIME_UNSET);
    long[] bufferedPositions = new long[3];
    Arrays.fill(bufferedPositions, C.TIME_UNSET);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    ArrayList<Integer> reportedPlaybackStates = new ArrayList<>();
    player.addListener(
        new Listener() {
          @Override
          public void onPlaybackStateChanged(@Player.State int playbackState) {
            reportedPlaybackStates.add(playbackState);
          }
        });
    player.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ C.TIME_UNSET);
    player.setMediaSources(
        ImmutableList.of(firstMediaSource, secondMediaSource, thirdMediaSource),
        /* resetPosition= */ false);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    // Expect the current media item index to be 2 after seek.
    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
    currentPositions[0] = player.getCurrentPosition();
    bufferedPositions[0] = player.getBufferedPosition();
    player.removeMediaItem(/* index= */ 2);
    // Expect the current media item index to be 0
    // (default position of timeline after not finding subsequent period).
    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
    // Transition to ENDED.
    maskingPlaybackStates[0] = player.getPlaybackState();
    currentPositions[1] = player.getCurrentPosition();
    bufferedPositions[1] = player.getBufferedPosition();
    advance(player).untilState(Player.STATE_ENDED);
    // Expects the current media item index still on 0.
    currentMediaItemIndices[2] = player.getCurrentMediaItemIndex();
    // Insert an item at begin when the playlist is not empty.
    player.addMediaSource(/* index= */ 0, thirdMediaSource);
    // Expects the current media item index to be (0 + 1) after insertion at begin.
    currentMediaItemIndices[3] = player.getCurrentMediaItemIndex();
    // Remains in ENDED.
    maskingPlaybackStates[1] = player.getPlaybackState();
    currentPositions[2] = player.getCurrentPosition();
    bufferedPositions[2] = player.getBufferedPosition();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[4] = player.getCurrentMediaItemIndex();
    // Implicit seek to the current media item index, which is out of bounds in new
    // timeline.
    player.setMediaSource(fourthMediaSource, /* resetPosition= */ false);
    // 0 after reset.
    currentMediaItemIndices[5] = player.getCurrentMediaItemIndex();
    // Invalid seek, so we remain in ENDED.
    maskingPlaybackStates[2] = player.getPlaybackState();
    advance(player).untilTimelineChanges();
    currentMediaItemIndices[6] = player.getCurrentMediaItemIndex();
    // Explicit seek to (0, C.TIME_UNSET). Player transitions to BUFFERING.
    player.setMediaSource(fourthMediaSource, /* startPositionMs= */ 5000);
    // 0 after explicit seek.
    currentMediaItemIndices[7] = player.getCurrentMediaItemIndex();
    // Transitions from ENDED to BUFFERING after explicit seek.
    maskingPlaybackStates[3] = player.getPlaybackState();
    advance(player).untilTimelineChanges();
    // Check whether actual media item index is equal masking index from above.
    currentMediaItemIndices[8] = player.getCurrentMediaItemIndex();
    play(player).untilState(Player.STATE_ENDED);
    player.release();

    // Expect reset of masking to first media item.
    assertThat(reportedPlaybackStates)
        .containsExactly(
            Player.STATE_BUFFERING,
            Player.STATE_READY, // Ready after initial prepare.
            Player.STATE_ENDED, // ended after removing current media item index
            Player.STATE_BUFFERING, // buffers after set items with seek
            Player.STATE_READY,
            Player.STATE_ENDED)
        .inOrder();
    assertArrayEquals(
        new int[] {
          Player.STATE_ENDED, // ended after removing current media item index
          Player.STATE_ENDED, // adding items does not change state
          Player.STATE_ENDED, // set items with seek to current position.
          Player.STATE_BUFFERING
        }, // buffers after set items with seek
        maskingPlaybackStates);
    assertArrayEquals(new int[] {2, 0, 0, 1, 1, 0, 0, 0, 0}, currentMediaItemIndices);
    assertThat(currentPositions[0]).isEqualTo(0);
    assertThat(currentPositions[1]).isEqualTo(0);
    assertThat(currentPositions[2]).isEqualTo(0);
    assertThat(bufferedPositions[0]).isGreaterThan(0);
    assertThat(bufferedPositions[1]).isEqualTo(0);
    assertThat(bufferedPositions[2]).isEqualTo(0);
  }

  @Test
  public void removeMediaItemsWhileLoading_currentItemRemovedThatIsTheLast_correctMaskingIsLoading()
      throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSource firstMediaSource = new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1));
    MediaSource secondMediaSource = new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1));
    MediaSource thirdMediaSource = new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1));
    player.setMediaSources(
        ImmutableList.of(firstMediaSource, secondMediaSource, thirdMediaSource),
        /* startMediaItemIndex= */ 2,
        /* startPositionMs= */ C.TIME_UNSET);
    player.prepare();
    advance(player).untilLoadingIs(true);

    assertThat(player.isLoading()).isTrue();
    player.removeMediaItem(/* index= */ 2);
    assertThat(player.isLoading()).isFalse();

    player.release();
  }

  @Test
  public void removeMediaItems_removeTailWithCurrentWindow_whenIdle_finishesPlayback()
      throws Exception {
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .seek(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET)
            .waitForPendingPlayerCommands()
            .removeMediaItem(/* index= */ 1)
            .prepare()
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    ExoPlayerTestRunner exoPlayerTestRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(new FakeMediaSource(), new FakeMediaSource())
                    .setActionSchedule(actionSchedule))
            .build()
            .start(/* doPrepare= */ false)
            .blockUntilActionScheduleFinished(TIMEOUT_MS)
            .blockUntilEnded(TIMEOUT_MS);
    exoPlayerTestRunner.assertPlaybackStatesEqual(
        Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED);
  }

  @Test
  public void clearMediaItems_correctMasking() throws Exception {
    final int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET};
    final int[] maskingPlaybackState = {C.INDEX_UNSET};
    final long[] currentPosition = {C.TIME_UNSET, C.TIME_UNSET};
    final long[] bufferedPosition = {C.TIME_UNSET, C.TIME_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .waitForPlaybackState(Player.STATE_BUFFERING)
            .playUntilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 150)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                    currentPosition[0] = player.getCurrentPosition();
                    bufferedPosition[0] = player.getBufferedPosition();
                    player.clearMediaItems();
                    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
                    currentPosition[1] = player.getCurrentPosition();
                    bufferedPosition[1] = player.getBufferedPosition();
                    maskingPlaybackState[0] = player.getPlaybackState();
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .initialSeek(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET)
                .setMediaSources(new FakeMediaSource(), new FakeMediaSource())
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertArrayEquals(new int[] {1, 0}, currentMediaItemIndices);
    assertThat(currentPosition[0]).isAtLeast(150);
    assertThat(currentPosition[1]).isEqualTo(0);
    assertThat(bufferedPosition[0]).isAtLeast(150);
    assertThat(bufferedPosition[1]).isEqualTo(0);
    assertArrayEquals(new int[] {1, 0}, currentMediaItemIndices);
    assertArrayEquals(new int[] {Player.STATE_ENDED}, maskingPlaybackState);
  }

  @Test
  public void clearMediaItems_unprepared_correctMaskingMediaItemIndex_notEnded() throws Exception {
    final int[] currentMediaItemIndices = {C.INDEX_UNSET, C.INDEX_UNSET};
    final int[] currentStates = {C.INDEX_UNSET, C.INDEX_UNSET, C.INDEX_UNSET};
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            // Wait for initial seek to be fully handled by internal player.
            .waitForPositionDiscontinuity()
            .waitForPendingPlayerCommands()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    currentMediaItemIndices[0] = player.getCurrentMediaItemIndex();
                    currentStates[0] = player.getPlaybackState();
                    player.clearMediaItems();
                    currentMediaItemIndices[1] = player.getCurrentMediaItemIndex();
                    currentStates[1] = player.getPlaybackState();
                  }
                })
            .prepare()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    // Transitions to ended when prepared with zero media items.
                    currentStates[2] = player.getPlaybackState();
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .initialSeek(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET)
                .setMediaSources(new FakeMediaSource(), new FakeMediaSource())
                .setActionSchedule(actionSchedule))
        .build()
        .start(/* doPrepare= */ false)
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);
    assertArrayEquals(
        new int[] {Player.STATE_IDLE, Player.STATE_IDLE, Player.STATE_ENDED}, currentStates);
    assertArrayEquals(new int[] {1, 0}, currentMediaItemIndices);
  }

  @Test
  public void errorThrownDuringPlaylistUpdate_keepsConsistentPlayerState() {
    FakeMediaSource source1 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaSource source2 =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT);
    AtomicInteger audioRendererEnableCount = new AtomicInteger(0);
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
              throws ExoPlaybackException {
            if (audioRendererEnableCount.incrementAndGet() == 2) {
              // Fail when enabling the renderer for the second time during the playlist update.
              throw createRendererException(
                  new IllegalStateException(),
                  ExoPlayerTestRunner.AUDIO_FORMAT,
                  PlaybackException.ERROR_CODE_UNSPECIFIED);
            }
          }
        };
    AtomicReference<Timeline> timelineAfterError = new AtomicReference<>();
    AtomicReference<Tracks> trackInfosAfterError = new AtomicReference<>();
    AtomicInteger mediaItemIndexAfterError = new AtomicInteger();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    player.addAnalyticsListener(
                        new AnalyticsListener() {
                          @Override
                          public void onPlayerError(EventTime eventTime, PlaybackException error) {
                            timelineAfterError.set(player.getCurrentTimeline());
                            trackInfosAfterError.set(player.getCurrentTracks());
                            mediaItemIndexAfterError.set(player.getCurrentMediaItemIndex());
                          }
                        });
                  }
                })
            .pause()
            // Wait until fully buffered so that the new renderer can be enabled immediately.
            .waitForIsLoading(true)
            .waitForIsLoading(false)
            .removeMediaItem(0)
            .build();
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(source1, source2)
                    .setActionSchedule(actionSchedule)
                    .setRenderers(videoRenderer, audioRenderer))
            .build();

    assertThrows(
        ExoPlaybackException.class,
        () ->
            testRunner
                .start(/* doPrepare= */ true)
                .blockUntilActionScheduleFinished(TIMEOUT_MS)
                .blockUntilEnded(TIMEOUT_MS));

    assertThat(timelineAfterError.get().getWindowCount()).isEqualTo(1);
    assertThat(mediaItemIndexAfterError.get()).isEqualTo(0);
    assertThat(trackInfosAfterError.get().getGroups()).hasSize(1);
    assertThat(trackInfosAfterError.get().getGroups().get(0).getTrackFormat(0))
        .isEqualTo(ExoPlayerTestRunner.AUDIO_FORMAT);
    assertThat(trackInfosAfterError.get().isTypeSelected(C.TRACK_TYPE_VIDEO)).isFalse();
    assertThat(trackInfosAfterError.get().isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
  }

  @Test
  public void seekToCurrentPosition_inEndedState_switchesToBufferingStateAndContinuesPlayback()
      throws Exception {
    MediaSource mediaSource = new FakeMediaSource(new FakeTimeline(/* windowCount= */ 1));
    AtomicInteger mediaItemIndexAfterFinalEndedState = new AtomicInteger();
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_ENDED)
            .addMediaSources(mediaSource)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    player.seekTo(player.getCurrentPosition());
                  }
                })
            .waitForPlaybackState(Player.STATE_READY)
            .waitForPlaybackState(Player.STATE_ENDED)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    mediaItemIndexAfterFinalEndedState.set(player.getCurrentMediaItemIndex());
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setMediaSources(mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(mediaItemIndexAfterFinalEndedState.get()).isEqualTo(1);
  }

  @Test
  public void pauseAtEndOfMediaItems_pausesPlaybackBeforeTransitioningToTheNextItem()
      throws Exception {
    TimelineWindowDefinition timelineWindowDefinition =
        new TimelineWindowDefinition.Builder().build();
    MediaSource mediaSource = new FakeMediaSource(new FakeTimeline(timelineWindowDefinition));
    AtomicInteger playbackStateAfterPause = new AtomicInteger(C.INDEX_UNSET);
    AtomicLong positionAfterPause = new AtomicLong(C.TIME_UNSET);
    AtomicInteger mediaItemIndexAfterPause = new AtomicInteger(C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlayWhenReady(true)
            .waitForPlayWhenReady(false)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    playbackStateAfterPause.set(player.getPlaybackState());
                    mediaItemIndexAfterPause.set(player.getCurrentMediaItemIndex());
                    positionAfterPause.set(player.getContentPosition());
                  }
                })
            .play()
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setPauseAtEndOfMediaItems(true)
                .setMediaSources(mediaSource, mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(playbackStateAfterPause.get()).isEqualTo(Player.STATE_READY);
    assertThat(mediaItemIndexAfterPause.get()).isEqualTo(0);
    assertThat(positionAfterPause.get()).isEqualTo(10_000);
  }

  @Test
  public void pauseAtEndOfMediaItems_pausesPlaybackWhenEnded() throws Exception {
    TimelineWindowDefinition timelineWindowDefinition =
        new TimelineWindowDefinition.Builder().build();
    MediaSource mediaSource = new FakeMediaSource(new FakeTimeline(timelineWindowDefinition));
    AtomicInteger playbackStateAfterPause = new AtomicInteger(C.INDEX_UNSET);
    AtomicLong positionAfterPause = new AtomicLong(C.TIME_UNSET);
    AtomicInteger mediaItemIndexAfterPause = new AtomicInteger(C.INDEX_UNSET);
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlayWhenReady(true)
            .waitForPlayWhenReady(false)
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    playbackStateAfterPause.set(player.getPlaybackState());
                    mediaItemIndexAfterPause.set(player.getCurrentMediaItemIndex());
                    positionAfterPause.set(player.getContentPosition());
                  }
                })
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setPauseAtEndOfMediaItems(true)
                .setMediaSources(mediaSource)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(playbackStateAfterPause.get()).isEqualTo(Player.STATE_ENDED);
    assertThat(mediaItemIndexAfterPause.get()).isEqualTo(0);
    assertThat(positionAfterPause.get()).isEqualTo(10_000);
  }

  @Test
  public void pauseAtEndOfMediaItems_withShortLastPeriod_pausesBeforeNextItem() throws Exception {
    Format secondItemFormat =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("second-item").build();
    AtomicBoolean readSecondItemFormat = new AtomicBoolean();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onFormatChanged(Format format) {
            if (format.equals(secondItemFormat)) {
              readSecondItemFormat.set(true);
            }
          }
        };
    MediaSource firstItemSource =
        new ConcatenatingMediaSource2.Builder()
            .add(
                new FakeMediaSource.Builder()
                    .setTimeline(
                        new FakeTimeline(
                            new TimelineWindowDefinition.Builder()
                                .setDurationUs(2_000_000)
                                .setWindowPositionInFirstPeriodUs(0)
                                .build()))
                    .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
                    .setTrackDataFactory((format, mediaPeriodId) ->
                        ImmutableList.of(
                            format(format),
                            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                            oneByteSample(/* timeUs= */ 1_800_000, C.BUFFER_FLAG_KEY_FRAME),
                            END_OF_STREAM_ITEM))
                    .build())
            .add(
                new FakeMediaSource(
                    new FakeTimeline(
                        new TimelineWindowDefinition.Builder().setDurationUs(100_000).build()),
                    ExoPlayerTestRunner.VIDEO_FORMAT))
            .build();
    MediaSource secondItemSource =
        new FakeMediaSource.Builder()
            .setTimeline(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setDurationUs(2_000_000)
                        .setWindowPositionInFirstPeriodUs(0)
                        .build()))
            .setFormats(secondItemFormat)
            .setTrackDataFactory((format, mediaPeriodId) ->
                ImmutableList.of(
                    format(format),
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 1_500_000, C.BUFFER_FLAG_KEY_FRAME),
                    END_OF_STREAM_ITEM))
            .build();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setPauseAtEndOfMediaItems(true);
    player.setMediaSources(ImmutableList.of(firstItemSource, secondItemSource));

    player.prepare();
    player.play();
    advance(player).untilPlayWhenReadyIs(false);
    @Player.State int playbackStateAtPause = player.getPlaybackState();
    int mediaItemIndexAtPause = player.getCurrentMediaItemIndex();
    long contentPositionAtPauseMs = player.getContentPosition();
    boolean readSecondItemBeforeResume = readSecondItemFormat.get();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    int mediaItemIndexAtEnd = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(playbackStateAtPause).isEqualTo(Player.STATE_READY);
    assertThat(mediaItemIndexAtPause).isEqualTo(0);
    assertThat(contentPositionAtPauseMs).isEqualTo(2_100);
    assertThat(readSecondItemBeforeResume).isFalse();
    assertThat(readSecondItemFormat.get()).isTrue();
    assertThat(mediaItemIndexAtEnd).isEqualTo(1);
    verify(listener, times(2))
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM);
  }

  @Test
  public void
      setPauseAtEndOfMediaItems_enabledWhileReadingAfterShortLastPeriod_pausesBeforeNextItem()
          throws Exception {
    Format secondItemFormat =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("second-item").build();
    AtomicBoolean readSecondItemFormat = new AtomicBoolean();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onFormatChanged(Format format) {
            if (format.equals(secondItemFormat)) {
              readSecondItemFormat.set(true);
            }
          }
        };
    MediaSource firstItemSource =
        new ConcatenatingMediaSource2.Builder()
            .add(
                new FakeMediaSource.Builder()
                    .setTimeline(
                        new FakeTimeline(
                            new TimelineWindowDefinition.Builder()
                                .setDurationUs(2_000_000)
                                .setWindowPositionInFirstPeriodUs(0)
                                .build()))
                    .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
                    .setTrackDataFactory((format, mediaPeriodId) ->
                        ImmutableList.of(
                            format(format),
                            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                            oneByteSample(/* timeUs= */ 1_800_000, C.BUFFER_FLAG_KEY_FRAME),
                            END_OF_STREAM_ITEM))
                    .build())
            .add(
                new FakeMediaSource(
                    new FakeTimeline(
                        new TimelineWindowDefinition.Builder().setDurationUs(100_000).build()),
                    ExoPlayerTestRunner.VIDEO_FORMAT))
            .build();
    MediaSource secondItemSource =
        new FakeMediaSource.Builder()
            .setTimeline(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setDurationUs(2_000_000)
                        .setWindowPositionInFirstPeriodUs(0)
                        .build()))
            .setFormats(secondItemFormat)
            .setTrackDataFactory((format, mediaPeriodId) ->
                ImmutableList.of(
                    format(format),
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 1_500_000, C.BUFFER_FLAG_KEY_FRAME),
                    END_OF_STREAM_ITEM))
            .build();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSources(ImmutableList.of(firstItemSource, secondItemSource));

    player.prepare();
    player.play();
    // Wait until the renderer has already read past the short last period into the second item
    // while playback is still in the first period of the first item.
    advance(player).untilBackgroundThreadCondition(readSecondItemFormat::get);
    long positionWhenEnabledMs = player.getContentPosition();
    player.setPauseAtEndOfMediaItems(true);
    advance(player).untilPlayWhenReadyIs(false);
    @Player.State int playbackStateAtPause = player.getPlaybackState();
    int mediaItemIndexAtPause = player.getCurrentMediaItemIndex();
    long contentPositionAtPauseMs = player.getContentPosition();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    int mediaItemIndexAtEnd = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(positionWhenEnabledMs).isLessThan(2_000);
    assertThat(playbackStateAtPause).isEqualTo(Player.STATE_READY);
    assertThat(mediaItemIndexAtPause).isEqualTo(0);
    assertThat(contentPositionAtPauseMs).isEqualTo(2_100);
    assertThat(mediaItemIndexAtEnd).isEqualTo(1);
    verify(listener, times(2))
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM);
  }

  @Test
  public void
      pauseAtEndOfMediaItems_withShortSecondItem_pausesBeforeSecondItemAndDoesNotReadThirdItem()
          throws Exception {
    Format secondItemFormat =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("second-item").build();
    Format thirdItemFormat =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("third-item").build();
    AtomicBoolean readSecondItemFormat = new AtomicBoolean();
    AtomicBoolean readThirdItemFormat = new AtomicBoolean();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onFormatChanged(Format format) {
            if (format.equals(secondItemFormat)) {
              readSecondItemFormat.set(true);
            } else if (format.equals(thirdItemFormat)) {
              readThirdItemFormat.set(true);
            }
          }
        };
    MediaSource firstItemSource =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build()),
            ExoPlayerTestRunner.VIDEO_FORMAT);
    MediaSource secondItemSource =
        new FakeMediaSource(
            new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build()),
            secondItemFormat);
    MediaSource thirdItemSource =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build()),
            thirdItemFormat);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer))
            .build();
    player.setPauseAtEndOfMediaItems(true);
    player.setMediaSources(ImmutableList.of(firstItemSource, secondItemSource, thirdItemSource));

    player.prepare();
    player.play();
    advance(player).untilPlayWhenReadyIs(false);
    int mediaItemIndexAtFirstPause = player.getCurrentMediaItemIndex();
    // While paused at the end of the first item, allow the reading period to advance into the
    // short second item and finish reading it.
    advance(player).untilBackgroundThreadCondition(readSecondItemFormat::get);
    advance(player).untilBackgroundThreadCondition(videoRenderer::hasReadStreamToEnd);
    boolean readThirdItemDuringFirstPause = readThirdItemFormat.get();
    player.play();
    advance(player).untilPlayWhenReadyIs(false);
    int mediaItemIndexAtSecondPause = player.getCurrentMediaItemIndex();
    long contentPositionAtSecondPauseMs = player.getContentPosition();
    boolean readThirdItemAtSecondPause = readThirdItemFormat.get();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    int mediaItemIndexAtEnd = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(mediaItemIndexAtFirstPause).isEqualTo(0);
    assertThat(readThirdItemDuringFirstPause).isFalse();
    assertThat(mediaItemIndexAtSecondPause).isEqualTo(1);
    assertThat(contentPositionAtSecondPauseMs).isEqualTo(100);
    assertThat(readThirdItemAtSecondPause).isFalse();
    assertThat(readThirdItemFormat.get()).isTrue();
    assertThat(mediaItemIndexAtEnd).isEqualTo(2);
  }

  @Test
  public void setPauseAtEndOfMediaItems_disabledWhileReadingShortLastPeriod_doesNotPause()
      throws Exception {
    Format lastPeriodFormat =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("last-period").build();
    AtomicBoolean readLastPeriodFormat = new AtomicBoolean();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onFormatChanged(Format format) {
            if (format.equals(lastPeriodFormat)) {
              readLastPeriodFormat.set(true);
            }
          }
        };
    MediaSource firstItemSource =
        new ConcatenatingMediaSource2.Builder()
            .add(
                new FakeMediaSource.Builder()
                    .setTimeline(
                        new FakeTimeline(
                            new TimelineWindowDefinition.Builder()
                                .setDurationUs(2_000_000)
                                .setWindowPositionInFirstPeriodUs(0)
                                .build()))
                    .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
                    .setTrackDataFactory((format, mediaPeriodId) ->
                        ImmutableList.of(
                            format(format),
                            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                            oneByteSample(/* timeUs= */ 1_800_000, C.BUFFER_FLAG_KEY_FRAME),
                            END_OF_STREAM_ITEM))
                    .build())
            .add(
                new FakeMediaSource(
                    new FakeTimeline(
                        new TimelineWindowDefinition.Builder().setDurationUs(100_000).build()),
                    lastPeriodFormat))
            .build();
    MediaSource secondItemSource =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder().setDurationUs(2_000_000).build()),
            ExoPlayerTestRunner.VIDEO_FORMAT);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setPauseAtEndOfMediaItems(true);
    player.setMediaSources(ImmutableList.of(firstItemSource, secondItemSource));

    player.prepare();
    player.play();
    // Wait until the renderer has finished reading the short last period (and marked it final)
    // while playback is still in the first period.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> readLastPeriodFormat.get() && videoRenderer.isCurrentStreamFinal());
    long positionWhenDisabledMs = player.getContentPosition();
    player.setPauseAtEndOfMediaItems(false);
    advance(player).untilState(Player.STATE_ENDED);
    int mediaItemIndexAtEnd = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(positionWhenDisabledMs).isLessThan(2_000);
    assertThat(mediaItemIndexAtEnd).isEqualTo(1);
    verify(listener, never())
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM);
  }

  @Test
  public void loading_withLargeAllocationCausingOom_playsRemainingMediaAndThenThrows() {
    Loader.Loadable loadable =
        new Loader.Loadable() {
          @SuppressWarnings("UnusedVariable")
          @Override
          public void load() throws IOException {
            @SuppressWarnings("unused") // This test needs the allocation to cause an OOM.
            byte[] largeBuffer = new byte[Integer.MAX_VALUE];
          }

          @Override
          public void cancelLoad() {}
        };
    // Create 3 samples without end of stream signal to test that all 3 samples are
    // still played before the sample stream exception is thrown.
    FakeSampleStreamItem sample =
        oneByteSample(
            TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
            C.BUFFER_FLAG_KEY_FRAME);
    FakeMediaPeriod.TrackDataFactory threeSamplesWithoutEos =
        (format, mediaPeriodId) -> ImmutableList.of(sample, sample, sample);
    MediaSource largeBufferAllocatingMediaSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                threeSamplesWithoutEos,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              private final Loader loader = new Loader("ExoPlayerTest");

              @Override
              public boolean continueLoading(LoadingInfo loadingInfo) {
                boolean progressMade = super.continueLoading(loadingInfo);
                if (progressMade && !loader.isLoading()) {
                  loader.startLoading(
                      loadable, new FakeLoaderCallback(), /* defaultMinRetryCount= */ 1);
                }
                return true;
              }

              @Override
              protected FakeSampleStream createSampleStream(
                  Allocator allocator,
                  MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  Format initialFormat,
                  List<FakeSampleStreamItem> fakeSampleStreamItems) {
                return new FakeSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    fakeSampleStreamItems) {
                  @Override
                  public void maybeThrowError() throws IOException {
                    loader.maybeThrowError();
                  }
                };
              }
            };
          }
        };
    FakeRenderer renderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    ExoPlayerTestRunner testRunner =
        parameterizeExoPlayerTestRunnerBuilder(
                new ExoPlayerTestRunner.Builder(context)
                    .setMediaSources(largeBufferAllocatingMediaSource)
                    .setRenderers(renderer))
            .build();

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class, () -> testRunner.start().blockUntilEnded(TIMEOUT_MS));
    assertThat(exception.type).isEqualTo(ExoPlaybackException.TYPE_SOURCE);
    assertThat(exception.getSourceException()).isInstanceOf(Loader.UnexpectedLoaderException.class);
    assertThat(exception.getSourceException().getCause()).isInstanceOf(OutOfMemoryError.class);

    assertThat(renderer.sampleBufferReadCount).isEqualTo(3);
  }

  @Test
  public void seekTo_withEmptyTimeline_emitsPositionDiscontinuityEvent() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);

    player.seekTo(/* positionMs= */ 2_000L);

    verify(mockListener).onPositionDiscontinuity(any(), any(), eq(DISCONTINUITY_REASON_SEEK));
    player.release();
  }

  @Test
  public void seekTo_whileReady_callsOnIsPlayingChanged() throws Exception {
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .waitForPlaybackState(Player.STATE_READY)
            .seek(/* positionMs= */ 0)
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    List<Boolean> onIsPlayingChanges = new ArrayList<>();
    Player.Listener playerListener =
        new Player.Listener() {
          @Override
          public void onIsPlayingChanged(boolean isPlaying) {
            onIsPlayingChanges.add(isPlaying);
          }
        };
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context)
                .setPlayerListener(playerListener)
                .setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(onIsPlayingChanges).containsExactly(true, false, true, false).inOrder();
  }

  @Test
  public void multipleListenersAndMultipleCallbacks_callbacksAreOrderedByType() throws Exception {
    String playWhenReadyChange1 = "playWhenReadyChange1";
    String playWhenReadyChange2 = "playWhenReadyChange2";
    String isPlayingChange1 = "isPlayingChange1";
    String isPlayingChange2 = "isPlayingChange2";
    ArrayList<String> events = new ArrayList<>();
    Player.Listener playerListener1 =
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @PlayWhenReadyChangeReason int reason) {
            events.add(playWhenReadyChange1);
          }

          @Override
          public void onIsPlayingChanged(boolean isPlaying) {
            events.add(isPlayingChange1);
          }
        };
    Player.Listener playerListener2 =
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @PlayWhenReadyChangeReason int reason) {
            events.add(playWhenReadyChange2);
          }

          @Override
          public void onIsPlayingChanged(boolean isPlaying) {
            events.add(isPlayingChange2);
          }
        };
    ActionSchedule actionSchedule =
        new ActionSchedule.Builder(TAG)
            .pause()
            .executeRunnable(
                new PlayerRunnable() {
                  @Override
                  public void run(ExoPlayer player) {
                    player.addListener(playerListener1);
                    player.addListener(playerListener2);
                  }
                })
            .waitForPlaybackState(Player.STATE_READY)
            .play()
            .waitForPlaybackState(Player.STATE_ENDED)
            .build();
    parameterizeExoPlayerTestRunnerBuilder(
            new ExoPlayerTestRunner.Builder(context).setActionSchedule(actionSchedule))
        .build()
        .start()
        .blockUntilActionScheduleFinished(TIMEOUT_MS)
        .blockUntilEnded(TIMEOUT_MS);

    assertThat(events)
        .containsExactly(
            playWhenReadyChange1,
            playWhenReadyChange2,
            isPlayingChange1,
            isPlayingChange2,
            isPlayingChange1,
            isPlayingChange2)
        .inOrder();
  }

  /**
   * This tests that renderer offsets and buffer times in the renderer are set correctly even when
   * the sources have a window-to-period offset and a non-zero default start position. The start
   * offset of the first source is also updated during preparation to make sure the player adapts
   * everything accordingly.
   */
  @Test
  public void
      playlistWithMediaWithStartOffsets_andStartOffsetChangesDuringPreparation_appliesCorrectRenderingOffsetToAllPeriods()
          throws Exception {
    List<Long> rendererStreamOffsetsUs = new ArrayList<>();
    List<Long> firstBufferTimesUsWithOffset = new ArrayList<>();
    FakeRenderer renderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          boolean pendingFirstBufferTime = false;

          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId) {
            rendererStreamOffsetsUs.add(offsetUs);
            pendingFirstBufferTime = true;
          }

          @Override
          protected boolean shouldProcessBuffer(long bufferTimeUs, long playbackPositionUs) {
            if (pendingFirstBufferTime) {
              firstBufferTimesUsWithOffset.add(bufferTimeUs);
              pendingFirstBufferTime = false;
            }
            return super.shouldProcessBuffer(bufferTimeUs, playbackPositionUs);
          }
        };
    Timeline timelineWithOffsets =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setUid(new Object())
                .setDefaultPositionUs(4_567_890)
                .setWindowPositionInFirstPeriodUs(1_234_567)
                .build());
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setRenderers(renderer))
            .build();
    long firstSampleTimeUs = 4_567_890 + 1_234_567;
    FakeMediaSource firstMediaSource =
        new FakeMediaSource.Builder()
            .setTrackDataFactory((unusedFormat, unusedMediaPeriodId) ->
                ImmutableList.of(
                    oneByteSample(firstSampleTimeUs, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM))
            .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
            .build();
    FakeMediaSource secondMediaSource =
        new FakeMediaSource.Builder()
            .setTimeline(timelineWithOffsets)
            .setTrackDataFactory((unusedFormat, unusedMediaPeriodId) ->
                ImmutableList.of(
                    oneByteSample(firstSampleTimeUs, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM))
            .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
            .build();
    player.setMediaSources(ImmutableList.of(firstMediaSource, secondMediaSource));

    // Start playback and wait until player is idly waiting for an update of the first source.
    player.prepare();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    // Update media with a non-zero default start position and window offset.
    firstMediaSource.setNewSourceInfo(timelineWithOffsets);
    // Wait until player transitions to second source (which also has non-zero offsets).
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    player.release();

    assertThat(rendererStreamOffsetsUs).hasSize(2);
    assertThat(firstBufferTimesUsWithOffset).hasSize(2);
    // Assert that the offsets and buffer times match the expected sample time.
    assertThat(firstBufferTimesUsWithOffset.get(0))
        .isEqualTo(rendererStreamOffsetsUs.get(0) + firstSampleTimeUs);
    assertThat(firstBufferTimesUsWithOffset.get(1))
        .isEqualTo(rendererStreamOffsetsUs.get(1) + firstSampleTimeUs);
    // Assert that the second source continues rendering seamlessly at the point where the first one
    // ended.
    long periodDurationUs =
        timelineWithOffsets.getPeriod(/* periodIndex= */ 0, new Timeline.Period()).durationUs;
    assertThat(firstBufferTimesUsWithOffset.get(1))
        .isEqualTo(rendererStreamOffsetsUs.get(0) + periodDurationUs);
  }

  @Test
  public void mediaItemOfSources_correctInTimelineWindows() throws Exception {
    TimelineWindowDefinition window1 =
        new TimelineWindowDefinition.Builder()
            .setUid(1)
            .setDurationUs(100_000)
            .setWindowPositionInFirstPeriodUs(0)
            .setMediaItem(MediaItem.fromUri("http://foo.bar/fake1"))
            .build();
    FakeMediaSource fakeMediaSource1 = new FakeMediaSource(new FakeTimeline(window1));
    TimelineWindowDefinition window2 =
        window1
            .buildUpon()
            .setUid(2)
            .setMediaItem(MediaItem.fromUri("http://foo.bar/fake2"))
            .build();
    FakeMediaSource fakeMediaSource2 = new FakeMediaSource(new FakeTimeline(window2));
    TimelineWindowDefinition window3 =
        window1
            .buildUpon()
            .setUid(3)
            .setMediaItem(MediaItem.fromUri("http://foo.bar/fake3"))
            .build();
    FakeMediaSource fakeMediaSource3 = new FakeMediaSource(new FakeTimeline(window3));
    List<MediaItem> currentMediaItems = new ArrayList<>();
    List<MediaItem> mediaItemsInTimeline = new ArrayList<>();
    Player.Listener playerListener =
        new Player.Listener() {
          @Override
          public void onTimelineChanged(Timeline timeline, int reason) {
            if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
              return;
            }
            Window window = new Window();
            for (int i = 0; i < timeline.getWindowCount(); i++) {
              mediaItemsInTimeline.add(timeline.getWindow(i, window).mediaItem);
            }
          }

          @Override
          public void onPositionDiscontinuity(
              PositionInfo oldPosition,
              PositionInfo newPosition,
              @Player.DiscontinuityReason int reason) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK
                || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
              currentMediaItems.add(newPosition.mediaItem);
            }
          }
        };
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.addListener(playerListener);

    player.setMediaSources(ImmutableList.of(fakeMediaSource1, fakeMediaSource2, fakeMediaSource3));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.seekTo(0);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(currentMediaItems.get(0).localConfiguration.uri.toString())
        .isEqualTo("http://foo.bar/fake1");
    assertThat(currentMediaItems.get(1).localConfiguration.uri.toString())
        .isEqualTo("http://foo.bar/fake2");
    assertThat(currentMediaItems.get(2).localConfiguration.uri.toString())
        .isEqualTo("http://foo.bar/fake3");
    assertThat(mediaItemsInTimeline).containsExactlyElementsIn(currentMediaItems);
  }

  @Test
  public void setMediaSource_notifiesMediaItemTransition() {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });

    player.setMediaSource(mediaSource);

    assertThat(reportedMediaItems).containsExactly(mediaSource.getMediaItem());
    assertThat(reportedTransitionReasons)
        .containsExactly(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    player.release();
  }

  @Test
  public void setMediaSource_replaceWithSameMediaItem_notifiesMediaItemTransition()
      throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });

    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.setMediaSource(mediaSource);

    assertThat(reportedMediaItems)
        .containsExactly(mediaSource.getMediaItem(), mediaSource.getMediaItem());
    assertThat(reportedTransitionReasons)
        .containsExactly(
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    player.release();
  }

  @Test
  public void automaticWindowTransition_notifiesMediaItemTransition() throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource1 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    MediaSource mediaSource2 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();

    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(reportedMediaItems)
        .containsExactly(mediaSource1.getMediaItem(), mediaSource2.getMediaItem())
        .inOrder();
    assertThat(reportedTransitionReasons)
        .containsExactly(
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        .inOrder();
    player.release();
  }

  @Test
  public void clearMediaItems_notifiesMediaItemTransition() throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource1 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    MediaSource mediaSource2 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);

    player.clearMediaItems();

    assertThat(reportedMediaItems)
        .containsExactly(mediaSource1.getMediaItem(), mediaSource2.getMediaItem(), null)
        .inOrder();
    assertThat(reportedTransitionReasons)
        .containsExactly(
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        .inOrder();
    player.release();
  }

  @Test
  public void seekTo_otherWindow_notifiesMediaItemTransition() throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource1 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    MediaSource mediaSource2 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 2000);

    assertThat(reportedMediaItems)
        .containsExactly(mediaSource1.getMediaItem(), mediaSource2.getMediaItem())
        .inOrder();
    assertThat(reportedTransitionReasons)
        .containsExactly(
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        .inOrder();
    player.release();
  }

  @Test
  public void seekTo_sameWindow_doesNotNotifyMediaItemTransition() throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource1 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    MediaSource mediaSource2 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 2000);

    assertThat(reportedMediaItems).containsExactly(mediaSource1.getMediaItem()).inOrder();
    assertThat(reportedTransitionReasons)
        .containsExactly(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        .inOrder();
    player.release();
  }

  @Test
  public void seekToNextPrevious_singleItemRepeat_notifiesMediaItemTransition() throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.setRepeatMode(Player.REPEAT_MODE_ALL);
    player.seekToNextMediaItem();
    player.seekToPreviousMediaItem();
    player.release();

    MediaItem expectedMediaItem = mediaSource.getMediaItem();
    assertThat(reportedMediaItems)
        .containsExactly(expectedMediaItem, expectedMediaItem, expectedMediaItem);
    assertThat(reportedTransitionReasons)
        .containsExactly(
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK);
  }

  @Test
  public void repeat_notifiesMediaItemTransition() throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource1 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    MediaSource mediaSource2 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();

    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(reportedMediaItems)
        .containsExactly(
            mediaSource1.getMediaItem(),
            mediaSource1.getMediaItem(),
            mediaSource1.getMediaItem(),
            mediaSource2.getMediaItem())
        .inOrder();
    assertThat(reportedTransitionReasons)
        .containsExactly(
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        .inOrder();
    player.release();
  }

  @Test
  public void stop_doesNotNotifyMediaItemTransition() throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    MediaSource mediaSource1 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    MediaSource mediaSource2 = FakeMediaSource.createWithWindowId(/* windowId= */ new Object());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.stop();

    assertThat(reportedMediaItems).containsExactly(mediaSource1.getMediaItem()).inOrder();
    assertThat(reportedTransitionReasons)
        .containsExactly(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        .inOrder();
    player.release();
  }

  @Test
  public void timelineRefresh_withModifiedMediaItem_doesNotNotifyMediaItemTransition()
      throws Exception {
    List<MediaItem> reportedMediaItems = new ArrayList<>();
    List<Integer> reportedTransitionReasons = new ArrayList<>();
    List<Timeline> reportedTimelines = new ArrayList<>();
    MediaItem initialMediaItem = FAKE_MEDIA_ITEM.buildUpon().setTag(0).build();
    TimelineWindowDefinition initialWindow =
        new TimelineWindowDefinition.Builder()
            .setWindowPositionInFirstPeriodUs(0)
            .setMediaItem(initialMediaItem)
            .build();
    TimelineWindowDefinition secondWindow =
        initialWindow
            .buildUpon()
            .setMediaItem(initialMediaItem.buildUpon().setTag(1).build())
            .build();
    FakeTimeline timeline = new FakeTimeline(initialWindow);
    FakeTimeline newTimeline = new FakeTimeline(secondWindow);
    FakeMediaSource mediaSource = new FakeMediaSource(timeline);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(Timeline timeline, int reason) {
            reportedTimelines.add(timeline);
          }

          @Override
          public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
            reportedMediaItems.add(mediaItem);
            reportedTransitionReasons.add(reason);
          }
        });
    player.setMediaSource(mediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    mediaSource.setNewSourceInfo(newTimeline);
    advance(player).untilState(Player.STATE_ENDED);

    assertTimelinesSame(
        reportedTimelines, ImmutableList.of(placeholderTimeline, timeline, newTimeline));
    assertThat(reportedMediaItems).containsExactly(initialMediaItem).inOrder();
    assertThat(reportedTransitionReasons)
        .containsExactly(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        .inOrder();
    player.release();
  }

  @Test
  public void isCommandAvailable_isTrueForAvailableCommands() {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));

    assertThat(player.isCommandAvailable(COMMAND_PLAY_PAUSE)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_PREPARE)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_STOP)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_DEFAULT_POSITION)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_NEXT)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_MEDIA_ITEM)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_BACK)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_FORWARD)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SET_SPEED_AND_PITCH)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_SHUFFLE_MODE)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_REPEAT_MODE)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_GET_TIMELINE)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_GET_METADATA)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_PLAYLIST_METADATA)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_MEDIA_ITEM)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_GET_AUDIO_ATTRIBUTES)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_AUDIO_ATTRIBUTES)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_GET_VOLUME)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_VOLUME)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_VIDEO_SURFACE)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_GET_TEXT)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_TRACK_SELECTION_PARAMETERS)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_GET_TRACKS)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_RELEASE)).isTrue();

    player.release();
  }

  @SuppressWarnings("deprecation") // Checking old volume commands
  @Test
  public void isCommandAvailable_withDeviceVolumeControlEnabled_isTrueForDeviceVolumeCommands() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setDeviceVolumeControlEnabled(true))
            .build();

    assertThat(player.isCommandAvailable(COMMAND_GET_DEVICE_VOLUME)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_DEVICE_VOLUME)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)).isTrue();
    assertThat(player.isCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)).isTrue();

    player.release();
  }

  @SuppressWarnings("deprecation") // Checking old volume commands
  @Test
  public void
      isCommandAvailable_withoutDeviceVolumeControlEnabled_isFalseForDeviceVolumeCommands() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setDeviceVolumeControlEnabled(false))
            .build();

    assertThat(player.isCommandAvailable(COMMAND_GET_DEVICE_VOLUME)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SET_DEVICE_VOLUME)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)).isFalse();

    player.release();
  }

  @Test
  public void isCommandAvailable_duringAd_isFalseForSeekCommands() throws Exception {
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(/* adsId= */ new Object(), /* adGroupTimesUs...= */ 0)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://google.com/ad"))
            .withAdDurationsUs(/* adDurationUs= */ new long[][] {{Util.msToUs(4_000)}});
    Timeline adTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState))
                .build());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.addMediaSources(
        ImmutableList.of(
            new FakeMediaSource(), new FakeMediaSource(adTimeline), new FakeMediaSource()));
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    assertThat(player.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_NEXT)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_MEDIA_ITEM)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_BACK)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_FORWARD)).isFalse();

    player.release();
  }

  @Test
  public void isCommandAvailable_duringUnseekableItem_isFalseForSeekInCurrentCommands()
      throws Exception {
    Timeline timelineWithUnseekableWindow =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setSeekable(false).build());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.addMediaSource(new FakeMediaSource(timelineWithUnseekableWindow));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    assertThat(player.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_BACK)).isFalse();
    assertThat(player.isCommandAvailable(COMMAND_SEEK_FORWARD)).isFalse();

    player.release();
  }

  @Test
  public void isCommandAvailable_duringUnseekableLiveItem_isFalseForSeekToPrevious()
      throws Exception {
    Timeline timelineWithUnseekableLiveWindow =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setSeekable(false)
                .setDynamic(true)
                .setLive(true)
                .setDefaultPositionUs(10_000_000)
                .setDurationUs(C.TIME_UNSET)
                .build());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.addMediaSource(new FakeMediaSource(timelineWithUnseekableLiveWindow));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS)).isFalse();

    player.release();
  }

  @Test
  public void
      isCommandAvailable_duringUnseekableLiveItemWithPreviousWindow_isTrueForSeekToPrevious()
          throws Exception {
    Timeline timelineWithUnseekableLiveWindow =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().build(),
            new TimelineWindowDefinition.Builder()
                .setSeekable(false)
                .setDynamic(true)
                .setLive(true)
                .setDurationUs(C.TIME_UNSET)
                .setDefaultPositionUs(10_000_000)
                .build());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.addMediaSource(new FakeMediaSource(timelineWithUnseekableLiveWindow));
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS)).isTrue();

    player.release();
  }

  @Test
  public void isCommandAvailable_duringLiveItem_isTrueForSeekToNext() throws Exception {
    Timeline timelineWithLiveWindow =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setLive(true)
                .setDurationUs(C.TIME_UNSET)
                .setDefaultPositionUs(10_000_000)
                .build());
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();

    player.addMediaSource(new FakeMediaSource(timelineWithLiveWindow));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    assertThat(player.isCommandAvailable(COMMAND_SEEK_TO_NEXT)).isTrue();

    player.release();
  }

  @Test
  public void seekTo_nextWindow_notifiesAvailableCommandsChanged() {
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Commands commandsWithSeekToPreviousAndNextWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSources(
        ImmutableList.of(
            new FakeMediaSource(),
            new FakeMediaSource(),
            new FakeMediaSource(),
            new FakeMediaSource()));
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousAndNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 0);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.seekTo(/* mediaItemIndex= */ 3, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void seekTo_previousWindow_notifiesAvailableCommandsChanged() {
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Commands commandsWithSeekToPreviousAndNextWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.seekTo(/* mediaItemIndex= */ 3, /* positionMs= */ 0);
    player.addMediaSources(
        ImmutableList.of(
            new FakeMediaSource(),
            new FakeMediaSource(),
            new FakeMediaSource(),
            new FakeMediaSource()));
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousAndNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void seekTo_sameWindow_doesNotNotifyAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSources(ImmutableList.of(new FakeMediaSource()));
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);

    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 200);
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 100);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void automaticWindowTransition_notifiesAvailableCommandsChanged() throws Exception {
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Commands commandsWithSeekInCurrentAndToNextWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_BACK,
            COMMAND_SEEK_FORWARD);
    Player.Commands commandsWithSeekInCurrentAndToPreviousWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_BACK,
            COMMAND_SEEK_FORWARD);
    Player.Commands commandsWithSeekAnywhere =
        createWithDefaultCommands(
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_BACK,
            COMMAND_SEEK_FORWARD);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSources(
        ImmutableList.of(
            new FakeMediaSource(),
            new FakeMediaSource(),
            new FakeMediaSource(),
            new FakeMediaSource()));
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekInCurrentAndToNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    play(player).untilMediaItemIndex(1);
    advance(player).untilPendingCommandsAreFullyHandled();
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekAnywhere);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());

    play(player).untilMediaItemIndex(2);
    advance(player).untilPendingCommandsAreFullyHandled();
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());

    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekInCurrentAndToPreviousWindow);
    verify(mockListener, times(4)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void addMediaSource_atTheEnd_notifiesAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSource(new FakeMediaSource());
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.addMediaSource(new FakeMediaSource());
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.addMediaSource(new FakeMediaSource());
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void addMediaSource_atTheStart_notifiesAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSource(new FakeMediaSource());
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.addMediaSource(/* index= */ 0, new FakeMediaSource());
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.addMediaSource(/* index= */ 0, new FakeMediaSource());
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void removeMediaItem_atTheEnd_notifiesAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Commands emptyTimelineCommands =
        createWithDefaultCommands(
            /* isTimelineEmpty= */ true, /* allowDeviceVolumeControl= */ false);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSources(
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource(), new FakeMediaSource()));
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.removeMediaItem(/* index= */ 2);
    verify(mockListener).onAvailableCommandsChanged(any());

    player.removeMediaItem(/* index= */ 1);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.removeMediaItem(/* index= */ 0);
    verify(mockListener).onAvailableCommandsChanged(emptyTimelineCommands);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void removeMediaItem_atTheStart_notifiesAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Commands emptyTimelineCommands =
        createWithDefaultCommands(
            /* isTimelineEmpty= */ true, /* allowDeviceVolumeControl= */ false);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 0);
    player.addMediaSources(
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource(), new FakeMediaSource()));
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.removeMediaItem(/* index= */ 0);
    verify(mockListener).onAvailableCommandsChanged(any());

    player.removeMediaItem(/* index= */ 0);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.removeMediaItem(/* index= */ 0);
    verify(mockListener).onAvailableCommandsChanged(emptyTimelineCommands);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void removeMediaItem_current_notifiesAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.removeMediaItem(/* index= */ 0);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void setRepeatMode_all_notifiesAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToPreviousAndNextWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSource(new FakeMediaSource());
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.setRepeatMode(Player.REPEAT_MODE_ALL);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousAndNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void setRepeatMode_one_doesNotNotifyAvailableCommandsChanged() {
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);

    player.addMediaSource(new FakeMediaSource());
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);

    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    verify(mockListener).onAvailableCommandsChanged(any());

    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void setShuffleModeEnabled_notifiesAvailableCommandsChanged() {
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Listener mockListener = mock(Player.Listener.class);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addListener(mockListener);
    MediaSource mediaSource =
        new ConcatenatingMediaSource(
            false,
            new FakeShuffleOrder(/* length= */ 2),
            new FakeMediaSource(),
            new FakeMediaSource());

    player.addMediaSource(mediaSource);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    player.setShuffleModeEnabled(true);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    player.release();
  }

  @Test
  public void
      mediaSourceMaybeThrowSourceInfoRefreshError_isNotThrownUntilPlaybackReachedFailingItem()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSource(new FakeMediaSource());
    player.addMediaSource(
        new FakeMediaSource(/* timeline= */ null) {
          @Override
          public void maybeThrowSourceInfoRefreshError() throws IOException {
            throw new IOException();
          }
        });

    player.prepare();
    player.play();
    ExoPlaybackException error = advance(player).untilPlayerError();

    Object period1Uid =
        player
            .getCurrentTimeline()
            .getPeriod(/* periodIndex= */ 1, new Timeline.Period(), /* setIds= */ true)
            .uid;
    assertThat(error.mediaPeriodId.periodUid).isEqualTo(period1Uid);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);

    player.release();
  }

  @Test
  public void mediaPeriodMaybeThrowPrepareError_isNotThrownUntilPlaybackReachedFailingItem()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Timeline timeline = new FakeTimeline();
    player.addMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.addMediaSource(
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                DrmSessionManager.DRM_UNSUPPORTED,
                drmEventDispatcher,
                /* deferOnPrepared= */ true) {
              @Override
              public void maybeThrowPrepareError() throws IOException {
                throw new IOException();
              }
            };
          }
        });

    player.prepare();
    player.play();
    ExoPlaybackException error = advance(player).untilPlayerError();

    Object period1Uid =
        player
            .getCurrentTimeline()
            .getPeriod(/* periodIndex= */ 1, new Timeline.Period(), /* setIds= */ true)
            .uid;
    assertThat(error.mediaPeriodId.periodUid).isEqualTo(period1Uid);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);

    player.release();
  }

  @Test
  public void
      mediaPeriodMaybeThrowPrepareError_bufferedDurationUnderMinimumBufferForPlayback_keepPlayingUntilBufferedDataExhausts()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    // Define a timeline that has a short duration of 1 second for the first item, which is smaller
    // than the default buffer duration for playback in DefaultLoadControl (2.5 seconds).
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setDurationUs(1 * C.MICROS_PER_SECOND).build());
    player.addMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.addMediaSource(
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                DrmSessionManager.DRM_UNSUPPORTED,
                drmEventDispatcher,
                /* deferOnPrepared= */ true) {
              @Override
              public void maybeThrowPrepareError() throws IOException {
                throw new IOException();
              }
            };
          }
        });

    player.prepare();
    player.play();
    ExoPlaybackException error = advance(player).untilPlayerError();

    Object period1Uid =
        player
            .getCurrentTimeline()
            .getPeriod(/* periodIndex= */ 1, new Timeline.Period(), /* setIds= */ true)
            .uid;
    assertThat(error.mediaPeriodId.periodUid).isEqualTo(period1Uid);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);

    player.release();
  }

  @Test
  public void sampleStreamMaybeThrowError_isNotThrownUntilPlaybackReachedFailingItem()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Timeline timeline = new FakeTimeline();
    player.addMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.addMediaSource(
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              protected FakeSampleStream createSampleStream(
                  Allocator allocator,
                  MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  Format initialFormat,
                  List<FakeSampleStreamItem> fakeSampleStreamItems) {
                return new FakeSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    fakeSampleStreamItems) {
                  @Override
                  public void maybeThrowError() throws IOException {
                    throw new IOException();
                  }
                };
              }
            };
          }
        });

    player.prepare();
    player.play();
    ExoPlaybackException error = advance(player).untilPlayerError();

    Object period1Uid =
        player
            .getCurrentTimeline()
            .getPeriod(/* periodIndex= */ 1, new Timeline.Period(), /* setIds= */ true)
            .uid;
    assertThat(error.mediaPeriodId.periodUid).isEqualTo(period1Uid);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);

    player.release();
  }

  @Test
  public void
      sampleStreamMaybeThrowError_bufferedDurationUnderMinimumBufferForPlayback_keepPlayingUntilBufferedDataExhausts()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    // Define a timeline that has a short duration of 1 second for the first item, which is smaller
    // than the default buffer duration for playback in DefaultLoadControl (2.5 seconds).
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setDurationUs(1 * C.MICROS_PER_SECOND).build());
    player.addMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT));
    player.addMediaSource(
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              protected FakeSampleStream createSampleStream(
                  Allocator allocator,
                  MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  Format initialFormat,
                  List<FakeSampleStreamItem> fakeSampleStreamItems) {
                return new FakeSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    fakeSampleStreamItems) {
                  @Override
                  public void maybeThrowError() throws IOException {
                    throw new IOException();
                  }
                };
              }
            };
          }
        });

    player.prepare();
    player.play();
    ExoPlaybackException error = advance(player).untilPlayerError();

    Object period1Uid =
        player
            .getCurrentTimeline()
            .getPeriod(/* periodIndex= */ 1, new Timeline.Period(), /* setIds= */ true)
            .uid;
    assertThat(error.mediaPeriodId.periodUid).isEqualTo(period1Uid);
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);

    player.release();
  }

  @Test
  public void rendererError_isReportedWithReadingMediaPeriodId() throws Exception {
    FakeMediaSource source0 =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT);
    FakeMediaSource source1 =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT);
    RenderersFactory renderersFactory =
        (eventHandler, videoListener, audioListener, textOutput, metadataOutput) -> {
          HandlerWrapper handler =
              SystemClock.DEFAULT.createHandler(eventHandler.getLooper(), /* callback= */ null);
          return new Renderer[] {
            new FakeVideoRenderer(handler, videoListener),
            new FakeAudioRenderer(handler, audioListener) {
              @Override
              protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
                  throws ExoPlaybackException {
                super.onEnabled(joining, mayRenderStartOfStream);
                // Fail when enabling the renderer. This will happen during the period
                // transition while the reading and playing period are different.
                throw createRendererException(
                    new IllegalStateException(),
                    ExoPlayerTestRunner.AUDIO_FORMAT,
                    PlaybackException.ERROR_CODE_UNSPECIFIED);
              }
            }
          };
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    AnalyticsListener mockListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockListener);
    player.setMediaSources(ImmutableList.of(source0, source1));
    player.prepare();
    player.play();

    ExoPlaybackException error = advance(player).untilPlayerError();

    Object period1Uid =
        player
            .getCurrentTimeline()
            .getPeriod(/* periodIndex= */ 1, new Timeline.Period(), /* setIds= */ true)
            .uid;
    assertThat(error.mediaPeriodId.periodUid).isEqualTo(period1Uid);
    // Verify test setup by checking that enabling the renderer happened before the transition.
    InOrder inOrderEvents = inOrder(mockListener);
    inOrderEvents.verify(mockListener).onAudioEnabled(any(), any());
    inOrderEvents
        .verify(mockListener)
        .onMediaItemTransition(any(), any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));

    player.release();
  }

  @Test
  public void play_withDynamicSchedulingEnabled_usesRendererDurationSchedulingInterval()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 150_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 500);
    renderCounter.set(0);
    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 800);

    assertThat(renderCounter.get()).isEqualTo(2);

    player.release();
  }

  @Test
  public void play_withDynamicSchedulingDisabled_usesDefaultSchedulingInterval() throws Exception {
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 150_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 500);
    renderCounter.set(0);
    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 800);

    assertThat(renderCounter.get()).isEqualTo(30);

    player.release();
  }

  @Test
  public void
      play_withDynamicSchedulingEnabledAndMultipleRenderers_usesMinimumDurationSchedulingInterval()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger audioRenderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeAudioRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 150_000L,
            audioRenderCounter);
    ForwardingDurationToProgressRenderer fakeVideoRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_VIDEO),
            /* durationToProgressUs= */ 30_000L,
            /* renderCounter= */ new AtomicInteger());
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(clock)
            .setRenderers(fakeAudioRenderer, fakeVideoRenderer)
            .build();
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.AUDIO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 500);
    audioRenderCounter.set(0);
    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 800);

    assertThat(audioRenderCounter.get()).isEqualTo(10);

    player.release();
  }

  @Test
  public void prepareOnly_withDynamicSchedulingEnabled_usesDefaultIdleSchedulingInterval()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    FakeRenderer fakeRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            renderCounter.incrementAndGet();
            super.render(positionUs, elapsedRealtimeUs);
          }
        };
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 1000);
    renderCounter.set(0);
    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 3000);

    assertThat(renderCounter.get()).isEqualTo(2);

    player.release();
  }

  @Test
  public void play_withDynamicSchedulingEnabledAndInBufferingState_usesBufferingSchedulingInterval()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    AtomicBoolean allowStreamRead = new AtomicBoolean();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),

            /* durationToProgressUs= */ 150_000L,
            renderCounter) {
          @Override
          public boolean isReady() {
            // Always return false so player will stay in a buffering state.
            return false;
          }
        };
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    // Prevent reading any samples to keep player in a buffering state.
    FakeDelayedMediaSource fakeDelayedMediaSource =
        new FakeDelayedMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT, allowStreamRead);
    player.setMediaSource(fakeDelayedMediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_BUFFERING);

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 200);
    renderCounter.set(0);
    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 500);

    assertThat(renderCounter.get()).isEqualTo(30);

    player.release();
  }

  @Test
  @Config(minSdk = 31)
  public void play_withDynamicSchedulingEnabled_wakesUpExoPlayerForWork() throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    AtomicBoolean queuedInputBuffer = new AtomicBoolean();
    AtomicBoolean allowProgressInRenderBeyondFirstBuffer = new AtomicBoolean();
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected void buildAudioRenderers(
              Context context,
              @ExtensionRendererMode int extensionRendererMode,
              MediaCodecSelector mediaCodecSelector,
              boolean enableDecoderFallback,
              AudioSink audioSink,
              Handler eventHandler,
              AudioRendererEventListener eventListener,
              ArrayList<Renderer> out) {
            MediaCodecAudioRenderer audioRenderer =
                new MediaCodecAudioRenderer(
                    context,
                    getCodecAdapterFactory(),
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    audioSink) {
                  @Override
                  public void render(long positionUs, long elapsedRealtimeUs)
                      throws ExoPlaybackException {
                    if (!queuedInputBuffer.get() || allowProgressInRenderBeyondFirstBuffer.get()) {
                      super.render(positionUs, elapsedRealtimeUs);
                    }
                  }

                  @Override
                  protected void onQueueInputBuffer(DecoderInputBuffer buffer)
                      throws ExoPlaybackException {
                    queuedInputBuffer.set(true);
                  }
                };
            out.add(
                new ForwardingDurationToProgressRenderer(
                    audioRenderer, /* durationToProgressUs= */ Long.MAX_VALUE, renderCounter));
          }
        };
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderersFactory(renderersFactory)
            .setClock(clock)
            .build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> queuedInputBuffer.get());
    allowProgressInRenderBeyondFirstBuffer.set(true);
    renderCounter.set(0);

    advance(player).untilBackgroundThreadCondition(() -> clock.currentTimeMillis() >= 500L);
    player.release();

    // Verify doSomeWork is triggered by renderer
    assertThat(renderCounter.get()).isNotEqualTo(0);
    // Verify is triggered less often than a regular 10ms update interval
    assertThat(renderCounter.get()).isLessThan(40);
  }

  @Test
  public void getCurrentPosition_withDynamicSchedulingEnabled_calculatesUsingEstimatedPosition()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    long positionAtT0 = player.getCurrentPosition();
    clock.advanceTime(100);
    long positionAtT1 = player.getCurrentPosition();

    assertThat(positionAtT1).isEqualTo(positionAtT0 + 100);

    player.release();
  }

  @Test
  public void
      getCurrentPosition_withDynamicSchedulingEnabledAndPaused_calculatedPositionIsNotExtrapolated()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    long positionAtT0 = player.getCurrentPosition();
    player.pause();
    clock.advanceTime(100);
    long positionAtT1 = player.getCurrentPosition();

    assertThat(positionAtT1).isEqualTo(positionAtT0);

    player.release();
  }

  @Test
  public void
      getCurrentPosition_withDynamicSchedulingEnabledAndPlayThenPaused_returnsMaskedEstimatedPosition()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    long positionAtT0 = player.getCurrentPosition();
    clock.advanceTime(100);
    player.pause();
    long positionAtT1Masked = player.getCurrentPosition();
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAtT1Synced = player.getCurrentPosition();

    assertThat(positionAtT1Masked).isEqualTo(positionAtT0 + 100);
    assertThat(positionAtT1Synced).isEqualTo(positionAtT0 + 100);

    player.release();
  }

  @Test
  public void
      getCurrentPosition_withDynamicSchedulingEnabledAndStopped_returnsMaskedEstimatedPosition()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    long positionAtT0 = player.getCurrentPosition();
    clock.advanceTime(100);
    player.stop();
    long positionAtT1Masked = player.getCurrentPosition();
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAtT1Synced = player.getCurrentPosition();

    assertThat(positionAtT1Masked).isEqualTo(positionAtT0 + 100);
    assertThat(positionAtT1Synced).isEqualTo(positionAtT0 + 100);

    player.release();
  }

  @Test
  public void
      getCurrentPosition_withDynamicSchedulingEnabledAndSpeedChangedBeforeClockAdvance_calculatesCorrectPositionEstimate()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    player.setPlaybackParameters(new PlaybackParameters(2.0f));
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAtT0 = player.getCurrentPosition();
    clock.advanceTime(100);
    long positionAtT1 = player.getCurrentPosition();

    assertThat(positionAtT1).isEqualTo(positionAtT0 + 200);

    player.release();
  }

  @Test
  public void
      getCurrentPosition_withDynamicSchedulingEnabledAndSpeedChangedAfterClockAdvance_calculatesCorrectPositionEstimate()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    long positionAtT0 = player.getCurrentPosition();
    clock.advanceTime(100);
    player.setPlaybackParameters(new PlaybackParameters(2.0f));
    long positionAtT1Masked = player.getCurrentPosition();
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAtT1Synced = player.getCurrentPosition();

    assertThat(positionAtT1Masked).isEqualTo(positionAtT0 + 100);
    assertThat(positionAtT1Synced).isEqualTo(positionAtT0 + 100);

    player.release();
  }

  @Test
  public void getCurrentPosition_withDynamicSchedulingEnabled_enforcesMonotonicPositionTracking()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    AtomicLong rendererPositionUs = new AtomicLong(0);
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeMediaClockRenderer(C.TRACK_TYPE_AUDIO) {
              @Override
              public long getPositionUs() {
                return rendererPositionUs.get();
              }

              @Override
              public void setPlaybackParameters(PlaybackParameters playbackParameters) {}

              @Override
              public PlaybackParameters getPlaybackParameters() {
                return PlaybackParameters.DEFAULT;
              }
            },
            /* durationToProgressUs= */ 500_000L, // 500 ms sleep interval
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    long initialPosition = player.getCurrentPosition();
    // Set renderer position 10ms ahead to guarantee using DefaultMediaClock.
    rendererPositionUs.set(Util.msToUs(initialPosition + 10));
    clock.advanceTime(500);
    advance(player).untilPendingCommandsAreFullyHandled();

    long positionAtT0 = player.getCurrentPosition();
    clock.advanceTime(100);
    long positionAtT1 = player.getCurrentPosition();
    assertThat(positionAtT1).isEqualTo(positionAtT0 + 100);

    // Advance the hardware renderer by only 50 ms to simulate slower progress slower than realtime.
    rendererPositionUs.addAndGet(Util.msToUs(50));
    clock.advanceTime(400);
    advance(player).untilPendingCommandsAreFullyHandled();

    // Verify the monotonic clamp prevents the position from dropping to T0 + 50.
    long positionAtT2 = player.getCurrentPosition();
    assertThat(positionAtT2).isEqualTo(positionAtT1);

    // Verify seeking resets the monotonic clamp.
    player.seekTo(0);
    long positionAfterSeek = player.getCurrentPosition();
    assertThat(positionAfterSeek).isEqualTo(0);
    assertThat(positionAfterSeek).isLessThan(positionAtT1);

    player.release();
  }

  @Test
  public void
      getCurrentPosition_withDynamicSchedulingEnabled_playAfterPauseDoesNotExtrapolateBeforeInternalThreadCatchesUp()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    long positionAtT0 = player.getCurrentPosition();
    player.play();
    // Simulates the UI thread advancing time (e.g., during layout) before the background thread
    // processes the play command.
    clock.advanceTime(100);
    long positionAtT1 = player.getCurrentPosition();

    assertThat(positionAtT1).isEqualTo(positionAtT0);

    player.release();
  }

  @Test
  public void play_backwardSeekWithDynamicScheduling_reportsCorrectTargetInDiscontinuityCallback()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    AtomicInteger renderCounter = new AtomicInteger();
    AtomicLong reportedNewPositionMs = new AtomicLong(C.TIME_UNSET);
    ForwardingDurationToProgressRenderer fakeRenderer =
        new ForwardingDurationToProgressRenderer(
            new FakeRenderer(C.TRACK_TYPE_AUDIO),
            /* durationToProgressUs= */ 500_000L,
            renderCounter);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setClock(clock).setRenderers(fakeRenderer).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    clock.advanceTime(100);
    assertThat(player.getCurrentPosition()).isEqualTo(100);
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPositionDiscontinuity(
              PositionInfo oldPosition, PositionInfo newPosition, int reason) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
              reportedNewPositionMs.set(newPosition.positionMs);
            }
          }
        });

    player.seekTo(20);

    assertThat(reportedNewPositionMs.get()).isEqualTo(20);

    player.release();
  }

  @Test
  public void enablingOffload_withAudioOnly_playerSleeps() throws Exception {
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(sleepRenderer))
            .build();
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();

    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);

    assertThat(player.isSleepingForOffload()).isTrue();

    player.release();
  }

  @Test
  public void enablingOffloadDuringPlayback_withAudioOnly_playerSleeps() throws Exception {
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(sleepRenderer))
            .build();
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    sleepRenderer.sleepOnNextRender();

    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    advance(player).untilSleepingForOffloadBecomes(true);

    assertThat(player.isSleepingForOffload()).isTrue();

    player.release();
  }

  @Test
  public void enableOffloadScheduling_whenPlayerSleeps_callsOnSleepingForOffloadChanged()
      throws Exception {
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(sleepRenderer))
            .build();
    ExoPlayer.AudioOffloadListener mockListener = mock(ExoPlayer.AudioOffloadListener.class);
    player.addAudioOffloadListener(mockListener);
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();

    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);

    verify(mockListener).onSleepingForOffloadChanged(true);

    player.release();
  }

  @Test
  public void enableOffloadScheduling_whenOffloadIsDisabled_renderingResumes() throws Exception {
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO).sleepOnNextRender();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(sleepRenderer))
            .build();
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    advance(player).untilSleepingForOffloadBecomes(true);

    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                    .build())
            .build());

    advance(player).untilSleepingForOffloadBecomes(false);
    assertThat(player.isSleepingForOffload()).isFalse();
    advance(player).untilState(Player.STATE_ENDED);

    player.release();
  }

  @Test
  public void enablingOffload_withFastReadingPeriodAdvancement_playerDoesNotSleep()
      throws Exception {
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    AtomicInteger sleepingForOffloadCounter = new AtomicInteger();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(sleepRenderer))
            .build();
    ExoPlayer.AudioOffloadListener listener =
        new ExoPlayer.AudioOffloadListener() {
          @Override
          public void onSleepingForOffloadChanged(boolean sleepingForOffload) {
            if (sleepingForOffload) {
              sleepingForOffloadCounter.getAndIncrement();
            }
          }
        };
    player.addAudioOffloadListener(listener);
    // Set a playlist of multiple, short audio-only items such that the reading period quickly
    // advances past the playing period.
    Timeline timeline = new FakeTimeline();
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_REQUIRED)
                    .build())
            .build());
    player.prepare();
    player.play();
    advance(player).untilMediaItemIndex(1);

    sleepRenderer.sleepOnNextRender();
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(sleepingForOffloadCounter.get()).isEqualTo(0);

    player.release();
  }

  @Test
  public void wakeupListenerWhileSleepingForOffload_isWokenUp_renderingResumes() throws Exception {
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO).sleepOnNextRender();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(sleepRenderer))
            .build();
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    advance(player).untilSleepingForOffloadBecomes(true);

    sleepRenderer.wakeup();
    advance(player).untilSleepingForOffloadBecomes(false);
    assertThat(player.isSleepingForOffload()).isFalse();

    advance(player).untilState(Player.STATE_ENDED);
    player.release();
  }

  @Test
  public void enableOffload_duringSleepGetCurrentPosition_returnsEstimatedPosition()
      throws Exception {
    FakeClock fakeClock =
        new FakeClock(/* initialTimeMs= */ 987_654_321L, /* isAutoAdvancing= */ true);
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(fakeClock).setRenderers(sleepRenderer))
            .build();
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);

    long currentPosition = player.getCurrentPosition();
    fakeClock.advanceTime(/* timeDiffMs= */ 800);
    long newPosition = player.getCurrentPosition();
    fakeClock.advanceTime(/* timeDiffMs= */ 4_200);
    long newPositionUncapped = player.getCurrentPosition();

    assertThat(newPosition - currentPosition).isNotEqualTo(0);
    assertThat(newPosition).isEqualTo(800);
    // Verify position is not capped by PlaybackInfo.MAX_ELAPSED_TIME_MS (1500ms) during sleep.
    assertThat(newPositionUncapped).isEqualTo(currentPosition + 5_000);

    player.release();
  }

  @Test
  public void
      pause_whileSleepingForOffloadPastMaxSchedulingInterval_masksUncappedEstimatedPosition()
          throws Exception {
    FakeClock fakeClock =
        new FakeClock(/* initialTimeMs= */ 987_654_321L, /* isAutoAdvancing= */ true);
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(fakeClock).setRenderers(sleepRenderer))
            .build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);
    long initialPositionMs = player.getCurrentPosition();
    fakeClock.advanceTime(/* timeDiffMs= */ 5_000);

    player.pause();
    long maskedPositionMs = player.getCurrentPosition();
    advance(player).untilPendingCommandsAreFullyHandled();
    long syncedPositionMs = player.getCurrentPosition();

    assertThat(maskedPositionMs).isEqualTo(initialPositionMs + 5_000);
    assertThat(syncedPositionMs).isEqualTo(initialPositionMs + 5_000);

    player.release();
  }

  @Test
  public void
      play_whileSleepingForOffloadLongerThanTwiceStuckPlayingDetectionTimeout_doesNotTriggerStuckPlayerException()
          throws Exception {
    FakeClock fakeClock =
        new FakeClock(/* initialTimeMs= */ 987_654_321L, /* isAutoAdvancing= */ true);
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setClock(fakeClock)
                    .setRenderers(sleepRenderer)
                    .setStuckPlayingDetectionTimeoutMs(10_000))
            .build();
    AtomicReference<@Nullable PlaybackException> playerError = new AtomicReference<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlayerError(PlaybackException error) {
            playerError.set(error);
          }
        });
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setDurationUs(60 * C.MICROS_PER_SECOND).build());
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);
    long initialPositionMs = player.getCurrentPosition();

    // Advance past 2 * stuckPlayingDetectionTimeoutMs in timeout-sized steps so
    // StuckPlayingDetector checks progress multiple times while sleeping for offload.
    for (int i = 0; i < 3; i++) {
      fakeClock.advanceTime(/* timeDiffMs= */ 10_000);
      advance(player).untilPendingCommandsAreFullyHandled();
    }
    boolean isPlayingWhileSleeping = player.isPlaying();
    boolean isSleepingForOffload = player.isSleepingForOffload();
    long positionWhileSleepingMs = player.getCurrentPosition();
    sleepRenderer.wakeup();
    advance(player).untilSleepingForOffloadBecomes(false);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(playerError.get()).isNull();
    assertThat(isPlayingWhileSleeping).isTrue();
    assertThat(isSleepingForOffload).isTrue();
    assertThat(positionWhileSleepingMs).isEqualTo(initialPositionMs + 30_000);

    player.release();
  }

  @Test
  public void enableOffload_pauseAndSeekDuringSleep_currentPositionIsSeekedPosition()
      throws Exception {
    FakeClock fakeClock =
        new FakeClock(/* initialTimeMs= */ 987_654_321L, /* isAutoAdvancing= */ true);
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(fakeClock).setRenderers(sleepRenderer))
            .build();
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);

    // Pause, advance clock and then seek.
    player.pause();
    fakeClock.advanceTime(/* timeDiffMs= */ 1000);
    player.seekTo(800);
    long currentPosition = player.getCurrentPosition();

    assertThat(currentPosition).isEqualTo(800);

    player.release();
  }

  @Test
  public void enableOffload_seekThenPauseDuringSleep_returnsEstimatePositionByPauseTime()
      throws Exception {
    FakeClock fakeClock =
        new FakeClock(/* initialTimeMs= */ 987_654_321L, /* isAutoAdvancing= */ true);
    FakeSleepRenderer sleepRenderer = new FakeSleepRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(fakeClock).setRenderers(sleepRenderer))
            .build();
    Timeline timeline = new FakeTimeline();
    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setAudioOffloadPreferences(
                new AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .build())
            .build());
    player.prepare();
    player.play();
    sleepRenderer.sleepOnNextRender();
    advance(player).untilSleepingForOffloadBecomes(true);

    // Seek, advance clock, then pause.
    player.seekTo(800);
    sleepRenderer.sleepOnNextRender();
    advance(player).untilState(Player.STATE_READY);
    fakeClock.advanceTime(/* timeDiffMs= */ 1000);
    player.pause();
    long currentPosition = player.getCurrentPosition();

    assertThat(currentPosition).isEqualTo(1800);

    player.release();
  }

  @Test
  public void playerIdle_withSetPlaybackSpeed_usesPlaybackParameterSpeedWithPitchUnchanged() {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setPlaybackParameters(new PlaybackParameters(/* speed= */ 1, /* pitch= */ 2));
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    player.prepare();

    player.setPlaybackSpeed(2);

    verify(mockListener)
        .onPlaybackParametersChanged(new PlaybackParameters(/* speed= */ 2, /* pitch= */ 2));

    player.release();
  }

  @Test
  public void setPlaybackSpeed_withAdPlayback_onlyAppliesToContent() throws Exception {
    // Create renderer with media clock to listen to playback parameter changes and reported speed
    // changes.
    ArrayList<PlaybackParameters> playbackParameters = new ArrayList<>();
    ArrayList<Pair<Float, Float>> speedChanges = new ArrayList<>();
    FakeMediaClockRenderer audioRenderer =
        new FakeMediaClockRenderer(C.TRACK_TYPE_AUDIO) {
          private long positionUs;

          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId) {
            this.positionUs = startPositionUs;
          }

          @Override
          public long getPositionUs() {
            // Continuously increase position to let playback progress.
            positionUs += 10_000;
            return positionUs;
          }

          @Override
          public void setPlaybackParameters(PlaybackParameters parameters) {
            if (!playbackParameters.isEmpty() && getLast(playbackParameters).equals(parameters)) {
              return;
            }
            playbackParameters.add(parameters);
          }

          @Override
          public PlaybackParameters getPlaybackParameters() {
            return playbackParameters.isEmpty()
                ? PlaybackParameters.DEFAULT
                : getLast(playbackParameters);
          }

          @Override
          public void setPlaybackSpeed(float currentPlaybackSpeed, float targetPlaybackSpeed)
              throws ExoPlaybackException {
            speedChanges.add(Pair.create(currentPlaybackSpeed, targetPlaybackSpeed));
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(audioRenderer))
            .build();
    AdPlaybackState adPlaybackState =
        FakeTimeline.createAdPlaybackState(
            /* adsPerAdGroup= */ 1,
            /* adGroupTimesUs...= */ 0,
            7 * C.MICROS_PER_SECOND,
            C.TIME_END_OF_SOURCE);
    TimelineWindowDefinition adTimelineDefinition =
        new TimelineWindowDefinition.Builder()
            .setWindowPositionInFirstPeriodUs(0)
            .setAdPlaybackStates(ImmutableList.of(adPlaybackState))
            .build();
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(adTimelineDefinition), ExoPlayerTestRunner.AUDIO_FORMAT));
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);

    player.setPlaybackSpeed(5f);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    // Assert that the media clock received the playback parameters at each ad/content boundary.
    assertThat(playbackParameters)
        .containsExactly(
            /* preroll ad */ new PlaybackParameters(1f),
            /* content after preroll */ new PlaybackParameters(5f),
            /* midroll ad */ new PlaybackParameters(1f),
            /* content after midroll */ new PlaybackParameters(5f),
            /* postroll ad */ new PlaybackParameters(1f),
            /* content after postroll */ new PlaybackParameters(5f))
        .inOrder();

    // Assert that the renderer received the speed changes at each ad/content boundary.
    assertThat(speedChanges)
        .containsExactly(
            /* initial setup */ Pair.create(5f, 5f),
            /* preroll ad */ Pair.create(1f, 5f),
            /* content after preroll */ Pair.create(5f, 5f),
            /* midroll ad */ Pair.create(1f, 5f),
            /* content after midroll */ Pair.create(5f, 5f),
            /* postroll ad */ Pair.create(1f, 5f),
            /* content after postroll */ Pair.create(5f, 5f))
        .inOrder();

    // Assert that user-set speed was reported, but none of the ad overrides.
    verify(mockListener).onPlaybackParametersChanged(any());
    verify(mockListener).onPlaybackParametersChanged(new PlaybackParameters(5.0f));
  }

  @Test
  public void onEvents_correspondToListenerCalls() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    advance(player).untilPendingCommandsAreFullyHandled();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    Format formatWithStaticMetadata =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setMetadata(
                new Metadata(
                    new BinaryFrame(/* id= */ "", /* data= */ new byte[0]),
                    new TextInformationFrame(
                        /* id= */ "TT2",
                        /* description= */ null,
                        /* values= */ ImmutableList.of("title"))))
            .build();

    // Set multiple values together.
    player.setMediaSource(new FakeMediaSource(new FakeTimeline(), formatWithStaticMetadata));
    player.seekTo(2_000);
    player.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2.0f));
    advance(player).untilPendingCommandsAreFullyHandled();

    verify(listener).onTimelineChanged(any(), anyInt());
    verify(listener).onMediaItemTransition(any(), anyInt());
    verify(listener).onPositionDiscontinuity(any(), any(), anyInt());
    verify(listener).onPlaybackParametersChanged(any());
    ArgumentCaptor<Player.Events> eventCaptor = ArgumentCaptor.forClass(Player.Events.class);
    verify(listener).onEvents(eq(player), eventCaptor.capture());
    Player.Events events = eventCaptor.getValue();
    assertThat(events.contains(Player.EVENT_TIMELINE_CHANGED)).isTrue();
    assertThat(events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)).isTrue();
    assertThat(events.contains(Player.EVENT_POSITION_DISCONTINUITY)).isTrue();
    assertThat(events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)).isTrue();

    // Set values recursively.
    player.addListener(
        new Player.Listener() {
          @Override
          public void onRepeatModeChanged(int repeatMode) {
            player.setShuffleModeEnabled(true);
          }
        });
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    advance(player).untilPendingCommandsAreFullyHandled();

    verify(listener).onRepeatModeChanged(anyInt());
    verify(listener).onShuffleModeEnabledChanged(anyBoolean());
    verify(listener, times(2)).onEvents(eq(player), eventCaptor.capture());
    events = getLast(eventCaptor.getAllValues());
    assertThat(events.contains(Player.EVENT_REPEAT_MODE_CHANGED)).isTrue();
    assertThat(events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)).isTrue();

    // Ensure all other events are called (even though we can't control how exactly they are
    // combined together in onEvents calls).
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    player.setMediaItem(MediaItem.fromUri("http://this-will-throw-an-exception.mp4"));
    advance(player).untilPlayerError();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    // Verify that all callbacks have been called at least once.
    verify(listener, atLeastOnce()).onTimelineChanged(any(), anyInt());
    verify(listener, atLeastOnce()).onMediaItemTransition(any(), anyInt());
    verify(listener, atLeastOnce()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(listener, atLeastOnce()).onPlaybackParametersChanged(any());
    verify(listener, atLeastOnce()).onRepeatModeChanged(anyInt());
    verify(listener, atLeastOnce()).onShuffleModeEnabledChanged(anyBoolean());
    verify(listener, atLeastOnce()).onPlaybackStateChanged(anyInt());
    verify(listener, atLeastOnce()).onIsLoadingChanged(anyBoolean());
    verify(listener, atLeastOnce()).onTracksChanged(any());
    verify(listener, atLeastOnce()).onMediaMetadataChanged(any());
    verify(listener, atLeastOnce()).onPlayWhenReadyChanged(anyBoolean(), anyInt());
    verify(listener, atLeastOnce()).onIsPlayingChanged(anyBoolean());
    verify(listener, atLeastOnce()).onPlayerErrorChanged(any());
    verify(listener, atLeastOnce()).onPlayerError(any());

    // Verify all the same events have been recorded with onEvents.
    verify(listener, atLeastOnce()).onEvents(eq(player), eventCaptor.capture());
    List<Player.Events> allEvents = eventCaptor.getAllValues();
    assertThat(containsEvent(allEvents, Player.EVENT_TIMELINE_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_MEDIA_ITEM_TRANSITION)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_POSITION_DISCONTINUITY)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_REPEAT_MODE_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_PLAYBACK_STATE_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_IS_LOADING_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_TRACKS_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_MEDIA_METADATA_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_PLAY_WHEN_READY_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_IS_PLAYING_CHANGED)).isTrue();
    assertThat(containsEvent(allEvents, Player.EVENT_PLAYER_ERROR)).isTrue();
  }

  @Test
  public void repeatMode_windowTransition_callsOnPositionDiscontinuityAndOnMediaItemTransition()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    FakeMediaSource secondMediaSource =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setUid(2)
                    .setDurationUs(20 * C.MICROS_PER_SECOND)
                    .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(2).build())
                    .build()));
    player.addListener(listener);
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setUid(1)
                    .setMediaItem(FAKE_MEDIA_ITEM.buildUpon().setTag(1).build())
                    .build())));
    player.setRepeatMode(Player.REPEAT_MODE_ONE);

    player.prepare();
    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_ALL);
    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.addMediaSource(secondMediaSource);
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ C.TIME_UNSET);
    player.play();
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    InOrder inOrder = inOrder(listener);
    // Expect media item transition for repeat mode ONE to be attributed to
    // DISCONTINUITY_REASON_REPEAT.
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(),
            newPosition.capture(),
            eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    Player.PositionInfo oldPositionInfo = oldPosition.getValue();
    Player.PositionInfo newPositionInfo = newPosition.getValue();
    assertThat(oldPositionInfo.periodUid).isEqualTo(newPositionInfo.periodUid);
    assertThat(oldPositionInfo.periodIndex).isEqualTo(newPositionInfo.periodIndex);
    assertThat(oldPositionInfo.mediaItemIndex).isEqualTo(newPositionInfo.mediaItemIndex);
    assertThat(oldPositionInfo.mediaItem.localConfiguration.tag).isEqualTo(1);
    assertThat(oldPositionInfo.windowUid).isEqualTo(newPositionInfo.windowUid);
    assertThat(oldPositionInfo.positionMs).isEqualTo(10_000);
    assertThat(oldPositionInfo.contentPositionMs).isEqualTo(10_000);
    assertThat(newPositionInfo.positionMs).isEqualTo(0);
    assertThat(newPositionInfo.contentPositionMs).isEqualTo(0);
    inOrder
        .verify(listener)
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT));
    // Expect media item transition for repeat mode ALL with a single item to be attributed to
    // DISCONTINUITY_REASON_REPEAT.
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(),
            newPosition.capture(),
            eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    oldPositionInfo = oldPosition.getValue();
    newPositionInfo = newPosition.getValue();
    assertThat(oldPositionInfo.periodUid).isEqualTo(newPositionInfo.periodUid);
    assertThat(oldPositionInfo.periodIndex).isEqualTo(newPositionInfo.periodIndex);
    assertThat(oldPositionInfo.mediaItemIndex).isEqualTo(newPositionInfo.mediaItemIndex);
    assertThat(oldPositionInfo.mediaItem.localConfiguration.tag).isEqualTo(1);
    assertThat(oldPositionInfo.windowUid).isEqualTo(newPositionInfo.windowUid);
    assertThat(oldPositionInfo.positionMs).isEqualTo(10_000);
    assertThat(oldPositionInfo.contentPositionMs).isEqualTo(10_000);
    assertThat(newPositionInfo.positionMs).isEqualTo(0);
    assertThat(newPositionInfo.contentPositionMs).isEqualTo(0);
    inOrder
        .verify(listener)
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT));
    // Expect media item transition for repeat mode ALL with more than one item which is attributed
    // to DISCONTINUITY_REASON_AUTO_TRANSITION not DISCONTINUITY_REASON_REPEAT.
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(),
            newPosition.capture(),
            eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    oldPositionInfo = oldPosition.getValue();
    newPositionInfo = newPosition.getValue();
    assertThat(oldPositionInfo.mediaItemIndex).isEqualTo(1);
    assertThat(oldPositionInfo.mediaItem.localConfiguration.tag).isEqualTo(2);
    assertThat(oldPositionInfo.windowUid).isNotEqualTo(newPositionInfo.windowUid);
    assertThat(oldPositionInfo.positionMs).isEqualTo(20_000);
    assertThat(oldPositionInfo.contentPositionMs).isEqualTo(20_000);
    assertThat(newPositionInfo.positionMs).isEqualTo(0);
    assertThat(newPositionInfo.mediaItemIndex).isEqualTo(0);
    inOrder
        .verify(listener)
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));
    // Last auto transition from media item 0 to media item 1 not caused by repeat mode.
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(listener)
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));
    // No more callbacks called.
    inOrder
        .verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder.verify(listener, never()).onMediaItemTransition(any(), anyInt());
    player.release();
  }

  @Test
  public void setMediaSources_removesPlayingPeriod_callsOnPositionDiscontinuity() throws Exception {
    FakeMediaSource secondMediaSource =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setUid(2)
                    .setDurationUs(15 * C.MICROS_PER_SECOND)
                    .build()));
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(
        new FakeMediaSource(
            new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(1).build())));

    player.prepare();
    play(player)
        .untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 5 * C.MILLIS_PER_SECOND);
    player.setMediaSources(ImmutableList.of(secondMediaSource, secondMediaSource));
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(0).positionMs).isIn(Range.closed(4980L, 5000L));
    assertThat(oldPositions.get(0).contentPositionMs).isIn(Range.closed(4980L, 5000L));
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(0).positionMs).isEqualTo(0);
    assertThat(newPositions.get(0).contentPositionMs).isEqualTo(0);
    player.release();
  }

  @Test
  public void onPositionDiscontinuity_recursiveStateChange_mediaItemMaskingCorrect()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    MediaItem[] currentMediaItems = new MediaItem[2];
    int[] mediaItemCount = new int[2];
    player.addListener(
        new Listener() {
          @Override
          public void onPositionDiscontinuity(
              PositionInfo oldPosition, PositionInfo newPosition, int reason) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
              mediaItemCount[0] = player.getMediaItemCount();
              currentMediaItems[0] = player.getCurrentMediaItem();
              // This is called before the second listener is called.
              player.removeMediaItem(/* index= */ 1);
            }
          }
        });
    player.addListener(
        new Listener() {
          @Override
          public void onPositionDiscontinuity(
              PositionInfo oldPosition, PositionInfo newPosition, int reason) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
              mediaItemCount[1] = player.getMediaItemCount();
              currentMediaItems[1] = player.getCurrentMediaItem();
            }
          }
        });
    player.addListener(listener);
    player.setMediaSources(
        ImmutableList.of(
            createFakeMediaSource(/* id= */ "id-0"), createFakeMediaSource(/* id= */ "id-1")));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    ArgumentCaptor<PositionInfo> newPositionArgumentCaptor =
        ArgumentCaptor.forClass(PositionInfo.class);
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            any(),
            newPositionArgumentCaptor.capture(),
            eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            any(), newPositionArgumentCaptor.capture(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    // The state at auto-transition event time.
    assertThat(mediaItemCount[0]).isEqualTo(2);
    assertThat(currentMediaItems[0].localConfiguration.tag).isEqualTo("id-1");
    // The masked state after id-1 has been removed.
    assertThat(mediaItemCount[1]).isEqualTo(1);
    assertThat(currentMediaItems[1].localConfiguration.tag).isEqualTo("id-0");
    // PositionInfo reports the media item at event time.
    assertThat(newPositionArgumentCaptor.getAllValues().get(0).mediaItem.localConfiguration.tag)
        .isEqualTo("id-1");
    assertThat(newPositionArgumentCaptor.getAllValues().get(1).mediaItem.localConfiguration.tag)
        .isEqualTo("id-0");
    player.release();
  }

  @Test
  public void removeMediaItems_removesPlayingPeriod_callsOnPositionDiscontinuity()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(
                new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(1).build())),
            new FakeMediaSource(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setUid(1)
                        .setDurationUs(8 * C.MICROS_PER_SECOND)
                        .build()))));

    player.prepare();
    play(player)
        .untilPositionAtLeast(/* mediaItemIndex= */ 1, /* positionMs= */ 5 * C.MILLIS_PER_SECOND);
    player.removeMediaItem(/* index= */ 1);
    player.seekTo(/* positionMs= */ 0);
    play(player)
        .untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 2 * C.MILLIS_PER_SECOND);
    // Removing the last item resets the position to 0 with an empty timeline.
    player.removeMediaItem(0);
    advance(player).untilState(Player.STATE_ENDED);

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(listener)
        .onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(listener)
        .onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(1);
    assertThat(oldPositions.get(0).positionMs).isIn(Range.closed(4980L, 5000L));
    assertThat(oldPositions.get(0).contentPositionMs).isIn(Range.closed(4980L, 5000L));
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(0).positionMs).isEqualTo(0);
    assertThat(newPositions.get(0).contentPositionMs).isEqualTo(0);
    assertThat(oldPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(1).positionMs).isIn(Range.closed(1980L, 2000L));
    assertThat(oldPositions.get(1).contentPositionMs).isIn(Range.closed(1980L, 2000L));
    assertThat(newPositions.get(1).windowUid).isNull();
    assertThat(newPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(1).positionMs).isEqualTo(0);
    assertThat(newPositions.get(1).contentPositionMs).isEqualTo(0);
    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void
      concatenatingMediaSourceRemoveMediaSource_removesPlayingPeriod_callsOnPositionDiscontinuity()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(
            new FakeMediaSource(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setUid(1)
                        .setDurationUs(1_000_000)
                        .build())),
            new FakeMediaSource(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setUid(2)
                        .setDurationUs(800_000)
                        .build())),
            new FakeMediaSource(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setUid(2)
                        .setDurationUs(600_000)
                        .build())));
    player.addMediaSource(concatenatingMediaSource);

    player.prepare();
    play(player).untilPositionAtLeast(/* mediaItemIndex= */ 1, /* positionMs= */ 500);
    player.pause();
    concatenatingMediaSource.removeMediaSource(1);
    advance(player).untilPendingCommandsAreFullyHandled();
    concatenatingMediaSource.removeMediaSource(1);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(listener, times(2))
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(1);
    assertThat(oldPositions.get(0).positionMs).isEqualTo(500);
    assertThat(oldPositions.get(0).contentPositionMs).isEqualTo(500);
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(1);
    assertThat(newPositions.get(0).positionMs).isEqualTo(0);
    assertThat(newPositions.get(0).contentPositionMs).isEqualTo(0);
    assertThat(oldPositions.get(1).mediaItemIndex).isEqualTo(1);
    assertThat(oldPositions.get(1).positionMs).isEqualTo(0);
    assertThat(oldPositions.get(1).contentPositionMs).isEqualTo(0);
    assertThat(newPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(1).positionMs).isEqualTo(0);
    assertThat(newPositions.get(1).contentPositionMs).isEqualTo(0);
    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated ConcatenatingMediaSource
  @Test
  public void
      concatenatingMediaSourceRemoveMediaSourceWithSeek_overridesRemoval_callsOnPositionDiscontinuity()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    ConcatenatingMediaSource concatenatingMediaSource =
        new ConcatenatingMediaSource(
            new FakeMediaSource(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setUid(1)
                        .setDurationUs(1_000_000L)
                        .build())),
            new FakeMediaSource(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setUid(2)
                        .setDurationUs(800_000L)
                        .build())),
            new FakeMediaSource(
                new FakeTimeline(
                    new TimelineWindowDefinition.Builder()
                        .setUid(3)
                        .setDurationUs(600_000L)
                        .build())));
    player.addMediaSource(concatenatingMediaSource);

    player.prepare();
    play(player).untilPositionAtLeast(/* mediaItemIndex= */ 1, /* positionMs= */ 500);
    player.pause();
    concatenatingMediaSource.removeMediaSource(1);
    // Let the removal propagate through the internals of ConcatenatingMediaSource. We can't wait
    // for a signal on the player itself as we want this update to overlap with the seek below.
    Thread.sleep(100);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 123);
    advance(player).untilPendingCommandsAreFullyHandled();
    concatenatingMediaSource.removeMediaSource(0);
    advance(player).untilTimelineChanges();

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    // SEEK overrides concatenating media source modification.
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder.verify(listener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    assertThat(player.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    // seek discontinuity
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(1);
    assertThat(oldPositions.get(0).positionMs).isEqualTo(0);
    assertThat(oldPositions.get(0).contentPositionMs).isEqualTo(0);
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(0).positionMs).isEqualTo(123); // seek wins over remove
    assertThat(newPositions.get(0).contentPositionMs).isEqualTo(123);
    // discontinuity of period removal
    assertThat(oldPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(1).positionMs).isEqualTo(123);
    assertThat(oldPositions.get(1).contentPositionMs).isEqualTo(123);
    assertThat(newPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(1).positionMs).isEqualTo(0); // 2nd period removed
    assertThat(newPositions.get(1).contentPositionMs).isEqualTo(0);
    player.release();
  }

  @Test
  public void setMediaItems_callsListenersWithSameInstanceOfMediaItem() throws Exception {
    ArgumentCaptor<Timeline> timeline = ArgumentCaptor.forClass(Timeline.class);
    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<MediaItem> currentMediaItem = ArgumentCaptor.forClass(MediaItem.class);
    Window window = new Timeline.Window();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setMediaSourceFactory(new FakeMediaSourceFactory()))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    List<MediaItem> playlist =
        ImmutableList.of(
            MediaItem.fromUri("http://item-0.com/"), MediaItem.fromUri("http://item-1.com/"));
    player.setMediaItems(playlist);

    player.prepare();
    player.seekTo(/* positionMs= */ 2000);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onTimelineChanged(timeline.capture(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(listener)
        .onMediaItemTransition(
            currentMediaItem.capture(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(),
            newPosition.capture(),
            eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(listener)
        .onMediaItemTransition(
            currentMediaItem.capture(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));
    inOrder.verify(listener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    inOrder.verify(listener, never()).onMediaItemTransition(any(), anyInt());
    assertThat(timeline.getValue().getWindow(0, window).mediaItem)
        .isSameInstanceAs(playlist.get(0));
    assertThat(timeline.getValue().getWindow(1, window).mediaItem)
        .isSameInstanceAs(playlist.get(1));
    assertThat(oldPosition.getAllValues().get(0).mediaItem).isSameInstanceAs(playlist.get(0));
    assertThat(newPosition.getAllValues().get(0).mediaItem).isSameInstanceAs(playlist.get(0));
    assertThat(oldPosition.getAllValues().get(1).mediaItem).isSameInstanceAs(playlist.get(0));
    assertThat(newPosition.getAllValues().get(1).mediaItem).isSameInstanceAs(playlist.get(1));
    assertThat(currentMediaItem.getAllValues().get(0)).isSameInstanceAs(playlist.get(0));
    assertThat(currentMediaItem.getAllValues().get(1)).isSameInstanceAs(playlist.get(1));
    player.release();
  }

  @Test
  public void seekTo_callsOnPositionDiscontinuity() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSources(
        ImmutableList.of(
            createFakeMediaSource(/* id= */ "id-0"), createFakeMediaSource(/* id= */ "id-1")));

    player.prepare();
    play(player)
        .untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 5 * C.MILLIS_PER_SECOND);
    player.seekTo(/* positionMs= */ 7 * C.MILLIS_PER_SECOND);
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ C.MILLIS_PER_SECOND);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    verify(listener, never())
        .onPositionDiscontinuity(any(), any(), not(eq(Player.DISCONTINUITY_REASON_SEEK)));
    verify(listener, times(2))
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_SEEK));
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    assertThat(oldPositions.get(0).windowUid).isEqualTo(newPositions.get(0).windowUid);
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(0).mediaItem.localConfiguration.tag).isEqualTo("id-0");
    assertThat(oldPositions.get(0).positionMs).isIn(Range.closed(4980L, 5000L));
    assertThat(oldPositions.get(0).contentPositionMs).isIn(Range.closed(4980L, 5000L));
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(0).mediaItem.localConfiguration.tag).isEqualTo("id-0");
    assertThat(newPositions.get(0).positionMs).isEqualTo(7_000);
    assertThat(newPositions.get(0).contentPositionMs).isEqualTo(7_000);
    assertThat(oldPositions.get(1).windowUid).isNotEqualTo(newPositions.get(1).windowUid);
    assertThat(oldPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(1).mediaItem.localConfiguration.tag).isEqualTo("id-0");
    assertThat(oldPositions.get(1).positionMs).isEqualTo(7_000);
    assertThat(oldPositions.get(1).contentPositionMs).isEqualTo(7_000);
    assertThat(newPositions.get(1).mediaItemIndex).isEqualTo(1);
    assertThat(newPositions.get(1).mediaItem.localConfiguration.tag).isEqualTo("id-1");
    assertThat(newPositions.get(1).positionMs).isEqualTo(1_000);
    assertThat(newPositions.get(1).contentPositionMs).isEqualTo(1_000);
    player.release();
  }

  @Test
  public void seekTo_whenTimelineEmpty_callsOnPositionDiscontinuityAndSetsCorrectIndices() {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    int mediaItemIndex0 = player.getCurrentMediaItemIndex();
    int periodIndex0 = player.getCurrentPeriodIndex();
    player.seekTo(/* positionMs= */ 7 * C.MILLIS_PER_SECOND);
    int mediaItemIndex1 = player.getCurrentMediaItemIndex();
    int periodIndex1 = player.getCurrentPeriodIndex();
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ C.MILLIS_PER_SECOND);
    int mediaItemIndex2 = player.getCurrentMediaItemIndex();
    int periodIndex2 = player.getCurrentPeriodIndex();
    player.seekTo(/* positionMs= */ 5 * C.MILLIS_PER_SECOND);
    int mediaItemIndex3 = player.getCurrentMediaItemIndex();
    int periodIndex3 = player.getCurrentPeriodIndex();

    assertThat(mediaItemIndex0).isEqualTo(0);
    assertThat(periodIndex0).isEqualTo(0);
    assertThat(mediaItemIndex1).isEqualTo(0);
    assertThat(periodIndex1).isEqualTo(0);
    assertThat(mediaItemIndex2).isEqualTo(1);
    assertThat(periodIndex2).isEqualTo(1);
    assertThat(mediaItemIndex3).isEqualTo(1);
    assertThat(periodIndex3).isEqualTo(1);
    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    verify(listener, never())
        .onPositionDiscontinuity(any(), any(), not(eq(Player.DISCONTINUITY_REASON_SEEK)));
    verify(listener, times(3))
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_SEEK));
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    // a seek from initial state to masked seek position
    assertThat(oldPositions.get(0).windowUid).isNull();
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(0).periodIndex).isEqualTo(0);
    assertThat(oldPositions.get(0).mediaItem).isNull();
    assertThat(oldPositions.get(0).positionMs).isEqualTo(0);
    assertThat(oldPositions.get(0).contentPositionMs).isEqualTo(0);
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(0).periodIndex).isEqualTo(0);
    assertThat(newPositions.get(0).windowUid).isNull();
    assertThat(newPositions.get(0).positionMs).isEqualTo(7_000);
    assertThat(newPositions.get(0).contentPositionMs).isEqualTo(7_000);
    // a seek from masked seek position to another masked position across windows
    assertThat(oldPositions.get(1).windowUid).isNull();
    assertThat(oldPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(1).periodIndex).isEqualTo(0);
    assertThat(oldPositions.get(1).mediaItem).isNull();
    assertThat(oldPositions.get(1).positionMs).isEqualTo(7_000);
    assertThat(oldPositions.get(1).contentPositionMs).isEqualTo(7_000);
    assertThat(newPositions.get(1).windowUid).isNull();
    assertThat(newPositions.get(1).mediaItemIndex).isEqualTo(1);
    assertThat(newPositions.get(1).periodIndex).isEqualTo(1);
    assertThat(newPositions.get(1).positionMs).isEqualTo(1_000);
    assertThat(newPositions.get(1).contentPositionMs).isEqualTo(1_000);
    // a seek from masked seek position to another masked position within media item
    assertThat(oldPositions.get(2).windowUid).isNull();
    assertThat(oldPositions.get(2).mediaItemIndex).isEqualTo(1);
    assertThat(oldPositions.get(2).periodIndex).isEqualTo(1);
    assertThat(oldPositions.get(2).mediaItem).isNull();
    assertThat(oldPositions.get(2).positionMs).isEqualTo(1_000);
    assertThat(oldPositions.get(2).contentPositionMs).isEqualTo(1_000);
    assertThat(newPositions.get(2).windowUid).isNull();
    assertThat(newPositions.get(2).mediaItemIndex).isEqualTo(1);
    assertThat(newPositions.get(2).periodIndex).isEqualTo(1);
    assertThat(newPositions.get(2).positionMs).isEqualTo(5_000);
    assertThat(newPositions.get(2).contentPositionMs).isEqualTo(5_000);
    player.release();
  }

  @Test
  public void seekBack_callsOnPositionDiscontinuity() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    Timeline fakeTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setDurationUs(Util.msToUs(3 * C.DEFAULT_SEEK_BACK_INCREMENT_MS))
                .build());
    player.setMediaSource(new FakeMediaSource(fakeTimeline));

    player.prepare();
    play(player)
        .untilPositionAtLeast(
            /* mediaItemIndex= */ 0, /* positionMs= */ 2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS);
    player.seekBack();

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    verify(listener, never())
        .onPositionDiscontinuity(any(), any(), not(eq(Player.DISCONTINUITY_REASON_SEEK)));
    verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_SEEK));
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(0).positionMs)
        .isIn(
            Range.closed(
                2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS - 20, 2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS));
    assertThat(oldPositions.get(0).contentPositionMs)
        .isIn(
            Range.closed(
                2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS - 20, 2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS));
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(0).positionMs)
        .isIn(
            Range.closed(C.DEFAULT_SEEK_BACK_INCREMENT_MS - 20, C.DEFAULT_SEEK_BACK_INCREMENT_MS));
    assertThat(newPositions.get(0).contentPositionMs)
        .isIn(
            Range.closed(C.DEFAULT_SEEK_BACK_INCREMENT_MS - 20, C.DEFAULT_SEEK_BACK_INCREMENT_MS));

    player.release();
  }

  @Test
  public void seekBack_pastZero_seeksToZero() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Timeline fakeTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setDurationUs(Util.msToUs(C.DEFAULT_SEEK_BACK_INCREMENT_MS))
                .build());
    player.setMediaSource(new FakeMediaSource(fakeTimeline));

    player.prepare();
    play(player)
        .untilPositionAtLeast(
            /* mediaItemIndex= */ 0, /* positionMs= */ C.DEFAULT_SEEK_BACK_INCREMENT_MS / 2);
    player.seekBack();

    assertThat(player.getCurrentPosition()).isEqualTo(0);

    player.release();
  }

  @Test
  public void seekForward_callsOnPositionDiscontinuity() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    Timeline fakeTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setDurationUs(Util.msToUs(2 * C.DEFAULT_SEEK_FORWARD_INCREMENT_MS))
                .build());
    player.setMediaSource(new FakeMediaSource(fakeTimeline));

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.seekForward();

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    verify(listener, never())
        .onPositionDiscontinuity(any(), any(), not(eq(Player.DISCONTINUITY_REASON_SEEK)));
    verify(listener)
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_SEEK));
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(oldPositions.get(0).positionMs).isEqualTo(0);
    assertThat(oldPositions.get(0).contentPositionMs).isEqualTo(0);
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(0).positionMs).isEqualTo(C.DEFAULT_SEEK_FORWARD_INCREMENT_MS);
    assertThat(newPositions.get(0).contentPositionMs)
        .isEqualTo(C.DEFAULT_SEEK_FORWARD_INCREMENT_MS);

    player.release();
  }

  @Test
  public void seekForward_pastDuration_seeksToDuration() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Timeline fakeTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setDurationUs(Util.msToUs(C.DEFAULT_SEEK_FORWARD_INCREMENT_MS / 2))
                .build());
    player.setMediaSource(new FakeMediaSource(fakeTimeline));

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.seekForward();

    assertThat(player.getCurrentPosition()).isEqualTo(C.DEFAULT_SEEK_FORWARD_INCREMENT_MS / 2 - 1);

    player.release();
  }

  @Test
  public void seekToPrevious_withPreviousWindowAndCloseToStart_seeksToPreviousWindow() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setMaxSeekToPreviousPositionMs(10_000))
            .build();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    player.seekTo(/* mediaItemIndex= */ 1, 10_000);

    player.seekToPrevious();

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(player.getCurrentPosition()).isEqualTo(0);

    player.release();
  }

  @Test
  public void seekToPrevious_notCloseToStart_seeksToZero() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setMaxSeekToPreviousPositionMs(10_000))
            .build();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    player.seekTo(/* mediaItemIndex= */ 1, 10_001);

    player.seekToPrevious();

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getCurrentPosition()).isEqualTo(0);

    player.release();
  }

  @Test
  public void seekToNext_withNextWindow_seeksToNextWindow() {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));

    player.seekToNext();

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getCurrentPosition()).isEqualTo(0);

    player.release();
  }

  @Test
  public void seekToNext_liveWindowWithoutNextWindow_seeksToLiveEdge() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setLive(true)
                .setDurationUs(1_000_000)
                .setDefaultPositionUs(500_000)
                .build());
    MediaSource mediaSource = new FakeMediaSource(timeline);
    player.setMediaSource(mediaSource);

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.seekTo(/* positionMs= */ 0);
    player.seekToNext();

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(player.getCurrentPosition()).isEqualTo(500);

    player.release();
  }

  @Test
  public void stop_doesNotCallOnPositionDiscontinuity() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(new FakeMediaSource());

    player.prepare();
    play(player)
        .untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 5 * C.MILLIS_PER_SECOND);
    player.stop();

    verify(listener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    player.release();
  }

  @Test
  public void seekTo_cancelsSourceDiscontinuity_callsOnPositionDiscontinuity() throws Exception {
    Timeline timeline1 =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setUid(1).build(),
            new TimelineWindowDefinition.Builder().setUid(2).build());
    final Timeline timeline2 =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setUid(1).build(),
            new TimelineWindowDefinition.Builder().setUid(3).build());
    final FakeMediaSource mediaSource =
        new FakeMediaSource(timeline1, ExoPlayerTestRunner.VIDEO_FORMAT);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(mediaSource);

    player.prepare();
    play(player).untilPositionAtLeast(/* mediaItemIndex= */ 1, /* positionMs= */ 2000);
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 2122);
    // This causes a DISCONTINUITY_REASON_REMOVE between pending operations that needs to be
    // cancelled by the seek below.
    mediaSource.setNewSourceInfo(timeline2);
    player.play();
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 2222);
    advance(player).untilState(Player.STATE_ENDED);

    ArgumentCaptor<Player.PositionInfo> oldPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPosition =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    InOrder inOrder = inOrder(listener);
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(listener, times(2))
        .onPositionDiscontinuity(
            oldPosition.capture(), newPosition.capture(), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(listener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder.verify(listener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    List<Player.PositionInfo> oldPositions = oldPosition.getAllValues();
    List<Player.PositionInfo> newPositions = newPosition.getAllValues();
    // First seek
    assertThat(oldPositions.get(0).mediaItemIndex).isEqualTo(1);
    assertThat(oldPositions.get(0).positionMs).isIn(Range.closed(1980L, 2000L));
    assertThat(oldPositions.get(0).contentPositionMs).isIn(Range.closed(1980L, 2000L));
    assertThat(newPositions.get(0).mediaItemIndex).isEqualTo(1);
    assertThat(newPositions.get(0).positionMs).isEqualTo(2122);
    assertThat(newPositions.get(0).contentPositionMs).isEqualTo(2122);
    // Second seek.
    assertThat(oldPositions.get(1).mediaItemIndex).isEqualTo(1);
    assertThat(oldPositions.get(1).positionMs).isEqualTo(2122);
    assertThat(oldPositions.get(1).contentPositionMs).isEqualTo(2122);
    assertThat(newPositions.get(1).mediaItemIndex).isEqualTo(0);
    assertThat(newPositions.get(1).positionMs).isEqualTo(2222);
    assertThat(newPositions.get(1).contentPositionMs).isEqualTo(2222);
    player.release();
  }

  @Test
  public void setMediaItem_withMediaMetadata_updatesMediaMetadata() {
    MediaMetadata mediaMetadata = new MediaMetadata.Builder().setTitle("the title").build();

    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaItem(
        new MediaItem.Builder()
            .setMediaId("id")
            .setUri(Uri.EMPTY)
            .setMediaMetadata(mediaMetadata)
            .build());

    assertThat(player.getMediaMetadata()).isEqualTo(mediaMetadata);

    player.release();
  }

  @Test
  public void replaceMediaItem_updatedMediaMetadataExtras_updatesMediaMetadata() {
    Bundle initialExtras = new Bundle();
    initialExtras.putString("key", "initial");
    Bundle updatedExtras = new Bundle();
    updatedExtras.putString("key", "updated");
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setUri(Uri.EMPTY)
            .setMediaMetadata(
                new MediaMetadata.Builder().setTitle("the title").setExtras(initialExtras).build())
            .build();
    MediaItem updatedMediaItem =
        initialMediaItem
            .buildUpon()
            .setMediaMetadata(
                new MediaMetadata.Builder().setTitle("the title").setExtras(updatedExtras).build())
            .build();
    player.setMediaItem(initialMediaItem);

    player.replaceMediaItem(/* index= */ 0, updatedMediaItem);

    assertThat(player.getMediaMetadata().extras).isSameInstanceAs(updatedExtras);
    player.release();
  }

  @Test
  public void playingMedia_withNoMetadata_doesNotUpdateMediaMetadata() throws Exception {
    MediaMetadata mediaMetadata = new MediaMetadata.Builder().setTitle("the title").build();

    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setUri(Uri.parse(SAMPLE_URI))
            .setMediaMetadata(mediaMetadata)
            .build();
    player.setMediaItem(mediaItem);

    MediaMetadata initialMediaMetadata = player.getMediaMetadata();
    assertThat(initialMediaMetadata).isEqualTo(mediaMetadata);

    player.prepare();
    play(player).untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 500);
    player.stop();

    shadowOf(Looper.getMainLooper()).idle();

    assertThat(player.getMediaMetadata()).isSameInstanceAs(initialMediaMetadata);

    player.release();
  }

  @Test
  public void builder_inBackgroundThreadWithAllowedAnyThreadMethods_doesNotThrow()
      throws Exception {
    AtomicReference<Player> playerReference = new AtomicReference<>();
    Thread builderThread =
        new Thread(() -> {
          ExoPlayer player =
              new ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build();
          player.addListener(new Listener() {});
          player.addAnalyticsListener(new AnalyticsListener() {});
          player.addAudioOffloadListener(new ExoPlayer.AudioOffloadListener() {});
          player.getClock();
          player.getApplicationLooper();
          player.getPlaybackLooper();
          playerReference.set(player);
        });
    AtomicReference<Throwable> builderThrow = new AtomicReference<>();
    builderThread.setUncaughtExceptionHandler((thread, throwable) -> builderThrow.set(throwable));

    builderThread.start();
    builderThread.join();

    assertThat(builderThrow.get()).isNull();
    playerReference.get().release();
  }

  @Test
  public void builder_setBandwidthMeterNoOp_buildsAndReleases() {
    ExoPlayer player =
        new ExoPlayer.Builder(context).setBandwidthMeter(BandwidthMeter.NO_OP).build();
    player.release();
  }

  @Test
  public void onPlaylistMetadataChanged_calledWhenPlaylistMetadataSet() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()))
            .build();
    Player.Listener playerListener = mock(Player.Listener.class);
    player.addListener(playerListener);
    AnalyticsListener analyticsListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(analyticsListener);

    MediaMetadata mediaMetadata = new MediaMetadata.Builder().setTitle("test").build();
    player.setPlaylistMetadata(mediaMetadata);

    verify(playerListener).onPlaylistMetadataChanged(mediaMetadata);
    verify(analyticsListener).onPlaylistMetadataChanged(any(), eq(mediaMetadata));

    player.release();
  }

  @Test
  public void release_triggersAllPendingEventsInAnalyticsListeners() throws Exception {
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener)
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setRenderersFactory(renderersFactory))
            .build();
    AnalyticsListener listener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(listener);
    ReleaseListener releaseListener = new ReleaseListener();
    player.addAnalyticsListener(releaseListener);
    // Do something that requires clean-up callbacks like decoder disabling.
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    // Release and wait for release callbacks to fully arrive on the main thread.
    player.release();
    runMainLooperUntil(releaseListener::isReleased);

    verify(listener).onVideoDisabled(any(), any());
    verify(listener).onPlayerReleased(any());
  }

  @Test
  public void releaseAfterRendererEvents_triggersPendingVideoEventsInListener() throws Exception {
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 0));
    RenderersFactory renderersFactory =
        (handler, videoListener, audioListener, textOutput, metadataOutput) ->
            new Renderer[] {
              new FakeVideoRenderer(
                  SystemClock.DEFAULT.createHandler(handler.getLooper(), /* callback= */ null),
                  videoListener)
            };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setRenderersFactory(renderersFactory))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.setVideoSurface(surface);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    player.release();
    surface.release();
    ShadowLooper.runMainLooperToNextTask();

    verify(listener, atLeastOnce()).onEvents(any(), any()); // EventListener
    verify(listener).onRenderedFirstFrame(); // VideoListener
  }

  @Test
  public void releaseAfterVolumeChanges_triggerPendingVolumeEventInListener() throws Exception {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setVolume(0F);
    player.release();
    ShadowLooper.runMainLooperToNextTask();

    verify(listener).onVolumeChanged(anyFloat());
  }

  @Test
  public void releaseAfterMuting_triggerPendingVolumeEventInListener() throws Exception {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.mute();
    player.release();
    ShadowLooper.runMainLooperToNextTask();

    verify(listener).onVolumeChanged(anyFloat());
  }

  /**
   * This test verifies that {@link ExoPlayer#release()} will return without a timeout reported when
   * there is a {@link RuntimeException} thrown on the playback thread during releasing the internal
   * components.
   */
  @Test
  public void release_internalFailure_noTimeoutError() {
    Player.Listener listener = mock(Player.Listener.class);
    LoadControl loadControl =
        spy(
            new DefaultLoadControl() {
              @Override
              public void onReleased(PlayerId playerId) {
                // Emulate a failure during player release.
                throw new RuntimeException();
              }
            });
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setLoadControl(loadControl))
            .build();
    player.addListener(listener);
    // Ensure load control has not thrown the exception yet.
    verify(loadControl, never()).onReleased(any());

    player.release();
    ShadowLooper.idleMainLooper();

    // Verify load control threw the exception.
    verify(loadControl).onReleased(any());
    verify(listener, never()).onPlayerError(any());
  }

  @Test
  public void releaseAfterVolumeChanges_triggerPendingDeviceVolumeEventsInListener()
      throws Exception {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setDeviceVolumeControlEnabled(true))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    advance(player).untilPendingCommandsAreFullyHandled();

    int deviceVolume = player.getDeviceVolume();
    int noVolumeFlags = 0;
    int volumeFlags = C.VOLUME_FLAG_PLAY_SOUND | C.VOLUME_FLAG_VIBRATE;
    player.addListener(listener);
    try {
      player.setDeviceVolume(deviceVolume + 1, noVolumeFlags); // No-op if at max volume.
      player.setDeviceVolume(deviceVolume - 1, noVolumeFlags); // No-op if at min volume.
    } finally {
      player.setDeviceVolume(deviceVolume, volumeFlags); // Restore original volume.
    }

    player.release();
    ShadowLooper.runMainLooperToNextTask();

    verify(listener, atLeast(2)).onDeviceVolumeChanged(anyInt(), anyBoolean());
  }

  @Test
  public void setDeviceMutedWithoutDeviceVolumeControl_noEffectDeviceRemainsUnmuted() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setDeviceVolumeControlEnabled(false))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setDeviceMuted(/* muted= */ true, /* flags= */ 0); // no volume control, no effect
    boolean isActuallyMuted = player.isDeviceMuted();
    player.release();

    assertThat(isActuallyMuted).isFalse();
    verify(listener, times(0)).onDeviceVolumeChanged(anyInt(), anyBoolean());
  }

  @Test
  public void setDeviceMutedWithDeviceVolumeControl_deviceGetsMuted() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setDeviceVolumeControlEnabled(true))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setDeviceMuted(/* muted= */ true, /* flags= */ 0);
    boolean isActuallyMuted = player.isDeviceMuted();
    player.release();

    assertThat(isActuallyMuted).isTrue();
    verify(listener).onDeviceVolumeChanged(anyInt(), anyBoolean());
  }

  @Test
  public void changeDeviceVolume_withoutDeviceVolumeControl_deviceVolumeRemainsZero() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setDeviceVolumeControlEnabled(false))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    int initialDeviceVolume = player.getDeviceVolume();
    player.setDeviceVolume(10, /* flags= */ 0);
    int setDeviceVolumeAt10 = player.getDeviceVolume();
    player.increaseDeviceVolume(/* flags= */ 0);
    player.increaseDeviceVolume(/* flags= */ 0);
    int setDeviceVolumeAt12 = player.getDeviceVolume();
    player.decreaseDeviceVolume(/* flags= */ 0);
    int setDeviceVolumeAt11 = player.getDeviceVolume();
    player.release();

    assertThat(initialDeviceVolume).isEqualTo(0);
    assertThat(setDeviceVolumeAt10).isEqualTo(0);
    assertThat(setDeviceVolumeAt12).isEqualTo(0);
    assertThat(setDeviceVolumeAt11).isEqualTo(0);
    verify(listener, times(0)).onDeviceVolumeChanged(anyInt(), anyBoolean());
  }

  @Test
  public void getDeviceInfoWithoutDeviceVolumeControl_returnsZeroForMinMaxVolume() {
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
                    .setDeviceVolumeControlEnabled(false))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    DeviceInfo deviceInfo = player.getDeviceInfo();
    int minVolume = deviceInfo.minVolume;
    int maxVolume = deviceInfo.maxVolume;

    assertThat(minVolume).isEqualTo(0);
    assertThat(maxVolume).isEqualTo(0);

    player.release();
  }

  @Test
  public void mutingSequence_triggersVolumeEventsInListenerWhenAppropriate() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setVolume(0.6f);
    player.mute();

    InOrder inOrder = inOrder(listener);
    assertThat(player.getVolume()).isEqualTo(0f);
    inOrder.verify(listener).onVolumeChanged(0.6f);
    inOrder.verify(listener).onVolumeChanged(0f);
    verifyNoMoreInteractions(listener);

    player.mute(); // no-op

    assertThat(player.getVolume()).isEqualTo(0f);
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @Test
  public void unmutingSequence_triggersVolumeEventsInListenerWhenAppropriate() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setVolume(0.6f);
    player.mute();
    player.unmute();

    InOrder inOrder = inOrder(listener);
    assertThat(player.getVolume()).isEqualTo(0.6f);
    inOrder.verify(listener).onVolumeChanged(0.6f);
    inOrder.verify(listener).onVolumeChanged(0f);
    inOrder.verify(listener).onVolumeChanged(0.6f);
    verifyNoMoreInteractions(listener);

    player.unmute(); // no-op

    assertThat(player.getVolume()).isEqualTo(0.6f);
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @Test
  public void loadControlBackBuffer_withInsufficientMemoryLimits_stillContinuesPlayback()
      throws Exception {
    DefaultLoadControl loadControl =
        new DefaultLoadControl.Builder()
            .setTargetBufferBytes(500_000)
            .setBackBuffer(
                /* backBufferDurationMs= */ 1_000_000, /* retainBackBufferFromKeyframe= */ true)
            .build();

    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setLoadControl(loadControl))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    // Assert that playing works without getting stuck due to the memory used by the back buffer.

    player.release();
  }

  @Test
  public void loadControlPreloadPool_insufficientMemory_releasesPoolAndFinishes() throws Exception {
    Flags.enableFlag(Flags.FLAG_LIMIT_PLAYLIST_PRELOAD_BUFFER_BYTES);
    int targetBufferBytes = 4 * C.DEFAULT_BUFFER_SEGMENT_SIZE;
    AtomicBoolean preloadedAllocated = new AtomicBoolean();
    AtomicInteger secondPeriodCreatedCount = new AtomicInteger();
    AtomicInteger secondPeriodReleasedCount = new AtomicInteger();
    ExoPlayer player =
        createPlayerWithAllocatingPreloadSource(
            targetBufferBytes,
            preloadedAllocated,
            secondPeriodCreatedCount,
            secondPeriodReleasedCount);

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilLoadingIs(false);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(preloadedAllocated.get()).isTrue();
    assertThat(secondPeriodReleasedCount.get()).isEqualTo(1);
    assertThat(secondPeriodCreatedCount.get()).isEqualTo(2);
    player.release();
  }

  @Test
  public void loadControlPreloadPool_flagDisabled_getsStuckBuffering() throws Exception {
    Flags.disableFlag(Flags.FLAG_LIMIT_PLAYLIST_PRELOAD_BUFFER_BYTES);
    int targetBufferBytes = 4 * C.DEFAULT_BUFFER_SEGMENT_SIZE;
    AtomicBoolean preloadedAllocated = new AtomicBoolean();
    AtomicInteger secondPeriodCreatedCount = new AtomicInteger();
    ExoPlayer player =
        createPlayerWithAllocatingPreloadSource(
            targetBufferBytes,
            preloadedAllocated,
            secondPeriodCreatedCount,
            /* secondPeriodReleasedCount= */ new AtomicInteger());

    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilLoadingIs(false);
    player.play();
    ExoPlaybackException error = advance(player).untilPlayerError();

    assertThat(preloadedAllocated.get()).isTrue();
    assertThat(secondPeriodCreatedCount.get()).isEqualTo(1);
    assertThat(error.getUnexpectedException()).isInstanceOf(StuckPlayerException.class);
    assertThat(((StuckPlayerException) error.getUnexpectedException()).stuckType)
        .isEqualTo(StuckPlayerException.STUCK_BUFFERING_NOT_LOADING);
    player.release();
  }

  private ExoPlayer createPlayerWithAllocatingPreloadSource(
      int targetBufferBytes,
      AtomicBoolean preloadedAllocated,
      AtomicInteger secondPeriodCreatedCount,
      AtomicInteger secondPeriodReleasedCount) {
    DefaultLoadControl loadControl =
        new DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs= */ 1_000,
                /* maxBufferMs= */ 2_000,
                /* bufferForPlaybackMs= */ 500,
                /* bufferForPlaybackAfterRebufferMs= */ 500)
            .setTargetBufferBytes(targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build();
    FakeAdaptiveDataSet.Factory dataSetFactory =
        new FakeAdaptiveDataSet.Factory(
            /* chunkDurationUs= */ 500_000, /* bitratePercentStdDev= */ 10.0, new Random(0));
    MediaSource firstMediaSource =
        new FakeAdaptiveMediaSource(
            new FakeTimeline(),
            new TrackGroupArray(new TrackGroup(ExoPlayerTestRunner.VIDEO_FORMAT)),
            new FakeChunkSource.Factory(dataSetFactory, new FakeDataSource.Factory()));
    MediaSource secondMediaSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            boolean isFirstPeriod = secondPeriodCreatedCount.incrementAndGet() == 1;
            List<Allocation> allocations = new ArrayList<>();
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(/* sampleTimeUs= */ 0L),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              public boolean continueLoading(LoadingInfo loadingInfo) {
                if (isFirstPeriod && allocations.isEmpty()) {
                  while (allocations.size() * allocator.getIndividualAllocationLength()
                      < targetBufferBytes) {
                    allocations.add(allocator.allocate());
                  }
                  preloadedAllocated.set(true);
                }
                return super.continueLoading(loadingInfo);
              }

              @Override
              public void release() {
                for (Allocation allocation : allocations) {
                  allocator.release(allocation);
                }
                allocations.clear();
                secondPeriodReleasedCount.incrementAndGet();
                super.release();
              }
            };
          }
        };
    ExoPlayer player =
        // Intentionally not using `parameterizeTestExoPlayerBuilder()` for preload specific test.
        new TestExoPlayerBuilder(context)
            .setLoadControl(loadControl)
            .setPreloadConfiguration(
                new ExoPlayer.PreloadConfiguration(/* targetPreloadDurationUs= */ 5_000_000L))
            .build();
    player.setMediaSources(ImmutableList.of(firstMediaSource, secondMediaSource));
    return player;
  }

  @Test
  public void loadControlBackBuffer_changedDuringPlayback_updatesDiscardBuffer() throws Exception {
    AtomicLong backBufferDurationUs = new AtomicLong(0);
    AtomicBoolean retainBackBufferFromKeyframe = new AtomicBoolean(false);
    DefaultLoadControl loadControl =
        new DefaultLoadControl() {
          @Override
          public long getBackBufferDurationUs(PlayerId playerId) {
            return backBufferDurationUs.get();
          }

          @Override
          public boolean retainBackBufferFromKeyframe(PlayerId playerId) {
            return retainBackBufferFromKeyframe.get();
          }
        };
    List<Pair<Long, Boolean>> discardBufferCalls = new CopyOnWriteArrayList<>();
    FakeMediaSource mediaSource = createDiscardTrackingMediaSource(discardBufferCalls);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setLoadControl(loadControl))
            .build();
    player.setMediaSource(mediaSource);
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 4_000L);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionBeforeChangeUs = Util.msToUs(player.getCurrentPosition());
    Pair<Long, Boolean> discardBeforeChange = getLast(discardBufferCalls);

    discardBufferCalls.clear();
    backBufferDurationUs.set(3_000_000L);
    retainBackBufferFromKeyframe.set(true);
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 5_500L);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();

    long positionAfterChangeUs = Util.msToUs(player.getCurrentPosition());
    assertThat(discardBeforeChange.first)
        .isIn(
            Range.closed(
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                    + positionBeforeChangeUs
                    - 1_000_000L,
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                    + positionBeforeChangeUs
                    + 1_000L));
    assertThat(discardBeforeChange.second).isFalse();
    assertThat(discardBufferCalls).isNotEmpty();
    Pair<Long, Boolean> discardAfterChange = getLast(discardBufferCalls);
    assertThat(discardAfterChange.first)
        .isIn(
            Range.closed(
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                    + positionAfterChangeUs
                    - 3_000_000L
                    - 1_000_000L,
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                    + positionAfterChangeUs
                    - 3_000_000L
                    + 1_000L));
    assertThat(discardAfterChange.second).isTrue();
    player.release();
  }

  @Test
  public void loadControlBackBuffer_changedBeforeSeek_updatesDiscardBuffer() throws Exception {
    AtomicLong backBufferDurationUs = new AtomicLong(4_000_000L);
    AtomicBoolean retainBackBufferFromKeyframe = new AtomicBoolean(true);
    DefaultLoadControl loadControl =
        new DefaultLoadControl() {
          @Override
          public long getBackBufferDurationUs(PlayerId playerId) {
            return backBufferDurationUs.get();
          }

          @Override
          public boolean retainBackBufferFromKeyframe(PlayerId playerId) {
            return retainBackBufferFromKeyframe.get();
          }
        };
    List<Pair<Long, Boolean>> discardBufferCalls = new CopyOnWriteArrayList<>();
    FakeMediaSource mediaSource = createDiscardTrackingMediaSource(discardBufferCalls);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setLoadControl(loadControl))
            .build();
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    discardBufferCalls.clear();
    backBufferDurationUs.set(1_000_000L);
    retainBackBufferFromKeyframe.set(false);
    player.seekTo(/* positionMs= */ 5_000L);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(discardBufferCalls).isNotEmpty();
    assertThat(discardBufferCalls.get(0))
        .isEqualTo(
            Pair.create(
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US + 4_000_000L,
                false));
    player.release();
  }

  @Test
  public void loadControlBackBuffer_increasedWhenLoadingBlocked_clearsBackBuffer()
      throws Exception {
    AtomicLong backBufferDurationUs = new AtomicLong(0);
    AtomicBoolean retainBackBufferFromKeyframe = new AtomicBoolean(false);
    List<Pair<Long, Boolean>> discardBufferCalls = new CopyOnWriteArrayList<>();
    DefaultLoadControl loadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldContinueLoading(LoadControl.Parameters parameters) {
            return discardBufferCalls.stream()
                .anyMatch(call ->
                    call.first >= TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US
                        && !call.second);
          }

          @Override
          public long getBackBufferDurationUs(PlayerId playerId) {
            return backBufferDurationUs.get();
          }

          @Override
          public boolean retainBackBufferFromKeyframe(PlayerId playerId) {
            return retainBackBufferFromKeyframe.get();
          }
        };
    FakeMediaSource mediaSource = createDiscardTrackingMediaSource(discardBufferCalls);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setLoadControl(loadControl))
            .build();
    player.setMediaSource(mediaSource);

    backBufferDurationUs.set(1_000_000_000L);
    retainBackBufferFromKeyframe.set(true);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(discardBufferCalls)
        .contains(
            Pair.create(TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US, false));
    player.release();
  }

  @Test
  public void rendererError_whileReadingAhead_isReportedAfterMediaItemTransition()
      throws Exception {
    // Throw an exception as soon as we try to process a buffer for the second item. This happens
    // while the player is still playing the first item.
    TestExoPlayerBuilder playerBuilder =
        new TestExoPlayerBuilder(context)
            .setRenderersFactory(
                new RenderersFactory() {
                  @Override
                  public Renderer[] createRenderers(
                      Handler handler,
                      VideoRendererEventListener videoListener,
                      AudioRendererEventListener audioListener,
                      TextOutput textOutput,
                      MetadataOutput metadataOutput) {
                    return new Renderer[] {
                      new FakeVideoRenderer(
                          SystemClock.DEFAULT.createHandler(
                              handler.getLooper(), /* callback= */ null),
                          videoListener) {
                        int streamChangeCount = 0;

                        @Override
                        protected void onStreamChanged(
                            Format[] formats,
                            long startPositionUs,
                            long offsetUs,
                            MediaPeriodId mediaPeriodId)
                            throws ExoPlaybackException {
                          super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                          streamChangeCount++;
                        }

                        @Override
                        protected boolean shouldProcessBuffer(
                            long bufferTimeUs, long playbackPositionUs) {
                          boolean shouldProcess =
                              super.shouldProcessBuffer(bufferTimeUs, playbackPositionUs);
                          if (streamChangeCount == 2 && shouldProcess) {
                            Util.sneakyThrow(
                                createRendererException(
                                    new IllegalStateException(),
                                    /* format= */ null,
                                    PlaybackException.ERROR_CODE_DECODING_FAILED));
                          }
                          return shouldProcess;
                        }
                      }
                    };
                  }
                });
    ExoPlayer player = parameterizeTestExoPlayerBuilder(playerBuilder).build();
    AnalyticsListener mockListener = mock(AnalyticsListener.class);
    player.addAnalyticsListener(mockListener);

    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();
    player.play();
    advance(player).untilPlayerError();
    int mediaItemIndexAfterError = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(mediaItemIndexAfterError).isEqualTo(1);
    InOrder eventsInOrder = inOrder(mockListener);
    // Verify the test setup by checking that the renderer format change happened before the
    // position discontinuity.
    eventsInOrder.verify(mockListener, times(2)).onDownstreamFormatChanged(any(), any());
    eventsInOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            any(), any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    eventsInOrder
        .verify(mockListener)
        .onMediaItemTransition(any(), any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));
    eventsInOrder.verify(mockListener).onPlayerError(any(), any());
  }

  @Test
  public void
      rendererError_whileReadingAheadAndOverlappingWithOtherDiscontinuity_isReportedAfterMediaItemTransition()
          throws Exception {
    // Throw an exception as soon as we try to process a buffer for the second item. This happens
    // while the player is still playing the first item. At the same time, also constantly report
    // silence skip to force a situation where we have already a pending discontinuity at the point
    // of handling the error.
    AtomicInteger silenceSkipCount = new AtomicInteger(0);
    FakeMediaClockRenderer fakeRenderer =
        new FakeMediaClockRenderer(C.TRACK_TYPE_AUDIO) {
          private long positionUs;
          int streamChangeCount = 0;

          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId) {
            positionUs = startPositionUs;
            streamChangeCount++;
          }

          @Override
          public long getPositionUs() {
            // Advance position to make playback progress.
            positionUs += 10_000;
            return positionUs;
          }

          @Override
          public boolean hasSkippedSilenceSinceLastCall() {
            // Continuously report skipped silences to ensure they will overlap with other
            // discontinuities like the AUTO_TRANSITION triggered after the error.
            silenceSkipCount.incrementAndGet();
            return true;
          }

          @Override
          protected boolean shouldProcessBuffer(long bufferTimeUs, long playbackPositionUs) {
            boolean shouldProcess = super.shouldProcessBuffer(bufferTimeUs, playbackPositionUs);
            if (streamChangeCount == 2 && shouldProcess) {
              Util.sneakyThrow(
                  createRendererException(
                      new IllegalStateException(),
                      /* format= */ null,
                      PlaybackException.ERROR_CODE_DECODING_FAILED));
            }
            return shouldProcess;
          }

          @Override
          public void setPlaybackParameters(PlaybackParameters playbackParameters) {}

          @Override
          public PlaybackParameters getPlaybackParameters() {
            return PlaybackParameters.DEFAULT;
          }
        };
    TestExoPlayerBuilder playerBuilder =
        new TestExoPlayerBuilder(context).setRenderers(fakeRenderer);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(playerBuilder).build();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);

    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();
    player.play();
    advance(player).untilPlayerError();
    int mediaItemIndexAfterError = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(mediaItemIndexAfterError).isEqualTo(1);
    InOrder eventsInOrder = inOrder(mockListener);
    // Verify that all expected discontinuities and the error arrived in order.
    eventsInOrder
        .verify(mockListener, times(silenceSkipCount.get()))
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SILENCE_SKIP));
    eventsInOrder
        .verify(mockListener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    eventsInOrder
        .verify(mockListener)
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));
    eventsInOrder.verify(mockListener).onPlayerError(any());
  }

  @Test
  public void play_withReadingAheadWithNewRenderer_enablesButNotStartsNewRenderer()
      throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer audioRenderer = player.getRenderer(/* index= */ 1);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer has been enabled, but not yet started.
    play(player).untilPositionAtLeast(5000);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int audioState1 = audioRenderer.getState();
    // Play until we reached the start of the second item.
    advance(player).untilMediaItemIndex(1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int audioState2 = audioRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(audioState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(audioState2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void play_withReadingAheadWithNewRendererAndPausing_enablesButNotStartsNewRenderer()
      throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer audioRenderer = player.getRenderer(/* index= */ 1);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play until the second renderer has been enabled, but has not yet started.
    play(player).untilPositionAtLeast(5000);
    // Pause in this "Read Ahead" state.
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int audioState1 = audioRenderer.getState();
    // Play in this "Read Ahead" state.
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int audioState2 = audioRenderer.getState();
    // Play until the start of the second item.
    advance(player).untilMediaItemIndex(1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState3 = videoRenderer.getState();
    @Renderer.State int audioState3 = audioRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_STARTED);
    assertThat(audioState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(audioState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(audioState3).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void replaceMediaItems_notReplacingCurrentItem_correctMasking() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Listener listener = mock(Listener.class);
    player.addMediaSources(
        ImmutableList.of(new FakeMediaSource(), new FakeMediaSource(), new FakeMediaSource()));
    player.seekToDefaultPosition(/* mediaItemIndex= */ 2);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.addListener(listener);
    player.replaceMediaItems(
        /* fromIndex= */ 1,
        /* toIndex= */ 2,
        ImmutableList.of(
            MediaItem.fromUri("test://test.uri"), MediaItem.fromUri("test://test2.uri")));

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(3);
    assertThat(player.getCurrentTimeline().getWindowCount()).isEqualTo(4);
    Timeline.Window window = new Timeline.Window();
    player.getCurrentTimeline().getWindow(/* windowIndex= */ 1, window);
    assertThat(window.mediaItem.localConfiguration.uri).isEqualTo(Uri.parse("test://test.uri"));
    assertThat(window.isPlaceholder).isTrue();
    player.getCurrentTimeline().getWindow(/* windowIndex= */ 2, window);
    assertThat(window.mediaItem.localConfiguration.uri).isEqualTo(Uri.parse("test://test2.uri"));
    assertThat(window.isPlaceholder).isTrue();
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated listener call.
  @Test
  public void replaceMediaItems_replacingCurrentItem_correctMasking() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Listener listener = mock(Listener.class);
    player.addMediaSources(
        ImmutableList.of(
            createFakeMediaSource("1"), createFakeMediaSource("2"), createFakeMediaSource("3")));
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.addListener(listener);
    player.replaceMediaItems(
        /* fromIndex= */ 1,
        /* toIndex= */ 2,
        ImmutableList.of(
            MediaItem.fromUri("test://test.uri"), MediaItem.fromUri("test://test2.uri")));

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getCurrentTimeline().getWindowCount()).isEqualTo(4);
    Timeline.Window window = new Timeline.Window();
    player.getCurrentTimeline().getWindow(/* windowIndex= */ 1, window);
    assertThat(window.mediaItem.localConfiguration.uri).isEqualTo(Uri.parse("test://test.uri"));
    assertThat(window.isPlaceholder).isTrue();
    player.getCurrentTimeline().getWindow(/* windowIndex= */ 2, window);
    assertThat(window.mediaItem.localConfiguration.uri).isEqualTo(Uri.parse("test://test2.uri"));
    assertThat(window.isPlaceholder).isTrue();
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(listener).onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    verify(listener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE);
    verify(listener)
        .onMediaItemTransition(
            MediaItem.fromUri("test://test.uri"),
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(listener).onTracksChanged(Tracks.EMPTY);
    verify(listener).onAvailableCommandsChanged(any());
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated listener call.
  @Test
  public void replaceMediaItems_replacingCurrentItemWithEmptyListAndSubsequentItem_correctMasking()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Listener listener = mock(Listener.class);
    player.addMediaSources(
        ImmutableList.of(
            createFakeMediaSource("1"), createFakeMediaSource("2"), createFakeMediaSource("3")));
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.addListener(listener);
    player.replaceMediaItems(/* fromIndex= */ 1, /* toIndex= */ 2, ImmutableList.of());

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(listener).onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    verify(listener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE);
    verify(listener)
        .onMediaItemTransition(
            createFakeMediaSource("3").getMediaItem(),
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(listener).onTracksChanged(Tracks.EMPTY);
    verify(listener).onAvailableCommandsChanged(any());
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated listener call.
  @Test
  public void
      replaceMediaItems_replacingCurrentItemWithEmptyListAndNoSubsequentItem_correctMasking()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Listener listener = mock(Listener.class);
    player.addMediaSources(
        ImmutableList.of(createFakeMediaSource("1"), createFakeMediaSource("2")));
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.addListener(listener);
    player.replaceMediaItems(/* fromIndex= */ 1, /* toIndex= */ 2, ImmutableList.of());

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(player.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(listener).onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_REMOVE));
    verify(listener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE);
    verify(listener)
        .onMediaItemTransition(
            createFakeMediaSource("1").getMediaItem(),
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(listener).onTracksChanged(Tracks.EMPTY);
    verify(listener).onAvailableCommandsChanged(any());
    verify(listener).onPlaybackStateChanged(Player.STATE_ENDED);
    verify(listener).onPlayerStateChanged(/* playWhenReady= */ false, Player.STATE_ENDED);
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @SuppressWarnings("deprecation") // Testing deprecated listener call.
  @Test
  public void replaceMediaItems_fromPreparedEmpty_correctMasking() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Listener listener = mock(Listener.class);
    player.prepare();
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    advance(player).untilState(Player.STATE_ENDED);

    player.addListener(listener);
    player.replaceMediaItems(
        /* fromIndex= */ 0,
        /* toIndex= */ 0,
        ImmutableList.of(
            MediaItem.fromUri("test://test.uri"), MediaItem.fromUri("test://test2.uri")));

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    Timeline.Window window = new Timeline.Window();
    player.getCurrentTimeline().getWindow(/* windowIndex= */ 0, window);
    assertThat(window.mediaItem.localConfiguration.uri).isEqualTo(Uri.parse("test://test.uri"));
    assertThat(window.isPlaceholder).isTrue();
    player.getCurrentTimeline().getWindow(/* windowIndex= */ 1, window);
    assertThat(window.mediaItem.localConfiguration.uri).isEqualTo(Uri.parse("test://test2.uri"));
    assertThat(window.isPlaceholder).isTrue();
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(listener)
        .onMediaItemTransition(
            MediaItem.fromUri("test://test2.uri"),
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(listener).onAvailableCommandsChanged(any());
    verify(listener).onPlaybackStateChanged(Player.STATE_BUFFERING);
    verify(listener).onPlayerStateChanged(/* playWhenReady= */ false, Player.STATE_BUFFERING);
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @Test
  public void replaceMediaItems_fromEmptyToEmpty_doesNothing() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Listener listener = mock(Listener.class);
    player.prepare();
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    advance(player).untilState(Player.STATE_ENDED);

    player.addListener(listener);
    player.replaceMediaItems(/* fromIndex= */ 0, /* toIndex= */ 0, ImmutableList.of());

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getCurrentTimeline().isEmpty()).isTrue();
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @Test
  public void replaceMediaItems_withInvalidToIndex_correctMasking() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Listener listener = mock(Listener.class);
    player.addMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.addListener(listener);
    player.replaceMediaItems(
        /* fromIndex= */ 1,
        /* toIndex= */ 5000,
        ImmutableList.of(MediaItem.fromUri("test://test.uri")));

    assertThat(player.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    Timeline.Window window = new Timeline.Window();
    player.getCurrentTimeline().getWindow(/* windowIndex= */ 1, window);
    assertThat(window.mediaItem.localConfiguration.uri).isEqualTo(Uri.parse("test://test.uri"));
    assertThat(window.isPlaceholder).isTrue();
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verifyNoMoreInteractions(listener);
    player.release();
  }

  @Test
  public void replaceMediaItems_withOnlyPartiallyReplaceableItemsInMediaSource_createsNewItems() {
    FakeMediaSource sourceWithoutReplaceableItem = new FakeMediaSource();
    sourceWithoutReplaceableItem.setCanUpdateMediaItems(false);
    FakeMediaSource sourceWithReplaceableItem = new FakeMediaSource();
    sourceWithReplaceableItem.setCanUpdateMediaItems(true);
    MediaSource.Factory mockFactory = mock(MediaSource.Factory.class);
    when(mockFactory.createMediaSource(any())).thenReturn(new FakeMediaSource());
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setMediaSourceFactory(mockFactory))
            .build();
    player.addMediaSources(
        ImmutableList.of(sourceWithoutReplaceableItem, sourceWithReplaceableItem));
    MediaItem mediaItem0 = new MediaItem.Builder().setMediaId("0").build();
    MediaItem mediaItem1 = new MediaItem.Builder().setMediaId("1").build();

    player.replaceMediaItems(
        /* fromIndex= */ 0, /* toIndex= */ 2, ImmutableList.of(mediaItem0, mediaItem1));

    verify(mockFactory).createMediaSource(mediaItem0);
    verify(mockFactory).createMediaSource(mediaItem1);
    player.release();
  }

  @Test
  public void
      replaceMediaItems_withReplaceableItemsInMediaSourceBeforePreparation_updatesMediaItems()
          throws Exception {
    FakeMediaSource unaffectedSource = new FakeMediaSource();
    FakeMediaSource source0 = new FakeMediaSource();
    source0.setCanUpdateMediaItems(true);
    FakeMediaSource source1 = new FakeMediaSource();
    source1.setCanUpdateMediaItems(true);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSources(ImmutableList.of(source0, source1, unaffectedSource));
    MediaItem unaffectedMediaItem = unaffectedSource.getMediaItem();
    MediaItem mediaItem0 =
        new MediaItem.Builder()
            .setMediaId("0")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("0").build())
            .build();
    MediaItem mediaItem1 =
        new MediaItem.Builder()
            .setMediaId("1")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("1").build())
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.replaceMediaItems(
        /* fromIndex= */ 0, /* toIndex= */ 2, ImmutableList.of(mediaItem0, mediaItem1));

    assertThat(player.getMediaItemAt(0)).isEqualTo(mediaItem0);
    assertThat(player.getMediaItemAt(1)).isEqualTo(mediaItem1);
    assertThat(player.getMediaItemAt(2)).isEqualTo(unaffectedMediaItem);
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(listener).onMediaMetadataChanged(new MediaMetadata.Builder().setTitle("0").build());
    verifyNoMoreInteractions(listener);

    // Verify that preparing the source keeps the updated item.
    reset(listener);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    assertThat(player.getMediaItemAt(0)).isEqualTo(mediaItem0);
    assertThat(player.getMediaItemAt(1)).isEqualTo(mediaItem1);
    assertThat(player.getMediaItemAt(2)).isEqualTo(unaffectedMediaItem);
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    verify(listener, never()).onMediaMetadataChanged(any());
    verify(listener, never()).onMediaItemTransition(any(), anyInt());
    player.release();
  }

  @Test
  public void
      replaceMediaItems_withReplaceableItemsInMediaSourceImmediatelyAfterPreparation_updatesMediaItems()
          throws Exception {
    FakeMediaSource unaffectedSource = new FakeMediaSource();
    FakeMediaSource source0 = new FakeMediaSource();
    source0.setCanUpdateMediaItems(true);
    FakeMediaSource source1 = new FakeMediaSource();
    source1.setCanUpdateMediaItems(true);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSources(ImmutableList.of(source0, source1, unaffectedSource));
    MediaItem unaffectedMediaItem = unaffectedSource.getMediaItem();
    MediaItem mediaItem0 =
        new MediaItem.Builder()
            .setMediaId("0")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("0").build())
            .build();
    MediaItem mediaItem1 =
        new MediaItem.Builder()
            .setMediaId("1")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("1").build())
            .build();
    Player.Listener listener = mock(Player.Listener.class);

    player.prepare();
    player.addListener(listener);
    player.replaceMediaItems(
        /* fromIndex= */ 0, /* toIndex= */ 2, ImmutableList.of(mediaItem0, mediaItem1));

    // Immediate updates from the prepare and replace operations.
    assertThat(player.getMediaItemAt(0)).isEqualTo(mediaItem0);
    assertThat(player.getMediaItemAt(1)).isEqualTo(mediaItem1);
    assertThat(player.getMediaItemAt(2)).isEqualTo(unaffectedMediaItem);
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(listener).onMediaMetadataChanged(new MediaMetadata.Builder().setTitle("0").build());
    verifyNoMoreInteractions(listener);

    // Verify that the preparation finished without another MediaItem or metadata update.
    reset(listener);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(player.getMediaItemAt(0)).isEqualTo(mediaItem0);
    assertThat(player.getMediaItemAt(1)).isEqualTo(mediaItem1);
    assertThat(player.getMediaItemAt(2)).isEqualTo(unaffectedMediaItem);
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    verify(listener, never()).onMediaMetadataChanged(any());
    verify(listener, never()).onMediaItemTransition(any(), anyInt());
    player.release();
  }

  @Test
  public void
      replaceMediaItems_withReplaceableItemsInMediaSourceDuringPlayback_updatesMediaItemsWithoutInterruption()
          throws Exception {
    FakeMediaSource unaffectedSource = new FakeMediaSource();
    FakeMediaSource source0 = new FakeMediaSource();
    source0.setCanUpdateMediaItems(true);
    FakeMediaSource source1 = new FakeMediaSource();
    source1.setCanUpdateMediaItems(true);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.addMediaSources(ImmutableList.of(source0, source1, unaffectedSource));
    MediaItem unaffectedMediaItem = unaffectedSource.getMediaItem();
    MediaItem mediaItem0 =
        new MediaItem.Builder()
            .setMediaId("0")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("0").build())
            .build();
    MediaItem mediaItem1 =
        new MediaItem.Builder()
            .setMediaId("1")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("1").build())
            .build();
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.replaceMediaItems(
        /* fromIndex= */ 0, /* toIndex= */ 2, ImmutableList.of(mediaItem0, mediaItem1));

    // Immediate updates from the replace operation.
    assertThat(player.getMediaItemAt(0)).isEqualTo(mediaItem0);
    assertThat(player.getMediaItemAt(1)).isEqualTo(mediaItem1);
    assertThat(player.getMediaItemAt(2)).isEqualTo(unaffectedMediaItem);
    verify(listener)
        .onTimelineChanged(
            player.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(listener).onMediaMetadataChanged(new MediaMetadata.Builder().setTitle("0").build());
    verifyNoMoreInteractions(listener);

    // Verify that the update causes no immediate interruption.
    reset(listener);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(player.getMediaItemAt(0)).isEqualTo(mediaItem0);
    assertThat(player.getMediaItemAt(1)).isEqualTo(mediaItem1);
    assertThat(player.getMediaItemAt(2)).isEqualTo(unaffectedMediaItem);
    verify(listener, never()).onTimelineChanged(any(), anyInt());
    verify(listener, never()).onMediaMetadataChanged(any());
    verify(listener, never()).onMediaItemTransition(any(), anyInt());
    verify(listener, never()).onPlaybackStateChanged(Player.STATE_BUFFERING);

    // Verify that playback finishes with the expected item and metadata transitions.
    reset(listener);
    advance(player).untilState(Player.STATE_ENDED);

    verify(listener, never()).onTimelineChanged(any(), anyInt());
    verify(listener, times(2)).onMediaMetadataChanged(any());
    verify(listener).onMediaMetadataChanged(new MediaMetadata.Builder().setTitle("1").build());
    verify(listener).onMediaMetadataChanged(MediaMetadata.EMPTY);
    verify(listener, times(2)).onMediaItemTransition(any(), anyInt());
    verify(listener).onMediaItemTransition(mediaItem1, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);
    verify(listener)
        .onMediaItemTransition(unaffectedMediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);
    player.release();
  }

  /**
   * Tests playback suppression for playback with only unsuitable outputs (e.g. builtin speaker) on
   * the Wear OS.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void play_withOnlyUnsuitableOutputsOnWear_shouldSuppressPlayback() throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
    List<Integer> playbackSuppressionList = new ArrayList<>();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @PlayWhenReadyChangeReason int reason) {
            if (playWhenReady) {
              playbackSuppressionList.add(player.getPlaybackSuppressionReason());
            }
          }
        });
    player.prepare();

    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionList)
        .containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT);
    player.release();
  }

  /**
   * Tests no playback suppression for playback with suitable output (e.g. BluetoothA2DP) on the
   * Wear OS.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void play_withAtleastOneSuitableOutputOnWear_shouldNotSuppressPlayback() throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
    List<Integer> playbackSuppressionList = new ArrayList<>();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @PlayWhenReadyChangeReason int reason) {
            if (playWhenReady) {
              playbackSuppressionList.add(player.getPlaybackSuppressionReason());
            }
          }
        });
    player.prepare();

    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionList).containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    player.release();
  }

  /**
   * Tests same playback suppression reason for multiple play calls with only unsuitable output
   * (e.g. builtin speaker) on the Wear OS.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void
      play_callMultipleTimesOnUnsuitableOutputFollowedByPause_shouldRetainSameSuppressionReason()
          throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
    List<Integer> playbackSuppressionList = new ArrayList<>();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @PlayWhenReadyChangeReason int reason) {
            player.pause();
            if (playWhenReady) {
              playbackSuppressionList.add(player.getPlaybackSuppressionReason());
            }
          }
        });
    player.prepare();

    player.play();
    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionList)
        .containsExactly(
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT);
    player.release();
  }

  /** Tests playback suppression for playback on the built-speaker on non-Wear OS surfaces. */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void play_onBuiltinSpeakerWithoutWearPresentAsSystemFeature_shouldNotSuppressPlayback()
      throws Exception {
    setupConnectedAudioOutput(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
    List<Integer> playbackSuppressionList = new ArrayList<>();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @PlayWhenReadyChangeReason int reason) {
            if (playWhenReady) {
              playbackSuppressionList.add(player.getPlaybackSuppressionReason());
            }
          }
        });
    player.prepare();

    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionList).containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    player.release();
  }

  /**
   * Tests playback suppression for playback with only unsuitable audio outputs (e.g. builtin
   * speaker) on Wear OS but {@link
   * ExoPlayer.Builder#setSuppressPlaybackOnUnsuitableOutput(boolean)} is not called with true.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void
      play_withOnlyUnsuitableOutputsWithoutEnablingPlaybackSuppression_shouldNotSuppressPlayback()
          throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
    List<Integer> playbackSuppressionList = new ArrayList<>();
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @PlayWhenReadyChangeReason int reason) {
            if (playWhenReady) {
              playbackSuppressionList.add(player.getPlaybackSuppressionReason());
            }
          }
        });
    player.prepare();

    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionList).containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    player.release();
  }

  /**
   * Tests removal of playback suppression reason as {@link
   * Player#PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT} when a suitable audio output is
   * added.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void addSuitableOutputWhenPlaybackSuppressed_shouldRemovePlaybackSuppression()
      throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    List<Integer> playbackSuppressionList = new ArrayList<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlaybackSuppressionReasonChanged(int playbackSuppressionReason) {
            playbackSuppressionList.add(playbackSuppressionReason);
          }
        });
    player.prepare();
    player.play();
    player.pause();
    advance(player).untilState(Player.STATE_READY);

    addConnectedAudioOutput(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, /* notifyAudioDeviceCallbacks= */ true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionList)
        .containsExactly(
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
            Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    player.release();
  }

  /**
   * Tests no change in the playback suppression reason when an unsuitable audio output is connected
   * while playback was suppressed earlier.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void addUnsuitableOutputWhenPlaybackIsSuppressed_shouldNotRemovePlaybackSuppression()
      throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    addConnectedAudioOutput(AudioDeviceInfo.TYPE_UNKNOWN, /* notifyAudioDeviceCallbacks= */ true);
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList())
        .containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT);
    player.release();
  }

  /**
   * Tests no change in the playback suppression reason when a suitable audio output is added but
   * playback was not suppressed earlier.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void addSuitableOutputWhenPlaybackNotSuppressed_shouldNotRemovePlaybackSuppression()
      throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(AudioDeviceInfo.TYPE_USB_DEVICE);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    addConnectedAudioOutput(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, /* notifyAudioDeviceCallbacks= */ true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList()).isEmpty();
    player.release();
  }

  /**
   * Tests change in the playback suppression reason as {@link
   * Player#PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT} when all the suitable audio outputs
   * have been removed during an ongoing playback.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void removeAllSuitableOutputsWhenPlaybackOngoing_shouldSetPlaybackSuppression()
      throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);

    removeConnectedAudioOutput(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList())
        .containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT);
    player.release();
  }

  /**
   * Tests no change in the playback suppression reason when any unsuitable audio outputs has been
   * removed during an ongoing playback but some suitable audio outputs are still available.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void removeAnyUnsuitableOutputWhenPlaybackOngoing_shouldNotSetPlaybackSuppression()
      throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_UNKNOWN,
        AudioDeviceInfo.TYPE_BUS,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);

    removeConnectedAudioOutput(AudioDeviceInfo.TYPE_UNKNOWN);
    removeConnectedAudioOutput(AudioDeviceInfo.TYPE_BUS);
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList()).isEmpty();
    player.release();
  }

  /**
   * Tests no change in the playback suppression reason when any suitable audio outputs has been
   * removed during an ongoing playback but at least one another suitable audio output is still
   * connected to the device.
   */
  // TODO: remove maxSdk once Robolectric supports MediaRouter2 (b/112049705)
  @Config(maxSdk = 34)
  @Test
  public void
      removeAnySuitableOutputButOneSuitableDeviceStillConnected_shouldNotSetPlaybackSuppression()
          throws Exception {
    addWatchAsSystemFeature();
    setupConnectedAudioOutput(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setSuppressPlaybackOnUnsuitableOutput(true))
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);

    removeConnectedAudioOutput(AudioDeviceInfo.TYPE_BLE_SPEAKER);
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList()).isEmpty();
    player.release();
  }

  /** Tests suppression of playback when no suitable output is found. */
  @Test
  public void verifySuitableOutput_shouldSuppressPlaybackWhenNoSuitableOutputAvailable()
      throws Exception {
    FakeSuitableOutputChecker suitableMediaOutputChecker =
        new FakeSuitableOutputChecker.Builder()
            .setIsSuitableExternalOutputAvailable(/* isSuitableOutputAvailable= */ false)
            .build();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setSuppressPlaybackOnUnsuitableOutput(true)
            .setSuitableOutputChecker(suitableMediaOutputChecker)
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList())
        .containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT);
    player.release();
  }

  /** Tests no occurrences of suppression of playback when situable output is found. */
  @Test
  public void verifySuitableOutput_shouldNotSuppressPlaybackWhenSuitableOutputIsAvailable()
      throws Exception {
    FakeSuitableOutputChecker suitableMediaOutputChecker =
        new FakeSuitableOutputChecker.Builder()
            .setIsSuitableExternalOutputAvailable(/* isSuitableOutputAvailable= */ true)
            .build();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setSuppressPlaybackOnUnsuitableOutput(true)
            .setSuitableOutputChecker(suitableMediaOutputChecker)
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList()).isEmpty();
    player.release();
  }

  /**
   * Tests no occurrences of suppression of playback when playback suppression on unsuitable is
   * disabled.
   */
  @Test
  public void
      verifySuitableOutput_playbackSuppressionOnUnsuitableOutputDisabled_shouldNotSuppressPlayback()
          throws Exception {
    FakeSuitableOutputChecker suitableMediaOutputChecker =
        new FakeSuitableOutputChecker.Builder()
            .setIsSuitableExternalOutputAvailable(/* isSuitableOutputAvailable= */ false)
            .build();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setSuitableOutputChecker(suitableMediaOutputChecker)
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList()).isEmpty();
    player.release();
  }

  /** Tests removal of suppression of playback when a suitable output is added. */
  @Test
  public void verifySuitableOutput_shouldRemovePlaybackSuppressionOnAdditionOfSuitableOutput()
      throws Exception {
    FakeSuitableOutputChecker suitableMediaOutputChecker =
        new FakeSuitableOutputChecker.Builder()
            .setIsSuitableExternalOutputAvailable(/* isSuitableOutputAvailable= */ false)
            .build();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setSuppressPlaybackOnUnsuitableOutput(/* suppressPlaybackOnUnsuitableOutput= */ true)
            .setSuitableOutputChecker(suitableMediaOutputChecker)
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    suitableMediaOutputChecker.updateIsSelectedSuitableOutputAvailableAndNotify(
        /* isSelectedOutputSuitableForPlayback= */ true);
    player.play();
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList())
        .containsExactly(
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
            Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    player.release();
  }

  /** Tests suppression of playback when a suitable output is removed. */
  @Test
  public void verifySuitableOutput_shouldSuppressPlaybackOnRemovalOfSuitableOutput()
      throws Exception {
    FakeSuitableOutputChecker suitableMediaOutputChecker =
        new FakeSuitableOutputChecker.Builder()
            .setIsSuitableExternalOutputAvailable(/* isSuitableOutputAvailable= */ true)
            .build();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setSuppressPlaybackOnUnsuitableOutput(/* suppressPlaybackOnUnsuitableOutput= */ true)
            .setSuitableOutputChecker(suitableMediaOutputChecker)
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    suitableMediaOutputChecker.updateIsSelectedSuitableOutputAvailableAndNotify(
        /* isSelectedOutputSuitableForPlayback= */ false);
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList())
        .containsExactly(Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT);
    player.release();
  }

  /** Tests suppression of playback back again when a suitable output added before is removed. */
  @Test
  public void verifySuitableOutput_shouldSuppressPlaybackAgainAfterRemovalOfAddedSuitableOutput()
      throws Exception {
    FakeSuitableOutputChecker suitableMediaOutputChecker =
        new FakeSuitableOutputChecker.Builder()
            .setIsSuitableExternalOutputAvailable(/* isSuitableOutputAvailable= */ false)
            .build();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setSuppressPlaybackOnUnsuitableOutput(/* suppressPlaybackOnUnsuitableOutput= */ true)
            .setSuitableOutputChecker(suitableMediaOutputChecker)
            .build();
    player.setMediaItem(
        MediaItem.fromUri("asset:///media/mp4/sample_with_increasing_timestamps_360p.mp4"));
    PlaybackSuppressionReasonChangedListener playbackSuppressionReasonChangedListener =
        new PlaybackSuppressionReasonChangedListener();
    player.addListener(playbackSuppressionReasonChangedListener);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_READY);

    suitableMediaOutputChecker.updateIsSelectedSuitableOutputAvailableAndNotify(
        /* isSelectedOutputSuitableForPlayback= */ true);
    suitableMediaOutputChecker.updateIsSelectedSuitableOutputAvailableAndNotify(
        /* isSelectedOutputSuitableForPlayback= */ false);
    player.stop();
    advance(player).untilState(Player.STATE_IDLE);

    assertThat(playbackSuppressionReasonChangedListener.getReasonChangedList())
        .containsExactly(
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
            Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT);
    player.release();
  }

  @Test
  public void pauseAtEndOfMediaItem_withSecondStreamDelayed_playsSuccessfully() throws Exception {
    // Set allowed video joining time to zero so that the renderer is not automatically considered
    // ready when we re-enable it at the transition. Also use IdlingMediaCodecAdapterFactory to
    // better control the timing behavior of the decoding.
    Clock clock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setRenderersFactory(
                new DefaultRenderersFactory(context) {
                  @Override
                  protected void buildVideoRenderers(
                      Context context,
                      @DefaultRenderersFactory.ExtensionRendererMode int extensionRendererMode,
                      MediaCodecSelector mediaCodecSelector,
                      boolean enableDecoderFallback,
                      Handler eventHandler,
                      VideoRendererEventListener eventListener,
                      long allowedVideoJoiningTimeMs,
                      ArrayList<Renderer> out) {
                    out.add(
                        new MediaCodecVideoRenderer.Builder(context)
                            .setCodecAdapterFactory(
                                new IdlingMediaCodecAdapterFactory(context, clock))
                            .setMediaCodecSelector(mediaCodecSelector)
                            .setAllowedJoiningTimeMs(0)
                            .setEnableDecoderFallback(enableDecoderFallback)
                            .setEventHandler(eventHandler)
                            .setEventListener(eventListener)
                            .build());
                  }

                  @Override
                  protected void buildAudioRenderers(
                      Context context,
                      @ExtensionRendererMode int extensionRendererMode,
                      MediaCodecSelector mediaCodecSelector,
                      boolean enableDecoderFallback,
                      AudioSink audioSink,
                      Handler eventHandler,
                      AudioRendererEventListener eventListener,
                      ArrayList<Renderer> out) {
                    out.add(
                        new MediaCodecAudioRenderer(
                            context,
                            new IdlingMediaCodecAdapterFactory(context, clock),
                            mediaCodecSelector,
                            enableDecoderFallback,
                            eventHandler,
                            eventListener,
                            audioSink));
                  }
                })
            .setClock(clock)
            .build();
    player.setPreloadConfiguration(preloadConfigurationsList.get(isPreloadEnabled ? 1 : 0));
    player.setPauseAtEndOfMediaItems(true);
    Surface surface = new Surface(new SurfaceTexture(/* texName= */ 0));
    player.setVideoSurface(surface);
    player.addMediaItem(MediaItem.fromUri(SAMPLE_URI));
    Timeline timeline = new FakeTimeline();
    AtomicBoolean allowStreamRead = new AtomicBoolean();
    MediaSource delayedStreamSource =
        new FakeDelayedMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT, allowStreamRead);
    player.addMediaSource(delayedStreamSource);
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.play();
    player.prepare();
    advance(player).untilPlayWhenReadyIs(false);
    player.play();
    advance(player).untilState(Player.STATE_BUFFERING);
    allowStreamRead.set(true);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();
    surface.release();

    // Verify that playback is paused at the end and buffered at the start of each item.
    verify(listener, times(2))
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ eq(false),
            eq(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM));
    verify(listener, times(2)).onPlaybackStateChanged(Player.STATE_BUFFERING);
  }

  @Test
  public void newlyEnabledRendererMidPlayback_receivesCurrentPlaybackPositionAsStartTime()
      throws Exception {
    AtomicLong startPositionInRendererUs = new AtomicLong();
    AtomicLong rendererOffsetUs = new AtomicLong();
    FakeRenderer newlyEnabledRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            startPositionInRendererUs.set(startPositionUs);
            rendererOffsetUs.set(offsetUs);
          }
        };
    Timeline timeline = new FakeTimeline();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(new FakeRenderer(C.TRACK_TYPE_VIDEO), newlyEnabledRenderer))
            .build();
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, /* disabled= */ true)
            .build());
    player.setMediaSource(
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();

    play(player).untilPositionAtLeast(/* mediaItemIndex= */ 0, /* positionMs= */ 1_250);
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, /* disabled= */ false)
            .build());
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    long expectedStartPositionInRendererUs =
        1_250_000
            + rendererOffsetUs.get()
            + timeline.getWindow(/* windowIndex= */ 0, new Window()).positionInFirstPeriodUs;
    assertThat(startPositionInRendererUs.get()).isEqualTo(expectedStartPositionInRendererUs);
  }

  @Test
  public void newlyEnabledRenderer_timelineIsSetBeforeEnable() throws Exception {
    MediaItem mediaItem = MediaItem.fromUri(SAMPLE_URI);
    ArrayList<Timeline> timelineOnEnabled = new ArrayList<>();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onEnabled(boolean joining, boolean mayRenderStartOfStream) {
            timelineOnEnabled.add(getTimeline());
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer))
            .build();
    player.addMediaItem(mediaItem);
    player.prepare();

    advance(player).untilState(Player.STATE_READY);
    player.release();

    assertThat(timelineOnEnabled).hasSize(1);
    Timeline timeline = timelineOnEnabled.get(0);
    assertThat(timeline.getWindowCount()).isEqualTo(1);
    assertThat(timeline.getWindow(0, new Window()).mediaItem).isSameInstanceAs(mediaItem);
  }

  @Test
  public void changeMediaItemMidPlayback_rendererReceivesNewTimelineBeforeStreamChange()
      throws Exception {
    MediaItem mediaItem1 = MediaItem.fromUri(SAMPLE_URI);
    MediaItem mediaItem2 = MediaItem.fromUri(SAMPLE_URI);
    ArrayList<Timeline> timelinesOnStreamChange = new ArrayList<>();
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId) {
            timelinesOnStreamChange.add(getTimeline());
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer))
            .build();
    player.addMediaItem(mediaItem1);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.setMediaItem(mediaItem2);
    advance(player).untilState(Player.STATE_READY);
    player.release();

    assertThat(timelinesOnStreamChange).hasSize(2);
    assertThat(timelinesOnStreamChange.get(0).getWindow(0, new Window()).mediaItem)
        .isSameInstanceAs(mediaItem1);
    assertThat(timelinesOnStreamChange.get(1).getWindow(0, new Window()).mediaItem)
        .isSameInstanceAs(mediaItem2);
  }

  @Test
  public void changeMediaItemMidPlayback_preparesSuccessfully() throws Exception {
    MediaItem mediaItem1 = new MediaItem.Builder().setUri(SAMPLE_URI).setMediaId("1").build();
    MediaItem mediaItem2 = new MediaItem.Builder().setUri(SAMPLE_URI).setMediaId("2").build();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderersFactory(new DefaultRenderersFactory(context)))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.addMediaItem(mediaItem1);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.setMediaItem(mediaItem2);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.release();

    verify(listener)
        .onMediaItemTransition(
            eq(mediaItem1), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    verify(listener)
        .onMediaItemTransition(
            eq(mediaItem2), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    verify(listener, times(2)).onPlaybackStateChanged(Player.STATE_BUFFERING);
    verify(listener, times(2)).onPlaybackStateChanged(Player.STATE_READY);
  }

  @Test
  public void silenceSkipped_playerEmitOnPositionDiscontinuity() throws Exception {
    Timeline timeline = new FakeTimeline(new TimelineWindowDefinition.Builder().build());
    FakeMediaClockRenderer audioRenderer =
        new FakeMediaClockRenderer(C.TRACK_TYPE_AUDIO) {
          private long startPositionUs;
          private long positionUs;
          private boolean hasPendingReportedSkippedSilence;

          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId) {
            this.startPositionUs = startPositionUs;
            this.positionUs = startPositionUs;
          }

          @Override
          public long getPositionUs() {
            // Continuously increase position to let playback progress, and simulate the silence
            // skip until it reaches some points of time.
            if (positionUs - startPositionUs == 10_000) {
              hasPendingReportedSkippedSilence = true;
              positionUs += 30_000;
            } else {
              positionUs += 10_000;
            }
            return positionUs;
          }

          @Override
          public boolean hasSkippedSilenceSinceLastCall() {
            boolean hasPendingReportedSkippedSilence = this.hasPendingReportedSkippedSilence;
            if (hasPendingReportedSkippedSilence) {
              this.hasPendingReportedSkippedSilence = false;
            }
            return hasPendingReportedSkippedSilence;
          }

          @Override
          public void setPlaybackParameters(PlaybackParameters playbackParameters) {}

          @Override
          public PlaybackParameters getPlaybackParameters() {
            return PlaybackParameters.DEFAULT;
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(audioRenderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);

    player.setMediaSource(new FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    verify(mockPlayerListener)
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SILENCE_SKIP));
    assertThat(audioRenderer.isEnded).isTrue();

    player.release();
  }

  @Test
  public void silenceSkipped_atItemTransition_doesNotHideAutoTransitionDiscontinuity()
      throws Exception {
    FakeMediaClockRenderer audioRenderer =
        new FakeMediaClockRenderer(C.TRACK_TYPE_AUDIO) {
          private long positionUs;

          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId) {
            positionUs = startPositionUs;
          }

          @Override
          public long getPositionUs() {
            // Advance position to make playback progress.
            positionUs += 10_000;
            return positionUs;
          }

          @Override
          public boolean hasSkippedSilenceSinceLastCall() {
            // Continuously report skipped silences to ensure they will overlap with other
            // discontinuities like AUTO_TRANSITION.
            return true;
          }

          @Override
          public void setPlaybackParameters(PlaybackParameters playbackParameters) {}

          @Override
          public PlaybackParameters getPlaybackParameters() {
            return PlaybackParameters.DEFAULT;
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(audioRenderer))
            .build();
    Player.Listener mockPlayerListener = mock(Player.Listener.class);
    player.addListener(mockPlayerListener);

    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    verify(mockPlayerListener, times(2))
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
  }

  @Test
  public void seekToZeroAndTrackSelection_withNonZeroDefaultPosition_startsPlaybackAtZero()
      throws Exception {
    // Create a timeline with a non-zero default position. It's important to use a
    // windowOffsetInFirstPeriodUs of zero to ensure that our later manual seek to zero could be
    // mistaken for the initial placeholder start position of zero
    // (see https://github.com/google/ExoPlayer/issues/9347).
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setUid(new Object())
                .setDynamic(true)
                .setLive(true)
                .setDefaultPositionUs(9_000_000)
                .setWindowPositionInFirstPeriodUs(0)
                .build());
    FakeMediaSource mediaSource =
        new FakeMediaSource(
            timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    // Make sure the player has to use its placeholder values initially.
    mediaSource.setAllowPreparation(false);
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    mediaSource.setAllowPreparation(true);
    advance(player).untilState(Player.STATE_READY);
    long positionAfterPrepare = player.getCurrentPosition();

    // Manually seek back to zero and force to reselect tracks.
    player.seekTo(0);
    player.setTrackSelectionParameters(
        new TrackSelectionParameters.Builder()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, /* disabled= */ true)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    long positionAfterSeek = player.getContentPosition();
    player.release();

    assertThat(positionAfterPrepare).isEqualTo(9000);
    assertThat(positionAfterSeek).isEqualTo(0);
  }

  @Test
  public void repeatingItemWithSameStaticMetadata_keepsMetadata() throws Exception {
    Format formatWithStaticMetadata =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setMetadata(
                new Metadata(
                    new BinaryFrame(/* id= */ "", /* data= */ new byte[0]),
                    new TextInformationFrame(
                        /* id= */ "TT2",
                        /* description= */ null,
                        /* values= */ ImmutableList.of("title"))))
            .build();
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource(new FakeTimeline(), formatWithStaticMetadata));
    player.prepare();
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    player.play();

    // Wait until item repeats.
    advance(player)
        .untilPositionDiscontinuityWithReason(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    MediaMetadata metadataAfterTransition = player.getMediaMetadata();
    player.release();

    assertThat(metadataAfterTransition.title.toString()).isEqualTo("title");
  }

  @Test
  public void setPriority_blocksOtherLowPriorityTasksInPriorityTaskManager() throws Exception {
    PriorityTaskManager priorityTaskManager = new PriorityTaskManager();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setPriorityTaskManager(priorityTaskManager);
    player.setPriority(C.PRIORITY_PLAYBACK);
    // Add a source without EOS so it loads indefinitely.
    player.setMediaSource(
        new FakeMediaSource.Builder()
            .setTimeline(new FakeTimeline())
            .setTrackDataFactory((format, mediaPeriodId) -> ImmutableList.of())
            .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
            .build());
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    priorityTaskManager.add(C.PRIORITY_PLAYBACK + 1); // Higher priority than playback.

    boolean canProcessOtherTask = priorityTaskManager.proceedNonBlocking(C.PRIORITY_PLAYBACK + 1);
    player.setPriority(C.PRIORITY_PLAYBACK + 2);
    boolean canProcessOtherTaskAfterUpdate =
        priorityTaskManager.proceedNonBlocking(C.PRIORITY_PLAYBACK + 1);
    player.release();
    boolean canProcessOtherTaskAfterRelease =
        priorityTaskManager.proceedNonBlocking(C.PRIORITY_PLAYBACK + 1);

    assertThat(canProcessOtherTask).isTrue();
    assertThat(canProcessOtherTaskAfterUpdate).isFalse();
    assertThat(canProcessOtherTaskAfterRelease).isTrue();
  }

  @Test
  public void setPriority_allowsOtherHighPriorityTasksInPriorityTaskManager() throws Exception {
    PriorityTaskManager priorityTaskManager = new PriorityTaskManager();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setPriorityTaskManager(priorityTaskManager);
    player.setPriority(C.PRIORITY_PLAYBACK);
    // Add a source without EOS so it loads indefinitely.
    player.setMediaSource(
        new FakeMediaSource.Builder()
            .setTimeline(new FakeTimeline())
            .setTrackDataFactory((format, mediaPeriodId) -> ImmutableList.of())
            .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
            .build());
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    priorityTaskManager.add(C.PRIORITY_PLAYBACK - 1); // Lower priority than playback.

    boolean canProcessOtherTask = priorityTaskManager.proceedNonBlocking(C.PRIORITY_PLAYBACK + 1);
    player.setPriority(C.PRIORITY_PLAYBACK - 2);
    boolean canProcessOtherTaskAfterUpdate =
        priorityTaskManager.proceedNonBlocking(C.PRIORITY_PLAYBACK - 1);
    player.release();
    boolean canProcessOtherTaskAfterRelease =
        priorityTaskManager.proceedNonBlocking(C.PRIORITY_PLAYBACK - 1);

    assertThat(canProcessOtherTask).isFalse();
    assertThat(canProcessOtherTaskAfterUpdate).isTrue();
    assertThat(canProcessOtherTaskAfterRelease).isTrue();
  }

  @Test
  public void setPriority_sendsSetPriorityMessageToRenderers() throws Exception {
    ArrayList<Pair<Integer, Object>> receivedMessages = new ArrayList<>();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderers(
                new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                  @Override
                  public void handleMessage(@MessageType int messageType, @Nullable Object message)
                      throws ExoPlaybackException {
                    receivedMessages.add(Pair.create(messageType, message));
                    super.handleMessage(messageType, message);
                  }
                })
            .build();

    player.setPriority(C.PRIORITY_DOWNLOAD);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    // Assert default setting and updated setting arrived in the renderer.
    assertThat(receivedMessages)
        .containsAtLeast(
            Pair.create(Renderer.MSG_SET_PRIORITY, C.PRIORITY_PLAYBACK),
            Pair.create(Renderer.MSG_SET_PRIORITY, C.PRIORITY_DOWNLOAD))
        .inOrder();
  }

  @Test
  public void timelineUpdate_currentWindowNoLongerExists_movesToNextWindow() throws Exception {
    FakeTimeline timeline1 =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid("a").build());
    FakeTimeline timeline2 =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid("b").build());
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline1);
    player.setMediaSources(ImmutableList.of(fakeMediaSource, new FakeMediaSource()));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    fakeMediaSource.setNewSourceInfo(timeline2);
    advance(player).untilTimelineChanges();
    int windowIndexAfterUpdate = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(windowIndexAfterUpdate).isEqualTo(1);
  }

  @Test
  public void timelineUpdate_allPeriodsInCurrentWindowChange_keepsCurrentWindow() throws Exception {
    FakeMultiPeriodLiveTimeline liveTimeline1 =
        new FakeMultiPeriodLiveTimeline(
            /* availabilityStartTimeMs= */ 0L,
            /* liveWindowDurationUs= */ 10 * C.MICROS_PER_SECOND,
            /* nowUs= */ 10 * C.MICROS_PER_SECOND,
            /* adSequencePattern= */ new boolean[] {false},
            /* periodDurationMsPattern= */ new long[] {5000},
            /* isContentTimeline= */ true,
            /* populateAds= */ false,
            /* playedAds= */ false);
    FakeMultiPeriodLiveTimeline liveTimeline2 =
        new FakeMultiPeriodLiveTimeline(
            /* availabilityStartTimeMs= */ 0L,
            /* liveWindowDurationUs= */ 10 * C.MICROS_PER_SECOND,
            /* nowUs= */ 10 * C.MICROS_PER_SECOND,
            /* adSequencePattern= */ new boolean[] {false},
            /* periodDurationMsPattern= */ new long[] {5000},
            /* isContentTimeline= */ true,
            /* populateAds= */ false,
            /* playedAds= */ false);
    liveTimeline2.advanceNowUs(20 * C.MICROS_PER_SECOND);
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    FakeMediaSource liveSource = new FakeMediaSource(liveTimeline1);
    player.setMediaSources(ImmutableList.of(liveSource, new FakeMediaSource()));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    liveSource.setNewSourceInfo(liveTimeline2);
    advance(player).untilTimelineChanges();
    int windowIndexAfterUpdate = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(windowIndexAfterUpdate).isEqualTo(0);
  }

  @Test
  public void playbackErrorAndReprepare_withLiveTimelineAllPeriodsReplaced_keepsPlayingLiveSource()
      throws Exception {
    FakeMultiPeriodLiveTimeline liveTimeline1 =
        new FakeMultiPeriodLiveTimeline(
            /* availabilityStartTimeMs= */ 0L,
            /* liveWindowDurationUs= */ 10 * C.MICROS_PER_SECOND,
            /* nowUs= */ 10 * C.MICROS_PER_SECOND,
            /* adSequencePattern= */ new boolean[] {false},
            /* periodDurationMsPattern= */ new long[] {5000},
            /* isContentTimeline= */ true,
            /* populateAds= */ false,
            /* playedAds= */ false);
    FakeMultiPeriodLiveTimeline liveTimeline2 =
        new FakeMultiPeriodLiveTimeline(
            /* availabilityStartTimeMs= */ 0L,
            /* liveWindowDurationUs= */ 10 * C.MICROS_PER_SECOND,
            /* nowUs= */ 10 * C.MICROS_PER_SECOND,
            /* adSequencePattern= */ new boolean[] {false},
            /* periodDurationMsPattern= */ new long[] {5000},
            /* isContentTimeline= */ true,
            /* populateAds= */ false,
            /* playedAds= */ false);
    liveTimeline2.advanceNowUs(20 * C.MICROS_PER_SECOND);
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    FakeMediaSource liveSource = new FakeMediaSource(liveTimeline1);
    player.setMediaSources(ImmutableList.of(liveSource, new FakeMediaSource()));
    player.prepare();

    advance(player).untilState(Player.STATE_READY);
    player
        .createMessage((message, payload) -> {
          throw new IllegalStateException();
        })
        .send();
    advance(player).untilPlayerError();
    liveSource.setNewSourceInfo(liveTimeline2);
    liveSource.setAllowPreparation(false); // Lazily update timeline to simulate new manifest load
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    liveSource.setAllowPreparation(true);
    advance(player).untilState(Player.STATE_READY);
    int mediaItemIndexAfterReprepare = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(mediaItemIndexAfterReprepare).isEqualTo(0);
  }

  // https://github.com/androidx/media/issues/1692
  @Test
  public void setAlarmAudioWithDeviceVolumeControl_exoPlayerIsConstructedWithNoDeviceUpdates()
      throws Exception {
    AtomicBoolean deviceInfoChanged = new AtomicBoolean();
    AtomicBoolean deviceVolumeChanged = new AtomicBoolean();
    Player.Listener listener =
        new Player.Listener() {
          @Override
          public void onDeviceInfoChanged(DeviceInfo deviceInfo) {
            deviceInfoChanged.set(true);
          }

          @Override
          public void onDeviceVolumeChanged(int volume, boolean muted) {
            deviceVolumeChanged.set(true);
          }
        };
    AudioAttributes nonDefaultAudioAttributes =
        new AudioAttributes.Builder()
            .setUsage(C.USAGE_ALARM) // not default (USAGE_MEDIA)
            .build();

    ExoPlayer player =
        new ExoPlayer.Builder(ApplicationProvider.getApplicationContext())
            .setDeviceVolumeControlEnabled(true)
            .setAudioAttributes(nonDefaultAudioAttributes, /* handleAudioFocus= */ false)
            .build();
    player.addListener(listener);
    player.release();

    assertThat(deviceInfoChanged.get()).isFalse();
    assertThat(deviceVolumeChanged.get()).isFalse();
  }

  @Test
  public void playWhenReadyChanges_areForwardedToTrackSelection() throws Exception {
    ArrayList<Boolean> reportedPlayWhenReadyChanges = new ArrayList<>();
    ArrayList<Boolean> playWhenReadyStatesInTrackSelector = new ArrayList<>();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setTrackSelector(
                new FakeTrackSelector(
                    new FakeTrackSelector.FakeTrackSelectionFactory(
                        /* mayReuseTrackSelection= */ false) {
                      @Override
                      protected ExoTrackSelection createTrackSelection(TrackGroup trackGroup) {
                        return new FakeTrackSelection(trackGroup) {
                          @Override
                          public void onPlayWhenReadyChanged(boolean playWhenReady) {
                            super.onPlayWhenReadyChanged(playWhenReady);
                            reportedPlayWhenReadyChanges.add(playWhenReady);
                            playWhenReadyStatesInTrackSelector.add(getPlayWhenReady());
                          }
                        };
                      }
                    }))
            .build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));

    player.setPlayWhenReady(true);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.setPlayWhenReady(false);
    player.setPlayWhenReady(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(reportedPlayWhenReadyChanges).containsExactly(true, false, true).inOrder();
    assertThat(playWhenReadyStatesInTrackSelector).containsExactly(true, false, true).inOrder();
  }

  @Test
  public void playbackSpeedChanges_areForwardedToTrackSelection() throws Exception {
    ArrayList<Float> reportedSpeedChanges = new ArrayList<>();
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setTrackSelector(
                new FakeTrackSelector(
                    new FakeTrackSelector.FakeTrackSelectionFactory(
                        /* mayReuseTrackSelection= */ false) {
                      @Override
                      protected ExoTrackSelection createTrackSelection(TrackGroup trackGroup) {
                        return new FakeTrackSelection(trackGroup) {
                          @Override
                          public void onPlaybackSpeed(float playbackSpeed) {
                            super.onPlaybackSpeed(playbackSpeed);
                            reportedSpeedChanges.add(playbackSpeed);
                          }
                        };
                      }
                    }))
            .build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));

    player.setPlaybackSpeed(2f);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.setPlaybackSpeed(1.5f);
    player.setPlaybackSpeed(1f);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(reportedSpeedChanges).containsExactly(2f, 1.5f, 1f).inOrder();
  }

  @Test
  public void builderBuild_createsInitialAudioSessionId() throws Exception {
    ExoPlayer player = new ExoPlayer.Builder(context).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    int audioSessionIdAfterBuild = player.getAudioSessionId();
    advance(player).untilPendingCommandsAreFullyHandled();
    int audioSessionIdAfterInit = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionIdAfterBuild).isEqualTo(C.AUDIO_SESSION_ID_UNSET);
    assertThat(audioSessionIdAfterInit).isNotEqualTo(C.AUDIO_SESSION_ID_UNSET);
    verify(listener).onAudioSessionIdChanged(audioSessionIdAfterInit);
  }

  @Test
  public void setAudioSessionId_withDefinedId_updatesGetterAndListener() throws Exception {
    ExoPlayer player = new ExoPlayer.Builder(context).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setAudioSessionId(1234);
    int audioSessionId = player.getAudioSessionId();
    // Verify there are no further or duplicated updates.
    advance(player).untilPendingCommandsAreFullyHandled();
    int audioSessionIdAfterIdle = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionId).isEqualTo(1234);
    assertThat(audioSessionIdAfterIdle).isEqualTo(1234);
    verify(listener).onAudioSessionIdChanged(anyInt());
    verify(listener).onAudioSessionIdChanged(1234);
  }

  @Test
  public void setAudioSessionId_withUndefinedId_updatesGetterAndListener() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    advance(player).untilPendingCommandsAreFullyHandled();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    int initialAudioSessionId = player.getAudioSessionId();
    player.setAudioSessionId(C.AUDIO_SESSION_ID_UNSET);
    advance(player).untilPendingCommandsAreFullyHandled();
    int audioSessionId = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionId).isNotEqualTo(initialAudioSessionId);
    verify(listener).onAudioSessionIdChanged(audioSessionId);
  }

  @Test
  public void audioSessionId_manuallySet_isNotOverwrittenByBackgroundGeneration() throws Exception {
    int manualId = 1234;
    // Create a custom renderer to capture all session ID updates sent to the playback thread.
    final List<Integer> receivedIds = Collections.synchronizedList(new ArrayList<>());
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public void handleMessage(int messageType, @Nullable Object message)
              throws ExoPlaybackException {
            if (messageType == Renderer.MSG_SET_AUDIO_SESSION_ID) {
              receivedIds.add((Integer) message);
            }
            super.handleMessage(messageType, message);
          }
        };

    // Setup a paused playback looper to force the race condition.
    HandlerThread playbackThread = new HandlerThread("ExoPlayer:Playback");
    playbackThread.start();
    Looper playbackLooper = playbackThread.getLooper();
    shadowOf(playbackLooper).pause();
    ExoPlayer player =
        new ExoPlayer.Builder(
                context, (handler, video, audio, text, metadata) -> new Renderer[] {audioRenderer})
            .setPlaybackLooper(playbackLooper)
            .build();

    try {
      // Manually set the audio session ID.
      player.setAudioSessionId(manualId);

      // Unpause the looper to process both the auto-generation task and the manual update.
      shadowOf(playbackLooper).unPause();
      advance(player).untilPendingCommandsAreFullyHandled();

      assertThat(receivedIds).hasSize(2);
      assertThat(receivedIds.get(1)).isEqualTo(manualId);
      assertThat(player.getAudioSessionId()).isEqualTo(manualId);
    } finally {
      player.release();
      playbackThread.quit();
    }
  }

  @Test
  public void audioSessionIdChangeInTheAudioSink_propagatesToRenderersAndListener()
      throws Exception {
    AtomicInteger lastConfiguredAudioSessionIdOnVideoRenderer = new AtomicInteger();
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected AudioSink buildAudioSink(
              Context context, boolean enableFloatOutput, boolean enableAudioOutputPlaybackParams) {
            // Create an AudioOutputProvider that ignores the player-provided audio
            // session ID and always sets up playback with its own custom ID.
            return new DefaultAudioSink.Builder(context)
                .setAudioOutputProvider(
                    new AudioTrackAudioOutputProvider.Builder(context)
                        .setAudioTrackBuilderModifier(
                            (builder, outputConfig) -> builder.setSessionId(1234))
                        .build())
                .build();
          }

          @Override
          protected void buildMiscellaneousRenderers(
              Context context,
              Handler eventHandler,
              @ExtensionRendererMode int extensionRendererMode,
              ArrayList<Renderer> out) {
            out.add(
                new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                  @Override
                  public void handleMessage(@MessageType int messageType, @Nullable Object message)
                      throws ExoPlaybackException {
                    if (messageType == Renderer.MSG_SET_AUDIO_SESSION_ID) {
                      lastConfiguredAudioSessionIdOnVideoRenderer.set((int) message);
                    }
                    super.handleMessage(messageType, message);
                  }
                });
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    MediaSource source =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(source);

    player.prepare();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> lastConfiguredAudioSessionIdOnVideoRenderer.get() == 1234);
    int audioSessionIdAtEnd = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionIdAtEnd).isEqualTo(1234);
    assertThat(lastConfiguredAudioSessionIdOnVideoRenderer.get()).isEqualTo(1234);
    verify(listener).onAudioSessionIdChanged(1234);
  }

  @Test
  public void multipleAudioSessionIdChangesOnPlayer_propagatesToRenderersAndListener()
      throws Exception {
    ArrayList<Integer> configuredAudioSessionIdsOnVideoRenderer = new ArrayList<>();
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected void buildMiscellaneousRenderers(
              Context context,
              Handler eventHandler,
              @ExtensionRendererMode int extensionRendererMode,
              ArrayList<Renderer> out) {
            out.add(
                new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                  @Override
                  public void handleMessage(@MessageType int messageType, @Nullable Object message)
                      throws ExoPlaybackException {
                    if (messageType == Renderer.MSG_SET_AUDIO_SESSION_ID) {
                      configuredAudioSessionIdsOnVideoRenderer.add((int) message);
                    }
                    super.handleMessage(messageType, message);
                  }
                });
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    advance(player).untilPendingCommandsAreFullyHandled();
    configuredAudioSessionIdsOnVideoRenderer.clear(); // Clear initial audio session id from list.
    MediaSource source =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(source);
    player.play();

    player.prepare();
    player.setAudioSessionId(12);
    player.setAudioSessionId(34);
    player.setAudioSessionId(56);
    advance(player).untilState(Player.STATE_ENDED);
    int audioSessionIdAtEnd = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionIdAtEnd).isEqualTo(56);
    assertThat(configuredAudioSessionIdsOnVideoRenderer).containsExactly(12, 34, 56).inOrder();
    ArgumentCaptor<Integer> listenerIds = ArgumentCaptor.forClass(Integer.class);
    verify(listener, times(3)).onAudioSessionIdChanged(listenerIds.capture());
    assertThat(listenerIds.getAllValues()).containsExactly(12, 34, 56).inOrder();
  }

  @Test
  public void multipleAudioRenderers_listenerRegisteredOnEnabledRendererOnly() throws Exception {
    DefaultAudioSink defaultAudioSink = new DefaultAudioSink.Builder(context).build();
    TestAudioSink testAudioSink = new TestAudioSink(defaultAudioSink);
    AudioRendererEventListener listenerA = mock(AudioRendererEventListener.class);
    AudioRendererEventListener listenerB = mock(AudioRendererEventListener.class);
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected void buildAudioRenderers(
              Context context,
              @ExtensionRendererMode int extensionRendererMode,
              MediaCodecSelector mediaCodecSelector,
              boolean enableDecoderFallback,
              AudioSink audioSinkParam,
              Handler eventHandler,
              AudioRendererEventListener eventListener,
              ArrayList<Renderer> out) {
            out.add(
                new MediaCodecAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    listenerA,
                    testAudioSink));
            out.add(
                new MediaCodecAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    listenerB,
                    testAudioSink));
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    player.play();

    advance(player).untilState(Player.STATE_READY);
    testAudioSink.listener.onAudioSinkError(new Exception("Test Error"));
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    verify(listenerA).onAudioSinkError(any());
    verify(listenerB, never()).onAudioSinkError(any());
  }

  @Test
  public void listenerUpdatedOnRendererSwitch() throws Exception {
    DefaultAudioSink defaultAudioSink = new DefaultAudioSink.Builder(context).build();
    TestAudioSink testAudioSink = new TestAudioSink(defaultAudioSink);
    AudioRendererEventListener listenerA = mock(AudioRendererEventListener.class);
    AudioRendererEventListener listenerB = mock(AudioRendererEventListener.class);
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected void buildAudioRenderers(
              Context context,
              @ExtensionRendererMode int extensionRendererMode,
              MediaCodecSelector mediaCodecSelector,
              boolean enableDecoderFallback,
              AudioSink audioSinkParam,
              Handler eventHandler,
              AudioRendererEventListener eventListener,
              ArrayList<Renderer> out) {
            out.add(
                new MediaCodecAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    listenerA,
                    testAudioSink) {
                  @Override
                  protected @Capabilities int supportsFormat(
                      MediaCodecSelector mediaCodecSelector, Format format)
                      throws DecoderQueryException {
                    if (MimeTypes.AUDIO_AAC.equals(format.sampleMimeType)) {
                      return RendererCapabilities.create(C.FORMAT_HANDLED);
                    }
                    return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
                  }
                });
            out.add(
                new MediaCodecAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    listenerB,
                    testAudioSink) {
                  @Override
                  protected @Capabilities int supportsFormat(
                      MediaCodecSelector mediaCodecSelector, Format format)
                      throws DecoderQueryException {
                    if (MimeTypes.AUDIO_OPUS.equals(format.sampleMimeType)) {
                      return RendererCapabilities.create(C.FORMAT_HANDLED);
                    }
                    return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
                  }
                });
          }
        };

    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory))
            .build();
    Format formatA =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    Format formatB =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build();
    MediaSource sourceA = new FakeMediaSource(new FakeTimeline(), formatA);
    MediaSource sourceB = new FakeMediaSource(new FakeTimeline(), formatB);
    player.setMediaSources(ImmutableList.of(sourceA, sourceB));
    player.prepare();
    player.play();

    advance(player).untilState(Player.STATE_READY);
    testAudioSink.listener.onAudioSinkError(new Exception("Test Error A"));
    advance(player).untilPendingCommandsAreFullyHandled();

    verify(listenerA).onAudioSinkError(any());
    verify(listenerB, never()).onAudioSinkError(any());
    reset(listenerA);
    reset(listenerB);

    player.seekToNextMediaItem();
    advance(player).untilState(Player.STATE_READY);
    testAudioSink.listener.onAudioSinkError(new Exception("Test Error B"));
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    verify(listenerA, never()).onAudioSinkError(any());
    verify(listenerB).onAudioSinkError(any());
  }

  @Test
  public void
      play_periodTransitionToSubsequentMediaClockRendererWhileOutgoingStillRendering_playsToEnd()
          throws Exception {
    Format formatAac =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    Format formatOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build();
    FakeMediaClockRenderer aacRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_AAC, /* waitForStreamEndPositionBeforeEnding= */ true);
    FakeMediaClockRenderer opusRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_OPUS, /* waitForStreamEndPositionBeforeEnding= */ true);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(aacRenderer, opusRenderer))
            .build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(500_000).build());
    MediaSource sourceA =
        new FakeMediaSource.Builder()
            .setTimeline(periodTimeline)
            .setTrackDataFactory((unusedFormat, unusedMediaPeriodId) ->
                ImmutableList.of(
                    oneByteSample(
                        TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                        C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(
                        TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US + 300_000,
                        C.BUFFER_FLAG_KEY_FRAME),
                    END_OF_STREAM_ITEM))
            .setFormats(formatAac)
            .build();
    MediaSource sourceB = new FakeMediaSource(periodTimeline, formatOpus);
    player.setMediaSources(ImmutableList.of(sourceA, sourceB));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus);
  }

  @Test
  public void play_periodTransitionToEarlierIndexedMediaClockRenderer_playsToEnd()
      throws Exception {
    Format formatAac =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    Format formatOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build();
    FakeMediaClockRenderer opusRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_OPUS, /* waitForStreamEndPositionBeforeEnding= */ false);
    FakeMediaClockRenderer aacRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_AAC, /* waitForStreamEndPositionBeforeEnding= */ false);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(opusRenderer, aacRenderer))
            .build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    MediaSource sourceA = new FakeMediaSource(periodTimeline, formatAac);
    MediaSource sourceB = new FakeMediaSource(periodTimeline, formatOpus);
    player.setMediaSources(ImmutableList.of(sourceA, sourceB));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus);
  }

  @Test
  public void
      play_fastRendererAdvancingTwoPeriodsAhead_doesNotBlockEnablingRendererOnIntermediatePeriod()
          throws Exception {
    Format formatAac =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    Format formatOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build();
    FakeRenderer videoRenderer =
        createDelayedEndVideoRenderer(MimeTypes.VIDEO_H264, /* streamDurationUs= */ 500_000);
    FakeMediaClockRenderer aacRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_AAC, /* waitForStreamEndPositionBeforeEnding= */ true);
    FakeMediaClockRenderer opusRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_OPUS, /* waitForStreamEndPositionBeforeEnding= */ true);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, aacRenderer, opusRenderer))
            .build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(500_000).build());
    MediaSource source1 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatAac);
    MediaSource source2 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatOpus);
    MediaSource source3 = new FakeMediaSource(periodTimeline, formatOpus);
    player.setMediaSources(ImmutableList.of(source1, source2, source3));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoRenderer.getFormatsRead())
        .containsExactly(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus, formatOpus);
  }

  @Test
  public void play_periodTransitionAcrossThreePeriodsWithAlternatingMediaClockRenderers_playsToEnd()
      throws Exception {
    Format formatAac =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    Format formatOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build();
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeMediaClockRenderer aacRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_AAC, /* waitForStreamEndPositionBeforeEnding= */ true);
    FakeMediaClockRenderer opusRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_OPUS, /* waitForStreamEndPositionBeforeEnding= */ true);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, aacRenderer, opusRenderer))
            .build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(500_000).build());
    MediaSource source1 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatAac);
    MediaSource source2 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatOpus);
    MediaSource source3 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatAac);
    player.setMediaSources(ImmutableList.of(source1, source2, source3));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoRenderer.getFormatsRead())
        .containsExactly(
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac, formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus);
  }

  @Test
  public void
      play_periodTransitionWithPrerollWhileOtherRendererStillReadingFirstPeriod_reEnablesRendererEarly()
          throws Exception {
    assumeTrue(perStreamMediaProgressionEnabled);
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    MediaSource mediaSource1 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    MediaSource mediaSource2 =
        createFakeMediaSourceWithInitialDiscontinuity(
            periodTimeline, ExoPlayerTestRunner.AUDIO_FORMAT);
    AtomicBoolean allowVideoToProcessBuffer = new AtomicBoolean(false);
    AtomicBoolean audioReEnabledForPeriod2WhileVideoStillReadingPeriod1 = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected boolean shouldProcessBuffer(long bufferTimeUs, long playbackPositionUs) {
            return allowVideoToProcessBuffer.get()
                && super.shouldProcessBuffer(bufferTimeUs, playbackPositionUs);
          }
        };
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
              throws ExoPlaybackException {
            super.onEnabled(joining, mayRenderStartOfStream);
            if (enabledCount == 2 && !videoRenderer.hasReadStreamToEnd()) {
              audioReEnabledForPeriod2WhileVideoStillReadingPeriod1.set(true);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(audioReEnabledForPeriod2WhileVideoStillReadingPeriod1::get);
    allowVideoToProcessBuffer.set(true);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioReEnabledForPeriod2WhileVideoStillReadingPeriod1.get()).isTrue();
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
  }

  @Test
  public void
      play_pauseAndResumeAfterRendererReEnabledEarlyForNextPeriod_doesNotStartRendererBeforePeriodTransition()
          throws Exception {
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    FakeMediaSource mediaSource1 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaSource mediaSource2 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onPositionReset(
              long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
              throws ExoPlaybackException {
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
            setCurrentStreamFinal();
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> audioRenderer.enabledCount == 2);
    player.pause();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int audioStateAfterPauseAndResumeInPeriod1 = audioRenderer.getState();
    advance(player).untilPositionAtLeast(/* mediaItemIndex= */ 1, /* positionMs= */ 50);
    @Renderer.State int audioStateDuringPeriod2 = audioRenderer.getState();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(audioStateAfterPauseAndResumeInPeriod1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(audioStateDuringPeriod2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_rendererReEnabledOnThirdPeriodAfterEmptySecondPeriod_doesNotStartDuringSecondPeriod()
          throws Exception {
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    FakeMediaSource mediaSource1 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaPeriod.TrackDataFactory emptyAudioTrackDataFactory =
        (format, mediaPeriodId) ->
            Objects.equals(format, ExoPlayerTestRunner.AUDIO_FORMAT)
                ? ImmutableList.of(END_OF_STREAM_ITEM)
                : ImmutableList.of(
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM);
    FakeMediaSource mediaSource2 =
        new FakeMediaSource.Builder()
            .setTimeline(periodTimeline)
            .setTrackDataFactory(emptyAudioTrackDataFactory)
            .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
            .build();
    FakeMediaSource mediaSource3 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            isEnded = false;
          }
        };
    AtomicBoolean audioStartedForPeriod3 = new AtomicBoolean();
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onPositionReset(
              long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
              throws ExoPlaybackException {
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
            setCurrentStreamFinal();
          }

          @Override
          protected void onStarted() throws ExoPlaybackException {
            super.onStarted();
            if (enabledCount == 3) {
              audioStartedForPeriod3.set(true);
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> audioRenderer.enabledCount == 3);
    @Renderer.State int audioStateDuringPeriod1 = audioRenderer.getState();
    advance(player).untilPositionAtLeast(/* mediaItemIndex= */ 1, /* positionMs= */ 50);
    @Renderer.State int audioStateDuringPeriod2 = audioRenderer.getState();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioRenderer.enabledCount).isEqualTo(3);
    assertThat(audioStateDuringPeriod1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(audioStateDuringPeriod2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(audioStartedForPeriod3.get()).isTrue();
  }

  @Test
  public void
      play_rendererReEnabledOnSecondPeriodAndReplacedStreamForThirdPeriod_startsDuringSecondPeriod()
          throws Exception {
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    FakeMediaSource mediaSource1 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaSource mediaSource2 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaSource mediaSource3 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            isEnded = false;
          }
        };
    AtomicInteger audioStreamChangedCount = new AtomicInteger();
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            isEnded = false;
            audioStreamChangedCount.incrementAndGet();
          }

          @Override
          protected void onPositionReset(
              long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
              throws ExoPlaybackException {
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
            if (enabledCount == 1) {
              setCurrentStreamFinal();
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> audioStreamChangedCount.get() == 3);
    @Renderer.State int audioStateDuringPeriod1 = audioRenderer.getState();
    advance(player).untilPositionAtLeast(/* mediaItemIndex= */ 1, /* positionMs= */ 50);
    @Renderer.State int audioStateDuringPeriod2 = audioRenderer.getState();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(audioStreamChangedCount.get()).isEqualTo(3);
    assertThat(audioStateDuringPeriod1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(audioStateDuringPeriod2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_periodTransitionWithPrerollOnBothStreamsWhileVideoStillRenderingFirstPeriod_reEnablesAudioEarly()
          throws Exception {
    assumeTrue(perStreamMediaProgressionEnabled);
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    FakeMediaSource mediaSource1 =
        new FakeMediaSource(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    FakeMediaSource mediaSource2 =
        createFakeMediaSourceWithInitialDiscontinuity(
            periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return super.isEnded() && allowVideoEndOfStream.get();
          }
        };
    FakeRenderer audioRenderer = new FakeRenderer(C.TRACK_TYPE_AUDIO);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> audioRenderer.enabledCount == 2);
    int videoEnabledCountWhenAudioReEnabled = videoRenderer.enabledCount;
    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoEnabledCountWhenAudioReEnabled).isEqualTo(1);
    assertThat(videoRenderer.enabledCount).isEqualTo(2);
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
  }

  @Test
  public void
      play_periodTransitionToAudioOnlyPeriodWhileVideoStillRenderingFirstPeriod_enablesIncomingAudioRendererEarly()
          throws Exception {
    assumeTrue(perStreamMediaProgressionEnabled);
    Format formatAac =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    Format formatOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    FakeMediaSource mediaSource1 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatAac);
    FakeMediaSource mediaSource2 = new FakeMediaSource(periodTimeline, formatOpus);
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public boolean isEnded() {
            return super.isEnded() && allowVideoEndOfStream.get();
          }
        };
    FakeRenderer aacRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public @Capabilities int supportsFormat(Format format) {
            return Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_AAC)
                ? RendererCapabilities.create(C.FORMAT_HANDLED)
                : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
          }
        };
    FakeRenderer opusRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public @Capabilities int supportsFormat(Format format) {
            return Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_OPUS)
                ? RendererCapabilities.create(C.FORMAT_HANDLED)
                : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, aacRenderer, opusRenderer))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> opusRenderer.enabledCount == 1);
    @Renderer.State int videoStateWhenOpusEnabled = videoRenderer.getState();
    boolean videoHasReadStreamToEndWhenOpusEnabled = videoRenderer.hasReadStreamToEnd();
    @Renderer.State int aacStateWhenOpusEnabled = aacRenderer.getState();
    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoStateWhenOpusEnabled).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoHasReadStreamToEndWhenOpusEnabled).isTrue();
    assertThat(aacStateWhenOpusEnabled).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(opusRenderer.enabledCount).isEqualTo(1);
    assertThat(videoRenderer.getFormatsRead()).containsExactly(ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus);
  }

  @Test
  public void
      play_adTransitionReducingPlaybackSpeedWithEarlierIndexedMediaClockRenderer_playsToEnd()
          throws Exception {
    Format formatAac =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    Format formatOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build();
    FakeMediaClockRenderer opusRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_OPUS, /* waitForStreamEndPositionBeforeEnding= */ false);
    FakeMediaClockRenderer aacRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_AAC, /* waitForStreamEndPositionBeforeEnding= */ false);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(opusRenderer, aacRenderer))
            .build();
    Timeline contentTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDurationUs(16 * C.MICROS_PER_SECOND)
                .setWindowPositionInFirstPeriodUs(0)
                .build());
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(/* adsId= */ new Object(), /* adGroupTimesUs...= */ 0)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0,
                /* adIndexInAdGroup= */ 0,
                MediaItem.fromUri("https://google.com/ad"))
            .withAdDurationsUs(/* adGroupIndex= */ 0, /* adDurationsUs...= */ 500_000);
    Timeline adTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDurationUs(500_000)
                .setWindowPositionInFirstPeriodUs(0)
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState))
                .build());
    MediaSource source1 = new FakeMediaSource(contentTimeline, formatAac);
    MediaSource source2 = new FakeMediaSource(adTimeline, formatOpus);
    player.setMediaSources(ImmutableList.of(source1, source2));
    player.setPlaybackSpeed(2.0f);

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> !opusRenderer.getFormatsRead().isEmpty());
    long positionWhenAdRendererEnabledMs = player.getCurrentPosition();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(positionWhenAdRendererEnabledMs).isLessThan(6_000);
    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus, formatOpus);
  }

  @Test
  public void play_withNonPreparedSecondPeriodAndThirdPeriod_doesNotSkipSecondPeriodWhenPrepared()
      throws Exception {
    Timeline periodTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(10_000)
                .build());
    Format videoFormat1 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v1").build();
    Format audioFormat1 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a1").build();
    Format videoFormat2 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v2").build();
    Format audioFormat2 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a2").build();
    Format videoFormat3 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v3").build();
    Format audioFormat3 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a3").build();
    FakeMediaSource mediaSource1 = new FakeMediaSource(periodTimeline, videoFormat1, audioFormat1);
    FakeMediaSource mediaSource2 =
        new FakeMediaSource.Builder()
            .setTimeline(periodTimeline)
            .setTrackDataFactory(
                FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(
                    /* sampleTimeUs= */ 500_000))
            .setFormats(videoFormat2, audioFormat2)
            .build();
    mediaSource2.setPeriodDefersOnPreparedCallback(true);
    FakeMediaSource mediaSource3 =
        new FakeMediaSource.Builder()
            .setTimeline(periodTimeline)
            .setTrackDataFactory(
                FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(
                    /* sampleTimeUs= */ 500_000))
            .setFormats(videoFormat3, audioFormat3)
            .build();
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean videoDisabledOnce = new AtomicBoolean(false);
    AtomicBoolean videoPositionPastThirdPeriodStart = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            super.render(positionUs, elapsedRealtimeUs);
            if (positionUs - getStreamOffsetUs() >= 25_000L) {
              videoPositionPastThirdPeriodStart.set(true);
            }
          }

          @Override
          public boolean isReady() {
            return super.isReady() || super.isEnded();
          }

          @Override
          public boolean isEnded() {
            return super.isEnded() && allowVideoEndOfStream.get();
          }

          @Override
          protected void onDisabled() {
            super.onDisabled();
            videoDisabledOnce.set(true);
          }
        };
    AtomicBoolean audioDisabledOnce = new AtomicBoolean(false);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onDisabled() {
            super.onDisabled();
            audioDisabledOnce.set(true);
          }
        };
    LoadControl loadControl =
        new DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                /* bufferForPlaybackMs= */ 0,
                /* bufferForPlaybackAfterRebufferMs= */ 0)
            .build();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, audioRenderer)
                    .setLoadControl(loadControl))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(videoPositionPastThirdPeriodStart::get);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    allowVideoEndOfStream.set(true);
    advance(player)
        .untilBackgroundThreadCondition(() -> audioDisabledOnce.get() && videoDisabledOnce.get());
    ((FakeMediaPeriod) mediaSource2.getLastCreatedActiveMediaPeriod()).setPreparationComplete();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoRenderer.getFormatsRead())
        .containsExactly(videoFormat1, videoFormat2, videoFormat3)
        .inOrder();
    assertThat(audioRenderer.getFormatsRead())
        .containsExactly(audioFormat1, audioFormat2, audioFormat3)
        .inOrder();
  }

  @Test
  public void play_withNonPreparedEmptySecondPeriodAndThirdPeriod_doesNotGetStuckWhenPrepared()
      throws Exception {
    Timeline periodTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(10_000)
                .build());
    Format videoFormat1 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v1").build();
    Format audioFormat1 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a1").build();
    Format videoFormat3 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v3").build();
    Format audioFormat3 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a3").build();
    FakeMediaSource mediaSource1 = new FakeMediaSource(periodTimeline, videoFormat1, audioFormat1);
    FakeMediaSource mediaSource2 = new FakeMediaSource(periodTimeline);
    mediaSource2.setPeriodDefersOnPreparedCallback(true);
    FakeMediaSource mediaSource3 =
        new FakeMediaSource.Builder()
            .setTimeline(periodTimeline)
            .setTrackDataFactory(
                FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(
                    /* sampleTimeUs= */ 500_000))
            .setFormats(videoFormat3, audioFormat3)
            .build();
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean videoDisabledOnce = new AtomicBoolean(false);
    AtomicBoolean videoPositionPastThirdPeriodStart = new AtomicBoolean(false);
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            super.render(positionUs, elapsedRealtimeUs);
            if (positionUs - getStreamOffsetUs() >= 25_000L) {
              videoPositionPastThirdPeriodStart.set(true);
            }
          }

          @Override
          public boolean isReady() {
            return super.isReady() || super.isEnded();
          }

          @Override
          public boolean isEnded() {
            return super.isEnded() && allowVideoEndOfStream.get();
          }

          @Override
          protected void onDisabled() {
            super.onDisabled();
            videoDisabledOnce.set(true);
          }
        };
    AtomicBoolean audioDisabledOnce = new AtomicBoolean(false);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onDisabled() {
            super.onDisabled();
            audioDisabledOnce.set(true);
          }
        };
    LoadControl loadControl =
        new DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                /* bufferForPlaybackMs= */ 0,
                /* bufferForPlaybackAfterRebufferMs= */ 0)
            .build();
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, audioRenderer)
                    .setLoadControl(loadControl))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));

    player.prepare();
    player.play();
    advance(player).untilBackgroundThreadCondition(videoPositionPastThirdPeriodStart::get);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    allowVideoEndOfStream.set(true);
    advance(player)
        .untilBackgroundThreadCondition(() -> audioDisabledOnce.get() && videoDisabledOnce.get());
    ((FakeMediaPeriod) mediaSource2.getLastCreatedActiveMediaPeriod()).setPreparationComplete();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoRenderer.getFormatsRead())
        .containsExactly(videoFormat1, videoFormat3)
        .inOrder();
    assertThat(audioRenderer.getFormatsRead())
        .containsExactly(audioFormat1, audioFormat3)
        .inOrder();
  }

  @Test
  public void
      play_withDisabledRendererAndFastRendererAdvancingAcrossMultiplePeriods_playsAllPeriods()
          throws Exception {
    Timeline periodTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(100_000)
                .build());
    Format videoFormat1 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v1").build();
    Format audioFormat1 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a1").build();
    Format videoFormat2 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v2").build();
    Format audioFormat2 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a2").build();
    Format videoFormat3 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v3").build();
    Format audioFormat3 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a3").build();
    Format textFormat3 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.TEXT_VTT)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .setId("t3")
            .build();
    FakeMediaSource mediaSource1 =
        new FakeMediaSource.Builder()
            .setTimeline(periodTimeline)
            .setTrackDataFactory((format, mediaPeriodId) ->
                format.equals(videoFormat1)
                    ? ImmutableList.of(
                        oneByteSample(0, C.BUFFER_FLAG_KEY_FRAME),
                        oneByteSample(300_000, C.BUFFER_FLAG_KEY_FRAME),
                        END_OF_STREAM_ITEM)
                    : ImmutableList.of(
                        oneByteSample(0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM))
            .setFormats(videoFormat1, audioFormat1)
            .build();
    FakeMediaSource mediaSource2 = new FakeMediaSource(periodTimeline, videoFormat2, audioFormat2);
    FakeMediaSource mediaSource3 =
        new FakeMediaSource(periodTimeline, videoFormat3, audioFormat3, textFormat3);
    FakeRenderer videoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected boolean shouldProcessBuffer(long bufferTimeUs, long playbackPositionUs) {
            return true;
          }
        };
    FakeRenderer textRenderer = new FakeRenderer(C.TRACK_TYPE_TEXT);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context)
                    .setRenderers(videoRenderer, audioRenderer, textRenderer))
            .build();
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2, mediaSource3));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoRenderer.getFormatsRead())
        .containsExactly(videoFormat1, videoFormat2, videoFormat3)
        .inOrder();
    assertThat(audioRenderer.getFormatsRead())
        .containsExactly(audioFormat1, audioFormat2, audioFormat3)
        .inOrder();
    assertThat(textRenderer.getFormatsRead()).containsExactly(textFormat3);
  }

  @Test
  public void
      play_periodTransitionWithSecondPeriodInitialDiscontinuity_resetsRenderersAtTransitionInsteadOfAfter()
          throws Exception {
    AtomicInteger audioStreamChangedCount = new AtomicInteger(0);
    AtomicInteger audioStreamChangedCountWhileVideoReadingFirstPeriod = new AtomicInteger(-1);
    AtomicInteger videoPositionResetCount = new AtomicInteger(0);
    AtomicInteger audioPositionResetCount = new AtomicInteger(0);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onStreamChanged(
              Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
              throws ExoPlaybackException {
            super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
            audioStreamChangedCount.incrementAndGet();
          }

          @Override
          protected void onPositionReset(
              long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
              throws ExoPlaybackException {
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
            if (getState() == STATE_STARTED) {
              audioPositionResetCount.incrementAndGet();
            }
          }
        };
    FakeRenderer videoRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          protected boolean shouldProcessBuffer(long bufferTimeUs, long playbackPositionUs) {
            if (!audioRenderer.hasReadStreamToEnd()) {
              return false;
            }
            audioStreamChangedCountWhileVideoReadingFirstPeriod.compareAndSet(
                -1, audioStreamChangedCount.get());
            return true;
          }

          @Override
          protected void onPositionReset(
              long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
              throws ExoPlaybackException {
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
            if (getState() == STATE_STARTED) {
              videoPositionResetCount.incrementAndGet();
            }
          }
        };
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setRenderers(videoRenderer, audioRenderer))
            .build();
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT) {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            FakeMediaPeriod mediaPeriod =
                (FakeMediaPeriod) super.createPeriod(id, allocator, startPositionUs);
            mediaPeriod.setSupportsStreamPrerollFlags(false);
            mediaPeriod.setDiscontinuityPositionUs(0);
            return mediaPeriod;
          }
        };
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(audioStreamChangedCountWhileVideoReadingFirstPeriod.get()).isEqualTo(1);
    assertThat(videoRenderer.enabledCount).isEqualTo(2);
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
    assertThat(videoPositionResetCount.get()).isEqualTo(0);
    assertThat(audioPositionResetCount.get()).isEqualTo(0);
  }

  @Test
  public void multipleAudioSessionIdChangesOnAudioRenderer_propagatesToRenderersAndListener()
      throws Exception {
    ArrayList<Integer> configuredAudioSessionIdsOnAudioRenderer = new ArrayList<>();
    ArrayList<Integer> configuredAudioSessionIdsOnVideoRenderer = new ArrayList<>();
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected void buildAudioRenderers(
              Context context,
              @ExtensionRendererMode int extensionRendererMode,
              MediaCodecSelector mediaCodecSelector,
              boolean enableDecoderFallback,
              AudioSink audioSink,
              Handler eventHandler,
              AudioRendererEventListener eventListener,
              ArrayList<Renderer> out) {
            out.add(
                new FakeRenderer(C.TRACK_TYPE_AUDIO) {
                  @Override
                  public void handleMessage(@MessageType int messageType, @Nullable Object message)
                      throws ExoPlaybackException {
                    if (messageType == Renderer.MSG_SET_AUDIO_SESSION_ID) {
                      configuredAudioSessionIdsOnAudioRenderer.add((int) message);
                    }
                    super.handleMessage(messageType, message);
                  }

                  @Override
                  protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
                      throws ExoPlaybackException {
                    super.onEnabled(joining, mayRenderStartOfStream);
                    eventHandler.post(() -> eventListener.onAudioSessionIdChanged(12));
                    eventHandler.post(() -> eventListener.onAudioSessionIdChanged(34));
                    eventHandler.post(() -> eventListener.onAudioSessionIdChanged(56));
                  }
                });
          }

          @Override
          protected void buildVideoRenderers(
              Context context,
              @ExtensionRendererMode int extensionRendererMode,
              MediaCodecSelector mediaCodecSelector,
              boolean enableDecoderFallback,
              Handler eventHandler,
              VideoRendererEventListener eventListener,
              long allowedVideoJoiningTimeMs,
              ArrayList<Renderer> out) {
            out.add(
                new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                  @Override
                  public void handleMessage(@MessageType int messageType, @Nullable Object message)
                      throws ExoPlaybackException {
                    if (messageType == Renderer.MSG_SET_AUDIO_SESSION_ID) {
                      configuredAudioSessionIdsOnVideoRenderer.add((int) message);
                    }
                    super.handleMessage(messageType, message);
                  }
                });
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    advance(player).untilPendingCommandsAreFullyHandled();
    // Clear initial audio session id from output lists.
    configuredAudioSessionIdsOnAudioRenderer.clear();
    configuredAudioSessionIdsOnVideoRenderer.clear();
    MediaSource source =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(source);
    player.play();

    player.prepare();
    advance(player).untilState(Player.STATE_ENDED);
    int audioSessionIdAtEnd = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionIdAtEnd).isEqualTo(56);
    assertThat(configuredAudioSessionIdsOnVideoRenderer).containsExactly(12, 34, 56).inOrder();
    assertThat(configuredAudioSessionIdsOnAudioRenderer).containsExactly(12, 34, 56).inOrder();
    ArgumentCaptor<Integer> listenerIds = ArgumentCaptor.forClass(Integer.class);
    verify(listener, times(3)).onAudioSessionIdChanged(listenerIds.capture());
    assertThat(listenerIds.getAllValues()).containsExactly(12, 34, 56).inOrder();
  }

  @Test
  public void audioSessionIdChangeInDefaultAudioSinkAndPlayer_onlyCreatesAudioTrackOnce()
      throws Exception {
    AtomicInteger audioTrackCreateCount = new AtomicInteger();
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected AudioSink buildAudioSink(
              Context context, boolean enableFloatOutput, boolean enableAudioOutputPlaybackParams) {
            // Create an AudioOutputProvider that ignores the player-provided audio
            // session ID and always sets up playback with its own custom ID.
            return new DefaultAudioSink.Builder(context)
                .setAudioOutputProvider(
                    new AudioTrackAudioOutputProvider.Builder(context)
                        .setAudioTrackBuilderModifier((builder, outputConfig) -> {
                          audioTrackCreateCount.incrementAndGet();
                          builder.setSessionId(1234);
                        })
                        .build())
                .build();
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    advance(player).untilPendingCommandsAreFullyHandled();
    FakeTimeline timeline = new FakeTimeline();
    long firstSampleTimeUs =
        timeline.getWindow(/* windowIndex= */ 0, new Window()).positionInFirstPeriodUs;
    // Use more than one sample so the audio track actually needs to be re-created if the audio
    // session id propagation doesn't work correctly.
    MediaSource source =
        new FakeMediaSource.Builder()
            .setTimeline(timeline)
            .setTrackDataFactory((format, mediaPeriodId) ->
                ImmutableList.of(
                    oneByteSample(firstSampleTimeUs, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(firstSampleTimeUs + 10),
                    oneByteSample(firstSampleTimeUs + 20),
                    END_OF_STREAM_ITEM))
            .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(source);
    player.play();

    player.prepare();
    // Wait until the new internal audio session id is created and attempt to set a different id on
    // the player at the same time. The one created in the audio sink should be kept as it arrives
    // later at the source-of-truth in ExoPlayerImpl.
    runMainLooperUntil(() -> audioTrackCreateCount.get() == 1);
    player.setAudioSessionId(5678);
    player.setAudioSessionId(910);
    advance(player).untilState(Player.STATE_ENDED);
    int audioSessionIdAtEnd = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionIdAtEnd).isEqualTo(1234);
    assertThat(audioTrackCreateCount.get()).isEqualTo(1);
    ArgumentCaptor<Integer> listenerIds = ArgumentCaptor.forClass(Integer.class);
    verify(listener, times(3)).onAudioSessionIdChanged(listenerIds.capture());
    assertThat(listenerIds.getAllValues()).containsExactly(5678, 910, 1234).inOrder();
  }

  @Test
  public void builderBuild_propagatesAudioSessionIdToRenderersBeforeOnEnabled() throws Exception {
    ArrayList<Integer> configuredAudioSessionIdsOnVideoRenderer = new ArrayList<>();
    AtomicBoolean audioSessionIdReceivedBeforeOnEnabled = new AtomicBoolean();
    AtomicBoolean isRendererEnabled = new AtomicBoolean();
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected void buildVideoRenderers(
              Context context,
              @ExtensionRendererMode int extensionRendererMode,
              MediaCodecSelector mediaCodecSelector,
              boolean enableDecoderFallback,
              Handler eventHandler,
              VideoRendererEventListener eventListener,
              long allowedVideoJoiningTimeMs,
              ArrayList<Renderer> out) {
            out.add(
                new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                  @Override
                  public void handleMessage(@MessageType int messageType, @Nullable Object message)
                      throws ExoPlaybackException {
                    if (messageType == Renderer.MSG_SET_AUDIO_SESSION_ID) {
                      configuredAudioSessionIdsOnVideoRenderer.add((int) message);
                    }
                    super.handleMessage(messageType, message);
                  }

                  @Override
                  protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
                      throws ExoPlaybackException {
                    super.onEnabled(joining, mayRenderStartOfStream);
                    if (!configuredAudioSessionIdsOnVideoRenderer.isEmpty()) {
                      audioSessionIdReceivedBeforeOnEnabled.set(true);
                    }
                    isRendererEnabled.set(true);
                  }
                });
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    MediaSource source =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSource(source);
    player.prepare();
    advance(player).untilBackgroundThreadCondition(isRendererEnabled::get);
    int audioSessionIdAfterInit = player.getAudioSessionId();
    player.release();

    assertThat(audioSessionIdReceivedBeforeOnEnabled.get()).isTrue();
    assertThat(audioSessionIdAfterInit).isNotEqualTo(C.AUDIO_SESSION_ID_UNSET);
    // Audio Session ID will be provided twice, sent by both the Playback and Application Threads.
    assertThat(configuredAudioSessionIdsOnVideoRenderer)
        .containsExactly(audioSessionIdAfterInit, audioSessionIdAfterInit);
  }

  @Test
  public void setVideoScalingMode_isSetOnPrimaryAndSecondaryVideoRenderers() throws Exception {
    AtomicBoolean videoScalingSetOnAudioRenderer = new AtomicBoolean();
    AtomicBoolean videoScalingSetOnVideoRenderer1 = new AtomicBoolean();
    AtomicBoolean videoScalingSetOnVideoRenderer2 = new AtomicBoolean();
    AtomicBoolean videoScalingSetOnSecondaryAudioRenderer = new AtomicBoolean();
    AtomicBoolean videoScalingSetOnSecondaryVideoRenderer = new AtomicBoolean();
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setRenderersFactory(
                new RenderersFactory() {
                  private boolean secondaryRendererCreated = false;

                  @Override
                  public Renderer[] createRenderers(
                      Handler handler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    return new Renderer[] {
                      new FakeRenderer(C.TRACK_TYPE_AUDIO) {
                        @Override
                        public void handleMessage(
                            @MessageType int messageType, @Nullable Object message)
                            throws ExoPlaybackException {
                          if (messageType == Renderer.MSG_SET_SCALING_MODE) {
                            videoScalingSetOnAudioRenderer.set(true);
                          }
                          super.handleMessage(messageType, message);
                        }
                      },
                      new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                        @Override
                        public void handleMessage(
                            @MessageType int messageType, @Nullable Object message)
                            throws ExoPlaybackException {
                          if (messageType == Renderer.MSG_SET_SCALING_MODE) {
                            videoScalingSetOnVideoRenderer1.set(true);
                          }
                          super.handleMessage(messageType, message);
                        }
                      },
                      new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                        @Override
                        public void handleMessage(
                            @MessageType int messageType, @Nullable Object message)
                            throws ExoPlaybackException {
                          if (messageType == Renderer.MSG_SET_SCALING_MODE) {
                            videoScalingSetOnVideoRenderer2.set(true);
                          }
                          super.handleMessage(messageType, message);
                        }
                      }
                    };
                  }

                  @Override
                  public @Nullable Renderer createSecondaryRenderer(
                      Renderer renderer,
                      Handler eventHandler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    if (renderer.getTrackType() == C.TRACK_TYPE_AUDIO) {
                      return new FakeRenderer(C.TRACK_TYPE_AUDIO) {
                        @Override
                        public void handleMessage(
                            @MessageType int messageType, @Nullable Object message)
                            throws ExoPlaybackException {
                          if (messageType == Renderer.MSG_SET_SCALING_MODE) {
                            videoScalingSetOnSecondaryAudioRenderer.set(true);
                          }
                          super.handleMessage(messageType, message);
                        }
                      };
                    }
                    if (!secondaryRendererCreated) {
                      secondaryRendererCreated = true;
                      return new FakeRenderer(C.TRACK_TYPE_VIDEO) {
                        @Override
                        public void handleMessage(
                            @MessageType int messageType, @Nullable Object message)
                            throws ExoPlaybackException {
                          if (messageType == Renderer.MSG_SET_SCALING_MODE) {
                            videoScalingSetOnSecondaryVideoRenderer.set(true);
                          }
                          super.handleMessage(messageType, message);
                        }
                      };
                    }
                    return null;
                  }
                })
            .build();

    player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(videoScalingSetOnAudioRenderer.get()).isFalse();
    assertThat(videoScalingSetOnVideoRenderer1.get()).isTrue();
    assertThat(videoScalingSetOnVideoRenderer2.get()).isTrue();
    assertThat(videoScalingSetOnSecondaryAudioRenderer.get()).isFalse();
    assertThat(videoScalingSetOnSecondaryVideoRenderer.get()).isTrue();
  }

  @Test
  public void
      play_withRecoverableErrorAfterAdvancingReadingPeriod_advancesPlayingPeriodWhileErrorHandling()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicBoolean shouldRendererThrowRecoverableError = new AtomicBoolean(false);
    AtomicInteger onStreamChangedCount = new AtomicInteger(0);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new RenderersFactory() {
                  @Override
                  public Renderer[] createRenderers(
                      Handler eventHandler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    return new Renderer[] {
                      new FakeVideoRenderer(
                          SystemClock.DEFAULT.createHandler(
                              eventHandler.getLooper(), /* callback= */ null),
                          videoRendererEventListener) {
                        @Override
                        protected void onStreamChanged(
                            Format[] formats,
                            long startPositionUs,
                            long offsetUs,
                            MediaSource.MediaPeriodId mediaPeriodId)
                            throws ExoPlaybackException {
                          super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                          onStreamChangedCount.getAndIncrement();
                        }

                        @Override
                        public void render(long positionUs, long elapsedRealtimeUs)
                            throws ExoPlaybackException {
                          if (!shouldRendererThrowRecoverableError.get()) {
                            super.render(positionUs, elapsedRealtimeUs);
                          } else {
                            shouldRendererThrowRecoverableError.set(false);
                            throw createRendererException(
                                new MediaCodecRenderer.DecoderInitializationException(
                                    new Format.Builder().build(),
                                    new IllegalArgumentException(),
                                    false,
                                    0),
                                this.getFormatHolder().format,
                                true,
                                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                          }
                        }
                      }
                    };
                  }
                })
            .build();
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the reading period has advanced.
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> onStreamChangedCount.get() == 2);
    shouldRendererThrowRecoverableError.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    player.release();

    // onStreamChanged should occur thrice;
    // 1 during first enable, 2 during replace stream, 3 during error recovery
    assertThat(onStreamChangedCount.get()).isEqualTo(3);
    assertThat(shouldRendererThrowRecoverableError.get()).isFalse();
  }

  @Test
  public void prepareMaskingMediaSource_withRealSourcePrepareError_reportsPlaybackException()
      throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    FakeMediaSource realSourceWithPrepareFailure =
        new FakeMediaSource() {
          @Override
          public void maybeThrowSourceInfoRefreshError() throws IOException {
            throw new IOException();
          }
        };
    realSourceWithPrepareFailure.setAllowPreparation(false);
    MediaSource maskingMediaSource =
        new MaskingMediaSource(realSourceWithPrepareFailure, /* useLazyPreparation= */ false);
    player.setMediaSource(maskingMediaSource);

    player.prepare();
    // Assert the prepare error is reported.
    advance(player).untilPlayerError();
    player.release();
  }

  @Test
  public void rendererReadToEndButNotReady_whilePaused_keepsCallingRenderFrequently()
      throws Exception {
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicLong lastRenderTimeMs = new AtomicLong();
    FakeRenderer fakeRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          public boolean isReady() {
            return false;
          }

          @Override
          public boolean isEnded() {
            return false;
          }

          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            lastRenderTimeMs.set(clock.elapsedRealtime());
            super.render(positionUs, elapsedRealtimeUs);
          }
        };
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setClock(clock)
            .setRenderersFactory(
                (eventHandler,
                    videoRendererEventListener,
                    audioRendererEventListener,
                    textRendererOutput,
                    metadataRendererOutput) -> new Renderer[] {fakeRenderer})
            .build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();

    advance(player).untilBackgroundThreadCondition(fakeRenderer::hasReadStreamToEnd);
    long renderTime1Ms = lastRenderTimeMs.get();
    advance(player).untilBackgroundThreadCondition(() -> lastRenderTimeMs.get() != renderTime1Ms);
    long renderTime2Ms = lastRenderTimeMs.get();
    advance(player).untilBackgroundThreadCondition(() -> lastRenderTimeMs.get() != renderTime2Ms);
    long renderTime3Ms = lastRenderTimeMs.get();
    player.release();

    // 50ms is a slightly arbitrary, but render() should be called fairly often to make progress if
    // not ready. Regression test for b/420963056 where render() was delayed by a full second.
    assertThat(renderTime2Ms).isWithin(50).of(renderTime1Ms);
    assertThat(renderTime3Ms).isWithin(50).of(renderTime2Ms);
  }

  @Test
  public void settingMediaItems_withEmptyListAfterReady_transitionsToEnded() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(new FakeMediaSource());
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.setMediaItems(ImmutableList.of());
    @Player.State int stateAfterClearingPlaylist = player.getPlaybackState();
    player.release();

    assertThat(stateAfterClearingPlaylist).isEqualTo(Player.STATE_ENDED);
  }

  @Test
  public void setSeekBackIncrementMs_updatesSeekBackIncrementAndCallsListener() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setSeekBackIncrementMs(1234);
    long seekBackIncrement = player.getSeekBackIncrement();
    player.release();

    assertThat(seekBackIncrement).isEqualTo(1234);
    verify(listener).onSeekBackIncrementChanged(1234);
  }

  @Test
  public void setSeekForwardIncrementMs_updatesSeekForwardIncrementAndCallsListener()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setSeekForwardIncrementMs(1234);
    long seekForwardIncrement = player.getSeekForwardIncrement();
    player.release();

    assertThat(seekForwardIncrement).isEqualTo(1234);
    verify(listener).onSeekForwardIncrementChanged(1234);
  }

  @Test
  public void setMaxSeekToPreviousPositionMs_updatesMaxSeekToPreviousPositionAndCallsListener()
      throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setMaxSeekToPreviousPositionMs(1234);
    long maxSeekToPreviousPosition = player.getMaxSeekToPreviousPosition();
    player.release();

    assertThat(maxSeekToPreviousPosition).isEqualTo(1234);
    verify(listener).onMaxSeekToPreviousPositionChanged(1234);
  }

  @Test
  public void setVirtualDeviceId_forwardsIdToAudioSink() throws Exception {
    AtomicInteger receivedVirtualDeviceId = new AtomicInteger(C.INDEX_UNSET);
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected AudioSink buildAudioSink(
              Context context, boolean enableFloatOutput, boolean enableAudioOutputPlaybackParams) {
            return new ForwardingAudioSink(new DefaultAudioSink.Builder(context).build()) {
              @Override
              public void setVirtualDeviceId(int virtualDeviceId) {
                receivedVirtualDeviceId.set(virtualDeviceId);
              }
            };
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.setVirtualDeviceId(123);
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    assertThat(receivedVirtualDeviceId.get()).isEqualTo(123);
  }

  @Test
  public void setAudioOutputProvider_forwardsProviderToAudioSink() throws Exception {
    // Create an AudioOutputProvider that ignores the player-provided audio
    // session ID and always sets up playback with its own custom ID.
    AudioOutputProvider customProvider =
        new AudioTrackAudioOutputProvider.Builder(context)
            .setAudioTrackBuilderModifier((builder, outputConfig) -> builder.setSessionId(1234))
            .build();
    MediaSource source =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);

    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setAudioOutputProvider(customProvider)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();
    player.setMediaSource(source);
    player.prepare();

    // Assert this condition becomes true because the custom provider from the builder is used.
    runMainLooperUntil(() -> player.getAudioSessionId() == 1234);
    player.release();
  }

  @Test
  public void hasAudibleAudioRenderer_defaultRenderersFactory_returnsTrue() throws Exception {
    ExoPlayer player =
        new ExoPlayer.Builder(context).setClock(new FakeClock(/* isAutoAdvancing= */ true)).build();

    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasAudibleAudioRenderer = ((ExoPlayerImpl) player).hasAudibleAudioRenderer();
    player.release();

    assertThat(hasAudibleAudioRenderer).isTrue();
  }

  @Test
  public void hasAudibleAudioRenderer_nonAudibleAudioSink_returnsFalse() throws Exception {
    RenderersFactory renderersFactory =
        new DefaultRenderersFactory(context) {
          @Override
          protected AudioSink buildAudioSink(
              Context context, boolean enableFloatOutput, boolean enableAudioOutputPlaybackParams) {
            return new ForwardingAudioSink(
                checkNotNull(
                    super.buildAudioSink(
                        context, enableFloatOutput, enableAudioOutputPlaybackParams))) {
              @Override
              public boolean hasAudibleOutput() {
                return false;
              }
            };
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();

    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasAudibleAudioRenderer = ((ExoPlayerImpl) player).hasAudibleAudioRenderer();
    player.release();

    assertThat(hasAudibleAudioRenderer).isFalse();
  }

  @Test
  public void hasAudibleAudioRenderer_fakeAudioRenderer_returnsFalse() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();

    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasAudibleAudioRenderer = ((ExoPlayerImpl) player).hasAudibleAudioRenderer();
    player.release();

    assertThat(hasAudibleAudioRenderer).isFalse();
  }

  @Test
  public void hasAudibleAudioRenderer_noAudioRenderer_returnsFalse() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderers(new FakeRenderer(C.TRACK_TYPE_VIDEO))
            .build();

    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasAudibleAudioRenderer = ((ExoPlayerImpl) player).hasAudibleAudioRenderer();
    player.release();

    assertThat(hasAudibleAudioRenderer).isFalse();
  }

  @Test
  public void hasAudibleAudioRenderer_audibleAndNonAudible_returnsTrue() throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderers(
                createAudibilityReportingAudioRenderer(/* hasAudibleOutput= */ true),
                createAudibilityReportingAudioRenderer(/* hasAudibleOutput= */ false))
            .build();

    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasAudibleAudioRenderer = ((ExoPlayerImpl) player).hasAudibleAudioRenderer();
    player.release();

    assertThat(hasAudibleAudioRenderer).isTrue();
  }

  @Test
  public void hasAudibleAudioRenderer_audioOutputProvider_queriesAfterSet() throws Exception {
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          private boolean receivedAudioOutputProvider;

          @Override
          public void handleMessage(@MessageType int messageType, @Nullable Object message)
              throws ExoPlaybackException {
            if (messageType == Renderer.MSG_SET_AUDIO_OUTPUT_PROVIDER) {
              receivedAudioOutputProvider = true;
            } else if (messageType == Renderer.MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT) {
              @SuppressWarnings("unchecked") // Payload is always a Consumer<Boolean>.
              Consumer<Boolean> consumer = (Consumer<Boolean>) checkNotNull(message);
              consumer.accept(receivedAudioOutputProvider);
            }
            super.handleMessage(messageType, message);
          }
        };
    ExoPlayer player =
        new ExoPlayer.Builder(
                context,
                (eventHandler, videoListener, audioListener, textOutput, metadataOutput) ->
                    new Renderer[] {audioRenderer})
            .setAudioOutputProvider(new AudioTrackAudioOutputProvider.Builder(context).build())
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();

    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasAudibleAudioRenderer = ((ExoPlayerImpl) player).hasAudibleAudioRenderer();
    player.release();

    assertThat(hasAudibleAudioRenderer).isTrue();
  }

  @Test
  public void hasAudibleAudioRenderer_nonAudibleOutputProvider_returnsFalse() throws Exception {
    AudioOutputProvider nonAudibleProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public boolean hasAudibleOutput() {
            return false;
          }
        };
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setAudioOutputProvider(nonAudibleProvider)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();

    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasAudibleAudioRenderer = ((ExoPlayerImpl) player).hasAudibleAudioRenderer();
    player.release();

    assertThat(hasAudibleAudioRenderer).isFalse();
  }

  private static FakeRenderer createAudibilityReportingAudioRenderer(boolean hasAudibleOutput) {
    return new FakeRenderer(C.TRACK_TYPE_AUDIO) {
      @Override
      public void handleMessage(@MessageType int messageType, @Nullable Object message)
          throws ExoPlaybackException {
        if (messageType == Renderer.MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT) {
          @SuppressWarnings("unchecked") // Payload is always a Consumer<Boolean>.
          Consumer<Boolean> consumer = (Consumer<Boolean>) checkNotNull(message);
          consumer.accept(hasAudibleOutput);
        }
        super.handleMessage(messageType, message);
      }
    };
  }

  @Test
  public void
      seekToNonZeroMediaItemIndex_withInitialEmptyMediaSourceNoPositionReset_appliesSeekToFirstNonEmptyTimeline()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    int mediaItemIndexAfterSeek = player.getCurrentMediaItemIndex();
    player.setMediaSource(new EmptyMediaSource(), /* resetPosition= */ false);
    int mediaItemIndexAfterEmptySource = player.getCurrentMediaItemIndex();
    player.addMediaSources(
        /* index= */ 0, ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    int mediaItemIndexBeforePrepare = player.getCurrentMediaItemIndex();
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    int mediaItemIndexAfterReady = player.getCurrentMediaItemIndex();
    player.release();

    // Assert there is only one seek, one playlist-change timeline change (empty->non-empty) and one
    // initial media item transition.
    verify(listener).onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
    verify(listener, never())
        .onPositionDiscontinuity(any(), any(), not(eq(Player.DISCONTINUITY_REASON_SEEK)));
    verify(listener).onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    verify(listener).onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    verify(listener)
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    verify(listener, never())
        .onMediaItemTransition(
            any(), not(eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)));
    assertThat(mediaItemIndexAfterSeek).isEqualTo(1);
    assertThat(mediaItemIndexAfterEmptySource).isEqualTo(1);
    assertThat(mediaItemIndexBeforePrepare).isEqualTo(1);
    assertThat(mediaItemIndexAfterReady).isEqualTo(1);
  }

  @Test
  public void
      seekToNonZeroMediaItemIndex_withInitialEmptyMediaSourceWithPositionReset_resetsStartIndexToZero()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    int mediaItemIndexAfterSeek = player.getCurrentMediaItemIndex();
    player.setMediaSource(new EmptyMediaSource(), /* resetPosition= */ true);
    int mediaItemIndexAfterEmptySource = player.getCurrentMediaItemIndex();
    player.addMediaSources(
        /* index= */ 0, ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    int mediaItemIndexBeforePrepare = player.getCurrentMediaItemIndex();
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    int mediaItemIndexAfterReady = player.getCurrentMediaItemIndex();
    player.release();

    // Assert there is only one seek, one playlist-change timeline change (empty->non-empty) and one
    // initial media item transition.
    verify(listener).onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
    verify(listener, never())
        .onPositionDiscontinuity(any(), any(), not(eq(Player.DISCONTINUITY_REASON_SEEK)));
    verify(listener).onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    verify(listener).onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    verify(listener)
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    verify(listener, never())
        .onMediaItemTransition(
            any(), not(eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)));
    assertThat(mediaItemIndexAfterSeek).isEqualTo(1);
    assertThat(mediaItemIndexAfterEmptySource).isEqualTo(0);
    assertThat(mediaItemIndexBeforePrepare).isEqualTo(0);
    assertThat(mediaItemIndexAfterReady).isEqualTo(0);
  }

  @Test
  public void positionDiscontinuityFromInternalPlayer_whilePlaylistAlreadyCleared_isNotReported()
      throws Exception {
    FakeTimeline timeline = new FakeTimeline(/* windowCount= */ 1);
    FakeMediaSource mediaSource =
        new FakeMediaSource(timeline, ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            FakeMediaPeriod mediaPeriod =
                new FakeMediaPeriod(
                    trackGroupArray,
                    allocator,
                    TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    /* deferOnPrepared= */ false);
            mediaPeriod.setSeekToUsOffset(10);
            return mediaPeriod;
          }
        };
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.seekTo(10);
    player.clearMediaItems();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.release();

    verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(DISCONTINUITY_REASON_SEEK_ADJUSTMENT));
  }

  @Test
  public void removeMediaItem_withRepeatModeOne_endsPlaybackAndStopsLoading() throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    player.setRepeatMode(Player.REPEAT_MODE_ONE);
    player.prepare();

    player.removeMediaItem(0);
    boolean isLoadingAfterRemoval = player.isLoading();
    @Player.State int stateAfterRemoval = player.getPlaybackState();
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean isLoadingAfterFullyHandled = player.isLoading();
    @Player.State int stateAfterFullyHandled = player.getPlaybackState();
    player.release();

    assertThat(isLoadingAfterRemoval).isFalse();
    assertThat(isLoadingAfterFullyHandled).isFalse();
    assertThat(stateAfterRemoval).isEqualTo(Player.STATE_ENDED);
    assertThat(stateAfterFullyHandled).isEqualTo(Player.STATE_ENDED);
  }

  @Test
  public void
      removeMediaItem_withShuffleModeEnabledAndAvailableItemsWhenShuffling_continuesPlayback()
          throws Exception {
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSources(ImmutableList.of(new FakeMediaSource(), new FakeMediaSource()));
    player.setShuffleOrder(new FakeShuffleOrder(/* length= */ 2));
    player.setShuffleModeEnabled(true);
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.removeMediaItem(1);
    @Player.State int stateAfterRemoval = player.getPlaybackState();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Player.State int stateAfterFullyHandled = player.getPlaybackState();
    player.release();

    assertThat(stateAfterRemoval).isEqualTo(Player.STATE_READY);
    assertThat(stateAfterFullyHandled).isEqualTo(Player.STATE_READY);
  }

  @Test
  public void transitionIntoLiveStream_withUpdatedTimeline_doesNotCauseBuffering()
      throws Exception {
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    MediaSource vodSource = new FakeMediaSource();
    // Create live source that keeps updating its Timeline continuously.
    AtomicReference<FakeMediaSource> liveSourceRef = new AtomicReference<>();
    FakeMediaSource liveSource =
        new FakeMediaSource(
            new SinglePeriodTimeline(
                /* periodDurationUs= */ C.TIME_UNSET,
                /* windowDurationUs= */ 10 * C.MICROS_PER_SECOND,
                /* windowPositionInPeriodUs= */ 100 * C.MICROS_PER_SECOND,
                /* windowDefaultStartPositionUs= */ 6 * C.MICROS_PER_SECOND,
                /* isSeekable= */ true,
                /* isDynamic= */ true,
                /* useLiveConfiguration= */ true,
                /* manifest= */ null,
                MediaItem.EMPTY),
            ExoPlayerTestRunner.VIDEO_FORMAT) {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                mediaSourceEventDispatcher) {
              long previouslyReportedOffsetUs = 0;
              long startTimeMs = C.TIME_UNSET;

              @Override
              public void reevaluateBuffer(long positionUs) {
                // Simulate live window updates by moving the offset snapped to the nearest full
                // second.
                if (startTimeMs == C.TIME_UNSET) {
                  startTimeMs = clock.currentTimeMillis();
                }
                long reportedOffsetUs =
                    100 * C.MICROS_PER_SECOND
                        + (clock.currentTimeMillis() - startTimeMs) / 1000 * C.MICROS_PER_SECOND;
                if (previouslyReportedOffsetUs != reportedOffsetUs) {
                  liveSourceRef
                      .get()
                      .setNewSourceInfo(
                          new SinglePeriodTimeline(
                              /* periodDurationUs= */ C.TIME_UNSET,
                              /* windowDurationUs= */ 10 * C.MICROS_PER_SECOND,
                              /* windowPositionInPeriodUs= */ reportedOffsetUs,
                              /* windowDefaultStartPositionUs= */ 6 * C.MICROS_PER_SECOND,
                              /* isSeekable= */ true,
                              /* isDynamic= */ true,
                              /* useLiveConfiguration= */ true,
                              /* manifest= */ null,
                              MediaItem.EMPTY));
                  previouslyReportedOffsetUs = reportedOffsetUs;
                }
                super.reevaluateBuffer(positionUs);
              }
            };
          }
        };
    liveSourceRef.set(liveSource);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context).setClock(clock)).build();
    player.addMediaSources(ImmutableList.of(vodSource, liveSource));
    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.play();
    advance(player).untilMediaItemIndex(1);
    player.release();

    verify(listener, never()).onPlaybackStateChanged(Player.STATE_BUFFERING);
  }

  @Test
  public void playbackReachesEnd_whileMediaPeriodStillLoading_reportsIsLoadingFalse()
      throws Exception {
    FakeMediaSource mediaSourceWithActiveLoad =
        new FakeMediaSource() {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                mediaSourceEventDispatcher) {
              @Override
              public boolean isLoading() {
                return true;
              }
            };
          }
        };
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(mediaSourceWithActiveLoad);

    player.prepare();
    advance(player).untilLoadingIs(true);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    boolean isLoadingAfterEnded = player.isLoading();
    player.seekTo(0);
    advance(player).untilLoadingIs(true);
    boolean isLoadingAfterSeek = player.isLoading();
    player.release();

    assertThat(isLoadingAfterEnded).isFalse();
    assertThat(isLoadingAfterSeek).isTrue();
  }

  @Test
  public void continueLoadingRequested_whilePlaybackInStateEnded_keepsIsLoadingFalse()
      throws Exception {
    AtomicReference<MediaPeriod.Callback> callbackRef = new AtomicReference<>();
    AtomicBoolean reportLoadingInEndedState = new AtomicBoolean();
    AtomicBoolean continueLoadingCalledInEndedState = new AtomicBoolean();
    FakeMediaSource mediaSource =
        new FakeMediaSource() {
          @Override
          protected MediaPeriod createMediaPeriod(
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
                TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                mediaSourceEventDispatcher) {
              @Override
              public synchronized void prepare(Callback callback, long positionUs) {
                callbackRef.set(callback);
                super.prepare(callback, positionUs);
              }

              @Override
              public boolean continueLoading(LoadingInfo loadingInfo) {
                if (reportLoadingInEndedState.get()) {
                  continueLoadingCalledInEndedState.set(true);
                }
                return super.continueLoading(loadingInfo);
              }

              @Override
              public boolean isLoading() {
                return reportLoadingInEndedState.get();
              }

              @Override
              public long getNextLoadPositionUs() {
                return reportLoadingInEndedState.get() ? 0 : C.TIME_END_OF_SOURCE;
              }
            };
          }
        };
    ExoPlayer player = parameterizeTestExoPlayerBuilder(new TestExoPlayerBuilder(context)).build();
    player.setMediaSource(mediaSource);
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    reportLoadingInEndedState.set(true);
    callbackRef.get().onContinueLoadingRequested(mediaSource.getLastCreatedActiveMediaPeriod());
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean isLoadingAfterContinueLoadingRequested = player.isLoading();
    player.release();

    assertThat(isLoadingAfterContinueLoadingRequested).isFalse();
    assertThat(continueLoadingCalledInEndedState.get()).isFalse();
  }

  @Test
  public void prepareOnly_withAsyncMediaCodecErrorAndWakeUpFlagEnabled_surfacesErrorImmediately()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Flags.enableFlag(Flags.FLAG_WAKE_UP_RENDERER_ON_MEDIACODEC_ERROR);
    FakeClock clock =
        new FakeClock.Builder().setIsAutoAdvancing(true).setMaxAutoAdvancingTimeDiffMs(500).build();
    AsyncErrorTestMediaCodecAdapter codecAdapter =
        new AsyncErrorTestMediaCodecAdapter(/* initialInputBufferCount= */ 2);
    AsyncErrorTestMediaCodecRenderer audioRenderer =
        new AsyncErrorTestMediaCodecRenderer(configuration -> codecAdapter);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(clock).setRenderers(audioRenderer))
            .build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilBackgroundThreadCondition(codecAdapter::hasDequeuedOutputBuffer);
    advance(player).untilPendingCommandsAreFullyHandled();
    long elapsedRealtimeBeforeErrorMs = clock.elapsedRealtime();

    codecAdapter.notifyCodecError(createMediaCodecIllegalStateException());
    ExoPlaybackException error = advance(player).untilPlayerError();
    long elapsedRealtimeAfterErrorMs = clock.elapsedRealtime();

    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(error.errorCode).isEqualTo(PlaybackException.ERROR_CODE_DECODING_FAILED);
    assertThat(elapsedRealtimeAfterErrorMs).isEqualTo(elapsedRealtimeBeforeErrorMs);
    player.release();
  }

  @Test
  public void prepareOnly_withAsyncMediaCodecErrorAndWakeUpFlagDisabled_defersErrorUntilPlay()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Flags.disableFlag(Flags.FLAG_WAKE_UP_RENDERER_ON_MEDIACODEC_ERROR);
    FakeClock clock =
        new FakeClock.Builder().setIsAutoAdvancing(true).setMaxAutoAdvancingTimeDiffMs(500).build();
    AsyncErrorTestMediaCodecAdapter codecAdapter =
        new AsyncErrorTestMediaCodecAdapter(/* initialInputBufferCount= */ 2);
    AsyncErrorTestMediaCodecRenderer audioRenderer =
        new AsyncErrorTestMediaCodecRenderer(configuration -> codecAdapter);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(clock).setRenderers(audioRenderer))
            .build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilBackgroundThreadCondition(codecAdapter::hasDequeuedOutputBuffer);
    advance(player).untilPendingCommandsAreFullyHandled();

    // With 1 sample and 2 input buffers, inputStreamEnded is true while output buffer 0 is held in
    // STATE_ENABLED, so without FLAG_WAKE_UP_RENDERER_ON_MEDIACODEC_ERROR even the 1000ms scheduled
    // work interval does not surface the error until play() drains the held output buffer.
    codecAdapter.notifyCodecError(createMediaCodecIllegalStateException());
    clock.advanceTime(1_000);
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateWhilePrepared = player.getPlaybackState();
    @Nullable PlaybackException errorWhilePrepared = player.getPlayerError();
    player.play();
    ExoPlaybackException errorAfterPlay = advance(player).untilPlayerError();

    assertThat(stateWhilePrepared).isEqualTo(Player.STATE_READY);
    assertThat(errorWhilePrepared).isNull();
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(errorAfterPlay.errorCode).isEqualTo(PlaybackException.ERROR_CODE_DECODING_FAILED);
    player.release();
  }

  @Test
  public void
      prepareOnly_withAsyncMediaCodecErrorAndUnendedInputAndWakeUpFlagDisabled_waitsForScheduledWorkInterval()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Flags.disableFlag(Flags.FLAG_WAKE_UP_RENDERER_ON_MEDIACODEC_ERROR);
    FakeClock clock =
        new FakeClock.Builder().setIsAutoAdvancing(true).setMaxAutoAdvancingTimeDiffMs(500).build();
    AsyncErrorTestMediaCodecAdapter codecAdapter =
        new AsyncErrorTestMediaCodecAdapter(/* initialInputBufferCount= */ 1);
    AsyncErrorTestMediaCodecRenderer audioRenderer =
        new AsyncErrorTestMediaCodecRenderer(configuration -> codecAdapter);
    ExoPlayer player =
        parameterizeTestExoPlayerBuilder(
                new TestExoPlayerBuilder(context).setClock(clock).setRenderers(audioRenderer))
            .build();
    long firstSampleTimeUs = TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US;
    MediaSource mediaSource =
        new FakeMediaSource.Builder()
            .setTimeline(new FakeTimeline())
            .setFormats(ExoPlayerTestRunner.AUDIO_FORMAT)
            .setTrackDataFactory((unusedFormat, unusedMediaPeriodId) ->
                ImmutableList.of(
                    oneByteSample(firstSampleTimeUs, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(firstSampleTimeUs + 100_000, C.BUFFER_FLAG_KEY_FRAME),
                    END_OF_STREAM_ITEM))
            .build();
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilBackgroundThreadCondition(codecAdapter::hasDequeuedOutputBuffer);
    advance(player).untilPendingCommandsAreFullyHandled();

    codecAdapter.notifyCodecError(createMediaCodecIllegalStateException());
    advance(player).untilPendingCommandsAreFullyHandled();
    int stateBeforeTimer = player.getPlaybackState();
    @Nullable PlaybackException errorBeforeTimer = player.getPlayerError();
    clock.advanceTime(1_000);
    ExoPlaybackException errorAfterTimer = advance(player).untilPlayerError();

    assertThat(stateBeforeTimer).isEqualTo(Player.STATE_READY);
    assertThat(errorBeforeTimer).isNull();
    assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(errorAfterTimer.errorCode).isEqualTo(PlaybackException.ERROR_CODE_DECODING_FAILED);
    player.release();
  }

  // Internal methods.

  private void addWatchAsSystemFeature() {
    ShadowPackageManager shadowPackageManager = shadowOf(context.getPackageManager());
    shadowPackageManager.setSystemFeature(PackageManager.FEATURE_WATCH, /* supported= */ true);
  }

  private void setupConnectedAudioOutput(int... deviceTypes) {
    ShadowAudioManager shadowAudioManager = shadowOf(context.getSystemService(AudioManager.class));
    ImmutableList.Builder<AudioDeviceInfo> deviceListBuilder = ImmutableList.builder();
    for (int deviceType : deviceTypes) {
      deviceListBuilder.add(AudioDeviceInfoBuilder.newBuilder().setType(deviceType).build());
    }
    shadowAudioManager.setOutputDevices(deviceListBuilder.build());
  }

  private void addConnectedAudioOutput(int deviceTypes, boolean notifyAudioDeviceCallbacks) {
    ShadowAudioManager shadowAudioManager = shadowOf(context.getSystemService(AudioManager.class));
    shadowAudioManager.addOutputDevice(
        AudioDeviceInfoBuilder.newBuilder().setType(deviceTypes).build(),
        notifyAudioDeviceCallbacks);
  }

  private void removeConnectedAudioOutput(int deviceType) {
    ShadowAudioManager shadowAudioManager = shadowOf(context.getSystemService(AudioManager.class));
    stream(shadowAudioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
        .filter(audioDeviceInfo -> deviceType == audioDeviceInfo.getType())
        .findFirst()
        .ifPresent(filteredAudioDeviceInfo ->
            shadowAudioManager.removeOutputDevice(
                filteredAudioDeviceInfo, /* notifyAudioDeviceCallbacks= */ true));
  }

  private void triggerAudioFocusChangeListener(ExoPlayer player, int focusChange) {
    AudioManager audioManager = context.getSystemService(AudioManager.class);
    new Handler(player.getPlaybackLooper())
        .post(() ->
            shadowOf(audioManager)
                .getLastAudioFocusRequest()
                .listener
                .onAudioFocusChange(focusChange));
  }

  private static ActionSchedule.Builder addSurfaceSwitch(
      ActionSchedule.Builder builder, Surface surface1, Surface surface2) {
    return builder
        .executeRunnable(
            new PlayerRunnable() {
              @Override
              public void run(ExoPlayer player) {
                player.setVideoSurface(surface1);
              }
            })
        .executeRunnable(
            new PlayerRunnable() {
              @Override
              public void run(ExoPlayer player) {
                player.setVideoSurface(surface2);
              }
            });
  }

  private static FakeMediaSource createFakeMediaSource(Object id) {
    return new FakeMediaSource(
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(id).build()));
  }

  private static FakeMediaSource createDiscardTrackingMediaSource(
      List<Pair<Long, Boolean>> discardBufferCalls) {
    return new FakeMediaSource(
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(10_000_000L).build()),
        ExoPlayerTestRunner.VIDEO_FORMAT) {
      @Override
      protected MediaPeriod createMediaPeriod(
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
            FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(0),
            mediaSourceEventDispatcher,
            drmSessionManager,
            drmEventDispatcher,
            /* deferOnPrepared= */ false) {
          @Override
          public void discardBuffer(long positionUs, boolean toKeyframe) {
            discardBufferCalls.add(Pair.create(positionUs, toKeyframe));
            super.discardBuffer(positionUs, toKeyframe);
          }
        };
      }
    };
  }

  private static boolean containsEvent(List<Player.Events> eventsList, @Player.Event int event) {
    for (Player.Events events : eventsList) {
      if (events.contains(event)) {
        return true;
      }
    }
    return false;
  }

  @SuppressWarnings("deprecation") // Control flow for the old volume commands
  private static Player.Commands createWithDefaultCommands(
      boolean isTimelineEmpty,
      boolean allowDeviceVolumeControl,
      @Player.Command int... additionalCommands) {
    Player.Commands.Builder builder = new Player.Commands.Builder();
    builder.addAll(
        COMMAND_PLAY_PAUSE,
        COMMAND_PREPARE,
        COMMAND_STOP,
        COMMAND_SEEK_TO_DEFAULT_POSITION,
        COMMAND_SEEK_TO_MEDIA_ITEM,
        COMMAND_SET_SPEED_AND_PITCH,
        COMMAND_SET_SHUFFLE_MODE,
        COMMAND_SET_REPEAT_MODE,
        COMMAND_GET_CURRENT_MEDIA_ITEM,
        COMMAND_GET_TIMELINE,
        COMMAND_GET_METADATA,
        COMMAND_SET_PLAYLIST_METADATA,
        COMMAND_CHANGE_MEDIA_ITEMS,
        COMMAND_SET_MEDIA_ITEM,
        COMMAND_GET_AUDIO_ATTRIBUTES,
        COMMAND_SET_AUDIO_ATTRIBUTES,
        COMMAND_GET_VOLUME,
        COMMAND_SET_VOLUME,
        COMMAND_SET_VIDEO_SURFACE,
        COMMAND_GET_TEXT,
        COMMAND_SET_TRACK_SELECTION_PARAMETERS,
        COMMAND_GET_TRACKS,
        COMMAND_RELEASE);
    if (!isTimelineEmpty) {
      builder.add(COMMAND_SEEK_TO_PREVIOUS);
    }
    if (allowDeviceVolumeControl) {
      builder.addAll(
          COMMAND_GET_DEVICE_VOLUME,
          COMMAND_SET_DEVICE_VOLUME,
          COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
          COMMAND_ADJUST_DEVICE_VOLUME,
          COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS);
    }
    builder.addAll(additionalCommands);
    return builder.build();
  }

  private static Player.Commands createWithDefaultCommands(
      @Player.Command int... additionalCommands) {
    return createWithDefaultCommands(
        /* isTimelineEmpty= */ false, /* allowDeviceVolumeControl= */ false, additionalCommands);
  }

  private static FakeMediaClockRenderer createMediaClockAudioRenderer(
      String supportedMimeType, boolean waitForStreamEndPositionBeforeEnding) {
    return new FakeMediaClockRenderer(C.TRACK_TYPE_AUDIO) {
      private long positionUs;
      private long streamEndPositionUs;
      private PlaybackParameters playbackParameters = PlaybackParameters.DEFAULT;

      @Override
      public @Capabilities int supportsFormat(Format format) {
        return Objects.equals(format.sampleMimeType, supportedMimeType)
            ? RendererCapabilities.create(C.FORMAT_HANDLED)
            : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
      }

      @Override
      protected void onPositionReset(
          long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
          throws ExoPlaybackException {
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
        this.positionUs = positionUs;
      }

      @Override
      protected void onStreamChanged(
          Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
          throws ExoPlaybackException {
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
        streamEndPositionUs = startPositionUs + 500_000;
      }

      @Override
      public long getPositionUs() {
        if (getState() == STATE_STARTED) {
          positionUs += 20_000;
        }
        return positionUs;
      }

      @Override
      public boolean isEnded() {
        return super.isEnded()
            && (!waitForStreamEndPositionBeforeEnding || positionUs >= streamEndPositionUs);
      }

      @Override
      public void setPlaybackParameters(PlaybackParameters playbackParameters) {
        this.playbackParameters = playbackParameters;
      }

      @Override
      public PlaybackParameters getPlaybackParameters() {
        return playbackParameters;
      }
    };
  }

  private static FakeRenderer createDelayedEndVideoRenderer(
      String supportedMimeType, long streamDurationUs) {
    return new FakeRenderer(C.TRACK_TYPE_VIDEO) {
      private long currentPositionUs;
      private long streamEndPositionUs;

      @Override
      public @Capabilities int supportsFormat(Format format) {
        return Objects.equals(format.sampleMimeType, supportedMimeType)
            ? RendererCapabilities.create(C.FORMAT_HANDLED)
            : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
      }

      @Override
      protected void onStreamChanged(
          Format[] formats, long startPositionUs, long offsetUs, MediaPeriodId mediaPeriodId)
          throws ExoPlaybackException {
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
        streamEndPositionUs = startPositionUs + streamDurationUs;
      }

      @Override
      public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
        currentPositionUs = positionUs;
        super.render(positionUs, elapsedRealtimeUs);
      }

      @Override
      public boolean isEnded() {
        return super.isEnded() && currentPositionUs >= streamEndPositionUs;
      }
    };
  }

  private static FakeMediaSource createFakeMediaSourceWithInitialDiscontinuity(
      Timeline timeline, Format... formats) {
    return new FakeMediaSource(timeline, formats) {
      @Override
      protected MediaPeriod createMediaPeriod(
          MediaPeriodId id,
          TrackGroupArray trackGroupArray,
          Allocator allocator,
          MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
          DrmSessionManager drmSessionManager,
          DrmSessionEventListener.EventDispatcher drmEventDispatcher,
          @Nullable TransferListener transferListener) {
        FakeMediaPeriod mediaPeriod =
            (FakeMediaPeriod)
                super.createMediaPeriod(
                    id,
                    trackGroupArray,
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    transferListener);
        mediaPeriod.setDiscontinuityPositionUs(0);
        return mediaPeriod;
      }
    };
  }

  private static IllegalStateException createMediaCodecIllegalStateException() {
    IllegalStateException exception = new IllegalStateException("ISE from inside MediaCodec");
    StackTraceElement[] stackTrace = exception.getStackTrace();
    stackTrace[0] =
        new StackTraceElement(
            "android.media.MediaCodec",
            "fakeMethod",
            stackTrace[0].getFileName(),
            stackTrace[0].getLineNumber());
    exception.setStackTrace(stackTrace);
    return exception;
  }

  // Internal classes.

  /** {@link FakeRenderer} that can sleep and be woken-up. */
  private static class FakeSleepRenderer extends FakeRenderer {
    private final AtomicBoolean sleepOnNextRender;
    private final AtomicReference<Renderer.WakeupListener> wakeupListenerReceiver;

    public FakeSleepRenderer(int trackType) {
      super(trackType);
      sleepOnNextRender = new AtomicBoolean(false);
      wakeupListenerReceiver = new AtomicReference<>();
    }

    public void wakeup() {
      wakeupListenerReceiver.get().onWakeup();
    }

    /** Call {@link Renderer.WakeupListener#onSleep()} on the next {@link #render(long, long)} */
    @CanIgnoreReturnValue
    public FakeSleepRenderer sleepOnNextRender() {
      sleepOnNextRender.set(true);
      return this;
    }

    @Override
    public @Capabilities int supportsFormat(Format format) throws ExoPlaybackException {
      @Capabilities int rendererCapabilities = super.supportsFormat(format);
      if (RendererCapabilities.getFormatSupport(rendererCapabilities) == C.FORMAT_HANDLED
          && getTrackType() == C.TRACK_TYPE_AUDIO) {
        rendererCapabilities |= AUDIO_OFFLOAD_ENCODED_SUPPORTED;
      }
      return rendererCapabilities;
    }

    @Override
    public void handleMessage(@MessageType int messageType, @Nullable Object message)
        throws ExoPlaybackException {
      if (messageType == MSG_SET_WAKEUP_LISTENER) {
        assertThat(message).isNotNull();
        wakeupListenerReceiver.set((WakeupListener) message);
      }
      super.handleMessage(messageType, message);
    }

    @Override
    public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
      super.render(positionUs, elapsedRealtimeUs);
      if (sleepOnNextRender.compareAndSet(/* expectedValue= */ true, /* newValue= */ false)) {
        wakeupListenerReceiver.get().onSleep();
      }
    }
  }

  /**
   * Forwarding renderer that supports dynamic scheduling through its capability to designate how
   * much playback clock time must pass before additional renderer progress can be made.
   */
  private static class ForwardingDurationToProgressRenderer extends ForwardingRenderer {
    private final long durationToProgressUs;
    private final AtomicInteger renderCounter;

    public ForwardingDurationToProgressRenderer(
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

  private static final class CountingMessageTarget implements PlayerMessage.Target {

    public int messageCount;

    @Override
    public void handleMessage(@Renderer.MessageType int messageType, @Nullable Object message) {
      messageCount++;
    }
  }

  private static final class PositionGrabbingMessageTarget extends PlayerTarget {

    public int mediaItemIndex;
    public long positionMs;
    public int messageCount;

    public PositionGrabbingMessageTarget() {
      mediaItemIndex = C.INDEX_UNSET;
      positionMs = C.TIME_UNSET;
    }

    @Override
    public void handleMessage(ExoPlayer player, int messageType, @Nullable Object message) {
      mediaItemIndex = player.getCurrentMediaItemIndex();
      positionMs = player.getCurrentPosition();
      messageCount++;
    }
  }

  /**
   * Provides a wrapper for a {@link Runnable} which does collect playback states and window counts.
   * Can be used with {@link ActionSchedule.Builder#executeRunnable(Runnable)} to verify that a
   * playback state did not change and hence no observable callback is called.
   *
   * <p>This is specifically useful in cases when the test may end before a given state arrives or
   * when an action of the action schedule might execute before a callback is called.
   */
  public static class PlaybackStateCollector extends PlayerRunnable {

    private final int[] playbackStates;
    private final int[] timelineWindowCount;
    private final int index;

    /**
     * Creates the collector.
     *
     * @param index The index to populate.
     * @param playbackStates An array of playback states to populate.
     * @param timelineWindowCount An array of window counts to populate.
     */
    public PlaybackStateCollector(int index, int[] playbackStates, int[] timelineWindowCount) {
      checkArgument(playbackStates.length > index && timelineWindowCount.length > index);
      this.playbackStates = playbackStates;
      this.timelineWindowCount = timelineWindowCount;
      this.index = index;
    }

    @Override
    public void run(ExoPlayer player) {
      playbackStates[index] = player.getPlaybackState();
      timelineWindowCount[index] = player.getCurrentTimeline().getWindowCount();
    }
  }

  /** {@link FakeMediaSource} that allows prevention of reading any samples off the sample queue. */
  private static final class FakeDelayedMediaSource extends FakeMediaSource {
    private final AtomicBoolean allowStreamRead;

    public FakeDelayedMediaSource(Timeline timeline, Format format, AtomicBoolean allowStreamRead) {
      super(timeline, format);
      this.allowStreamRead = allowStreamRead;
    }

    @Override
    protected MediaPeriod createMediaPeriod(
        MediaPeriodId id,
        TrackGroupArray trackGroupArray,
        Allocator allocator,
        MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
        DrmSessionManager drmSessionManager,
        DrmSessionEventListener.EventDispatcher drmEventDispatcher,
        @Nullable TransferListener transferListener) {
      long startPositionUs =
          -getTimeline()
              .getPeriodByUid(id.periodUid, new Timeline.Period())
              .getPositionInWindowUs();
      // Add enough samples to the source so that the decoder can't decode everything at once.
      return new FakeMediaPeriod(
          trackGroupArray,
          allocator,
          (format, mediaPeriodId) ->
              ImmutableList.of(
                  oneByteSample(startPositionUs, C.BUFFER_FLAG_KEY_FRAME),
                  oneByteSample(startPositionUs + 10_000),
                  END_OF_STREAM_ITEM),
          mediaSourceEventDispatcher,
          drmSessionManager,
          drmEventDispatcher,
          /* deferOnPrepared= */ false) {
        @Override
        protected FakeSampleStream createSampleStream(
            Allocator allocator,
            MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
            DrmSessionManager drmSessionManager,
            DrmSessionEventListener.EventDispatcher drmEventDispatcher,
            Format initialFormat,
            List<FakeSampleStreamItem> fakeSampleStreamItems) {
          return new FakeSampleStream(
              allocator,
              mediaSourceEventDispatcher,
              drmSessionManager,
              drmEventDispatcher,
              initialFormat,
              fakeSampleStreamItems) {
            @Override
            public int readData(
                FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
              return allowStreamRead.get()
                  ? super.readData(formatHolder, buffer, readFlags)
                  : C.RESULT_NOTHING_READ;
            }
          };
        }
      };
    }
  }

  private static final class FakeLoaderCallback implements Loader.Callback<Loader.Loadable> {
    @Override
    public void onLoadCompleted(
        Loader.Loadable loadable, long elapsedRealtimeMs, long loadDurationMs) {}

    @Override
    public void onLoadCanceled(
        Loader.Loadable loadable, long elapsedRealtimeMs, long loadDurationMs, boolean released) {}

    @Override
    public Loader.LoadErrorAction onLoadError(
        Loader.Loadable loadable,
        long elapsedRealtimeMs,
        long loadDurationMs,
        IOException error,
        int errorCount) {
      return Loader.RETRY;
    }
  }

  private static final class AudioClockRendererWithoutSpeedChangeSupport
      extends FakeMediaClockRenderer {

    private PlaybackParameters playbackParameters;
    private boolean delayingPlaybackParameterReset;
    private long positionUs;

    public AudioClockRendererWithoutSpeedChangeSupport() {
      super(C.TRACK_TYPE_AUDIO);
      playbackParameters = PlaybackParameters.DEFAULT;
    }

    @Override
    protected void onPositionReset(
        long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
        throws ExoPlaybackException {
      super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
      this.positionUs = positionUs;
    }

    @Override
    public long getPositionUs() {
      return positionUs;
    }

    @Override
    public void setPlaybackParameters(PlaybackParameters playbackParameters) {
      this.playbackParameters = playbackParameters;
      // Similar to a real renderer, the missing speed support is only detected with a delay.
      delayingPlaybackParameterReset = true;
    }

    @Override
    public PlaybackParameters getPlaybackParameters() {
      if (delayingPlaybackParameterReset) {
        delayingPlaybackParameterReset = false;
        return playbackParameters;
      }
      return PlaybackParameters.DEFAULT;
    }
  }

  /** Forwarding {@link MediaPeriod} class with tracked reference for {@link #selectTracks}. */
  private static final class ForwardingMediaPeriod implements MediaPeriod {

    /** The wrapped {@link MediaPeriod} that method calls are forwarded to. */
    public final MediaPeriod mediaPeriod;

    /** Reference to last tracks selected through {@linkplain #selectTracks}. */
    public final AtomicReference<ExoTrackSelection[]> exoTrackSelectionReferenceList;

    public ForwardingMediaPeriod(
        MediaPeriod mediaPeriod,
        AtomicReference<ExoTrackSelection[]> exoTrackSelectionReferenceList) {
      this.mediaPeriod = mediaPeriod;
      this.exoTrackSelectionReferenceList = exoTrackSelectionReferenceList;
    }

    @Override
    public void prepare(Callback callback, long positionUs) {
      mediaPeriod.prepare(callback, positionUs);
    }

    @Override
    public void maybeThrowPrepareError() throws IOException {
      mediaPeriod.maybeThrowPrepareError();
    }

    @Override
    public TrackGroupArray getTrackGroups() {
      return mediaPeriod.getTrackGroups();
    }

    @Override
    public List<StreamKey> getStreamKeys(List<ExoTrackSelection> trackSelections) {
      return mediaPeriod.getStreamKeys(trackSelections);
    }

    @Override
    public long selectTracks(
        @Nullable ExoTrackSelection[] selections,
        boolean[] mayRetainStreamFlags,
        @Nullable SampleStream[] streams,
        boolean[] streamResetFlags,
        long positionUs) {
      exoTrackSelectionReferenceList.set(selections);
      return mediaPeriod.selectTracks(
          selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs);
    }

    @Override
    public void discardBuffer(long positionUs, boolean toKeyframe) {
      mediaPeriod.discardBuffer(positionUs, toKeyframe);
    }

    @Override
    public void setUsesStreamPrerollFlags() {
      mediaPeriod.setUsesStreamPrerollFlags();
    }

    @Override
    public boolean supportsStreamPrerollFlags() {
      return mediaPeriod.supportsStreamPrerollFlags();
    }

    @Override
    public long readDiscontinuity() {
      return mediaPeriod.readDiscontinuity();
    }

    @Override
    public long seekToUs(long positionUs) {
      return mediaPeriod.seekToUs(positionUs);
    }

    @Override
    public long getAdjustedSeekPositionUs(long positionUs, SeekParameters seekParameters) {
      return mediaPeriod.getAdjustedSeekPositionUs(positionUs, seekParameters);
    }

    @Override
    public long getBufferedPositionUs() {
      return mediaPeriod.getBufferedPositionUs();
    }

    @Override
    public long getNextLoadPositionUs() {
      return mediaPeriod.getNextLoadPositionUs();
    }

    @Override
    public boolean continueLoading(LoadingInfo loadingInfo) {
      return mediaPeriod.continueLoading(loadingInfo);
    }

    @Override
    public boolean isLoading() {
      return mediaPeriod.isLoading();
    }

    @Override
    public void reevaluateBuffer(long positionUs) {
      mediaPeriod.reevaluateBuffer(positionUs);
    }
  }

  /**
   * Returns an argument matcher for {@link Timeline} instances that ignores period and window uids.
   */
  private static ArgumentMatcher<Timeline> noUid(Timeline timeline) {
    return argument -> timelinesAreSame(argument, timeline);
  }

  /**
   * Creates a forwarding timeline that sets the {@link Timeline.Period#isPlaceholder} flag to true.
   * This is what happens when the player is stopped or a playback exception is thrown.
   */
  private static Timeline createPlaceholderWrapperTimeline(Timeline timeline) {
    return new ForwardingTimeline(timeline) {
      @Override
      public Period getPeriod(int periodIndex, Period period, boolean setIds) {
        Period superPeriod = super.getPeriod(periodIndex, period, setIds);
        superPeriod.isPlaceholder = true;
        return superPeriod;
      }
    };
  }

  /**
   * A {@link Player.Listener} to capture changes in the value returned by {@link
   * Player#getPlaybackSuppressionReason()}.
   */
  private static class PlaybackSuppressionReasonChangedListener implements Player.Listener {
    private final ImmutableList.Builder<Integer> playbackSuppressionList =
        new ImmutableList.Builder<>();

    @Override
    public void onPlaybackSuppressionReasonChanged(
        @PlaybackSuppressionReason int playbackSuppressionReason) {
      playbackSuppressionList.add(playbackSuppressionReason);
    }

    /**
     * Returns an immutable list of {@link PlaybackSuppressionReason} that correspond to all changes
     * in the value returned by {@link Player#getPlaybackSuppressionReason()}.
     */
    ImmutableList<Integer> getReasonChangedList() {
      return playbackSuppressionList.build();
    }
  }

  private static class TestAudioSink extends ForwardingAudioSink {
    private @Nullable Listener listener = null;

    public TestAudioSink(AudioSink sink) {
      super(sink);
    }

    @Override
    public void setListener(Listener listener) {
      this.listener = listener;
      super.setListener(listener);
    }
  }

  private static final class AsyncErrorTestMediaCodecRenderer extends MediaCodecRenderer {

    /* package */ AsyncErrorTestMediaCodecRenderer(
        MediaCodecAdapter.Factory mediaCodecAdapterFactory) {
      super(
          ApplicationProvider.getApplicationContext(),
          C.TRACK_TYPE_AUDIO,
          mediaCodecAdapterFactory,
          /* mediaCodecSelector= */ (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
              Collections.singletonList(
                  MediaCodecInfo.newInstance(
                      /* name= */ "test.audio.decoder",
                      /* mimeType= */ mimeType,
                      /* codecMimeType= */ mimeType,
                      /* capabilities= */ null,
                      /* hardwareAccelerated= */ false,
                      /* softwareOnly= */ true,
                      /* vendor= */ false)),
          /* enableDecoderFallback= */ false,
          /* assumedMinimumCodecOperatingRate= */ 0);
    }

    @Override
    public String getName() {
      return "AsyncErrorTestMediaCodecRenderer";
    }

    @Override
    protected @Capabilities int supportsFormat(MediaCodecSelector mediaCodecSelector, Format format)
        throws DecoderQueryException {
      return Objects.equals(format.sampleMimeType, ExoPlayerTestRunner.AUDIO_FORMAT.sampleMimeType)
          ? RendererCapabilities.create(C.FORMAT_HANDLED)
          : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
    }

    @Override
    protected List<MediaCodecInfo> getDecoderInfos(
        MediaCodecSelector mediaCodecSelector, Format format, boolean requiresSecureDecoder)
        throws DecoderQueryException {
      return mediaCodecSelector.getDecoderInfos(
          checkNotNull(format.sampleMimeType),
          /* requiresSecureDecoder= */ false,
          /* requiresTunnelingDecoder= */ false);
    }

    @Override
    protected MediaCodecAdapter.Configuration getMediaCodecConfiguration(
        MediaCodecInfo codecInfo,
        Format format,
        @Nullable MediaCrypto crypto,
        float codecOperatingRate) {
      return MediaCodecAdapter.Configuration.createForAudioDecoding(
          codecInfo, new MediaFormat(), format, crypto, /* loudnessCodecController= */ null);
    }

    @Override
    protected boolean processOutputBuffer(
        long positionUs,
        long elapsedRealtimeUs,
        @Nullable MediaCodecAdapter codec,
        @Nullable ByteBuffer buffer,
        int bufferIndex,
        int bufferFlags,
        int sampleCount,
        long bufferPresentationTimeUs,
        boolean isDecodeOnlyBuffer,
        boolean isLastBuffer,
        Format format) {
      if (getState() == STATE_STARTED && bufferPresentationTimeUs <= positionUs) {
        checkNotNull(codec).releaseOutputBuffer(bufferIndex, /* render= */ true);
        return true;
      }
      return false;
    }

    @Override
    protected void onCodecParametersChanged(CodecParameters codecParameters) {}

    @Override
    protected DecoderReuseEvaluation canReuseCodec(
        MediaCodecInfo codecInfo,
        Format oldFormat,
        Format newFormat,
        boolean isAdaptiveFormatChange) {
      return codecInfo.canReuseCodec(oldFormat, newFormat);
    }
  }

  private static final class AsyncErrorTestMediaCodecAdapter implements MediaCodecAdapter {

    private final int initialInputBufferCount;
    private final ArrayDeque<MediaCodec.BufferInfo> outputBuffers;
    private final AtomicReference<@Nullable RuntimeException> pendingException;
    private int availableInputBufferCount;
    private volatile @Nullable OnBufferAvailableListener onBufferAvailableListener;
    private volatile boolean hasDequeuedOutputBuffer;

    /* package */ AsyncErrorTestMediaCodecAdapter(int initialInputBufferCount) {
      this.initialInputBufferCount = initialInputBufferCount;
      this.outputBuffers = new ArrayDeque<>();
      this.pendingException = new AtomicReference<>();
      this.availableInputBufferCount = initialInputBufferCount;
    }

    @Override
    public int dequeueInputBufferIndex() {
      maybeThrow();
      if (availableInputBufferCount > 0) {
        availableInputBufferCount--;
        return 0;
      }
      return MediaCodec.INFO_TRY_AGAIN_LATER;
    }

    @Override
    public int dequeueOutputBufferIndex(MediaCodec.BufferInfo bufferInfo) {
      maybeThrow();
      if (!outputBuffers.isEmpty()) {
        MediaCodec.BufferInfo next = outputBuffers.removeFirst();
        bufferInfo.set(next.offset, next.size, next.presentationTimeUs, next.flags);
        hasDequeuedOutputBuffer = true;
        return 0;
      }
      return MediaCodec.INFO_TRY_AGAIN_LATER;
    }

    @Override
    public MediaFormat getOutputFormat() {
      maybeThrow();
      return new MediaFormat();
    }

    @Override
    public @Nullable ByteBuffer getInputBuffer(int index) {
      maybeThrow();
      return ByteBuffer.allocate(1024);
    }

    @Override
    public <E extends Exception> void useBuffer(ThrowingRunnable<E> runnable) throws E {
      maybeThrow();
      runnable.run();
    }

    @Override
    public void maybeThrowError() {
      maybeThrow();
    }

    @Override
    public @Nullable ByteBuffer getOutputBuffer(int index) {
      maybeThrow();
      return null;
    }

    @Override
    public void queueInputBuffer(
        int index, int offset, int size, long presentationTimeUs, int flags) {
      maybeThrow();
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      int outputSize = (flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ? 0 : Math.max(1, size);
      info.set(offset, outputSize, presentationTimeUs, flags);
      outputBuffers.addLast(info);
      @Nullable OnBufferAvailableListener listener = onBufferAvailableListener;
      if (listener != null) {
        listener.onOutputBufferAvailable();
      }
    }

    @Override
    public void queueSecureInputBuffer(
        int index, int offset, CryptoInfo info, long presentationTimeUs, int flags) {
      maybeThrow();
    }

    @Override
    public void releaseOutputBuffer(int index, boolean render) {
      maybeThrow();
      availableInputBufferCount++;
      @Nullable OnBufferAvailableListener listener = onBufferAvailableListener;
      if (listener != null) {
        listener.onInputBufferAvailable();
      }
    }

    @Override
    public void releaseOutputBuffer(int index, long renderTimeStampNs) {
      releaseOutputBuffer(index, /* render= */ true);
    }

    @Override
    public void flush() {
      maybeThrow();
      outputBuffers.clear();
      availableInputBufferCount = initialInputBufferCount;
    }

    @Override
    public void release() {}

    @Override
    public void setOnFrameRenderedListener(OnFrameRenderedListener listener, Handler handler) {}

    @Override
    public boolean registerOnBufferAvailableListener(OnBufferAvailableListener listener) {
      this.onBufferAvailableListener = listener;
      return true;
    }

    @Override
    public void setOutputSurface(Surface surface) {
      maybeThrow();
    }

    @Override
    public void detachOutputSurface() {
      maybeThrow();
    }

    @Override
    public void setParameters(Bundle params) {
      maybeThrow();
    }

    @Override
    public void setVideoScalingMode(@C.VideoScalingMode int scalingMode) {
      maybeThrow();
    }

    @Override
    public boolean needsReconfiguration() {
      return false;
    }

    @Override
    public PersistableBundle getMetrics() {
      return new PersistableBundle();
    }

    @Override
    public void subscribeToVendorParameters(List<String> names) {
      maybeThrow();
    }

    @Override
    public void unsubscribeFromVendorParameters(List<String> names) {
      maybeThrow();
    }

    /* package */ void notifyCodecError(RuntimeException exception) {
      pendingException.set(exception);
      @Nullable OnBufferAvailableListener listener = onBufferAvailableListener;
      if (listener != null) {
        listener.onCodecError();
      }
    }

    /* package */ boolean hasDequeuedOutputBuffer() {
      return hasDequeuedOutputBuffer;
    }

    private void maybeThrow() {
      @Nullable RuntimeException exception = pendingException.getAndSet(null);
      if (exception != null) {
        throw exception;
      }
    }
  }
}
