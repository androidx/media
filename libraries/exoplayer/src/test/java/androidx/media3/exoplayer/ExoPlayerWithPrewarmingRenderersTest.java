/*
 * Copyright (C) 2024 The Android Open Source Project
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

import static androidx.media3.common.Player.REPEAT_MODE_ONE;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.format;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.runUntilError;
import static com.google.common.truth.Truth.assertThat;
import static java.util.Objects.requireNonNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import android.content.Context;
import android.os.Handler;
import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.SystemClock;
import androidx.media3.datasource.TransferListener;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.ExoPlayer.PreloadConfiguration;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer;
import androidx.media3.exoplayer.metadata.MetadataOutput;
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.ExoPlayerTestRunner;
import androidx.media3.test.utils.FakeAudioRenderer;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeMediaClockRenderer;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeRenderer;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.FakeVideoRenderer;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.ParameterizedRobolectricTestRunner;

/** Unit test for {@link ExoPlayer} with the pre-warming render feature. */
@RunWith(ParameterizedRobolectricTestRunner.class) // TODO: b/510217604 - Remove parameterization.
public class ExoPlayerWithPrewarmingRenderersTest {

  private final Context context = ApplicationProvider.getApplicationContext();

  @ParameterizedRobolectricTestRunner.Parameters(name = "perStream={0}")
  public static ImmutableList<Boolean> params() {
    return ImmutableList.of(Boolean.FALSE, Boolean.TRUE);
  }

  @ParameterizedRobolectricTestRunner.Parameter(0)
  @BindFlag(Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION)
  public Boolean perStreamMediaProgressionEnabled;

