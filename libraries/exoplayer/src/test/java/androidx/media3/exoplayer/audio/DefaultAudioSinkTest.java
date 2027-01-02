/*
 * Copyright (C) 2019 The Android Open Source Project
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
package androidx.media3.exoplayer.audio;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioProfile;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.annotation.RequiresApi;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Timeline;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.AudioProcessorChain;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.ImmutableIntArray;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.AudioProfileBuilder;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowAudioSystem;
import org.robolectric.shadows.ShadowAudioTrack;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowUIModeManager;

/** Unit tests for {@link DefaultAudioSink}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class DefaultAudioSinkTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @TestParameter
  @BindFlag(Flags.FLAG_PLAY_PAUSE_AUDIO_TRACK_ON_INIT)
  private boolean playPauseAudioTrackOnInit;

  private static final long TIMEOUT_MS = 10_000;

  private static final int CHANNEL_COUNT_MONO = 1;
  private static final int CHANNEL_COUNT_STEREO = 2;
  private static final int DEFAULT_MAX_CHANNEL_COUNT = 8;
  private static final int BYTES_PER_FRAME_16_BIT = 2;
  private static final int SAMPLE_RATE_44_1 = 44100;
  private static final int TRIM_100_MS_FRAME_COUNT = 4410;
  private static final int TRIM_10_MS_FRAME_COUNT = 441;
  private static final Format STEREO_44_1_FORMAT =
      new Format.Builder()
          .setChannelCount(CHANNEL_COUNT_STEREO)
          .setSampleRate(SAMPLE_RATE_44_1)
          .build();

  private DefaultAudioSink defaultAudioSink;
  private ArrayAudioBufferSink arrayAudioBufferSink;

  private @Nullable AudioDeviceInfo hdmiDevice;
  private @Nullable AudioDeviceInfo bluetoothDevice;

  @Before
  public void setUp() {
    // For capturing output.
    arrayAudioBufferSink = new ArrayAudioBufferSink();
    TeeAudioProcessor teeAudioProcessor = new TeeAudioProcessor(arrayAudioBufferSink);
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain(teeAudioProcessor))
            .build();
  }

  @After
  public void tearDown() {
    removeBluetoothDevice();
    removeHdmiDevice();
  }

  @Test
  public void hasAudibleOutput_returnsTrue() {
    assertThat(defaultAudioSink.hasAudibleOutput()).isTrue();
  }

  @Test
  public void hasAudibleOutput_nonAudibleOutputProvider_returnsFalse() {
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(createStubAudioOutputProvider())
            .build();

    assertThat(audioSink.hasAudibleOutput()).isFalse();
  }

  @Test
  public void hasAudibleOutput_afterSetAudioOutputProvider_updatesValue() {
    checkState(defaultAudioSink.hasAudibleOutput());

    defaultAudioSink.setAudioOutputProvider(createStubAudioOutputProvider());

    assertThat(defaultAudioSink.hasAudibleOutput()).isFalse();
  }

  @Test
  public void handlesSpecializedAudioProcessorArray() {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessors(new TeeAudioProcessor[0])
            .build();
  }

  @Test
  public void configure_withDownmixingChannelMappingAndInputChannelMask_succeeds()
      throws Exception {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(6)
            .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();
    AudioSink.AudioSinkConfig config =
        new AudioSink.AudioSinkConfig.Builder(format)
            .setOutputChannelMapping(ImmutableIntArray.of(0, 1))
            .build();

    // Call succeeds without IllegalStateException from format building during downmix
    defaultAudioSink.configure(config);
  }

  @Test
  public void handlesBuffer_updatesPositionUsingAudioProcessorChain() throws Exception {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(
                new AudioProcessorChain() {
                  private final AudioProcessor[] audioProcessors =
                      new AudioProcessor[] {new TrackingAudioProcessor()};

                  @Override
                  public AudioProcessor[] getAudioProcessors() {
                    return audioProcessors;
                  }

                  @Override
                  public PlaybackParameters applyPlaybackParameters(
                      PlaybackParameters playbackParameters) {
                    return playbackParameters;
                  }

                  @Override
                  public boolean applySkipSilenceEnabled(boolean skipSilenceEnabled) {
                    return false;
                  }

                  @Override
                  public long getMediaDuration(long playoutDuration) {
                    return playoutDuration * 2;
                  }

                  @Override
                  public long getSkippedOutputFrameCount() {
                    return 441; // 0.01 seconds at 44.1 kHz
                  }
                })
            .build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();
    ShadowSystemClock.advanceBy(1, TimeUnit.SECONDS);

    long currentPositionUs = defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false);

    // Based on audio processor chain: 1 second * 2 + 0.01 seconds
    assertThat(currentPositionUs).isEqualTo(2_010_000);
  }

  @Test
  public void setOutputStreamOffset_withTimeline_updatesStreamMetadata() throws Exception {
    AtomicReference<AudioProcessor.StreamMetadata> streamMetadataReference =
        new AtomicReference<>();

    long windowPositionInFirstPeriodUs = 5_000_000;
    Timeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(windowPositionInFirstPeriodUs)
                .build());
    Object periodUid = timeline.getUidOfPeriod(0);
    MediaPeriodId mediaPeriodId = new MediaPeriodId(periodUid);

    AudioProcessor capturingProcessor =
        new BaseAudioProcessor() {
          @Override
          protected AudioProcessor.AudioFormat onConfigure(
              AudioProcessor.AudioFormat inputAudioFormat) {
            return inputAudioFormat;
          }

          @Override
          public void queueInput(ByteBuffer inputBuffer) {
            inputBuffer.position(inputBuffer.limit());
          }

          @Override
          protected void onFlush(AudioProcessor.StreamMetadata streamMetadata) {
            streamMetadataReference.set(streamMetadata);
          }
        };

    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain(capturingProcessor))
            .build();

    Format format =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(format)
            .setTimeline(timeline)
            .setMediaPeriodId(mediaPeriodId)
            .build());

    long presentationTimeUs = 10_000_000;
    long outputStreamOffsetUs = 8_000_000;
    defaultAudioSink.setOutputStreamOffsetUs(outputStreamOffsetUs);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(), presentationTimeUs, /* encodedAccessUnitCount= */ 1));

    // positionOffsetUs = presentationTimeUs - outputStreamOffsetUs + period.getPositionInWindowUs()
    // positionOffsetUs = 10s - 8s + (-5s) = -3_000_000
    assertThat(streamMetadataReference.get().positionOffsetUs).isEqualTo(-3_000_000);
  }

  @Test
  public void handlesBufferAfterReset() throws Exception {
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // After reset and re-configure we can successfully queue more input.
    defaultAudioSink.reset();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));
  }

  @Test
  public void handlesBufferAfterReset_withPlaybackSpeed() throws Exception {
    defaultAudioSink.setPlaybackParameters(new PlaybackParameters(/* speed= */ 1.5f));
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // After reset and re-configure we can successfully queue more input.
    defaultAudioSink.reset();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));
    assertThat(defaultAudioSink.getPlaybackParameters())
        .isEqualTo(new PlaybackParameters(/* speed= */ 1.5f));
  }

  @Test
  public void handlesBufferAfterReset_withFormatChange() throws Exception {
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // After reset and re-configure we can successfully queue more input.
    defaultAudioSink.reset();
    configureDefaultAudioSink(CHANNEL_COUNT_MONO);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));
  }

  @Test
  public void handlesBufferAfterReset_withFormatChangeAndPlaybackSpeed() throws Exception {
    defaultAudioSink.setPlaybackParameters(new PlaybackParameters(/* speed= */ 1.5f));
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // After reset and re-configure we can successfully queue more input.
    defaultAudioSink.reset();
    configureDefaultAudioSink(CHANNEL_COUNT_MONO);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));
    assertThat(defaultAudioSink.getPlaybackParameters())
        .isEqualTo(new PlaybackParameters(/* speed= */ 1.5f));
  }

  @Test
  public void trimsStartFrames() throws Exception {
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            (BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT)));
  }

  @Test
  public void trimsEndFrames() throws Exception {
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ 0,
        /* trimEndFrames= */ TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            (BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT)));
  }

  @Test
  public void trimsStartAndEndFrames() throws Exception {
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            (BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT - TRIM_10_MS_FRAME_COUNT)));
  }

  @Test
  public void
      setEncoderPadding_whenPipelineInitiallyInactive_activatesAndTrimsEndFramesOnGaplessTransition()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong totalBytesWritten = new AtomicLong(0);
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createByteCountingAudioOutputProvider(totalBytesWritten))
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    // Transition to next track so Track 1's endBuffer is discarded.
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 2 * C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (3 * SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void setEncoderPadding_thenFlush_resetsToInitialEncoderPadding() throws Exception {
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);

    defaultAudioSink.flush();
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(BYTES_PER_FRAME_16_BIT * CHANNEL_COUNT_STEREO * SAMPLE_RATE_44_1);
  }

  @Test
  public void setEncoderPadding_beforeHandleBufferThenFlush_resetsToInitialEncoderPadding()
      throws Exception {
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ 0);
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);

    defaultAudioSink.flush();
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT));
  }

  @Test
  public void setEncoderPadding_withPendingConfigurationThenFlush_resetsToInitialEncoderPadding()
      throws Exception {
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);

    defaultAudioSink.flush();
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(BYTES_PER_FRAME_16_BIT * CHANNEL_COUNT_STEREO * SAMPLE_RATE_44_1);
  }

  @Test
  public void setEncoderPadding_onBothCurrentAndPendingConfigurations_trimsBothTracks()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong totalBytesWritten = new AtomicLong(0);
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createByteCountingAudioOutputProvider(totalBytesWritten))
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    defaultAudioSink.setEncoderPadding(TRIM_100_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);

    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.playToEndOfStream();

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void playToEndOfStream_withSingleTrackEncoderPadding_trimsEndFrames() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong totalBytesWritten = new AtomicLong(0);
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createByteCountingAudioOutputProvider(totalBytesWritten))
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.playToEndOfStream();

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void setEncoderPadding_thenFlushThenSetEncoderPaddingAgain_trimsEndFrames()
      throws Exception {
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    defaultAudioSink.flush();

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void setEncoderPadding_thenSetAudioAttributes_preservesEncoderPadding() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong totalBytesWritten = new AtomicLong(0);
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createByteCountingAudioOutputProvider(totalBytesWritten))
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);

    defaultAudioSink.setAudioAttributes(
        new AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build());
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 2 * C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (3 * SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void setEncoderPadding_thenStalledAudioOutputReset_preservesEncoderPadding()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean isStalled = new AtomicBoolean(true);
    AtomicLong totalBytesWritten = new AtomicLong(0);
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (isStalled.get()) {
                  return false;
                }
                int remainingBefore = buffer.remaining();
                boolean result = super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
                totalBytesWritten.addAndGet(remainingBefore - buffer.remaining());
                return result;
              }

              @Override
              public boolean isStalled() {
                return isStalled.get();
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(audioOutputProvider)
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);

    // Simulate a stalled AudioOutput: the first handleBuffer queues the buffer into
    // trimmingAudioProcessor and leaves its output in trimmedOutputBuffer; the second handleBuffer
    // cannot consume the new inputBuffer while trimmedOutputBuffer is blocked, triggering
    // flush(/* resetEncoderPadding= */ false).
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    isStalled.set(false);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 2 * C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 3 * C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Config(minSdk = 33)
  @Test
  public void setOffloadDelayPadding_beforeInitializeAudioOutput_appliesPaddingOnInitialization()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> recordedDelays = new ArrayList<>();
    ArrayList<Integer> recordedPaddings = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public void setOffloadDelayPadding(int delayInFrames, int paddingInFrames) {
                recordedDelays.add(delayInFrames);
                recordedPaddings.add(paddingInFrames);
                super.setOffloadDelayPadding(delayInFrames, paddingInFrames);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_GAPLESS_SUPPORTED);
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(CHANNEL_COUNT_STEREO)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setCodecs("mp4a.40.02")
            .setEncoderDelay(312)
            .setEncoderPadding(0)
            .build();
    defaultAudioSink.setOffloadMode(
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());

    // Call setOffloadDelayPadding before handleBuffer initializes the AudioOutput.
    defaultAudioSink.setOffloadDelayPadding(/* delayInFrames= */ 312, /* paddingInFrames= */ 132);
    assertThat(
            defaultAudioSink.handleBuffer(
                ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder()),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(recordedDelays).containsExactly(312);
    assertThat(recordedPaddings).containsExactly(132);
  }

  @Config(minSdk = 33)
  @Test
  public void
      setOffloadDelayPadding_withPendingConfiguration_appliesPaddingToPendingTrackOnTransition()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> recordedDelays = new ArrayList<>();
    ArrayList<Integer> recordedPaddings = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public void setOffloadDelayPadding(int delayInFrames, int paddingInFrames) {
                recordedDelays.add(delayInFrames);
                recordedPaddings.add(paddingInFrames);
                super.setOffloadDelayPadding(delayInFrames, paddingInFrames);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_GAPLESS_SUPPORTED);
    Format format1 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(CHANNEL_COUNT_STEREO)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setCodecs("mp4a.40.02")
            .setEncoderDelay(100)
            .setEncoderPadding(0)
            .build();
    Format format2 = format1.buildUpon().setEncoderDelay(312).build();
    defaultAudioSink.setOffloadMode(
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format1).build());
    defaultAudioSink.setOffloadDelayPadding(/* delayInFrames= */ 100, /* paddingInFrames= */ 132);
    assertThat(
            defaultAudioSink.handleBuffer(
                ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder()),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // Configure Track 2 (pendingConfiguration != null) and set its offload padding before Track 2's
    // first buffer is handled.
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format2).build());
    defaultAudioSink.setOffloadDelayPadding(/* delayInFrames= */ 312, /* paddingInFrames= */ 240);
    assertThat(
            defaultAudioSink.handleBuffer(
                ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder()),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(recordedDelays).containsExactly(100, 312).inOrder();
    assertThat(recordedPaddings).containsExactly(132, 240).inOrder();
  }

  @Test
  public void
      configure_withUntrimmedPendingConfigurationUnderBackpressure_doesNotDropFirstTrackFrames()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean blockWrites = new AtomicBoolean(false);
    AtomicLong totalBytesWritten = new AtomicLong(0);
    AudioProcessor chunkingAudioProcessor =
        new BaseAudioProcessor() {
          @Override
          protected AudioProcessor.AudioFormat onConfigure(
              AudioProcessor.AudioFormat inputAudioFormat) {
            return inputAudioFormat;
          }

          @Override
          public void queueInput(ByteBuffer inputBuffer) {
            if (!inputBuffer.hasRemaining()) {
              return;
            }
            int bytesToConsume = Math.min(inputBuffer.remaining(), 4096);
            ByteBuffer output = replaceOutputBuffer(bytesToConsume);
            int originalLimit = inputBuffer.limit();
            inputBuffer.limit(inputBuffer.position() + bytesToConsume);
            output.put(inputBuffer);
            inputBuffer.limit(originalLimit);
            output.flip();
            if (inputBuffer.hasRemaining()) {
              blockWrites.set(true);
            }
          }
        };
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (blockWrites.get()) {
                  return false;
                }
                int remainingBefore = buffer.remaining();
                boolean result = super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
                totalBytesWritten.addAndGet(remainingBefore - buffer.remaining());
                return result;
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessors(new AudioProcessor[] {chunkingAudioProcessor})
            .setAudioOutputProvider(audioOutputProvider)
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    defaultAudioSink.setEncoderPadding(TRIM_100_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // Configure Track 2 with 0 trim frames while Track 1 still has unconsumed bytes in
    // trimmedOutputBuffer due to backpressure.
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    ByteBuffer secondTrackBuffer = create1Sec44100HzSilenceBuffer();
    assertThat(
            defaultAudioSink.handleBuffer(
                secondTrackBuffer,
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isFalse();
    blockWrites.set(false);
    while (!defaultAudioSink.handleBuffer(
        secondTrackBuffer,
        /* presentationTimeUs= */ C.MICROS_PER_SECOND,
        /* encodedAccessUnitCount= */ 1)) {
      blockWrites.set(false);
    }

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT));
  }

  @Test
  public void setEncoderPadding_loweredToZeroMidStreamWithChunkingProcessor_writesAllFrames()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong totalBytesWritten = new AtomicLong(0);
    AudioProcessor chunkingAudioProcessor =
        new BaseAudioProcessor() {
          @Override
          protected AudioProcessor.AudioFormat onConfigure(
              AudioProcessor.AudioFormat inputAudioFormat) {
            return inputAudioFormat;
          }

          @Override
          public void queueInput(ByteBuffer inputBuffer) {
            if (!inputBuffer.hasRemaining()) {
              return;
            }
            int bytesToConsume = Math.min(inputBuffer.remaining(), 4096);
            ByteBuffer output = replaceOutputBuffer(bytesToConsume);
            int originalLimit = inputBuffer.limit();
            inputBuffer.limit(inputBuffer.position() + bytesToConsume);
            output.put(inputBuffer);
            inputBuffer.limit(originalLimit);
            output.flip();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessors(new AudioProcessor[] {chunkingAudioProcessor})
            .setAudioOutputProvider(createByteCountingAudioOutputProvider(totalBytesWritten))
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ 0,
        /* trimEndFrames= */ TRIM_100_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    defaultAudioSink.setEncoderPadding(0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(totalBytesWritten.get())
        .isEqualTo(BYTES_PER_FRAME_16_BIT * CHANNEL_COUNT_STEREO * 2 * SAMPLE_RATE_44_1);
  }

  @Test
  public void
      setEncoderPadding_withPendingConfigurationAndNonReusableAudioOutput_trimsPendingTrack()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong positionUs = new AtomicLong(0);
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public long getPositionUs() {
                return positionUs.get();
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessors(new AudioProcessor[] {new TeeAudioProcessor(arrayAudioBufferSink)})
            .setAudioOutputProvider(audioOutputProvider)
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    positionUs.set(C.MICROS_PER_SECOND);

    // Configure Track 2 with mono channel count so AudioOutput cannot be reused and handleBuffer
    // flushes the sink during transition.
    configureDefaultAudioSink(CHANNEL_COUNT_MONO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    ByteBuffer monoBuffer =
        ByteBuffer.allocateDirect(SAMPLE_RATE_44_1 * BYTES_PER_FRAME_16_BIT * CHANNEL_COUNT_MONO)
            .order(ByteOrder.nativeOrder());
    assertThat(
            defaultAudioSink.handleBuffer(
                monoBuffer,
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_MONO
                * (SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      setEncoderPadding_midStreamWhenInitiallyUntrimmed_doesNotFlushOrResetAudioProcessorChain()
          throws Exception {
    TrackingAudioProcessor trackingProcessor = new TrackingAudioProcessor();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessors(
                new AudioProcessor[] {
                  trackingProcessor, new TeeAudioProcessor(arrayAudioBufferSink)
                })
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(trackingProcessor.configureCount).isEqualTo(1);
    assertThat(trackingProcessor.flushCount).isEqualTo(1);
    assertThat(trackingProcessor.resetCount).isEqualTo(0);

    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(trackingProcessor.configureCount).isEqualTo(1);
    assertThat(trackingProcessor.flushCount).isEqualTo(1);
    assertThat(trackingProcessor.resetCount).isEqualTo(0);
    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      setEncoderPadding_midStreamWhenInitiallyTrimmed_doesNotFlushOrResetAudioProcessorChain()
          throws Exception {
    TrackingAudioProcessor trackingProcessor = new TrackingAudioProcessor();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessors(
                new AudioProcessor[] {
                  trackingProcessor, new TeeAudioProcessor(arrayAudioBufferSink)
                })
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ 0);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(trackingProcessor.configureCount).isEqualTo(1);
    assertThat(trackingProcessor.flushCount).isEqualTo(1);
    assertThat(trackingProcessor.resetCount).isEqualTo(0);

    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(trackingProcessor.configureCount).isEqualTo(1);
    assertThat(trackingProcessor.flushCount).isEqualTo(1);
    assertThat(trackingProcessor.resetCount).isEqualTo(0);
    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      setEncoderPadding_beforeHandleBuffer_flushesAudioProcessorChainOnlyOnceOnInitialization()
          throws Exception {
    TrackingAudioProcessor trackingProcessor = new TrackingAudioProcessor();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessors(
                new AudioProcessor[] {
                  trackingProcessor, new TeeAudioProcessor(arrayAudioBufferSink)
                })
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);

    defaultAudioSink.setEncoderPadding(TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(trackingProcessor.configureCount).isEqualTo(1);
    assertThat(trackingProcessor.flushCount).isEqualTo(1);
    assertThat(trackingProcessor.resetCount).isEqualTo(0);
    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (SAMPLE_RATE_44_1 - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      configure_withEncoderPaddingKnownUpfront_flushesAudioProcessorChainOnlyOnceOnInitialization()
          throws Exception {
    TrackingAudioProcessor trackingProcessor = new TrackingAudioProcessor();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessors(
                new AudioProcessor[] {
                  trackingProcessor, new TeeAudioProcessor(arrayAudioBufferSink)
                })
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ TRIM_10_MS_FRAME_COUNT);

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(trackingProcessor.configureCount).isEqualTo(1);
    assertThat(trackingProcessor.flushCount).isEqualTo(1);
    assertThat(trackingProcessor.resetCount).isEqualTo(0);
    assertThat(arrayAudioBufferSink.output)
        .hasLength(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      setPlaybackParameters_midStreamWithTrimmingActive_drainsAndFlushesWithoutRetrimmingStart()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    TrackingAudioProcessor trackingProcessor = new TrackingAudioProcessor();
    AtomicLong totalBytesWritten = new AtomicLong();
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessors(new AudioProcessor[] {trackingProcessor})
            .setAudioOutputProvider(createByteCountingAudioOutputProvider(totalBytesWritten))
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(trackingProcessor.flushCount).isEqualTo(1);

    // Trigger a mid-stream drain and flush via setPlaybackParameters.
    defaultAudioSink.setPlaybackParameters(PlaybackParameters.DEFAULT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.playToEndOfStream();

    assertThat(trackingProcessor.flushCount).isEqualTo(2);
    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      setPlaybackParameters_midStreamWithOnlyTrimmingActive_drainsAndFlushesWithoutRetrimmingStart()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong totalBytesWritten = new AtomicLong();
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(createByteCountingAudioOutputProvider(totalBytesWritten))
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // Trigger a mid-stream drain and flush via setPlaybackParameters while
    // audioProcessingPipeline.isOperational() is false.
    defaultAudioSink.setPlaybackParameters(PlaybackParameters.DEFAULT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.playToEndOfStream();

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      setPlaybackParameters_midStreamWithUnconsumedTrimmedBytesUnderBackpressure_doesNotDropFrames()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean pauseAfterChunk = new AtomicBoolean(true);
    AtomicBoolean blockWrites = new AtomicBoolean(false);
    AtomicLong totalBytesWritten = new AtomicLong(0);
    AudioProcessor chunkingAudioProcessor =
        new BaseAudioProcessor() {
          @Override
          protected AudioProcessor.AudioFormat onConfigure(
              AudioProcessor.AudioFormat inputAudioFormat) {
            return inputAudioFormat;
          }

          @Override
          public void queueInput(ByteBuffer inputBuffer) {
            if (!inputBuffer.hasRemaining()) {
              return;
            }
            int bytesToConsume = Math.min(inputBuffer.remaining(), 4096);
            ByteBuffer output = replaceOutputBuffer(bytesToConsume);
            int originalLimit = inputBuffer.limit();
            inputBuffer.limit(inputBuffer.position() + bytesToConsume);
            output.put(inputBuffer);
            inputBuffer.limit(originalLimit);
            output.flip();
            if (pauseAfterChunk.get() && inputBuffer.hasRemaining()) {
              blockWrites.set(true);
            }
          }
        };
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (blockWrites.get()) {
                  return false;
                }
                int remainingBefore = buffer.remaining();
                boolean result = super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
                totalBytesWritten.addAndGet(remainingBefore - buffer.remaining());
                return result;
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessors(new AudioProcessor[] {chunkingAudioProcessor})
            .setAudioOutputProvider(audioOutputProvider)
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ TRIM_100_MS_FRAME_COUNT,
        /* trimEndFrames= */ TRIM_10_MS_FRAME_COUNT);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // Trigger a mid-stream pipeline drain and flush while trimmedOutputBuffer still has unconsumed
    // bytes from the first buffer due to backpressure.
    defaultAudioSink.setPlaybackParameters(PlaybackParameters.DEFAULT);
    ByteBuffer secondBuffer = create1Sec44100HzSilenceBuffer();
    assertThat(
            defaultAudioSink.handleBuffer(
                secondBuffer,
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isFalse();
    pauseAfterChunk.set(false);
    blockWrites.set(false);
    assertThat(
            defaultAudioSink.handleBuffer(
                secondBuffer,
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    defaultAudioSink.playToEndOfStream();

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT - TRIM_10_MS_FRAME_COUNT));
  }

  @Test
  public void
      configure_withUntrimmedPendingConfigAndOnlyTrimmingUnderBackpressure_doesNotDropFrames()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean blockWrites = new AtomicBoolean(false);
    AtomicLong totalBytesWritten = new AtomicLong(0);
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (blockWrites.get()) {
                  return false;
                }
                int bytesToWrite = Math.min(buffer.remaining(), 4096);
                int originalLimit = buffer.limit();
                buffer.limit(buffer.position() + bytesToWrite);
                boolean result = super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
                buffer.limit(originalLimit);
                totalBytesWritten.addAndGet(bytesToWrite);
                if (buffer.hasRemaining()) {
                  blockWrites.set(true);
                  return false;
                }
                return result;
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO,
        /* trimStartFrames= */ 0,
        /* trimEndFrames= */ TRIM_100_MS_FRAME_COUNT);
    ByteBuffer firstTrackBuffer = create1Sec44100HzSilenceBuffer();
    assertThat(
            defaultAudioSink.handleBuffer(
                firstTrackBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // Configure Track 2 with 0 trim frames while Track 1 still has unconsumed bytes in
    // trimmedOutputBuffer due to AudioOutput backpressure on the trimmer-only path.
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    ByteBuffer secondTrackBuffer = create1Sec44100HzSilenceBuffer();
    assertThat(
            defaultAudioSink.handleBuffer(
                secondTrackBuffer,
                /* presentationTimeUs= */ C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isFalse();
    while (!defaultAudioSink.handleBuffer(
        secondTrackBuffer,
        /* presentationTimeUs= */ C.MICROS_PER_SECOND,
        /* encodedAccessUnitCount= */ 1)) {
      blockWrites.set(false);
    }

    assertThat(totalBytesWritten.get())
        .isEqualTo(
            BYTES_PER_FRAME_16_BIT
                * CHANNEL_COUNT_STEREO
                * (2 * SAMPLE_RATE_44_1 - TRIM_100_MS_FRAME_COUNT));
  }

  @Test
  public void getCurrentPosition_returnsPositionFromFirstBuffer() throws Exception {
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 5 * C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(5 * C.MICROS_PER_SECOND);

    defaultAudioSink.reset();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 8 * C.MICROS_PER_SECOND,
            /* encodedAccessUnitCount= */ 1));
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(8 * C.MICROS_PER_SECOND);
  }

  @Test
  public void getCurrentPositionUs_withSkipSilenceEnabled_doesNotIncludeBufferedSilenceUntilPlayed()
      throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createPositionControllingAudioOutputProvider(playoutPositionUs))
            .build();
    defaultAudioSink.setListener(mockListener);
    defaultAudioSink.setSkipSilenceEnabled(true);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    ByteBuffer silenceBuffer = create1Sec44100HzSilenceBuffer();
    ByteBuffer secondNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstNoisyBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            silenceBuffer, /* presentationTimeUs= */ 200_000, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondNoisyBuffer,
            /* presentationTimeUs= */ 1_200_000,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    // Advance playout to 150ms (still within the first 200ms noisy buffer). The buffered skipped
    // silence must not be added to the position or reported yet.
    playoutPositionUs.set(150_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false)).isEqualTo(150_000);
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockListener, never()).onSilenceSkipped();

    // Advance playout to 500ms (past the 200ms noisy buffer and 280ms shortened silence, 20ms into
    // the second 200ms noisy buffer). Now all 720ms of skipped silence is included.
    playoutPositionUs.set(500_000);
    long positionAfterSilenceUs = defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false);
    assertThat(positionAfterSilenceUs).isEqualTo(1_220_000);
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockListener).onSilenceSkipped();

    // Advance playout to the end of all written audio.
    playoutPositionUs.set(1_000_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(1_400_000);
  }

  @Test
  public void
      getCurrentPositionUs_withSkipSilenceEnabledAndMidStreamParameterChange_correctlyCountsSkippedSilence()
          throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    // DefaultAudioProcessorChain uses a default SilenceSkippingAudioProcessor
    // (minimumSilenceDurationUs = 100ms, silenceRetentionRatio = 0.2), which splits a 1000ms
    // silence buffer into:
    // - Kept (shortened) silence: 100ms + 0.2 * (1000ms - 100ms) = 280ms
    // - Skipped (dropped) silence: 1000ms - 280ms = 720ms
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createPositionControllingAudioOutputProvider(playoutPositionUs))
            .build();
    defaultAudioSink.setListener(mockListener);
    defaultAudioSink.setSkipSilenceEnabled(true);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    ByteBuffer firstSilenceBuffer = create1Sec44100HzSilenceBuffer();
    ByteBuffer secondNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstNoisyBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstSilenceBuffer,
            /* presentationTimeUs= */ 200_000,
            /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondNoisyBuffer,
            /* presentationTimeUs= */ 1_200_000,
            /* encodedAccessUnitCount= */ 1));

    // Trigger a mid-stream parameter change at media time 1_400_000us (playout position 680_000us:
    // 200ms noise + 280ms shortened silence + 200ms noise), followed by another 1s silence buffer
    // and 200ms noisy buffer.
    defaultAudioSink.setPlaybackParameters(PlaybackParameters.DEFAULT);
    ByteBuffer secondSilenceBuffer = create1Sec44100HzSilenceBuffer();
    ByteBuffer thirdNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondSilenceBuffer,
            /* presentationTimeUs= */ 1_400_000,
            /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            thirdNoisyBuffer,
            /* presentationTimeUs= */ 2_400_000,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    // Playout at 150ms (before the first silence): no skipped silence included yet.
    playoutPositionUs.set(150_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false)).isEqualTo(150_000);

    // Playout at 500ms (past the first shortened silence at 480ms, still before the 680ms
    // parameter change checkpoint): includes the first 720ms of skipped silence.
    playoutPositionUs.set(500_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(1_220_000);
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockListener).onSilenceSkipped();

    // Playout at 700ms (20ms past the 680ms parameter change checkpoint whose mediaTimeUs is
    // 1_400_000us, before the second silence is skipped): must not double-count the first 720ms of
    // skipped silence.
    playoutPositionUs.set(700_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(1_420_000);

    // Playout at 1_000ms (past the second shortened silence at 960ms, 40ms into the third noisy
    // buffer): includes only the second 720ms of skipped silence since the 680ms checkpoint.
    playoutPositionUs.set(1_000_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(2_440_000);
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockListener, times(2)).onSilenceSkipped();
  }

  @Test
  public void flush_withSkipSilenceEnabled_resetsPendingSilenceSkippingCheckpoints()
      throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createPositionControllingAudioOutputProvider(playoutPositionUs))
            .build();
    defaultAudioSink.setListener(mockListener);
    defaultAudioSink.setSkipSilenceEnabled(true);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    ByteBuffer silenceBuffer = create1Sec44100HzSilenceBuffer();
    ByteBuffer secondNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstNoisyBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            silenceBuffer, /* presentationTimeUs= */ 200_000, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondNoisyBuffer,
            /* presentationTimeUs= */ 1_200_000,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();
    playoutPositionUs.set(150_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false)).isEqualTo(150_000);

    // Flush while the skipped silence checkpoint is queued ahead of the 150ms playout position.
    defaultAudioSink.flush();
    playoutPositionUs.set(0);
    ByteBuffer resumedNoisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 600);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            resumedNoisyBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();
    playoutPositionUs.set(500_000);

    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false)).isEqualTo(500_000);
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockListener, never()).onSilenceSkipped();
  }

  @Test
  public void
      getCurrentPositionUs_withSkipSilenceEnabledAndBackpressureAtEndOfStream_includesTrailingSkippedSilence()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicLong playoutPositionUs = new AtomicLong();
    AtomicBoolean blockWrites = new AtomicBoolean();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (blockWrites.get()) {
                  return false;
                }
                return super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
              }

              @Override
              public long getPositionUs() {
                return playoutPositionUs.get();
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(audioOutputProvider)
            .build();
    defaultAudioSink.setListener(mockListener);
    defaultAudioSink.setSkipSilenceEnabled(true);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer noisyBuffer = create44100HzNoiseBuffer(/* durationMs= */ 200);
    // Use 480ms of silence: 280ms is skipped during handleBuffer() (below the 300ms reporting
    // threshold), and the trailing 30ms stays buffered until queueEndOfStream() is called during
    // playToEndOfStream() (skipping another ~24ms to cross the 300ms reporting threshold).
    ByteBuffer silenceBuffer =
        ByteBuffer.allocateDirect(
                (SAMPLE_RATE_44_1 * 480 / 1000) * CHANNEL_COUNT_STEREO * BYTES_PER_FRAME_16_BIT)
            .order(ByteOrder.nativeOrder());
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            noisyBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            silenceBuffer, /* presentationTimeUs= */ 200_000, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    // First playToEndOfStream() queues EOS on the pipeline (which skips frames from the trailing
    // 30ms of silence and outputs the final fade-in chunk) and hits write backpressure.
    blockWrites.set(true);
    defaultAudioSink.playToEndOfStream();
    // Second playToEndOfStream() finishes draining the pending outputBuffer and ends the pipeline.
    blockWrites.set(false);
    defaultAudioSink.playToEndOfStream();

    playoutPositionUs.set(500_000);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ true)).isEqualTo(679_999);
    ShadowSystemClock.advanceBy(Duration.ofMillis(100));
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockListener).onSilenceSkipped();
  }

  @Test
  public void getCurrentPositionUs_backwardsDiscontinuity_notifiesAtPlayout() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer secondBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondBuffer, /* presentationTimeUs= */ 3_000_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    verify(mockListener).onAudioSinkError(any(AudioSink.UnexpectedDiscontinuityException.class));
    verify(mockListener, never()).onPositionDiscontinuity();
    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
    playoutPositionUs.set(1_000_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(3_000_000L);
    verify(mockListener).onPositionDiscontinuity();
    playoutPositionUs.set(1_500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(3_500_000L);
    verify(mockListener).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_explicitDiscontinuity_notifiesAtPlayout() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer secondBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.handleDiscontinuity();
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondBuffer, /* presentationTimeUs= */ 10_900_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    verify(mockListener, never()).onAudioSinkError(any());
    verify(mockListener, never()).onPositionDiscontinuity();
    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
    playoutPositionUs.set(1_000_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_900_000L);
    verify(mockListener).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_explicitDiscontinuityZeroDelta_noNotify() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer secondBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.handleDiscontinuity();
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondBuffer, /* presentationTimeUs= */ 11_000_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    playoutPositionUs.set(1_000_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(11_000_000L);
    playoutPositionUs.set(1_500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(11_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_flushedBeforeDiscontinuityPlayout_noNotify() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer discontinuousBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer postFlushBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1500);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            discontinuousBuffer,
            /* presentationTimeUs= */ 3_000_000L,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();
    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    defaultAudioSink.flush();
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            postFlushBuffer,
            /* presentationTimeUs= */ 20_000_000L,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    playoutPositionUs.set(1_200_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(21_200_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_discontinuityWithConfigReuse_notifiesOnce() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer secondBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondBuffer, /* presentationTimeUs= */ 3_000_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
    playoutPositionUs.set(1_000_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(3_000_000L);
    verify(mockListener).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_discontinuityThenSpeedChange_notifiesOnce() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer discontinuousBuffer = create44100HzNoiseBuffer(/* durationMs= */ 500);
    ByteBuffer thirdBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            discontinuousBuffer,
            /* presentationTimeUs= */ 3_000_000L,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2f));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            thirdBuffer, /* presentationTimeUs= */ 3_500_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
    playoutPositionUs.set(1_750_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(4_000_000L);
    verify(mockListener).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_multipleDiscontinuities_notifiesAtEach() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer secondBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer thirdBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondBuffer, /* presentationTimeUs= */ 3_000_000L, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            thirdBuffer, /* presentationTimeUs= */ 1_000_000L, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
    playoutPositionUs.set(1_000_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(3_000_000L);
    verify(mockListener).onPositionDiscontinuity();
    playoutPositionUs.set(2_000_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(1_000_000L);
    verify(mockListener, times(2)).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_reconfigureBeforeDiscontinuity_notifies() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer discontinuousBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer postReconfigureBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            discontinuousBuffer,
            /* presentationTimeUs= */ 3_000_000L,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();
    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
    defaultAudioSink.setAudioAttributes(
        new AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build());
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            postReconfigureBuffer,
            /* presentationTimeUs= */ 4_000_000L,
            /* encodedAccessUnitCount= */ 1));

    verify(mockListener, never()).onPositionDiscontinuity();
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(4_000_000L);
    verify(mockListener).onPositionDiscontinuity();
    playoutPositionUs.set(250_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(4_250_000L);
    verify(mockListener).onPositionDiscontinuity();
  }

  @Test
  public void getCurrentPositionUs_flushAfterReconfigure_noNotify() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    setUpPositionControlledAudioSink(playoutPositionUs, mockListener);
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    ByteBuffer firstBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer discontinuousBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1000);
    ByteBuffer postFlushBuffer = create44100HzNoiseBuffer(/* durationMs= */ 1500);

    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 10_000_000L, /* encodedAccessUnitCount= */ 1));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            discontinuousBuffer,
            /* presentationTimeUs= */ 3_000_000L,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();
    playoutPositionUs.set(500_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(10_500_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
    defaultAudioSink.setAudioAttributes(
        new AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build());
    defaultAudioSink.flush();
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            postFlushBuffer,
            /* presentationTimeUs= */ 20_000_000L,
            /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();

    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(20_000_000L);
    playoutPositionUs.set(1_200_000L);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false))
        .isEqualTo(21_200_000L);
    verify(mockListener, never()).onPositionDiscontinuity();
  }

  @Test
  public void getFormatSupport_pcm16BitFloatOutputDisabled_supportedDirectly() {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    Format floatFormat =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();

    assertThat(defaultAudioSink.getFormatSupport(floatFormat))
        .isEqualTo(SINK_FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_pcm16BitFloatOutputEnabled_supportedDirectly() {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setEnableFloatOutput(true)
            .build();
    Format floatFormat =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();

    assertThat(defaultAudioSink.getFormatSupport(floatFormat))
        .isEqualTo(SINK_FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_pcm24BitFloatOutputDisabled_supportedWithTranscoding() {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    Format floatFormat =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build();

    assertThat(defaultAudioSink.getFormatSupport(floatFormat))
        .isEqualTo(SINK_FORMAT_SUPPORTED_WITH_TRANSCODING);
  }

  @Test
  public void getFormatSupport_pcm24BitFloatOutputEnabled_supportedDirectly() {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setEnableFloatOutput(true)
            .build();
    Format floatFormat =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build();

    assertThat(defaultAudioSink.getFormatSupport(floatFormat))
        .isEqualTo(SINK_FORMAT_SUPPORTED_WITH_TRANSCODING);
  }

  @Test
  public void getFormatSupport_floatPcmFloatOutputDisabled_supportedWithTranscoding() {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    Format floatFormat =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build();

    assertThat(defaultAudioSink.getFormatSupport(floatFormat))
        .isEqualTo(SINK_FORMAT_SUPPORTED_WITH_TRANSCODING);
  }

  @Test
  public void getFormatSupport_floatPcmFloatOutputEnabled_supportedDirectly() {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setEnableFloatOutput(true)
            .build();
    Format floatFormat =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build();

    assertThat(defaultAudioSink.getFormatSupport(floatFormat))
        .isEqualTo(SINK_FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated builder methods.
  public void audioSinkWithAacAudioCapabilitiesWithoutOffload_doesNotSupportAac() {
    DefaultAudioSink defaultAudioSink =
        new DefaultAudioSink.Builder()
            .setAudioCapabilities(new AudioCapabilities(new int[] {C.ENCODING_AAC_LC}, 2))
            .build();
    Format aacLcFormat =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs("mp4a.40.2")
            .build();

    assertThat(MimeTypes.getEncoding(checkNotNull(aacLcFormat.sampleMimeType), aacLcFormat.codecs))
        .isEqualTo(C.ENCODING_AAC_LC);
    assertThat(defaultAudioSink.supportsFormat(aacLcFormat)).isFalse();
  }

  @Test
  public void audioSinkWithNonNullContext_audioCapabilitiesObtainedFromContext() {
    // Set UI mode to TV.
    getShadowUiModeManager().setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION);
    addHdmiDevice();

    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();

    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isTrue();
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated builder methods.
  public void audioSinkWithNullContext_audioCapabilitiesObtainedFromBuilder() {
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder()
            .setAudioCapabilities(
                new AudioCapabilities(
                    new int[] {MimeTypes.getEncoding(MimeTypes.AUDIO_DTS_HD, /* codec= */ null)},
                    DEFAULT_MAX_CHANNEL_COUNT))
            .build();

    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isTrue();
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated builder methods.
  public void audioSinkWithNullContext_createdAndAccessedOnDifferentThreads_doesNotThrow()
      throws Exception {
    HandlerThread backgroundThread1 = new HandlerThread("thread1");
    HandlerThread backgroundThread2 = new HandlerThread("thread2");
    backgroundThread1.start();
    backgroundThread2.start();
    Handler backgroundHandler1 = new Handler(backgroundThread1.getLooper());
    Handler backgroundHandler2 = new Handler(backgroundThread2.getLooper());
    AtomicReference<Throwable> uncaughtBackgroundException = new AtomicReference<>();
    backgroundThread1.setUncaughtExceptionHandler(
        (thread, exception) -> uncaughtBackgroundException.set(exception));
    backgroundThread2.setUncaughtExceptionHandler(
        (thread, exception) -> uncaughtBackgroundException.set(exception));
    AtomicReference<DefaultAudioSink> audioSinkRef = new AtomicReference<>();
    ByteBuffer testBuffer = create1Sec44100HzSilenceBuffer();
    CountDownLatch sinkCreatedLatch = new CountDownLatch(1);
    CountDownLatch positionObtainedLatch = new CountDownLatch(1);
    CountDownLatch releaseTriggeredLatch = new CountDownLatch(1);

    // The test thread is the expected usage thread. Create audio sink on a background thread.
    backgroundHandler1.post(() -> {
      audioSinkRef.set(new DefaultAudioSink.Builder().build());
      sinkCreatedLatch.countDown();
    });
    checkState(sinkCreatedLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
    AudioSink audioSink = audioSinkRef.get();
    // Start a playback from the usage thread.
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(CHANNEL_COUNT_STEREO)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();
    audioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());
    retryUntilTrue(() ->
        audioSink.handleBuffer(
            testBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));
    audioSink.play();
    // Attempt to access current position from another thread.
    ShadowSystemClock.advanceBy(1000, TimeUnit.MILLISECONDS);
    backgroundHandler2.post(() -> {
      long unused = audioSink.getCurrentPositionUs(/* sourceEnded= */ false);
      positionObtainedLatch.countDown();
    });
    checkState(positionObtainedLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
    // Flush and release sink from the another thread.
    backgroundHandler2.post(() -> {
      audioSink.flush();
      audioSink.release();
      releaseTriggeredLatch.countDown();
    });
    checkState(releaseTriggeredLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
    // Wait for any uncontrolled pending background operations to run.
    Thread.sleep(100);

    backgroundThread1.quit();
    backgroundThread2.quit();
    assertThat(uncaughtBackgroundException.get()).isNull();
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated builder methods.
  public void audioSinkWithNullContext_audioCapabilitiesObtainedFromBuilder_defaultCapabilities() {
    DefaultAudioSink audioSink = new DefaultAudioSink.Builder().build();

    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isFalse();
  }

  @Test
  public void bluetoothDeviceAddedAndRemoved_audioCapabilitiesUpdated() {
    // Set UI mode to TV.
    getShadowUiModeManager().setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION);
    // Initially setup the audio sink with HDMI device connected.
    addHdmiDevice();
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isTrue();

    // Add a bluetooth device.
    addBluetoothDevice();
    // When the bluetooth device is connected, the audio sink should change to the default PCM
    // capabilities, thus the surrounded format shouldn't be reported to support.
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isFalse();

    // Remove the bluetooth device.
    removeBluetoothDevice();
    // When the bluetooth device is disconnected, the audio sink should change to the capabilities
    // reported by the HDMI device, as that device is still connected.
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isTrue();
  }

  @Test
  public void hdmiDeviceAddedAndRemoved_audioCapabilitiesUpdated() {
    // Set UI mode to TV.
    getShadowUiModeManager().setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION);
    // Initially setup the audio sink.
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isFalse();

    // Add an HDMI device.
    addHdmiDevice();
    // When the HDMI device is connected, the audio sink should change to the capabilities reported
    // by the HDMI device.
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isTrue();

    // Remove the HDMI device.
    removeHdmiDevice();
    // When the HDMI device is disconnected, the audio sink should change to the default PCM
    // capabilities. We are verifying the surround format reported by the HDMI device before is no
    // longer supported.
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isFalse();
  }

  // TODO: b/320191198 - Disable the test for API 33, as the
  // ShadowAudioManager.getDirectProfilesForAttributes(AudioAttributes) hasn't really considered
  // the AudioAttributes yet.
  @Test
  @Config(minSdk = 29, maxSdk = 32)
  public void setAudioAttributes_audioCapabilitiesUpdated() {
    Context context = ApplicationProvider.getApplicationContext();
    getShadowUiModeManager().setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION);
    ShadowAudioTrack.addDirectPlaybackSupport(
        new AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_E_AC3_JOC)
            .setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build(),
        new android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .build());
    DefaultAudioSink audioSink = new DefaultAudioSink.Builder(context).build();
    Format expectedFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .build();
    AudioAttributes expectedAttributes =
        new AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build();
    AudioAttributes otherAttributes =
        new AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build();

    // Format supported with right attributes.
    audioSink.setAudioAttributes(expectedAttributes);
    assertThat(audioSink.supportsFormat(expectedFormat)).isTrue();
    // Format unsupported with other attributes.
    audioSink.setAudioAttributes(otherAttributes);
    assertThat(audioSink.supportsFormat(expectedFormat)).isFalse();
  }

  // Adding the permission to the test AndroidManifest.xml doesn't work to appease lint. The
  // deprecated sendStickyBroadcast is needed to simulate the sticky HDMI audio plug broadcast.
  @SuppressWarnings({"deprecation", "StickyBroadcast", "MissingPermission"})
  @Test
  @Config(maxSdk = 32)
  public void setPreferredDevice_audioCapabilitiesUpdated() {
    // Initially setup the audio sink with Bluetooth and HDMI device connected.
    AudioDeviceInfo hdmiDevice =
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_HDMI).build();
    AudioDeviceInfo bluetoothDevice =
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build();
    getShadowAudioManager().setOutputDevices(ImmutableList.of(hdmiDevice, bluetoothDevice));
    Intent intent = new Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG);
    intent.putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 1);
    intent.putExtra(
        AudioManager.EXTRA_ENCODINGS,
        new int[] {MimeTypes.getEncoding(MimeTypes.AUDIO_DTS_HD, /* codec= */ null)});
    intent.putExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, DEFAULT_MAX_CHANNEL_COUNT);
    ApplicationProvider.getApplicationContext().sendStickyBroadcast(intent);
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    // Verify that surround sound is not supported assuming that Bluetooth is used.
    Format surroundFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
            .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
            .build();
    assertThat(audioSink.supportsFormat(surroundFormat)).isFalse();

    // Set the preferred device to HDMI and assert that the surround sound is now supported.
    audioSink.setPreferredDevice(hdmiDevice);

    assertThat(audioSink.supportsFormat(surroundFormat)).isTrue();
  }

  // Adding the permission to the test AndroidManifest.xml doesn't work to appease lint. The
  // deprecated sendStickyBroadcast is needed to simulate the sticky HDMI audio plug broadcast.
  @SuppressWarnings({"deprecation", "StickyBroadcast", "MissingPermission"})
  @Test
  @Config(maxSdk = 32)
  public void onRoutingChanged_onActiveAudioTrack_audioCapabilitiesUpdated() throws Exception {
    // Initially setup the audio sink with Bluetooth and HDMI device connected.
    AudioDeviceInfo hdmiDevice =
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_HDMI).build();
    AudioDeviceInfo bluetoothDevice =
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build();
    getShadowAudioManager().setOutputDevices(ImmutableList.of(hdmiDevice, bluetoothDevice));
    Intent intent = new Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG);
    intent.putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 1);
    intent.putExtra(
        AudioManager.EXTRA_ENCODINGS,
        new int[] {MimeTypes.getEncoding(MimeTypes.AUDIO_DTS_HD, /* codec= */ null)});
    intent.putExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, DEFAULT_MAX_CHANNEL_COUNT);
    ApplicationProvider.getApplicationContext().sendStickyBroadcast(intent);
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    // Routing changes are only expected to work on active audio tracks.
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    audioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());
    ByteBuffer silenceBuffer =
        ByteBuffer.allocateDirect(/* sample rate * bit depth * channels */ 44100 * 2 * 2)
            .order(ByteOrder.nativeOrder());
    audioSink.handleBuffer(
        silenceBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1);
    // Verify that surround sound is not supported assuming that Bluetooth is used.
    Format surroundFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
            .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
            .build();
    assertThat(audioSink.supportsFormat(surroundFormat)).isFalse();

    // Changed the routing to HDMI and assert that the surround sound is now supported.
    ShadowAudioTrack.setRoutedDevice(hdmiDevice);

    runMainLooperUntil(() -> audioSink.supportsFormat(surroundFormat));
  }

  @Test
  public void afterRelease_bluetoothDeviceAdded_audioCapabilitiesShouldNotBeUpdated() {
    // Set UI mode to TV.
    getShadowUiModeManager().setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION);
    // Initially setup the audio sink with HDMI device connected.
    addHdmiDevice();
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isTrue();

    audioSink.release();
    // Add a bluetooth device after release.
    addBluetoothDevice();

    // The audio sink should not change its capabilities.
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isTrue();
  }

  @Test
  public void afterRelease_hdmiDeviceAdded_audioCapabilitiesShouldNotBeUpdated() {
    // Set UI mode to TV.
    getShadowUiModeManager().setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION);
    // Initially setup the audio sink.
    DefaultAudioSink audioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build();
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isFalse();

    audioSink.release();
    // Add an HDMI device after release.
    addHdmiDevice();

    // The audio sink should not change its capabilities.
    assertThat(
            audioSink.supportsFormat(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                    .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
                    .build()))
        .isFalse();
  }

  @Test
  public void configure_withTimelineAndMediaPeriodId_passesMetadataToAudioProcessor()
      throws Exception {
    Timeline timeline = new FakeTimeline();
    Object periodUid = timeline.getUidOfPeriod(/* periodIndex= */ 0);
    MediaPeriodId mediaPeriodId = new MediaPeriodId(periodUid);
    AtomicReference<AudioProcessor.StreamMetadata> capturedMetadata = new AtomicReference<>();
    @SuppressWarnings("SameNameButDifferent") // Using Media3 AudioFormat.
    AudioProcessor capturingProcessor =
        new BaseAudioProcessor() {
          @Override
          protected AudioFormat onConfigure(AudioFormat inputAudioFormat) {
            return inputAudioFormat;
          }

          @Override
          public void queueInput(ByteBuffer inputBuffer) {
            inputBuffer.position(inputBuffer.limit());
          }

          @Override
          protected void onFlush(AudioProcessor.StreamMetadata streamMetadata) {
            capturedMetadata.set(streamMetadata);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain(capturingProcessor))
            .build();

    Format format =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(format)
            .setTimeline(timeline)
            .setMediaPeriodId(mediaPeriodId)
            .build());
    defaultAudioSink.handleBuffer(
        create1Sec44100HzSilenceBuffer(),
        /* presentationTimeUs= */ 0,
        /* encodedAccessUnitCount= */ 1);

    assertThat(capturedMetadata.get().timeline).isEqualTo(timeline);
    assertThat(capturedMetadata.get().periodUid).isEqualTo(periodUid);
  }

  @Test
  public void configure_withEmptyTimeline_passesEmptyTimelineToAudioProcessor() throws Exception {
    AtomicReference<AudioProcessor.StreamMetadata> capturedMetadata = new AtomicReference<>();
    @SuppressWarnings("SameNameButDifferent") // Using Media3 AudioFormat.
    AudioProcessor capturingProcessor =
        new BaseAudioProcessor() {
          @Override
          protected AudioFormat onConfigure(AudioFormat inputAudioFormat) {
            return inputAudioFormat;
          }

          @Override
          public void queueInput(ByteBuffer inputBuffer) {
            inputBuffer.position(inputBuffer.limit());
          }

          @Override
          protected void onFlush(AudioProcessor.StreamMetadata streamMetadata) {
            capturedMetadata.set(streamMetadata);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain(capturingProcessor))
            .build();

    Format format =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(format)
            .setTimeline(Timeline.EMPTY)
            .setMediaPeriodId(null)
            .build());
    defaultAudioSink.handleBuffer(
        create1Sec44100HzSilenceBuffer(),
        /* presentationTimeUs= */ 0,
        /* encodedAccessUnitCount= */ 1);

    assertThat(capturedMetadata.get().timeline).isEqualTo(Timeline.EMPTY);
    assertThat(capturedMetadata.get().periodUid).isNull();
  }

  @Test
  public void configure_throwsConfigurationException_withInvalidInput() {
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    AudioSink.ConfigurationException thrown =
        Assert.assertThrows(
            AudioSink.ConfigurationException.class,
            () ->
                defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build()));
    assertThat(thrown.format).isEqualTo(format);
  }

  @Test
  public void setPlaybackParameters_doesNothingWhenTunnelingIsEnabled() throws Exception {
    defaultAudioSink.setAudioSessionId(1);
    defaultAudioSink.enableTunnelingV21();
    defaultAudioSink.setPlaybackParameters(new PlaybackParameters(2));
    configureDefaultAudioSink(/* channelCount= */ 2);
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 5 * C.MICROS_PER_SECOND,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    assertThat(defaultAudioSink.getPlaybackParameters().speed).isEqualTo(1);
  }

  @Test
  public void build_calledTwice_throwsIllegalStateException() throws Exception {
    DefaultAudioSink.Builder defaultAudioSinkBuilder =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext());
    defaultAudioSinkBuilder.build();

    assertThrows(IllegalStateException.class, defaultAudioSinkBuilder::build);
  }

  @Test
  public void handleBuffer_audioOutputInitializationError_iterativelyReduceBufferSizeAndRetry()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> outputBufferSizes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public OutputConfig getOutputConfig(FormatConfig formatConfig)
              throws ConfigurationException {
            return super.getOutputConfig(formatConfig).buildUpon().setBufferSize(2_822_400).build();
          }

          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            outputBufferSizes.add(config.bufferSize);
            if (outputBufferSizes.size() >= 3) {
              return super.getAudioOutput(config);
            }
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();
    // Specifies a large buffer size.
    configureDefaultAudioSink(/* channelCount= */ 8);

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(outputBufferSizes).containsExactly(2_822_400, 1_411_200, 705_600).inOrder();
  }

  @Test
  public void
      handleBuffer_audioOutputInitializationError_iterativelyRetryUntilBufferSizeBelowThreshold()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> outputBufferSizes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public OutputConfig getOutputConfig(FormatConfig formatConfig)
              throws ConfigurationException {
            return super.getOutputConfig(formatConfig).buildUpon().setBufferSize(2_822_400).build();
          }

          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            outputBufferSizes.add(config.bufferSize);
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();
    // Specifies a large buffer size.
    configureDefaultAudioSink(/* channelCount= */ 8);

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isFalse();
    assertThat(outputBufferSizes).containsExactly(2_822_400, 1_411_200, 705_600).inOrder();
  }

  @Test
  public void handleBuffer_audioOutputInitializationError_retryDownToOneSecond() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> outputBufferSizes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public OutputConfig getOutputConfig(FormatConfig formatConfig)
              throws ConfigurationException {
            return super.getOutputConfig(formatConfig).buildUpon().setBufferSize(2_000_000).build();
          }

          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            outputBufferSizes.add(config.bufferSize);
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();
    configureDefaultAudioSink(/* channelCount= */ 8);

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isFalse();
    // 705,600 is 1-sec buffer for 8-ch 44.1kHz 16-bit PCM (44,100 * 8 * 2).
    assertThat(outputBufferSizes).containsExactly(2_000_000, 1_000_000, 705_600).inOrder();
  }

  @Config(minSdk = 30)
  @Test
  public void handleBuffer_nonPcmAudioOutputInitializationError_retryDownToOneSecond()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> outputBufferSizes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public OutputConfig getOutputConfig(FormatConfig formatConfig)
              throws ConfigurationException {
            return super.getOutputConfig(formatConfig).buildUpon().setBufferSize(1_000_000).build();
          }

          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            outputBufferSizes.add(config.bufferSize);
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();

    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setOffloadSupported(
        audioFormat, audioAttributes.getPlatformAudioAttributes(), true);
    ShadowAudioSystem.setOffloadPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);

    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setAverageBitrate(128_000)
            .setCodecs("mp4a.40.02")
            .build();

    defaultAudioSink.setOffloadMode(
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());

    assertThrows(
        AudioSink.InitializationException.class,
        () ->
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1));
    // 16,000 is 1-sec buffer for 128 kbps bitrate (128,000 / 8).
    assertThat(outputBufferSizes)
        .containsExactly(1_000_000, 500_000, 250_000, 125_000, 62_500, 31_250, 16_000)
        .inOrder();
  }

  @Config(minSdk = 30)
  @Test
  public void handleBuffer_nonPcmAudioOutputInitializationErrorUnknownBitrate_retryDownToOneSecond()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> outputBufferSizes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public OutputConfig getOutputConfig(FormatConfig formatConfig)
              throws ConfigurationException {
            return super.getOutputConfig(formatConfig).buildUpon().setBufferSize(1_000_000).build();
          }

          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            outputBufferSizes.add(config.bufferSize);
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();

    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setOffloadSupported(
        audioFormat, audioAttributes.getPlatformAudioAttributes(), true);
    ShadowAudioSystem.setOffloadPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);

    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setCodecs("mp4a.40.02")
            .build();

    defaultAudioSink.setOffloadMode(
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());

    assertThrows(
        AudioSink.InitializationException.class,
        () ->
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1));
    // 100,000 is 1-sec buffer deduced from AAC_LC max rate (800 kbps / 8).
    assertThat(outputBufferSizes)
        .containsExactly(1_000_000, 500_000, 250_000, 125_000, 100_000)
        .inOrder();
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated builder methods.
  public void handleBuffer_eac3PassthroughWithSeveralSyncframesPerSample_reportsNoDiscontinuity()
      throws Exception {
    ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_E_AC3);
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    defaultAudioSink =
        new DefaultAudioSink.Builder()
            .setAudioCapabilities(
                new AudioCapabilities(
                    new int[] {C.ENCODING_E_AC3}, /* maxChannelCount= */ DEFAULT_MAX_CHANNEL_COUNT))
            .build();
    defaultAudioSink.setListener(mockListener);
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
                    .setChannelCount(CHANNEL_COUNT_STEREO)
                    .setSampleRate(48_000)
                    .build())
            .build());
    // Two 3-block syncframes, each 16 bytes long, form a sample of 1536 frames (32 ms).
    byte[] syncframe = Arrays.copyOf(Util.getBytesFromHexString("0B7700072F80"), 16);
    ByteBuffer sample = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());

    // With a count of only the first syncframe, the expected presentation time drifts by 16 ms for
    // each sample and exceeds the 200 ms discontinuity threshold at the 14th sample.
    for (int i = 0; i < 20; i++) {
      sample.clear();
      sample.put(syncframe, 0, 16).put(syncframe, 0, 16).flip();
      long presentationTimeUs = i * 32_000L;
      retryUntilTrue(() ->
          defaultAudioSink.handleBuffer(
              sample, presentationTimeUs, /* encodedAccessUnitCount= */ 1));
    }

    verify(mockListener, never()).onAudioSinkError(any());
    verify(mockListener, never()).onPositionDiscontinuity();
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated builder methods.
  public void handleBuffer_eac3PassthroughWithSeveralSamplesPerBuffer_reportsNoDiscontinuity()
      throws Exception {
    ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_E_AC3);
    AudioSink.Listener mockListener = mock(AudioSink.Listener.class);
    defaultAudioSink =
        new DefaultAudioSink.Builder()
            .setAudioCapabilities(
                new AudioCapabilities(
                    new int[] {C.ENCODING_E_AC3}, /* maxChannelCount= */ DEFAULT_MAX_CHANNEL_COUNT))
            .build();
    defaultAudioSink.setListener(mockListener);
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
                    .setChannelCount(CHANNEL_COUNT_STEREO)
                    .setSampleRate(48_000)
                    .build())
            .build());
    // Two 3-block syncframes, each 16 bytes long, form a sample of 1536 frames (32 ms). Each buffer
    // holds two samples.
    byte[] syncframe = Arrays.copyOf(Util.getBytesFromHexString("0B7700072F80"), 16);
    ByteBuffer samples = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());

    // With every syncframe in the buffer counted as part of each sample, the expected presentation
    // time drifts by 64 ms for each buffer and exceeds the 200 ms discontinuity threshold at the
    // 5th buffer.
    for (int i = 0; i < 20; i++) {
      samples.clear();
      for (int j = 0; j < 4; j++) {
        samples.put(syncframe, 0, 16);
      }
      samples.flip();
      long presentationTimeUs = i * 64_000L;
      retryUntilTrue(() ->
          defaultAudioSink.handleBuffer(
              samples, presentationTimeUs, /* encodedAccessUnitCount= */ 2));
    }

    verify(mockListener, never()).onAudioSinkError(any());
    verify(mockListener, never()).onPositionDiscontinuity();
  }

  @Test
  public void
      handleBuffer_passthroughAudioOutputInitializationErrorUnknownBitrate_retryDownToFallbackSize()
          throws Exception {
    getShadowUiModeManager().setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION);
    addHdmiDevice();
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> outputBufferSizes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            outputBufferSizes.add(config.bufferSize);
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
            .setChannelCount(DEFAULT_MAX_CHANNEL_COUNT)
            .setSampleRate(48_000)
            .build();
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());

    boolean bufferHandled =
        defaultAudioSink.handleBuffer(
            ByteBuffer.allocateDirect(1000).order(ByteOrder.nativeOrder()),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1);

    assertThat(bufferHandled).isFalse();
    // 2,250,000 is the default DTS-HD passthrough buffer and also its 1-sec buffer deduced from the
    // DTS-HD max rate (18 Mbps / 8), so retries go down to the 1,000,000 fallback size instead.
    assertThat(outputBufferSizes).containsExactly(2_250_000, 1_125_000, 1_000_000).inOrder();
  }

  @Test
  public void
      handleBuffer_pcmAudioOutputInitializationErrorWithOneSecondLargerThanFallbackSize_retriesDownToFrameAlignedFallbackSize()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<Integer> outputBufferSizes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            outputBufferSizes.add(config.bufferSize);
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableFloatOutput(true)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .build();
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());

    boolean bufferHandled =
        defaultAudioSink.handleBuffer(
            ByteBuffer.allocateDirect(2400).order(ByteOrder.nativeOrder()),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1);

    assertThat(bufferHandled).isFalse();
    // 1-sec buffer for 6-ch 48kHz float PCM is 1,152,000 bytes (48,000 * 6 * 4), which is capped at
    // the 1,000,000 fallback size and aligned up to the 24-byte frame size (1,000,008).
    assertThat(outputBufferSizes)
        .containsExactly(4_608_000, 2_304_000, 1_152_000, 1_000_008)
        .inOrder();
  }

  @Test
  public void
      handleBuffer_audioOutputWriteFailsWithRecoverableErrorForNonOffload_throwsWriteExceptionWithoutIsOffload()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean writeShouldFail = new AtomicBoolean();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (writeShouldFail.get()) {
                  throw new WriteException(/* errorCode= */ 1234, /* isRecoverable= */ true);
                }
                return super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    // First write succeeds
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();

    // Second write fails with recoverable error
    writeShouldFail.set(true);
    AudioSink.WriteException e =
        assertThrows(
            AudioSink.WriteException.class,
            () ->
                defaultAudioSink.handleBuffer(
                    create1Sec44100HzSilenceBuffer(),
                    /* presentationTimeUs= */ 1_000_000,
                    /* encodedAccessUnitCount= */ 1));

    assertThat(e.isRecoverable).isTrue();
    assertThat(e.isOffload).isFalse();
  }

  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  @Test
  public void
      handleBuffer_audioOutputWriteFailsForEncodedOffload_throwsWriteExceptionWithIsOffload()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                throw new WriteException(/* errorCode= */ 1234, /* isRecoverable= */ true);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    setAacOffloadSupported();
    configureDefaultAudioSinkWithOffload();
    ByteBuffer buffer = ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder());

    AudioSink.WriteException e =
        assertThrows(
            AudioSink.WriteException.class,
            () ->
                defaultAudioSink.handleBuffer(
                    buffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));

    assertThat(e.isRecoverable).isTrue();
    assertThat(e.isOffload).isTrue();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void handleBuffer_audioOutputWriteFailsForPcmOffload_throwsWriteExceptionWithIsOffload()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Context context = ApplicationProvider.getApplicationContext();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                throw new WriteException(/* errorCode= */ 1234, /* isRecoverable= */ true);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    setPcmOffloadSupported();
    Format pcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, CHANNEL_COUNT_STEREO, SAMPLE_RATE_44_1);
    defaultAudioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(pcmFormat).build());
    ByteBuffer buffer = create1Sec44100HzSilenceBuffer();

    AudioSink.WriteException e =
        assertThrows(
            AudioSink.WriteException.class,
            () ->
                defaultAudioSink.handleBuffer(
                    buffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));

    assertThat(e.isRecoverable).isTrue();
    assertThat(e.isOffload).isTrue();
    // After the failed initial write, offload is disabled for the rest of this configuration, until
    // the next configure() or reset(), so callers can fall back to non-offload.
    assertThat(defaultAudioSink.getFormatOffloadSupport(pcmFormat))
        .isEqualTo(AudioOffloadSupport.DEFAULT_UNSUPPORTED);
  }

  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  @Test
  public void handleBuffer_audioOutputInitFailsForEncodedOffload_throwsExceptionWithIsOffload()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    setAacOffloadSupported();
    configureDefaultAudioSinkWithOffload();
    ByteBuffer buffer = ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder());

    AudioSink.InitializationException e =
        assertThrows(
            AudioSink.InitializationException.class,
            () ->
                defaultAudioSink.handleBuffer(
                    buffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));

    assertThat(e.isRecoverable).isTrue();
    assertThat(e.isOffload).isTrue();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void handleBuffer_audioOutputInitFailsForPcmOffload_throwsExceptionWithIsOffload()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Context context = ApplicationProvider.getApplicationContext();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    setPcmOffloadSupported();
    Format pcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, CHANNEL_COUNT_STEREO, SAMPLE_RATE_44_1);
    defaultAudioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(pcmFormat).build());
    ByteBuffer buffer = create1Sec44100HzSilenceBuffer();

    AudioSink.InitializationException e =
        assertThrows(
            AudioSink.InitializationException.class,
            () ->
                defaultAudioSink.handleBuffer(
                    buffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));

    assertThat(e.isRecoverable).isTrue();
    assertThat(e.isOffload).isTrue();
    // After the failed init, offload is disabled for the rest of this configuration, until the next
    // configure() or reset(), so callers can fall back to non-offload.
    assertThat(defaultAudioSink.getFormatOffloadSupport(pcmFormat))
        .isEqualTo(AudioOffloadSupport.DEFAULT_UNSUPPORTED);
  }

  @Test
  public void handleBuffer_audioOutputInitFailsForNonOffload_throwsExceptionWithoutIsOffload()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    // Initialization failures without offload are not recoverable, so the sink retries for 200 ms
    // before throwing.
    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isFalse();
    ShadowSystemClock.advanceBy(Duration.ofMillis(200));

    AudioSink.InitializationException e =
        assertThrows(
            AudioSink.InitializationException.class,
            () ->
                defaultAudioSink.handleBuffer(
                    create1Sec44100HzSilenceBuffer(),
                    /* presentationTimeUs= */ 0,
                    /* encodedAccessUnitCount= */ 1));

    assertThat(e.isRecoverable).isFalse();
    assertThat(e.isOffload).isFalse();
  }

  @Config(minSdk = 29) // AudioSink.setOffloadMode requires API 29+.
  @Test
  public void
      handleBuffer_audioOutputInitFailsForPassthroughWithOffloadUnsupported_throwsWithoutIsOffload()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioCapabilities passthroughCapabilities =
        new AudioCapabilities(
            new int[] {C.ENCODING_AC3},
            /* maxChannelCount= */ 2,
            ImmutableList.of(AudioFormat.CHANNEL_OUT_STEREO),
            /* spatializerChannelMasks= */ ImmutableList.of());
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
                .setAudioCapabilities(passthroughCapabilities)
                .build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            assertThat(config.isOffload).isFalse();
            throw new InitializationException();
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    Format ac3Format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .build();
    // Offload is enabled, but unsupported for AC-3 while passthrough is supported.
    defaultAudioSink.setOffloadMode(
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(ac3Format).build());
    ByteBuffer buffer = ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder());
    // Passthrough initialization failures are not recoverable, so the sink retries for 200 ms
    // before throwing.
    assertThat(
            defaultAudioSink.handleBuffer(
                buffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1))
        .isFalse();
    ShadowSystemClock.advanceBy(Duration.ofMillis(200));

    AudioSink.InitializationException e =
        assertThrows(
            AudioSink.InitializationException.class,
            () ->
                defaultAudioSink.handleBuffer(
                    buffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));

    assertThat(e.isRecoverable).isFalse();
    assertThat(e.isOffload).isFalse();
  }

  @Test
  public void getAudioTrackBufferDurationUs_withPcm_calculatesCorrectValue() throws Exception {
    configureDefaultAudioSink(/* channelCount= */ 2);

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(defaultAudioSink.getAudioTrackBufferSizeUs()).isEqualTo(500_000L);
  }

  @Config(minSdk = 30)
  @Test
  public void getAudioTrackBufferDurationUs_withNonPcm_returnsTimeUnset() throws Exception {
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setOffloadSupported(
        audioFormat, audioAttributes.getPlatformAudioAttributes(), true);
    ShadowAudioSystem.setOffloadPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);

    configureDefaultAudioSinkWithOffload();

    assertThat(
            defaultAudioSink.handleBuffer(
                create1Sec44100HzSilenceBuffer(),
                /* presentationTimeUs= */ 0,
                /* encodedAccessUnitCount= */ 1))
        .isTrue();
    assertThat(defaultAudioSink.getAudioTrackBufferSizeUs()).isEqualTo(400_000_000L);
  }

  @Test
  public void setEnableAudioOutputPlaybackParameters_customOutputProvider_allowsHighSpeeds()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicReference<PlaybackParameters> configuredPlaybackParameters =
        new AtomicReference<>(PlaybackParameters.DEFAULT);
    AudioTrackAudioOutputProvider defaultProvider =
        new AudioTrackAudioOutputProvider.Builder(context).build();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(defaultProvider) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(defaultProvider.getAudioOutput(config)) {
              @Override
              public PlaybackParameters getPlaybackParameters() {
                return configuredPlaybackParameters.get();
              }

              @Override
              public void setPlaybackParameters(PlaybackParameters playbackParams) {
                configuredPlaybackParameters.set(playbackParams);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    PlaybackParameters highSpeedParameters = new PlaybackParameters(/* speed= */ 100f);

    defaultAudioSink.setPlaybackParameters(highSpeedParameters);
    checkState(
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));

    assertThat(defaultAudioSink.getPlaybackParameters()).isEqualTo(highSpeedParameters);
    assertThat(configuredPlaybackParameters.get()).isEqualTo(highSpeedParameters);
  }

  @Test
  public void
      setEnableAudioOutputPlaybackParameters_customMaxSpeedInDefaultProvider_clampsToProvidedMaxSpeed()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicReference<PlaybackParameters> configuredPlaybackParameters =
        new AtomicReference<>(PlaybackParameters.DEFAULT);
    AtomicReference<PlaybackParameters> actualPlaybackParameters =
        new AtomicReference<>(PlaybackParameters.DEFAULT);
    AudioTrackAudioOutputProvider defaultProvider =
        new AudioTrackAudioOutputProvider.Builder(context).setMaxPlaybackSpeed(12f).build();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(defaultProvider) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(defaultProvider.getAudioOutput(config)) {
              @Override
              public PlaybackParameters getPlaybackParameters() {
                actualPlaybackParameters.set(super.getPlaybackParameters());
                return actualPlaybackParameters.get();
              }

              @Override
              public void setPlaybackParameters(PlaybackParameters playbackParams) {
                configuredPlaybackParameters.set(playbackParams);
                super.setPlaybackParameters(playbackParams);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    PlaybackParameters highSpeedParameters = new PlaybackParameters(/* speed= */ 100f);
    PlaybackParameters expectedMaxSpeedParameters = new PlaybackParameters(/* speed= */ 12f);

    defaultAudioSink.setPlaybackParameters(highSpeedParameters);
    checkState(
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));

    assertThat(defaultAudioSink.getPlaybackParameters()).isEqualTo(expectedMaxSpeedParameters);
    assertThat(configuredPlaybackParameters.get()).isEqualTo(highSpeedParameters);
    assertThat(actualPlaybackParameters.get()).isEqualTo(expectedMaxSpeedParameters);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void handleBuffer_pcmOffloadToPcm_resetsProcessorChainParams() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    setPcmOffloadSupported();
    ArrayList<PlaybackParameters> processorChainParams = new ArrayList<>();
    ArrayList<PlaybackParameters> outputParams = new ArrayList<>();
    AtomicReference<PlaybackParameters> activeOutputParams =
        new AtomicReference<>(PlaybackParameters.DEFAULT);
    Context context = ApplicationProvider.getApplicationContext();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public PlaybackParameters getPlaybackParameters() {
                return activeOutputParams.get();
              }

              @Override
              public void setPlaybackParameters(PlaybackParameters playbackParameters) {
                activeOutputParams.set(playbackParameters);
                outputParams.add(playbackParameters);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .setAudioProcessorChain(
                new DefaultAudioProcessorChain() {
                  @Override
                  public PlaybackParameters applyPlaybackParameters(
                      PlaybackParameters playbackParameters) {
                    processorChainParams.add(playbackParameters);
                    return super.applyPlaybackParameters(playbackParameters);
                  }
                })
            .build();
    PlaybackParameters targetParams = new PlaybackParameters(/* speed= */ 2f, /* pitch= */ 1.5f);
    Format pcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, CHANNEL_COUNT_STEREO, SAMPLE_RATE_44_1);
    defaultAudioSink.setPlaybackParameters(targetParams);
    defaultAudioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(pcmFormat).build());
    defaultAudioSink.handleBuffer(
        create1Sec44100HzSilenceBuffer(),
        /* presentationTimeUs= */ 0,
        /* encodedAccessUnitCount= */ 1);

    // Flush without reset() to mirror disabling offload mid-playback.
    defaultAudioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
    defaultAudioSink.flush();
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(pcmFormat).build());
    defaultAudioSink.handleBuffer(
        create1Sec44100HzSilenceBuffer(),
        /* presentationTimeUs= */ 0,
        /* encodedAccessUnitCount= */ 1);

    assertThat(processorChainParams)
        .containsExactly(targetParams, PlaybackParameters.DEFAULT)
        .inOrder();
    assertThat(outputParams).containsExactly(targetParams);
    assertThat(defaultAudioSink.getPlaybackParameters()).isEqualTo(targetParams);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void handleBuffer_pcmOffloadToFloatPcm_resetsProcessorChainParams() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    setPcmOffloadSupported();
    AtomicLong playoutPositionUs = new AtomicLong();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(createPositionControllingAudioOutputProvider(playoutPositionUs))
            .setEnableFloatOutput(true)
            .build();
    Format pcm16Format =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, CHANNEL_COUNT_STEREO, SAMPLE_RATE_44_1);
    Format pcmFloatFormat =
        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, CHANNEL_COUNT_STEREO, SAMPLE_RATE_44_1);
    defaultAudioSink.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2f));
    defaultAudioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(pcm16Format).build());
    defaultAudioSink.handleBuffer(
        create1Sec44100HzSilenceBuffer(),
        /* presentationTimeUs= */ 0,
        /* encodedAccessUnitCount= */ 1);

    // Flush without reset() to mirror disabling offload mid-playback when float output is enabled.
    defaultAudioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
    defaultAudioSink.flush();
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(pcmFloatFormat).build());
    ByteBuffer floatBuffer =
        ByteBuffer.allocateDirect(
                SAMPLE_RATE_44_1 * Util.getPcmFrameSize(C.ENCODING_PCM_FLOAT, CHANNEL_COUNT_STEREO))
            .order(ByteOrder.nativeOrder());
    defaultAudioSink.handleBuffer(
        floatBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1);
    playoutPositionUs.set(200_000L);

    assertThat(defaultAudioSink.getPlaybackParameters()).isEqualTo(PlaybackParameters.DEFAULT);
    assertThat(defaultAudioSink.getCurrentPositionUs(/* sourceEnded= */ false)).isEqualTo(200_000L);
  }

  @Config(minSdk = 30)
  @Test
  public void hasPendingData_withPartialOffloadEncodedFrameWrite_returnsTrue() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    // Create a custom AudioOutputProvider that simulates a partial write of the compressed content.
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                // Mock a partial write of 1024 bytes.
                int bytesWritten = Math.min(buffer.remaining(), 1024);
                buffer.position(buffer.position() + bytesWritten);
                return false;
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setOffloadSupported(
        audioFormat, audioAttributes.getPlatformAudioAttributes(), true);
    ShadowAudioSystem.setOffloadPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    configureDefaultAudioSinkWithOffload();

    ByteBuffer largeBuffer = ByteBuffer.allocateDirect(11 * 1024).order(ByteOrder.nativeOrder());
    boolean handled =
        defaultAudioSink.handleBuffer(
            largeBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 32);
    assertThat(handled).isFalse();

    assertThat(defaultAudioSink.hasPendingData()).isTrue();
  }

  @Config(minSdk = 30)
  @Test
  public void hasPendingData_withZeroBytesOffloadEncodedFrameWritten_returnsFalse()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    // Create a custom AudioOutputProvider that blocks all writes.
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                return false;
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setOffloadSupported(
        audioFormat, audioAttributes.getPlatformAudioAttributes(), true);
    ShadowAudioSystem.setOffloadPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    configureDefaultAudioSinkWithOffload();

    ByteBuffer largeBuffer = ByteBuffer.allocateDirect(11 * 1024).order(ByteOrder.nativeOrder());
    boolean handled =
        defaultAudioSink.handleBuffer(
            largeBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 32);
    assertThat(handled).isFalse();

    assertThat(defaultAudioSink.hasPendingData()).isFalse();
  }

  @Test
  public void hasPendingData_withUnwrittenPendingOutputBuffer_returnsFalse() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                return false;
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setAudioProcessors(new AudioProcessor[] {new TeeAudioProcessor(arrayAudioBufferSink)})
            .build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);

    boolean handledFirstBuffer =
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1);
    boolean handledSecondBuffer =
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 1_000_000,
            /* encodedAccessUnitCount= */ 1);

    assertThat(handledFirstBuffer).isTrue();
    assertThat(handledSecondBuffer).isFalse();
    assertThat(defaultAudioSink.hasPendingData()).isFalse();
  }

  @Test
  public void hasPendingData_afterWrittenFramesPlayedWithUnwrittenPendingOutputBuffer_returnsFalse()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean blockWrites = new AtomicBoolean(false);
    AtomicLong positionUs = new AtomicLong(0);
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (blockWrites.get()) {
                  return false;
                }
                buffer.position(buffer.limit());
                return true;
              }

              @Override
              public long getPositionUs() {
                return positionUs.get();
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setAudioProcessors(new AudioProcessor[] {new TeeAudioProcessor(arrayAudioBufferSink)})
            .build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    boolean handledFirstBuffer =
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1);
    assertThat(handledFirstBuffer).isTrue();
    assertThat(defaultAudioSink.hasPendingData()).isTrue();
    blockWrites.set(true);

    boolean handledSecondBuffer =
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 1_000_000,
            /* encodedAccessUnitCount= */ 1);
    positionUs.set(1_000_000);

    assertThat(handledSecondBuffer).isTrue();
    assertThat(defaultAudioSink.hasPendingData()).isFalse();
  }

  @Config(minSdk = 30)
  @Test
  public void hasPendingData_withGaplessPartialOffloadEncodedFrameWrite_returnsTrue()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean simulatePartialWrite = new AtomicBoolean(false);
    AtomicLong mockPositionUs = new AtomicLong(0);
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                if (simulatePartialWrite.get()) {
                  int bytesWritten = Math.min(buffer.remaining(), 1024);
                  buffer.position(buffer.position() + bytesWritten);
                  return false;
                }
                buffer.position(buffer.limit());
                return true;
              }

              @Override
              public long getPositionUs() {
                return mockPositionUs.get();
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    ShadowAudioSystem.setOffloadSupported(
        audioFormat, audioAttributes.getPlatformAudioAttributes(), true);
    ShadowAudioSystem.setOffloadPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        audioAttributes.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    configureDefaultAudioSinkWithOffload();
    ByteBuffer bufferA = ByteBuffer.allocateDirect(11 * 1024).order(ByteOrder.nativeOrder());
    boolean handledA =
        defaultAudioSink.handleBuffer(
            bufferA, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 32);
    assertThat(handledA).isTrue();

    // Reconfigure the sink for Track B (gapless reuse transition).
    Format formatB =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setCodecs("mp4a.40.02")
            .build();
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(formatB).build());
    simulatePartialWrite.set(true);

    ByteBuffer bufferB = ByteBuffer.allocateDirect(11 * 1024).order(ByteOrder.nativeOrder());
    boolean handledB =
        defaultAudioSink.handleBuffer(
            bufferB, /* presentationTimeUs= */ 3_000_000, /* encodedAccessUnitCount= */ 32);
    assertThat(handledB).isFalse();

    // Advance the mock playhead past Track A's duration.
    mockPositionUs.set(750_000);

    assertThat(defaultAudioSink.hasPendingData()).isTrue();
  }

  @Test
  public void handleBuffer_withOnlyEncoderDelay_passesSubsequentBuffersDirectlyAfterStartTrimmed()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<ByteBuffer> writtenBuffers = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
                  throws WriteException {
                writtenBuffers.add(buffer);
                return super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableAudioOutputPlaybackParameters(true)
            .build();
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 100, /* trimEndFrames= */ 0);
    // First buffer trims 100 start frames and writes the remaining 44,000 frames.
    ByteBuffer firstBuffer = create1Sec44100HzSilenceBuffer();
    assertThat(
            defaultAudioSink.handleBuffer(
                firstBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1))
        .isTrue();
    ByteBuffer secondBuffer = create1Sec44100HzSilenceBuffer();

    boolean handledSecondBuffer =
        defaultAudioSink.handleBuffer(
            secondBuffer, /* presentationTimeUs= */ 1_000_000, /* encodedAccessUnitCount= */ 1);

    assertThat(handledSecondBuffer).isTrue();
    assertThat(writtenBuffers).hasSize(2);
    assertThat(writtenBuffers.get(1)).isSameInstanceAs(secondBuffer);
  }

  @Test
  public void
      handleBuffer_afterStartTrimDeactivatedAndPlaybackParametersChanged_subtractsStartTrimFromStreamMetadataPositionOffset()
          throws Exception {
    TrackingAudioProcessor trackingProcessor = new TrackingAudioProcessor();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain(trackingProcessor))
            .build();
    // 441 frames at 44,100 Hz is 10,000 us of encoder delay.
    configureDefaultAudioSink(
        CHANNEL_COUNT_STEREO, /* trimStartFrames= */ 441, /* trimEndFrames= */ 0);
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));

    // Trigger a mid-stream pipeline drain and flush after TrimmingAudioProcessor has deactivated.
    defaultAudioSink.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2f));
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 1_000_000,
            /* encodedAccessUnitCount= */ 1));

    assertThat(trackingProcessor.lastStreamMetadata.positionOffsetUs).isEqualTo(990_000);
  }

  @Config(minSdk = 37)
  @Test
  public void
      handleBuffer_spatializedMultichannelPcmWithChangingOriginalMimeType_recreatesAudioOutput()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            AudioAttributes.DEFAULT,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    ArrayList<AudioOutputProvider.OutputConfig> createdOutputConfigs = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
                .setAudioCapabilities(audioCapabilities)
                .build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            createdOutputConfigs.add(config);
            return super.getAudioOutput(config);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    Format pcm5Point1 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(6)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();
    ByteBuffer firstBuffer =
        ByteBuffer.allocateDirect(SAMPLE_RATE_44_1 * 6 * BYTES_PER_FRAME_16_BIT)
            .order(ByteOrder.nativeOrder());
    ByteBuffer secondBuffer =
        ByteBuffer.allocateDirect(SAMPLE_RATE_44_1 * 6 * BYTES_PER_FRAME_16_BIT)
            .order(ByteOrder.nativeOrder());
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(pcm5Point1)
            .setOriginalMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .build());
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            firstBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));
    defaultAudioSink.play();
    ShadowSystemClock.advanceBy(2, TimeUnit.SECONDS);

    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(pcm5Point1)
            .setOriginalMimeType(MimeTypes.AUDIO_AC4)
            .build());
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            secondBuffer,
            /* presentationTimeUs= */ C.MICROS_PER_SECOND,
            /* encodedAccessUnitCount= */ 1));

    assertThat(createdOutputConfigs).hasSize(2);
    assertThat(createdOutputConfigs.get(0).originalMimeType).isEqualTo(MimeTypes.AUDIO_E_AC3_JOC);
    assertThat(createdOutputConfigs.get(1).originalMimeType).isEqualTo(MimeTypes.AUDIO_AC4);
  }

  @Config(minSdk = 37)
  @Test
  public void handleBuffer_nonSpatializedStereoPcmWithChangingOriginalMimeType_reusesAudioOutput()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            AudioAttributes.DEFAULT,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    ArrayList<AudioOutputProvider.OutputConfig> createdOutputConfigs = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
                .setAudioCapabilities(audioCapabilities)
                .build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            createdOutputConfigs.add(config);
            return super.getAudioOutput(config);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    Format stereoPcm =
        STEREO_44_1_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(stereoPcm)
            .setOriginalMimeType(MimeTypes.AUDIO_AAC)
            .build());
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ 0,
            /* encodedAccessUnitCount= */ 1));

    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(stereoPcm)
            .setOriginalMimeType(MimeTypes.AUDIO_OPUS)
            .build());
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            create1Sec44100HzSilenceBuffer(),
            /* presentationTimeUs= */ C.MICROS_PER_SECOND,
            /* encodedAccessUnitCount= */ 1));

    assertThat(createdOutputConfigs).hasSize(1);
    assertThat(createdOutputConfigs.get(0).originalMimeType).isNull();
  }

  @Config(minSdk = 37)
  @Test
  public void setAudioAttributes_withOriginalMimeType_recomputesOutputConfigOriginalMimeType()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            AudioAttributes.DEFAULT,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    ArrayList<AudioOutputProvider.OutputConfig> createdOutputConfigs = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
                .setAudioCapabilities(audioCapabilities)
                .build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            createdOutputConfigs.add(config);
            return super.getAudioOutput(config);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    defaultAudioSink.setAudioAttributes(
        new AudioAttributes.Builder()
            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER)
            .build());
    Format pcm5Point1 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(6)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();
    ByteBuffer buffer =
        ByteBuffer.allocateDirect(SAMPLE_RATE_44_1 * 6 * BYTES_PER_FRAME_16_BIT)
            .order(ByteOrder.nativeOrder());
    defaultAudioSink.configure(
        new AudioSink.AudioSinkConfig.Builder(pcm5Point1)
            .setOriginalMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .build());

    defaultAudioSink.setAudioAttributes(
        new AudioAttributes.Builder()
            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_AUTO)
            .build());
    retryUntilTrue(() ->
        defaultAudioSink.handleBuffer(
            buffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1));

    assertThat(createdOutputConfigs).hasSize(1);
    assertThat(createdOutputConfigs.get(0).originalMimeType).isEqualTo(MimeTypes.AUDIO_E_AC3_JOC);
  }

  @Config(minSdk = 33)
  @Test
  public void getFormatOffloadSupport_withPcm16Bit_queriesProviderWithPcm16Bit() {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Context context = ApplicationProvider.getApplicationContext();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build();
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        AudioAttributes.DEFAULT.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    AtomicReference<Format> queriedFormat = new AtomicReference<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public FormatSupport getFormatSupport(FormatConfig formatConfig) {
            queriedFormat.set(formatConfig.format);
            return super.getFormatSupport(formatConfig);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    Format pcm16BitFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(CHANNEL_COUNT_STEREO)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();

    AudioOffloadSupport support = defaultAudioSink.getFormatOffloadSupport(pcm16BitFormat);

    assertThat(queriedFormat.get()).isEqualTo(pcm16BitFormat);
    assertThat(support.isFormatSupported).isTrue();
  }

  @Config(minSdk = 33)
  @Test
  public void
      getFormatOffloadSupport_withPcm24BitAndFloatOutputDisabled_queriesProviderWithPcm16Bit() {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Context context = ApplicationProvider.getApplicationContext();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build();
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        AudioAttributes.DEFAULT.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    AtomicReference<Format> queriedFormat = new AtomicReference<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public FormatSupport getFormatSupport(FormatConfig formatConfig) {
            queriedFormat.set(formatConfig.format);
            return super.getFormatSupport(formatConfig);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableFloatOutput(false)
            .build();
    Format pcm24BitFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .setChannelCount(CHANNEL_COUNT_STEREO)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();

    AudioOffloadSupport support = defaultAudioSink.getFormatOffloadSupport(pcm24BitFormat);

    assertThat(queriedFormat.get())
        .isEqualTo(pcm24BitFormat.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build());
    assertThat(support.isFormatSupported).isTrue();
  }

  @Config(minSdk = 33)
  @Test
  public void
      getFormatOffloadSupport_withPcm24BitAndFloatOutputEnabled_queriesProviderWithPcmFloat() {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Context context = ApplicationProvider.getApplicationContext();
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .build();
    ShadowAudioSystem.setDirectPlaybackSupport(
        audioFormat,
        AudioAttributes.DEFAULT.getPlatformAudioAttributes(),
        AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    AtomicReference<Format> queriedFormat = new AtomicReference<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public FormatSupport getFormatSupport(FormatConfig formatConfig) {
            queriedFormat.set(formatConfig.format);
            return super.getFormatSupport(formatConfig);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutputProvider)
            .setEnableFloatOutput(true)
            .build();
    Format pcm24BitFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .setChannelCount(CHANNEL_COUNT_STEREO)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();

    AudioOffloadSupport support = defaultAudioSink.getFormatOffloadSupport(pcm24BitFormat);

    assertThat(queriedFormat.get())
        .isEqualTo(pcm24BitFormat.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build());
    assertThat(support.isFormatSupported).isTrue();
  }

  @Test
  public void getFormatOffloadSupport_withPcmAndFlagDisabled_returnsDefaultUnsupported() {
    Flags.disableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Context context = ApplicationProvider.getApplicationContext();
    AtomicBoolean getFormatSupportCalled = new AtomicBoolean();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public FormatSupport getFormatSupport(FormatConfig formatConfig) {
            getFormatSupportCalled.set(true);
            return super.getFormatSupport(formatConfig);
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    Format pcm16BitFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(CHANNEL_COUNT_STEREO)
            .setSampleRate(SAMPLE_RATE_44_1)
            .build();

    AudioOffloadSupport support = defaultAudioSink.getFormatOffloadSupport(pcm16BitFormat);

    assertThat(support).isEqualTo(AudioOffloadSupport.DEFAULT_UNSUPPORTED);
    assertThat(getFormatSupportCalled.get()).isFalse();
  }

  @Test
  public void handleBuffer_withCustomAudioOutput_writesUnmodifiedPcmFromFirstFrame()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ArrayList<ByteBuffer> writtenBuffers = new ArrayList<>();
    ArrayList<byte[]> writtenBytes = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(context).build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public boolean write(
                  ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs) {
                writtenBuffers.add(buffer);
                byte[] bytes = new byte[buffer.remaining()];
                buffer.duplicate().get(bytes);
                writtenBytes.add(bytes);
                buffer.position(buffer.limit());
                return true;
              }
            };
          }
        };
    defaultAudioSink =
        new DefaultAudioSink.Builder(context).setAudioOutputProvider(audioOutputProvider).build();
    configureDefaultAudioSink(CHANNEL_COUNT_STEREO);
    defaultAudioSink.play();
    ByteBuffer noiseBuffer = create44100HzNoiseBuffer(/* durationMs= */ 20);
    byte[] expectedBytes = new byte[noiseBuffer.remaining()];
    noiseBuffer.duplicate().get(expectedBytes);

    boolean handled =
        defaultAudioSink.handleBuffer(
            noiseBuffer, /* presentationTimeUs= */ 0, /* encodedAccessUnitCount= */ 1);

    assertThat(handled).isTrue();
    assertThat(writtenBuffers).containsExactly(noiseBuffer);
    assertThat(writtenBytes).hasSize(1);
    assertThat(writtenBytes.get(0)).isEqualTo(expectedBytes);
  }

  private enum OffloadRequestTestCase {
    PCM_FORMAT_OFFLOAD_MODE_DISABLED(
        /* isPcm= */ true, AudioSink.OFFLOAD_MODE_DISABLED, /* expectedEnableOffload= */ false),
    PCM_FORMAT_OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED(
        /* isPcm= */ true,
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
        /* expectedEnableOffload= */ false),
    PCM_FORMAT_OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED(
        /* isPcm= */ true,
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED,
        /* expectedEnableOffload= */ false),
    PCM_FORMAT_OFFLOAD_MODE_PCM_OFFLOAD_ENABLED(
        /* isPcm= */ true,
        AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED,
        /* expectedEnableOffload= */ true),
    ENCODED_FORMAT_OFFLOAD_MODE_DISABLED(
        /* isPcm= */ false, AudioSink.OFFLOAD_MODE_DISABLED, /* expectedEnableOffload= */ false),
    ENCODED_FORMAT_OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED(
        /* isPcm= */ false,
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
        /* expectedEnableOffload= */ true),
    ENCODED_FORMAT_OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED(
        /* isPcm= */ false,
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED,
        /* expectedEnableOffload= */ true),
    ENCODED_FORMAT_OFFLOAD_MODE_PCM_OFFLOAD_ENABLED(
        /* isPcm= */ false,
        AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED,
        /* expectedEnableOffload= */ false);

    final boolean isPcm;
    final @AudioSink.OffloadMode int offloadMode;
    final boolean expectedEnableOffload;

    OffloadRequestTestCase(
        boolean isPcm, @AudioSink.OffloadMode int offloadMode, boolean expectedEnableOffload) {
      this.isPcm = isPcm;
      this.offloadMode = offloadMode;
      this.expectedEnableOffload = expectedEnableOffload;
    }
  }

  @Test
  @Config(minSdk = 29) // AudioSink.setOffloadMode requires API 29+.
  public void configure_offloadModeAndFormat_setsExpectedEnableOffload(
      @TestParameter OffloadRequestTestCase testCase) throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    AtomicReference<AudioOutputProvider.FormatConfig> formatConfig = new AtomicReference<>();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(createFormatConfigCapturingAudioOutputProvider(formatConfig))
            .build();
    Format format =
        testCase.isPcm
            ? Util.getPcmFormat(C.ENCODING_PCM_16BIT, CHANNEL_COUNT_STEREO, SAMPLE_RATE_44_1)
            : new Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setChannelCount(CHANNEL_COUNT_STEREO)
                .setSampleRate(SAMPLE_RATE_44_1)
                .setCodecs("mp4a.40.02")
                .build();
    defaultAudioSink.setOffloadMode(testCase.offloadMode);

    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());

    assertThat(formatConfig.get().enableOffload).isEqualTo(testCase.expectedEnableOffload);
  }

  @Test
  @Config(minSdk = 29) // AudioSink.setOffloadMode requires API 29+.
  public void configure_pcmOffloadModeWithFlagDisabled_doesNotRequestOffload() throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    AtomicReference<AudioOutputProvider.FormatConfig> formatConfig = new AtomicReference<>();
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(createFormatConfigCapturingAudioOutputProvider(formatConfig))
            .build();
    Format pcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, CHANNEL_COUNT_STEREO, SAMPLE_RATE_44_1);
    defaultAudioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);

    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(pcmFormat).build());

    assertThat(formatConfig.get().enableOffload).isFalse();
  }

  private void configureDefaultAudioSink(int channelCount) throws AudioSink.ConfigurationException {
    configureDefaultAudioSink(channelCount, /* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
  }

  private void configureDefaultAudioSink(int channelCount, int trimStartFrames, int trimEndFrames)
      throws AudioSink.ConfigurationException {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(channelCount)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setEncoderDelay(trimStartFrames)
            .setEncoderPadding(trimEndFrames)
            .build();
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());
  }

  private void configureDefaultAudioSinkWithOffload() throws AudioSink.ConfigurationException {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(/* channelCount= */ 2)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setCodecs("mp4a.40.02")
            .build();

    defaultAudioSink.setOffloadMode(
        AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED);
    defaultAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(format).build());
  }

  /** Makes the platform report offload support for the format configured for offload. */
  @RequiresApi(29)
  private static void setAacOffloadSupported() {
    setOffloadSupported(AudioFormat.ENCODING_AAC_LC);
  }

  /** Makes the platform report offload support for stereo 44.1 kHz 16-bit PCM. */
  @RequiresApi(29)
  private static void setPcmOffloadSupported() {
    setOffloadSupported(AudioFormat.ENCODING_PCM_16BIT);
  }

  /** Makes the platform report offload support for stereo 44.1 kHz audio with {@code encoding}. */
  @RequiresApi(29)
  private static void setOffloadSupported(int encoding) {
    AudioFormat audioFormat =
        new AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(encoding)
            .build();
    AudioAttributes audioAttributes =
        new AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .setUsage(C.USAGE_MEDIA)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build();
    if (SDK_INT >= 33) {
      ShadowAudioSystem.setDirectPlaybackSupport(
          audioFormat,
          audioAttributes.getPlatformAudioAttributes(),
          AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    } else if (SDK_INT >= 31) {
      ShadowAudioSystem.setOffloadPlaybackSupport(
          audioFormat,
          audioAttributes.getPlatformAudioAttributes(),
          AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    } else {
      ShadowAudioSystem.setOffloadSupported(
          audioFormat, audioAttributes.getPlatformAudioAttributes(), /* supported= */ true);
    }
  }

  // Adding the permission to the test AndroidManifest.xml doesn't work to appease lint. The
  // deprecated sendStickyBroadcast is needed to simulate the sticky HDMI audio plug broadcast.
  @SuppressWarnings({"deprecation", "StickyBroadcast", "MissingPermission"})
  private void addHdmiDevice() {
    ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_DTS_HD);
    ShadowAudioTrack.addDirectPlaybackSupport(
        new AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_DTS_HD)
            .setSampleRate(AudioCapabilities.DEFAULT_SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build(),
        new android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_UNKNOWN)
            .setFlags(0)
            .build());
    AudioDeviceInfoBuilder hdmiDeviceBuilder =
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_HDMI);
    if (SDK_INT >= 33) {
      ImmutableList<AudioProfile> expectedProfiles =
          ImmutableList.of(
              AudioProfileBuilder.newBuilder()
                  .setFormat(AudioFormat.ENCODING_DTS_HD)
                  .setSamplingRates(new int[] {48_000})
                  .setChannelMasks(
                      new int[] {Util.getAudioTrackChannelConfig(DEFAULT_MAX_CHANNEL_COUNT)})
                  .setChannelIndexMasks(new int[] {})
                  .setEncapsulationType(AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE)
                  .build(),
              AudioProfileBuilder.newBuilder()
                  .setFormat(AudioFormat.ENCODING_PCM_16BIT)
                  .setSamplingRates(new int[] {48_000})
                  .setChannelMasks(new int[] {AudioFormat.CHANNEL_OUT_STEREO})
                  .setChannelIndexMasks(new int[] {})
                  .setEncapsulationType(AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE)
                  .build());
      hdmiDeviceBuilder.setProfiles(expectedProfiles);
    }
    hdmiDevice = hdmiDeviceBuilder.build();
    getShadowAudioManager()
        .addOutputDevice(checkNotNull(hdmiDevice), /* notifyAudioDeviceCallbacks= */ true);
    getShadowAudioManager().addOutputDeviceWithDirectProfiles(checkNotNull(hdmiDevice));
    Intent intent = new Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG);
    intent.putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 1);
    intent.putExtra(
        AudioManager.EXTRA_ENCODINGS,
        new int[] {MimeTypes.getEncoding(MimeTypes.AUDIO_DTS_HD, /* codec= */ null)});
    intent.putExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, DEFAULT_MAX_CHANNEL_COUNT);
    ApplicationProvider.getApplicationContext().sendStickyBroadcast(intent);

    shadowOf(Looper.getMainLooper()).idle();
  }

  // Adding the permission to the test AndroidManifest.xml doesn't work to appease lint. The
  // deprecated sendStickyBroadcast is needed to simulate the sticky HDMI audio plug broadcast.
  @SuppressWarnings({"deprecation", "StickyBroadcast", "MissingPermission"})
  private void removeHdmiDevice() {
    if (hdmiDevice != null) {
      ShadowAudioTrack.clearAllowedNonPcmEncodings();
      ShadowAudioTrack.clearDirectPlaybackSupportedFormats();
      getShadowAudioManager().removeOutputDeviceWithDirectProfiles(hdmiDevice);
      getShadowAudioManager()
          .removeOutputDevice(checkNotNull(hdmiDevice), /* notifyAudioDeviceCallbacks= */ true);

      getShadowAudioManager().removeOutputDeviceWithDirectProfiles(hdmiDevice);
      hdmiDevice = null;
    }
    Intent intent = new Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG);
    intent.putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 0);
    ApplicationProvider.getApplicationContext().sendStickyBroadcast(intent);

    shadowOf(Looper.getMainLooper()).idle();
  }

  private void addBluetoothDevice() {
    // For API 33+, AudioManager.getDirectProfilesForAttributes returns the AudioProfile for the
    // routed device. To simulate the Bluetooth is connected and routed, we need to remove the
    // profile of the HDMI device, which means that the HDMI device is no longer routed, but
    // still be connected.
    removeHdmiDevice();
    AudioDeviceInfoBuilder bluetoothDeviceBuilder =
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
    if (SDK_INT >= 33) {
      bluetoothDeviceBuilder.setProfiles(ImmutableList.of(createPcmProfile()));
    }
    bluetoothDevice = bluetoothDeviceBuilder.build();
    getShadowAudioManager()
        .addOutputDevice(checkNotNull(bluetoothDevice), /* notifyAudioDeviceCallbacks= */ true);
    getShadowAudioManager().addOutputDeviceWithDirectProfiles(checkNotNull(bluetoothDevice));

    shadowOf(Looper.getMainLooper()).idle();
  }

  private void removeBluetoothDevice() {
    if (bluetoothDevice != null) {
      // Add back the HDMI device back as the routed device to simulate that the bluetooth device
      // has gone and is no longer routed.
      addHdmiDevice();
      getShadowAudioManager().removeOutputDeviceWithDirectProfiles(checkNotNull(bluetoothDevice));
      getShadowAudioManager()
          .removeOutputDevice(
              checkNotNull(bluetoothDevice), /* notifyAudioDeviceCallbacks= */ true);
      bluetoothDevice = null;
    }

    shadowOf(Looper.getMainLooper()).idle();
  }

  private static ShadowUIModeManager getShadowUiModeManager() {
    return shadowOf(
        (UiModeManager)
            ApplicationProvider.getApplicationContext().getSystemService(Context.UI_MODE_SERVICE));
  }

  private static ShadowAudioManager getShadowAudioManager() {
    return shadowOf(
        (AudioManager)
            ApplicationProvider.getApplicationContext().getSystemService(Context.AUDIO_SERVICE));
  }

  @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
  @RequiresApi(33)
  private static AudioProfile createPcmProfile() {
    return AudioProfileBuilder.newBuilder()
        .setFormat(AudioFormat.ENCODING_PCM_16BIT)
        .setSamplingRates(new int[] {48_000})
        .setChannelMasks(new int[] {AudioFormat.CHANNEL_OUT_STEREO})
        .setChannelIndexMasks(new int[] {})
        .setEncapsulationType(AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE)
        .build();
  }

  /** Creates a one second silence buffer for 44.1 kHz stereo 16-bit audio. */
  private static ByteBuffer create1Sec44100HzSilenceBuffer() {
    return ByteBuffer.allocateDirect(
            SAMPLE_RATE_44_1 * CHANNEL_COUNT_STEREO * BYTES_PER_FRAME_16_BIT)
        .order(ByteOrder.nativeOrder());
  }

  /** Creates a non-silent buffer of the given duration for 44.1 kHz stereo 16-bit audio. */
  private static ByteBuffer create44100HzNoiseBuffer(int durationMs) {
    int frameCount = (SAMPLE_RATE_44_1 * durationMs) / 1000;
    int byteCount = frameCount * CHANNEL_COUNT_STEREO * BYTES_PER_FRAME_16_BIT;
    ByteBuffer buffer = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder());
    for (int i = 0; i < frameCount * CHANNEL_COUNT_STEREO; i++) {
      buffer.putShort((short) 0x1000);
    }
    buffer.flip();
    return buffer;
  }

  private void setUpPositionControlledAudioSink(
      AtomicLong playoutPositionUs, AudioSink.Listener listener) {
    defaultAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(new DefaultAudioProcessorChain())
            .setAudioOutputProvider(createPositionControllingAudioOutputProvider(playoutPositionUs))
            .build();
    defaultAudioSink.setListener(listener);
  }

  private static AudioOutputProvider createPositionControllingAudioOutputProvider(
      AtomicLong playoutPositionUs) {
    return new ForwardingAudioOutputProvider(
        new AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext())
            .build()) {
      @Override
      public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
        playoutPositionUs.set(0L);
        return new ForwardingAudioOutput(super.getAudioOutput(config)) {
          @Override
          public long getPositionUs() {
            return playoutPositionUs.get();
          }
        };
      }
    };
  }

  private static AudioOutputProvider createByteCountingAudioOutputProvider(
      AtomicLong totalBytesWritten) {
    return new ForwardingAudioOutputProvider(
        new AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext())
            .build()) {
      @Override
      public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
        return new ForwardingAudioOutput(super.getAudioOutput(config)) {
          @Override
          public boolean write(
              ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
              throws WriteException {
            int remainingBefore = buffer.remaining();
            boolean result = super.write(buffer, encodedAccessUnitCount, presentationTimeUs);
            totalBytesWritten.addAndGet(remainingBefore - buffer.remaining());
            return result;
          }
        };
      }
    };
  }

  /**
   * Returns an {@link AudioOutputProvider} that stores the {@link AudioOutputProvider.FormatConfig}
   * it is asked to create an output config for.
   */
  private static AudioOutputProvider createFormatConfigCapturingAudioOutputProvider(
      AtomicReference<AudioOutputProvider.FormatConfig> capturedFormatConfig) {
    return new ForwardingAudioOutputProvider(
        new AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext())
            .build()) {
      @Override
      public OutputConfig getOutputConfig(FormatConfig formatConfig) {
        capturedFormatConfig.set(formatConfig);
        // Return a fixed config so that the result doesn't depend on which formats the
        // underlying provider supports.
        return new OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE_44_1)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setBufferSize(SAMPLE_RATE_44_1 * CHANNEL_COUNT_STEREO * BYTES_PER_FRAME_16_BIT)
            .build();
      }
    };
  }

  private static AudioOutputProvider createStubAudioOutputProvider() {
    return new AudioOutputProvider() {
      @Override
      public FormatSupport getFormatSupport(FormatConfig formatConfig) {
        throw new UnsupportedOperationException();
      }

      @Override
      public OutputConfig getOutputConfig(FormatConfig formatConfig) {
        throw new UnsupportedOperationException();
      }

      @Override
      public AudioOutput getAudioOutput(OutputConfig config) {
        throw new UnsupportedOperationException();
      }

      @Override
      public void addListener(Listener listener) {}

      @Override
      public void removeListener(Listener listener) {}

      @Override
      public void release() {}
    };
  }

  private interface ThrowingBooleanMethod {
    boolean run() throws Exception;
  }

  private static void retryUntilTrue(ThrowingBooleanMethod booleanMethod) throws Exception {
    long timeoutTimeMs = System.currentTimeMillis() + TIMEOUT_MS;
    while (!booleanMethod.run()) {
      if (System.currentTimeMillis() >= timeoutTimeMs) {
        throw new TimeoutException();
      }
    }
  }

  private static final class ArrayAudioBufferSink implements TeeAudioProcessor.AudioBufferSink {

    private byte[] output;

    public ArrayAudioBufferSink() {
      output = new byte[0];
    }

    @Override
    public void flush(int sampleRateHz, int channelCount, int encoding) {
      output = new byte[0];
    }

    @Override
    public void handleBuffer(ByteBuffer buffer) {
      int position = buffer.position();
      int remaining = buffer.remaining();
      output = Arrays.copyOf(output, output.length + remaining);
      buffer.get(output, 0, remaining);
      buffer.position(position);
    }
  }

  private static final class TrackingAudioProcessor extends BaseAudioProcessor {

    private int configureCount;
    private int flushCount;
    private int resetCount;
    private StreamMetadata lastStreamMetadata = StreamMetadata.DEFAULT;

    @CanIgnoreReturnValue
    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat inputAudioFormat) {
      configureCount++;
      return inputAudioFormat;
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
      int remaining = inputBuffer.remaining();
      if (remaining == 0) {
        return;
      }
      replaceOutputBuffer(remaining).put(inputBuffer).flip();
    }

    @Override
    protected void onFlush(StreamMetadata streamMetadata) {
      flushCount++;
      lastStreamMetadata = streamMetadata;
    }

    @Override
    protected void onReset() {
      resetCount++;
    }
  }
}
