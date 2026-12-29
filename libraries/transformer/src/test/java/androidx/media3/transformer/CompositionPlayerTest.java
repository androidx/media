/*
 * Copyright 2023 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.transformer;

import static androidx.media3.common.Player.STATE_BUFFERING;
import static androidx.media3.common.Player.STATE_ENDED;
import static androidx.media3.common.Player.STATE_IDLE;
import static androidx.media3.common.Player.STATE_READY;
import static androidx.media3.common.util.Util.usToMs;
import static androidx.media3.effect.DefaultGlFrameProcessor.BT709_SRGB;
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_FRAME_DISCONTINUITY_NUMBER;
import static androidx.media3.test.utils.AssetInfo.JPG_ASSET;
import static androidx.media3.test.utils.AssetInfo.MP4_12_5FPS;
import static androidx.media3.test.utils.AssetInfo.MP4_15FPS;
import static androidx.media3.test.utils.AssetInfo.MP4_ADVANCED_ASSET;
import static androidx.media3.test.utils.AssetInfo.MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S;
import static androidx.media3.test.utils.AssetInfo.MP4_SIMPLE_ASSET;
import static androidx.media3.test.utils.AssetInfo.WAV_ASSET;
import static androidx.media3.test.utils.TestUtil.createByteCountingAudioProcessor;
import static androidx.media3.test.utils.TestUtil.getCommandsAsList;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AV1;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AVC;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_RAW;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.play;
import static androidx.media3.transformer.EditedMediaItemSequence.withAudioFrom;
import static androidx.media3.transformer.TestUtil.ASSET_URI_PREFIX;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_RAW;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_RAW_STEREO_48000KHZ;
import static androidx.media3.transformer.TestUtil.FILE_PNG;
import static androidx.media3.transformer.TestUtil.FPS_10;
import static androidx.media3.transformer.TestUtil.FPS_30;
import static androidx.media3.transformer.TestUtil.FPS_60;
import static androidx.media3.transformer.TestUtil.FPS_HALF;
import static androidx.media3.transformer.TestUtil.assertTimestampsMatchFrameRate;
import static androidx.media3.transformer.TestUtil.createTestCompositionPlayer;
import static androidx.media3.transformer.TestUtil.createTestCompositionPlayerBuilder;
import static androidx.media3.transformer.TestUtil.createTestHardwareBufferCompositionPlayerBuilder;
import static androidx.media3.transformer.TestUtil.getIt35SampleDataByTimeUs;
import static androidx.media3.transformer.TestUtil.getQueuedContentTimesUs;
import static androidx.media3.transformer.TestUtil.setupAndPrepareHardwareBufferPlayer;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.ImmutableList.toImmutableList;
import static com.google.common.collect.Iterables.getLast;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static com.google.common.util.concurrent.MoreExecutors.newDirectExecutorService;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Rational;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.VideoCompositorSettings;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.SpeedChangingAudioProcessor;
import androidx.media3.common.audio.SpeedProvider;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Size;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameProcessor;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.SurfaceHolderFrameWriter;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.effect.AlphaScale;
import androidx.media3.effect.ColorConversion;
import androidx.media3.effect.DebugTraceUtil;
import androidx.media3.effect.DefaultGlFrameProcessor;
import androidx.media3.effect.MultipleInputVideoGraph;
import androidx.media3.effect.SpeedChangeEffect;
import androidx.media3.effect.TimestampAdjustment;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import androidx.media3.exoplayer.audio.TrimmingAudioProcessor;
import androidx.media3.exoplayer.video.VideoFrameReleaseControl.FrameTimingEvaluator;
import androidx.media3.test.utils.CapturingFrameProcessor;
import androidx.media3.test.utils.CapturingFrameProcessor.EosEvent;
import androidx.media3.test.utils.CapturingFrameProcessor.FramesEvent;
import androidx.media3.test.utils.EditedMediaItemAssetInfo;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeFrameProcessor;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.SequenceAssetInfo;
import androidx.media3.test.utils.TestSpeedProvider;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper;
import androidx.test.filters.SdkSuppress;
import com.google.common.base.Supplier;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.testing.junit.testparameterinjector.TestParameter;
import com.google.testing.junit.testparameterinjector.TestParameterValuesProvider;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/** Unit tests for {@link CompositionPlayer}. */
@RunWith(RobolectricTestParameterInjector.class)
public class CompositionPlayerTest {
  @Rule
  public ShadowMediaCodecConfig shadowMediaCodecConfig =
      ShadowMediaCodecConfig.withCodecs(
          /* decoders= */ ImmutableList.of(CODEC_INFO_AVC, CODEC_INFO_AV1),
          /* encoders= */ ImmutableList.of(CODEC_INFO_RAW));

  private static final long TEST_TIMEOUT_MS = 1_000;

  private static final SpeedProvider TEST_SPEED_PROVIDER =
      new SpeedProvider() {
        @Override
        public float getSpeed(long timeUs) {
          return 1f;
        }

        @Override
        public long getNextSpeedChangeTimeUs(long timeUs) {
          return C.TIME_UNSET;
        }
      };
  private static final SpeedProvider DOUBLE_SPEED_PROVIDER =
      new SpeedProvider() {
        @Override
        public float getSpeed(long timeUs) {
          return 2f;
        }

        @Override
        public long getNextSpeedChangeTimeUs(long timeUs) {
          return C.TIME_UNSET;
        }
      };

