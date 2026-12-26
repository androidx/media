/*
 * Copyright (C) 2020 The Android Open Source Project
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

import static androidx.media3.exoplayer.DecoderReuseEvaluation.DISCARD_REASON_AUDIO_ENCODING_CHANGED;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.DISCARD_REASON_DRM_SESSION_CHANGED;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.DISCARD_REASON_REUSE_NOT_IMPLEMENTED;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_NO;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_YES_WITH_FLUSH;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.format;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.sample;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.media.AudioFormat;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.media3.exoplayer.CodecParameters;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.RendererCapabilities.Capabilities;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSession;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecAdapter;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.ImmutableIntArray;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.MediaCodecInfoBuilder;
import org.robolectric.shadows.ShadowMediaCodecList;

/** Unit tests for {@link MediaCodecAudioRenderer} */
@RunWith(AndroidJUnit4.class)
public class MediaCodecAudioRendererTest {
  @Rule public final MockitoRule mockito = MockitoJUnit.rule();
  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  /** Payload for Ogg ID Header Page in accordance with RFC 7845. */
  private static final byte[] OGG_OPUS_ID_HEADER_PAYLOAD =
      TestUtil.createByteArray(
          0x4F, 0x70, 0x75, 0x73, 0x48, 0x65, 0x61, 0x64, 0x1, 0x2, 0x38, 0x1, 0x80, 0xBB, 0x0, 0x0,
          0x0, 0x0, 0x0);