  @Rule
  public ShadowMediaCodecConfig mediaCodecConfig =
      ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Test
  public void play_withTwoItemsAndPrewarming_secondaryRendererisEnabledButNotStarted()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is being pre-warmed.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Play until second item is started.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_withThreeItemsAndPrewarming_playerSuccessfullyPrewarmsAndSwapsBackToPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the secondary renderer is being pre-warmed.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Play until the primary renderer is being pre-warmed.
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    // Play until past transition back to primary renderer for third media item.
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_STARTED);
    @Renderer.State int videoState3 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState3 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState3).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void
      play_multipleItemPlaylistAndSecondaryRendererLastActive_prewarmsAndUsesSecondaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist with 2 videos, 2 audio-only items, and 1 final video item.
    // Secondary-renderer should be last used and therefore pre-warmed for final item.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();
    player.play();
    // Play until the secondary video renderer is started (playing the second video item).
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    // Play to the audio items.
    advance(player)
        .untilBackgroundThreadCondition(() ->
            secondaryVideoRenderer.getState() == Renderer.STATE_DISABLED
                && videoRenderer.getState() == Renderer.STATE_DISABLED);

    // Play until the secondary video renderer is enabled for pre-warming the final video item.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Play until the final media item is started.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();

    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void prepare_withPeriodBetweenPlayingAndPrewarmingPeriods_playerSuccessfullyPrewarms()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(2 * C.MICROS_PER_SECOND)
                .build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Advance media periods until secondary renderer is being pre-warmed.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int secondaryVideoState = secondaryVideoRenderer.getState();
    player.release();

    assertThat(secondaryVideoState).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      prepare_withPeriodBetweenPlayingAndPrewarmingWithDurationsGreaterThanAdvancementThreshold_playerDoesNotPrewarm()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that would prevent pre-warming at normal speed with duration limit for reading
    // period advancement.
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(10 * C.MICROS_PER_SECOND)
                .build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Run player for a short time and the secondary renderer will not be enabled for pre-warming.
    long initialTime = SystemClock.DEFAULT.currentTimeMillis();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> SystemClock.DEFAULT.currentTimeMillis() - initialTime > 500);
    @Renderer.State int secondaryVideoState = secondaryVideoRenderer.getState();
    player.release();

    assertThat(secondaryVideoState).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void
      prepare_withPeriodBetweenPlayingAndPrewarmingWithDoubleSpeed_playerSuccessfullyPrewarms()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that would prevent pre-warming at normal speed with duration limit for reading
    // period advancement.
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(10 * C.MICROS_PER_SECOND)
                .build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();
    player.setPlaybackSpeed(2.0f);

    // Advance media periods until secondary renderer is being pre-warmed.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int secondaryVideoState = secondaryVideoRenderer.getState();
    player.release();

    assertThat(secondaryVideoState).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      setPlayWhenReady_playFromPauseWithPrewarmingPrimaryRenderer_primaryRendererIsEnabledButNotStarted()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the primary renderer has been enabled, but not yet started.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    @Renderer.State int videoState3 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState3 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState3).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      setPlayWhenReady_playFromPauseWithPrewarmingNonTransitioningRenderer_rendererIsEnabledButNotStarted()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the primary renderer has been enabled, but not yet started.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState3 = videoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      setTrackSelectionParameters_onPlayingPeriodUsingSecondaryAndPrimaryIsPrewarming_renderersNotSwapped()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the primary renderer is being prewarmed, but not yet started.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Disable the Audio track to trigger track reselection.
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      setTrackSelectionParameters_onPlayingPeriodWithPrewarmingNonTransitioningPrimaryRenderer_swapsToSecondaryRendererForPrewarming()
          throws Exception {
    Format videoFormat1 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(800_000).build();
    Format videoFormat2 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(500_000).build();
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    DefaultTrackSelector.Parameters defaultTrackSelectorParameters =
        new DefaultTrackSelector.Parameters.Builder()
            .setMaxVideoBitrate(videoFormat2.averageBitrate)
            .setExceedVideoConstraintsIfNecessary(false)
            .build();
    DefaultTrackSelector defaultTrackSelector =
        new DefaultTrackSelector(context, defaultTrackSelectorParameters);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setTrackSelector(defaultTrackSelector)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    player.setMediaSources(
        ImmutableList.of(
            // Set media source with a video track with average bitrate above max.
            new FakeMediaSource(new FakeTimeline(), videoFormat1, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), videoFormat1, videoFormat2)));
    player.prepare();

    // Play a bit until the primary renderer is being pre-warmed, but not yet started.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    SampleStream sampleStream1 = videoRenderer.getStream();
    // Set maximum video bitrate to trigger track reselection and enable video on first media item.
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setMaxVideoBitrate(videoFormat1.averageBitrate)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    SampleStream sampleStream2 = videoRenderer.getStream();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(sampleStream1).isNotEqualTo(sampleStream2);
  }

  @Test
  public void
      setTrackSelectionParameters_onPeriodAfterReadingWithEarlyEnabledSecondaryRenderer_createsNewSampleStreamForPrewarmingRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Format videoFormat1 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(800_000).build();
    Format videoFormat2 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(500_000).build();
    Timeline timeline = new FakeTimeline();
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            // Use FakeBlockingMediaSource so the reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(timeline, videoFormat1),
            new FakeMediaSource(timeline, videoFormat1, videoFormat2)));
    player.prepare();
    // Play until the second renderer has been enabled and reading period has not advanced.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    SampleStream videoStream1 = videoRenderer.getStream();
    SampleStream secondaryVideoStream1 = secondaryVideoRenderer.getStream();

    // Set max bitrate to trigger track reselection.
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setMaxVideoBitrate(videoFormat2.averageBitrate)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    advance(player).untilPendingCommandsAreFullyHandled();
    SampleStream videoStream2 = videoRenderer.getStream();
    SampleStream secondaryVideoStream2 = secondaryVideoRenderer.getStream();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoStream1).isEqualTo(videoStream2);
    assertThat(secondaryVideoStream2).isNotNull();
    assertThat(secondaryVideoStream1).isNotEqualTo(secondaryVideoStream2);
  }

  @Test
  public void
      setTrackSelectionParameters_onPeriodAfterReadingWithEarlyEnabledNonTransitioningPrimaryRenderer_createsNewSampleStreamForPrewarmingRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Renderer audioRenderer = player.getRenderer(/* index= */ 1);
    Format videoFormat1 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(800_000).build();
    Format videoFormat2 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(500_000).build();
    Timeline timeline = new FakeTimeline();
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            // Use FakeBlockingMediaSource so the reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(timeline, videoFormat1, videoFormat2)));
    player.prepare();
    // Play until the second renderer has been enabled and reading period has not advanced.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    SampleStream videoStream1 = videoRenderer.getStream();
    SampleStream audioStream1 = audioRenderer.getStream();

    // Set max bitrate to trigger track reselection.
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setMaxVideoBitrate(videoFormat2.averageBitrate)
            .build());
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    advance(player).untilPendingCommandsAreFullyHandled();
    SampleStream videoStream2 = videoRenderer.getStream();
    SampleStream audioStream2 = audioRenderer.getStream();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(audioStream1).isEqualTo(audioStream2);
    assertThat(videoStream2).isNotNull();
    assertThat(videoStream1).isNotEqualTo(videoStream2);
  }

  @Test
  public void
      setTrackSelectionParameters_enablingTrackOnNextPeriodAfterPreviouslyDisabled_prewarmsRendererOnNextPeriod()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Format videoFormat1 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(500_000).build();
    Format videoFormat2 =
        ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setAverageBitrate(1_000_000).build();
    DefaultTrackSelector trackSelector = new DefaultTrackSelector(context);
    trackSelector.setParameters(
        trackSelector
            .buildUponParameters()
            .setMaxVideoBitrate(videoFormat1.averageBitrate)
            .setExceedVideoConstraintsIfNecessary(/* exceedVideoConstraintsIfNecessary= */ false));
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setTrackSelector(trackSelector)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Timeline timeline = new FakeTimeline();
    FakeBlockingMediaSource firstSource =
        new FakeBlockingMediaSource(timeline, videoFormat1, ExoPlayerTestRunner.AUDIO_FORMAT);
    MediaSource secondSource =
        new FakeMediaSource(timeline, videoFormat2, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(firstSource, secondSource));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int initialSecondaryVideoState = secondaryVideoRenderer.getState();

    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setMaxVideoBitrate(videoFormat2.averageBitrate)
            .build());
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int secondaryVideoStateAfterReselection = secondaryVideoRenderer.getState();
    firstSource.unblockReads();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(initialSecondaryVideoState).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoStateAfterReselection).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      play_errorByPrewarmingSecondaryRendererOnThirdPeriodAfterSecondPeriodWithoutTrack_recoversWithoutRemovingSecondPeriod()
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
    AtomicBoolean shouldSecondaryThrow = new AtomicBoolean(true);
    FakeRenderer videoPrimaryRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer videoSecondaryRenderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            if (shouldSecondaryThrow.getAndSet(false)) {
              throw createRendererException(
                  new IllegalStateException(),
                  ExoPlayerTestRunner.VIDEO_FORMAT,
                  PlaybackException.ERROR_CODE_DECODING_FAILED);
            }
            super.render(positionUs, elapsedRealtimeUs);
          }
        };
    FakeMediaClockRenderer aacRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_AAC, /* waitForStreamEndPositionBeforeEnding= */ true);
    FakeMediaClockRenderer opusRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_OPUS, /* waitForStreamEndPositionBeforeEnding= */ true);
    RenderersFactory renderersFactory =
        new RenderersFactory() {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return new Renderer[] {videoPrimaryRenderer, aacRenderer, opusRenderer};
          }

          @Override
          public @Nullable Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return Objects.equals(renderer, videoPrimaryRenderer) ? videoSecondaryRenderer : null;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(500_000).build());
    AtomicInteger secondSourceCreatePeriodCount = new AtomicInteger();
    MediaSource source1 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatAac);
    MediaSource source2 =
        new FakeMediaSource(periodTimeline, formatOpus) {
          @Override
          public MediaPeriod createPeriod(
              MediaPeriodId id, Allocator allocator, long startPositionUs) {
            secondSourceCreatePeriodCount.incrementAndGet();
            return super.createPeriod(id, allocator, startPositionUs);
          }
        };
    MediaSource source3 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatOpus);
    player.setMediaSources(ImmutableList.of(source1, source2, source3));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(shouldSecondaryThrow.get()).isFalse();
    assertThat(secondSourceCreatePeriodCount.get()).isEqualTo(1);
    assertThat(videoPrimaryRenderer.getFormatsRead())
        .containsExactly(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus, formatOpus);
  }

  @Test
  public void
      setTrackSelectionParameters_onPeriodAfterEarlyEnabledPeriod_prewarmingRendererKeepsSampleStreams()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicReference<Pair<ExoTrackSelection.Definition, Integer>> selectedAudioTrack =
        new AtomicReference<>();
    DefaultTrackSelector.Parameters trackSelectionParameters =
        new DefaultTrackSelector.Parameters.Builder()
            .setExceedAudioConstraintsIfNecessary(false)
            .build();
    DefaultTrackSelector trackSelector =
        new DefaultTrackSelector(context, trackSelectionParameters) {
          @Override
          protected @Nullable Pair<ExoTrackSelection.Definition, Integer> selectAudioTrack(
              MappedTrackInfo mappedTrackInfo,
              @RendererCapabilities.Capabilities int[][][] rendererFormatSupports,
              @RendererCapabilities.AdaptiveSupport int[] rendererMixedMimeTypeAdaptationSupports,
              Parameters params)
              throws ExoPlaybackException {
            Pair<ExoTrackSelection.Definition, Integer> result =
                super.selectAudioTrack(
                    mappedTrackInfo,
                    rendererFormatSupports,
                    rendererMixedMimeTypeAdaptationSupports,
                    params);
            selectedAudioTrack.set(result);
            return result;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .setTrackSelector(trackSelector)
            .build();
    Format audioFormat =
        ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setAverageBitrate(70_000).build();
    FakeMediaSource mediaSource =
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, audioFormat);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Renderer audioRenderer = player.getRenderer(/* index= */ 1);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            mediaSource));
    player.prepare();

    // Play a bit until the final media source has been prepared and gone through track selection.
    player.play();
    advance(player).untilBackgroundThreadCondition(() -> selectedAudioTrack.get() != null);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    SampleStream secondaryVideoStream1 = secondaryVideoRenderer.getStream();
    // Disable the Audio track to trigger track reselection.
    player.setTrackSelectionParameters(
        player.getTrackSelectionParameters().buildUpon().setMaxAudioBitrate(60_000).build());
    advance(player)
        .untilBackgroundThreadCondition(() -> audioRenderer.getState() == Renderer.STATE_DISABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    SampleStream secondaryVideoStream2 = secondaryVideoRenderer.getStream();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoStream1).isEqualTo(secondaryVideoStream2);
    assertThat(selectedAudioTrack.get()).isNull();
  }

  @Test
  public void
      seek_intoCurrentPeriodWithPrimaryBeforeReadingPeriodAdvanced_resetsPrewarmingRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is pre-warming.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    SampleStream secondaryVideoStream1 = secondaryVideoRenderer.getStream();
    // Seek to position in current period.
    player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 3000);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    SampleStream secondaryVideoStream2 = secondaryVideoRenderer.getStream();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoStream1).isNotEqualTo(secondaryVideoStream2);
  }

  @Test
  public void
      seek_intoCurrentPeriodWithSecondaryBeforeReadingPeriodAdvanced_doesNotSwapToPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started.
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    SampleStream videoStream1 = videoRenderer.getStream();
    // Seek to position in current period.
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 3000);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    SampleStream videoStream2 = videoRenderer.getStream();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoStream1).isNotEqualTo(videoStream2);
  }

  @Test
  public void seek_intoCurrentPeriodWithSecondaryAndReadingPeriodAdvanced_swapsToPrimaryRenderer()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    SampleStream videoStream1 = videoRenderer.getStream();
    // Seek to position in current period.
    player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 500);
    advance(player).untilPendingCommandsAreFullyHandled();
    // Play until the non-playing renderer is pre-warming on the third media item.
    if (perStreamMediaProgressionEnabled) {
      advance(player)
          .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    } else {
      advance(player)
          .untilBackgroundThreadCondition(
              () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    }
    SampleStream videoStream2 = videoRenderer.getStream();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    if (perStreamMediaProgressionEnabled) {
      // With per-stream progression, the active secondary renderer stays enabled on period 1
      // instead of swapping to primary, while primary is disabled and re-enabled on period 2.
      assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
      assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
      assertThat(videoStream1).isNotEqualTo(videoStream2);
    } else {
      assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
      assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_ENABLED);
    }
  }

  @Test
  public void seekTo_secondaryPrewarmingAndAudioReadAhead_keepsVideoEnabled() throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicBoolean allowVideoEndOfStream = new AtomicBoolean(false);
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    AtomicReference<FakeVideoRenderer> videoRendererRef = new AtomicReference<>();
    AtomicReference<FakeAudioRenderer> audioRendererRef = new AtomicReference<>();
    RenderersFactory renderersFactory =
        new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            FakeVideoRenderer videoRenderer =
                new FakeVideoRenderer(
                    fakeClock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                    videoRendererEventListener) {
                  @Override
                  public boolean isEnded() {
                    return allowVideoEndOfStream.get() && super.isEnded();
                  }
                };
            FakeAudioRenderer audioRenderer =
                new FakeAudioRenderer(
                    fakeClock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                    audioRendererEventListener) {
                  @Override
                  protected void onStreamChanged(
                      Format[] formats,
                      long startPositionUs,
                      long offsetUs,
                      MediaPeriodId mediaPeriodId)
                      throws ExoPlaybackException {
                    super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                    if (getTimeline().getIndexOfPeriod(mediaPeriodId.periodUid) == 1) {
                      audioAdvancedToPeriod2.set(true);
                    }
                  }
                };
            videoRendererRef.set(videoRenderer);
            audioRendererRef.set(audioRenderer);
            return new Renderer[] {videoRenderer, audioRenderer};
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(renderersFactory)
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    MediaSource mediaSource1 =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setPeriodCount(1)
                    .setDurationUs(15_000_000L)
                    .build()),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT) {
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
                  MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  Format initialFormat,
                  List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
                if (MimeTypes.isVideo(initialFormat.sampleMimeType)) {
                  return new FakeSampleStream(
                      allocator,
                      mediaSourceEventDispatcher,
                      drmSessionManager,
                      drmEventDispatcher,
                      initialFormat,
                      fakeSampleStreamItems) {
                    @Override
                    public int readData(
                        FormatHolder formatHolder, DecoderInputBuffer buffer, int readFlags) {
                      int result = super.readData(formatHolder, buffer, readFlags);
                      if (!allowVideoEndOfStream.get()
                          && result == C.RESULT_BUFFER_READ
                          && buffer.isEndOfStream()) {
                        buffer.clear();
                        return C.RESULT_NOTHING_READ;
                      }
                      return result;
                    }
                  };
                }
                return super.createSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    fakeSampleStreamItems);
              }
            };
          }
        };
    MediaSource mediaSource2 =
        new FakeMediaSource(
            new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(mediaSource1, mediaSource2));

    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 6_000);
    advance(player)
        .untilBackgroundThreadCondition(() ->
            audioAdvancedToPeriod2.get()
                && secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);

    player.seekTo(/* positionMs= */ 1_000);
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(requireNonNull(videoRendererRef.get()).enabledCount).isEqualTo(1);
    assertThat(requireNonNull(videoRendererRef.get()).getState()).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoRenderer.getState()).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(requireNonNull(audioRendererRef.get()).enabledCount).isEqualTo(2);

    allowVideoEndOfStream.set(true);
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  @Test
  public void seek_pastReadingPeriodWithSecondaryRendererOnPlayingPeriod_swapsToPrimaryRenderer()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started.
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Seek to position in following period.
    player.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 3000);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void
      removeMediaItem_onPlayingPeriodWithSecondaryRendererBeforeReadingPeriodAdvanced_swapsToPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started and primary is pre-warming.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Remove the reading period.
    player.removeMediaItem(1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void
      removeMediaItem_onPlayingPeriodWithSecondaryRendererAfterReadingPeriodAdvanced_swapsToPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started and primary is pre-warming.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    player.removeMediaItem(1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void
      removeMediaItem_onPrewarmingPeriodWithPrewarmingPrimaryRendererAfterReadingPeriodAdvanced_swapsToPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started and primary is pre-warming.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Remove pre-warming media item.
    player.removeMediaItem(2);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      replaceMediaItem_pastPrewarmingPeriodWithSecondaryRendererOnPlayingPeriod_doesNotDisablePrewarming()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started.
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Replace media item past pre-warming period.
    player.replaceMediaItem(
        3,
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT).getMediaItem());
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      replaceMediaItem_onPrewarmingPeriodWithPrimaryRendererBeforeReadingPeriodAdvanced_disablesPrewarmingRendererOnly()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the primary renderer is pre-warming.
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Replace pre-warming media item.
    player.replaceMediaItem(
        2,
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT).getMediaItem());
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      setRepeatMode_withPrewarmingBeforeReadingPeriodAdvanced_disablesPrewarmingRendererOnly()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is started and primary is pre-warming.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    player.setRepeatMode(REPEAT_MODE_ONE);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_errorByPrewarmingSecondaryRendererBeforeAdvancingReadingPeriod_doesNotResetPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean attemptedRenderWithSecondaryRenderer = new AtomicBoolean(false);
    AtomicBoolean shouldSecondaryRendererThrow = new AtomicBoolean(true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRender(
                    fakeClock, attemptedRenderWithSecondaryRenderer, shouldSecondaryRendererThrow))
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is enabled and throws errors.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState = videoRenderer.getState();
    @Renderer.State int secondaryVideoState = secondaryVideoRenderer.getState();
    player.release();

    assertThat(attemptedRenderWithSecondaryRenderer.get()).isTrue();
    verify(listener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(videoState).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void
      play_errorByPrewarmingSecondaryRendererAfterAdvancingReadingPeriod_doesNotResetPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean attemptedRenderWithSecondaryRenderer = new AtomicBoolean(false);
    AtomicBoolean shouldSecondaryRendererThrow = new AtomicBoolean(true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRender(
                    fakeClock, attemptedRenderWithSecondaryRenderer, shouldSecondaryRendererThrow))
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is enabled and throws error.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    assertThat(attemptedRenderWithSecondaryRenderer.get()).isTrue();

    attemptedRenderWithSecondaryRenderer.set(false);
    // Play a bit so that primary renderer is enabled on second media item.
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    verify(listener).onPositionDiscontinuity(any(), any(), anyInt());
    // Secondary renderer will not be used subsequently after failure.
    assertThat(attemptedRenderWithSecondaryRenderer.get()).isFalse();
    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void play_errorByPrewarmingSecondaryRenderer_primaryRendererIsUsedOnSubsequentMediaItem()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean attemptedRenderWithSecondaryRenderer = new AtomicBoolean(false);
    AtomicBoolean shouldSecondaryRendererThrow = new AtomicBoolean(true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRender(
                    fakeClock, attemptedRenderWithSecondaryRenderer, shouldSecondaryRendererThrow))
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is enabled and throws error.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilBackgroundThreadCondition(attemptedRenderWithSecondaryRenderer::get);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    assertThat(attemptedRenderWithSecondaryRenderer.get()).isTrue();

    shouldSecondaryRendererThrow.set(false);
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    verify(listener).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void play_prewarmingErrorWithEarlyReadingAudio_disablesAudioAndCompletes()
      throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      return;
    }
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicBoolean audioAdvancedToPeriod2 = new AtomicBoolean(false);
    AtomicBoolean secondaryVideoThrew = new AtomicBoolean(false);
    AtomicBoolean audioDisabledAfterAdvancing = new AtomicBoolean(false);
    RenderersFactory renderersFactory =
        new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            HandlerWrapper clockAwareHandler =
                clock.createHandler(eventHandler.getLooper(), /* callback= */ null);
            return new Renderer[] {
              new FakeVideoRenderer(clockAwareHandler, videoRendererEventListener),
              new FakeAudioRenderer(clockAwareHandler, audioRendererEventListener) {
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

                @Override
                protected void onDisabled() {
                  super.onDisabled();
                  if (audioAdvancedToPeriod2.get()) {
                    audioDisabledAfterAdvancing.set(true);
                  }
                }
              }
            };
          }

          @Override
          public Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            if (renderer instanceof FakeVideoRenderer) {
              return new FakeVideoRenderer(
                  clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                  videoRendererEventListener) {
                @Override
                public void render(long positionUs, long elapsedRealtimeUs)
                    throws ExoPlaybackException {
                  if (audioAdvancedToPeriod2.get()
                      && secondaryVideoThrew.compareAndSet(false, true)) {
                    throw createRendererException(
                        new MediaCodecRenderer.DecoderInitializationException(
                            new Format.Builder().build(), new IllegalArgumentException(), false, 0),
                        this.getFormatHolder().format,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                  }
                  super.render(positionUs, elapsedRealtimeUs);
                }
              };
            }
            return null;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(renderersFactory)
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Renderer audioRenderer = player.getRenderer(/* index= */ 1);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT)));
    player.prepare();

    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilBackgroundThreadCondition(secondaryVideoThrew::get);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoStateAfterError = videoRenderer.getState();
    @Renderer.State int secondaryVideoStateAfterError = secondaryVideoRenderer.getState();
    @Renderer.State int audioStateAfterError = audioRenderer.getState();

    assertThat(audioAdvancedToPeriod2.get()).isTrue();
    assertThat(secondaryVideoThrew.get()).isTrue();
    assertThat(audioDisabledAfterAdvancing.get()).isTrue();
    assertThat(videoStateAfterError).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoStateAfterError).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(audioStateAfterError).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(player.getPlayerError()).isNull();

    advance(player).untilState(Player.STATE_ENDED);

    assertThat(player.getPlayerError()).isNull();
    assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
    player.release();
  }

  @Test
  public void stop_secondaryRendererThrowsOnStopAndDisable_transfersResourcesAndResetsState()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicBoolean throwOnStopAndDisable = new AtomicBoolean(false);
    AtomicBoolean secondaryStoppedThrew = new AtomicBoolean(false);
    AtomicBoolean secondaryDisabledThrew = new AtomicBoolean(false);
    AtomicBoolean secondaryResetCalled = new AtomicBoolean(false);
    AtomicBoolean transferResourcesToPrimaryReceived = new AtomicBoolean(false);
    RenderersFactory renderersFactory =
        new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
          @Override
          public Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            if (renderer instanceof FakeVideoRenderer) {
              return new FakeVideoRenderer(
                  clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                  videoRendererEventListener) {
                @Override
                public void handleMessage(@MessageType int messageType, @Nullable Object message)
                    throws ExoPlaybackException {
                  super.handleMessage(messageType, message);
                  if (messageType == Renderer.MSG_TRANSFER_RESOURCES
                      && Objects.equals(message, renderer)
                      && throwOnStopAndDisable.get()) {
                    transferResourcesToPrimaryReceived.set(true);
                  }
                }

                @Override
                protected void onStopped() {
                  super.onStopped();
                  if (throwOnStopAndDisable.get()) {
                    secondaryStoppedThrew.set(true);
                    throw new IllegalStateException("Simulated secondary stop failure");
                  }
                }

                @Override
                protected void onDisabled() {
                  super.onDisabled();
                  if (throwOnStopAndDisable.get()) {
                    secondaryDisabledThrew.set(true);
                    throw new IllegalStateException("Simulated secondary disable failure");
                  }
                }

                @Override
                protected void onReset() {
                  super.onReset();
                  if (throwOnStopAndDisable.get()) {
                    secondaryResetCalled.set(true);
                  }
                }
              };
            }
            return null;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(renderersFactory)
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();
    player.play();
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    assertThat(secondaryVideoRenderer.getState()).isEqualTo(Renderer.STATE_STARTED);

    throwOnStopAndDisable.set(true);
    player.stop();
    advance(player).untilPendingCommandsAreFullyHandled();

    assertThat(secondaryStoppedThrew.get()).isTrue();
    assertThat(secondaryDisabledThrew.get()).isTrue();
    assertThat(secondaryResetCalled.get()).isTrue();
    assertThat(transferResourcesToPrimaryReceived.get()).isTrue();
    assertThat(videoRenderer.getState()).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoRenderer.getState()).isEqualTo(Renderer.STATE_DISABLED);

    throwOnStopAndDisable.set(false);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    @Renderer.State int primaryStateAfterRestart = videoRenderer.getState();
    @Renderer.State int secondaryStateAfterRestart = secondaryVideoRenderer.getState();
    advance(player).untilState(Player.STATE_ENDED);

    assertThat(primaryStateAfterRestart).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryStateAfterRestart).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(player.getPlayerError()).isNull();
    player.release();
  }

  @Test
  public void
      play_withSecondaryRendererNonRecoverableErrorForMultipleMediaItems_primaryRendererIsUsed()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean attemptedRenderWithSecondaryRenderer = new AtomicBoolean(false);
    AtomicBoolean shouldSecondaryRendererThrow = new AtomicBoolean(true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRender(
                    fakeClock, attemptedRenderWithSecondaryRenderer, shouldSecondaryRendererThrow))
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(4 * C.MICROS_PER_SECOND)
                .build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(fakeTimeline, ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until pre-warming with second renderer is attempted.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    assertThat(attemptedRenderWithSecondaryRenderer.get()).isTrue();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 200);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    shouldSecondaryRendererThrow.set(false);
    advance(player).untilPosition(/* mediaItemIndex= */ 1, /* positionMs= */ 200);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState3 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState3 = secondaryVideoRenderer.getState();
    player.release();

    verify(listener).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState3).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void play_errorWithPrimaryRendererDuringPrewarming_doesNotResetSecondaryRenderer()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean shouldPrimaryRendererThrow = new AtomicBoolean(false);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
                  @Override
                  public Renderer[] createRenderers(
                      Handler eventHandler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    HandlerWrapper clockAwareHandler =
                        clock.createHandler(eventHandler.getLooper(), /* callback= */ null);
                    return new Renderer[] {
                      new FakeVideoRenderer(clockAwareHandler, videoRendererEventListener) {
                        @Override
                        public void render(long positionUs, long elapsedRealtimeUs)
                            throws ExoPlaybackException {
                          if (!shouldPrimaryRendererThrow.get()) {
                            super.render(positionUs, elapsedRealtimeUs);
                          } else {
                            throw createRendererException(
                                new MediaCodecRenderer.DecoderInitializationException(
                                    new Format.Builder().build(),
                                    new IllegalArgumentException(),
                                    false,
                                    0),
                                this.getFormatHolder().format,
                                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                          }
                        }
                      },
                      new FakeAudioRenderer(clockAwareHandler, audioRendererEventListener)
                    };
                  }
                })
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is pre-warming.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    shouldPrimaryRendererThrow.set(true);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_DISABLED);
    @Renderer.State int videoState3 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState3 = secondaryVideoRenderer.getState();
    player.release();

    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState3).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_errorWithPrimaryWhilePrewarmingSecondaryPriorToAdvancingReadingPeriod_restartingPlaybackWillUseSecondaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean shouldPrimaryRendererThrow = new AtomicBoolean(false);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
                  @Override
                  public Renderer[] createRenderers(
                      Handler eventHandler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    HandlerWrapper clockAwareHandler =
                        clock.createHandler(eventHandler.getLooper(), /* callback= */ null);
                    return new Renderer[] {
                      new FakeVideoRenderer(clockAwareHandler, videoRendererEventListener) {
                        @Override
                        public void render(long positionUs, long elapsedRealtimeUs)
                            throws ExoPlaybackException {
                          if (!shouldPrimaryRendererThrow.get()) {
                            super.render(positionUs, elapsedRealtimeUs);
                          } else {
                            throw createRendererException(
                                new MediaCodecRenderer.DecoderInitializationException(
                                    new Format.Builder().build(),
                                    new IllegalArgumentException(),
                                    false,
                                    0),
                                this.getFormatHolder().format,
                                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                          }
                        }
                      },
                      new FakeAudioRenderer(clockAwareHandler, audioRendererEventListener)
                    };
                  }
                })
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is enabled.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Force primary renderer to error, killing playback.
    shouldPrimaryRendererThrow.set(true);
    advance(player).untilPlayerError();
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    // Restart playback with primary renderer functioning properly.
    shouldPrimaryRendererThrow.set(false);
    player.prepare();
    player.play();
    advance(player).untilPosition(/* mediaItemIndex= */ 0, /* positionMs= */ 500);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState3 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState3 = secondaryVideoRenderer.getState();
    player.release();

    verify(listener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState3).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      play_errorWithSecondaryWhilePrewarmingPrimaryPriorToAdvancingReadingPeriod_restartingPlaybackWillPrewarmSecondaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean attemptedRenderWithSecondaryRenderer = new AtomicBoolean(false);
    AtomicBoolean shouldSecondaryRendererThrow = new AtomicBoolean(false);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRender(
                    fakeClock, attemptedRenderWithSecondaryRenderer, shouldSecondaryRendererThrow))
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until on second media item and the primary renderer is pre-warming.
    advance(player).untilStartOfMediaItem(/* mediaItemIndex= */ 1);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    // Force secondary renderer to error, killing playback.
    shouldSecondaryRendererThrow.set(true);
    runUntilError(player);
    // Restart playback with secondary renderer functioning properly.
    shouldSecondaryRendererThrow.set(false);
    player.prepare();
    // Play until secondary renderer is pre-warming.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    player.release();

    verify(listener).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(videoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_ENABLED);
  }

  @Test
  public void
      play_recoverableErrorWithPrimaryRendererDuringPrewarming_doesNotResetSecondaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean shouldPrimaryRendererThrowRecoverable = new AtomicBoolean(false);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
                  @Override
                  public Renderer[] createRenderers(
                      Handler eventHandler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    HandlerWrapper clockAwareHandler =
                        clock.createHandler(eventHandler.getLooper(), /* callback= */ null);
                    return new Renderer[] {
                      new FakeVideoRenderer(clockAwareHandler, videoRendererEventListener) {
                        @Override
                        public void render(long positionUs, long elapsedRealtimeUs)
                            throws ExoPlaybackException {
                          if (!shouldPrimaryRendererThrowRecoverable.get()) {
                            super.render(positionUs, elapsedRealtimeUs);
                          } else {
                            shouldPrimaryRendererThrowRecoverable.set(false);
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
                      },
                      new FakeAudioRenderer(clockAwareHandler, audioRendererEventListener)
                    };
                  }
                })
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is pre-warming.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState1 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState1 = secondaryVideoRenderer.getState();
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int videoState2 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState2 = secondaryVideoRenderer.getState();
    shouldPrimaryRendererThrowRecoverable.set(true);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_DISABLED);
    @Renderer.State int videoState3 = videoRenderer.getState();
    @Renderer.State int secondaryVideoState3 = secondaryVideoRenderer.getState();
    player.release();

    verify(listener).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(videoState1).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState1).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoState2).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoState2).isEqualTo(Renderer.STATE_STARTED);
    assertThat(videoState3).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(secondaryVideoState3).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_errorInDisablingPrewarmingSecondaryRendererDuringErrorRecovery_doesNotResetPrimaryRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    Player.Listener listener = mock(Player.Listener.class);
    AtomicBoolean attemptedRenderWithSecondaryRenderer = new AtomicBoolean(false);
    AtomicBoolean shouldSecondaryRendererThrow = new AtomicBoolean(true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRenderDisableAndReset(
                    fakeClock, attemptedRenderWithSecondaryRenderer, shouldSecondaryRendererThrow))
            .build();
    player.addListener(listener);
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    // Set a playlist that allows a new renderer to be enabled early.
    player.setMediaSources(
        ImmutableList.of(
            // Use FakeBlockingMediaSource so that reading period is not advanced when pre-warming.
            new FakeBlockingMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();

    // Play a bit until the second renderer is enabled and throws errors.
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoState = videoRenderer.getState();
    @Renderer.State int secondaryVideoState = secondaryVideoRenderer.getState();
    player.release();

    assertThat(attemptedRenderWithSecondaryRenderer.get()).isTrue();
    verify(listener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(videoState).isEqualTo(Renderer.STATE_STARTED);
    assertThat(secondaryVideoState).isEqualTo(Renderer.STATE_DISABLED);
  }

  @Test
  public void
      play_withNoSampleRendererAndInitialDiscontinuity_usesPrewarmingAndTransitionsWithoutError()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    RenderersFactory renderersFactoryWithNoSampleRenderer =
        new FakeRenderersFactorySupportingSecondaryVideoRenderer(
            fakeClock, /* includeNoSampleRenderer= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(renderersFactoryWithNoSampleRenderer)
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Renderer noSampleRenderer = player.getRenderer(/* index= */ 2);
    assertThat(secondaryVideoRenderer.getTrackType()).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(noSampleRenderer.getTrackType()).isEqualTo(C.TRACK_TYPE_NONE);
    // Set a playlist that allows a new renderer to be enabled early and uses an initial
    // discontinuity.
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(
                new FakeTimeline(),
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT) {
              @Override
              public MediaPeriod createPeriod(
                  MediaPeriodId id, Allocator allocator, long startPositionUs) {
                FakeMediaPeriod fakeMediaPeriod =
                    (FakeMediaPeriod) super.createPeriod(id, allocator, startPositionUs);
                fakeMediaPeriod.setDiscontinuityPositionUs(100);
                return fakeMediaPeriod;
              }
            }));
    player.prepare();

    // Play until secondary video renderer item is started, verifying its being used for prewarming.
    // This step should not have any influence on the NoSampleRenderer and it should not throw.
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    @Renderer.State int noSampleRendererState = noSampleRenderer.getState();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(noSampleRendererState).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_withSecondaryVideoRendererAndCustomMediaPeriodInitialDiscontinuity_readsDiscontinuityDuringPrewarming()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    FakeRenderer audioRenderer = (FakeRenderer) player.getRenderer(/* index= */ 1);
    Format opusAudioFormat =
        ExoPlayerTestRunner.AUDIO_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .build();
    AtomicBoolean hasReadSecondPeriodDiscontinuity = new AtomicBoolean(false);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(
                new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, opusAudioFormat),
            new FakeMediaSource(
                new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT, opusAudioFormat) {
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
                        FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(0),
                        mediaSourceEventDispatcher,
                        drmSessionManager,
                        drmEventDispatcher,
                        /* deferOnPrepared= */ false) {
                      @Override
                      public long readDiscontinuity() {
                        if (hasReadSecondPeriodDiscontinuity.compareAndSet(false, true)) {
                          return 100;
                        }
                        return C.TIME_UNSET;
                      }
                    };
                mediaPeriod.setSupportsStreamPrerollFlags(false);
                return mediaPeriod;
              }
            }));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    boolean discontinuityReadWhenPrewarmingEnabled = hasReadSecondPeriodDiscontinuity.get();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(discontinuityReadWhenPrewarmingEnabled).isTrue();
    assertThat(audioRenderer.enabledCount).isEqualTo(2);
  }

  @Test
  public void
      play_withStaggeredSecondaryRenderersBeforeNonPrerollPeriod_synchronizesPrewarmingAcrossRenderers()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
                  @Override
                  public @Nullable Renderer createSecondaryRenderer(
                      Renderer renderer,
                      Handler eventHandler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    if (renderer instanceof FakeAudioRenderer) {
                      return new FakeAudioRenderer(
                          clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                          audioRendererEventListener);
                    }
                    return super.createSecondaryRenderer(
                        renderer,
                        eventHandler,
                        videoRendererEventListener,
                        audioRendererEventListener,
                        textRendererOutput,
                        metadataRendererOutput);
                  }
                })
            .build();
    Renderer primaryVideoRenderer = player.getRenderer(/* index= */ 0);
    Renderer primaryAudioRenderer = player.getRenderer(/* index= */ 1);
    Renderer secondaryAudioRenderer = player.getSecondaryRenderer(/* index= */ 1);
    AtomicBoolean hasReadThirdPeriodDiscontinuity = new AtomicBoolean(false);
    AtomicBoolean bothRenderersPrewarmingWhenDiscontinuityRead = new AtomicBoolean(false);
    Timeline shortPeriodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(50_000).build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(
                shortPeriodTimeline,
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(shortPeriodTimeline, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                shortPeriodTimeline,
                ExoPlayerTestRunner.VIDEO_FORMAT,
                ExoPlayerTestRunner.AUDIO_FORMAT) {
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
                        FakeMediaPeriod.TrackDataFactory.singleSampleWithTimeUs(0),
                        mediaSourceEventDispatcher,
                        drmSessionManager,
                        drmEventDispatcher,
                        /* deferOnPrepared= */ false) {
                      @Override
                      public long readDiscontinuity() {
                        if (hasReadThirdPeriodDiscontinuity.compareAndSet(false, true)) {
                          bothRenderersPrewarmingWhenDiscontinuityRead.set(
                              primaryVideoRenderer.getState() == Renderer.STATE_ENABLED
                                  && primaryAudioRenderer.getState() == Renderer.STATE_ENABLED
                                  && secondaryAudioRenderer.getState() == Renderer.STATE_STARTED);
                          return 100;
                        }
                        return C.TIME_UNSET;
                      }
                    };
                mediaPeriod.setSupportsStreamPrerollFlags(false);
                return mediaPeriod;
              }
            }));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(hasReadThirdPeriodDiscontinuity.get()).isTrue();
    assertThat(bothRenderersPrewarmingWhenDiscontinuityRead.get()).isTrue();
  }

  @Test
  public void
      positionDiscontinuity_inPlayingPeriodWithSecondaryRendererPrewarming_disablesAndResetsPrewarmingRenderer()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    AtomicBoolean tripDiscontinuity = new AtomicBoolean(false);
    FakeMediaSource discontinuityMediaSource =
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
            long positionInWindowUs =
                requireNonNull(getTimeline())
                    .getPeriodByUid(id.periodUid, new Timeline.Period())
                    .getPositionInWindowUs();
            long defaultFirstSampleTimeUs =
                positionInWindowUs >= 0 || id.isAd() ? 0 : -positionInWindowUs;
            AtomicBoolean wasDiscontinuityTripped = new AtomicBoolean(false);
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                FakeMediaPeriod.TrackDataFactory.samplesWithRateDurationAndKeyframeInterval(
                    defaultFirstSampleTimeUs,
                    /* sampleRate= */ 1.0f,
                    /* durationUs= */ 60_000_000,
                    /* keyFrameInterval= */ 1),
                /* syncSampleTimestampsUs= */ null,
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              public long readDiscontinuity() {
                if (tripDiscontinuity.compareAndSet(true, false)) {
                  wasDiscontinuityTripped.set(true);
                  return 100;
                }
                return super.readDiscontinuity();
              }

              @Override
              public long getBufferedPositionUs() {
                if (wasDiscontinuityTripped.get()) {
                  // Not fully buffered anymore, triggering downstream removal and prewarming reset.
                  return 50_000_000;
                }
                // Fully buffered initially to allow prewarming next period.
                return C.TIME_END_OF_SOURCE;
              }
            };
          }
        };
    player.setMediaSources(
        ImmutableList.of(
            discontinuityMediaSource,
            new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT)));
    player.prepare();
    player.play();
    // Play until secondary video renderer is pre-warming.
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);

    tripDiscontinuity.set(true);
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_DISABLED);

    assertThat(secondaryVideoRenderer.getState()).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(player.getPlaybackState()).isNotEqualTo(Player.STATE_ENDED);

    player.release();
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
    FakeRenderer secondaryVideoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    AtomicBoolean audioDisabledOnce = new AtomicBoolean(false);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onDisabled() {
            super.onDisabled();
            audioDisabledOnce.set(true);
          }
        };
    RenderersFactory renderersFactory =
        new RenderersFactory() {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return new Renderer[] {videoRenderer, audioRenderer};
          }

          @Override
          public @Nullable Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            if (renderer.equals(videoRenderer)) {
              return secondaryVideoRenderer;
            }
            return null;
          }
        };
    LoadControl loadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldStartPlayback(LoadControl.Parameters parameters) {
            return true;
          }

          @Override
          public boolean shouldContinuePreloading(
              PlayerId playerId,
              Timeline timeline,
              MediaPeriodId mediaPeriodId,
              long bufferedDurationUs) {
            return true;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .setPreloadConfiguration(new PreloadConfiguration(5_000_000L))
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
        .containsExactly(videoFormat1, videoFormat2)
        .inOrder();
    assertThat(secondaryVideoRenderer.getFormatsRead()).containsExactly(videoFormat3);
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
    FakeRenderer secondaryVideoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    AtomicBoolean audioDisabledOnce = new AtomicBoolean(false);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onDisabled() {
            super.onDisabled();
            audioDisabledOnce.set(true);
          }
        };
    RenderersFactory renderersFactory =
        new RenderersFactory() {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return new Renderer[] {videoRenderer, audioRenderer};
          }

          @Override
          public @Nullable Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            if (renderer.equals(videoRenderer)) {
              return secondaryVideoRenderer;
            }
            return null;
          }
        };
    LoadControl loadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldStartPlayback(LoadControl.Parameters parameters) {
            return true;
          }

          @Override
          public boolean shouldContinuePreloading(
              PlayerId playerId,
              Timeline timeline,
              MediaPeriodId mediaPeriodId,
              long bufferedDurationUs) {
            return true;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .setPreloadConfiguration(new PreloadConfiguration(5_000_000L))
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
    assertThat(secondaryVideoRenderer.getFormatsRead()).isEmpty();
    assertThat(audioRenderer.getFormatsRead())
        .containsExactly(audioFormat1, audioFormat3)
        .inOrder();
  }

  @Test
  public void
      play_withNonPreparedAudioOnlySecondPeriodAndThirdPeriod_doesNotSkipSecondPeriodWhenPrepared()
          throws Exception {
    Timeline periodTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(10_000)
                .build());
    Format videoFormat1 = ExoPlayerTestRunner.VIDEO_FORMAT.buildUpon().setId("v1").build();
    Format audioFormat1 = ExoPlayerTestRunner.AUDIO_FORMAT.buildUpon().setId("a1").build();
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
            .setFormats(audioFormat2)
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
    FakeRenderer secondaryVideoRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    AtomicBoolean audioDisabledOnce = new AtomicBoolean(false);
    FakeRenderer audioRenderer =
        new FakeRenderer(C.TRACK_TYPE_AUDIO) {
          @Override
          protected void onDisabled() {
            super.onDisabled();
            audioDisabledOnce.set(true);
          }
        };
    RenderersFactory renderersFactory =
        new RenderersFactory() {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return new Renderer[] {videoRenderer, audioRenderer};
          }

          @Override
          public @Nullable Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            if (renderer.equals(videoRenderer)) {
              return secondaryVideoRenderer;
            }
            return null;
          }
        };
    LoadControl loadControl =
        new DefaultLoadControl() {
          @Override
          public boolean shouldStartPlayback(LoadControl.Parameters parameters) {
            return true;
          }

          @Override
          public boolean shouldContinuePreloading(
              PlayerId playerId,
              Timeline timeline,
              MediaPeriodId mediaPeriodId,
              long bufferedDurationUs) {
            return true;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .setPreloadConfiguration(new PreloadConfiguration(5_000_000L))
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
    assertThat(secondaryVideoRenderer.getFormatsRead()).isEmpty();
    assertThat(audioRenderer.getFormatsRead())
        .containsExactly(audioFormat1, audioFormat2, audioFormat3)
        .inOrder();
  }

  @Test
  public void
      play_pauseAndResumeWithPrimaryRendererPrewarmingAfterDisabledPeriod_doesNotStartBeforePeriodTransition()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    Timeline timeline11s =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(11_000_000).build());
    Timeline timeline1s =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(timeline11s, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(timeline1s, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                timeline1s, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getPlaybackState() == Player.STATE_READY
                && videoRenderer.getState() == Renderer.STATE_DISABLED);
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_ENABLED);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int videoStateAfterPauseAndResume = videoRenderer.getState();
    advance(player)
        .untilBackgroundThreadCondition(() -> videoRenderer.getState() == Renderer.STATE_STARTED);
    @Renderer.State int videoStateInFinalPeriod = videoRenderer.getState();
    player.release();

    assertThat(videoStateAfterPauseAndResume).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(videoStateInFinalPeriod).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_pauseAndResumeWithSecondaryRendererPrewarmingAfterDisabledPeriod_doesNotStartBeforePeriodTransition()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Timeline timeline11s =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(11_000_000).build());
    Timeline timeline1s =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource(timeline1s, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(timeline11s, ExoPlayerTestRunner.VIDEO_FORMAT),
            new FakeMediaSource(timeline1s, ExoPlayerTestRunner.AUDIO_FORMAT),
            new FakeMediaSource(
                timeline1s, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentMediaItemIndex() == 1
                && secondaryVideoRenderer.getState() == Renderer.STATE_DISABLED);
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int secondaryVideoStateAfterPauseAndResume = secondaryVideoRenderer.getState();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_STARTED);
    @Renderer.State int secondaryVideoStateInFinalPeriod = secondaryVideoRenderer.getState();
    player.release();

    assertThat(secondaryVideoStateAfterPauseAndResume).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoStateInFinalPeriod).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_secondaryRendererReEnabledOnFourthPeriodWithPrimaryRendererPrewarmingFifthPeriod_startsRenderersInTargetPeriods()
          throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicBoolean shouldPrimaryRendererThrow = new AtomicBoolean(true);
    RenderersFactory renderersFactory =
        new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            HandlerWrapper clockAwareHandler =
                clock.createHandler(eventHandler.getLooper(), /* callback= */ null);
            return new Renderer[] {
              new FakeVideoRenderer(clockAwareHandler, videoRendererEventListener) {
                @Override
                public void render(long positionUs, long elapsedRealtimeUs)
                    throws ExoPlaybackException {
                  if (enabledCount == 2 && shouldPrimaryRendererThrow.compareAndSet(true, false)) {
                    throw createRendererException(
                        new MediaCodecRenderer.DecoderInitializationException(
                            new Format.Builder().build(),
                            new IllegalArgumentException(),
                            /* secureDecoderRequired= */ false,
                            /* errorCode= */ 0),
                        getFormatHolder().format,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
                  }
                  super.render(positionUs, elapsedRealtimeUs);
                }
              },
              new FakeAudioRenderer(clockAwareHandler, audioRendererEventListener) {
                @Override
                protected void onStreamChanged(
                    Format[] formats,
                    long startPositionUs,
                    long offsetUs,
                    MediaPeriodId mediaPeriodId)
                    throws ExoPlaybackException {
                  super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
                  isEnded = false;
                }
              }
            };
          }

          @Override
          public Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            if (renderer instanceof FakeVideoRenderer) {
              return new FakeVideoRenderer(
                  clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                  videoRendererEventListener) {
                @Override
                protected void onPositionReset(
                    long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
                    throws ExoPlaybackException {
                  super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
                  setCurrentStreamFinal();
                }
              };
            }
            return null;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(renderersFactory)
            .build();
    Renderer videoRenderer = player.getRenderer(/* index= */ 0);
    FakeVideoRenderer secondaryVideoRenderer =
        (FakeVideoRenderer) requireNonNull(player.getSecondaryRenderer(/* index= */ 0));
    Timeline periodTimeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDurationUs(1_000_000)
                .setWindowPositionInFirstPeriodUs(0)
                .build());
    FakeMediaPeriod.TrackDataFactory twoSampleTrackDataFactory =
        (unusedFormat, unusedMediaPeriodId) ->
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM);
    player.setMediaSources(
        ImmutableList.of(
            new FakeMediaSource.Builder()
                .setTimeline(periodTimeline)
                .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
                .setTrackDataFactory(twoSampleTrackDataFactory)
                .build(),
            new FakeMediaSource.Builder()
                .setTimeline(periodTimeline)
                .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
                .setTrackDataFactory(twoSampleTrackDataFactory)
                .build(),
            new FakeMediaSource.Builder()
                .setTimeline(periodTimeline)
                .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
                .setTrackDataFactory((format, unusedMediaPeriodId) ->
                    format.equals(ExoPlayerTestRunner.VIDEO_FORMAT)
                        ? ImmutableList.of(END_OF_STREAM_ITEM)
                        : ImmutableList.of(
                            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                            END_OF_STREAM_ITEM))
                .build(),
            new FakeMediaSource.Builder()
                .setTimeline(periodTimeline)
                .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
                .setTrackDataFactory(twoSampleTrackDataFactory)
                .build(),
            new FakeMediaSource.Builder()
                .setTimeline(periodTimeline)
                .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)
                .setTrackDataFactory(twoSampleTrackDataFactory)
                .build()));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentMediaItemIndex() == 1 && secondaryVideoRenderer.enabledCount == 3);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State
    int secondaryStateAfterPauseResumeInSecondPeriod = secondaryVideoRenderer.getState();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> player.getCurrentMediaItemIndex() == 2 && player.getCurrentPosition() >= 100);
    @Renderer.State int secondaryStateInThirdPeriod = secondaryVideoRenderer.getState();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            player.getCurrentMediaItemIndex() == 3
                && videoRenderer.getState() == Renderer.STATE_ENABLED);
    @Renderer.State int primaryStateInFourthPeriod = videoRenderer.getState();
    @Renderer.State int secondaryStateInFourthPeriod = secondaryVideoRenderer.getState();
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int primaryStateAfterPauseResumeInFourthPeriod = videoRenderer.getState();
    @Renderer.State
    int secondaryStateAfterPauseResumeInFourthPeriod = secondaryVideoRenderer.getState();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> player.getCurrentMediaItemIndex() == 4 && player.getCurrentPosition() >= 100);
    @Renderer.State int primaryStateInFifthPeriod = videoRenderer.getState();
    player.release();

    assertThat(secondaryStateAfterPauseResumeInSecondPeriod).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryStateInThirdPeriod).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(primaryStateInFourthPeriod).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryStateInFourthPeriod).isEqualTo(Renderer.STATE_STARTED);
    assertThat(primaryStateAfterPauseResumeInFourthPeriod).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryStateAfterPauseResumeInFourthPeriod).isEqualTo(Renderer.STATE_STARTED);
    assertThat(primaryStateInFifthPeriod).isEqualTo(Renderer.STATE_STARTED);
  }

  @Test
  public void
      play_periodTransitionWithEarlierIndexedRendererOnThirdPeriod_doesNotEnableWhilePreviousRendererActive()
          throws Exception {
    Format formatH264 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1280)
            .setHeight(720)
            .build();
    Format formatAv1 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_AV1)
            .setWidth(1280)
            .setHeight(720)
            .build();
    FakeRenderer h264PrimaryRenderer =
        createDelayedEndVideoRenderer(MimeTypes.VIDEO_H264, /* streamDurationUs= */ 50_000);
    FakeRenderer h264SecondaryRenderer =
        createDelayedEndVideoRenderer(MimeTypes.VIDEO_H264, /* streamDurationUs= */ 100_000);
    AtomicBoolean av1EnabledWhileH264RendererEnabled = new AtomicBoolean(false);
    FakeRenderer av1Renderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public @Capabilities int supportsFormat(Format format) {
            return Objects.equals(format.sampleMimeType, MimeTypes.VIDEO_AV1)
                ? RendererCapabilities.create(C.FORMAT_HANDLED)
                : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
          }

          @Override
          protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
              throws ExoPlaybackException {
            super.onEnabled(joining, mayRenderStartOfStream);
            if (h264PrimaryRenderer.getState() != STATE_DISABLED
                || h264SecondaryRenderer.getState() != STATE_DISABLED) {
              av1EnabledWhileH264RendererEnabled.set(true);
            }
          }
        };
    RenderersFactory renderersFactory =
        new RenderersFactory() {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return new Renderer[] {av1Renderer, h264PrimaryRenderer};
          }

          @Override
          public @Nullable Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return Objects.equals(renderer, h264PrimaryRenderer) ? h264SecondaryRenderer : null;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    MediaSource source1 = new FakeMediaSource(periodTimeline, formatH264);
    MediaSource source2 = new FakeMediaSource(periodTimeline, formatH264);
    MediaSource source3 = new FakeMediaSource(periodTimeline, formatAv1);
    player.setMediaSources(ImmutableList.of(source1, source2, source3));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(av1EnabledWhileH264RendererEnabled.get()).isFalse();
    assertThat(h264PrimaryRenderer.getFormatsRead()).containsExactly(formatH264);
    assertThat(h264SecondaryRenderer.getFormatsRead()).containsExactly(formatH264);
    assertThat(av1Renderer.getFormatsRead()).containsExactly(formatAv1);
  }

  @Test
  public void
      play_prewarmingThirdPeriodAcrossPeriodWithoutTrackWhileOtherRendererTransitions_playsAllPeriods()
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
    FakeRenderer videoPrimaryRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeRenderer videoSecondaryRenderer = new FakeRenderer(C.TRACK_TYPE_VIDEO);
    FakeMediaClockRenderer aacRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_AAC, /* waitForStreamEndPositionBeforeEnding= */ true);
    FakeMediaClockRenderer opusRenderer =
        createMediaClockAudioRenderer(
            MimeTypes.AUDIO_OPUS, /* waitForStreamEndPositionBeforeEnding= */ true);
    RenderersFactory renderersFactory =
        new RenderersFactory() {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return new Renderer[] {videoPrimaryRenderer, aacRenderer, opusRenderer};
          }

          @Override
          public @Nullable Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return Objects.equals(renderer, videoPrimaryRenderer) ? videoSecondaryRenderer : null;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(500_000).build());
    MediaSource source1 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatAac);
    MediaSource source2 = new FakeMediaSource(periodTimeline, formatOpus);
    MediaSource source3 =
        new FakeMediaSource(periodTimeline, ExoPlayerTestRunner.VIDEO_FORMAT, formatOpus);
    player.setMediaSources(ImmutableList.of(source1, source2, source3));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(videoPrimaryRenderer.getFormatsRead())
        .containsExactly(ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(videoSecondaryRenderer.getFormatsRead())
        .containsExactly(ExoPlayerTestRunner.VIDEO_FORMAT);
    assertThat(aacRenderer.getFormatsRead()).containsExactly(formatAac);
    assertThat(opusRenderer.getFormatsRead()).containsExactly(formatOpus, formatOpus);
  }

  @Test
  public void play_prewarmingThirdPeriodAcrossAlternateSameTrackTypeRendererPeriod_playsAllPeriods()
      throws Exception {
    Format formatH264 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1280)
            .setHeight(720)
            .build();
    Format formatAv1 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_AV1)
            .setWidth(1280)
            .setHeight(720)
            .build();
    FakeRenderer h264PrimaryRenderer =
        createDelayedEndVideoRenderer(MimeTypes.VIDEO_H264, /* streamDurationUs= */ 50_000);
    FakeRenderer h264SecondaryRenderer =
        createDelayedEndVideoRenderer(MimeTypes.VIDEO_H264, /* streamDurationUs= */ 50_000);
    AtomicBoolean av1EnabledWhileH264PrimaryEnabled = new AtomicBoolean(false);
    AtomicBoolean h264SecondaryPrewarmingWhenAv1Enabled = new AtomicBoolean(false);
    FakeRenderer av1Renderer =
        new FakeRenderer(C.TRACK_TYPE_VIDEO) {
          @Override
          public @Capabilities int supportsFormat(Format format) {
            return Objects.equals(format.sampleMimeType, MimeTypes.VIDEO_AV1)
                ? RendererCapabilities.create(C.FORMAT_HANDLED)
                : RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
          }

          @Override
          protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
              throws ExoPlaybackException {
            super.onEnabled(joining, mayRenderStartOfStream);
            if (h264PrimaryRenderer.getState() != STATE_DISABLED) {
              av1EnabledWhileH264PrimaryEnabled.set(true);
            }
            if (h264SecondaryRenderer.getState() == STATE_ENABLED) {
              h264SecondaryPrewarmingWhenAv1Enabled.set(true);
            }
          }
        };
    RenderersFactory renderersFactory =
        new RenderersFactory() {
          @Override
          public Renderer[] createRenderers(
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return new Renderer[] {av1Renderer, h264PrimaryRenderer};
          }

          @Override
          public @Nullable Renderer createSecondaryRenderer(
              Renderer renderer,
              Handler eventHandler,
              VideoRendererEventListener videoRendererEventListener,
              AudioRendererEventListener audioRendererEventListener,
              TextOutput textRendererOutput,
              MetadataOutput metadataRendererOutput) {
            return Objects.equals(renderer, h264PrimaryRenderer) ? h264SecondaryRenderer : null;
          }
        };
    ExoPlayer player =
        new TestExoPlayerBuilder(context).setRenderersFactory(renderersFactory).build();
    Timeline periodTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(100_000).build());
    MediaSource source1 = new FakeMediaSource(periodTimeline, formatH264);
    MediaSource source2 = new FakeMediaSource(periodTimeline, formatAv1);
    MediaSource source3 = new FakeMediaSource(periodTimeline, formatH264);
    player.setMediaSources(ImmutableList.of(source1, source2, source3));

    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    player.release();

    assertThat(av1EnabledWhileH264PrimaryEnabled.get()).isFalse();
    assertThat(h264SecondaryPrewarmingWhenAv1Enabled.get()).isTrue();
    assertThat(h264PrimaryRenderer.getFormatsRead()).containsExactly(formatH264);
    assertThat(av1Renderer.getFormatsRead()).containsExactly(formatAv1);
    assertThat(h264SecondaryRenderer.getFormatsRead()).containsExactly(formatH264);
  }

  @Test
  public void pauseAtEndOfMediaItems_withShortLastPeriod_doesNotPrewarmNextItem() throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    MediaSource firstItemSource =
        new ConcatenatingMediaSource2.Builder()
            .add(
                new FakeMediaSource(
                    new FakeTimeline(
                        new TimelineWindowDefinition.Builder().setDurationUs(2_000_000).build()),
                    ExoPlayerTestRunner.VIDEO_FORMAT))
            .add(
                new FakeMediaSource(
                    new FakeTimeline(
                        new TimelineWindowDefinition.Builder().setDurationUs(100_000).build()),
                    ExoPlayerTestRunner.AUDIO_FORMAT))
            .build();
    MediaSource secondItemSource =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder().setDurationUs(2_000_000).build()),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT);
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    player.setPauseAtEndOfMediaItems(true);
    player.setMediaSources(ImmutableList.of(firstItemSource, secondItemSource));

    player.prepare();
    player.play();
    advance(player).untilPlayWhenReadyIs(false);
    @Renderer.State int secondaryVideoStateAtPause = secondaryVideoRenderer.getState();
    @Player.State int playbackStateAtPause = player.getPlaybackState();
    int mediaItemIndexAtPause = player.getCurrentMediaItemIndex();
    long contentPositionAtPauseMs = player.getContentPosition();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    int mediaItemIndexAtEnd = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(secondaryVideoStateAtPause).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(playbackStateAtPause).isEqualTo(Player.STATE_READY);
    assertThat(mediaItemIndexAtPause).isEqualTo(0);
    assertThat(contentPositionAtPauseMs).isEqualTo(2_100);
    assertThat(mediaItemIndexAtEnd).isEqualTo(1);
    verify(listener, times(2))
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM);
  }

  @Test
  public void setPauseAtEndOfMediaItems_enabledWhilePrewarmingNextItem_disablesPrewarmingAndPauses()
      throws Exception {
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock))
            .build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);
    Renderer primaryVideoRenderer = player.getRenderer(/* index= */ 0);
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    FakeTimeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setDurationUs(2_000_000)
                .setWindowPositionInFirstPeriodUs(0)
                .build());
    MediaSource firstItemSource =
        new FakeMediaSource.Builder()
            .setTimeline(timeline)
            .setFormats(ExoPlayerTestRunner.VIDEO_FORMAT)
            .setTrackDataFactory((format, mediaPeriodId) ->
                ImmutableList.of(
                    format(format),
                    oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                    oneByteSample(/* timeUs= */ 1_500_000, C.BUFFER_FLAG_KEY_FRAME),
                    END_OF_STREAM_ITEM))
            .build();
    player.setMediaSources(
        ImmutableList.of(
            firstItemSource,
            new FakeMediaSource(
                timeline, ExoPlayerTestRunner.VIDEO_FORMAT, ExoPlayerTestRunner.AUDIO_FORMAT)));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(
            () -> secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    boolean primaryHasReadToEndWhenEnabled = primaryVideoRenderer.hasReadStreamToEnd();
    player.setPauseAtEndOfMediaItems(true);
    advance(player).untilPlayWhenReadyIs(false);
    @Renderer.State int secondaryVideoStateAtPause = secondaryVideoRenderer.getState();
    @Player.State int playbackStateAtPause = player.getPlaybackState();
    int mediaItemIndexAtPause = player.getCurrentMediaItemIndex();
    long contentPositionAtPauseMs = player.getContentPosition();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    int mediaItemIndexAtEnd = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(primaryHasReadToEndWhenEnabled).isFalse();
    assertThat(secondaryVideoStateAtPause).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(playbackStateAtPause).isEqualTo(Player.STATE_READY);
    assertThat(mediaItemIndexAtPause).isEqualTo(0);
    assertThat(contentPositionAtPauseMs).isEqualTo(2_000);
    assertThat(mediaItemIndexAtEnd).isEqualTo(1);
    verify(listener, times(2))
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM);
  }

  @Test
  public void
      setPauseAtEndOfMediaItems_enabledWhilePrewarmingCurrentAndNextItem_keepsPrewarmingCurrentItem()
          throws Exception {
    if (!perStreamMediaProgressionEnabled) {
      // Renderers only prewarm different periods with per-stream media progression.
      return;
    }
    Clock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    ExoPlayer player =
        new TestExoPlayerBuilder(context)
            .setClock(fakeClock)
            .setRenderersFactory(
                new FakeRenderersFactorySupportingSecondaryVideoRenderer(fakeClock) {
                  @Override
                  public @Nullable Renderer createSecondaryRenderer(
                      Renderer renderer,
                      Handler eventHandler,
                      VideoRendererEventListener videoRendererEventListener,
                      AudioRendererEventListener audioRendererEventListener,
                      TextOutput textRendererOutput,
                      MetadataOutput metadataRendererOutput) {
                    if (renderer instanceof FakeAudioRenderer) {
                      return new FakeAudioRenderer(
                          clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
                          audioRendererEventListener);
                    }
                    return super.createSecondaryRenderer(
                        renderer,
                        eventHandler,
                        videoRendererEventListener,
                        audioRendererEventListener,
                        textRendererOutput,
                        metadataRendererOutput);
                  }
                })
            .build();
    Renderer secondaryVideoRenderer = player.getSecondaryRenderer(/* index= */ 0);
    Renderer secondaryAudioRenderer = player.getSecondaryRenderer(/* index= */ 1);
    // The video renderer has no track in the last period of the first item, so it prewarms the
    // second item while the audio renderer is still prewarming the last period of the first item.
    MediaSource firstItemSource =
        new ConcatenatingMediaSource2.Builder()
            .add(
                new FakeMediaSource(
                    new FakeTimeline(
                        new TimelineWindowDefinition.Builder().setDurationUs(2_000_000).build()),
                    ExoPlayerTestRunner.VIDEO_FORMAT,
                    ExoPlayerTestRunner.AUDIO_FORMAT))
            .add(
                new FakeMediaSource(
                    new FakeTimeline(
                        new TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build()),
                    ExoPlayerTestRunner.AUDIO_FORMAT))
            .build();
    MediaSource secondItemSource =
        new FakeMediaSource(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder().setDurationUs(2_000_000).build()),
            ExoPlayerTestRunner.VIDEO_FORMAT,
            ExoPlayerTestRunner.AUDIO_FORMAT);
    player.setMediaSources(ImmutableList.of(firstItemSource, secondItemSource));

    player.prepare();
    player.play();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            secondaryAudioRenderer.getState() == Renderer.STATE_ENABLED
                && secondaryVideoRenderer.getState() == Renderer.STATE_ENABLED);
    int mediaItemIndexWhenPrewarming = player.getCurrentMediaItemIndex();
    long contentPositionWhenPrewarmingMs = player.getContentPosition();
    player.setPauseAtEndOfMediaItems(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    @Renderer.State int secondaryAudioStateAfterEnabling = secondaryAudioRenderer.getState();
    @Renderer.State int secondaryVideoStateAfterEnabling = secondaryVideoRenderer.getState();
    advance(player).untilPlayWhenReadyIs(false);
    @Player.State int playbackStateAtPause = player.getPlaybackState();
    int mediaItemIndexAtPause = player.getCurrentMediaItemIndex();
    long contentPositionAtPauseMs = player.getContentPosition();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    int mediaItemIndexAtEnd = player.getCurrentMediaItemIndex();
    player.release();

    assertThat(mediaItemIndexWhenPrewarming).isEqualTo(0);
    assertThat(contentPositionWhenPrewarmingMs).isLessThan(2_000);
    assertThat(secondaryAudioStateAfterEnabling).isEqualTo(Renderer.STATE_ENABLED);
    assertThat(secondaryVideoStateAfterEnabling).isEqualTo(Renderer.STATE_DISABLED);
    assertThat(playbackStateAtPause).isEqualTo(Player.STATE_READY);
    assertThat(mediaItemIndexAtPause).isEqualTo(0);
    assertThat(contentPositionAtPauseMs).isEqualTo(3_000);
    assertThat(mediaItemIndexAtEnd).isEqualTo(1);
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

  /** {@link FakeMediaSource} that prevents any reading of samples off the sample queue. */
  private static final class FakeBlockingMediaSource extends FakeMediaSource {

    private final AtomicBoolean blockReads;

    FakeBlockingMediaSource(Timeline timeline, Format... formats) {
      super(timeline, formats);
      blockReads = new AtomicBoolean(true);
    }

    void unblockReads() {
      blockReads.set(false);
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
            List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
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
              if (blockReads.get()) {
                return C.RESULT_NOTHING_READ;
              }
              return super.readData(formatHolder, buffer, readFlags);
            }
          };
        }
      };
    }
  }

  private static class FakeRenderersFactorySupportingSecondaryVideoRenderer
      implements RenderersFactory {
    protected final Clock clock;
    private final boolean includeNoSampleRenderer;

    public FakeRenderersFactorySupportingSecondaryVideoRenderer(Clock clock) {
      this(clock, /* includeNoSampleRenderer= */ false);
    }

    public FakeRenderersFactorySupportingSecondaryVideoRenderer(
        Clock clock, boolean includeNoSampleRenderer) {
      this.clock = clock;
      this.includeNoSampleRenderer = includeNoSampleRenderer;
    }

    @Override
    public Renderer[] createRenderers(
        Handler eventHandler,
        VideoRendererEventListener videoRendererEventListener,
        AudioRendererEventListener audioRendererEventListener,
        TextOutput textRendererOutput,
        MetadataOutput metadataRendererOutput) {
      HandlerWrapper clockAwareHandler =
          clock.createHandler(eventHandler.getLooper(), /* callback= */ null);
      Renderer[] renderers =
          new Renderer[] {
            new FakeVideoRenderer(clockAwareHandler, videoRendererEventListener),
            new FakeAudioRenderer(clockAwareHandler, audioRendererEventListener)
          };
      if (includeNoSampleRenderer) {
        renderers = Arrays.copyOf(renderers, renderers.length + 1);
        renderers[renderers.length - 1] =
            new NoSampleRenderer() {
              @Override
              public String getName() {
                return "NoSampleRenderer";
              }

              @Override
              public void render(long positionUs, long elapsedRealtimeUs) {}
            };
      }
      return renderers;
    }

    @Override
    public Renderer createSecondaryRenderer(
        Renderer renderer,
        Handler eventHandler,
        VideoRendererEventListener videoRendererEventListener,
        AudioRendererEventListener audioRendererEventListener,
        TextOutput textRendererOutput,
        MetadataOutput metadataRendererOutput) {
      if (renderer instanceof FakeVideoRenderer) {
        return new FakeVideoRenderer(
            clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
            videoRendererEventListener);
      }
      return null;
    }
  }

  private static final class FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRender
      extends FakeRenderersFactorySupportingSecondaryVideoRenderer {
    private final AtomicBoolean attemptedRenderWithSecondaryRenderer;
    private final AtomicBoolean shouldSecondaryRendererThrow;

    FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRender(
        Clock clock,
        AtomicBoolean attemptedRenderWithSecondaryRenderer,
        AtomicBoolean shouldSecondaryRendererThrow) {
      super(clock);
      this.attemptedRenderWithSecondaryRenderer = attemptedRenderWithSecondaryRenderer;
      this.shouldSecondaryRendererThrow = shouldSecondaryRendererThrow;
    }

    @Override
    public Renderer createSecondaryRenderer(
        Renderer renderer,
        Handler eventHandler,
        VideoRendererEventListener videoRendererEventListener,
        AudioRendererEventListener audioRendererEventListener,
        TextOutput textRendererOutput,
        MetadataOutput metadataRendererOutput) {
      if (renderer instanceof FakeVideoRenderer) {
        return new FakeVideoRenderer(
            clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
            videoRendererEventListener) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            attemptedRenderWithSecondaryRenderer.set(true);
            if (!shouldSecondaryRendererThrow.get()) {
              super.render(positionUs, elapsedRealtimeUs);
            } else {
              throw createRendererException(
                  new MediaCodecRenderer.DecoderInitializationException(
                      new Format.Builder().build(), new IllegalArgumentException(), false, 0),
                  this.getFormatHolder().format,
                  PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
            }
          }
        };
      }
      return null;
    }
  }

  private static final
  class FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRenderDisableAndReset
      extends FakeRenderersFactorySupportingSecondaryVideoRenderer {
    private final AtomicBoolean attemptedRenderWithSecondaryRenderer;
    private final AtomicBoolean shouldSecondaryRendererThrow;

    FakeRenderersFactorySupportingSecondaryVideoRendererThatThrowsOnRenderDisableAndReset(
        Clock clock,
        AtomicBoolean attemptedRenderWithSecondaryRenderer,
        AtomicBoolean shouldSecondaryRendererThrow) {
      super(clock);
      this.attemptedRenderWithSecondaryRenderer = attemptedRenderWithSecondaryRenderer;
      this.shouldSecondaryRendererThrow = shouldSecondaryRendererThrow;
    }

    @Override
    public Renderer createSecondaryRenderer(
        Renderer renderer,
        Handler eventHandler,
        VideoRendererEventListener videoRendererEventListener,
        AudioRendererEventListener audioRendererEventListener,
        TextOutput textRendererOutput,
        MetadataOutput metadataRendererOutput) {
      if (renderer instanceof FakeVideoRenderer) {
        return new FakeVideoRenderer(
            clock.createHandler(eventHandler.getLooper(), /* callback= */ null),
            videoRendererEventListener) {
          @Override
          public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
            attemptedRenderWithSecondaryRenderer.set(true);
            if (shouldSecondaryRendererThrow.get()) {
              throw createRendererException(
                  new MediaCodecRenderer.DecoderInitializationException(
                      new Format.Builder().build(), new IllegalArgumentException(), false, 0),
                  this.getFormatHolder().format,
                  PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
            }
            super.render(positionUs, elapsedRealtimeUs);
          }

          @Override
          public void onDisabled() {
            if (shouldSecondaryRendererThrow.get()) {
              throw new IllegalStateException();
            }
            super.onDisabled();
          }

          @Override
          public void onReset() {
            if (shouldSecondaryRendererThrow.get()) {
              throw new IllegalStateException();
            }
            super.onReset();
          }
        };
      }
      return null;
    }
  }
}