  private static final SpeedProvider HALF_SPEED_PROVIDER =
      new SpeedProvider() {
        @Override
        public float getSpeed(long timeUs) {
          return 0.5f;
        }

        @Override
        public long getNextSpeedChangeTimeUs(long timeUs) {
          return C.TIME_UNSET;
        }
      };
  private static final Input TWO_AUDIO_ITEMS =
      new Input(
          CompositionPlayerTest::buildComposition,
          /* expectedDurationMs= */ 1_348,
          "TWO_AUDIO_ITEMS");
  private static final Input TWO_AUDIO_ITEMS_WITH_SET_SPEED =
      new Input(
          () -> {
            EditedMediaItem item1 =
                new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
                    .setDurationUs(1_000_000L)
                    .setSpeed(HALF_SPEED_PROVIDER)
                    .build();
            EditedMediaItem item2 =
                new EditedMediaItem.Builder(
                        MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW_STEREO_48000KHZ))
                    .setDurationUs(348_000L)
                    .setSpeed(DOUBLE_SPEED_PROVIDER)
                    .build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(item1, item2))).build();
          },
          /* expectedDurationMs= */ 2_174,
          "TWO_AUDIO_ITEMS_WITH_SET_SPEED");
  private static final Input AUDIO_ITEM_WITH_SET_DOUBLE_SPEED =
      new Input(
          () -> {
            EditedMediaItem item =
                new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
                    .setDurationUs(1_000_000L)
                    .setSpeed(DOUBLE_SPEED_PROVIDER)
                    .build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(item))).build();
          },
          /* expectedDurationMs= */ 500,
          "AUDIO_ITEM_WITH_SET_DOUBLE_SPEED");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_START =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(200_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000L).build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 800,
          "AUDIO_ITEM_WITH_CLIPPED_START");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_START_GREATER_THAN_HALF_DURATION =
      new Input(
          () -> {
            // This test covers cases where the clipped duration exceeds half the original duration.
            // It is needed to make sure no problems arise from clipping in this case. This would
            // catch removing ClippingConfiguration wrapping SilenceMediaSource, because the problem
            // only occurs when the clippedDuration exceeds half the original duration.
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(600_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000L).build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 400,
          "AUDIO_ITEM_WITH_CLIPPED_START_GREATER_THAN_HALF_DURATION");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_END =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionUs(600_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000L).build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 600,
          "AUDIO_ITEM_WITH_CLIPPED_END");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_START_AND_END =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(100_000)
                            .setEndPositionUs(550_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000L).build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 450,
          "AUDIO_ITEM_WITH_CLIPPED_START_AND_END");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_START_AND_DOUBLE_SPEED_EFFECT =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(200_000)
                            .build())
                    .build();
            // Video must be removed because Composition presentation time assumes there is audio
            // and video.
            // TODO: b/469706967 - Remove setRemoveVideo() call when EditedMediaItems consider
            // sequence types.
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem)
                    .setRemoveVideo(true)
                    .setDurationUs(1_000_000L)
                    .setEffects(toEffects(new SpeedChangingAudioProcessor(DOUBLE_SPEED_PROVIDER)))
                    .build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 400,
          "AUDIO_ITEM_WITH_CLIPPED_START_AND_DOUBLE_SPEED_EFFECT");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_START_AND_SET_DOUBLE_SPEED =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(200_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem)
                    .setDurationUs(1_000_000L)
                    .setSpeed(DOUBLE_SPEED_PROVIDER)
                    .build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 400,
          "AUDIO_ITEM_WITH_CLIPPED_START_AND_SET_DOUBLE_SPEED");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_END_AND_DOUBLE_SPEED_EFFECT =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionUs(600_000)
                            .build())
                    .build();
            // Video must be removed because Composition presentation time assumes there is audio
            // and video.
            // TODO: b/469706967 - Remove setRemoveVideo() call when EditedMediaItems consider
            // sequence types.
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem)
                    .setRemoveVideo(true)
                    .setDurationUs(1_000_000L)
                    .setEffects(toEffects(new SpeedChangingAudioProcessor(DOUBLE_SPEED_PROVIDER)))
                    .build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 300,
          "AUDIO_ITEM_WITH_CLIPPED_END_AND_DOUBLE_SPEED_EFFECT");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_END_AND_SET_DOUBLE_SPEED =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionUs(600_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem)
                    .setDurationUs(1_000_000L)
                    .setSpeed(DOUBLE_SPEED_PROVIDER)
                    .build();
            return new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem)))
                .build();
          },
          /* expectedDurationMs= */ 300,
          "AUDIO_ITEM_WITH_CLIPPED_END_AND_SET_DOUBLE_SPEED");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_START_AND_END_WITH_HALF_SPEED_EFFECT =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(100_000)
                            .setEndPositionUs(550_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem)
                    .setDurationUs(1_000_000L)
                    .setEffects(toEffects(new SpeedChangingAudioProcessor(HALF_SPEED_PROVIDER)))
                    .build();
            EditedMediaItemSequence sequence = withAudioFrom(ImmutableList.of(editedMediaItem));
            return new Composition.Builder(sequence).build();
          },
          /* expectedDurationMs= */ 900,
          "AUDIO_ITEM_WITH_CLIPPED_START_AND_END_WITH_HALF_SPEED_EFFECT");
  private static final Input AUDIO_ITEM_WITH_CLIPPED_START_AND_END_WITH_SET_HALF_SPEED =
      new Input(
          () -> {
            MediaItem mediaItem =
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(100_000)
                            .setEndPositionUs(550_000)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem =
                new EditedMediaItem.Builder(mediaItem)
                    .setDurationUs(1_000_000L)
                    .setSpeed(HALF_SPEED_PROVIDER)
                    .build();
            EditedMediaItemSequence sequence = withAudioFrom(ImmutableList.of(editedMediaItem));
            return new Composition.Builder(sequence).build();
          },
          /* expectedDurationMs= */ 900,
          "AUDIO_ITEM_WITH_CLIPPED_START_AND_END_WITH_SET_HALF_SPEED");

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @MonotonicNonNull CompositionPlayer player;

  private CapturingFrameProcessor.Factory frameProcessorFactory;

  @Before
  public void setUp() {
    frameProcessorFactory =
        new CapturingFrameProcessor.Factory(
            new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ true));
  }

  @After
  public void tearDown() throws InterruptedException {
    if (player != null) {
      @Nullable Looper playbackLooper = player.getPlaybackLooper();
      player.release();
      if (playbackLooper != null) {
        playbackLooper.getThread().join(TEST_TIMEOUT_MS);
      }
    }
  }

  @Test
  public void builder_buildCalledTwice_throws() {
    CompositionPlayer.Builder builder = new CompositionPlayer.Builder(getApplicationContext());

    player = builder.build();

    assertThrows(IllegalStateException.class, builder::build);
  }

  @Test
  public void builder_setVideoGraphFactoryAfterFrameProcessorFactory_throws() {
    CompositionPlayer.Builder builder =
        new CompositionPlayer.Builder(getApplicationContext())
            .setFrameProcessorFactory(frameProcessorFactory);
    MultipleInputVideoGraph.Factory videoGraphFactory = new MultipleInputVideoGraph.Factory();

    assertThrows(
        IllegalStateException.class, () -> builder.setVideoGraphFactory(videoGraphFactory));
  }

  @Test
  public void builder_setGlThreadExecutorServiceAfterFrameProcessorFactory_throws() {
    CompositionPlayer.Builder builder =
        new CompositionPlayer.Builder(getApplicationContext())
            .setFrameProcessorFactory(frameProcessorFactory);
    ExecutorService glExecutorService = newDirectExecutorService();

    assertThrows(
        IllegalStateException.class, () -> builder.setGlThreadExecutorService(glExecutorService));
  }

  @Test
  public void builder_setFrameProcessorFactoryAfterGlThreadExecutorService_throws() {
    CompositionPlayer.Builder builder =
        new CompositionPlayer.Builder(getApplicationContext())
            .setGlThreadExecutorService(newDirectExecutorService());

    assertThrows(
        IllegalStateException.class, () -> builder.setFrameProcessorFactory(frameProcessorFactory));
  }

  @Test
  public void builder_buildCalledOnNonHandlerThread_throws() throws InterruptedException {
    AtomicReference<@Nullable Exception> exception = new AtomicReference<>();
    ConditionVariable conditionVariable = new ConditionVariable();

    Thread thread =
        new Thread(() -> {
          try {
            new Composition.Builder(getApplicationContext()).build();
          } catch (Exception e) {
            exception.set(e);
          } finally {
            conditionVariable.open();
          }
        });
    thread.start();

    conditionVariable.block();
    thread.join();

    assertThat(exception.get()).isNotNull();
  }

  @Test
  public void instance_accessedByWrongThread_throws() throws InterruptedException {
    player = createTestCompositionPlayer();
    AtomicReference<@Nullable RuntimeException> exception = new AtomicReference<>();
    ConditionVariable conditionVariable = new ConditionVariable();
    HandlerThread handlerThread = new HandlerThread("test");
    handlerThread.start();

    new Handler(handlerThread.getLooper())
        .post(() -> {
          try {
            player.setComposition(buildComposition());
          } catch (RuntimeException e) {
            exception.set(e);
          } finally {
            conditionVariable.open();
          }
        });
    conditionVariable.block();
    player.release();
    handlerThread.quit();
    handlerThread.join();

    assertThat(exception.get()).isInstanceOf(IllegalStateException.class);
    assertThat(exception.get()).hasMessageThat().contains("Player is accessed on the wrong thread");
  }

  @Test
  public void instance_withSpecifiedApplicationLooper_callbacksDispatchedOnSpecifiedThread()
      throws Exception {
    HandlerThread applicationHandlerThread = new HandlerThread("app-thread");
    applicationHandlerThread.start();
    Looper applicationLooper = applicationHandlerThread.getLooper();
    Handler applicationThreadHandler = new Handler(applicationLooper);
    AtomicReference<Thread> callbackThread = new AtomicReference<>();
    ConditionVariable eventsArrived = new ConditionVariable();
    // Do not use the shared player to avoid it being released in tearDown on the wrong thread.
    CompositionPlayer player =
        createTestCompositionPlayerBuilder().setLooper(applicationLooper).build();
    // Listeners can be added by any thread.
    player.addListener(
        new Player.Listener() {
          @Override
          public void onEvents(Player player, Player.Events events) {
            callbackThread.set(Thread.currentThread());
            eventsArrived.open();
          }
        });

    applicationThreadHandler.post(() -> {
      player.setComposition(buildComposition());
      player.prepare();
    });
    if (!eventsArrived.block(TEST_TIMEOUT_MS)) {
      throw new TimeoutException();
    }
    // Use a separate condition variable to releasing the player to avoid race conditions
    // with the condition variable used for the callback.
    ConditionVariable released = new ConditionVariable();
    applicationThreadHandler.post(() -> {
      player.release();
      released.open();
    });
    if (!released.block(TEST_TIMEOUT_MS)) {
      throw new TimeoutException();
    }
    applicationHandlerThread.quit();
    applicationHandlerThread.join();

    assertThat(eventsArrived.isOpen()).isTrue();
    assertThat(callbackThread.get()).isEqualTo(applicationLooper.getThread());
  }

  @Test
  public void release_onNewlyCreatedInstance_releasesPlaybackThread() throws Exception {
    player = createTestCompositionPlayer();
    Thread playbackThread = player.getPlaybackLooper().getThread();

    player.release();
    playbackThread.join(TEST_TIMEOUT_MS);

    assertThat(playbackThread.isAlive()).isFalse();
  }

  @Test
  public void release_onNewlyCreatedInstanceWithFrameProcessor_doesNotCreateFrameProcessor()
      throws Exception {
    FakeFrameProcessor.Factory fakeFrameProcessorFactory =
        new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ true);
    player = createTestHardwareBufferCompositionPlayerBuilder(fakeFrameProcessorFactory).build();
    Thread playbackThread = player.getPlaybackLooper().getThread();

    player.release();
    playbackThread.join(TEST_TIMEOUT_MS);

    assertThat(playbackThread.isAlive()).isFalse();
    assertThat(fakeFrameProcessorFactory.createdProcessor).isNull();
  }

  @Test
  public void setComposition_calledTwice_createsFrameProcessorOnce() {
    AtomicInteger createCount = new AtomicInteger();
    FakeFrameProcessor.Factory delegateFactory =
        new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ true);
    FrameProcessor.Factory countingFactory =
        (output, listenerExecutor, listener) -> {
          createCount.incrementAndGet();
          return delegateFactory.create(output, listenerExecutor, listener);
        };
    player = createTestHardwareBufferCompositionPlayerBuilder(countingFactory).build();
    Composition composition = buildComposition();

    player.setComposition(composition);
    FakeFrameProcessor createdProcessor = checkNotNull(delegateFactory.createdProcessor);
    player.setComposition(composition);

    assertThat(createCount.get()).isEqualTo(1);
    assertThat(delegateFactory.createdProcessor).isSameInstanceAs(createdProcessor);
    assertThat(createdProcessor.closed.get()).isFalse();
  }

  @Test
  public void release_afterSetComposition_closesFrameProcessor() throws Exception {
    FakeFrameProcessor.Factory fakeFrameProcessorFactory =
        new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ true);
    player = createTestHardwareBufferCompositionPlayerBuilder(fakeFrameProcessorFactory).build();
    player.setComposition(buildComposition());
    Thread playbackThread = player.getPlaybackLooper().getThread();

    player.release();
    playbackThread.join(TEST_TIMEOUT_MS);

    assertThat(checkNotNull(fakeFrameProcessorFactory.createdProcessor).closed.get()).isTrue();
  }

  @Test
  public void release_audioFailsDuringRelease_onlyLogsError() throws Exception {
    Log.Logger logger = mock(Log.Logger.class);
    Log.setLogger(logger);
    AudioSink audioSink =
        new ForwardingAudioSink(new DefaultAudioSink.Builder(getApplicationContext()).build()) {
          @Override
          public void release() {
            throw new RuntimeException("AudioSink release error");
          }
        };
    player = createTestCompositionPlayerBuilder().setAudioSink(audioSink).build();
    Player.Listener listener = mock(Player.Listener.class);
    player.addListener(listener);

    player.setComposition(buildComposition());
    player.prepare();
    advance(player).untilState(STATE_READY);

    player.release();

    verify(listener, never()).onPlayerError(any());
    verify(logger)
        .e(
            eq("CompPlayerInternal"),
            eq("error while releasing the player"),
            argThat(throwable ->
                throwable instanceof RuntimeException
                    && throwable.getMessage().contains("AudioSink release error")));
  }

  @Test
  public void getAvailableCommands_returnsSpecificCommands() {
    player = createTestCompositionPlayer();

    assertThat(getCommandsAsList(player.getAvailableCommands()))
        .containsExactly(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_GET_VOLUME,
            Player.COMMAND_SET_VOLUME,
            Player.COMMAND_RELEASE,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES);
  }

  @Test
  public void prepare_withoutCompositionSet_throws() {
    player = createTestCompositionPlayer();

    assertThrows(NullPointerException.class, player::prepare);
  }

  @Test
  public void prepare_playbackStateIsBuffering() {
    player = createTestCompositionPlayer();
    player.setComposition(buildComposition());

    player.prepare();

    assertThat(player.getPlaybackState()).isEqualTo(STATE_BUFFERING);
  }

  @Test
  public void seekTo_playbackStateIsBuffering() throws Exception {
    player = createTestCompositionPlayer();
    player.setComposition(buildComposition());
    player.prepare();
    advance(player).untilState(STATE_READY);

    player.seekTo(100);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_BUFFERING);
  }

  @Test
  public void stop_playbackStateIsIdle() throws Exception {
    player = createTestCompositionPlayer();
    player.setComposition(buildComposition());
    player.prepare();
    advance(player).untilState(STATE_READY);

    player.stop();

    assertThat(player.getPlaybackState()).isEqualTo(STATE_IDLE);
  }

  @Test
  public void setComposition_playbackStateIsUpdated() throws Exception {
    player = createTestCompositionPlayer();
    player.setComposition(buildComposition());
    assertThat(player.getPlaybackState()).isEqualTo(STATE_IDLE);
    player.prepare();
    advance(player).untilState(STATE_READY);
    player.setComposition(
        new Composition.Builder(
                withAudioFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(
                                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
                            .setDurationUs(1_000_000L)
                            .build())))
            .build());
    assertThat(player.getPlaybackState()).isEqualTo(STATE_BUFFERING);
    player.stop();
    assertThat(player.getPlaybackState()).isEqualTo(STATE_IDLE);
  }

  @Test
  public void playWhenReady_calledBeforePrepare_startsPlayingAfterPrepareCalled() throws Exception {
    player = createTestCompositionPlayer();

    player.setPlayWhenReady(true);
    player.setComposition(buildComposition());
    player.prepare();

    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);
  }

  @Test
  public void playWhenReady_triggersPlayWhenReadyCallbackWithReason() throws Exception {
    player = createTestCompositionPlayer();
    AtomicInteger playWhenReadyReason = new AtomicInteger(-1);
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlayWhenReadyChanged(
              boolean playWhenReady, @Player.PlayWhenReadyChangeReason int reason) {
            playWhenReadyReason.set(reason);
          }
        });

    player.setPlayWhenReady(true);
    runMainLooperUntil(() -> playWhenReadyReason.get() != -1);

    assertThat(playWhenReadyReason.get())
        .isEqualTo(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
  }

  @Test
  public void setVideoTextureView_throws() {
    Context context = getApplicationContext();
    player = createTestCompositionPlayer();

    assertThrows(
        UnsupportedOperationException.class,
        () -> player.setVideoTextureView(new TextureView(context)));
  }

  @Test
  public void setVideoSurface_withNonNullSurface_throws() {
    player = createTestCompositionPlayer();
    SurfaceTexture surfaceTexture = new SurfaceTexture(/* texName= */ 0);
    Surface surface = new Surface(surfaceTexture);

    assertThrows(UnsupportedOperationException.class, () -> player.setVideoSurface(surface));

    surface.release();
    surfaceTexture.release();
  }

  @Test
  public void setVideoSurface_withSizeAndFrameProcessor_throws() {
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    SurfaceTexture surfaceTexture = new SurfaceTexture(/* texName= */ 0);
    Surface surface = new Surface(surfaceTexture);
    Size videoOutputSize = new Size(/* width= */ 100, /* height= */ 100);

    assertThrows(
        UnsupportedOperationException.class,
        () -> player.setVideoSurface(surface, videoOutputSize));

    surface.release();
    surfaceTexture.release();
  }

  @Test
  public void clearVideoSurfaceView_frameProcessor_completesPlayback() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    SurfaceView surfaceView = new SurfaceView(getApplicationContext());
    player.setVideoSurfaceView(surfaceView);
    player.setComposition(composition);
    player.prepare();
    advance(player).untilState(STATE_READY);

    player.clearVideoSurfaceView(surfaceView);
    play(player).untilState(STATE_ENDED);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_ENDED);
    assertThat(player.getPlayerError()).isNull();
  }

  @Test
  public void clearVideoSurface_specifiedSurfaceNotPreviouslySet_throws() {
    player = createTestCompositionPlayer();
    SurfaceTexture surfaceTexture = new SurfaceTexture(/* texName= */ 0);
    Surface surface = new Surface(surfaceTexture);

    assertThrows(IllegalArgumentException.class, () -> player.clearVideoSurface(surface));

    player.release();
    surface.release();
    surfaceTexture.release();
  }

  @Test
  @Config(minSdk = 35)
  public void setComposition_surfaceControlFlag_selectsExpectedFrameWriter(
      @TestParameter boolean useSurfaceControl) {
    if (useSurfaceControl) {
      Flags.enableFlag(Flags.FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER);
    } else {
      Flags.disableFlag(Flags.FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER);
    }
    AtomicReference<FrameWriter> frameWriterRef = new AtomicReference<>();
    FrameProcessor.Factory capturingFactory =
        (output, listenerExecutor, listener) -> {
          frameWriterRef.set(output);
          return frameProcessorFactory.create(output, listenerExecutor, listener);
        };
    player = createTestHardwareBufferCompositionPlayerBuilder(capturingFactory).build();

    player.setComposition(buildComposition());

    assertThat(frameWriterRef.get())
        .isInstanceOf(
            useSurfaceControl ? SurfaceViewFrameWriter.class : SurfaceHolderFrameWriter.class);
  }

  @Test
  @Config(sdk = 34)
  public void setComposition_surfaceControlFlagBelowApi35_usesSurfaceHolderFrameWriter() {
    Flags.enableFlag(Flags.FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER);
    AtomicReference<FrameWriter> frameWriterRef = new AtomicReference<>();
    FrameProcessor.Factory capturingFactory =
        (output, listenerExecutor, listener) -> {
          frameWriterRef.set(output);
          return frameProcessorFactory.create(output, listenerExecutor, listener);
        };
    player = createTestHardwareBufferCompositionPlayerBuilder(capturingFactory).build();

    player.setComposition(buildComposition());

    assertThat(frameWriterRef.get()).isInstanceOf(SurfaceHolderFrameWriter.class);
  }

  @Test
  @Config(minSdk = 35)
  public void setVideoSurfaceHolder_surfaceControlFlag_throwsUnsupportedOperationException() {
    Flags.enableFlag(Flags.FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER);
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    SurfaceView surfaceView = new SurfaceView(getApplicationContext());
    SurfaceHolder surfaceHolder = surfaceView.getHolder();

    assertThrows(
        UnsupportedOperationException.class, () -> player.setVideoSurfaceHolder(surfaceHolder));
  }

  @Test
  @Config(minSdk = 35)
  public void setVideoSurface_surfaceControlFlag_throwsUnsupportedOperationException() {
    Flags.enableFlag(Flags.FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER);
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    SurfaceTexture surfaceTexture = new SurfaceTexture(/* texName= */ 0);
    Surface surface = new Surface(surfaceTexture);
    Size videoOutputSize = new Size(/* width= */ 320, /* height= */ 240);

    try {
      assertThrows(
          UnsupportedOperationException.class,
          () -> player.setVideoSurface(surface, videoOutputSize));
    } finally {
      surface.release();
      surfaceTexture.release();
    }
  }

  @Test
  public void getTotalBufferedDuration_playerStillIdle_returnsZero() {
    player = createTestCompositionPlayer();

    assertThat(player.getTotalBufferedDuration()).isEqualTo(0);
  }

  @Test
  public void getTotalBufferedDuration_setCompositionButNotPrepare_returnsZero() {
    player = createTestCompositionPlayer();

    player.setComposition(buildComposition());

    assertThat(player.getTotalBufferedDuration()).isEqualTo(0);
  }

  @Test
  public void getTotalBufferedDuration_playerReady_returnsNonZero() throws Exception {
    player = createTestCompositionPlayer();

    player.setComposition(buildComposition());
    player.prepare();
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_READY);

    assertThat(player.getTotalBufferedDuration()).isGreaterThan(0);
  }

  @Test
  public void getDuration_withoutComposition_returnsTimeUnset() {
    player = createTestCompositionPlayer();

    assertThat(player.getDuration()).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void getDuration_returnsExpectedDuration(
      @TestParameter(valuesProvider = DurationTestCasesProvider.class) Input input)
      throws Exception {
    player = createTestCompositionPlayer();
    player.setComposition(input.composition.get());
    player.prepare();
    advance(player).untilState(STATE_READY);

    assertThat(player.getDuration()).isEqualTo(input.expectedDurationMs);
  }

  @Test
  public void addListener_callsSupportedCallbacks() throws Exception {
    player = createTestCompositionPlayer();
    Composition composition = buildComposition();
    Player.Listener listener = mock(Player.Listener.class);
    InOrder inOrder = Mockito.inOrder(listener);

    player.setComposition(composition);
    player.addListener(listener);
    player.prepare();
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_READY);

    inOrder
        .verify(listener)
        .onTimelineChanged(any(), eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
    inOrder.verify(listener).onPlaybackStateChanged(STATE_BUFFERING);
    inOrder.verify(listener).onPlaybackStateChanged(STATE_READY);

    player.setPlayWhenReady(true);

    inOrder
        .verify(listener)
        .onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    inOrder.verify(listener).onIsPlayingChanged(true);

    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);
    inOrder.verify(listener).onPlaybackStateChanged(STATE_ENDED);

    player.stop();
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_IDLE);
    inOrder.verify(listener).onPlaybackStateChanged(STATE_IDLE);
    player.release();

    ArgumentCaptor<Integer> playbackStateCaptor = ArgumentCaptor.forClass(Integer.class);
    verify(listener, atLeastOnce()).onPlaybackStateChanged(playbackStateCaptor.capture());
    assertThat(playbackStateCaptor.getAllValues())
        .containsExactly(STATE_BUFFERING, STATE_READY, STATE_ENDED, STATE_IDLE)
        .inOrder();
  }

  @Test
  public void addListener_callsOnEventsWithSupportedEvents() throws Exception {
    player = createTestCompositionPlayer();
    Composition composition = buildComposition();
    Player.Listener mockListener = mock(Player.Listener.class);
    ArgumentCaptor<Player.Events> eventsCaptor = ArgumentCaptor.forClass(Player.Events.class);
    ImmutableSet<Integer> supportedEvents =
        ImmutableSet.of(
            Player.EVENT_TIMELINE_CHANGED,
            Player.EVENT_MEDIA_ITEM_TRANSITION,
            Player.EVENT_PLAYBACK_STATE_CHANGED,
            Player.EVENT_PLAY_WHEN_READY_CHANGED,
            Player.EVENT_IS_PLAYING_CHANGED);

    player.setComposition(composition);
    player.addListener(mockListener);
    player.prepare();
    player.play();
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);
    player.release();

    verify(mockListener, atLeastOnce()).onEvents(any(), eventsCaptor.capture());
    List<Player.Events> eventsList = eventsCaptor.getAllValues();
    for (Player.Events events : eventsList) {
      assertThat(events.size()).isNotEqualTo(0);
      for (int j = 0; j < events.size(); j++) {
        assertThat(supportedEvents).contains(events.get(j));
      }
    }
  }

  @Test
  public void play_withCorrectTimelineUpdated() throws Exception {
    player = createTestCompositionPlayer();
    Composition composition = buildComposition();
    Player.Listener mockListener = mock(Player.Listener.class);
    ArgumentCaptor<Timeline> timelineCaptor = ArgumentCaptor.forClass(Timeline.class);
    ArgumentCaptor<Integer> timelineChangeReasonCaptor = ArgumentCaptor.forClass(Integer.class);
    player.setComposition(composition);
    player.addListener(mockListener);
    player.prepare();
    player.play();
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);
    player.release();

    verify(mockListener)
        .onTimelineChanged(timelineCaptor.capture(), timelineChangeReasonCaptor.capture());
    assertThat(timelineCaptor.getAllValues()).hasSize(1);
    assertThat(timelineChangeReasonCaptor.getAllValues()).hasSize(1);
    Timeline timeline = timelineCaptor.getValue();
    assertThat(timeline.getWindowCount()).isEqualTo(1);
    assertThat(timeline.getPeriodCount()).isEqualTo(1);
    // Refer to the durations in buildComposition().
    assertThat(timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window()).durationUs)
        .isEqualTo(1_348_000L);
    assertThat(timelineChangeReasonCaptor.getValue())
        .isEqualTo(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
  }

  @Test
  public void play_audioSinkPlayNotCalledUntilReady() throws Exception {
    AudioSink mockAudioSink = mock(AudioSink.class);
    player = createTestCompositionPlayerBuilder().setAudioSink(mockAudioSink).build();
    player.setComposition(buildComposition());
    player.prepare();
    player.play();

    play(player).untilPendingCommandsAreFullyHandled();

    // AudioSink.play() should not be called before the player is ready.
    verify(mockAudioSink, never()).play();

    advance(player).untilState(STATE_READY);
    ShadowLooper.idleMainLooper();
    advance(player).untilPendingCommandsAreFullyHandled();

    verify(mockAudioSink).play();
  }

  @Test
  public void playSequence_withRepeatModeOff_doesNotReportRepeatMediaItemTransition()
      throws Exception {
    player = createTestCompositionPlayer();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    player.setComposition(buildComposition());
    player.prepare();
    player.play();

    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);

    verify(mockListener, never())
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT));
    verify(mockListener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
  }

  @Test
  public void playSequence_withRepeatModeAll_reportsRepeatReasonForMediaItemTransition()
      throws Exception {
    player = createTestCompositionPlayer();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    player.setRepeatMode(Player.REPEAT_MODE_ALL);
    player.setComposition(buildComposition());
    player.prepare();
    player.play();

    TestPlayerRunHelper.runUntilPositionDiscontinuity(
        player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    TestPlayerRunHelper.runUntilPositionDiscontinuity(
        player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    TestPlayerRunHelper.runUntilPositionDiscontinuity(
        player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);

    verify(mockListener, times(3))
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT));
    verify(mockListener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
  }

  @Test
  public void playComposition_withRepeatModeOff_doesNotReportRepeatMediaItemTransition()
      throws Exception {
    player = createTestCompositionPlayer();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    EditedMediaItem editedMediaItem1 =
        new EditedMediaItem.Builder(
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(0)
                            .setEndPositionUs(696_000)
                            .build())
                    .build())
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItem editedMediaItem2 =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW_STEREO_48000KHZ))
            .setDurationUs(348_000L)
            .build();
    Composition composition =
        new Composition.Builder(
                withAudioFrom(ImmutableList.of(editedMediaItem1)),
                withAudioFrom(ImmutableList.of(editedMediaItem2, editedMediaItem2)))
            .build();

    player.setComposition(composition);
    player.prepare();
    player.play();

    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);

    verify(mockListener, never())
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT));
    verify(mockListener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
  }

  @Test
  public void scrub_pastEndOfSecondarySequence_doesNotHang() throws Exception {
    MediaItem item = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(item).setDurationUs(1_000_000L).build();

    Composition composition =
        new Composition.Builder(
                withAudioFrom(ImmutableList.of(editedMediaItem, editedMediaItem)),
                withAudioFrom(ImmutableList.of(editedMediaItem)))
            .build();
    player = createTestCompositionPlayer();
    player.setComposition(composition);
    player.prepare();
    player.play();

    advance(player).untilState(STATE_READY);

    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 1500);
    player.setScrubbingModeEnabled(false);

    advance(player).untilState(STATE_ENDED);
  }

  @Test
  public void playComposition_withRepeatModeAll_reportsRepeatReasonForMediaItemTransition()
      throws Exception {
    player = createTestCompositionPlayer();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    player.setRepeatMode(Player.REPEAT_MODE_ALL);
    EditedMediaItem editedMediaItem1 =
        new EditedMediaItem.Builder(
                new MediaItem.Builder()
                    .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(0)
                            .setEndPositionUs(696_000)
                            .build())
                    .build())
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItem editedMediaItem2 =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW_STEREO_48000KHZ))
            .setDurationUs(348_000L)
            .build();
    Composition composition =
        new Composition.Builder(
                withAudioFrom(ImmutableList.of(editedMediaItem1)),
                withAudioFrom(ImmutableList.of(editedMediaItem2, editedMediaItem2)))
            .build();
    player.setComposition(composition);
    player.prepare();
    player.play();

    TestPlayerRunHelper.runUntilPositionDiscontinuity(
        player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    TestPlayerRunHelper.runUntilPositionDiscontinuity(
        player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    TestPlayerRunHelper.runUntilPositionDiscontinuity(
        player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    player.setRepeatMode(Player.REPEAT_MODE_OFF);
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_ENDED);

    verify(mockListener, times(3))
        .onMediaItemTransition(any(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT));
    verify(mockListener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK));
  }

  @Test
  public void seekPastDuration_ends() throws Exception {
    player = createTestCompositionPlayer();
    Player.Listener mockListener = mock(Player.Listener.class);
    player.addListener(mockListener);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItemSequence sequence = withAudioFrom(ImmutableList.of(editedMediaItem));
    Composition composition = new Composition.Builder(sequence).build();
    player.setComposition(composition);
    player.prepare();
    player.play();

    advance(player).untilState(STATE_READY);
    player.seekTo(/* positionMs= */ 1100);
    assertThat(player.getPlaybackState()).isEqualTo(STATE_BUFFERING);
    advance(player).untilState(STATE_ENDED);
  }

  @Test
  public void seekPastDuration_withClippedStart_ends() throws Exception {
    player = createTestCompositionPlayer();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .buildUpon()
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(200_000L)
                            .build())
                    .build())
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItemSequence sequence = withAudioFrom(ImmutableList.of(editedMediaItem));
    Composition composition = new Composition.Builder(sequence).build();
    player.setComposition(composition);
    player.seekTo(/* positionMs= */ 900);
    player.prepare();
    player.play();

    advance(player).untilState(STATE_ENDED);
  }

  @Test
  public void seekPastDuration_withClippedEnd_ends() throws Exception {
    player = createTestCompositionPlayer();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
                    .buildUpon()
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionUs(800_000)
                            .build())
                    .build())
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItemSequence sequence = withAudioFrom(ImmutableList.of(editedMediaItem));
    Composition composition = new Composition.Builder(sequence).build();
    player.setComposition(composition);
    player.seekTo(/* positionMs= */ 900);
    player.prepare();
    player.play();

    advance(player).untilState(STATE_ENDED);
  }

  @Test
  public void isScrubbingModeEnabled_defaultsFalse() {
    player = createTestCompositionPlayer();

    assertThat(player.isScrubbingModeEnabled()).isFalse();
  }

  @Test
  public void setScrubbingModeEnabled_updatesIsScrubbingModeEnabled() {
    player = createTestCompositionPlayer();

    player.setScrubbingModeEnabled(true);

    assertThat(player.isScrubbingModeEnabled()).isTrue();
  }

  @Test
  public void prepare_withCustomLoadControl_preparesTheLoadControl() throws Exception {
    CustomLoadControl customLoadControl = new CustomLoadControl();
    CompositionPlayer.Builder playerBuilder = createTestCompositionPlayerBuilder();
    playerBuilder.setLoadControl(customLoadControl);
    player = playerBuilder.build();

    player.setComposition(buildComposition());
    player.prepare();
    TestPlayerRunHelper.runUntilPlaybackState(player, STATE_READY);

    assertThat(customLoadControl.prepared).isTrue();
  }

  @Test
  public void setComposition_withCompositionLevelSpeedChangingAudioProcessor_throws() {
    player = createTestCompositionPlayer();
    Effects effects =
        new Effects(
            ImmutableList.of(new SpeedChangingAudioProcessor(TEST_SPEED_PROVIDER)),
            ImmutableList.of());
    Composition composition = buildComposition().buildUpon().setEffects(effects).build();

    assertThrows(IllegalArgumentException.class, () -> player.setComposition(composition));
  }

  @SuppressWarnings("deprecation") // Testing deprecated TimestampAdjustment
  @Test
  public void setComposition_withCompositionLevelTimestampAdjustment_throws() {
    player = createTestCompositionPlayer();
    Effects effects =
        new Effects(
            ImmutableList.of(),
            ImmutableList.of(
                new TimestampAdjustment(
                    (inputTimeUs, outputTimeConsumer) -> {}, TEST_SPEED_PROVIDER)));
    Composition composition = buildComposition().buildUpon().setEffects(effects).build();

    assertThrows(IllegalArgumentException.class, () -> player.setComposition(composition));
  }

  @Test
  public void scrubbing_seekPastOneSequenceDuration_transitionsToReady() throws Exception {
    player = createTestCompositionPlayer();
    player.setScrubbingModeEnabled(true);
    EditedMediaItemSequence normalSequence =
        withAudioFrom(
            ImmutableList.of(
                new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
                    .setDurationUs(1_000_000L)
                    .build()));
    MediaItem clippedMediaItem =
        MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setEndPositionUs(500_000L).build())
            .build();
    EditedMediaItemSequence clippedSequence =
        withAudioFrom(
            ImmutableList.of(
                new EditedMediaItem.Builder(clippedMediaItem).setDurationUs(1_000_000L).build()));
    player.setComposition(new Composition.Builder(normalSequence, clippedSequence).build());

    player.prepare();
    player.seekTo(800);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
  }

  @Test
  public void setComposition_withNonFirstSpeedChangingAudioProcessor_throws() {
    player = createTestCompositionPlayer();
    Effects effects =
        new Effects(
            ImmutableList.of(
                new TrimmingAudioProcessor(), new SpeedChangingAudioProcessor(TEST_SPEED_PROVIDER)),
            ImmutableList.of());
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setDurationUs(1_000_000L)
            .setEffects(effects)
            .build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(item))).build();

    assertThrows(IllegalArgumentException.class, () -> player.setComposition(composition));
  }

  @SuppressWarnings("deprecation") // Testing deprecated TimestampAdjustment
  @Test
  public void setComposition_withNonFirstTimestampAdjustment_throws() {
    player = createTestCompositionPlayer();
    Effects effects =
        new Effects(
            ImmutableList.of(),
            ImmutableList.of(
                new AlphaScale(1f),
                new TimestampAdjustment(
                    (inputTimeUs, outputTimeConsumer) -> {}, TEST_SPEED_PROVIDER)));
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setDurationUs(1_000_000L)
            .setEffects(effects)
            .build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(item))).build();

    assertThrows(IllegalArgumentException.class, () -> player.setComposition(composition));
  }

  @SuppressWarnings("deprecation") // Testing deprecated SpeedChangeEffect
  @Test
  public void setComposition_withSpeedChangeEffectInFirstPosition_throws() {
    player = createTestCompositionPlayer();
    Effects effects = new Effects(ImmutableList.of(), ImmutableList.of(new SpeedChangeEffect(1f)));
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setDurationUs(1_000_000L)
            .setEffects(effects)
            .build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(item))).build();

    assertThrows(IllegalArgumentException.class, () -> player.setComposition(composition));
  }

  @Test
  public void setComposition_withPlaceholderInMediaItemUri_doesNotThrowWhenLoggingTrace() {
    player = createTestCompositionPlayer();
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.fromUri("asset:///media.%D"))
            .setDurationUs(1_000_000L)
            .build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(item))).build();
    boolean oldEnableDebugTrace = DebugTraceUtil.enableTracing;
    DebugTraceUtil.enableTracing = true;

    try {
      player.setComposition(composition);
    } finally {
      DebugTraceUtil.enableTracing = oldEnableDebugTrace;
    }
  }

  @Test
  public void setSpeed_onSecondarySequence_outputsExpectedNumberOfSamples() throws Exception {
    AtomicInteger bytes = new AtomicInteger();
    AudioProcessor processor = createByteCountingAudioProcessor(bytes);
    player = createTestCompositionPlayer();
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItem speedAdjustedItem =
        item.buildUpon()
            .setSpeed(TestSpeedProvider.createWithStartTimes(new long[] {0L}, new float[] {0.5f}))
            .build();
    EditedMediaItemSequence primarySequence = withAudioFrom(ImmutableList.of(item));
    EditedMediaItemSequence secondarySequence = withAudioFrom(ImmutableList.of(speedAdjustedItem));
    player.setComposition(
        new Composition.Builder(primarySequence, secondarySequence)
            .setEffects(new Effects(ImmutableList.of(processor), ImmutableList.of()))
            .build());
    player.prepare();

    play(player).untilState(STATE_ENDED);

    assertThat(bytes.get() / 2).isEqualTo(88200);
  }

  @Test
  public void frameProcessor_setComposition_rendersFirstFrameBeforeStarted()
      throws PlaybackException, TimeoutException {
    Composition composition1 =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())))
            .build();
    Composition composition2 =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())))
            .build();
    Composition composition3 =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition1);
    player.prepare();
    advance(player).withTimeoutMs(TEST_TIMEOUT_MS).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(frameProcessor.getQueuedContentTimesUs()).containsExactly(ImmutableList.of(0L, 0L));

    player.setComposition(composition2);
    advance(player).withTimeoutMs(TEST_TIMEOUT_MS).untilState(STATE_READY);
    runMainLooperUntilContentTimesUs(frameProcessor, ImmutableList.of(0L, 0L, 0L));

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L, 0L), ImmutableList.of(0L, 0L, 0L))
        .inOrder();

    player.setComposition(composition3);
    advance(player).withTimeoutMs(TEST_TIMEOUT_MS).untilState(STATE_READY);
    runMainLooperUntilContentTimesUs(frameProcessor, ImmutableList.of(0L));

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L), ImmutableList.of(0L, 0L, 0L), ImmutableList.of(0L))
        .inOrder();
  }

  @Test
  public void frameProcessor_setCompositionWithImageVideo_rendersFirstFrameBeforeStarted()
      throws PlaybackException, TimeoutException {
    Composition composition1 =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        EditedMediaItemAssetInfo.IMAGE.getEditedMediaItem(),
                        EditedMediaItemAssetInfo.VIDEO.getEditedMediaItem())))
            .build();
    MaxPositionAudioSink customAudioSink =
        new MaxPositionAudioSink(new DefaultAudioSink.Builder(getApplicationContext()).build());
    customAudioSink.maxPositionUs.set(0);
    player =
        createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory)
            .setAudioSink(customAudioSink)
            .build();
    player.setComposition(composition1);
    player.prepare();

    advance(player).withTimeoutMs(TEST_TIMEOUT_MS).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(frameProcessor.getQueuedContentTimesUs()).containsExactly(ImmutableList.of(0L));
  }

  @Test
  public void frameProcessor_setComposition_withLowFrameRate_rendersFirstFrame()
      throws PlaybackException, TimeoutException {
    MediaItem clippedMediaItem =
        new MediaItem.Builder()
            .setUri(MP4_SIMPLE_ASSET.uri)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(430)
                    .setEndPositionMs(460)
                    .build())
            .build();

    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(clippedMediaItem)
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .setFrameRate(1)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();
    player.play();
    advance(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(getQueuedContentTimesUs(frameProcessor)).containsExactly(3766L);
  }

  @Test
  public void frameProcessor_setCompositionAfterSeek_rendersFrameAtSeekPositionBeforeStarted()
      throws PlaybackException, TimeoutException {
    Composition composition1 =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())))
            .build();
    Composition composition2 =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition1);
    player.prepare();
    player.seekTo(/* positionMs= */ 500);
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(500_000L, 500_500L));

    player.setComposition(composition2, player.getCurrentPosition());
    advance(player).untilState(STATE_READY);
    runMainLooperUntilContentTimesUs(
        frameProcessor, ImmutableList.of(500_000L, 500_000L, 500_500L));

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(500_000L, 500_500L), ImmutableList.of(500_000L, 500_000L, 500_500L))
        .inOrder();
  }

  @Test
  public void frameProcessor_playbackAt5xSpeedAt30Fps_dropsFramesAtRegularIntervals()
      throws PlaybackException, TimeoutException {
    TestSpeedProvider speedProvider =
        TestSpeedProvider.createWithStartTimes(new long[] {0}, new float[] {5.0f});
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .setSpeed(speedProvider)
                            .setFrameRate(30)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();
    player.play();
    advance(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    // Output should be a 2s long, 30fps video, because the frameRate is set on the EditedMediaItem.
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(33_367L),
            ImmutableList.of(66_733L),
            ImmutableList.of(100_100L),
            ImmutableList.of(133_467L),
            ImmutableList.of(166_833L),
            ImmutableList.of(193_527L),
            ImmutableList.of(C.TIME_UNSET))
        .inOrder();
  }

  @Test
  public void frameProcessor_playbackAtHalfThen2xSpeedAt30Fps_dropsFramesAfterSpeedIncrease()
      throws PlaybackException, TimeoutException {
    TestSpeedProvider speedProvider =
        TestSpeedProvider.createWithStartTimes(new long[] {0, 500_000}, new float[] {0.5f, 2.0f});
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .setSpeed(speedProvider)
                            .setFrameRate(30)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();
    player.play();
    advance(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    // The 0.5x part is output at 15fps, so all of its frames are kept. The 2x part would be output
    // at 60fps, so every other frame is dropped to keep it at 30fps.
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(66_732L),
            ImmutableList.of(133_466L),
            ImmutableList.of(200_200L),
            ImmutableList.of(266_932L),
            ImmutableList.of(333_666L),
            ImmutableList.of(400_400L),
            ImmutableList.of(467_132L),
            ImmutableList.of(533_866L),
            ImmutableList.of(600_600L),
            ImmutableList.of(667_332L),
            ImmutableList.of(734_066L),
            ImmutableList.of(800_800L),
            ImmutableList.of(867_532L),
            ImmutableList.of(934_266L),
            ImmutableList.of(1_000_250L),
            ImmutableList.of(1_033_617L),
            ImmutableList.of(1_066_983L),
            ImmutableList.of(1_100_350L),
            ImmutableList.of(1_133_717L),
            ImmutableList.of(1_167_083L),
            ImmutableList.of(1_200_450L),
            ImmutableList.of(1_233_817L),
            ImmutableList.of(C.TIME_UNSET))
        .inOrder();
  }

  @Test
  public void frameProcessor_playbackAt5xSpeedUnsetFrameRate_doesNotDropFrames()
      throws PlaybackException, TimeoutException {
    TestSpeedProvider speedProvider =
        TestSpeedProvider.createWithStartTimes(new long[] {0}, new float[] {5.0f});
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .setSpeed(speedProvider)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();
    player.play();
    advance(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    // Output should be a 2s long, 30fps video, because the frameRate is set on the EditedMediaItem.
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(6_673L),
            ImmutableList.of(13_347L),
            ImmutableList.of(20_020L),
            ImmutableList.of(26_693L),
            ImmutableList.of(33_367L),
            ImmutableList.of(40_040L),
            ImmutableList.of(46_713L),
            ImmutableList.of(53_387L),
            ImmutableList.of(60_060L),
            ImmutableList.of(66_733L),
            ImmutableList.of(73_407L),
            ImmutableList.of(80_080L),
            ImmutableList.of(86_753L),
            ImmutableList.of(93_427L),
            ImmutableList.of(100_100L),
            ImmutableList.of(106_773L),
            ImmutableList.of(113_447L),
            ImmutableList.of(120_120L),
            ImmutableList.of(126_793L),
            ImmutableList.of(133_467L),
            ImmutableList.of(140_140L),
            ImmutableList.of(146_813L),
            ImmutableList.of(153_487L),
            ImmutableList.of(160_160L),
            ImmutableList.of(166_833L),
            ImmutableList.of(173_507L),
            ImmutableList.of(180_180L),
            ImmutableList.of(186_853L),
            ImmutableList.of(193_527L),
            ImmutableList.of(C.TIME_UNSET))
        .inOrder();
  }

  @Test
  public void frameProcessor_startPlaybackAfterZero_dropsFirstFrame() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    // Seek to 1ms (1000 us) before preparing. This should cause the frame at 0L to be dropped.
    player.seekTo(/* positionMs= */ 1);
    player.prepare();

    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // The frame at 0L should be dropped because the start position is 1000L.
    assertThat(frameProcessor.getQueuedContentTimesUs().get(0)).containsExactly(33_366L);
  }

  @Test
  public void frameProcessor_setCompositionWithNewPosition_rendersFrameAtSeekPositionBeforeStarted()
      throws PlaybackException, TimeoutException {
    Composition composition1 =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())))
            .build();
    Composition composition2 =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build(),
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition1);
    player.prepare();
    player.seekTo(/* positionMs= */ 500);
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(500_000L, 500_500L));

    player.setComposition(composition2, /* startPositionMs= */ 1_200);
    advance(player).untilState(STATE_READY);
    runMainLooperUntilContentTimesUs(frameProcessor, ImmutableList.of(1_223_466L));

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(500_000L, 500_500L), ImmutableList.of(1_223_466L))
        .inOrder();
  }

  @Test
  @Config(maxSdk = 27)
  public void frameProcessor_playbackBelowApi28_queuesImagePlanesFramesAndEnds() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor =
        checkNotNull(frameProcessorFactory.getCreatedProcessor());
    int queuedFrameCount = 0;
    for (CapturingFrameProcessor.Event event : frameProcessor.getQueuedEvents()) {
      if (!(event instanceof FramesEvent)) {
        continue;
      }
      for (AsyncFrame asyncFrame : ((FramesEvent) event).frames) {
        queuedFrameCount++;
        assertThat(asyncFrame.frame).isInstanceOf(DefaultImagePlanesFrame.class);
      }
    }
    assertThat(queuedFrameCount).isGreaterThan(0);
    assertThat(frameProcessor.isEnded()).isTrue();
  }

  @Test
  public void frameProcessor_playback_audio_endsSuccessfully() throws Exception {
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    EditedMediaItem audioItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
            .setDurationUs(1_000_000)
            .build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(audioItem))).build();
    player.setComposition(composition);
    player.prepare();

    play(player).untilState(STATE_ENDED);
  }

  @Test
  public void frameProcessor_playback_image_endsWithExpectedNumberOfFrames() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    // The image sequence is 1_000_000 us (1 sec) long at 30 fps, so it should generate exactly 30
    // frames.
    ImmutableList.Builder<ImmutableList<Long>> expectedTimestampsUs = new ImmutableList.Builder<>();
    for (int i = 0; i < 30; i++) {
      expectedTimestampsUs.add(ImmutableList.of(Math.round(i * 1_000_000.0 / 30)));
    }
    expectedTimestampsUs.add(ImmutableList.of(C.TIME_UNSET));
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();

    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactlyElementsIn(expectedTimestampsUs.build())
        .inOrder();
  }

  @Test
  public void frameProcessor_playback_imageAndAudio_endsWithExpectedNumberOfFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withAudioFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
                            .setDurationUs(1_000_000)
                            .build())))
            .build();
    // The image sequence is 1_000_000 us (1 sec) long at 30 fps, so it should generate exactly 30
    // frames.
    ImmutableList.Builder<ImmutableList<Long>> expectedTimestampsUs = new ImmutableList.Builder<>();
    for (int i = 0; i < 30; i++) {
      expectedTimestampsUs.add(ImmutableList.of(Math.round(i * 1_000_000.0 / 30)));
    }
    expectedTimestampsUs.add(ImmutableList.of(C.TIME_UNSET));
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();

    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactlyElementsIn(expectedTimestampsUs.build())
        .inOrder();
  }

  @Test
  public void frameProcessor_playback_videoAndAudio_endsWithExpectedTimestamps() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_090_000L)
                            .build())))
            .build();
    ImmutableList<ImmutableList<Long>> expectedTimestamps =
        new ImmutableList.Builder<ImmutableList<Long>>()
            .addAll(
                MP4_SIMPLE_ASSET.videoTimestampsUs.stream()
                    .map(ImmutableList::of)
                    .collect(toImmutableList()))
            .add(ImmutableList.of(C.TIME_UNSET))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();

    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactlyElementsIn(expectedTimestamps)
        .inOrder();
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void frameProcessor_playback_populatesRequiredMetadataFields() throws Exception {
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .setEffects(
                new Effects(
                    /* audioProcessors= */ ImmutableList.of(),
                    /* videoEffects= */ ImmutableList.of(new AlphaScale(0.5f))))
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(editedMediaItem)))
            .setEffects(
                new Effects(
                    /* audioProcessors= */ ImmutableList.of(),
                    /* videoEffects= */ ImmutableList.of(new AlphaScale(0.8f))))
            .setVideoCompositorSettings(VideoCompositorSettings.DEFAULT)
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();
    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    FramesEvent framesEvent = (FramesEvent) frameProcessor.getQueuedEvents().get(0);
    Frame frame = framesEvent.frames.get(0).frame;
    ImmutableMap<String, Object> metadata = frame.getMetadata();

    assertThat(metadata.get(Composition.KEY_COMPOSITION).toString())
        .isEqualTo(composition.toString());
    assertThat(metadata.get(DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX)).isEqualTo(0);
    assertThat(metadata.get(Composition.KEY_COMPOSITION_ITEM_INDEX)).isEqualTo(0);
    assertThat(metadata.get(DefaultGlFrameProcessor.KEY_ITEM_EFFECTS))
        .isEqualTo(editedMediaItem.effects.videoEffects);
    assertThat(metadata.get(DefaultGlFrameProcessor.KEY_COMPOSITOR_SETTINGS))
        .isEqualTo(composition.videoCompositorSettings);
    assertThat(metadata.get(DefaultGlFrameProcessor.KEY_COMPOSITION_EFFECTS))
        .isEqualTo(composition.effects.videoEffects);
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void
      play_withFrameProcessorAndHdrModeToneMapUsingOpenGl_populatesSdrColorConversionInCompositionEffects()
          throws Exception {
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(editedMediaItem)))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();
    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    FramesEvent framesEvent = (FramesEvent) frameProcessor.getQueuedEvents().get(0);
    Frame frame = framesEvent.frames.get(0).frame;
    ImmutableMap<String, Object> metadata = frame.getMetadata();
    assertThat(metadata.get(DefaultGlFrameProcessor.KEY_COMPOSITION_EFFECTS))
        .isEqualTo(ImmutableList.of(ColorConversion.create(BT709_SRGB)));
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void
      setComposition_withFrameProcessorAndHdrModeToneMapUsingMediaCodec_throwsIllegalStateException() {
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(editedMediaItem)))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC)
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    assertThrows(IllegalStateException.class, () -> player.setComposition(composition));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_videoVideoAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(EditedMediaItemAssetInfo.VIDEO, EditedMediaItemAssetInfo.VIDEO);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(assetInfos, /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_videoImageAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(EditedMediaItemAssetInfo.VIDEO, EditedMediaItemAssetInfo.IMAGE);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(assetInfos, /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_imageVideoAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(EditedMediaItemAssetInfo.IMAGE, EditedMediaItemAssetInfo.VIDEO);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(assetInfos, /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_imageImageAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(EditedMediaItemAssetInfo.IMAGE, EditedMediaItemAssetInfo.IMAGE);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(assetInfos, /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_videoVideoVideoAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.VIDEO);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_videoVideoImageAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.IMAGE);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_videoImageVideoAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.VIDEO);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_videoImageImageAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.IMAGE);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_imageVideoVideoAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.VIDEO);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_imageVideoImageAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.IMAGE);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_imageImageVideoAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.VIDEO);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void
      frameProcessorWithAutomaticFrameOutput_imageImageImageAndPlayToEndOfFirstItem_outputsAllFramesFromFirstAndSecondItems()
          throws Exception {
    ImmutableList<EditedMediaItemAssetInfo> assetInfos =
        ImmutableList.of(
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.IMAGE,
            EditedMediaItemAssetInfo.IMAGE);
    long playToPositionUs =
        assetInfos.get(0).getEditedMediaItem().getPresentationDurationUs() - 200_000;
    runFrameProcessorWithAutomaticFrameOutputTest(
        assetInfos,
        playToPositionUs,
        /* expectedTimestampsAtPlayToPositionUs= */ getTimestamps(
            assetInfos.subList(0, 2), /* withEos= */ false),
        /* expectedTimestampsAtEnd= */ getTimestamps(assetInfos, /* withEos= */ true));
  }

  @Test
  public void frameProcessor_videoVideoImage_seekBackToFirstVideo_playsToEnd() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        EditedMediaItemAssetInfo.VIDEO.getEditedMediaItem(),
                        EditedMediaItemAssetInfo.VIDEO.getEditedMediaItem(),
                        EditedMediaItemAssetInfo.IMAGE.getEditedMediaItem())))
            .build();
    Flags.enableFlag(Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION);
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();

    player.setComposition(composition);
    player.prepare();
    play(player).untilState(STATE_ENDED);

    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 544);
    player.setScrubbingModeEnabled(false);

    advance(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Construct expected timestamps
    ImmutableList.Builder<ImmutableList<Long>> expectedTimestampsBuilder = ImmutableList.builder();
    // First play: Video 1 (full), Video 2 (full), Image 1 (full)
    ImmutableList<EditedMediaItemAssetInfo> firstPlayAssets =
        ImmutableList.of(
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.VIDEO,
            EditedMediaItemAssetInfo.IMAGE);
    expectedTimestampsBuilder.addAll(
        SequenceAssetInfo.getExpectedVideoTimestampsUs(firstPlayAssets, /* offsetUs= */ 0).stream()
            .map(ImmutableList::of)
            .collect(toImmutableList()));
    expectedTimestampsBuilder.add(ImmutableList.of(C.TIME_UNSET)); // EOS from first play

    // Second play: Video 1 (partial, >= 544.5ms), Video 2 (full), Image 1 (full)
    // Video 1 partial:
    for (long t : EditedMediaItemAssetInfo.VIDEO.videoTimestampsUs) {
      if (t >= 544_500L) {
        expectedTimestampsBuilder.add(ImmutableList.of(t));
      }
    }
    // Video 2 and Image 1:
    ImmutableList<EditedMediaItemAssetInfo> postSeekRemainingAssets =
        ImmutableList.of(EditedMediaItemAssetInfo.VIDEO, EditedMediaItemAssetInfo.IMAGE);
    long video1DurationUs =
        EditedMediaItemAssetInfo.VIDEO.getEditedMediaItem().getPresentationDurationUs();
    expectedTimestampsBuilder.addAll(
        SequenceAssetInfo.getExpectedVideoTimestampsUs(
                postSeekRemainingAssets, /* offsetUs= */ video1DurationUs)
            .stream()
            .map(ImmutableList::of)
            .collect(toImmutableList()));
    expectedTimestampsBuilder.add(ImmutableList.of(C.TIME_UNSET)); // EOS from second play

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactlyElementsIn(expectedTimestampsBuilder.build())
        .inOrder();
  }

  @Test
  public void frameProcessor_imagePlayback_seekToMiddle_completesWithExpectedNumberOfFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    player.setPlayWhenReady(false);
    advance(player).untilState(STATE_READY);

    player.seekTo(/* positionMs= */ 500);
    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    // 1 initial frame + 15 frames from 500ms + 1 EOS.
    assertThat(frameProcessor.getQueuedEvents()).hasSize(1 + 15 + 1);
  }

  @Test
  public void frameProcessor_oneImageSequence_seekForwardsAndBackwards_outputsCorrectFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L), ImmutableList.of(500_000L));

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 200);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L), ImmutableList.of(500_000L), ImmutableList.of(200_000L));

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(500_000L),
            ImmutableList.of(200_000L),
            ImmutableList.of(750_000L));
  }

  @Test
  public void frameProcessor_twoImageSequences_seekForwardsAndBackwards_outputsCorrectFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L, 0L), ImmutableList.of(500_000L, 500_000L));

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 200);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(500_000L, 500_000L),
            ImmutableList.of(200_000L, 200_000L));

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(500_000L, 500_000L),
            ImmutableList.of(200_000L, 200_000L),
            ImmutableList.of(750_000L, 750_000L));
  }

  @Test
  public void frameProcessor_oneImageSequence_rapidSeeking_debouncesSeeks() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 500);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L), ImmutableList.of(100_000L), ImmutableList.of(500_000L));

    // Seek backwards
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(100_000L),
            ImmutableList.of(500_000L),
            ImmutableList.of(400_000L),
            ImmutableList.of(100_000L));
  }

  @Test
  public void frameProcessor_twoImageSequences_rapidSeeking_debouncesSeeks() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 500);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(100_000L, 100_000L),
            ImmutableList.of(500_000L, 500_000L));

    // Seek backwards
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(100_000L, 100_000L),
            ImmutableList.of(500_000L, 500_000L),
            ImmutableList.of(400_000L, 400_000L),
            ImmutableList.of(100_000L, 100_000L));
  }

  @Test
  public void frameProcessor_oneImageSequence_scrubbing_debouncesSeeks() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L), ImmutableList.of(500_000L));

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L), ImmutableList.of(500_000L), ImmutableList.of(100_000L));
  }

  @Test
  public void frameProcessor_twoImageSequences_scrubbing_debouncesSeeks() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L, 0L), ImmutableList.of(500_000L, 500_000L));

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(500_000L, 500_000L),
            ImmutableList.of(100_000L, 100_000L));
  }

  @Test
  public void frameProcessor_oneImageSequence_scrubThenWait_debouncesSeeks() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 500);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L), ImmutableList.of(100_000L), ImmutableList.of(500_000L));

    // Seek backwards
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(100_000L),
            ImmutableList.of(500_000L),
            ImmutableList.of(100_000L));
  }

  @Test
  public void frameProcessor_twoImageSequences_scrubThenWait_debouncesSeeks() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 500);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(100_000L, 100_000L),
            ImmutableList.of(500_000L, 500_000L));

    // Seek backwards
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(100_000L, 100_000L),
            ImmutableList.of(500_000L, 500_000L),
            ImmutableList.of(100_000L, 100_000L));
  }

  @Test
  public void frameProcessor_oneImageSequence_seekThenPlay_outputsPacketAndEnds() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L), ImmutableList.of(750_000L));

    play(player).untilState(STATE_ENDED);

    // 2 seeked frames + 7 played frames + 1 EOS.
    assertThat(frameProcessor.getQueuedEvents()).hasSize(2 + 7 + 1);
    assertThat(frameProcessor.isEnded()).isTrue();
  }

  @Test
  public void frameProcessor_twoImageSequences_seekThenPlay_outputsPacketAndEnds()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())),
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(player.getPlaybackState()).isEqualTo(STATE_READY);
    assertThat(player.getPlayWhenReady()).isFalse();
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L, 0L), ImmutableList.of(750_000L, 750_000L));

    play(player).untilState(STATE_ENDED);

    // 2 seeked frames + 7 played frames + 1 EOS.
    assertThat(frameProcessor.getQueuedEvents()).hasSize(2 + 7 + 1);
    assertThat(frameProcessor.isEnded()).isTrue();
  }

  @Test
  public void frameProcessor_oneVideoSequence_seekForwardsAndBackwards_outputsCorrectFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 200);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(500_500L),
            ImmutableList.of(200_200L),
            ImmutableList.of(767_433L))
        .inOrder();
  }

  @Test
  public void frameProcessor_twoVideoSequences_seekForwardsAndBackwards_outputsCorrectFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 200);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(500_500L, 500_500L),
            ImmutableList.of(200_200L, 200_200L),
            ImmutableList.of(767_433L, 767_433L))
        .inOrder();
  }

  @Test
  public void frameProcessor_oneVideoSequence_scrubForwardsAndBackwards_debouncesFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L), ImmutableList.of(500_500L), ImmutableList.of(100_100L))
        .inOrder();
  }

  @Test
  public void frameProcessor_twoVideoSequences_scrubForwardsAndBackwards_debouncesFrames()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek forwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 100);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 500);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    // Seek backwards
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 400);
    player.seekTo(/* positionMs= */ 300);
    player.seekTo(/* positionMs= */ 200);
    player.seekTo(/* positionMs= */ 150);
    player.seekTo(/* positionMs= */ 100);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(500_500L, 500_500L),
            ImmutableList.of(100_100L, 100_100L))
        .inOrder();
  }

  @Test
  public void frameProcessor_oneVideoSequence_seekThenPlay_outputsPacketAndEnds() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L),
            ImmutableList.of(767_433L),
            ImmutableList.of(800_800L),
            ImmutableList.of(834_166L),
            ImmutableList.of(867_533L),
            ImmutableList.of(900_900L),
            ImmutableList.of(934_266L),
            ImmutableList.of(967_633L),
            ImmutableList.of(C.TIME_UNSET))
        .inOrder();
  }

  @Test
  public void frameProcessor_twoVideoSequences_seekThenPlay_outputsPacketAndEnds()
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())),
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();

    advance(player).untilState(STATE_READY);
    player.setScrubbingModeEnabled(true);
    player.seekTo(/* positionMs= */ 750);
    player.setScrubbingModeEnabled(false);
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(
            ImmutableList.of(0L, 0L),
            ImmutableList.of(767_433L, 767_433L),
            ImmutableList.of(800_800L, 800_800L),
            ImmutableList.of(834_166L, 834_166L),
            ImmutableList.of(867_533L, 867_533L),
            ImmutableList.of(900_900L, 900_900L),
            ImmutableList.of(934_266L, 934_266L),
            ImmutableList.of(967_633L, 967_633L),
            ImmutableList.of(C.TIME_UNSET))
        .inOrder();
  }

  @Test
  public void
      frameProcessor_twoVideoSequencesMismatchedFrameRates_seek_outputsClosestSecondaryFrame()
          throws Exception {

    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_12_5FPS.uri))
                            .setDurationUs(MP4_12_5FPS.videoDurationUs)
                            .build())),
                EditedMediaItemSequence.withVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_15FPS.uri))
                            .setDurationUs(MP4_15FPS.videoDurationUs)
                            .build())))
            .build();

    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    // Seek to 466ms, primary will resolve to 480_000, secondary will output the closer frame
    // 466_666.
    player.setScrubbingModeEnabled(true);
    player.seekTo(466);
    player.setScrubbingModeEnabled(false);

    // Because extra frames need to be decoded, advancing until the player is ready is not enough,
    // we need to wait until the FrameProcessor receives the new frames.
    advance(player).untilState(STATE_READY);
    runMainLooperUntilContentTimesUs(frameProcessor, ImmutableList.of(480_000L, 466_666L));

    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactly(ImmutableList.of(0L, 0L), ImmutableList.of(480_000L, 466_666L))
        .inOrder();
  }

  @Test
  public void frameProcessor_interactedWithOnPlaybackThreadExclusively() throws Exception {
    AtomicReference<Looper> playbackLooper = new AtomicReference<>();
    AtomicInteger threadViolations = new AtomicInteger();
    AtomicInteger createCalls = new AtomicInteger();
    AtomicInteger queueCalls = new AtomicInteger();
    AtomicInteger signalEndOfStreamCalls = new AtomicInteger();
    AtomicInteger closeCalls = new AtomicInteger();
    AtomicInteger onFrameProcessedCalls = new AtomicInteger();
    AtomicInteger verifyThreadCalls = new AtomicInteger();

    FrameProcessor.Factory threadVerifyingFactory =
        new FrameProcessor.Factory() {
          @Override
          public FrameProcessor create(
              FrameWriter output, Executor listenerExecutor, FrameProcessor.Listener listener) {
            createCalls.incrementAndGet();
            return new ThreadVerifyingFrameProcessor(
                output,
                listenerExecutor,
                listener,
                playbackLooper,
                threadViolations,
                queueCalls,
                signalEndOfStreamCalls,
                closeCalls,
                onFrameProcessedCalls,
                verifyThreadCalls);
          }
        };

    player = createTestHardwareBufferCompositionPlayerBuilder(threadVerifyingFactory).build();
    playbackLooper.set(player.getPlaybackLooper());
    assertThat(playbackLooper.get()).isNotNull();

    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(getImageItem())))
            .build();

    player.setComposition(composition);
    player.prepare();
    play(player).untilState(STATE_ENDED);

    Thread playbackThread = player.getPlaybackLooper().getThread();
    player.release();
    playbackThread.join(/* millis= */ 10_000);

    assertThat(threadViolations.get()).isEqualTo(0);
    assertThat(createCalls.get()).isGreaterThan(0);
    assertThat(queueCalls.get()).isGreaterThan(0);
    assertThat(signalEndOfStreamCalls.get()).isGreaterThan(0);
    assertThat(closeCalls.get()).isGreaterThan(0);
    assertThat(onFrameProcessedCalls.get()).isGreaterThan(0);
    assertThat(verifyThreadCalls.get()).isGreaterThan(0);
  }

  @Test
  public void experimentalRedrawLastFrame_onFirstFramePaused_queuesFrameAgain() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_000_000L)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    // First frame is rendered on prepare (playback is paused).
    ImmutableList<ImmutableList<Long>> queuedContentTimes =
        frameProcessor.getQueuedContentTimesUs();
    assertThat(queuedContentTimes).hasSize(1);
    long firstFrameTimeUs = queuedContentTimes.get(0).get(0);

    player.experimentalRedrawLastFrame();
    runMainLooperUntil(() -> frameProcessor.getQueuedContentTimesUs().size() > 1);

    queuedContentTimes = frameProcessor.getQueuedContentTimesUs();
    assertThat(queuedContentTimes).hasSize(2);
    assertThat(queuedContentTimes.get(1).get(0)).isEqualTo(firstFrameTimeUs);
  }

  @Test
  public void experimentalRedrawLastFrame_afterPlayEnds_queuesLastFrame() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_000_000L)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    play(player).untilState(STATE_ENDED);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();

    int videoFrameCount = MP4_SIMPLE_ASSET.videoFrameCount;
    long lastFrameTimeUs = getLast(MP4_SIMPLE_ASSET.videoTimestampsUs);

    player.experimentalRedrawLastFrame();
    // FakeFrameProcessor counts EOS as one frame, so we'll end up having two more frames, one EOS
    // and one redraw.
    runMainLooperUntil(() -> frameProcessor.getQueuedContentTimesUs().size() > videoFrameCount + 1);

    ImmutableList<ImmutableList<Long>> queuedContentTimes =
        frameProcessor.getQueuedContentTimesUs();
    assertThat(queuedContentTimes).hasSize(videoFrameCount + 2);
    assertThat(getLast(queuedContentTimes).get(0)).isEqualTo(lastFrameTimeUs);
  }

  @Test
  public void experimentalRedrawLastFrame_afterSeek_queuesLastFrame() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_000_000L)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    player.seekTo(500);
    advance(player).untilState(STATE_READY);

    ImmutableList<ImmutableList<Long>> queuedContentTimes =
        frameProcessor.getQueuedContentTimesUs();
    int initialQueuedCount = queuedContentTimes.size();
    long lastFrameTimeUs = getLast(queuedContentTimes).get(0);

    player.experimentalRedrawLastFrame();
    runMainLooperUntil(() -> frameProcessor.getQueuedContentTimesUs().size() > initialQueuedCount);

    queuedContentTimes = frameProcessor.getQueuedContentTimesUs();
    assertThat(queuedContentTimes).hasSize(initialQueuedCount + 1);
    assertThat(queuedContentTimes.get(initialQueuedCount).get(0)).isEqualTo(lastFrameTimeUs);
  }

  @Test
  public void experimentalRedrawLastFrame_whenPlaying_isIgnored() throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_000_000L)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    advance(player).untilState(STATE_READY);
    player.play();

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    runMainLooperUntil(() -> frameProcessor.getQueuedContentTimesUs().size() >= 3);
    player.experimentalRedrawLastFrame();

    play(player).untilState(STATE_ENDED);

    ImmutableList<ImmutableList<Long>> queuedContentTimes =
        frameProcessor.getQueuedContentTimesUs();
    for (int i = 0; i < queuedContentTimes.size() - 1; i++) {
      // Skip the last one timestamp that is TIME_UNSET, to signal EOS.
      assertThat(queuedContentTimes.get(i).get(0))
          .isEqualTo(MP4_SIMPLE_ASSET.videoTimestampsUs.get(i));
    }
  }

  @Test
  public void
      experimentalRedrawLastFrame_withMultipleVideoImageSequences_queuesFramesFromAllSequences()
          throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(1_000_000L)
                            .build())),
                EditedMediaItemSequence.withVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_15FPS.uri))
                            .setDurationUs(1_000_000L)
                            .build())),
                EditedMediaItemSequence.withVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(JPG_ASSET.uri))
                            .setDurationUs(1_000_000L)
                            .build())))
            .build();
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    ImmutableList<ImmutableList<Long>> queuedContentTimes =
        frameProcessor.getQueuedContentTimesUs();
    assertThat(queuedContentTimes).hasSize(1);
    assertThat(queuedContentTimes.get(0)).hasSize(3);
    long firstFrameTimeSeq0 = queuedContentTimes.get(0).get(0);
    long firstFrameTimeSeq1 = queuedContentTimes.get(0).get(1);
    long firstFrameTimeSeq2 = queuedContentTimes.get(0).get(2);

    player.experimentalRedrawLastFrame();
    runMainLooperUntil(() -> frameProcessor.getQueuedContentTimesUs().size() > 1);

    queuedContentTimes = frameProcessor.getQueuedContentTimesUs();
    assertThat(queuedContentTimes).hasSize(2);
    assertThat(queuedContentTimes.get(1))
        .containsExactly(firstFrameTimeSeq0, firstFrameTimeSeq1, firstFrameTimeSeq2)
        .inOrder();
    assertThat(queuedContentTimes.get(1).get(0)).isEqualTo(firstFrameTimeSeq0);
    assertThat(queuedContentTimes.get(1).get(1)).isEqualTo(firstFrameTimeSeq1);
    assertThat(queuedContentTimes.get(1).get(2)).isEqualTo(firstFrameTimeSeq2);
  }

  @Test
  public void seek_doesNotCloseInFlightHardwareBuffer() throws Exception {
    FakeFrameProcessor.Factory fakeFrameProcessorFactory =
        new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ false);
    CapturingFrameProcessor.Factory capturingFrameProcessorFactory =
        new CapturingFrameProcessor.Factory(fakeFrameProcessorFactory);
    player =
        createTestHardwareBufferCompositionPlayerBuilder(capturingFrameProcessorFactory).build();

    player.setComposition(
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build());
    player.prepare();

    // Advance to READY. The first frame should be queued but not completed.
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = capturingFrameProcessorFactory.getCreatedProcessor();
    ImmutableList<CapturingFrameProcessor.Event> events = frameProcessor.getQueuedEvents();
    FramesEvent framesEvent = (FramesEvent) events.get(0);
    AsyncFrame preSeekFrame = framesEvent.frames.get(0);

    assertThat(preSeekFrame.frame).isInstanceOf(HardwareBufferFrame.class);
    HardwareBufferFrame commonFrame = (HardwareBufferFrame) preSeekFrame.frame;
    HardwareBuffer preSeekBuffer = commonFrame.getHardwareBuffer();
    assertThat(preSeekBuffer.isClosed()).isFalse();

    // Trigger seek to flush the player.
    player.seekTo(1000); // Seek to 1s

    // Advance player to handle seek.
    advance(player).untilState(STATE_READY);

    ImmutableList<CapturingFrameProcessor.Event> postSeekEvents = frameProcessor.getQueuedEvents();
    AsyncFrame postSeekFrame =
        ((FramesEvent) postSeekEvents.get(postSeekEvents.size() - 1)).frames.get(0);
    assertThat((int) postSeekFrame.frame.getMetadata().get(KEY_FRAME_DISCONTINUITY_NUMBER))
        .isGreaterThan((int) preSeekFrame.frame.getMetadata().get(KEY_FRAME_DISCONTINUITY_NUMBER));

    // Verify that the pre-seek buffer is still NOT closed because we haven't released it.
    assertThat(preSeekBuffer.isClosed()).isFalse();
    // TODO: b/518679527 - Implement FakeFrameProcessor.close and close the underlying
    // HardwareBuffer instances.
  }

  @Test
  public void setComposition_doesNotCloseInFlightHardwareBufferOfPreviousComposition()
      throws Exception {
    FakeFrameProcessor.Factory fakeFrameProcessorFactory =
        new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ false);
    CapturingFrameProcessor.Factory capturingFrameProcessorFactory =
        new CapturingFrameProcessor.Factory(fakeFrameProcessorFactory);
    player =
        createTestHardwareBufferCompositionPlayerBuilder(capturingFrameProcessorFactory).build();

    Composition firstComposition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build();
    player.setComposition(firstComposition);
    player.prepare();

    // Advance to READY. The first frame should be queued but not completed.
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = capturingFrameProcessorFactory.getCreatedProcessor();
    ImmutableList<CapturingFrameProcessor.Event> events = frameProcessor.getQueuedEvents();
    FramesEvent firstFramesEvent = (FramesEvent) events.get(0);
    AsyncFrame firstFrame = firstFramesEvent.frames.get(0);
    HardwareBuffer firstBuffer = ((HardwareBufferFrame) firstFrame.frame).getHardwareBuffer();
    assertThat(firstBuffer.isClosed()).isFalse();

    Composition firstCompositionFromMetadata =
        (Composition) firstFrame.frame.getMetadata().get("KEY_COMPOSITION");
    assertThat(firstCompositionFromMetadata.toString()).isEqualTo(firstComposition.toString());

    // Set a different composition.
    Composition secondComposition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_15FPS.uri))
                            .setDurationUs(MP4_15FPS.videoDurationUs)
                            .build())))
            .build();
    player.setComposition(secondComposition);

    // Advance player to handle the new composition.
    advance(player).untilState(STATE_READY);

    // Verify we got a frame from the second composition.
    events = frameProcessor.getQueuedEvents();
    FramesEvent secondFramesEvent = (FramesEvent) events.getLast();
    AsyncFrame secondFrame = secondFramesEvent.frames.get(0);
    Composition secondCompositionFromMetadata =
        (Composition) secondFrame.frame.getMetadata().get("KEY_COMPOSITION");
    assertThat(secondCompositionFromMetadata.toString()).isEqualTo(secondComposition.toString());
    // Verify that the buffer from the first composition is still NOT closed.
    assertThat(firstBuffer.isClosed()).isFalse();
  }

  @Test
  public void release_withInFlightHardwareBuffer_closesFrameProcessorBeforeReleasingBuffer()
      throws Exception {
    AtomicReference<HardwareBufferFrame> inFlightFrame = new AtomicReference<>();
    AtomicReference<Looper> frameProcessorCloseLooper = new AtomicReference<>();
    AtomicBoolean frameProcessorCloseCalled = new AtomicBoolean();
    AtomicBoolean isBufferClosedBeforeFrameProcessorClose = new AtomicBoolean();
    AtomicBoolean isFrameReleasedBeforeFrameProcessorClose = new AtomicBoolean();
    FrameProcessor.Factory frameProcessorFactory =
        (output, listenerExecutor, listener) ->
            new FrameProcessor() {
              @Override
              public boolean queue(List<AsyncFrame> frames) {
                if (inFlightFrame.get() == null) {
                  inFlightFrame.set((HardwareBufferFrame) frames.get(0).frame);
                }
                // Intentionally do not invoke listener.onFrameProcessed so the frame stays
                // in-flight until release.
                return true;
              }

              @Override
              public void signalEndOfStream() {}

              @Override
              public void close() {
                frameProcessorCloseCalled.set(true);
                frameProcessorCloseLooper.set(Looper.myLooper());
                HardwareBufferFrame frame = checkNotNull(inFlightFrame.get());
                // Check the underlying Android HardwareBuffer directly. Its close() is posted
                // asynchronously onto playbackLooper when SequenceFrameReader.releaseFrame() runs.
                isBufferClosedBeforeFrameProcessorClose.set(frame.getHardwareBuffer().isClosed());
                try {
                  // Check the Media3 Frame wrapper synchronously. buildUpon() throws
                  // IllegalStateException immediately once CompositionVideoPacketReleaseControl
                  // releases the frame handle, even if the posted HardwareBuffer.close() has not
                  // yet run on playbackLooper.
                  Object unused = frame.buildUpon();
                } catch (IllegalStateException e) {
                  isFrameReleasedBeforeFrameProcessorClose.set(true);
                }
              }
            };
    player = createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                            .build())))
            .build());
    player.prepare();
    advance(player).untilState(STATE_READY);

    HardwareBufferFrame frame = checkNotNull(inFlightFrame.get());
    HardwareBuffer hardwareBuffer = frame.getHardwareBuffer();
    assertThat(hardwareBuffer.isClosed()).isFalse();

    Looper playbackLooper = player.getPlaybackLooper();
    Thread playbackThread = playbackLooper.getThread();
    player.release();
    playbackThread.join(TEST_TIMEOUT_MS);

    assertThat(playbackThread.isAlive()).isFalse();
    assertThat(frameProcessorCloseCalled.get()).isTrue();
    assertThat(frameProcessorCloseLooper.get()).isEqualTo(playbackLooper);
    assertThat(isBufferClosedBeforeFrameProcessorClose.get()).isFalse();
    assertThat(isFrameReleasedBeforeFrameProcessorClose.get()).isFalse();
    assertThat(hardwareBuffer.isClosed()).isTrue();
  }

  @Test
  public void release_audioAndFrameProcessorThrowDuringRelease_accumulatesErrorsAndClosesBuffer()
      throws Exception {
    Log.Logger logger = mock(Log.Logger.class);
    Log.setLogger(logger);
    try {
      AudioSink audioSink =
          new ForwardingAudioSink(new DefaultAudioSink.Builder(getApplicationContext()).build()) {
            @Override
            public void release() {
              throw new RuntimeException("AudioSink release error");
            }
          };
      AtomicReference<HardwareBufferFrame> inFlightFrame = new AtomicReference<>();
      AtomicBoolean frameProcessorCloseCalled = new AtomicBoolean();
      FrameProcessor.Factory frameProcessorFactory =
          (output, listenerExecutor, listener) ->
              new FrameProcessor() {
                @Override
                public boolean queue(List<AsyncFrame> frames) {
                  if (inFlightFrame.get() == null) {
                    inFlightFrame.set((HardwareBufferFrame) frames.get(0).frame);
                  }
                  return true;
                }

                @Override
                public void signalEndOfStream() {}

                @Override
                public void close() {
                  frameProcessorCloseCalled.set(true);
                  throw new RuntimeException("FrameProcessor close error");
                }
              };
      player =
          createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory)
              .setAudioSink(audioSink)
              .build();
      player.setComposition(
          new Composition.Builder(
                  EditedMediaItemSequence.withAudioAndVideoFrom(
                      ImmutableList.of(
                          new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                              .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
                              .build())))
              .build());
      player.prepare();
      advance(player).untilState(STATE_READY);

      HardwareBuffer hardwareBuffer = checkNotNull(inFlightFrame.get()).getHardwareBuffer();
      assertThat(hardwareBuffer.isClosed()).isFalse();

      Thread playbackThread = player.getPlaybackLooper().getThread();
      player.release();
      playbackThread.join(TEST_TIMEOUT_MS);

      assertThat(frameProcessorCloseCalled.get()).isTrue();
      assertThat(hardwareBuffer.isClosed()).isTrue();
      ArgumentCaptor<Throwable> throwableCaptor = ArgumentCaptor.forClass(Throwable.class);
      verify(logger)
          .e(
              eq("CompPlayerInternal"),
              eq("error while releasing the player"),
              throwableCaptor.capture());
      Throwable loggedThrowable = throwableCaptor.getValue();
      assertThat(loggedThrowable).isInstanceOf(RuntimeException.class);
      assertThat(loggedThrowable).hasMessageThat().contains("AudioSink release error");
      assertThat(loggedThrowable.getSuppressed()).hasLength(1);
      assertThat(loggedThrowable.getSuppressed()[0])
          .hasMessageThat()
          .contains("FrameProcessor close error");
    } finally {
      Log.setLogger(Log.Logger.DEFAULT);
    }
  }

  @Test
  public void playback_withAggregationFpsLowerThanIntrinsic_downsamplesFrames() throws Exception {
    Composition composition =
        TestUtil.buildComposition(ImmutableList.of(ImmutableList.of(MP4_SIMPLE_ASSET)), FPS_10);

    runPlaybackAndAssertFps(composition, FPS_10);
  }

  @Test
  public void playback_withAggregationIntervalLongerThanDuration_outputsSingleFrame()
      throws Exception {
    Composition composition =
        TestUtil.buildComposition(ImmutableList.of(ImmutableList.of(MP4_SIMPLE_ASSET)), FPS_HALF);

    // The aggregation interval (2 seconds) is longer than the composition duration (~1.09
    // seconds). We expect only the first frame (at 0 us) to be output, as the playback ends before
    // the next interval boundary is reached.
    runPlaybackAndAssert(composition, FPS_HALF, /* expectSingleFrame= */ true);
  }

  @Test
  public void playback_withAggregationFpsLowerThan1Fps_downsamplesFrames() throws Exception {
    Composition composition =
        TestUtil.buildComposition(
            ImmutableList.of(
                ImmutableList.of(MP4_SIMPLE_ASSET, MP4_SIMPLE_ASSET, MP4_SIMPLE_ASSET)),
            FPS_HALF);

    runPlaybackAndAssertFps(composition, FPS_HALF);
  }

  @Test
  public void playback_withAggregationFpsHigherThanIntrinsic_upsamplesFrames() throws Exception {
    Composition composition =
        TestUtil.buildComposition(ImmutableList.of(ImmutableList.of(MP4_SIMPLE_ASSET)), FPS_60);

    runPlaybackAndAssertFps(composition, FPS_60);
  }

  @Test
  public void playback_withAggregationFpsMatchingIntrinsic_matchesIntrinsicFps() throws Exception {
    Composition composition =
        TestUtil.buildComposition(ImmutableList.of(ImmutableList.of(MP4_SIMPLE_ASSET)), FPS_30);

    runPlaybackAndAssertFps(composition, FPS_30);
  }

  @Test
  public void playback_withAggregationFpsAndVaryingFpsInMultiSequence_outputsFramesAtTargetFps()
      throws Exception {
    Composition composition =
        TestUtil.buildComposition(
            ImmutableList.of(
                ImmutableList.of(MP4_15FPS), // 15 FPS
                ImmutableList.of(MP4_SIMPLE_ASSET), // 29.97 FPS
                ImmutableList.of(MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S)), // 60 FPS
            FPS_30);

    runPlaybackAndAssertFps(composition, FPS_30);
  }

  @Test
  public void playback_withAggregationFpsAndVaryingFpsInSingleSequence_outputsFramesAtTargetFps()
      throws Exception {
    Composition composition =
        TestUtil.buildComposition(
            ImmutableList.of(
                ImmutableList.of(
                    MP4_15FPS, // 15 FPS
                    MP4_SIMPLE_ASSET, // 29.97 FPS
                    MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S)), // 60 FPS
            FPS_30);

    runPlaybackAndAssertFps(composition, FPS_30);
  }

  @Test
  public void playback_withAggregationFpsHigherThanIntrinsicAndBFrame_outputsTargetFps()
      throws Exception {
    Composition composition =
        TestUtil.buildComposition(ImmutableList.of(ImmutableList.of(MP4_ADVANCED_ASSET)), FPS_60);

    runPlaybackAndAssertFps(composition, FPS_60);
  }

  @Test
  public void playback_withLoopingSecondarySequence_wrapsItemIndexInFrameMetadata()
      throws Exception {
    EditedMediaItemSequence primarySequence =
        EditedMediaItemSequence.withVideoFrom(
            ImmutableList.of(
                new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
                    .setDurationUs(1_000_000L)
                    .build()));
    EditedMediaItemSequence loopingSecondarySequence =
        new EditedMediaItemSequence.Builder(ImmutableSet.of(C.TRACK_TYPE_VIDEO))
            .addItem(
                new EditedMediaItem.Builder(MediaItem.fromUri(JPG_ASSET.uri))
                    .setDurationUs(200_000L)
                    .setFrameRate(30)
                    .build())
            .setIsLooping(true)
            .build();
    Composition composition =
        new Composition.Builder(primarySequence, loopingSecondarySequence).build();

    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    int secondarySequenceFrameCount = 0;
    for (CapturingFrameProcessor.Event event : frameProcessor.getQueuedEvents()) {
      if (event instanceof FramesEvent) {
        for (AsyncFrame asyncFrame : ((FramesEvent) event).frames) {
          ImmutableMap<String, Object> metadata = asyncFrame.frame.getMetadata();
          Integer sequenceIndex =
              (Integer) metadata.get(DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX);
          if (sequenceIndex != null && sequenceIndex == 1) {
            secondarySequenceFrameCount++;
            assertThat(metadata.get(Composition.KEY_COMPOSITION_ITEM_INDEX)).isEqualTo(0);
          }
        }
      }
    }
    assertThat(secondarySequenceFrameCount).isGreaterThan(10);
  }

  @Test
  public void
      playback_withVideoFrameAggregationParametersAndNextItemStartClipped_matchesFramesFromActiveItemAroundBoundary()
          throws Exception {
    EditedMediaItem firstItem =
        new EditedMediaItem.Builder(
                new MediaItem.Builder()
                    .setUri(MP4_15FPS.uri)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionUs(110_000L)
                            .build())
                    .build())
            .setDurationUs(MP4_15FPS.videoDurationUs)
            .build();
    EditedMediaItem secondItem =
        new EditedMediaItem.Builder(
                new MediaItem.Builder()
                    .setUri(MP4_15FPS.uri)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(200_000L)
                            .setEndPositionUs(500_000L)
                            .build())
                    .build())
            .setDurationUs(MP4_15FPS.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(firstItem, secondItem)))
            .setVideoFrameAggregationParameters(
                new VideoFrameAggregationParameters.Builder().setFrameRate(FPS_10).build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    ImmutableList<Frame> frames = getQueuedFrames(frameProcessor, /* sequenceIndex= */ 0);
    // At tick 100_000us (still within firstItem [0, 110_000us)), firstItem's last frame at 66_666us
    // is further from 100_000us than secondItem's first clipped frame at 110_000us, but the output
    // frame at 100_000us must still match firstItem (itemIndex = 0).
    assertThat(frames.stream().map(Frame::getContentTimeUs))
        .containsExactly(0L, 100_000L, 200_000L, 300_000L)
        .inOrder();
    assertThat(
            frames.stream()
                .map(frame -> frame.getMetadata().get(Composition.KEY_COMPOSITION_ITEM_INDEX)))
        .containsExactly(0, 0, 1, 1)
        .inOrder();
  }

  @Test
  public void
      playback_withVideoFrameAggregationParametersAndSingleItemLoopingSequence_matchesFramesFromActiveLoopIteration()
          throws Exception {
    EditedMediaItem primaryItem =
        new EditedMediaItem.Builder(
                new MediaItem.Builder()
                    .setUri(MP4_15FPS.uri)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionUs(350_000L)
                            .build())
                    .build())
            .setDurationUs(MP4_15FPS.videoDurationUs)
            .build();
    EditedMediaItem loopingItem =
        new EditedMediaItem.Builder(
                new MediaItem.Builder()
                    .setUri(MP4_15FPS.uri)
                    .setClippingConfiguration(
                        new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionUs(110_000L)
                            .build())
                    .build())
            .setDurationUs(MP4_15FPS.videoDurationUs)
            .build();
    EditedMediaItemSequence loopingSecondarySequence =
        new EditedMediaItemSequence.Builder(ImmutableSet.of(C.TRACK_TYPE_VIDEO))
            .addItem(loopingItem)
            .setIsLooping(true)
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(primaryItem)),
                loopingSecondarySequence)
            .setVideoFrameAggregationParameters(
                new VideoFrameAggregationParameters.Builder().setFrameRate(FPS_10).build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    ImmutableList<Frame> secondaryFrames = getQueuedFrames(frameProcessor, /* sequenceIndex= */ 1);
    // Loop iterations start at 0us, 110_000us, and 220_000us. Ticks at 100_000us (in iteration 0)
    // and 200_000us (in iteration 1) must match the active iteration's frame at item-relative
    // 66_666us (retimed to 100_000us and 90_000us) rather than the next iteration's closer frame at
    // item-relative 0us (which would retime to -10_000us and -20_000us).
    assertThat(secondaryFrames.stream().map(Frame::getContentTimeUs))
        .containsExactly(0L, 100_000L, 200_000L, 300_000L)
        .inOrder();
    assertThat(
            secondaryFrames.stream()
                .map(frame -> frame.getMetadata().get(Frame.KEY_PRESENTATION_TIME_US)))
        .containsExactly(0L, 100_000L, 90_000L, 80_000L)
        .inOrder();
  }

  @Test
  public void playback_withFrameProcessorAndGapAtStartInAudioVideoSequence_queuesExpectedFrames()
      throws Exception {
    EditedMediaItem videoItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                new EditedMediaItemSequence.Builder(
                        ImmutableSet.of(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
                    .addGap(/* durationUs= */ 1_000_000L)
                    .addItem(videoItem)
                    .addItem(videoItem)
                    .build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    assertPrimarySequenceFrames(
        frameProcessor,
        /* expectedItemFrameCounts= */ ImmutableList.of(
            30, MP4_SIMPLE_ASSET.videoFrameCount, MP4_SIMPLE_ASSET.videoFrameCount),
        /* expectedItemIsGap= */ ImmutableList.of(true, false, false));
  }

  @Test
  public void playback_withFrameProcessorAndGapInMiddleInAudioVideoSequence_queuesExpectedFrames()
      throws Exception {
    EditedMediaItem videoItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                new EditedMediaItemSequence.Builder(
                        ImmutableSet.of(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
                    .addItem(videoItem)
                    .addGap(/* durationUs= */ 1_000_000L)
                    .addItem(videoItem)
                    .build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    assertPrimarySequenceFrames(
        frameProcessor,
        /* expectedItemFrameCounts= */ ImmutableList.of(
            MP4_SIMPLE_ASSET.videoFrameCount, 30, MP4_SIMPLE_ASSET.videoFrameCount),
        /* expectedItemIsGap= */ ImmutableList.of(false, true, false));
  }

  @Test
  public void playback_withFrameProcessorAndGapAtEndInAudioVideoSequence_queuesExpectedFrames()
      throws Exception {
    EditedMediaItem videoItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                new EditedMediaItemSequence.Builder(
                        ImmutableSet.of(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
                    .addItem(videoItem)
                    .addItem(videoItem)
                    .addGap(/* durationUs= */ 1_000_000L)
                    .build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    assertPrimarySequenceFrames(
        frameProcessor,
        /* expectedItemFrameCounts= */ ImmutableList.of(
            MP4_SIMPLE_ASSET.videoFrameCount, MP4_SIMPLE_ASSET.videoFrameCount, 30),
        /* expectedItemIsGap= */ ImmutableList.of(false, false, true));
  }

  @Test
  public void
      playback_withFrameProcessorAndAudioOnlyItemAtStartInAudioVideoSequence_queuesExpectedFrames()
          throws Exception {
    EditedMediaItem audioOnlyItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItem videoItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                new EditedMediaItemSequence.Builder(
                        ImmutableSet.of(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
                    .addItem(audioOnlyItem)
                    .addItem(videoItem)
                    .addItem(videoItem)
                    .build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    assertPrimarySequenceFrames(
        frameProcessor,
        /* expectedItemFrameCounts= */ ImmutableList.of(
            30, MP4_SIMPLE_ASSET.videoFrameCount, MP4_SIMPLE_ASSET.videoFrameCount),
        /* expectedItemIsGap= */ ImmutableList.of(true, false, false));
  }

  @Test
  public void
      playback_withFrameProcessorAndAudioOnlyItemInMiddleInAudioVideoSequence_queuesExpectedFrames()
          throws Exception {
    EditedMediaItem audioOnlyItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItem videoItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                new EditedMediaItemSequence.Builder(
                        ImmutableSet.of(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
                    .addItem(videoItem)
                    .addItem(audioOnlyItem)
                    .addItem(videoItem)
                    .build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    assertPrimarySequenceFrames(
        frameProcessor,
        /* expectedItemFrameCounts= */ ImmutableList.of(
            MP4_SIMPLE_ASSET.videoFrameCount, 30, MP4_SIMPLE_ASSET.videoFrameCount),
        /* expectedItemIsGap= */ ImmutableList.of(false, true, false));
  }

  @Test
  public void
      playback_withFrameProcessorAndAudioOnlyItemAtEndInAudioVideoSequence_queuesExpectedFrames()
          throws Exception {
    EditedMediaItem audioOnlyItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItem videoItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    Composition composition =
        new Composition.Builder(
                new EditedMediaItemSequence.Builder(
                        ImmutableSet.of(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
                    .addItem(videoItem)
                    .addItem(videoItem)
                    .addItem(audioOnlyItem)
                    .build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    assertPrimarySequenceFrames(
        frameProcessor,
        /* expectedItemFrameCounts= */ ImmutableList.of(
            MP4_SIMPLE_ASSET.videoFrameCount, MP4_SIMPLE_ASSET.videoFrameCount, 30),
        /* expectedItemIsGap= */ ImmutableList.of(false, false, true));
  }

  @Test
  public void playback_withFrameProcessorAndGapInVideoOnlySequence_queuesExpectedFrames()
      throws Exception {
    EditedMediaItem videoOnlyItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .setRemoveAudio(true)
            .build();
    Composition composition =
        new Composition.Builder(
                new EditedMediaItemSequence.Builder(ImmutableSet.of(C.TRACK_TYPE_VIDEO))
                    .addGap(/* durationUs= */ 1_000_000L)
                    .addItem(videoOnlyItem)
                    .build())
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    assertPrimarySequenceFrames(
        frameProcessor,
        /* expectedItemFrameCounts= */ ImmutableList.of(30, MP4_SIMPLE_ASSET.videoFrameCount),
        /* expectedItemIsGap= */ ImmutableList.of(true, false));
  }

  @Test
  public void playback_withFrameProcessorAndGapInSecondarySequence_queuesExpectedFrames()
      throws Exception {
    EditedMediaItem primaryVideoItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_SIMPLE_ASSET.uri))
            .setDurationUs(MP4_SIMPLE_ASSET.videoDurationUs)
            .build();
    EditedMediaItemSequence primarySequence =
        EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(primaryVideoItem));
    EditedMediaItemSequence secondarySequence =
        new EditedMediaItemSequence.Builder(ImmutableSet.of(C.TRACK_TYPE_VIDEO))
            .addGap(/* durationUs= */ 500_000L)
            .addItem(getImageItem())
            .build();
    Composition composition = new Composition.Builder(primarySequence, secondarySequence).build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    assertThat(frameProcessor.isEnded()).isTrue();
    ImmutableList<CapturingFrameProcessor.Event> events = frameProcessor.getQueuedEvents();
    // All primary video frames + EOS.
    assertThat(events).hasSize(MP4_SIMPLE_ASSET.videoFrameCount + 1);
    int secondaryGapFrames = 0;
    int secondaryImageFrames = 0;
    for (int i = 0; i < events.size() - 1; i++) {
      FramesEvent framesEvent = (FramesEvent) events.get(i);
      assertWithMessage("frameIndex=%s", i).that(framesEvent.frames).hasSize(2);
      Frame secondaryFrame = framesEvent.frames.get(1).frame;
      assertWithMessage("frameIndex=%s", i)
          .that(secondaryFrame)
          .isInstanceOf(HardwareBufferFrame.class);
      ImmutableMap<String, Object> metadata = secondaryFrame.getMetadata();
      assertWithMessage("frameIndex=%s", i)
          .that(metadata.get(DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX))
          .isEqualTo(1);
      int itemIndex = (int) metadata.get(Composition.KEY_COMPOSITION_ITEM_INDEX);
      Format format = secondaryFrame.getFormat();
      if (secondaryFrame.getContentTimeUs() < 500_000L) {
        secondaryGapFrames++;
        assertWithMessage("frameIndex=%s", i).that(itemIndex).isEqualTo(0);
        assertWithMessage("frameIndex=%s", i)
            .that(format.sampleMimeType)
            .isEqualTo(MimeTypes.IMAGE_RAW);
        assertWithMessage("frameIndex=%s", i).that(format.width).isEqualTo(16);
        assertWithMessage("frameIndex=%s", i).that(format.height).isEqualTo(16);
      } else {
        secondaryImageFrames++;
        assertWithMessage("frameIndex=%s", i).that(itemIndex).isEqualTo(1);
        assertWithMessage("frameIndex=%s", i)
            .that(format.sampleMimeType)
            .isEqualTo(MimeTypes.IMAGE_RAW);
        assertWithMessage("frameIndex=%s", i).that(format.width).isGreaterThan(16);
        assertWithMessage("frameIndex=%s", i).that(format.height).isGreaterThan(16);
      }
    }
    assertThat(secondaryGapFrames).isGreaterThan(0);
    assertThat(secondaryImageFrames).isGreaterThan(0);
  }

  private static void assertPrimarySequenceFrames(
      CapturingFrameProcessor frameProcessor,
      ImmutableList<Integer> expectedItemFrameCounts,
      ImmutableList<Boolean> expectedItemIsGap) {
    ImmutableList<CapturingFrameProcessor.Event> events = frameProcessor.getQueuedEvents();
    int totalExpectedFrames = expectedItemFrameCounts.stream().mapToInt(Integer::intValue).sum();
    // All frames + 1 EOS event.
    assertThat(events).hasSize(totalExpectedFrames + 1);
    int eventIndex = 0;
    for (int itemIndex = 0; itemIndex < expectedItemFrameCounts.size(); itemIndex++) {
      int itemFrameCount = expectedItemFrameCounts.get(itemIndex);
      boolean isGap = expectedItemIsGap.get(itemIndex);
      for (int i = 0; i < itemFrameCount; i++) {
        FramesEvent framesEvent = (FramesEvent) events.get(eventIndex++);
        assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
            .that(framesEvent.frames)
            .hasSize(1);
        Frame frame = framesEvent.frames.get(0).frame;
        assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
            .that(frame)
            .isInstanceOf(HardwareBufferFrame.class);
        ImmutableMap<String, Object> metadata = frame.getMetadata();
        assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
            .that(metadata.get(DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX))
            .isEqualTo(0);
        assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
            .that(metadata.get(Composition.KEY_COMPOSITION_ITEM_INDEX))
            .isEqualTo(itemIndex);
        Format format = frame.getFormat();
        if (isGap) {
          assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
              .that(format.sampleMimeType)
              .isEqualTo(MimeTypes.IMAGE_RAW);
          assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
              .that(format.width)
              .isEqualTo(16);
          assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
              .that(format.height)
              .isEqualTo(16);
        } else {
          assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
              .that(format.width)
              .isEqualTo(MP4_SIMPLE_ASSET.videoFormat.width);
          assertWithMessage("itemIndex=%s, frameIndex=%s", itemIndex, i)
              .that(format.height)
              .isEqualTo(MP4_SIMPLE_ASSET.videoFormat.height);
        }
      }
    }
  }

  @Test
  @Config(minSdk = 37) // HAGC tracks are only merged into the video samples from API 37.
  public void play_hardwareBufferPlayerWithHagcTrack_attachesPayloadOfMatchingSample()
      throws Exception {
    String it35FilePath = "mp4/sample_with_it35_track.mp4";
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + it35FilePath))
            .setDurationUs(1_003_000)
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(
                    ImmutableList.of(editedMediaItem, editedMediaItem)))
            .build();
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    play(player).untilState(STATE_ENDED);

    ImmutableMap<Long, byte[]> it35SampleDataByTimeUs =
        getIt35SampleDataByTimeUs("media/" + it35FilePath);
    int frameCount = 0;
    for (CapturingFrameProcessor.Event event : frameProcessor.getQueuedEvents()) {
      if (!(event instanceof FramesEvent)) {
        continue;
      }
      for (AsyncFrame asyncFrame : ((FramesEvent) event).frames) {
        if (asyncFrame.frame.getContentTimeUs() == C.TIME_END_OF_SOURCE) {
          continue;
        }
        ImmutableMap<String, Object> metadata = asyncFrame.frame.getMetadata();
        long itemTimeUs = (Long) metadata.get(Frame.KEY_PRESENTATION_TIME_US);
        assertWithMessage("HAGC payload of the frame at %s us mismatches", itemTimeUs)
            .that(metadata.get(Frame.KEY_HDR_ST2094_50_INFO))
            .isEqualTo(it35SampleDataByTimeUs.get(itemTimeUs));
        frameCount++;
      }
    }
    assertThat(frameCount).isGreaterThan(0);
  }

  /**
   * Plays {@link CompositionPlayer} to {@code playToPositionUs}, verifies the expected timestamps,
   * then plays to the end.
   */
  private void runFrameProcessorWithAutomaticFrameOutputTest(
      ImmutableList<EditedMediaItemAssetInfo> assetInfos,
      long playToPositionUs,
      ImmutableList<ImmutableList<Long>> expectedTimestampsAtPlayToPositionUs,
      ImmutableList<ImmutableList<Long>> expectedTimestampsAtEnd)
      throws Exception {
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    assetInfos.stream()
                        .map(asset -> asset.getEditedMediaItem())
                        .collect(toImmutableList())))
            .build();
    // Allow manually setting the audio position to control which frames are output from the
    // release control.
    MaxPositionAudioSink customAudioSink =
        new MaxPositionAudioSink(new DefaultAudioSink.Builder(getApplicationContext()).build());
    customAudioSink.maxPositionUs.set(0);
    // Control the position of the clock to avoid deadlocks when the FakeClock increments time
    // before frames are output.
    ManualPositionClock clock = new ManualPositionClock(new FakeClock(/* isAutoAdvancing= */ true));
    // Force release every frame.
    AutomaticOutputFrameTimingEvaluator frameTimingEvaluator =
        new AutomaticOutputFrameTimingEvaluator();
    Flags.enableFlag(Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION);
    player =
        createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory)
            .setAudioSink(customAudioSink)
            .setClock(clock)
            .setFrameTimingEvaluator(frameTimingEvaluator)
            .build();

    player.setComposition(composition);
    player.prepare();
    advance(player).untilState(STATE_READY);

    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();
    assertThat(frameProcessor).isNotNull();
    advance(player)
        .untilBackgroundThreadCondition(() -> !frameProcessor.getQueuedContentTimesUs().isEmpty());

    assertThat(frameProcessor.getQueuedContentTimesUs()).containsExactly(ImmutableList.of(0L));

    assertThat(player.getCurrentPosition()).isEqualTo(0);

    // Start playback and wait until the player is actually playing and pending commands are handled
    // so the internal media clock is deterministically started.
    player.play();
    advance(player).untilBackgroundThreadCondition(player::isPlaying);
    advance(player).untilPendingCommandsAreFullyHandled();

    // Advance position to playToPositionUs.
    customAudioSink.maxPositionUs.set(playToPositionUs);
    clock.advanceElapsedRealtime(playToPositionUs / 1000);

    advance(player)
        .untilBackgroundThreadCondition(() ->
            frameProcessor.getQueuedContentTimesUs().size()
                >= expectedTimestampsAtPlayToPositionUs.size());

    // All frames should be rendered because FrameTimingEvaluator will ignore audio position and
    // output all available decoded frames.
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsAtLeastElementsIn(expectedTimestampsAtPlayToPositionUs)
        .inOrder();

    // Allow the player to play to the end.
    customAudioSink.maxPositionUs.set(C.TIME_UNSET);
    clock.setManualMode(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player)
        .untilBackgroundThreadCondition(() ->
            frameProcessor.getQueuedContentTimesUs().size() >= expectedTimestampsAtEnd.size());
    advance(player).untilState(STATE_ENDED);

    // There should be no more frames output when the player ends.
    assertThat(frameProcessor.getQueuedContentTimesUs())
        .containsExactlyElementsIn(expectedTimestampsAtEnd)
        .inOrder();
  }

  private static EditedMediaItem getImageItem() {
    return new EditedMediaItem.Builder(
            new MediaItem.Builder()
                .setUri(ASSET_URI_PREFIX + FILE_PNG)
                .setImageDurationMs(usToMs(/* timeUs= */ 1_000_000L))
                .build())
        .setDurationUs(1_000_000L)
        .setFrameRate(30)
        .build();
  }

  private void runPlaybackAndAssertFps(Composition composition, Rational expectedFps)
      throws Exception {
    runPlaybackAndAssert(composition, expectedFps, /* expectSingleFrame= */ false);
  }

  private void runPlaybackAndAssert(
      Composition composition, Rational expectedFps, boolean expectSingleFrame) throws Exception {
    player = setupAndPrepareHardwareBufferPlayer(composition, frameProcessorFactory);
    CapturingFrameProcessor frameProcessor = frameProcessorFactory.getCreatedProcessor();

    player.play();
    advance(player).untilState(STATE_ENDED);

    ImmutableList<Long> queuedTimestampsUs = getQueuedContentTimesUs(frameProcessor);
    assertThat(queuedTimestampsUs).isNotEmpty();
    assertThat(queuedTimestampsUs.get(0)).isEqualTo(0L);
    if (expectSingleFrame) {
      assertThat(queuedTimestampsUs).hasSize(1);
    } else {
      assertTimestampsMatchFrameRate(queuedTimestampsUs, expectedFps);
    }
  }

  private static Composition buildComposition() {
    // Use raw audio-only assets which can be played in robolectric tests.
    EditedMediaItem editedMediaItem1 =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
            .setDurationUs(1_000_000L)
            .build();
    EditedMediaItem editedMediaItem2 =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW_STEREO_48000KHZ))
            .setDurationUs(348_000L)
            .build();
    EditedMediaItemSequence sequence =
        withAudioFrom(ImmutableList.of(editedMediaItem1, editedMediaItem2));
    return new Composition.Builder(sequence).build();
  }

  /**
   * Runs the main looper until frames with the given content times are received by the {@code
   * frameProcessor}.
   */
  private static void runMainLooperUntilContentTimesUs(
      CapturingFrameProcessor frameProcessor, ImmutableList<Long> timestamps)
      throws TimeoutException {
    runMainLooperUntil(() -> {
      ImmutableList<CapturingFrameProcessor.Event> events = frameProcessor.getQueuedEvents();
      if (events.isEmpty()) {
        return false;
      }
      CapturingFrameProcessor.Event lastEvent = events.get(events.size() - 1);
      if (!(lastEvent instanceof FramesEvent)) {
        return false;
      }
      ImmutableList<AsyncFrame> lastFrames = ((FramesEvent) lastEvent).frames;
      if (lastFrames.size() != timestamps.size()) {
        return false;
      }
      for (int i = 0; i < timestamps.size(); i++) {
        if (lastFrames.get(i).frame.getContentTimeUs() != timestamps.get(i)) {
          return false;
        }
      }
      return true;
    });
  }

  private static ImmutableList<Frame> getQueuedFrames(
      CapturingFrameProcessor frameProcessor, int sequenceIndex) {
    return frameProcessor.getQueuedEvents().stream()
        .filter(event -> !(event instanceof EosEvent))
        .flatMap(event -> ((FramesEvent) event).frames.stream())
        .map(asyncFrame -> asyncFrame.frame)
        .filter(frame ->
            Objects.equals(
                frame.getMetadata().get(DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX),
                sequenceIndex))
        .collect(toImmutableList());
  }

  private static ImmutableList<ImmutableList<Long>> getTimestamps(
      ImmutableList<EditedMediaItemAssetInfo> assetInfos, boolean withEos) {
    ImmutableList.Builder<ImmutableList<Long>> contentTimesUsBuilder =
        new ImmutableList.Builder<ImmutableList<Long>>()
            .addAll(
                SequenceAssetInfo.getExpectedVideoTimestampsUs(assetInfos, /* offsetUs= */ 0)
                    .stream()
                    .map(ImmutableList::of)
                    .collect(ImmutableList.toImmutableList()));
    if (withEos) {
      contentTimesUsBuilder.add(ImmutableList.of(C.TIME_UNSET));
    }
    return contentTimesUsBuilder.build();
  }

  private static final class CustomLoadControl extends DefaultLoadControl {
    public boolean prepared;

    @Override
    public void onPrepared(PlayerId playerId) {
      prepared = true;
      super.onPrepared(playerId);
    }
  }

  private static Effects toEffects(AudioProcessor processor) {
    return new Effects(ImmutableList.of(processor), /* videoEffects= */ ImmutableList.of());
  }

  private static final class DurationTestCasesProvider extends TestParameterValuesProvider {
    @Override
    protected List<Input> provideValues(TestParameterValuesProvider.Context context) {
      return ImmutableList.of(
          TWO_AUDIO_ITEMS,
          TWO_AUDIO_ITEMS_WITH_SET_SPEED,
          AUDIO_ITEM_WITH_SET_DOUBLE_SPEED,
          AUDIO_ITEM_WITH_CLIPPED_START,
          AUDIO_ITEM_WITH_CLIPPED_START_GREATER_THAN_HALF_DURATION,
          AUDIO_ITEM_WITH_CLIPPED_END,
          AUDIO_ITEM_WITH_CLIPPED_START_AND_END,
          AUDIO_ITEM_WITH_CLIPPED_START_AND_DOUBLE_SPEED_EFFECT,
          AUDIO_ITEM_WITH_CLIPPED_START_AND_SET_DOUBLE_SPEED,
          AUDIO_ITEM_WITH_CLIPPED_END_AND_DOUBLE_SPEED_EFFECT,
          AUDIO_ITEM_WITH_CLIPPED_END_AND_SET_DOUBLE_SPEED,
          AUDIO_ITEM_WITH_CLIPPED_START_AND_END_WITH_HALF_SPEED_EFFECT,
          AUDIO_ITEM_WITH_CLIPPED_START_AND_END_WITH_SET_HALF_SPEED);
    }
  }

  private static final class Input {
    // Use a Supplier because Robolectric mocking is not configured at this point and will make
    // Android API calls crash.
    private final Supplier<Composition> composition;
    private final int expectedDurationMs;
    private final String name;

    private Input(Supplier<Composition> composition, int expectedDurationMs, String name) {
      this.composition = composition;
      this.expectedDurationMs = expectedDurationMs;
      this.name = name;
    }

    @Override
    public String toString() {
      return name;
    }
  }

  private static final class ThreadVerifyingFrameProcessor implements FrameProcessor {
    private final FrameProcessor.Listener listener;
    private final FrameWriter output;
    private final Executor listenerExecutor;
    private final AtomicReference<Looper> playbackLooper;
    private final AtomicInteger threadViolations;
    private final AtomicInteger queueCalls;
    private final AtomicInteger signalEndOfStreamCalls;
    private final AtomicInteger closeCalls;
    private final AtomicInteger onFrameProcessedCalls;
    private final AtomicInteger verifyThreadCalls;

    ThreadVerifyingFrameProcessor(
        FrameWriter output,
        Executor listenerExecutor,
        FrameProcessor.Listener listener,
        AtomicReference<Looper> playbackLooper,
        AtomicInteger threadViolations,
        AtomicInteger queueCalls,
        AtomicInteger signalEndOfStreamCalls,
        AtomicInteger closeCalls,
        AtomicInteger onFrameProcessedCalls,
        AtomicInteger verifyThreadCalls) {
      this.output = output;
      this.listenerExecutor = listenerExecutor;
      this.playbackLooper = playbackLooper;
      this.threadViolations = threadViolations;
      this.queueCalls = queueCalls;
      this.signalEndOfStreamCalls = signalEndOfStreamCalls;
      this.closeCalls = closeCalls;
      this.onFrameProcessedCalls = onFrameProcessedCalls;
      this.verifyThreadCalls = verifyThreadCalls;

      this.listener =
          new FrameProcessor.Listener() {
            @Override
            public void onWakeup() {
              verifyThread();
              listener.onWakeup();
            }

            @Override
            public void onError(VideoFrameProcessingException exception) {
              verifyThread();
              listener.onError(exception);
            }

            @Override
            public void onFrameProcessed(Frame frame, @Nullable SyncFenceWrapper onCompleteFence) {
              verifyThread();
              ThreadVerifyingFrameProcessor.this.onFrameProcessedCalls.incrementAndGet();
              listener.onFrameProcessed(frame, onCompleteFence);
            }

            private void verifyThread() {
              ThreadVerifyingFrameProcessor.this.verifyThreadCalls.incrementAndGet();
              if (Looper.myLooper() != ThreadVerifyingFrameProcessor.this.playbackLooper.get()) {
                ThreadVerifyingFrameProcessor.this.threadViolations.incrementAndGet();
              }
            }
          };
    }

    @Override
    public boolean queue(List<AsyncFrame> frames) {
      verifyThread();
      queueCalls.incrementAndGet();
      listenerExecutor.execute(() -> {
        for (AsyncFrame asyncFrame : frames) {
          listener.onFrameProcessed(asyncFrame.frame, /* onCompleteFence= */ null);
        }
      });
      return true;
    }

    @Override
    public void signalEndOfStream() {
      verifyThread();
      signalEndOfStreamCalls.incrementAndGet();
      output.signalEndOfStream();
    }

    @Override
    public void close() {
      verifyThread();
      closeCalls.incrementAndGet();
    }

    private void verifyThread() {
      verifyThreadCalls.incrementAndGet();
      if (Looper.myLooper() != playbackLooper.get()) {
        threadViolations.incrementAndGet();
      }
    }
  }

  /** An {@link AudioSink} that only allows buffers up to a set position to be consumed. */
  private static class MaxPositionAudioSink extends ForwardingAudioSink {

    private final AudioSink sink;
    private final AtomicLong maxPositionUs;

    MaxPositionAudioSink(AudioSink sink) {
      super(sink);
      this.sink = sink;
      maxPositionUs = new AtomicLong(C.TIME_UNSET);
    }

    @Override
    public boolean handleBuffer(
        ByteBuffer buffer, long presentationTimeUs, int encodedAccessUnitCount)
        throws InitializationException, WriteException {
      long maxPositionUs = this.maxPositionUs.get();
      if (maxPositionUs != C.TIME_UNSET && presentationTimeUs >= maxPositionUs) {
        return false;
      }
      return sink.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount);
    }
  }

  /** A {@link FrameTimingEvaluator} that always force releases frames. */
  private static final class AutomaticOutputFrameTimingEvaluator implements FrameTimingEvaluator {
    @Override
    public boolean shouldForceReleaseFrame(long earlyUs, long elapsedSinceLastReleaseUs) {
      return true;
    }

    @Override
    public boolean shouldDropFrame(long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
      return false;
    }

    @Override
    public boolean shouldIgnoreFrame(
        long earlyUs,
        long positionUs,
        long elapsedRealtimeUs,
        boolean isLastFrame,
        boolean treatDroppedBuffersAsSkipped) {
      return false;
    }
  }

  // TODO: b/545016809 - Consider moving this functionality into FakeClock.
  /**
   * A {@link Clock} implementation that allows manual control of the elapsed realtime, while
   * delegating other clock operations to a {@link FakeClock}.
   *
   * <p>It can operate in either manual mode or auto-advancing mode.
   *
   * <ul>
   *   <li>In manual mode, elapsed realtime only advances when explicitly requested via {@link
   *       #advanceElapsedRealtime(long)}.
   *   <li>In auto-advancing mode, elapsed realtime advances in sync with the underlying {@link
   *       FakeClock}.
   * </ul>
   */
  public static final class ManualPositionClock implements Clock {
    private final FakeClock delegate;
    private boolean isManualMode;
    private long manualElapsedRealtimeMs;
    private long delegateElapsedRealtimeAtSync;

    /**
     * Creates a new {@code ManualPositionClock} in manual mode.
     *
     * @param delegate The underlying {@link FakeClock} to delegate to.
     */
    public ManualPositionClock(FakeClock delegate) {
      this(delegate, /* isManualMode= */ true);
    }

    /**
     * Creates a new {@code ManualPositionClock}.
     *
     * @param delegate The underlying {@link FakeClock} to delegate to.
     * @param isManualMode Whether the clock should start in manual mode.
     */
    public ManualPositionClock(FakeClock delegate, boolean isManualMode) {
      this.delegate = delegate;
      this.isManualMode = isManualMode;
      this.manualElapsedRealtimeMs = delegate.elapsedRealtime();
      this.delegateElapsedRealtimeAtSync = delegate.elapsedRealtime();
    }

    @Override
    public synchronized long elapsedRealtime() {
      if (isManualMode) {
        return manualElapsedRealtimeMs;
      }
      return manualElapsedRealtimeMs + (delegate.elapsedRealtime() - delegateElapsedRealtimeAtSync);
    }

    @Override
    public synchronized long nanoTime() {
      return elapsedRealtime() * 1_000_000L;
    }

    @Override
    public long uptimeMillis() {
      return delegate.uptimeMillis();
    }

    @Override
    public long currentTimeMillis() {
      return delegate.currentTimeMillis();
    }

    @Override
    public HandlerWrapper createHandler(Looper looper, Handler.@Nullable Callback callback) {
      return delegate.createHandler(looper, callback);
    }

    @Override
    public void onThreadBlocked() {
      delegate.onThreadBlocked();
    }

    /**
     * Advances the elapsed realtime by the specified duration.
     *
     * <p>This also advances the underlying {@link FakeClock} by the same duration.
     *
     * @param timeDiffMs The duration to advance by, in milliseconds.
     */
    public synchronized void advanceElapsedRealtime(long timeDiffMs) {
      manualElapsedRealtimeMs += timeDiffMs;
      delegate.advanceTime(timeDiffMs);
    }

    /**
     * Sets whether the clock should operate in manual mode.
     *
     * <p>When switching from manual to auto-advancing mode, the current time of the delegate clock
     * is recorded to sync future time advancement.
     *
     * <p>When switching from auto-advancing to manual mode, the manual elapsed realtime is updated
     * to the current elapsed realtime.
     *
     * @param isManualMode Whether to enable manual mode.
     */
    public synchronized void setManualMode(boolean isManualMode) {
      if (this.isManualMode == isManualMode) {
        return;
      }
      if (!isManualMode) {
        delegateElapsedRealtimeAtSync = delegate.elapsedRealtime();
      } else {
        manualElapsedRealtimeMs = elapsedRealtime();
      }
      this.isManualMode = isManualMode;
    }
  }
}