  private static final byte[] SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA =
      TestUtil.createByteArray(0x0, 0x0, 0x0, 0x1, 0x64, 0xA, 0x2C, 0x2A, 0x0, 0x0, 0x0, 0x0, 0x0);
  private static final byte[] SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA =
      ByteBuffer.allocate(13)
          .putInt(1)
          .put((byte) 0x64)
          .order(ByteOrder.LITTLE_ENDIAN)
          .putLong(5_000_000L) // 240 samples at 48 kHz.
          .array();
  private static final Format AUDIO_AAC =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_AAC)
          .setPcmEncoding(C.ENCODING_PCM_16BIT)
          .setChannelCount(2)
          .setSampleRate(44100)
          .setEncoderDelay(100)
          .setEncoderPadding(150)
          .build();
  private static final Format AUDIO_OPUS =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_OPUS)
          .setChannelCount(2)
          .setSampleRate(48000)
          .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
          .build();
  private static final AudioOffloadSupport AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_NOT_SUPPORTED =
      new AudioOffloadSupport.Builder()
          .setIsFormatSupported(true)
          .setIsGaplessSupported(false)
          .build();
  private static final AudioOffloadSupport AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED =
      new AudioOffloadSupport.Builder()
          .setIsFormatSupported(true)
          .setIsGaplessSupported(true)
          .build();
  private static final AudioOffloadSupport AUDIO_OFFLOAD_PCM_SUPPORTED =
      new AudioOffloadSupport.Builder()
          .setIsFormatSupported(true)
          .setIsGaplessSupported(true)
          .setIsSpeedChangeSupported(true)
          .build();
  private static final RendererConfiguration
      RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED =
          new RendererConfiguration(
              AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
              /* tunneling= */ false);
  private static final RendererConfiguration RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED =
      new RendererConfiguration(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED, /* tunneling= */ false);

  private final AtomicReference<AudioSink.Listener> audioSinkListener = new AtomicReference<>();
  private final List<MediaCodecAudioRenderer> renderersToRelease = new ArrayList<>();

  private MediaCodecAudioRenderer mediaCodecAudioRenderer;
  private DefaultMediaCodecAdapterFactory codecAdapterFactory;
  private MediaCodecSelector mediaCodecSelector;
  private @Nullable HandlerThread callbackThread;
  private @Nullable HandlerThread queueingThread;

  @Mock private AudioSink audioSink;
  @Mock private AudioRendererEventListener audioRendererEventListener;
  @Mock private RendererCapabilities.Listener rendererCapabilitiesListener;

  @Before
  public void setUp() throws Exception {
    // audioSink isEnded can always be true because the MediaCodecAudioRenderer isEnded =
    // super.isEnded && audioSink.isEnded.
    when(audioSink.isEnded()).thenReturn(true);
    when(audioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(audioSink.supportsFormat(any()))
        .thenAnswer(invocation -> {
          Format format = invocation.getArgument(/* index= */ 0, Format.class);
          return MimeTypes.AUDIO_RAW.equals(format.sampleMimeType)
              && format.pcmEncoding == C.ENCODING_PCM_16BIT;
        });
    when(audioSink.getFormatOffloadSupport(any()))
        .thenReturn(AudioOffloadSupport.DEFAULT_UNSUPPORTED);
    doAnswer(invocation -> {
          audioSinkListener.set(invocation.getArgument(0, AudioSink.Listener.class));
          return null;
        })
        .when(audioSink)
        .setListener(any(AudioSink.Listener.class));
    mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
            Collections.singletonList(
                MediaCodecInfo.newInstance(
                    /* name= */ "name",
                    /* mimeType= */ mimeType,
                    /* codecMimeType= */ mimeType,
                    /* capabilities= */ null,
                    /* hardwareAccelerated= */ false,
                    /* softwareOnly= */ true,
                    /* vendor= */ false));

    Handler eventHandler = new Handler(Looper.getMainLooper());
    codecAdapterFactory =
        new DefaultMediaCodecAdapterFactory(
            ApplicationProvider.getApplicationContext(),
            () -> {
              callbackThread = new HandlerThread("MCARTest:MediaCodecAsyncAdapter");
              return callbackThread;
            },
            () -> {
              queueingThread = new HandlerThread("MCARTest:MediaCodecQueueingThread");
              return queueingThread;
            });
    mediaCodecAudioRenderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            codecAdapterFactory,
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            eventHandler,
            audioRendererEventListener,
            audioSink);
    mediaCodecAudioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
  }

  @After
  public void tearDown() throws Exception {
    Throwable firstError = null;
    for (MediaCodecAudioRenderer renderer : renderersToRelease) {
      try {
        if (renderer.getState() == Renderer.STATE_STARTED) {
          renderer.stop();
        }
      } catch (Throwable t) {
        firstError = recordError(firstError, t);
      }
      try {
        if (renderer.getState() == Renderer.STATE_ENABLED) {
          renderer.disable();
        }
      } catch (Throwable t) {
        firstError = recordError(firstError, t);
      }
      try {
        renderer.reset();
      } catch (Throwable t) {
        firstError = recordError(firstError, t);
      }
      try {
        renderer.release();
      } catch (Throwable t) {
        firstError = recordError(firstError, t);
      }
    }
    renderersToRelease.clear();
    ShadowMediaCodecList.reset();
    MediaCodecUtil.clearDecoderInfoCache();
    if (firstError instanceof Exception) {
      throw (Exception) firstError;
    } else if (firstError instanceof Error) {
      throw (Error) firstError;
    } else if (firstError != null) {
      throw new RuntimeException(firstError);
    }
  }

  @Test
  public void onOutputFormatChanged_withChannelMask_configuresAudioSinkWithChannelMask()
      throws Exception {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(6)
            .setSampleRate(44100)
            .build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ format,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_COUNT, 6);
    mediaFormat.setInteger(MediaFormat.KEY_SAMPLE_RATE, 44100);
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_MASK, AudioFormat.CHANNEL_OUT_5POINT1);

    mediaCodecAudioRenderer.onOutputFormatChanged(format, mediaFormat);

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink, atLeastOnce()).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.channelMask)
        .isEqualTo(AudioFormat.CHANNEL_OUT_5POINT1);
  }

  @Test
  public void onOutputFormatChanged_withMismatchedChannelCountAndMask_dropsChannelMask()
      throws Exception {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(6)
            .setSampleRate(44100)
            .build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ format,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_COUNT, 2);
    mediaFormat.setInteger(MediaFormat.KEY_SAMPLE_RATE, 44100);
    // 5.1 mask has 6 bits, but count is 2.
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_MASK, AudioFormat.CHANNEL_OUT_5POINT1);

    mediaCodecAudioRenderer.onOutputFormatChanged(format, mediaFormat);

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink, atLeastOnce()).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.channelMask).isEqualTo(Format.NO_VALUE);
  }

  @Test
  public void render_configuresAudioSink_afterFormatChange() throws Exception {
    Format changedFormat = AUDIO_AAC.buildUpon().setSampleRate(48_000).setEncoderDelay(400).build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100, C.BUFFER_FLAG_KEY_FRAME),
                format(changedFormat),
                oneByteSample(/* timeUs= */ 150, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC, changedFormat},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    mediaCodecAudioRenderer.render(/* positionUs= */ 250, SystemClock.elapsedRealtime() * 1000);
    mediaCodecAudioRenderer.setCurrentStreamFinal();

    int positionUs = 500;
    do {
      mediaCodecAudioRenderer.render(positionUs, SystemClock.elapsedRealtime() * 1000);
      positionUs += 250;
    } while (!mediaCodecAudioRenderer.isEnded());

    ArgumentCaptor<AudioSink.AudioSinkConfig> configs =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink, times(2)).configure(configs.capture());
    assertThat(configs.getAllValues().stream().map(config -> config.format))
        .containsExactly(getAudioSinkFormat(AUDIO_AAC), getAudioSinkFormat(changedFormat))
        .inOrder();
  }

  @Test
  public void render_configuresAudioSink_afterGaplessFormatChange() throws Exception {
    Format changedFormat =
        AUDIO_AAC.buildUpon().setEncoderDelay(400).setEncoderPadding(232).build();

    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100, C.BUFFER_FLAG_KEY_FRAME),
                format(changedFormat),
                oneByteSample(/* timeUs= */ 150, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC, changedFormat},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    mediaCodecAudioRenderer.render(/* positionUs= */ 250, SystemClock.elapsedRealtime() * 1000);
    mediaCodecAudioRenderer.setCurrentStreamFinal();

    int positionUs = 500;
    do {
      mediaCodecAudioRenderer.render(positionUs, SystemClock.elapsedRealtime() * 1000);
      positionUs += 250;
    } while (!mediaCodecAudioRenderer.isEnded());

    ArgumentCaptor<AudioSink.AudioSinkConfig> configs =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink, times(2)).configure(configs.capture());
    assertThat(configs.getAllValues().stream().map(config -> config.format))
        .containsExactly(getAudioSinkFormat(AUDIO_AAC), getAudioSinkFormat(changedFormat))
        .inOrder();
  }

  @Test
  public void render_throwsExoPlaybackExceptionJustOnce_whenSet() throws Exception {
    MediaCodecAudioRenderer exceptionThrowingRenderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            mediaCodecSelector,
            /* eventHandler= */ null,
            /* eventListener= */ null) {
          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat)
              throws ExoPlaybackException {
            super.onOutputFormatChanged(format, mediaFormat);
            if (!format.equals(AUDIO_AAC)) {
              setPendingPlaybackException(
                  ExoPlaybackException.createForRenderer(
                      new AudioSink.ConfigurationException("Test", format),
                      "rendererName",
                      /* rendererIndex= */ 0,
                      format,
                      C.FORMAT_HANDLED,
                      /* mediaPeriodId= */ null,
                      /* isRecoverable= */ false,
                      PlaybackException.ERROR_CODE_UNSPECIFIED));
            }
          }
        };

    Format changedFormat = AUDIO_AAC.buildUpon().setSampleRate(32_000).build();

    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    exceptionThrowingRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    exceptionThrowingRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC, changedFormat},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    exceptionThrowingRenderer.start();
    exceptionThrowingRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    exceptionThrowingRenderer.render(/* positionUs= */ 250, SystemClock.elapsedRealtime() * 1000);

    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_COUNT, 2);
    mediaFormat.setInteger(MediaFormat.KEY_SAMPLE_RATE, 32_000);
    // Simulating the exception being thrown when not traceable back to render.
    exceptionThrowingRenderer.onOutputFormatChanged(changedFormat, mediaFormat);

    assertThrows(
        ExoPlaybackException.class,
        () ->
            exceptionThrowingRenderer.render(
                /* positionUs= */ 500, SystemClock.elapsedRealtime() * 1000));

    // Doesn't throw an exception because it's cleared after being thrown in the previous call to
    // render.
    exceptionThrowingRenderer.render(/* positionUs= */ 750, SystemClock.elapsedRealtime() * 1000);
  }

  @Test
  public void render_passthroughAndEndOfStreamWriteFails_throwsWriteError() throws Exception {
    // The sink supports the encoded format directly, so it is passed through without offload.
    when(audioSink.supportsFormat(AUDIO_AAC)).thenReturn(true);
    enableRendererWithSingleSampleStream(RendererConfiguration.DEFAULT, AUDIO_AAC);
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    // Once the stream has ended, each render plays the sink to the end of the stream again.
    doThrow(
            new AudioSink.WriteException(
                /* errorCode= */ 1, AUDIO_AAC, /* isRecoverable= */ true, /* isOffload= */ false))
        .when(audioSink)
        .playToEndOfStream();

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED);
  }

  @Test
  public void render_offloadAndEndOfStreamWriteFails_throwsOffloadWriteError() throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    enableRendererWithSingleSampleStream(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED, AUDIO_AAC);
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    // Once the stream has ended, each render plays the sink to the end of the stream again.
    doThrow(
            new AudioSink.WriteException(
                /* errorCode= */ 1, AUDIO_AAC, /* isRecoverable= */ true, /* isOffload= */ true))
        .when(audioSink)
        .playToEndOfStream();

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED);
  }

  @Test
  public void render_offloadPreferredAndNonOffloadEndOfStreamWriteFails_throwsWriteError()
      throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    // The renderer is configured to prefer offload, but the non-offload error code is expected
    // because the error code only depends on the WriteException from the sink.
    enableRendererWithSingleSampleStream(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED, AUDIO_AAC);
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    // Once the stream has ended, each render plays the sink to the end of the stream again.
    doThrow(
            new AudioSink.WriteException(
                /* errorCode= */ 1, AUDIO_AAC, /* isRecoverable= */ true, /* isOffload= */ false))
        .when(audioSink)
        .playToEndOfStream();

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED);
  }

  @Test
  public void render_nonBypassAndOffloadEndOfStreamWriteFails_throwsOffloadWriteError()
      throws Exception {
    // Bypass is disabled, but the offload error code is expected because the error code only
    // depends on the WriteException from the sink.
    enableRendererWithSingleSampleStream(RendererConfiguration.DEFAULT, AUDIO_AAC);
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }
    // Once the stream has ended, each render plays the sink to the end of the stream again.
    doThrow(
            new AudioSink.WriteException(
                /* errorCode= */ 1, AUDIO_AAC, /* isRecoverable= */ true, /* isOffload= */ true))
        .when(audioSink)
        .playToEndOfStream();

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED);
  }

  @Test
  public void render_audioSinkInitFailsForOffload_throwsOffloadInitError() throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    when(audioSink.handleBuffer(any(), anyLong(), anyInt()))
        .thenThrow(
            new AudioSink.InitializationException(
                "Test",
                /* audioTrackState= */ 0,
                AUDIO_AAC,
                /* isRecoverable= */ true,
                /* isOffload= */ true,
                /* cause= */ null));
    enableRendererWithSingleSampleStream(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED, AUDIO_AAC);

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED);
  }

  @Test
  public void render_offloadPreferredAndNonOffloadInitFails_throwsInitError() throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    when(audioSink.handleBuffer(any(), anyLong(), anyInt()))
        .thenThrow(
            new AudioSink.InitializationException(
                "Test",
                /* audioTrackState= */ 0,
                AUDIO_AAC,
                /* isRecoverable= */ true,
                /* isOffload= */ false,
                /* cause= */ null));
    // The renderer is configured to prefer offload, but the non-offload error code is expected
    // because the error code only depends on the InitializationException from the sink.
    enableRendererWithSingleSampleStream(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED, AUDIO_AAC);

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode).isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED);
  }

  @Test
  public void render_nonBypassAndOffloadInitFails_throwsOffloadInitError() throws Exception {
    when(audioSink.handleBuffer(any(), anyLong(), anyInt()))
        .thenThrow(
            new AudioSink.InitializationException(
                "Test",
                /* audioTrackState= */ 0,
                AUDIO_AAC,
                /* isRecoverable= */ true,
                /* isOffload= */ true,
                /* cause= */ null));
    // Bypass is disabled, but the offload error code is expected because the error code only
    // depends on the InitializationException from the sink.
    enableRendererWithSingleSampleStream(RendererConfiguration.DEFAULT, AUDIO_AAC);

    ExoPlaybackException exception =
        assertThrows(ExoPlaybackException.class, this::renderUntilEnded);

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED);
  }

  @Test
  public void render_audioSinkWriteFailsForOffload_throwsOffloadWriteError() throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    when(audioSink.handleBuffer(any(), anyLong(), anyInt()))
        .thenThrow(
            new AudioSink.WriteException(
                /* errorCode= */ 1, AUDIO_AAC, /* isRecoverable= */ true, /* isOffload= */ true));
    enableRendererWithSingleSampleStream(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED, AUDIO_AAC);

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED);
  }

  @Test
  public void render_offloadPreferredAndNonOffloadWriteFails_throwsWriteError() throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    when(audioSink.handleBuffer(any(), anyLong(), anyInt()))
        .thenThrow(
            new AudioSink.WriteException(
                /* errorCode= */ 1, AUDIO_AAC, /* isRecoverable= */ true, /* isOffload= */ false));
    // The renderer is configured to prefer offload, but the non-offload error code is expected
    // because the error code only depends on the WriteException from the sink.
    enableRendererWithSingleSampleStream(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED, AUDIO_AAC);

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0));

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED);
  }

  @Test
  public void render_nonBypassAndOffloadWriteFails_throwsOffloadWriteError() throws Exception {
    when(audioSink.handleBuffer(any(), anyLong(), anyInt()))
        .thenThrow(
            new AudioSink.WriteException(
                /* errorCode= */ 1, AUDIO_AAC, /* isRecoverable= */ true, /* isOffload= */ true));
    // Bypass is disabled, but the offload error code is expected because the error code only
    // depends on the WriteException from the sink.
    enableRendererWithSingleSampleStream(RendererConfiguration.DEFAULT, AUDIO_AAC);

    ExoPlaybackException exception =
        assertThrows(ExoPlaybackException.class, this::renderUntilEnded);

    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED);
  }

  @Test
  public void render_callsAudioRendererEventListener_whenAudioSinkListenerOnAudioSinkErrorIsCalled()
      throws Exception {
    Format format = AUDIO_AAC;
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ format,
            ImmutableList.of(END_OF_STREAM_ITEM));
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    final ArgumentCaptor<AudioSink.Listener> listenerCaptor =
        ArgumentCaptor.forClass(AudioSink.Listener.class);
    verify(audioSink, atLeastOnce()).setListener(listenerCaptor.capture());
    AudioSink.Listener audioSinkListener = listenerCaptor.getValue();

    Exception error =
        new AudioSink.WriteException(
            /* errorCode= */ 1,
            new Format.Builder().build(),
            /* isRecoverable= */ true,
            /* isOffload= */ false);
    audioSinkListener.onAudioSinkError(error);

    shadowOf(Looper.getMainLooper()).idle();
    verify(audioRendererEventListener).onAudioSinkError(error);
  }

  @Test
  public void
      renderer_callsRendererCapabilitiesListener_whenAudioSinkListenerOnAudioCapabilitiesChangedIsCalled()
          throws Exception {
    Format format = AUDIO_AAC;
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ format,
            ImmutableList.of(END_OF_STREAM_ITEM));
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    final ArgumentCaptor<AudioSink.Listener> listenerCaptor =
        ArgumentCaptor.forClass(AudioSink.Listener.class);
    verify(audioSink, atLeastOnce()).setListener(listenerCaptor.capture());
    AudioSink.Listener audioSinkListener = listenerCaptor.getValue();
    mediaCodecAudioRenderer.getCapabilities().setListener(rendererCapabilitiesListener);

    audioSinkListener.onAudioCapabilitiesChanged();

    shadowOf(Looper.getMainLooper()).idle();
    verify(rendererCapabilitiesListener).onRendererCapabilitiesChanged(mediaCodecAudioRenderer);
  }

  @Test
  public void render_replaceStream_configuresAudioSinkWithOutputPeriodAndOffset() throws Exception {
    checkAudioSinkAfterStreamReplacement(/* removeFirstPeriod= */ false);
  }

  @Test
  public void render_replaceStreamWithFirstPeriodRemoved_usesRemainingPeriod() throws Exception {
    checkAudioSinkAfterStreamReplacement(/* removeFirstPeriod= */ true);
  }

  private void checkAudioSinkAfterStreamReplacement(boolean removeFirstPeriod) throws Exception {
    // With the synchronous adapter, the first render reads the input before draining its output.
    codecAdapterFactory.forceDisableAsynchronous();
    FakeSampleStream fakeSampleStream1 =
        createFakeSampleStream(
            AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_000),
                END_OF_STREAM_ITEM));
    FakeSampleStream fakeSampleStream2 =
        createFakeSampleStream(
            AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 1_000_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_001_000),
                END_OF_STREAM_ITEM));
    FakeTimeline.TimelineWindowDefinition firstWindow =
        new FakeTimeline.TimelineWindowDefinition.Builder().setUid("first").build();
    FakeTimeline.TimelineWindowDefinition secondWindow =
        new FakeTimeline.TimelineWindowDefinition.Builder().setUid("second").build();
    FakeTimeline timeline = new FakeTimeline(firstWindow, secondWindow);
    mediaCodecAudioRenderer.setTimeline(timeline);
    MediaSource.MediaPeriodId firstPeriodId =
        new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0));
    MediaSource.MediaPeriodId secondPeriodId =
        new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(1));
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        firstPeriodId);

    mediaCodecAudioRenderer.start();
    while (!mediaCodecAudioRenderer.hasReadStreamToEnd()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    verify(audioSink, never()).configure(any());
    mediaCodecAudioRenderer.replaceStream(
        new Format[] {AUDIO_AAC},
        fakeSampleStream2,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        secondPeriodId);
    if (removeFirstPeriod) {
      mediaCodecAudioRenderer.setTimeline(new FakeTimeline(secondWindow));
    }
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    renderUntilEnded();

    ArgumentCaptor<AudioSink.AudioSinkConfig> configs =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrderAudioSink = inOrder(audioSink);
    inOrderAudioSink.verify(audioSink).setOutputStreamOffsetUs(0);
    inOrderAudioSink.verify(audioSink).configure(configs.capture());
    inOrderAudioSink.verify(audioSink).setOutputStreamOffsetUs(1_000_000);
    inOrderAudioSink.verify(audioSink).configure(configs.capture());
    assertThat(configs.getAllValues().stream().map(config -> config.mediaPeriodId))
        .containsExactly(removeFirstPeriod ? secondPeriodId : firstPeriodId, secondPeriodId)
        .inOrder();
  }

  @Test
  public void supportsFormat_withEac3JocMediaAndEac3Decoder_returnsTrue() throws Exception {
    Format mediaFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setCodecs(MimeTypes.CODEC_E_AC3_JOC)
            .build();
    MediaCodecSelector mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
            !mimeType.equals(MimeTypes.AUDIO_E_AC3)
                ? ImmutableList.of()
                : ImmutableList.of(
                    MediaCodecInfo.newInstance(
                        /* name= */ "eac3-codec",
                        /* mimeType= */ mimeType,
                        /* codecMimeType= */ mimeType,
                        /* capabilities= */ null,
                        /* hardwareAccelerated= */ false,
                        /* softwareOnly= */ true,
                        /* vendor= */ false));
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    @Capabilities int capabilities = renderer.supportsFormat(mediaFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_withOffloadConfiguredWithoutOffloadSupport_setsOffloadModeDisabled()
      throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AudioOffloadSupport.DEFAULT_UNSUPPORTED);
    Format format = AUDIO_AAC.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.setCurrentStreamFinal();

    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_encodedFormatWithPcmOffloadPreferred_decodesAndSetsPcmOffloadModeOnSink()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format format = AUDIO_AAC.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build();
    when(audioSink.getFormatOffloadSupport(format))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    enableAndStartRendererWithPcmOffloadPreferred(format);

    renderUntilEnded();

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_rawPcmWithPcmOffloadPreferred_setsPcmOffloadModeOnSink() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format rawPcmFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    enableAndStartRendererWithPcmOffloadPreferred(rawPcmFormat);

    renderUntilEnded();

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void
      onOutputFormatChanged_encodedFormatDecryptOnlyWithPcmOffloadPreferred_setsOffloadModeDisabledOnSink()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    enableAndStartRendererWithPcmOffloadPreferred(AUDIO_AAC);
    MediaCodecInfo rawCodecInfo =
        MediaCodecInfo.newInstance(
            /* name= */ "raw-decoder",
            /* mimeType= */ MimeTypes.AUDIO_RAW,
            /* codecMimeType= */ MimeTypes.AUDIO_RAW,
            /* capabilities= */ null,
            /* hardwareAccelerated= */ false,
            /* softwareOnly= */ true,
            /* vendor= */ false);
    // Configuring a raw codec for an encoded format makes the renderer use the codec for decryption
    // only, so the encoded format is passed to the sink.
    MediaCodecAdapter.Configuration unusedCodecConfiguration =
        mediaCodecAudioRenderer.getMediaCodecConfiguration(
            rawCodecInfo, AUDIO_AAC, /* crypto= */ null, /* codecOperatingRate= */ -1f);

    mediaCodecAudioRenderer.onOutputFormatChanged(AUDIO_AAC, /* mediaFormat= */ null);

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
    verify(audioSink, never()).setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.sampleMimeType).isEqualTo(MimeTypes.AUDIO_AAC);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_encodedFormatPassthroughWithPcmOffloadPreferred_setsOffloadModeDisabledOnSink()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    when(audioSink.supportsFormat(AUDIO_AAC)).thenReturn(true);
    enableAndStartRendererWithPcmOffloadPreferred(AUDIO_AAC);

    renderUntilEnded();

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
    verify(audioSink, never()).setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_pcmOffloadPreferredWithFlagDisabled_setsOffloadModeDisabledOnSink()
      throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    enableAndStartRendererWithPcmOffloadPreferred(AUDIO_AAC);

    renderUntilEnded();

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void disable_afterPcmOffload_clearsOffloadModeOnSharedSink() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    List<Boolean> capturedEnableOffload = new ArrayList<>();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext())
                .build()) {
          @Override
          public OutputConfig getOutputConfig(FormatConfig formatConfig)
              throws ConfigurationException {
            capturedEnableOffload.add(formatConfig.enableOffload);
            return super.getOutputConfig(formatConfig);
          }
        };
    DefaultAudioSink sharedAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(audioOutputProvider)
            .build();
    MediaCodecAudioRenderer renderer = createRendererWithAudioSink(sharedAudioSink);
    Format rawPcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, /* channels= */ 2, /* sampleRate= */ 44_100);
    enableWithConfiguration(renderer, RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED, rawPcmFormat);
    renderer.onOutputFormatChanged(rawPcmFormat, /* mediaFormat= */ null);

    renderer.disable();
    // Simulate a DecoderAudioRenderer configuring the shared sink without calling setOffloadMode().
    sharedAudioSink.configure(new AudioSink.AudioSinkConfig.Builder(rawPcmFormat).build());

    assertThat(capturedEnableOffload).containsExactly(true, false).inOrder();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_withOffloadConfiguredWithoutGaplessOffloadSupport_setsOffloadModeDisabled()
      throws Exception {
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_NOT_SUPPORTED);
    Format format = AUDIO_AAC.buildUpon().setEncoderDelay(100).setEncoderPadding(100).build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.setCurrentStreamFinal();

    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_replaceStreamWithOffloadSupport_setsOffloadModeEnabled() throws Exception {
    when(audioSink.getFormatOffloadSupport(any()))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_NOT_SUPPORTED);
    Format format1 = AUDIO_AAC.buildUpon().setEncoderDelay(100).setEncoderPadding(100).build();
    Format format2 = AUDIO_AAC.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build();
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format1,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format2,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 1_000_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_001_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId = new MediaSource.MediaPeriodId(new Object());
    mediaCodecAudioRenderer.enable(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
        new Format[] {format1},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId);
    mediaCodecAudioRenderer.start();
    while (!mediaCodecAudioRenderer.hasReadStreamToEnd()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    mediaCodecAudioRenderer.replaceStream(
        new Format[] {format2},
        fakeSampleStream2,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        mediaPeriodId);
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
    inOrder
        .verify(audioSink)
        .setOffloadMode(AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void render_replaceStreamWithoutGaplessSupport_setsOffloadModeDisabled() throws Exception {
    when(audioSink.getFormatOffloadSupport(any()))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_NOT_SUPPORTED);
    Format format1 = AUDIO_AAC.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build();
    Format format2 = AUDIO_AAC.buildUpon().setEncoderDelay(100).setEncoderPadding(100).build();
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format1,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format2,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 1_000_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_001_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId1 = new MediaSource.MediaPeriodId(new Object());
    MediaSource.MediaPeriodId mediaPeriodId2 = new MediaSource.MediaPeriodId(new Object());

    mediaCodecAudioRenderer.enable(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
        new Format[] {format1},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId1);
    mediaCodecAudioRenderer.start();
    while (!mediaCodecAudioRenderer.hasReadStreamToEnd()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    verify(audioSink)
        .setOffloadMode(AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED);

    mediaCodecAudioRenderer.replaceStream(
        new Format[] {format2},
        fakeSampleStream2,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        mediaPeriodId2);
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    verify(audioSink).setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
  }

  @Test
  @Config(minSdk = 30)
  public void render_offloadedOpusWithPadding_callsSetOffloadDelayPadding() throws Exception {
    when(audioSink.getFormatOffloadSupport(any()))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_SUPPORTED);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100, C.BUFFER_FLAG_KEY_FRAME),
                sample(
                    /* timeUs= */ 150,
                    C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RENDERER_CONFIGURATION_OFFLOAD_ENABLED_GAPLESS_REQUIRED,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    verify(audioSink).setOffloadDelayPadding(/* delayInFrames= */ 312, /* paddingInFrames= */ 133);
  }

  @Test
  public void render_opusWithPaddingBeforeOutputFormat_callsSetEncoderPaddingAfterConfigure()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    inOrder.verify(audioSink).setEncoderPadding(133);
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
  }

  @Test
  public void render_decodedFromCompressedFormat_setsOriginalMimeTypeOnAudioSinkConfig()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.setCurrentStreamFinal();

    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().originalMimeType).isEqualTo(MimeTypes.AUDIO_AAC);
  }

  @Test
  public void render_bypassRawPcmFormat_doesNotSetOriginalMimeTypeOnAudioSinkConfig()
      throws Exception {
    Format rawPcmFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ rawPcmFormat,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {rawPcmFormat},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.setCurrentStreamFinal();

    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().originalMimeType).isNull();
  }

  @Test
  public void getPositionUs_backwardsDiscontinuityWhileBuffered_doesNotClamp() throws Exception {
    AtomicLong playoutPositionUs = new AtomicLong();
    AudioOutputProvider audioOutputProvider =
        new ForwardingAudioOutputProvider(
            new AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext())
                .build()) {
          @Override
          public AudioOutput getAudioOutput(OutputConfig config) throws InitializationException {
            return new ForwardingAudioOutput(super.getAudioOutput(config)) {
              @Override
              public long getPositionUs() {
                return playoutPositionUs.get();
              }
            };
          }
        };
    DefaultAudioSink realAudioSink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(audioOutputProvider)
            .build();
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            codecAdapterFactory,
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            realAudioSink);
    renderersToRelease.add(renderer);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    Format rawPcmFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44100)
            .build();
    byte[] oneSecondPcm = new byte[44100 * 2 * 2];
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            rawPcmFormat,
            ImmutableList.of(
                sample(/* timeUs= */ 10_000_000L, C.BUFFER_FLAG_KEY_FRAME, oneSecondPcm)));
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {rawPcmFormat},
        fakeSampleStream,
        /* positionUs= */ 0L,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();

    renderer.render(/* positionUs= */ 0L, SystemClock.elapsedRealtime() * 1000);
    fakeSampleStream.append(
        ImmutableList.of(
            sample(/* timeUs= */ 3_000_000L, C.BUFFER_FLAG_KEY_FRAME, oneSecondPcm),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 10 && !renderer.hasReadStreamToEnd(); i++) {
      renderer.render(/* positionUs= */ 0L, SystemClock.elapsedRealtime() * 1000);
    }

    assertThat(renderer.hasReadStreamToEnd()).isTrue();
    playoutPositionUs.set(250_000L);
    assertThat(renderer.getPositionUs()).isEqualTo(10_250_000L);
    playoutPositionUs.set(500_000L);
    assertThat(renderer.getPositionUs()).isEqualTo(10_500_000L);
    playoutPositionUs.set(750_000L);
    assertThat(renderer.getPositionUs()).isEqualTo(10_750_000L);
    playoutPositionUs.set(1_000_000L);
    assertThat(renderer.getPositionUs()).isEqualTo(3_000_000L);
    playoutPositionUs.set(1_250_000L);
    assertThat(renderer.getPositionUs()).isEqualTo(3_250_000L);
  }

  @Test
  public void render_opusWithNearestNanosecondDiscardPadding_roundsToNearestSample()
      throws Exception {
    // 100 samples at 48 kHz is 2,083,333.33... ns, which Matroska muxers store as 2,083,333 ns.
    byte[] nearestNanosecondPaddingSample =
        ByteBuffer.allocate(13)
            .putInt(1)
            .put((byte) 0x64)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(2_083_333L)
            .array();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    nearestNanosecondPaddingSample),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    verify(audioSink).setEncoderPadding(100);
  }

  @Test
  public void render_opusWithPaddingBeforeOutputFormatThenPositionReset_clearsDynamicPaddingOnSeek()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 5; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    // Seek back and feed a sample without supplemental data.
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 50, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.resetPosition(
        /* positionUs= */ 50, /* sampleStreamIsResetToKeyFrame= */ true);
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 50, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).flush();
    inOrder.verify(audioSink, never()).setEncoderPadding(anyInt());
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
  }

  @Test
  public void render_opusWithPaddingAfterOutputFormat_callsSetEncoderPadding() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    // Render first sample so codec is initialized and onOutputFormatChanged is triggered.
    for (int i = 0; i < 5; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    // Append sample with supplemental data and end of stream.
    fakeSampleStream.append(
        ImmutableList.of(
            sample(
                /* timeUs= */ 50,
                C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    verify(audioSink).setEncoderPadding(133);
  }

  @Test
  public void render_opusWithPaddingAfterPositionReset_callsSetEncoderPadding() throws Exception {
    codecAdapterFactory.forceDisableAsynchronous();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 5; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    // Simulate a seek (which flushes the codec without emitting a new output format).
    fakeSampleStream.append(
        ImmutableList.of(
            sample(
                /* timeUs= */ 50,
                C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.resetPosition(
        /* positionUs= */ 50, /* sampleStreamIsResetToKeyFrame= */ true);
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 50, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    verify(audioSink).setEncoderPadding(133);
  }

  @Test
  public void render_opusStreamTransition_appliesPaddingToBothStreams() throws Exception {
    Format secondOpusFormat = AUDIO_OPUS.buildUpon().setId("2").build();
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ secondOpusFormat,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 1_000_000,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId1 = new MediaSource.MediaPeriodId(new Object());
    MediaSource.MediaPeriodId mediaPeriodId2 = new MediaSource.MediaPeriodId(new Object());

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId1);
    mediaCodecAudioRenderer.start();
    while (!mediaCodecAudioRenderer.hasReadStreamToEnd()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    mediaCodecAudioRenderer.replaceStream(
        new Format[] {secondOpusFormat},
        fakeSampleStream2,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        mediaPeriodId2);
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    inOrder.verify(audioSink).setEncoderPadding(240);
  }

  @Test
  public void
      render_opusFormatChangeWithDrainBeforeOutputFormatChanged_appliesPaddingToRespectiveFormats()
          throws Exception {
    Format secondOpusFormat = AUDIO_OPUS.buildUpon().setId("2").build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                format(secondOpusFormat),
                sample(
                    /* timeUs= */ 50_000,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo(AUDIO_OPUS.id);
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo("2");
    inOrder.verify(audioSink).setEncoderPadding(240);
    assertThat(configCaptor.getAllValues().get(0).format.encoderPadding).isEqualTo(0);
    assertThat(configCaptor.getAllValues().get(1).format.encoderPadding).isEqualTo(0);
  }

  @Test
  public void render_opusStreamTransitionWithCodecReuse_appliesPaddingToBothStreams()
      throws Exception {
    MediaCodecAudioRenderer codecReusingRenderer = createCodecReusingRenderer();
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 1_000_000,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId1 = new MediaSource.MediaPeriodId(new Object());
    MediaSource.MediaPeriodId mediaPeriodId2 = new MediaSource.MediaPeriodId(new Object());

    codecReusingRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId1);
    codecReusingRenderer.start();
    // Render until the first stream's output format has configured the AudioSink.
    for (int i = 0; i < 5; i++) {
      codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    codecReusingRenderer.replaceStream(
        new Format[] {AUDIO_OPUS},
        fakeSampleStream2,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        mediaPeriodId2);
    codecReusingRenderer.setCurrentStreamFinal();
    while (!codecReusingRenderer.isEnded()) {
      codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    inOrder.verify(audioSink).setEncoderPadding(240);
    assertThat(configCaptor.getAllValues().get(0).format.encoderPadding).isEqualTo(0);
    assertThat(configCaptor.getAllValues().get(1).format.encoderPadding).isEqualTo(0);
  }

  @Test
  public void
      render_opusFormatChangeWithCodecReuseBeforeOutputFormatChanged_appliesPaddingToBothFormats()
          throws Exception {
    MediaCodecAudioRenderer codecReusingRenderer = createCodecReusingRenderer();
    Format secondOpusFormat = AUDIO_OPUS.buildUpon().setId("2").build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                format(secondOpusFormat),
                sample(
                    /* timeUs= */ 50_000,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    codecReusingRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    codecReusingRenderer.start();
    codecReusingRenderer.setCurrentStreamFinal();
    while (!codecReusingRenderer.isEnded()) {
      codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo(AUDIO_OPUS.id);
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo("2");
    inOrder.verify(audioSink).setEncoderPadding(240);
  }

  @Test
  public void
      render_opusSameFormatReferenceWithCodecReuse_appliesSecondPaddingAfterSecondConfigure()
          throws Exception {
    when(audioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(false).thenReturn(true);
    MediaCodecAudioRenderer codecReusingRenderer = createCodecReusingRenderer();
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 1_000_000,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);

    codecReusingRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    codecReusingRenderer.start();
    // First render feeds the first stream's sample and reaches the end of the first stream.
    codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    codecReusingRenderer.replaceStream(
        new Format[] {AUDIO_OPUS},
        fakeSampleStream2,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        new MediaSource.MediaPeriodId(new Object()));
    codecReusingRenderer.setCurrentStreamFinal();
    // Subsequent renders drain the first stream's output format (while handleBuffer returns false
    // on the first attempt) and feed the second stream's identical AUDIO_OPUS format and sample
    // before the second stream's output format is processed.
    while (!codecReusingRenderer.isEnded()) {
      codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(any());
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).configure(any());
    inOrder.verify(audioSink).setEncoderPadding(240);
  }

  @Test
  public void render_opusWithMalformedSupplementalData_doesNotSetEncoderPadding() throws Exception {
    byte[] shortSupplementalDataSample =
        ByteBuffer.allocate(9).putInt(1).put((byte) 0x64).putInt(1234).array();
    byte[] negativeSupplementalDataSample =
        ByteBuffer.allocate(13)
            .putInt(1)
            .put((byte) 0x64)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(-5_000_000L)
            .array();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    shortSupplementalDataSample),
                sample(
                    /* timeUs= */ 50,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    negativeSupplementalDataSample),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
    verify(audioSink, never()).setEncoderPadding(anyInt());
  }

  @Test
  public void
      render_opusWithPaddingBeforeOutputFormatThenPositionReset_clearsPendingEncoderPadding()
          throws Exception {
    // Force synchronous mode because Robolectric's async ShadowMediaCodec emits an output format
    // change during start() before making input buffers available.
    codecAdapterFactory.forceDisableAsynchronous();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    // Feed the input buffer (with supplemental data) before any output format is drained.
    mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 50, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    fakeSampleStream.seekToUs(/* positionUs= */ 50, /* allowTimeBeyondBuffer= */ true);
    mediaCodecAudioRenderer.resetPosition(
        /* positionUs= */ 50, /* sampleStreamIsResetToKeyFrame= */ true);
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 50, /* elapsedRealtimeUs= */ 0);
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
    verify(audioSink, never()).setEncoderPadding(anyInt());
  }

  @Test
  public void
      onOutputFormatChanged_repeatedForSameFormat_preservesDynamicPaddingAndQueuedNextFormatPadding()
          throws Exception {
    codecAdapterFactory.forceDisableAsynchronous();
    AtomicReference<Format> lastOutputFormat = new AtomicReference<>();
    MediaCodecAudioRenderer codecReusingRenderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            codecAdapterFactory,
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink) {
          @Override
          protected DecoderReuseEvaluation canReuseCodec(
              MediaCodecInfo codecInfo,
              Format oldFormat,
              Format newFormat,
              boolean isAdaptiveFormatChange) {
            return new DecoderReuseEvaluation(
                codecInfo.name,
                oldFormat,
                newFormat,
                REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                /* discardReasons= */ 0);
          }

          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat)
              throws ExoPlaybackException {
            lastOutputFormat.set(format);
            super.onOutputFormatChanged(format, mediaFormat);
          }
        };
    codecReusingRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    Format secondOpusFormat = AUDIO_OPUS.buildUpon().setId("2").build();
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                format(secondOpusFormat),
                sample(
                    /* timeUs= */ 50_000,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setString(MediaFormat.KEY_MIME, MimeTypes.AUDIO_RAW);
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_COUNT, AUDIO_OPUS.channelCount);
    mediaFormat.setInteger(MediaFormat.KEY_SAMPLE_RATE, AUDIO_OPUS.sampleRate);
    when(audioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(false, true);

    codecReusingRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    codecReusingRenderer.start();
    // Feed both samples and process the first format's output format change, pausing on the first
    // output buffer so the second format's output buffer is not yet dequeued, then simulate a
    // mid-stream unsolicited INFO_OUTPUT_FORMAT_CHANGED for the first format.
    codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    codecReusingRenderer.onOutputFormatChanged(lastOutputFormat.get(), mediaFormat);
    codecReusingRenderer.setCurrentStreamFinal();
    while (!codecReusingRenderer.isEnded()) {
      codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo(AUDIO_OPUS.id);
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo(AUDIO_OPUS.id);
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
    inOrder.verify(audioSink).setEncoderPadding(133);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo("2");
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
    inOrder.verify(audioSink).setEncoderPadding(240);
  }

  @Test
  public void
      render_supersededFormatAtSameTimestampAndReusedFormatInstance_appliesMatchingFormatPadding()
          throws Exception {
    MediaCodecAudioRenderer codecReusingRenderer = createCodecReusingRenderer();
    Format secondOpusFormat = AUDIO_OPUS.buildUpon().setId("2").build();
    // First format has 133 padding samples at timeUs=0, immediately superseded by secondOpusFormat
    // (with no padding) also at timeUs=0 (which clears the first format in TimedValueQueue),
    // followed by switching back to the original AUDIO_OPUS instance at timeUs=50_000 (with 240
    // padding samples).
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(
                sample(
                    /* timeUs= */ 0,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
                format(secondOpusFormat),
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                format(AUDIO_OPUS),
                sample(
                    /* timeUs= */ 50_000,
                    C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                    SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    codecReusingRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    codecReusingRenderer.start();
    codecReusingRenderer.setCurrentStreamFinal();
    while (!codecReusingRenderer.isEnded()) {
      codecReusingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo("2");
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
    inOrder.verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().format.id).isEqualTo(AUDIO_OPUS.id);
    assertThat(configCaptor.getValue().format.encoderPadding).isEqualTo(0);
    inOrder.verify(audioSink).setEncoderPadding(240);
    verify(audioSink, times(1)).setEncoderPadding(anyInt());
  }

  @Test
  public void resetCodecStateForRelease_thenReinitWithoutInputFormatChange_appliesEncoderPadding()
      throws Exception {
    codecAdapterFactory.forceDisableAsynchronous();
    class CodecReleasingRenderer extends MediaCodecAudioRenderer {
      CodecReleasingRenderer() {
        super(
            ApplicationProvider.getApplicationContext(),
            codecAdapterFactory,
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
      }

      @Override
      public void releaseCodec() {
        super.releaseCodec();
      }
    }
    CodecReleasingRenderer codecReleasingRenderer = new CodecReleasingRenderer();
    codecReleasingRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_OPUS,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    codecReleasingRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    codecReleasingRenderer.start();
    for (int i = 0; i < 5; i++) {
      codecReleasingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    codecReleasingRenderer.releaseCodec();
    fakeSampleStream.append(
        ImmutableList.of(
            sample(
                /* timeUs= */ 50_000,
                C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    codecReleasingRenderer.setCurrentStreamFinal();
    while (!codecReleasingRenderer.isEnded()) {
      codecReleasingRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink, times(2)).configure(any());
    inOrder.verify(audioSink).setEncoderPadding(133);
  }

  @Test
  @Config(minSdk = 29)
  public void
      supportsFormat_withEncodedFormatAndEncodedOffloadSupportedOnly_returnsEncodedOffloadCapabilities()
          throws Exception {
    Format aacFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    when(audioSink.getFormatOffloadSupport(aacFormat))
        .thenReturn(
            new AudioOffloadSupport.Builder()
                .setIsFormatSupported(true)
                .setIsGaplessSupported(true)
                .setIsSpeedChangeSupported(true)
                .build());

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(aacFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(
            RendererCapabilities.AUDIO_OFFLOAD_ENCODED_SUPPORTED
                | RendererCapabilities.AUDIO_OFFLOAD_ENCODED_GAPLESS_SUPPORTED
                | RendererCapabilities.AUDIO_OFFLOAD_ENCODED_SPEED_CHANGE_SUPPORTED);
  }

  @Test
  @Config(minSdk = 29)
  public void
      supportsFormat_withEncodedFormatAndPcmOffloadSupportedOnly_returnsPcmOffloadCapabilities()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format aacFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    Format decoderOutputPcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, aacFormat.channelCount, aacFormat.sampleRate);
    when(audioSink.getFormatOffloadSupport(decoderOutputPcmFormat))
        .thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(aacFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(RendererCapabilities.AUDIO_OFFLOAD_PCM_SUPPORTED);
  }

  @Test
  @Config(minSdk = 29)
  public void
      supportsFormat_withEncodedFormatAndBothEncodedAndPcmOffloadSupported_returnsCombinedOffloadCapabilities()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format aacFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    Format decoderOutputPcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, aacFormat.channelCount, aacFormat.sampleRate);
    when(audioSink.getFormatOffloadSupport(aacFormat))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_NOT_SUPPORTED);
    when(audioSink.getFormatOffloadSupport(decoderOutputPcmFormat))
        .thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(aacFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(
            RendererCapabilities.AUDIO_OFFLOAD_ENCODED_SUPPORTED
                | RendererCapabilities.AUDIO_OFFLOAD_PCM_SUPPORTED);
  }

  @Test
  @Config(minSdk = 29)
  public void
      supportsFormat_withEncodedFormatDirectlySupportedByAudioSink_doesNotReturnPcmOffloadCapabilities()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format aacFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    Format decoderOutputPcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, aacFormat.channelCount, aacFormat.sampleRate);
    when(audioSink.supportsFormat(aacFormat)).thenReturn(true);
    when(audioSink.getFormatOffloadSupport(aacFormat))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_NOT_SUPPORTED);
    when(audioSink.getFormatOffloadSupport(decoderOutputPcmFormat))
        .thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(aacFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    // We do not advertise the PCM offload support.
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(RendererCapabilities.AUDIO_OFFLOAD_ENCODED_SUPPORTED);
  }

  @Test
  @Config(minSdk = 29)
  public void supportsFormat_whenDecoderNotSupported_returnsAudioOffloadNotSupported()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format eac3Format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3).build();
    Format decoderOutputPcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, eac3Format.channelCount, eac3Format.sampleRate);
    when(audioSink.getFormatOffloadSupport(decoderOutputPcmFormat))
        .thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);
    MediaCodecSelector aacOnlyMediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
            !mimeType.equals(MimeTypes.AUDIO_AAC)
                ? ImmutableList.of()
                : ImmutableList.of(
                    MediaCodecInfo.newInstance(
                        /* name= */ "aac-codec",
                        /* mimeType= */ mimeType,
                        /* codecMimeType= */ mimeType,
                        /* capabilities= */ null,
                        /* hardwareAccelerated= */ false,
                        /* softwareOnly= */ true,
                        /* vendor= */ false));
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            aacOnlyMediaCodecSelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    @Capabilities int capabilities = renderer.supportsFormat(eac3Format);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(RendererCapabilities.AUDIO_OFFLOAD_NOT_SUPPORTED);
  }

  @Test
  @Config(minSdk = 29)
  public void
      supportsFormat_whenFormatExceedsDecoderCapabilities_returnsCombinedOffloadCapabilities()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format decoderOutputPcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, AUDIO_AAC.channelCount, AUDIO_AAC.sampleRate);
    when(audioSink.getFormatOffloadSupport(AUDIO_AAC))
        .thenReturn(AUDIO_OFFLOAD_ENCODED_SUPPORTED_GAPLESS_NOT_SUPPORTED);
    when(audioSink.getFormatOffloadSupport(decoderOutputPcmFormat))
        .thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(AUDIO_AAC);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_EXCEEDS_CAPABILITIES);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(
            RendererCapabilities.AUDIO_OFFLOAD_ENCODED_SUPPORTED
                | RendererCapabilities.AUDIO_OFFLOAD_PCM_SUPPORTED);
  }

  @Test
  @Config(minSdk = 29)
  public void supportsFormat_withPcmFormatAndPcmOffloadSupported_returnsPcmOffloadCapabilities()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format pcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, /* channels= */ 2, /* sampleRate= */ 44100);
    when(audioSink.getFormatOffloadSupport(pcmFormat)).thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(pcmFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(RendererCapabilities.AUDIO_OFFLOAD_PCM_SUPPORTED);
  }

  @Test
  @Config(minSdk = 29)
  public void
      supportsFormat_withEncodedFormatAndPcmOffloadSupportedOnlyAndFlagDisabled_returnsOffloadNotSupported()
          throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format aacFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    Format decoderOutputPcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, aacFormat.channelCount, aacFormat.sampleRate);
    when(audioSink.getFormatOffloadSupport(decoderOutputPcmFormat))
        .thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(aacFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(RendererCapabilities.AUDIO_OFFLOAD_NOT_SUPPORTED);
    verify(audioSink, never()).getFormatOffloadSupport(decoderOutputPcmFormat);
  }

  @Test
  @Config(minSdk = 29)
  public void
      supportsFormat_withPcmFormatAndPcmOffloadSupportedAndFlagDisabled_returnsOffloadNotSupported()
          throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format pcmFormat =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, /* channels= */ 2, /* sampleRate= */ 44100);
    when(audioSink.getFormatOffloadSupport(pcmFormat)).thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);

    @Capabilities int capabilities = mediaCodecAudioRenderer.supportsFormat(pcmFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getAudioOffloadSupport(capabilities))
        .isEqualTo(RendererCapabilities.AUDIO_OFFLOAD_NOT_SUPPORTED);
    verify(audioSink, never()).getFormatOffloadSupport(pcmFormat);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getMediaFormat_pcmOffloadFloatUnsupported_omitsFloatEncoding() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format pcmFloatFormat =
        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, AUDIO_AAC.channelCount, AUDIO_AAC.sampleRate);
    when(audioSink.getFormatSupport(pcmFloatFormat))
        .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY);
    when(audioSink.getFormatOffloadSupport(pcmFloatFormat))
        .thenReturn(AudioOffloadSupport.DEFAULT_UNSUPPORTED);
    enableWithConfiguration(
        mediaCodecAudioRenderer, RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED, AUDIO_AAC);

    MediaFormat mediaFormat =
        mediaCodecAudioRenderer.getMediaFormat(
            AUDIO_AAC,
            MimeTypes.AUDIO_AAC,
            /* codecMaxInputSize= */ 1024,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)).isFalse();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getMediaFormat_pcmOffloadFloatSupported_setsFloatEncoding() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format pcmFloatFormat =
        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, AUDIO_AAC.channelCount, AUDIO_AAC.sampleRate);
    when(audioSink.getFormatSupport(pcmFloatFormat))
        .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY);
    when(audioSink.getFormatOffloadSupport(pcmFloatFormat)).thenReturn(AUDIO_OFFLOAD_PCM_SUPPORTED);
    enableWithConfiguration(
        mediaCodecAudioRenderer, RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED, AUDIO_AAC);

    MediaFormat mediaFormat =
        mediaCodecAudioRenderer.getMediaFormat(
            AUDIO_AAC,
            MimeTypes.AUDIO_AAC,
            /* codecMaxInputSize= */ 1024,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getMediaFormat_pcmOffloadFlagDisabled_setsFloatEncoding() throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format pcmFloatFormat =
        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, AUDIO_AAC.channelCount, AUDIO_AAC.sampleRate);
    when(audioSink.getFormatSupport(pcmFloatFormat))
        .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY);
    enableWithConfiguration(
        mediaCodecAudioRenderer, RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED, AUDIO_AAC);

    MediaFormat mediaFormat =
        mediaCodecAudioRenderer.getMediaFormat(
            AUDIO_AAC,
            MimeTypes.AUDIO_AAC,
            /* codecMaxInputSize= */ 1024,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
    verify(audioSink, never()).getFormatOffloadSupport(pcmFloatFormat);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getMediaFormat_pcmOffloadNotPreferred_setsFloatEncoding() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format pcmFloatFormat =
        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, AUDIO_AAC.channelCount, AUDIO_AAC.sampleRate);
    when(audioSink.getFormatSupport(pcmFloatFormat))
        .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY);
    enableWithConfiguration(mediaCodecAudioRenderer, RendererConfiguration.DEFAULT, AUDIO_AAC);

    MediaFormat mediaFormat =
        mediaCodecAudioRenderer.getMediaFormat(
            AUDIO_AAC,
            MimeTypes.AUDIO_AAC,
            /* codecMaxInputSize= */ 1024,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
    verify(audioSink, never()).getFormatOffloadSupport(pcmFloatFormat);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void enable_pcmOffloadEnabledWithoutFloatOffload_discardsCodec() throws Exception {
    DecoderReuseEvaluation evaluation =
        reenableAacWithFloatOffloadSupport(
            AudioOffloadSupport.DEFAULT_UNSUPPORTED,
            RendererConfiguration.DEFAULT,
            RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED);

    assertThat(evaluation.result).isEqualTo(REUSE_RESULT_NO);
    assertThat(evaluation.discardReasons).isEqualTo(DISCARD_REASON_AUDIO_ENCODING_CHANGED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void enable_pcmOffloadDisabledWithoutFloatOffload_discardsCodec() throws Exception {
    DecoderReuseEvaluation evaluation =
        reenableAacWithFloatOffloadSupport(
            AudioOffloadSupport.DEFAULT_UNSUPPORTED,
            RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED,
            RendererConfiguration.DEFAULT);

    assertThat(evaluation.result).isEqualTo(REUSE_RESULT_NO);
    assertThat(evaluation.discardReasons).isEqualTo(DISCARD_REASON_AUDIO_ENCODING_CHANGED);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void enable_pcmOffloadEnabledWithFloatOffload_reusesCodec() throws Exception {
    DecoderReuseEvaluation evaluation =
        reenableAacWithFloatOffloadSupport(
            AUDIO_OFFLOAD_PCM_SUPPORTED,
            RendererConfiguration.DEFAULT,
            RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED);

    assertThat(evaluation.result).isNotEqualTo(REUSE_RESULT_NO);
  }

  @Test
  public void getDurationToProgressUs_usingAudioTrackBufferDurationUs_returnsCalculatedDuration()
      throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(50_000L);
  }

  @Test
  public void
      getDurationToProgressUs_usingAudioTrackBufferDurationUsAndDoublePlaybackSpeed_returnsCalculatedDuration()
          throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    PlaybackParameters playbackParametersWithDoubleSpeed =
        new PlaybackParameters(/* speed= */ 2.0f);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(audioSink.getPlaybackParameters()).thenReturn(playbackParametersWithDoubleSpeed);
    when(audioSink.hasPendingData()).thenReturn(true);
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(25_000L);
  }

  @Test
  public void getDurationToProgressUs_beforeAudioPositionAdvances_returnsDefaultDuration()
      throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withAudioTrackBufferDurationUsUnsupported_returnsDefaultDuration()
          throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(C.TIME_UNSET);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void getDurationToProgressUs_writtenFullBufferDurationWhenNotStarted_returnsIdleDuration()
      throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(1_000_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationWhenStarted_returnsDefaultDuration()
          throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being accepted, simulating a sink that isn't full yet.
    when(audioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationWhenNotStarted_returnsDefaultDuration()
          throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being accepted, simulating a sink that isn't full yet.
    when(audioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationAfterRenderToEndOfStreamAndNotStarted_returnsIdleDuration()
          throws Exception {
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being accepted, simulating a sink that isn't full yet.
    when(audioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(1_000_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationAfterRenderToEndOfStream_returnsCalculatedDuration()
          throws Exception {
    AtomicBoolean hasCalledRenderToEndOfStream = new AtomicBoolean();
    mediaCodecAudioRenderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            new DefaultMediaCodecAdapterFactory(
                ApplicationProvider.getApplicationContext(),
                () -> {
                  callbackThread = new HandlerThread("MCARTest:MediaCodecAsyncAdapter");
                  return callbackThread;
                },
                () -> {
                  queueingThread = new HandlerThread("MCARTest:MediaCodecQueueingThread");
                  return queueingThread;
                }),
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink) {
          @Override
          protected void renderToEndOfStream() throws ExoPlaybackException {
            super.renderToEndOfStream();
            hasCalledRenderToEndOfStream.set(true);
          }
        };
    mediaCodecAudioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    when(audioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    while (!hasCalledRenderToEndOfStream.get()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 200_000L, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(25_000L);
  }

  @Test
  public void getDurationToProgressUs_afterResetPosition_returnsDefaultDuration() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ true);
    mediaCodecAudioRenderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    mediaCodecAudioRenderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    // Simulate a seek through resetPosition which should flush the audio sink.
    mediaCodecAudioRenderer.stop();
    mediaCodecAudioRenderer.resetPosition(
        /* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, fakeClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void getDurationToProgressUs_afterDisable_returnsDefaultDuration() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ true);
    mediaCodecAudioRenderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    mediaCodecAudioRenderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(audioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(audioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(audioSink.hasPendingData()).thenReturn(true);
    mediaCodecAudioRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }

    // Simulate a track reselection forcing a disable and causing a flush of the audio sink.
    mediaCodecAudioRenderer.stop();
    mediaCodecAudioRenderer.disable();
    long durationToProgressUs =
        mediaCodecAudioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, fakeClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void isReady_returnsTrueOnceAudioSinkHasPendingData() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ AUDIO_AAC,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    mediaCodecAudioRenderer.start();
    mediaCodecAudioRenderer.setCurrentStreamFinal();
    when(audioSink.hasPendingData()).thenReturn(false);

    boolean isReadyBeforeFirstRender = mediaCodecAudioRenderer.isReady();
    for (int i = 0; i < 3; i++) {
      // Handle some buffers.
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    boolean isReadyAfterDecoding = mediaCodecAudioRenderer.isReady();
    when(audioSink.hasPendingData()).thenReturn(true);
    boolean isReadyAfterPendingData = mediaCodecAudioRenderer.isReady();

    assertThat(isReadyBeforeFirstRender).isFalse();
    assertThat(isReadyAfterDecoding).isFalse();
    assertThat(isReadyAfterPendingData).isTrue();
  }

  @Test
  public void onCodecParametersChanged_dispatchesToAudioRendererEventListener() {
    CodecParameters codecParameters =
        new CodecParameters.Builder().setInteger("test-key", 456).build();

    mediaCodecAudioRenderer.onCodecParametersChanged(codecParameters);

    shadowOf(Looper.getMainLooper()).idle();
    verify(audioRendererEventListener).onAudioCodecParametersChanged(codecParameters);
  }

  @Test
  public void isReady_withoutPreviousReadyState_returnsFalse() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    when(audioSink.hasPendingData()).thenReturn(false);

    assertThat(mediaCodecAudioRenderer.isReady()).isFalse();
  }

  @Test
  public void isReady_duringTransientUnderrun_returnsTrueForGracePeriodDuration() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(audioSink.hasPendingData()).thenReturn(true);
    assertThat(mediaCodecAudioRenderer.isReady()).isTrue();

    // 2. Transition to dry (underrun) state
    when(audioSink.hasPendingData()).thenReturn(false);

    // First call to isReady in underrun triggers the grace period
    assertThat(mediaCodecAudioRenderer.isReady()).isTrue();

    // Advance clock, still within grace period (< 100ms)
    fakeClock.advanceTime(99);
    assertThat(mediaCodecAudioRenderer.isReady()).isTrue();
  }

  @Test
  public void isReady_persistentUnderrun_returnsFalseAfterGracePeriodDuration() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(audioSink.hasPendingData()).thenReturn(true);
    assertThat(mediaCodecAudioRenderer.isReady()).isTrue();

    // 2. Transition to dry (underrun) state
    when(audioSink.hasPendingData()).thenReturn(false);

    // First call triggers grace period
    assertThat(mediaCodecAudioRenderer.isReady()).isTrue();

    // Advance clock past the grace period (>= 100ms)
    fakeClock.advanceTime(100);
    assertThat(mediaCodecAudioRenderer.isReady()).isFalse();
  }

  @Test
  public void isReady_onPositionReset_resetsGracePeriodState() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(audioSink.hasPendingData()).thenReturn(true);
    assertThat(mediaCodecAudioRenderer.isReady()).isTrue();

    // 2. Perform position reset
    mediaCodecAudioRenderer.resetPosition(
        /* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);

    // 3. Transition to dry state
    when(audioSink.hasPendingData()).thenReturn(false);

    // Should return false immediately (no grace period) because grace period state was reset
    assertThat(mediaCodecAudioRenderer.isReady()).isFalse();
  }

  @Test
  public void isReady_onStopped_resetsGracePeriodState() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(audioSink.hasPendingData()).thenReturn(true);
    assertThat(mediaCodecAudioRenderer.isReady()).isTrue();

    // 2. Stop and start renderer
    mediaCodecAudioRenderer.stop();
    mediaCodecAudioRenderer.start();

    // 3. Transition to dry state
    when(audioSink.hasPendingData()).thenReturn(false);

    // Should return false immediately (no grace period) because grace period state was reset
    assertThat(mediaCodecAudioRenderer.isReady()).isFalse();
  }

  @Test
  public void supportsFormat_withOnlyExtensionCodecAndEncryptedFormat_returnsFormatUnsupportedDrm()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecSelector extensionOnlySelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
            ImmutableList.of(
                ExtensionCodecInfo.newInstance(
                    /* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS));
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            extensionOnlySelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    renderersToRelease.add(renderer);
    Format cryptoTypeEncryptedOpus =
        AUDIO_OPUS.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build();
    Format drmInitDataEncryptedOpus =
        AUDIO_OPUS
            .buildUpon()
            .setDrmInitData(
                new DrmInitData(
                    new DrmInitData.SchemeData(
                        C.WIDEVINE_UUID, MimeTypes.AUDIO_OPUS, new byte[] {1})))
            .build();

    @RendererCapabilities.Capabilities
    int cryptoTypeCapabilities = renderer.supportsFormat(cryptoTypeEncryptedOpus);
    @RendererCapabilities.Capabilities
    int drmInitDataCapabilities = renderer.supportsFormat(drmInitDataEncryptedOpus);

    assertThat(RendererCapabilities.getFormatSupport(cryptoTypeCapabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_DRM);
    assertThat(RendererCapabilities.getFormatSupport(drmInitDataCapabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_DRM);
  }

  @Test
  public void
      supportsFormat_withOnlyExtensionCodecAndEncryptedFormatAndUnifiedFlagDisabled_returnsFormatUnsupportedSubtype()
          throws Exception {
    Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecSelector extensionOnlySelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
            ImmutableList.of(
                ExtensionCodecInfo.newInstance(
                    /* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS));
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            extensionOnlySelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    renderersToRelease.add(renderer);
    Format encryptedOpus = AUDIO_OPUS.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build();

    @RendererCapabilities.Capabilities int capabilities = renderer.supportsFormat(encryptedOpus);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  public void
      supportsFormat_withOnlyExtensionCodecAndEncryptedUnsupportedFormat_returnsFormatExceedsCapabilities()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    renderersToRelease.add(mediaCodecAudioRenderer);
    MediaCodecSelector selector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          if (requiresSecureDecoder) {
            return ImmutableList.of();
          }
          return ImmutableList.of(
              new ExtensionCodecInfo(
                  /* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS) {
                @Override
                protected boolean isFormatSupported(Format candidateFormat) {
                  return false;
                }
              });
        };
    Format encryptedUnsupportedFormat =
        AUDIO_OPUS.buildUpon().setCryptoType(C.CRYPTO_TYPE_CUSTOM_BASE).build();

    @Capabilities
    int capabilities = mediaCodecAudioRenderer.supportsFormat(selector, encryptedUnsupportedFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_EXCEEDS_CAPABILITIES);
  }

  @Test
  public void supportsFormat_withUnsupportedEncryptedFormat_returnsFormatUnsupportedSubtype()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecSelector emptySelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> ImmutableList.of();
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            emptySelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    renderersToRelease.add(renderer);
    Format encryptedOpus = AUDIO_OPUS.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build();

    @RendererCapabilities.Capabilities int capabilities = renderer.supportsFormat(encryptedOpus);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  public void
      render_withExtensionCodecAndFormatChangeAfterBuffersQueued_drainsAndReinitializesCodec()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeAudioExtensionDecoder firstDecoder = new FakeAudioExtensionDecoder();
    FakeAudioExtensionDecoder secondDecoder = new FakeAudioExtensionDecoder();
    List<Format> configuredFormats = new ArrayList<>();
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(configuration -> {
          configuredFormats.add(configuration.format);
          FakeAudioExtensionDecoder decoder =
              configuredFormats.size() == 1 ? firstDecoder : secondDecoder;
          return new ExtensionCodecAdapter(configuration.format, decoder) {};
        });
    Format firstFormat =
        AUDIO_OPUS
            .buildUpon()
            .setChannelCount(2)
            .setEncoderDelay(100)
            .setEncoderPadding(200)
            .setInitializationData(ImmutableList.of(new byte[] {1, 2, 3}))
            .build();
    Format secondFormat =
        AUDIO_OPUS
            .buildUpon()
            .setChannelCount(6)
            .setEncoderDelay(300)
            .setEncoderPadding(400)
            .setInitializationData(ImmutableList.of(new byte[] {4, 5, 6}))
            .build();

    renderSampleStreamToEnd(
        renderer,
        firstFormat,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            format(secondFormat),
            oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));

    assertThat(configuredFormats).containsExactly(firstFormat, secondFormat).inOrder();
    assertThat(firstDecoder.receivedEos).isTrue();
    assertThat(firstDecoder.isReleased).isTrue();
    assertThat(firstDecoder.queuedInputBufferFormats).containsExactly(firstFormat);
    assertThat(secondDecoder.queuedInputBufferFormats).containsExactly(secondFormat);
    ArgumentCaptor<DecoderReuseEvaluation> evaluationCaptor =
        ArgumentCaptor.forClass(DecoderReuseEvaluation.class);
    verify(audioRendererEventListener, times(2))
        .onAudioInputFormatChanged(any(), evaluationCaptor.capture());
    assertThat(evaluationCaptor.getAllValues().get(0)).isNull();
    assertThat(evaluationCaptor.getAllValues().get(1).result).isEqualTo(REUSE_RESULT_NO);
    assertThat(evaluationCaptor.getAllValues().get(1).discardReasons)
        .isEqualTo(DISCARD_REASON_REUSE_NOT_IMPLEMENTED);
    ArgumentCaptor<AudioSink.AudioSinkConfig> sinkConfigCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink, times(2)).configure(sinkConfigCaptor.capture());
    AudioSink.AudioSinkConfig firstSinkConfig = sinkConfigCaptor.getAllValues().get(0);
    AudioSink.AudioSinkConfig secondSinkConfig = sinkConfigCaptor.getAllValues().get(1);
    assertThat(firstSinkConfig.format.channelCount).isEqualTo(2);
    assertThat(firstSinkConfig.format.encoderDelay).isEqualTo(100);
    assertThat(firstSinkConfig.format.encoderPadding).isEqualTo(200);
    assertThat(secondSinkConfig.format.channelCount).isEqualTo(6);
    assertThat(secondSinkConfig.format.encoderDelay).isEqualTo(300);
    assertThat(secondSinkConfig.format.encoderPadding).isEqualTo(400);
    assertThat(secondSinkConfig.outputChannelMapping)
        .isEqualTo(ImmutableIntArray.of(0, 2, 1, 5, 3, 4));
  }

  @Test
  public void
      render_withReusableAudioExtensionCodecWithoutReconfiguration_reusesDecoderAndUpdatesOutputFormat()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    AtomicInteger adapterCreationCount = new AtomicInteger();
    ExtensionCodecInfo reusableAudioCodecInfo =
        new ExtensionCodecInfo(/* name= */ "c2.media3.mpegh.decoder", MimeTypes.AUDIO_MPEGH_MHM1) {
          @Override
          public DecoderReuseEvaluation canReuseCodec(Format oldFormat, Format newFormat) {
            return new DecoderReuseEvaluation(
                name,
                oldFormat,
                newFormat,
                REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                /* discardReasons= */ 0);
          }
        };
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(
            configuration -> {
              adapterCreationCount.incrementAndGet();
              return new ExtensionCodecAdapter(configuration.format, fakeDecoder) {};
            },
            reusableAudioCodecInfo);
    Format firstFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHM1)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setEncoderDelay(50)
            .setEncoderPadding(60)
            .setMaxInputSize(1024)
            .build();
    Format secondFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHM1)
            .setChannelCount(6)
            .setSampleRate(44_100)
            .setEncoderDelay(70)
            .setEncoderPadding(80)
            .setMaxInputSize(8192)
            .build();

    renderSampleStreamToEnd(
        renderer,
        firstFormat,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            format(secondFormat),
            oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));

    assertThat(adapterCreationCount.get()).isEqualTo(1);
    assertThat(fakeDecoder.queuedInputBufferFormats)
        .containsExactly(firstFormat, secondFormat)
        .inOrder();
    ArgumentCaptor<DecoderReuseEvaluation> evaluationCaptor =
        ArgumentCaptor.forClass(DecoderReuseEvaluation.class);
    verify(audioRendererEventListener, times(2))
        .onAudioInputFormatChanged(any(), evaluationCaptor.capture());
    assertThat(evaluationCaptor.getAllValues().get(1).result)
        .isEqualTo(REUSE_RESULT_YES_WITHOUT_RECONFIGURATION);
    assertThat(evaluationCaptor.getAllValues().get(1).discardReasons).isEqualTo(0);
    ArgumentCaptor<AudioSink.AudioSinkConfig> sinkConfigCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink, times(2)).configure(sinkConfigCaptor.capture());
    AudioSink.AudioSinkConfig firstSinkConfig = sinkConfigCaptor.getAllValues().get(0);
    AudioSink.AudioSinkConfig secondSinkConfig = sinkConfigCaptor.getAllValues().get(1);
    assertThat(firstSinkConfig.format.channelCount).isEqualTo(2);
    assertThat(firstSinkConfig.format.sampleRate).isEqualTo(48_000);
    assertThat(firstSinkConfig.format.encoderDelay).isEqualTo(50);
    assertThat(firstSinkConfig.format.encoderPadding).isEqualTo(60);
    assertThat(secondSinkConfig.format.channelCount).isEqualTo(6);
    assertThat(secondSinkConfig.format.sampleRate).isEqualTo(44_100);
    assertThat(secondSinkConfig.format.encoderDelay).isEqualTo(70);
    assertThat(secondSinkConfig.format.encoderPadding).isEqualTo(80);
  }

  @Test
  public void render_withReusableAudioExtensionCodecWithFlush_drainsFlushesAndUpdatesOutputFormat()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    AtomicInteger adapterCreationCount = new AtomicInteger();
    ExtensionCodecInfo flushableAudioCodecInfo =
        new ExtensionCodecInfo(/* name= */ "c2.media3.mpegh.decoder", MimeTypes.AUDIO_MPEGH_MHM1) {
          @Override
          public DecoderReuseEvaluation canReuseCodec(Format oldFormat, Format newFormat) {
            return new DecoderReuseEvaluation(
                name, oldFormat, newFormat, REUSE_RESULT_YES_WITH_FLUSH, /* discardReasons= */ 0);
          }
        };
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(
            configuration -> {
              adapterCreationCount.incrementAndGet();
              return new ExtensionCodecAdapter(configuration.format, fakeDecoder) {};
            },
            flushableAudioCodecInfo);
    Format firstFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHM1)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .build();
    Format secondFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHM1)
            .setChannelCount(2)
            .setSampleRate(44_100)
            .setEncoderDelay(120)
            .setEncoderPadding(240)
            .build();

    renderSampleStreamToEnd(
        renderer,
        firstFormat,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            format(secondFormat),
            oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));

    assertThat(adapterCreationCount.get()).isEqualTo(1);
    assertThat(fakeDecoder.flushCount).isEqualTo(1);
    ArgumentCaptor<AudioSink.AudioSinkConfig> sinkConfigCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink, times(2)).configure(sinkConfigCaptor.capture());
    assertThat(sinkConfigCaptor.getAllValues().get(0).format.sampleRate).isEqualTo(48_000);
    assertThat(sinkConfigCaptor.getAllValues().get(1).format.sampleRate).isEqualTo(44_100);
    assertThat(sinkConfigCaptor.getAllValues().get(1).format.encoderDelay).isEqualTo(120);
    assertThat(sinkConfigCaptor.getAllValues().get(1).format.encoderPadding).isEqualTo(240);
  }

  @Test
  public void
      render_withExtensionCodecSwitchingToBypassFormat_releasesCodecWithAudioBypassPossibleReason()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    ExtensionCodecInfo reusableOpusCodecInfo =
        new ExtensionCodecInfo(/* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS) {
          @Override
          public DecoderReuseEvaluation canReuseCodec(Format oldFormat, Format newFormat) {
            return new DecoderReuseEvaluation(
                name,
                oldFormat,
                newFormat,
                REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                /* discardReasons= */ 0);
          }
        };
    Format bypassOpusFormat = AUDIO_OPUS.buildUpon().setId("bypass").build();
    when(audioSink.supportsFormat(bypassOpusFormat)).thenReturn(true);
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(
            configuration -> new ExtensionCodecAdapter(configuration.format, fakeDecoder) {},
            reusableOpusCodecInfo);

    renderSampleStreamToEnd(
        renderer,
        AUDIO_OPUS,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            format(bypassOpusFormat),
            oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));

    assertThat(fakeDecoder.isReleased).isTrue();
    ArgumentCaptor<DecoderReuseEvaluation> evaluationCaptor =
        ArgumentCaptor.forClass(DecoderReuseEvaluation.class);
    verify(audioRendererEventListener, times(2))
        .onAudioInputFormatChanged(any(), evaluationCaptor.capture());
    assertThat(evaluationCaptor.getAllValues().get(1).result).isEqualTo(REUSE_RESULT_NO);
    assertThat(evaluationCaptor.getAllValues().get(1).discardReasons)
        .isEqualTo(DecoderReuseEvaluation.DISCARD_REASON_AUDIO_BYPASS_POSSIBLE);
  }

  @Test
  public void
      onInputFormatChanged_withExtensionCodecAndDifferentDrmSessions_returnsNoWithDrmSessionChanged()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeAudioExtensionDecoder firstDecoder = new FakeAudioExtensionDecoder();
    FakeAudioExtensionDecoder secondDecoder = new FakeAudioExtensionDecoder();
    AtomicInteger adapterCreationCount = new AtomicInteger();
    ExtensionCodecInfo customCryptoAudioCodecInfo =
        new ExtensionCodecInfo(/* name= */ "c2.media3.opus.custom.decoder", MimeTypes.AUDIO_OPUS) {
          @Override
          protected boolean isFormatSupported(Format format) {
            return Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_OPUS);
          }

          @Override
          public DecoderReuseEvaluation canReuseCodec(Format oldFormat, Format newFormat) {
            return new DecoderReuseEvaluation(
                name,
                oldFormat,
                newFormat,
                REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                /* discardReasons= */ 0);
          }
        };
    CryptoConfig customCryptoConfig = new CryptoConfig() {};
    DrmSession firstDrmSession = new FakeDrmSession(customCryptoConfig);
    DrmSession secondDrmSession = new FakeDrmSession(customCryptoConfig);
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            configuration -> {
              FakeAudioExtensionDecoder decoder =
                  adapterCreationCount.incrementAndGet() == 1 ? firstDecoder : secondDecoder;
              return new ExtensionCodecAdapter(configuration.format, decoder) {};
            },
            (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
                ImmutableList.of(customCryptoAudioCodecInfo),
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink) {
          @Override
          protected @Nullable DecoderReuseEvaluation onInputFormatChanged(FormatHolder formatHolder)
              throws ExoPlaybackException {
            formatHolder.drmSession =
                Objects.equals(checkNotNull(formatHolder.format).id, "1")
                    ? firstDrmSession
                    : secondDrmSession;
            return super.onInputFormatChanged(formatHolder);
          }
        };
    renderersToRelease.add(renderer);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    Format firstFormat = AUDIO_OPUS.buildUpon().setId("1").build();
    Format secondFormat = AUDIO_OPUS.buildUpon().setId("2").build();

    renderSampleStreamToEnd(
        renderer,
        firstFormat,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            format(secondFormat),
            oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));

    assertThat(adapterCreationCount.get()).isEqualTo(2);
    assertThat(firstDecoder.isReleased).isTrue();
    ArgumentCaptor<DecoderReuseEvaluation> evaluationCaptor =
        ArgumentCaptor.forClass(DecoderReuseEvaluation.class);
    verify(audioRendererEventListener, times(2))
        .onAudioInputFormatChanged(any(), evaluationCaptor.capture());
    assertThat(evaluationCaptor.getAllValues().get(1).result).isEqualTo(REUSE_RESULT_NO);
    assertThat(evaluationCaptor.getAllValues().get(1).discardReasons)
        .isEqualTo(DISCARD_REASON_DRM_SESSION_CHANGED);
  }

  @Test
  public void render_withBypassEac3AndUnifiedFlagEnabled_stripsInitializationData()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    renderersToRelease.add(mediaCodecAudioRenderer);
    Format eac3WithCsd =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setInitializationData(ImmutableList.of(new byte[] {1, 2, 3}))
            .build();
    when(audioSink.supportsFormat(eac3WithCsd)).thenReturn(true);

    renderSampleStreamToEnd(
        mediaCodecAudioRenderer,
        eac3WithCsd,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    ArgumentCaptor<AudioSink.AudioSinkConfig> sinkConfigCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(sinkConfigCaptor.capture());
    assertThat(sinkConfigCaptor.getValue().format.initializationData).isEmpty();
  }

  @Test
  public void
      render_withExtensionCodecAndSupplementalData_forwardsAndClearsSupplementalDataWithoutSinkTrimming()
          throws Exception {
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);

    renderSampleStreamToEnd(
        renderer,
        AUDIO_OPUS,
        ImmutableList.of(
            sample(
                /* timeUs= */ 0,
                C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                SAMPLE_ONE_BYTE_WITH_SUPPLEMENTAL_DATA),
            oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
            sample(
                /* timeUs= */ 40_000,
                C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
                SAMPLE_ONE_BYTE_WITH_240_PADDING_SAMPLES_SUPPLEMENTAL_DATA),
            END_OF_STREAM_ITEM));

    assertThat(fakeDecoder.firstSupplementalDataBytes)
        .isEqualTo(TestUtil.createByteArray(0xA, 0x2C, 0x2A, 0x0, 0x0, 0x0, 0x0, 0x0));
    assertThat(fakeDecoder.secondSampleHadSupplementalData).isFalse();
    assertThat(fakeDecoder.lastNonEosSampleHadSupplementalData).isTrue();
    verify(audioSink, never()).setEncoderPadding(anyInt());
  }

  @Test
  public void
      render_withExtensionCodecAndSkippedOutputBuffers_updatesCountersAndHandlesDiscontinuity()
          throws Exception {
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    fakeDecoder.nextSkippedOutputBufferCount = 2;
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);

    renderSampleStreamToEnd(
        renderer,
        AUDIO_OPUS,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    ArgumentCaptor<DecoderCounters> countersCaptor = ArgumentCaptor.forClass(DecoderCounters.class);
    verify(audioRendererEventListener).onAudioEnabled(countersCaptor.capture());
    assertThat(countersCaptor.getValue().skippedOutputBufferCount).isEqualTo(2);
    assertThat(countersCaptor.getValue().renderedOutputBufferCount).isEqualTo(1);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).configure(any());
  }

  @Test
  public void
      disable_withExtensionCodecAndUnharvestedSkippedBuffers_updatesCountersWithoutHandlingDiscontinuity()
          throws Exception {
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    fakeDecoder.shouldSkipNextOutputBuffer = true;
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            AUDIO_OPUS, ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();

    // First render feeds sample 0 into fakeDecoder after drainOutputBuffer has already run, leaving
    // the skipped buffer count unharvested until disable() releases the codec.
    renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    renderer.stop();
    renderer.disable();
    shadowOf(Looper.getMainLooper()).idle();

    ArgumentCaptor<DecoderCounters> countersCaptor = ArgumentCaptor.forClass(DecoderCounters.class);
    verify(audioRendererEventListener).onAudioEnabled(countersCaptor.capture());
    assertThat(countersCaptor.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(countersCaptor.getValue().renderedOutputBufferCount).isEqualTo(0);
    verify(audioSink, never()).handleDiscontinuity();
  }

  // Disabling and re-enabling without reset() keeps audioSinkNeedsReset true; skipped output
  // buffers must still signal a discontinuity to AudioSink.
  @Test
  public void render_reEnabledWithSkippedBuffer_handlesDiscontinuity() throws Exception {
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);
    renderSampleStreamToEnd(
        renderer,
        AUDIO_OPUS,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    renderer.stop();
    renderer.disable();
    FakeSampleStream secondStream =
        createFakeSampleStream(
            AUDIO_OPUS, ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        secondStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    // Render sample 0 to AudioSink before appending the skipped sample so handleDiscontinuity() is
    // asserted strictly between sample 0 and sample 2.
    renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    fakeDecoder.sampleTimeUsToSkip = 20_000;

    secondStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 40_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    secondStream.writeData(/* startPositionUs= */ 0);
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 10 && !renderer.isEnded(); i++) {
      renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();

    ArgumentCaptor<DecoderCounters> countersCaptor = ArgumentCaptor.forClass(DecoderCounters.class);
    verify(audioRendererEventListener, times(2)).onAudioEnabled(countersCaptor.capture());
    assertThat(countersCaptor.getAllValues().get(1).skippedOutputBufferCount).isEqualTo(1);
    assertThat(countersCaptor.getAllValues().get(1).renderedOutputBufferCount).isEqualTo(2);
    verify(audioSink, never()).reset();
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).handleBuffer(any(), longThat(pts -> pts == 0L), anyInt());
    inOrder.verify(audioSink).flush();
    inOrder.verify(audioSink).handleBuffer(any(), longThat(pts -> pts == 0L), anyInt());
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).handleBuffer(any(), longThat(pts -> pts == 40_000L), anyInt());
  }

  @Test
  public void
      render_withExtensionCodecAndStreamTransitionWhenLastBufferSkipped_updatesOutputStreamOffset()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    fakeDecoder.sampleTimeUsToSkip = 20_000;
    ExtensionCodecInfo reusableOpusCodecInfo =
        new ExtensionCodecInfo(/* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS) {
          @Override
          public DecoderReuseEvaluation canReuseCodec(Format oldFormat, Format newFormat) {
            return new DecoderReuseEvaluation(
                name,
                oldFormat,
                newFormat,
                REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                /* discardReasons= */ 0);
          }
        };
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(
            configuration -> new ExtensionCodecAdapter(configuration.format, fakeDecoder) {},
            reusableOpusCodecInfo);
    Format secondStreamFormat =
        AUDIO_OPUS.buildUpon().setSampleRate(44_100).setEncoderDelay(500).build();
    FakeSampleStream firstStream =
        createFakeSampleStream(
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    FakeSampleStream secondStream =
        createFakeSampleStream(
            secondStreamFormat,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        firstStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    for (int i = 0; i < 4 && !renderer.hasReadStreamToEnd(); i++) {
      renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    renderer.replaceStream(
        new Format[] {secondStreamFormat},
        secondStream,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 100_000,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 10 && !renderer.isEnded(); i++) {
      renderer.render(/* positionUs= */ 100_000, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();

    InOrder inOrder = inOrder(audioSink);
    ArgumentCaptor<AudioSink.AudioSinkConfig> sinkConfigCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    inOrder.verify(audioSink).setOutputStreamOffsetUs(0);
    inOrder.verify(audioSink).handleBuffer(any(), longThat(pts -> pts == 0L), anyInt());
    inOrder.verify(audioSink).setOutputStreamOffsetUs(100_000);
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).configure(sinkConfigCaptor.capture());
    assertThat(sinkConfigCaptor.getValue().format.sampleRate).isEqualTo(44_100);
    assertThat(sinkConfigCaptor.getValue().format.encoderDelay).isEqualTo(500);
    inOrder.verify(audioSink).handleBuffer(any(), longThat(pts -> pts == 100_000L), anyInt());
  }

  @Test
  public void
      render_withFlushingExtensionCodecAndStreamTransitionWhenLastBufferSkipped_updatesOutputStreamOffsetOnEos()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    fakeDecoder.sampleTimeUsToSkip = 20_000;
    ExtensionCodecInfo flushableOpusCodecInfo =
        new ExtensionCodecInfo(/* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS) {
          @Override
          public DecoderReuseEvaluation canReuseCodec(Format oldFormat, Format newFormat) {
            return new DecoderReuseEvaluation(
                name, oldFormat, newFormat, REUSE_RESULT_YES_WITH_FLUSH, /* discardReasons= */ 0);
          }
        };
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(
            configuration -> new ExtensionCodecAdapter(configuration.format, fakeDecoder) {},
            flushableOpusCodecInfo);
    Format secondStreamFormat = AUDIO_OPUS.buildUpon().setEncoderDelay(500).build();
    FakeSampleStream firstStream =
        createFakeSampleStream(
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    FakeSampleStream secondStream =
        createFakeSampleStream(
            secondStreamFormat,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        firstStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    for (int i = 0; i < 4 && !renderer.hasReadStreamToEnd(); i++) {
      renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    renderer.replaceStream(
        new Format[] {secondStreamFormat},
        secondStream,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 100_000,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 10 && !renderer.isEnded(); i++) {
      renderer.render(/* positionUs= */ 100_000, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();

    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).setOutputStreamOffsetUs(0);
    inOrder.verify(audioSink).handleBuffer(any(), longThat(pts -> pts == 0L), anyInt());
    inOrder.verify(audioSink).setOutputStreamOffsetUs(100_000);
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).handleBuffer(any(), longThat(pts -> pts == 100_000L), anyInt());
  }

  // TODO(b/470373575): Remove when FLAG_PROCESSED_STREAM_CHANGED_AT_START is removed.
  @Test
  public void
      render_withExtensionCodecAndProcessedStreamChangedAtStartDisabled_callsHandleDiscontinuity()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    Flags.disableFlag(Flags.FLAG_PROCESSED_STREAM_CHANGED_AT_START);
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);

    renderSampleStreamToEnd(
        renderer,
        AUDIO_OPUS,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).configure(any());
    verify(audioSink).handleDiscontinuity();
  }

  // TODO(b/470373575): Remove when FLAG_PROCESSED_STREAM_CHANGED_AT_START is removed.
  @Test
  public void
      render_withExtensionCodecAndPositionResetAfterSkippedBufferBeforeFirstOutput_callsHandleDiscontinuityAfterFlush()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    Flags.disableFlag(Flags.FLAG_PROCESSED_STREAM_CHANGED_AT_START);
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    fakeDecoder.shouldSkipNextOutputBuffer = true;
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            AUDIO_OPUS, ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();

    // First render feeds sample 0 and skips it in fakeDecoder (leaving 1 unharvested skipped buffer
    // and no output buffer produced yet). resetPosition then harvests the skipped buffer during
    // super.onPositionReset() -> flushCodec(), and restores pendingInitialStreamDiscontinuity after
    // audioSink.flush().
    renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 10 && !renderer.isEnded(); i++) {
      renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();

    ArgumentCaptor<DecoderCounters> countersCaptor = ArgumentCaptor.forClass(DecoderCounters.class);
    verify(audioRendererEventListener).onAudioEnabled(countersCaptor.capture());
    assertThat(countersCaptor.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(countersCaptor.getValue().renderedOutputBufferCount).isEqualTo(1);
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).flush();
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).flush();
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).configure(any());
  }

  // TODO(b/470373575): Remove when FLAG_PROCESSED_STREAM_CHANGED_AT_START is removed.
  @Test
  public void
      render_withPlatformCodecAndProcessedStreamChangedAtStartDisabled_doesNotCallHandleDiscontinuity()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    Flags.disableFlag(Flags.FLAG_PROCESSED_STREAM_CHANGED_AT_START);
    renderersToRelease.add(mediaCodecAudioRenderer);
    codecAdapterFactory.forceDisableAsynchronous();

    renderSampleStreamToEnd(
        mediaCodecAudioRenderer,
        AUDIO_AAC,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    verify(audioSink).configure(any());
    verify(audioSink, never()).handleDiscontinuity();
  }

  @Test
  public void render_libopusSixChannel_configuresSinkWithVorbisChannelMapping() throws Exception {
    Format sixChannelOpus =
        AUDIO_OPUS
            .buildUpon()
            .setChannelCount(6)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 6)))
            .build();
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);

    renderSampleStreamToEnd(
        renderer,
        sixChannelOpus,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().outputChannelMapping)
        .isEqualTo(ImmutableIntArray.of(0, 2, 1, 5, 3, 4));
  }

  @Test
  public void render_nonLibopusExtensionSixChannel_doesNotApplyVorbisMapping() throws Exception {
    Format sixChannelOpus =
        AUDIO_OPUS
            .buildUpon()
            .setChannelCount(6)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 6)))
            .build();
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(
            configuration -> new ExtensionCodecAdapter(configuration.format, fakeDecoder) {},
            ExtensionCodecInfo.newInstance(
                /* name= */ "c2.media3.test.audio.decoder", MimeTypes.AUDIO_OPUS));

    renderSampleStreamToEnd(
        renderer,
        sixChannelOpus,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(audioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().outputChannelMapping).isNull();
  }

  @Test
  public void render_extensionCodecOffset_setsFirstSampleAtStartAndSeekToZero() throws Exception {
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    MediaCodecAudioRenderer renderer = createExtensionAudioRenderer(fakeDecoder);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            AUDIO_OPUS,
            ImmutableList.of(
                // Positive first-sample timestamp (e.g. muxed A/V where audio starts at +5 ms).
                oneByteSample(/* timeUs= */ 5_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    long streamOffsetUs = 1_000_000_000_000L;
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        fakeSampleStream,
        /* positionUs= */ streamOffsetUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ streamOffsetUs,
        /* offsetUs= */ streamOffsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();

    renderer.render(/* positionUs= */ streamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    // Mid-stream codec reinitialization (without seek) must NOT re-emit C.BUFFER_FLAG_FIRST_SAMPLE.
    fakeSampleStream.append(
        ImmutableList.of(
            format(AUDIO_OPUS.buildUpon().setAverageBitrate(128_000).build()),
            oneByteSample(/* timeUs= */ 35_000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 35_000);
    for (int i = 0; i < 5 && fakeDecoder.queuedSampleFirstSampleFlags.size() < 3; i++) {
      renderer.render(
          /* positionUs= */ streamOffsetUs + 35_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Mid-stream seek must not mark the post-seek sample with C.BUFFER_FLAG_FIRST_SAMPLE.
    renderer.resetPosition(
        /* positionUs= */ streamOffsetUs + 50_000, /* sampleStreamIsResetToKeyFrame= */ true);
    fakeSampleStream.append(
        ImmutableList.of(oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 50_000);
    renderer.render(
        /* positionUs= */ streamOffsetUs + 50_000, SystemClock.elapsedRealtime() * 1000);
    // Seek back to start of stream must mark the first sample with C.BUFFER_FLAG_FIRST_SAMPLE
    // even when that sample has a negative edit-list or small positive timestamp.
    renderer.resetPosition(
        /* positionUs= */ streamOffsetUs, /* sampleStreamIsResetToKeyFrame= */ true);
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ -6_500, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ -6_500);
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 10 && !renderer.isEnded(); i++) {
      renderer.render(/* positionUs= */ streamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    }

    assertThat(fakeDecoder.queuedSampleFirstSampleFlags)
        .containsExactly(true, false, false, false, true)
        .inOrder();
  }

  @Test
  public void supportsFormat_mp4Opus_prefersHeaderChannels() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 6, /* sampleRate= */ 48_000, /* supportsFloat= */ false));
    Format mp4SixChannelOpusFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 6)))
            .build();

    @Capabilities
    int capabilities = renderer.supportsFormat(createLibopusSelector(), mp4SixChannelOpusFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
  }

  @Test
  public void supportsFormat_mp4OpusSixChannelWithStereoSink_returnsUnsupportedSubtype()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 2, /* sampleRate= */ 48_000, /* supportsFloat= */ false));
    Format mp4SixChannelOpusFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 6)))
            .build();

    @Capabilities
    int capabilities = renderer.supportsFormat(createLibopusSelector(), mp4SixChannelOpusFormat);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  public void getMediaFormat_aopusHdrSixChannel_prefersHeaderChannels() {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 6, /* sampleRate= */ 48_000, /* supportsFloat= */ false));
    byte[] opusHead = createOpusHeader(/* channelCount= */ 6);
    byte[] aopusHdr =
        ByteBuffer.allocate(16 + opusHead.length)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("AOPUSHDR".getBytes(US_ASCII))
            .putLong(opusHead.length)
            .put(opusHead)
            .array();
    Format aopusHdrSixChannelFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setInitializationData(ImmutableList.of(aopusHdr))
            .build();

    MediaFormat mediaFormat =
        renderer.getMediaFormat(
            aopusHdrSixChannelFormat,
            MimeTypes.AUDIO_OPUS,
            /* codecMaxInputSize= */ Format.NO_VALUE,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(6);
  }

  @Test
  public void getMediaFormat_mp4Opus_prefersHeaderChannels() {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 6, /* sampleRate= */ 48_000, /* supportsFloat= */ false));
    Format mp4SixChannelOpusFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 6)))
            .build();

    MediaFormat mediaFormat =
        renderer.getMediaFormat(
            mp4SixChannelOpusFormat,
            MimeTypes.AUDIO_OPUS,
            /* codecMaxInputSize= */ Format.NO_VALUE,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(6);
  }

  @Test
  public void supportsFormat_opusNoFields_resolvesInitData() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 2, /* sampleRate= */ 48_000, /* supportsFloat= */ true));
    Format opusWithoutChannelCountOrSampleRate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
            .build();

    @Capabilities
    int capabilities =
        renderer.supportsFormat(createLibopusSelector(), opusWithoutChannelCountOrSampleRate);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
  }

  @Test
  public void getMediaFormat_opusNoFields_resolvesInitData() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 2, /* sampleRate= */ 48_000, /* supportsFloat= */ true));
    Format opusWithoutChannelCountOrSampleRate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
            .build();
    enableWithConfiguration(
        renderer, RendererConfiguration.DEFAULT, opusWithoutChannelCountOrSampleRate);

    MediaFormat mediaFormat =
        renderer.getMediaFormat(
            opusWithoutChannelCountOrSampleRate,
            MimeTypes.AUDIO_OPUS,
            /* codecMaxInputSize= */ Format.NO_VALUE,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(2);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).isEqualTo(48_000);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
  }

  @Test
  public void supportsFormat_opus16kHz_queriesSinkAt48kHz() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 2, /* sampleRate= */ 48_000, /* supportsFloat= */ true));
    Format opusWith16kHzContainerInputSampleRate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(16_000)
            .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
            .build();

    @Capabilities
    int capabilities =
        renderer.supportsFormat(createLibopusSelector(), opusWith16kHzContainerInputSampleRate);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
  }

  @Test
  public void supportsFormat_opus16kHzFlagOff_queriesSinkAtContainerRate() throws Exception {
    Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 2, /* sampleRate= */ 16_000, /* supportsFloat= */ false));
    Format opusWith16kHzContainerInputSampleRate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(16_000)
            .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
            .build();

    @Capabilities
    int capabilities =
        renderer.supportsFormat(createLibopusSelector(), opusWith16kHzContainerInputSampleRate);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
  }

  @Test
  public void getMediaFormat_opus16kHz_keepsContainerRateAndRequestsFloat() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 2, /* sampleRate= */ 48_000, /* supportsFloat= */ true));
    Format opusWith16kHzContainerInputSampleRate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(16_000)
            .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
            .build();
    enableWithConfiguration(
        renderer, RendererConfiguration.DEFAULT, opusWith16kHzContainerInputSampleRate);

    MediaFormat mediaFormat =
        renderer.getMediaFormat(
            opusWith16kHzContainerInputSampleRate,
            MimeTypes.AUDIO_OPUS,
            /* codecMaxInputSize= */ Format.NO_VALUE,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(2);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).isEqualTo(16_000);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
  }

  @Test
  public void supportsFormat_opusFlagOff_preservesNoValue() throws Exception {
    Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(createPositiveRateAndChannelsPcmSink());
    Format opusWithoutChannelCountOrSampleRate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
            .build();

    @Capabilities
    int capabilities =
        renderer.supportsFormat(createLibopusSelector(), opusWithoutChannelCountOrSampleRate);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  public void getMediaFormat_opusFlagOff_preservesNoValue() {
    Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(createPositiveRateAndChannelsPcmSink());
    Format opusWithoutChannelCountOrSampleRate =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(OGG_OPUS_ID_HEADER_PAYLOAD))
            .build();

    MediaFormat mediaFormat =
        renderer.getMediaFormat(
            opusWithoutChannelCountOrSampleRate,
            MimeTypes.AUDIO_OPUS,
            /* codecMaxInputSize= */ Format.NO_VALUE,
            /* codecOperatingRate= */ -1f);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(Format.NO_VALUE);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).isEqualTo(Format.NO_VALUE);
  }

  @Test
  public void supportsFormat_opusShortInitData_returnsUnsupportedSubtype() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(createPositiveRateAndChannelsPcmSink());
    MediaCodecSelector selector = createLibopusSelector();
    Format opusWithEmptyCsd = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).build();
    Format opusWithShortCsd =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(new byte[10]))
            .build();

    @Capabilities int emptyCsdCapabilities = renderer.supportsFormat(selector, opusWithEmptyCsd);
    @Capabilities int shortCsdCapabilities = renderer.supportsFormat(selector, opusWithShortCsd);

    assertThat(RendererCapabilities.getFormatSupport(emptyCsdCapabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
    assertThat(RendererCapabilities.getFormatSupport(shortCsdCapabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  public void supportsFormat_sinkSupportsResolvedClearOpus_returnsHandled() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    addDecryptOnlyRawCodec();
    assertThat(MediaCodecUtil.getDecryptOnlyDecoderInfo()).isNotNull();
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(createResolvedAndUnencryptedOpusSink());
    Format unresolvedClearOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 2)))
            .build();

    @Capabilities
    int capabilities = renderer.supportsFormat(createLibopusSelector(), unresolvedClearOpus);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
  }

  @Test
  public void supportsFormat_encryptedOpusWithDecryptOnlyAndDirectSink_returnsUnsupportedDrm()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    addDecryptOnlyRawCodec();
    assertThat(MediaCodecUtil.getDecryptOnlyDecoderInfo()).isNotNull();
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(createResolvedAndUnencryptedOpusSink());
    Format encryptedOpus =
        AUDIO_OPUS
            .buildUpon()
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setCryptoType(C.CRYPTO_TYPE_CUSTOM_BASE)
            .build();

    @Capabilities
    int capabilities = renderer.supportsFormat(createLibopusSelector(), encryptedOpus);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_DRM);
  }

  @Test
  public void getDecoderInfos_sinkSupportsResolvedClearOpus_doesNotReturnDecryptOnly()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    addDecryptOnlyRawCodec();
    assertThat(MediaCodecUtil.getDecryptOnlyDecoderInfo()).isNotNull();
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(createResolvedAndUnencryptedOpusSink());
    Format unresolvedClearOpus =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 2)))
            .build();

    List<MediaCodecInfo> clearDecoders =
        renderer.getDecoderInfos(
            createLibopusSelector(), unresolvedClearOpus, /* requiresSecureDecoder= */ false);

    assertThat(clearDecoders).hasSize(1);
    assertThat(clearDecoders.get(0).name).isEqualTo("c2.media3.opus.libopus.decoder");
  }

  @Test
  public void getDecoderInfos_mp4OpusSixChannel_prefersSixChannelDecoderOverStereo()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            createPcmOnlySink(
                /* channelCount= */ 6, /* sampleRate= */ 48_000, /* supportsFloat= */ false));
    MediaFormat stereoOpusMediaFormat =
        MediaFormat.createAudioFormat(MimeTypes.AUDIO_OPUS, /* sampleRate= */ 48_000, 2);
    stereoOpusMediaFormat.setString("max-channel-count", "2");
    MediaCodecInfo stereoPlatformOpus =
        MediaCodecInfo.newInstance(
            /* name= */ "c2.android.opus.decoder",
            MimeTypes.AUDIO_OPUS,
            MimeTypes.AUDIO_OPUS,
            MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
                .setMediaFormat(stereoOpusMediaFormat)
                .build(),
            /* hardwareAccelerated= */ false,
            /* softwareOnly= */ true,
            /* vendor= */ false);
    MediaCodecInfo libopusExtension =
        ExtensionCodecInfo.newInstance("c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS);
    MediaCodecSelector selector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
            ImmutableList.of(stereoPlatformOpus, libopusExtension);
    Format mp4SixChannelOpusFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .setInitializationData(ImmutableList.of(createOpusHeader(/* channelCount= */ 6)))
            .build();

    List<MediaCodecInfo> decoders =
        renderer.getDecoderInfos(
            selector, mp4SixChannelOpusFormat, /* requiresSecureDecoder= */ false);

    assertThat(decoders).containsExactly(libopusExtension, stereoPlatformOpus).inOrder();
  }

  @Test
  public void getDecoderInfos_nullSampleMimeType_returnsEmptyList() throws Exception {
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build());
    Format formatWithoutMimeType = new Format.Builder().setSampleRate(48_000).build();

    List<MediaCodecInfo> decoderInfos =
        renderer.getDecoderInfos(
            MediaCodecSelector.DEFAULT, formatWithoutMimeType, /* requiresSecureDecoder= */ false);

    assertThat(decoderInfos).isEmpty();
  }

  @Test
  public void render_extensionCodecAdvancingTimestamp_processesStreamOneFirst() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 2_000_000_000_000L;
    FakeAudioExtensionDecoder firstDecoder = new FakeAudioExtensionDecoder();
    firstDecoder.outputTimeUsOffset = 6_500L;
    firstDecoder.holdOutputBuffers = true;
    FakeAudioExtensionDecoder secondDecoder = new FakeAudioExtensionDecoder();
    AtomicInteger decoderIndex = new AtomicInteger();
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(configuration -> {
          FakeAudioExtensionDecoder decoder =
              decoderIndex.getAndIncrement() == 0 ? firstDecoder : secondDecoder;
          return new ExtensionCodecAdapter(configuration.format, decoder) {};
        });
    FakeSampleStream firstStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ -6_500L, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    firstStream.writeData(/* startPositionUs= */ -6_500L);
    FakeSampleStream secondStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    secondStream.writeData(/* startPositionUs= */ 0L);

    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        firstStream,
        /* positionUs= */ firstStreamOffsetUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ firstStreamOffsetUs,
        /* offsetUs= */ firstStreamOffsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    // Queue stream 1's single sample and reach stream 1 EOS while its output is still pending.
    renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    renderer.replaceStream(
        new Format[] {AUDIO_OPUS},
        secondStream,
        /* startPositionUs= */ secondStreamOffsetUs,
        /* offsetUs= */ secondStreamOffsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.setCurrentStreamFinal();
    // Queue stream 2's sample while stream 1's output buffer is still held in the decoder.
    renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    firstDecoder.holdOutputBuffers = false;
    for (int i = 0; i < 20 && !renderer.isEnded(); i++) {
      renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(renderer.isEnded()).isTrue();
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).setOutputStreamOffsetUs(firstStreamOffsetUs);
    inOrder.verify(audioSink).handleBuffer(any(), eq(firstStreamOffsetUs), eq(1));
    inOrder.verify(audioSink).setOutputStreamOffsetUs(secondStreamOffsetUs);
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).handleBuffer(any(), eq(secondStreamOffsetUs), eq(1));
  }

  @Test
  public void render_reusedExtensionCodecAdvancingPts_processesStreamOneFirst() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 2_000_000_000_000L;
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    fakeDecoder.outputTimeUsOffset = 6_500L;
    fakeDecoder.holdOutputBuffers = true;
    ExtensionCodecInfo reusableOpusCodecInfo =
        new ExtensionCodecInfo(/* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS) {
          @Override
          public DecoderReuseEvaluation canReuseCodec(Format oldFormat, Format newFormat) {
            return new DecoderReuseEvaluation(
                name,
                oldFormat,
                newFormat,
                REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                /* discardReasons= */ 0);
          }
        };
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(
            configuration -> new ExtensionCodecAdapter(configuration.format, fakeDecoder) {},
            reusableOpusCodecInfo);
    FakeSampleStream firstStream =
        createFakeSampleStream(
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    FakeSampleStream secondStream =
        createFakeSampleStream(
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        firstStream,
        /* positionUs= */ firstStreamOffsetUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ firstStreamOffsetUs,
        /* offsetUs= */ firstStreamOffsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    // Queue stream 1's sample while its output buffer is held in the decoder.
    renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    renderer.replaceStream(
        new Format[] {AUDIO_OPUS},
        secondStream,
        /* startPositionUs= */ secondStreamOffsetUs,
        /* offsetUs= */ secondStreamOffsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.setCurrentStreamFinal();
    // Queue stream 2's sample into the reused decoder before stream 1's output is released.
    renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    fakeDecoder.holdOutputBuffers = false;
    for (int i = 0; i < 20 && !renderer.isEnded(); i++) {
      renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(renderer.isEnded()).isTrue();
    InOrder inOrder = inOrder(audioSink);
    inOrder.verify(audioSink).setOutputStreamOffsetUs(firstStreamOffsetUs);
    inOrder.verify(audioSink).handleBuffer(any(), eq(firstStreamOffsetUs + 6_500L), eq(1));
    inOrder.verify(audioSink).setOutputStreamOffsetUs(secondStreamOffsetUs);
    inOrder.verify(audioSink).handleDiscontinuity();
    inOrder.verify(audioSink).handleBuffer(any(), eq(secondStreamOffsetUs + 6_500L), eq(1));
  }

  @Test
  public void render_extensionCodec_notifiesOutputStreamOffsetChanges() throws Exception {
    FakeAudioExtensionDecoder fakeDecoder = new FakeAudioExtensionDecoder();
    List<Long> observedOffsets = new ArrayList<>();
    MediaCodecAudioRenderer renderer =
        createExtensionAudioRenderer(configuration ->
            new ExtensionCodecAdapter(configuration.format, fakeDecoder) {
              @Override
              protected void onOutputStreamOffsetUsChanged(long outputStreamOffsetUs) {
                super.onOutputStreamOffsetUsChanged(outputStreamOffsetUs);
                observedOffsets.add(outputStreamOffsetUs);
              }
            });
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 2_000_000_000_000L;
    FakeSampleStream firstStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    firstStream.writeData(/* startPositionUs= */ 0);
    FakeSampleStream secondStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            AUDIO_OPUS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    secondStream.writeData(/* startPositionUs= */ 0);

    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_OPUS},
        firstStream,
        /* positionUs= */ firstStreamOffsetUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ firstStreamOffsetUs,
        /* offsetUs= */ firstStreamOffsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    // Codec init notifies the initial offset.
    renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    assertThat(observedOffsets).containsExactly(firstStreamOffsetUs);
    // Flush/seek notifies the current offset.
    renderer.resetPosition(
        /* positionUs= */ firstStreamOffsetUs + 50_000, /* sampleStreamIsResetToKeyFrame= */ true);
    assertThat(observedOffsets).containsExactly(firstStreamOffsetUs, firstStreamOffsetUs);
    // Position-only reset without codec flush also notifies the current offset.
    renderer.resetPosition(
        /* positionUs= */ firstStreamOffsetUs + 60_000, /* sampleStreamIsResetToKeyFrame= */ false);
    assertThat(observedOffsets)
        .containsExactly(firstStreamOffsetUs, firstStreamOffsetUs, firstStreamOffsetUs);
    // Stream replacement notifies the new stream offset once the transition completes.
    renderer.replaceStream(
        new Format[] {AUDIO_OPUS},
        secondStream,
        /* startPositionUs= */ secondStreamOffsetUs,
        /* offsetUs= */ secondStreamOffsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 20 && !renderer.isEnded(); i++) {
      renderer.render(firstStreamOffsetUs, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(renderer.isEnded()).isTrue();
    assertThat(observedOffsets)
        .containsExactly(
            firstStreamOffsetUs,
            firstStreamOffsetUs,
            firstStreamOffsetUs,
            secondStreamOffsetUs,
            secondStreamOffsetUs)
        .inOrder();
  }

  @Test
  public void handleMessage_queryAudibleOutputWithAudibleSink_reportsTrue() throws Exception {
    MediaCodecAudioRenderer renderer =
        createRendererWithAudioSink(
            new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build());
    AtomicReference<@Nullable Boolean> reportedValue = new AtomicReference<>();

    renderer.handleMessage(
        Renderer.MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT, (Consumer<Boolean>) reportedValue::set);

    assertThat(reportedValue.get()).isTrue();
  }

  @Test
  public void handleMessage_queryAudibleOutputWithNonAudibleSink_reportsFalse() throws Exception {
    AudioSink nonAudibleSink =
        new ForwardingAudioSink(
            new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build()) {
          @Override
          public boolean hasAudibleOutput() {
            return false;
          }
        };
    MediaCodecAudioRenderer renderer = createRendererWithAudioSink(nonAudibleSink);
    AtomicReference<@Nullable Boolean> reportedValue = new AtomicReference<>();

    renderer.handleMessage(
        Renderer.MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT, (Consumer<Boolean>) reportedValue::set);

    assertThat(reportedValue.get()).isFalse();
  }

  private static byte[] createOpusHeader(int channelCount) {
    byte[] header = Arrays.copyOf(OGG_OPUS_ID_HEADER_PAYLOAD, 27);
    header[9] = (byte) channelCount;
    header[18] = 1;
    return header;
  }

  private static MediaCodecSelector createLibopusSelector() {
    return (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
        ImmutableList.of(
            ExtensionCodecInfo.newInstance("c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS));
  }

  private static AudioSink createPcmOnlySink(
      int channelCount, int sampleRate, boolean supportsFloat) {
    return new ForwardingAudioSink(
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build()) {
      @Override
      public boolean supportsFormat(Format pcmFormat) {
        return Objects.equals(pcmFormat.sampleMimeType, MimeTypes.AUDIO_RAW)
            && pcmFormat.pcmEncoding == C.ENCODING_PCM_16BIT
            && pcmFormat.channelCount == channelCount
            && pcmFormat.sampleRate == sampleRate;
      }

      @Override
      public @AudioSink.SinkFormatSupport int getFormatSupport(Format pcmFormat) {
        if (supportsFloat
            && Objects.equals(pcmFormat.sampleMimeType, MimeTypes.AUDIO_RAW)
            && pcmFormat.pcmEncoding == C.ENCODING_PCM_FLOAT
            && pcmFormat.channelCount == channelCount
            && pcmFormat.sampleRate == sampleRate) {
          return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;
        }
        return AudioSink.SINK_FORMAT_UNSUPPORTED;
      }
    };
  }

  private static AudioSink createPositiveRateAndChannelsPcmSink() {
    return new ForwardingAudioSink(
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build()) {
      @Override
      public boolean supportsFormat(Format pcmFormat) {
        return Objects.equals(pcmFormat.sampleMimeType, MimeTypes.AUDIO_RAW)
            && pcmFormat.channelCount > 0
            && pcmFormat.sampleRate > 0;
      }
    };
  }

  private static AudioSink createResolvedAndUnencryptedOpusSink() {
    return new ForwardingAudioSink(
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build()) {
      @Override
      public boolean supportsFormat(Format candidateFormat) {
        if (Objects.equals(candidateFormat.sampleMimeType, MimeTypes.AUDIO_RAW)) {
          return candidateFormat.channelCount > 0 && candidateFormat.sampleRate > 0;
        }
        return Objects.equals(candidateFormat.sampleMimeType, MimeTypes.AUDIO_OPUS)
            && candidateFormat.cryptoType == C.CRYPTO_TYPE_NONE
            && candidateFormat.drmInitData == null
            && candidateFormat.channelCount == 2
            && candidateFormat.sampleRate == 48_000;
      }
    };
  }

  private static void addDecryptOnlyRawCodec() {
    ShadowMediaCodecList.addCodec(
        MediaCodecInfoBuilder.newBuilder()
            .setName("c2.android.raw.decoder")
            .setIsEncoder(false)
            .setCapabilities(
                MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
                    .setMediaFormat(
                        MediaFormat.createAudioFormat(
                            MimeTypes.AUDIO_RAW, /* sampleRate= */ 48_000, /* channelCount= */ 2))
                    .build())
            .build());
    MediaCodecUtil.clearDecoderInfoCache();
  }

  private MediaCodecAudioRenderer createRendererWithAudioSink(AudioSink customAudioSink) {
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            codecAdapterFactory,
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            customAudioSink);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    renderersToRelease.add(renderer);
    return renderer;
  }

  private void setupRendererWithFakeClock(FakeClock fakeClock) {
    mediaCodecAudioRenderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    mediaCodecAudioRenderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
  }

  private void enableAndStartRenderer() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            AUDIO_AAC,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecAudioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {AUDIO_AAC},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.start();
  }

  private MediaCodecAudioRenderer createCodecReusingRenderer() {
    codecAdapterFactory.forceDisableAsynchronous();
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            codecAdapterFactory,
            mediaCodecSelector,
            /* enableDecoderFallback= */ false,
            new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink) {
          @Override
          protected DecoderReuseEvaluation canReuseCodec(
              MediaCodecInfo codecInfo,
              Format oldFormat,
              Format newFormat,
              boolean isAdaptiveFormatChange) {
            return new DecoderReuseEvaluation(
                codecInfo.name,
                oldFormat,
                newFormat,
                REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                /* discardReasons= */ 0);
          }
        };
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    return renderer;
  }

  private void maybeIdleAsynchronousMediaCodecAdapterThreads() {
    if (queueingThread != null) {
      shadowOf(queueingThread.getLooper()).idle();
    }
    if (callbackThread != null) {
      shadowOf(callbackThread.getLooper()).idle();
    }
  }

  private DecoderReuseEvaluation reenableAacWithFloatOffloadSupport(
      AudioOffloadSupport floatOffloadSupport,
      RendererConfiguration firstConfig,
      RendererConfiguration secondConfig)
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    Format pcmFloatFormat =
        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, AUDIO_AAC.channelCount, AUDIO_AAC.sampleRate);
    when(audioSink.getFormatSupport(pcmFloatFormat))
        .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY);
    when(audioSink.getFormatOffloadSupport(pcmFloatFormat)).thenReturn(floatOffloadSupport);
    enableRendererWithSingleSampleStream(firstConfig, AUDIO_AAC);
    mediaCodecAudioRenderer.start();
    renderUntilEnded();
    mediaCodecAudioRenderer.stop();
    mediaCodecAudioRenderer.disable();
    enableRendererWithSingleSampleStream(secondConfig, AUDIO_AAC);
    mediaCodecAudioRenderer.start();
    renderUntilEnded();
    shadowOf(Looper.getMainLooper()).idle();
    ArgumentCaptor<DecoderReuseEvaluation> captor =
        ArgumentCaptor.forClass(DecoderReuseEvaluation.class);
    verify(audioRendererEventListener, times(2)).onAudioInputFormatChanged(any(), captor.capture());
    return captor.getAllValues().get(1);
  }

  /**
   * Enables and starts {@link #mediaCodecAudioRenderer} with PCM offload preferred and a final
   * stream that contains a single sample in the given {@code format}.
   */
  private void enableAndStartRendererWithPcmOffloadPreferred(Format format) throws Exception {
    enableRendererWithSingleSampleStream(RENDERER_CONFIGURATION_PCM_OFFLOAD_ENABLED, format);
    mediaCodecAudioRenderer.start();
  }

  /**
   * Enables {@code renderer} with {@code configuration} and an empty stream in the given {@code
   * format}.
   */
  private static void enableWithConfiguration(
      MediaCodecAudioRenderer renderer, RendererConfiguration configuration, Format format)
      throws Exception {
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(format, ImmutableList.of(END_OF_STREAM_ITEM));
    renderer.enable(
        configuration,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
  }

  private static Format getAudioSinkFormat(Format inputFormat) {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .setChannelCount(inputFormat.channelCount)
        .setSampleRate(inputFormat.sampleRate)
        .setEncoderDelay(inputFormat.encoderDelay)
        .setEncoderPadding(inputFormat.encoderPadding)
        .build();
  }

  private MediaCodecAudioRenderer createExtensionAudioRenderer(
      FakeAudioExtensionDecoder fakeDecoder) {
    return createExtensionAudioRenderer(
        configuration -> new ExtensionCodecAdapter(configuration.format, fakeDecoder) {});
  }

  private MediaCodecAudioRenderer createExtensionAudioRenderer(
      MediaCodecAdapter.Factory adapterFactory) {
    return createExtensionAudioRenderer(
        adapterFactory,
        new ExtensionCodecInfo(/* name= */ "c2.media3.opus.libopus.decoder", MimeTypes.AUDIO_OPUS) {
          @Override
          public boolean needsVorbisToAndroidChannelMappingWorkaround() {
            return true;
          }
        });
  }

  private MediaCodecAudioRenderer createExtensionAudioRenderer(
      MediaCodecAdapter.Factory adapterFactory, MediaCodecInfo... codecInfos) {
    MediaCodecAudioRenderer renderer =
        new MediaCodecAudioRenderer(
            ApplicationProvider.getApplicationContext(),
            adapterFactory,
            (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
                ImmutableList.copyOf(codecInfos),
            /* enableDecoderFallback= */ false,
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            audioRendererEventListener,
            audioSink);
    renderersToRelease.add(renderer);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    return renderer;
  }

  private static Throwable recordError(@Nullable Throwable firstError, Throwable newError) {
    if (firstError == null) {
      return newError;
    }
    if (firstError != newError) {
      firstError.addSuppressed(newError);
    }
    return firstError;
  }

  private void enableRendererWithSingleSampleStream(
      RendererConfiguration configuration, Format format) throws Exception {
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            format,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    mediaCodecAudioRenderer.enable(
        configuration,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecAudioRenderer.setCurrentStreamFinal();
  }

  private void renderUntilEnded() throws ExoPlaybackException {
    while (!mediaCodecAudioRenderer.isEnded()) {
      mediaCodecAudioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      maybeIdleAsynchronousMediaCodecAdapterThreads();
    }
  }

  private static FakeSampleStream createFakeSampleStream(
      Format initialFormat, List<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems) {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            initialFormat,
            sampleStreamItems);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    return fakeSampleStream;
  }

  private static void renderSampleStreamToEnd(
      MediaCodecAudioRenderer renderer,
      Format initialFormat,
      List<FakeSampleStream.FakeSampleStreamItem> sampleStreamItems)
      throws Exception {
    FakeSampleStream fakeSampleStream = createFakeSampleStream(initialFormat, sampleStreamItems);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {initialFormat},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    renderer.setCurrentStreamFinal();
    for (int i = 0; i < 10 && !renderer.isEnded(); i++) {
      renderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    shadowOf(Looper.getMainLooper()).idle();
  }

  private static final class FakeAudioExtensionDecoder
      implements Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException> {

    private final Queue<DecoderInputBuffer> availableInputBuffers;
    private final Queue<SimpleDecoderOutputBuffer> availableOutputBuffers;
    private final Queue<SimpleDecoderOutputBuffer> queuedOutputBuffers;
    private final List<Format> queuedInputBufferFormats;
    private final List<Boolean> queuedSampleFirstSampleFlags;
    private int nextSkippedOutputBufferCount;
    private boolean shouldSkipNextOutputBuffer;
    private long sampleTimeUsToSkip;
    private long outputTimeUsOffset;
    private boolean holdOutputBuffers;
    private byte @Nullable [] firstSupplementalDataBytes;
    private boolean secondSampleHadSupplementalData;
    private boolean lastNonEosSampleHadSupplementalData;
    private int nonEosSampleCount;
    private boolean receivedEos;
    private boolean isReleased;
    private int flushCount;

    private FakeAudioExtensionDecoder() {
      availableInputBuffers = new ArrayDeque<>();
      availableOutputBuffers = new ArrayDeque<>();
      queuedOutputBuffers = new ArrayDeque<>();
      queuedInputBufferFormats = new ArrayList<>();
      queuedSampleFirstSampleFlags = new ArrayList<>();
      sampleTimeUsToSkip = C.TIME_UNSET;
      for (int i = 0; i < 4; i++) {
        DecoderInputBuffer inputBuffer =
            new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT);
        inputBuffer.ensureSpaceForWrite(1024);
        availableInputBuffers.add(inputBuffer);
        availableOutputBuffers.add(new SimpleDecoderOutputBuffer(this::releaseOutputBuffer));
      }
    }

    @Override
    public String getName() {
      return "FakeAudioExtensionDecoder";
    }

    @Override
    public void setOutputStartTimeUs(long outputStartTimeUs) {}

    @Override
    public @Nullable DecoderInputBuffer dequeueInputBuffer() {
      return availableInputBuffers.poll();
    }

    @Override
    public void queueInputBuffer(DecoderInputBuffer inputBuffer) {
      if (inputBuffer.isEndOfStream()) {
        receivedEos = true;
      } else {
        queuedSampleFirstSampleFlags.add(inputBuffer.isFirstSample());
        if (inputBuffer.format != null) {
          queuedInputBufferFormats.add(inputBuffer.format);
        }
        nonEosSampleCount++;
        if (nonEosSampleCount == 2) {
          secondSampleHadSupplementalData = inputBuffer.hasSupplementalData();
        }
        lastNonEosSampleHadSupplementalData = inputBuffer.hasSupplementalData();
        if (inputBuffer.hasSupplementalData()
            && inputBuffer.supplementalData != null
            && firstSupplementalDataBytes == null) {
          firstSupplementalDataBytes = new byte[inputBuffer.supplementalData.remaining()];
          inputBuffer.supplementalData.duplicate().get(firstSupplementalDataBytes);
        }
      }
      SimpleDecoderOutputBuffer outputBuffer = availableOutputBuffers.poll();
      if (outputBuffer != null) {
        if (inputBuffer.isEndOfStream()) {
          outputBuffer.init(inputBuffer.timeUs, /* size= */ 0);
          outputBuffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
          if (nextSkippedOutputBufferCount > 0) {
            outputBuffer.skippedOutputBufferCount = nextSkippedOutputBufferCount;
            nextSkippedOutputBufferCount = 0;
          }
          queuedOutputBuffers.add(outputBuffer);
        } else {
          outputBuffer.init(inputBuffer.timeUs + outputTimeUsOffset, /* size= */ 4);
          outputBuffer.data.putInt(0);
          outputBuffer.data.flip();
          if (shouldSkipNextOutputBuffer || inputBuffer.timeUs == sampleTimeUsToSkip) {
            outputBuffer.shouldBeSkipped = true;
            shouldSkipNextOutputBuffer = false;
            nextSkippedOutputBufferCount++;
            outputBuffer.release();
          } else {
            if (nextSkippedOutputBufferCount > 0) {
              outputBuffer.skippedOutputBufferCount = nextSkippedOutputBufferCount;
              nextSkippedOutputBufferCount = 0;
            }
            queuedOutputBuffers.add(outputBuffer);
          }
        }
      }
      inputBuffer.clear();
      availableInputBuffers.add(inputBuffer);
    }

    @Override
    public @Nullable SimpleDecoderOutputBuffer dequeueOutputBuffer() {
      return holdOutputBuffers ? null : queuedOutputBuffers.poll();
    }

    @Override
    public int getAndResetSkippedOutputBufferCount() {
      int count = nextSkippedOutputBufferCount;
      nextSkippedOutputBufferCount = 0;
      for (SimpleDecoderOutputBuffer outputBuffer : queuedOutputBuffers) {
        count += outputBuffer.skippedOutputBufferCount;
        outputBuffer.skippedOutputBufferCount = 0;
      }
      return count;
    }

    @Override
    public void flush() {
      flushCount++;
      while (!queuedOutputBuffers.isEmpty()) {
        queuedOutputBuffers.poll().release();
      }
    }

    @Override
    public void release() {
      isReleased = true;
      while (!queuedOutputBuffers.isEmpty()) {
        queuedOutputBuffers.poll().release();
      }
      for (int i = availableInputBuffers.size(); i < 4; i++) {
        DecoderInputBuffer inputBuffer =
            new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT);
        inputBuffer.ensureSpaceForWrite(1024);
        availableInputBuffers.add(inputBuffer);
      }
      for (int i = availableOutputBuffers.size(); i < 4; i++) {
        availableOutputBuffers.add(new SimpleDecoderOutputBuffer(this::releaseOutputBuffer));
      }
    }

    private void releaseOutputBuffer(SimpleDecoderOutputBuffer buffer) {
      buffer.clear();
      availableOutputBuffers.add(buffer);
    }
  }

  private static final class FakeDrmSession implements DrmSession {

    private final CryptoConfig cryptoConfig;

    private FakeDrmSession(CryptoConfig cryptoConfig) {
      this.cryptoConfig = cryptoConfig;
    }

    @Override
    public @State int getState() {
      return DrmSession.STATE_OPENED_WITH_KEYS;
    }

    @Override
    public @Nullable DrmSessionException getError() {
      return null;
    }

    @Override
    public UUID getSchemeUuid() {
      return C.WIDEVINE_UUID;
    }

    @Override
    public CryptoConfig getCryptoConfig() {
      return cryptoConfig;
    }

    @Override
    public @Nullable Map<String, String> queryKeyStatus() {
      return null;
    }

    @Override
    public byte @Nullable [] getOfflineLicenseKeySetId() {
      return null;
    }

    @Override
    public boolean requiresSecureDecoder(String mimeType) {
      return false;
    }

    @Override
    public void acquire(DrmSessionEventListener.@Nullable EventDispatcher eventDispatcher) {}

    @Override
    public void release(DrmSessionEventListener.@Nullable EventDispatcher eventDispatcher) {}
  }
}
