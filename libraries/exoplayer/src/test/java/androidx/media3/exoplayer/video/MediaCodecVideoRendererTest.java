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
package androidx.media3.exoplayer.video;

import static android.media.MediaCodec.INFO_TRY_AGAIN_LATER;
import static android.media.MediaCodecInfo.CodecProfileLevel.AV1Level2;
import static android.media.MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10;
import static android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42;
import static android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline;
import static android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionLevelFhd30;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtr;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheSt;
import static android.media.MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel51;
import static android.media.MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41;
import static android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain;
import static android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10;
import static android.os.Build.VERSION.SDK_INT;
import static android.view.Display.DEFAULT_DISPLAY;
import static androidx.media3.common.util.Util.msToUs;
import static androidx.media3.exoplayer.Renderer.STATE_STARTED;
import static androidx.media3.exoplayer.mediacodec.MediaCodecUtil.createCodecProfileLevel;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.format;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.sample;
import static androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition.DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.media.MediaCodec;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.DebugViewProvider;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Effect;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.OnInputFrameProcessedListener;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.SurfaceInfo;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.VideoCompositorSettings;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.VideoGraph;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.Size;
import androidx.media3.common.util.ThrowingRunnable;
import androidx.media3.common.util.TimestampIterator;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.CodecParameters;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.RendererCapabilities.Capabilities;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.ScrubbingModeParameters;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSession;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.mediacodec.ForwardingMediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.mediacodec.SynchronousMediaCodecAdapter;
import androidx.media3.exoplayer.source.ClippingMediaPeriod;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeCryptoConfig;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.robolectric.IdlingMediaCodecAdapterFactory;
import androidx.media3.test.utils.robolectric.RobolectricUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.base.Supplier;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.Bytes;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.MediaCodecInfoBuilder;
import org.robolectric.shadows.ShadowBuild;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowMediaCodec;
import org.robolectric.shadows.ShadowSystemClock;

/** Unit test for {@link MediaCodecVideoRenderer}. */
@RunWith(RobolectricTestParameterInjector.class)
public class MediaCodecVideoRendererTest {
  @Rule public final MockitoRule mockito = MockitoJUnit.rule();
  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private static final Format VIDEO_H264 =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.VIDEO_H264)
          .setWidth(1920)
          .setHeight(1080)
          .build();

  private static final Format VIDEO_H264_24FPS = VIDEO_H264.buildUpon().setFrameRate(24).build();
  private static final Format VIDEO_H264_30FPS = VIDEO_H264.buildUpon().setFrameRate(30).build();
  private static final Format VIDEO_H264_60FPS = VIDEO_H264.buildUpon().setFrameRate(60).build();
  private static final Format VIDEO_H264_24FPS_SECURE =
      VIDEO_H264_24FPS
          .buildUpon()
          .setDrmInitData(new DrmInitData(/* schemeDatas= */ ImmutableList.of()))
          .build();
  private static final Format VIDEO_H264_30FPS_SECURE =
      VIDEO_H264_30FPS
          .buildUpon()
          .setDrmInitData(new DrmInitData(/* schemeDatas= */ ImmutableList.of()))
          .build();

  private static final Format VIDEO_AV1 =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.VIDEO_AV1)
          .setWidth(1920)
          .setHeight(1080)
          .build();

  private static final TrackGroup TRACK_GROUP_H264 = new TrackGroup(VIDEO_H264);

  private static final String FAILING_DECODER_NAME = "test.decoder.fails-after-initializing";
  private static final String OTHER_DECODER_NAME = "test.decoder.other";

  /** The value of the hidden {@code MediaCodec.CodecException.ACTION_RECOVERABLE}. */
  private static final int CODEC_EXCEPTION_ACTION_RECOVERABLE = 2;

  private static final MediaCodecInfo H264_PROFILE8_LEVEL4_HW_MEDIA_CODEC_INFO =
      MediaCodecInfo.newInstance(
          /* name= */ "h264-codec-hw",
          /* mimeType= */ MimeTypes.VIDEO_H264,
          /* codecMimeType= */ MimeTypes.VIDEO_H264,
          /* capabilities= */ createCodecCapabilities(AVCProfileHigh, CodecProfileLevel.AVCLevel4),
          /* hardwareAccelerated= */ true,
          /* softwareOnly= */ false,
          /* vendor= */ false);

  private static final MediaCodecInfo H264_PROFILE8_LEVEL5_SW_MEDIA_CODEC_INFO =
      MediaCodecInfo.newInstance(
          /* name= */ "h264-codec-sw",
          /* mimeType= */ MimeTypes.VIDEO_H264,
          /* codecMimeType= */ MimeTypes.VIDEO_H264,
          /* capabilities= */ createCodecCapabilities(AVCProfileHigh, CodecProfileLevel.AVCLevel5),
          /* hardwareAccelerated= */ false,
          /* softwareOnly= */ true,
          /* vendor= */ false);

  private Looper testMainLooper;
  private Surface surface;
  private MediaCodecVideoRenderer mediaCodecVideoRenderer;
  private MediaCodecSelector mediaCodecSelector;
  private IdlingMediaCodecAdapterFactory codecAdapterFactory;
  private @Nullable Format currentOutputFormat;

  @Mock private VideoRendererEventListener eventListener;

  @Before
  public void setUp() throws Exception {
    testMainLooper = Looper.getMainLooper();
    codecAdapterFactory =
        new IdlingMediaCodecAdapterFactory(ApplicationProvider.getApplicationContext());
    mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          MediaFormat mediaFormat = new MediaFormat();
          mediaFormat.setString(MediaFormat.KEY_MIME, mimeType);
          if (requiresSecureDecoder) {
            mediaFormat.setFeatureEnabled(CodecCapabilities.FEATURE_SecurePlayback, true);
          }
          CodecCapabilities capabilities =
              MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
                  .setMediaFormat(mediaFormat)
                  .setColorFormats(new int[0])
                  .setProfileLevels(new CodecProfileLevel[0])
                  .build();
          return Collections.singletonList(
              MediaCodecInfo.newInstance(
                  /* name= */ "name",
                  /* mimeType= */ mimeType,
                  /* codecMimeType= */ mimeType,
                  capabilities,
                  /* hardwareAccelerated= */ false,
                  /* softwareOnly= */ true,
                  /* vendor= */ false));
        };
    Flags.enableFlag(Flags.FLAG_VIDEO_RENDERER_DURATION_TO_PROGRESS);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          public long getDurationToProgressUs(
              long positionUs,
              long elapsedRealtimeUs,
              boolean isOnBufferAvailableListenerRegistered) {
            return super.getDurationToProgressUs(
                positionUs, elapsedRealtimeUs, isOnBufferAvailableListenerRegistered);
          }

          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat) {
            super.onOutputFormatChanged(format, mediaFormat);
            currentOutputFormat = format;
          }
        };

    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    surface =
        new Surface(new SurfaceTexture(/* texName= */ 0)) {

          @Override
          public boolean isValid() {
            return true; // Pretend to be valid, so the renderer always uses the surface for output.
          }
        };
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
  }

  @After
  public void cleanUp() {
    if (mediaCodecVideoRenderer.getState() == Renderer.STATE_STARTED) {
      mediaCodecVideoRenderer.stop();
    }
    if (mediaCodecVideoRenderer.getState() == Renderer.STATE_ENABLED) {
      mediaCodecVideoRenderer.disable();
    }
    mediaCodecVideoRenderer.reset();
    mediaCodecVideoRenderer.release();
    surface.release();
  }

  @Test
  public void render_withSkippedInputBuffers_updatesFrameRateEstimator() throws Exception {
    Format formatNoFrameRate = VIDEO_H264.buildUpon().setFrameRate(Format.NO_VALUE).build();
    List<FakeSampleStream.FakeSampleStreamItem> samples = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      samples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    samples.add(END_OF_STREAM_ITEM);

    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ formatNoFrameRate,
            samples);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    long startPositionUs = 200_000; // Skips first ~6 samples.
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {formatNoFrameRate},
        fakeSampleStream,
        /* positionUs= */ startPositionUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ startPositionUs,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.start();

    for (int i = 0; i < 25; i++) {
      mediaCodecVideoRenderer.render(startPositionUs, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      ShadowLooper.idleMainLooper();
    }

    // Verify that skipped buffers are counted.
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    // We expect 7 buffers to be skipped at output (timestamps < 200_000).
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(7);

    // Verify that frame rate is estimated and used in getDurationToProgressUs.
    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            startPositionUs, SystemClock.elapsedRealtime() * 1000, true);
    // It should not be the default duration if it synced.
    assertThat(durationToProgressUs).isNotEqualTo(10_000L);
  }

  @Test
  public void render_withLateBuffer_dropsBuffer() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000), // Late buffer.
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    int posUs = 80_001; // Ensures buffer will be 30_001us late.
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      posUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onDroppedFrames(eq(1), anyLong());
  }

  @Test
  public void render_withVeryLateBuffer_dropsBuffersUpstream() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 20_000))); // Very late buffer.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Ensure existing buffer will be 1 second late and new (not yet read) buffers are available
    // to be skipped and to skip to in the input stream.
    int posUs = 1_020_000;
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 30_000),
            oneByteSample(/* timeUs= */ 1_020_000, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 1_200_000),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the new keyframe has been processed and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 10_000;
    }

    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(3);
    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(1);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void isReady_withoutSurfaceAfterSkippingLateBuffer_returnsFalse(
      @TestParameter boolean useImageReaderPlaceholderSurface) throws Exception {
    setImageReaderPlaceholderSurfaceEnabled(useImageReaderPlaceholderSurface);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat) {
            super.onOutputFormatChanged(format, mediaFormat);
            currentOutputFormat = format;
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 300_000),
                oneByteSample(/* timeUs= */ 400_000, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 500_000),
                oneByteSample(/* timeUs= */ 600_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    // Should not take more than 5 render invocations to process first frame.
    int renderCount = 0;
    while (decoderCounters.skippedOutputBufferCount < 1 && renderCount < 5) {
      // Skip first frame as it is just slightly too late.
      mediaCodecVideoRenderer.render(30_001, SystemClock.elapsedRealtime() * 1000);
      renderCount++;
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      shadowOf(testMainLooper).idle();
    }

    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(1);
    assertThat(mediaCodecVideoRenderer.isReady()).isFalse();
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void isReady_withoutSurfaceAfterDroppingDueToVeryLateBuffer_returnsFalse(
      @TestParameter boolean useImageReaderPlaceholderSurface) throws Exception {
    setImageReaderPlaceholderSurfaceEnabled(useImageReaderPlaceholderSurface);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat) {
            super.onOutputFormatChanged(format, mediaFormat);
            currentOutputFormat = format;
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 300_000),
                oneByteSample(/* timeUs= */ 400_000, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 500_000),
                oneByteSample(/* timeUs= */ 600_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    // Should not take more than 5 render invocations to process first frame.
    int renderCount = 0;
    while (decoderCounters.skippedOutputBufferCount < 1 && renderCount < 5) {
      // Drop to second keyframe as first frame is very late.
      mediaCodecVideoRenderer.render(500_001, SystemClock.elapsedRealtime() * 1000);
      renderCount++;
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      shadowOf(testMainLooper).idle();
    }

    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(3);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(1);
    assertThat(mediaCodecVideoRenderer.isReady()).isFalse();
  }

  @Test
  public void render_earlyWithoutSurfaceAndStarted_skipsBuffer(
      @TestParameter boolean useImageReaderPlaceholderSurface) throws Exception {
    setImageReaderPlaceholderSurfaceEnabled(useImageReaderPlaceholderSurface);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Set placeholder surface.
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, null);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    int posUs = 20_001; // Ensures buffer will be 29_999us early.
    mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void render_earlyWithoutSurfaceAndNotStarted_doesNotSkipBuffer(
      @TestParameter boolean useImageReaderPlaceholderSurface) throws Exception {
    setImageReaderPlaceholderSurfaceEnabled(useImageReaderPlaceholderSurface);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Set placeholder surface.
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, null);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.setCurrentStreamFinal();
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    int posUs = 20_001; // Ensures buffer will be 29_999us early.
    for (int i = 0; i < 3; i++) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 10_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(0);
  }

  @Test
  public void render_withCustomEarlySchedulingThreshold_rendersEarlyFrame() throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .setEarlySchedulingThresholdUs(100_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);

    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 90_000), // Early buffer, but within 100ms.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.start();
    // Invoke render a couple of times so that the release control has a starting position.
    for (int i = 0; i < 3; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    for (int i = 0; i < 3; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 20, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void render_withNegativeCustomEarlySchedulingThreshold_rendersLateFrame()
      throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .setEarlySchedulingThresholdUs(-10_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000), // Buffer at 50ms.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    // Invoke render a couple of times so that the release control has a starting position.
    for (int i = 0; i < 3; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Render at position 45_000us. The sample at 50_000us is 5_000us early.
    // Early threshold is -10_000us and so sample should NOT be rendered.
    mediaCodecVideoRenderer.render(/* positionUs= */ 45_000, SystemClock.elapsedRealtime() * 1000);
    codecAdapterFactory.idleQueueingAndCallbackThreads();
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    // Only the first frame (at time 0) should be rendered.
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);

    // Now render at position 60_000us.
    // The sample at 50_000 is 10_000 late and so it SHOULD be rendered.
    mediaCodecVideoRenderer.render(/* positionUs= */ 60_000, SystemClock.elapsedRealtime() * 1000);
    codecAdapterFactory.idleQueueingAndCallbackThreads();
    shadowOf(testMainLooper).idle();

    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void render_withNewSurfaceAndAlreadyReadyWithPlaceholder_canRenderFirstFrameImmediately(
      @TestParameter boolean useImageReaderPlaceholderSurface) throws Exception {
    setImageReaderPlaceholderSurfaceEnabled(useImageReaderPlaceholderSurface);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 10_000),
                oneByteSample(/* timeUs= */ 20_000),
                oneByteSample(/* timeUs= */ 30_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Set placeholder surface.
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, null);
    // Enable at a non-zero start position to ensure the renderer isn't ready with one render call.
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 20_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    while (!mediaCodecVideoRenderer.isReady()) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    ShadowLooper.idleMainLooper(); // Ensure all pending events are delivered.
    verify(eventListener, never()).onRenderedFirstFrame(any(), anyLong());

    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    ShadowLooper.idleMainLooper(); // Ensure all pending events are delivered.

    verify(eventListener).onRenderedFirstFrame(any(), anyLong());
  }

  @Test
  public void render_withBufferLimitEqualToNumberOfSamples_rendersLastFrameAfterEndOfStream()
      throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 10_000),
                oneByteSample(/* timeUs= */ 20_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Seek to time after samples.
    fakeSampleStream.seekToUs(30_000, /* allowTimeBeyondBuffer= */ true);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(
                new ForwardingSynchronousMediaCodecAdapterWithBufferLimit.Factory(
                    /* bufferLimit= */ 3))
            .setMediaCodecSelector(mediaCodecSelector)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 30_000,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    // Call to render should have read all samples up to but not including the END_OF_STREAM_ITEM.
    assertThat(mediaCodecVideoRenderer.hasReadStreamToEnd()).isFalse();
    int posUs = 30_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void render_withoutSampleDependencies_rendersLastFrameAfterEndOfStream() throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                // Second buffer will be skipped before decoder during a seek.
                oneByteSample(/* timeUs= */ 10_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                // Last buffer without sample dependencies will be rendered.
                oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Seek to time after samples.
    fakeSampleStream.seekToUs(30_000, /* allowTimeBeyondBuffer= */ true);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(
                new ForwardingSynchronousMediaCodecAdapterWithBufferLimit.Factory(
                    /* bufferLimit= */ 3))
            .setMediaCodecSelector(mediaCodecSelector)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 30_000,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    // Call to render has read all samples including the END_OF_STREAM_ITEM because the
    // previous sample is skipped before decoding.
    assertThat(mediaCodecVideoRenderer.hasReadStreamToEnd()).isTrue();
    int posUs = 30_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    // First key frame is decoded and skipped as an output buffer.
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    // Second frame is skipped before the decoder, as an input buffer.
    assertThat(argumentDecoderCounters.getValue().skippedInputBufferCount).isEqualTo(1);
    // Last frame is rendered.
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void render_withoutSampleDependenciesOnMt5896AvcDecoder_skipsNoDecoderInputBuffers()
      throws Exception {
    ShadowBuild.setHardware("mt5896");

    DecoderCounters decoderCounters =
        renderPreStartNonReferenceSamples(
            "c2.mtk.avc.decoder", VIDEO_H264, AVCProfileHigh, CodecProfileLevel.AVCLevel4);

    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  @Config(minSdk = 31)
  public void render_withoutSampleDependenciesOnMt9689HevcDecoder_skipsNoDecoderInputBuffers()
      throws Exception {
    ShadowBuild.setSystemOnChipModel("MT9689");
    Format hevcFormat = VIDEO_H264.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).build();

    DecoderCounters decoderCounters =
        renderPreStartNonReferenceSamples(
            "c2.mtk.hevc.decoder", hevcFormat, HEVCProfileMain, HEVCMainTierLevel41);

    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  @Config(minSdk = 31)
  public void render_withoutSampleDependenciesOnMt9689HevcSecureDecoder_skipsNoDecoderInputBuffers()
      throws Exception {
    ShadowBuild.setSystemOnChipModel("MT9689");
    Format hevcFormat = VIDEO_H264.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).build();

    DecoderCounters decoderCounters =
        renderPreStartNonReferenceSamples(
            "c2.mtk.hevc.decoder.secure", hevcFormat, HEVCProfileMain, HEVCMainTierLevel41);

    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void render_withoutSampleDependenciesOnOtherDeviceMtkDecoder_skipsDecoderInputBuffers()
      throws Exception {
    ShadowBuild.setHardware("other");

    DecoderCounters decoderCounters =
        renderPreStartNonReferenceSamples(
            "c2.mtk.avc.decoder", VIDEO_H264, AVCProfileHigh, CodecProfileLevel.AVCLevel4);

    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void render_withoutSampleDependenciesOnMt5896OtherDecoder_skipsDecoderInputBuffers()
      throws Exception {
    ShadowBuild.setHardware("mt5896");

    DecoderCounters decoderCounters =
        renderPreStartNonReferenceSamples(
            "other.avc.decoder", VIDEO_H264, AVCProfileHigh, CodecProfileLevel.AVCLevel4);

    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);
  }

  private DecoderCounters renderPreStartNonReferenceSamples(
      String codecName, Format format, int profile, int level) throws Exception {
    ShadowMediaCodec.addDecoder(
        codecName,
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 100_000,
            /* outputBufferSize= */ 100_000,
            /* codec= */ (in, out) -> {}));
    String mimeType = checkNotNull(format.sampleMimeType);
    MediaCodecInfo codecInfo =
        MediaCodecInfo.newInstance(
            codecName,
            mimeType,
            mimeType,
            /* capabilities= */ createCodecCapabilities(profile, level),
            /* hardwareAccelerated= */ true,
            /* softwareOnly= */ false,
            /* vendor= */ true);
    MediaCodecSelector customCodecSelector =
        (requestedMimeType, requiresSecureDecoder, requiresTunnelingDecoder) ->
            ImmutableList.of(codecInfo);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ format,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 10_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 20_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    fakeSampleStream.seekToUs(30_000, /* allowTimeBeyondBuffer= */ true);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(
                new ForwardingSynchronousMediaCodecAdapterWithBufferLimit.Factory(
                    /* bufferLimit= */ 3))
            .setMediaCodecSelector(customCodecSelector)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 30_000,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    int posUs = 30_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    return argumentDecoderCounters.getValue();
  }

  @Test
  public void render_withoutSampleDependenciesAndShortDuration_skipsNoDecoderInputBuffers()
      throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(30_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(
                    /* timeUs= */ DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US,
                    C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(
                    /* timeUs= */ DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US + 10_000,
                    C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(
                    /* timeUs= */ DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US + 20_000,
                    C.BUFFER_FLAG_NOT_DEPENDED_ON),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Seek to time after samples.
    fakeSampleStream.seekToUs(30_000, /* allowTimeBeyondBuffer= */ true);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(
                new ForwardingSynchronousMediaCodecAdapterWithBufferLimit.Factory(
                    /* bufferLimit= */ 5))
            .setMediaCodecSelector(mediaCodecSelector)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ DEFAULT_WINDOW_OFFSET_IN_FIRST_PERIOD_US + 30_000,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    // Call to render has read all samples including the END_OF_STREAM_ITEM.
    assertThat(mediaCodecVideoRenderer.hasReadStreamToEnd()).isTrue();
    int posUs = 30_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().skippedInputBufferCount).isEqualTo(0);
  }

  @Test
  public void
      render_withClippingMediaPeriodAndBufferContainingLastAndClippingSamples_rendersLastFrame()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    // Set up MediaPeriod with samples.
    MediaSource.MediaPeriodId fakeMediaPeriodId = new MediaSource.MediaPeriodId(new Object());
    FakeMediaPeriod mediaPeriod =
        new FakeMediaPeriod(
            new TrackGroupArray(TRACK_GROUP_H264),
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(/* windowIndex= */ 0, fakeMediaPeriodId),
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
            FakeSampleStream fakeSampleStream =
                new FakeSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    /* fakeSampleStreamItems= */ ImmutableList.of(
                        oneByteSample(/* timeUs= */ 90, C.BUFFER_FLAG_KEY_FRAME),
                        oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                        END_OF_STREAM_ITEM));
            fakeSampleStream.writeData(0);
            return fakeSampleStream;
          }
        };
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            mediaPeriod,
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 100);
    AtomicBoolean periodPrepared = new AtomicBoolean();
    clippingMediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            clippingMediaPeriod.continueLoading(
                new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
          }
        },
        /* positionUs= */ 100);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
    SampleStream[] sampleStreams = new SampleStream[1];
    clippingMediaPeriod.selectTracks(
        new ExoTrackSelection[] {new FixedTrackSelection(TRACK_GROUP_H264, /* track= */ 0)},
        /* mayRetainStreamFlags= */ new boolean[] {false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[] {true},
        /* positionUs= */ 100);
    clippingMediaPeriod.readDiscontinuity();
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(
                new ForwardingSynchronousMediaCodecAdapterWithBufferLimit.Factory(
                    /* bufferLimit= */ 3))
            .setMediaCodecSelector(mediaCodecSelector)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        sampleStreams[0],
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 100,
        /* offsetUs= */ 0,
        fakeMediaPeriodId);

    mediaCodecVideoRenderer.start();
    // Call to render should have read all samples up before endUs.
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000L);
    assertThat(mediaCodecVideoRenderer.hasReadStreamToEnd()).isTrue();
    // Following call to render should force-render last frame.
    mediaCodecVideoRenderer.render(100, SystemClock.elapsedRealtime() * 1000L);
    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void render_withClippingMediaPeriodSetCurrentStreamFinal_rendersLastFrame()
      throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    // Set up MediaPeriod with samples.
    MediaSource.MediaPeriodId fakeMediaPeriodId = new MediaSource.MediaPeriodId(new Object());
    FakeMediaPeriod mediaPeriod =
        new FakeMediaPeriod(
            new TrackGroupArray(TRACK_GROUP_H264),
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* trackDataFactory= */ (format, mediaPeriodId) -> ImmutableList.of(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(/* windowIndex= */ 0, fakeMediaPeriodId),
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
            FakeSampleStream fakeSampleStream =
                new FakeSampleStream(
                    allocator,
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    initialFormat,
                    /* fakeSampleStreamItems= */ ImmutableList.of(
                        oneByteSample(/* timeUs= */ 90, C.BUFFER_FLAG_KEY_FRAME),
                        oneByteSample(/* timeUs= */ 200, C.BUFFER_FLAG_KEY_FRAME),
                        END_OF_STREAM_ITEM));
            fakeSampleStream.writeData(0);
            return fakeSampleStream;
          }
        };
    ClippingMediaPeriod clippingMediaPeriod =
        new ClippingMediaPeriod(
            mediaPeriod,
            /* enableInitialDiscontinuity= */ true,
            /* startUs= */ 0,
            /* endUs= */ 100);
    AtomicBoolean periodPrepared = new AtomicBoolean();
    clippingMediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            periodPrepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            clippingMediaPeriod.continueLoading(
                new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
          }
        },
        /* positionUs= */ 100);
    RobolectricUtil.runMainLooperUntil(periodPrepared::get);
    SampleStream[] sampleStreams = new SampleStream[1];
    clippingMediaPeriod.selectTracks(
        new ExoTrackSelection[] {new FixedTrackSelection(TRACK_GROUP_H264, /* track= */ 0)},
        /* mayRetainStreamFlags= */ new boolean[] {false},
        sampleStreams,
        /* streamResetFlags= */ new boolean[] {true},
        /* positionUs= */ 100);
    clippingMediaPeriod.readDiscontinuity();
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(
                new ForwardingSynchronousMediaCodecAdapterWithBufferLimit.Factory(
                    /* bufferLimit= */ 3))
            .setMediaCodecSelector(mediaCodecSelector)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        sampleStreams[0],
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 100,
        /* offsetUs= */ 0,
        fakeMediaPeriodId);

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Call to render should have read all samples up before endUs.
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000L);
    assertThat(mediaCodecVideoRenderer.hasReadStreamToEnd()).isTrue();
    // Following call to render should force-render last frame.
    mediaCodecVideoRenderer.render(100, SystemClock.elapsedRealtime() * 1000L);
    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  @SuppressWarnings("deprecation") // Testing propagation of deprecated unappliedRotationDegrees.
  public void render_sendsVideoSizeChangeWithCurrentFormatValues() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    mediaCodecVideoRenderer.start();

    int positionUs = 0;
    do {
      mediaCodecVideoRenderer.render(positionUs, SystemClock.elapsedRealtime() * 1000);
      positionUs += 10;
    } while (!mediaCodecVideoRenderer.isEnded());
    shadowOf(testMainLooper).idle();

    verify(eventListener)
        .onVideoSizeChanged(
            new VideoSize(VIDEO_H264.width, VIDEO_H264.height, VIDEO_H264.pixelWidthHeightRatio));
  }

  @Test
  public void
      render_withMultipleQueued_sendsVideoSizeChangedWithCorrectPixelAspectRatioWhenMultipleQueued()
          throws Exception {
    Format pAsp1 = VIDEO_H264.buildUpon().setPixelWidthHeightRatio(1f).build();
    Format pAsp2 = VIDEO_H264.buildUpon().setPixelWidthHeightRatio(2f).build();
    Format pAsp3 = VIDEO_H264.buildUpon().setPixelWidthHeightRatio(3f).build();

    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ pAsp1,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    SystemClock.setCurrentTimeMillis(876_000_000);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {pAsp1, pAsp2, pAsp3},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, msToUs(SystemClock.elapsedRealtime()));
    ShadowSystemClock.advanceBy(Duration.ofMillis(10));
    mediaCodecVideoRenderer.render(/* positionUs= */ 10_000, msToUs(SystemClock.elapsedRealtime()));

    fakeSampleStream.append(
        ImmutableList.of(
            format(pAsp2),
            oneByteSample(/* timeUs= */ 20_000),
            oneByteSample(/* timeUs= */ 40_000),
            format(pAsp3),
            oneByteSample(/* timeUs= */ 60_000),
            oneByteSample(/* timeUs= */ 80_000),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 20_000);
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    int positionUs = 20_000;
    do {
      ShadowSystemClock.advanceBy(Duration.ofMillis(2));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 2_000;
    } while (!mediaCodecVideoRenderer.isEnded());
    shadowOf(testMainLooper).idle();

    ArgumentCaptor<VideoSize> videoSizesCaptor = ArgumentCaptor.forClass(VideoSize.class);
    verify(eventListener, times(3)).onVideoSizeChanged(videoSizesCaptor.capture());
    assertThat(
            videoSizesCaptor.getAllValues().stream()
                .map(videoSize -> videoSize.pixelWidthHeightRatio)
                .collect(Collectors.toList()))
        .containsExactly(1f, 2f, 3f);
  }

  @Test
  public void render_includingResetPosition_keepsOutputFormatInVideoFrameMetadataListener()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    mediaCodecVideoRenderer.resetPosition(0, /* sampleStreamIsResetToKeyFrame= */ true);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    int positionUs = 10;
    do {
      mediaCodecVideoRenderer.render(positionUs, SystemClock.elapsedRealtime() * 1000);
      positionUs += 10;
    } while (!mediaCodecVideoRenderer.isEnded());
    shadowOf(testMainLooper).idle();

    assertThat(currentOutputFormat).isEqualTo(VIDEO_H264);
  }

  @Config(maxSdk = 29)
  @Test
  public void render_withIncompatibleFrameRateChangeUpToSdk29_discardsCodec() throws Exception {
    SystemClock.setCurrentTimeMillis(876_000_000);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_24FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_24FPS, VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    // Render first sample to initialize codec.
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, msToUs(SystemClock.elapsedRealtime()));
    codecAdapterFactory.idleQueueingAndCallbackThreads();
    shadowOf(testMainLooper).idle();

    // Feed format change from 24->30 fps, which is not generally compatible and should reset codec.
    fakeSampleStream.append(
        ImmutableList.of(
            format(VIDEO_H264_30FPS),
            oneByteSample(/* timeUs= */ 80_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 40_000);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until format change is processed and renderer reaches end of stream.
    int positionUs = 40_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoDecoderReleased(any());
    verify(eventListener, times(2)).onVideoDecoderInitialized(any(), anyLong(), anyLong());
  }

  @Config(minSdk = 30)
  @Test
  public void render_withIncompatibleFrameRateChangeFromSdk30_keepsCodec() throws Exception {
    SystemClock.setCurrentTimeMillis(876_000_000);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_24FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_24FPS, VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    // Render first sample to initialize codec.
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, msToUs(SystemClock.elapsedRealtime()));
    codecAdapterFactory.idleQueueingAndCallbackThreads();
    shadowOf(testMainLooper).idle();

    // Feed format change.
    fakeSampleStream.append(
        ImmutableList.of(
            format(VIDEO_H264_30FPS),
            oneByteSample(/* timeUs= */ 80_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 40_000);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until format change is processed and renderer reaches end of stream.
    int positionUs = 40_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener, never()).onVideoDecoderReleased(any());
    verify(eventListener).onVideoDecoderInitialized(any(), anyLong(), anyLong());
  }

  @Test
  public void render_withCompatibleFrameRateChange_keepsCodec() throws Exception {
    SystemClock.setCurrentTimeMillis(876_000_000);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_30FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS, VIDEO_H264_60FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    // Render first sample to initialize codec.
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, msToUs(SystemClock.elapsedRealtime()));
    codecAdapterFactory.idleQueueingAndCallbackThreads();
    shadowOf(testMainLooper).idle();

    // Feed format change from 30->60 fps, which should be compatible without reset.
    fakeSampleStream.append(
        ImmutableList.of(
            format(VIDEO_H264_60FPS),
            oneByteSample(/* timeUs= */ 80_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 40_000);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until format change is processed and renderer reaches end of stream.
    int positionUs = 40_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener, never()).onVideoDecoderReleased(any());
    verify(eventListener).onVideoDecoderInitialized(any(), anyLong(), anyLong());
  }

  // Robolectric's CodecCapabilitiesBuilder only populates supported feature flags (such as
  // FEATURE_SecurePlayback) on API 29+.
  @Config(minSdk = 29)
  @Test
  public void render_withIncompatibleFrameRateChangeAtSecureAdaptiveSwitch_keepsCodec()
      throws Exception {
    SystemClock.setCurrentTimeMillis(876_000_000);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            getFakeDrmSessionManager(),
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_24FPS_SECURE,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_24FPS_SECURE, VIDEO_H264_30FPS_SECURE},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    // Render first sample to initialize codec.
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, msToUs(SystemClock.elapsedRealtime()));
    codecAdapterFactory.idleQueueingAndCallbackThreads();
    shadowOf(testMainLooper).idle();

    // Feed format change from 24->30 fps, which is not generally compatible, but should still keep
    // the codec to avoid a black frame.
    fakeSampleStream.append(
        ImmutableList.of(
            format(VIDEO_H264_30FPS_SECURE),
            oneByteSample(/* timeUs= */ 80_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 40_000);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until format change is processed and renderer reaches end of stream.
    int positionUs = 40_000;
    while (!mediaCodecVideoRenderer.isEnded()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener, never()).onVideoDecoderReleased(any());
    verify(eventListener).onVideoDecoderInitialized(any(), anyLong(), anyLong());
  }

  @Config(maxSdk = 29)
  @Test
  public void render_withIncompatibleFrameRateChangeAtSecureTransitionUpToSdk29_discardsCodec()
      throws Exception {
    SystemClock.setCurrentTimeMillis(876_000_000);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            getFakeDrmSessionManager(),
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_24FPS_SECURE,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            getFakeDrmSessionManager(),
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_30FPS_SECURE,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_24FPS_SECURE},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();

    // Render until all samples of first stream are read.
    int positionUs = 0;
    while (!mediaCodecVideoRenderer.hasReadStreamToEnd()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    // Replace stream from 24->30 fps, which is not generally compatible and should reset the codec.
    mediaCodecVideoRenderer.replaceStream(
        new Format[] {VIDEO_H264_30FPS_SECURE},
        fakeSampleStream2,
        /* startPositionUs= */ 80_000,
        /* offsetUs= */ 80_000,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until end of stream.
    while (!mediaCodecVideoRenderer.isEnded()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoDecoderReleased(any());
    verify(eventListener, times(2)).onVideoDecoderInitialized(any(), anyLong(), anyLong());
  }

  @Config(minSdk = 30)
  @Test
  public void render_withIncompatibleFrameRateChangeAtSecureTransitionFromSdk30_keepsCodec()
      throws Exception {
    SystemClock.setCurrentTimeMillis(876_000_000);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            getFakeDrmSessionManager(),
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_24FPS_SECURE,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            getFakeDrmSessionManager(),
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264_30FPS_SECURE,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 40_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_24FPS_SECURE},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();

    // Render until all samples of first stream are read.
    int positionUs = 0;
    while (!mediaCodecVideoRenderer.hasReadStreamToEnd()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    // Replace stream from 24->30 fps, which is not generally compatible and should reset the codec.
    mediaCodecVideoRenderer.replaceStream(
        new Format[] {VIDEO_H264_30FPS_SECURE},
        fakeSampleStream2,
        /* startPositionUs= */ 80_000,
        /* offsetUs= */ 80_000,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until end of stream.
    while (!mediaCodecVideoRenderer.isEnded()) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(40));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      positionUs += 40_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener, never()).onVideoDecoderReleased(any());
    verify(eventListener).onVideoDecoderInitialized(any(), anyLong(), anyLong());
  }

  @Test
  public void render_withLateBufferWithoutDependencies_dropsInputBuffers() throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(
                    /* timeUs= */ 20_000))); // Late buffer triggers input buffer dropping.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(50_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Ensure existing buffer will be ~280ms late and new (not yet read) buffers are available
    // to be dropped.
    int posUs = 300_000;
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 30_000, C.BUFFER_FLAG_NOT_DEPENDED_ON), // Dropped on input.
            oneByteSample(/* timeUs= */ 300_000), // Caught up - render.
            oneByteSample(/* timeUs= */ 500_000), // Last buffer is always rendered.
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the non-dropped frame is reached and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(2);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(2);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  public void render_withLateAV1BufferWithoutDependencies_dropsInputBuffers() throws Exception {
    // ShadowMediaCodec does not respect the MediaFormat.KEY_MAX_INPUT_SIZE value requested
    // so we have to specify large buffers here.
    ShadowMediaCodec.addDecoder(
        "name",
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 2_000_000,
            /* outputBufferSize= */ 2_000_000,
            /* codec= */ (in, out) -> {}));
    byte[] syncFrameBytes =
        createByteArray(
            0x0A, 0x0E, 0x00, 0x00, 0x00, 0x24, 0xC6, 0xAB, 0xDF, 0x3E, 0xFE, 0x24, 0x04, 0x04,
            0x04, 0x10, 0x32, 0x32, 0x10, 0x00, 0xC8, 0xC6, 0x00, 0x00, 0x0C, 0x00, 0x00, 0x00,
            0x12, 0x03, 0xCE, 0x0A, 0x5C, 0x9B, 0xB6, 0x7C, 0x34, 0x88, 0x82, 0x3E, 0x0D, 0x3E,
            0xC2, 0x98, 0x91, 0x6A, 0x5C, 0x80, 0x03, 0xCE, 0x0A, 0x5C, 0x9B, 0xB6, 0x7C, 0x48,
            0x35, 0x54, 0xD8, 0x9D, 0x6C, 0x37, 0xD3, 0x4C, 0x4E, 0xD4, 0x6F, 0xF4);
    byte[] notDependedOnFrameBytes =
        createByteArray(
            0x32, 0x1A, 0x30, 0xC0, 0x00, 0x1D, 0x66, 0x68, 0x46, 0xC9, 0x38, 0x00, 0x60, 0x10,
            0x20, 0x80, 0x20, 0x00, 0x00, 0x01, 0x8B, 0x7A, 0x87, 0xF9, 0xAA, 0x2D, 0x0F, 0x2C);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_AV1,
            ImmutableList.of(
                sample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME, syncFrameBytes), // First frame
                oneByteSample(
                    /* timeUs= */ 20_000))); // Late buffer triggers input buffer dropping.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(50_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_AV1},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Ensure existing buffer will be ~280ms late and new (not yet read) buffers are available
    // to be dropped.
    int posUs = 300_000;
    fakeSampleStream.append(
        ImmutableList.of(
            sample(
                /* timeUs= */ 30_000, /* flags= */ 0, notDependedOnFrameBytes), // Dropped on input.
            oneByteSample(/* timeUs= */ 300_000), // Caught up - render.
            oneByteSample(/* timeUs= */ 500_000), // Last buffer is always rendered.
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the non-dropped frame is reached and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(2);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(2);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  public void render_decoderFailsAfterInitializingWithFallbackEnabled_recoversWithOtherDecoder()
      throws Exception {
    AtomicInteger failingDecoderProcessCallCount = new AtomicInteger();
    AtomicInteger otherDecoderProcessCallCount = new AtomicInteger();
    addDecoderFailingOnSecondBuffer(
        FAILING_DECODER_NAME,
        failingDecoderProcessCallCount,
        createCodecException(/* errorCode= */ 0, /* actionCode= */ 0));
    addDecoder(OTHER_DECODER_NAME, otherDecoderProcessCallCount);
    mediaCodecVideoRenderer =
        createRendererWithDecoderFallback(FAILING_DECODER_NAME, OTHER_DECODER_NAME);
    enableAndStartRenderer(VIDEO_H264, createKeyFrameSampleStream(VIDEO_H264));

    // Render enough times for the failing decoder to be selected, hit the simulated failure on
    // its second sample, and for the renderer to select and start feeding the other decoder.
    // Reaching end-of-stream is not needed to verify the recovery, so this stops well short of it.
    for (int i = 0; i < 20; i++) {
      renderAndIdle(/* positionUs= */ i * 10_000L);
    }

    // Confirms the failing decoder was actually used and hit the simulated failure, and that the
    // renderer recovered by selecting the other decoder and continuing to feed it, instead of the
    // failure propagating as a fatal ExoPlaybackException (which would have caused this test to
    // fail with an uncaught exception from render()).
    assertThat(failingDecoderProcessCallCount.get()).isAtLeast(2);
    assertThat(otherDecoderProcessCallCount.get()).isAtLeast(1);
  }

  @Test
  public void render_decoderFailsAfterInitializingWithoutOtherDecoder_throwsDecodingFailed()
      throws Exception {
    addDecoderFailingOnSecondBuffer(
        FAILING_DECODER_NAME,
        new AtomicInteger(),
        createCodecException(/* errorCode= */ 0, /* actionCode= */ 0));
    mediaCodecVideoRenderer = createRendererWithDecoderFallback(FAILING_DECODER_NAME);
    enableAndStartRenderer(VIDEO_H264, createKeyFrameSampleStream(VIDEO_H264));

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> {
              for (int i = 0; i < 20; i++) {
                renderAndIdle(/* positionUs= */ i * 10_000L);
              }
            });

    // The decoding failure itself is reported, rather than a failure to find another decoder.
    assertThat(exception.errorCode).isEqualTo(PlaybackException.ERROR_CODE_DECODING_FAILED);
    assertThat(exception).hasCauseThat().isInstanceOf(MediaCodecDecoderException.class);
    MediaCodecDecoderException decoderException =
        (MediaCodecDecoderException) checkNotNull(exception.getCause());
    assertThat(checkNotNull(decoderException.codecInfo).name).isEqualTo(FAILING_DECODER_NAME);
  }

  @Test
  public void render_decoderResourcesReclaimedWithFallbackEnabled_throwsResourcesReclaimed()
      throws Exception {
    AtomicInteger otherDecoderProcessCallCount = new AtomicInteger();
    addDecoderFailingOnSecondBuffer(
        FAILING_DECODER_NAME,
        new AtomicInteger(),
        createCodecException(MediaCodec.CodecException.ERROR_RECLAIMED, /* actionCode= */ 0));
    addDecoder(OTHER_DECODER_NAME, otherDecoderProcessCallCount);
    mediaCodecVideoRenderer =
        createRendererWithDecoderFallback(FAILING_DECODER_NAME, OTHER_DECODER_NAME);
    enableAndStartRenderer(VIDEO_H264, createKeyFrameSampleStream(VIDEO_H264));

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> {
              for (int i = 0; i < 20; i++) {
                renderAndIdle(/* positionUs= */ i * 10_000L);
              }
            });

    // Reclaimed resources say nothing about the decoder, so it must not be replaced.
    assertThat(exception.errorCode)
        .isEqualTo(PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED);
    assertThat(otherDecoderProcessCallCount.get()).isEqualTo(0);
  }

  @Test
  public void render_decoderFailsRecoverablyWithFallbackEnabled_throwsWithoutFallingBack()
      throws Exception {
    AtomicInteger otherDecoderProcessCallCount = new AtomicInteger();
    addDecoderFailingOnSecondBuffer(
        FAILING_DECODER_NAME,
        new AtomicInteger(),
        createCodecException(/* errorCode= */ 0, CODEC_EXCEPTION_ACTION_RECOVERABLE));
    addDecoder(OTHER_DECODER_NAME, otherDecoderProcessCallCount);
    mediaCodecVideoRenderer =
        createRendererWithDecoderFallback(FAILING_DECODER_NAME, OTHER_DECODER_NAME);
    enableAndStartRenderer(VIDEO_H264, createKeyFrameSampleStream(VIDEO_H264));

    ExoPlaybackException exception =
        assertThrows(
            ExoPlaybackException.class,
            () -> {
              for (int i = 0; i < 20; i++) {
                renderAndIdle(/* positionUs= */ i * 10_000L);
              }
            });

    // A recoverable error is reported so that it can be retried with the same decoder.
    assertThat(exception.errorCode).isEqualTo(PlaybackException.ERROR_CODE_DECODING_FAILED);
    assertThat(otherDecoderProcessCallCount.get()).isEqualTo(0);
  }

  @Test
  public void render_decoderFailedInPreviousStreamWithFallbackEnabled_isUsedAgainForNextStream()
      throws Exception {
    AtomicInteger failingDecoderProcessCallCount = new AtomicInteger();
    AtomicInteger otherDecoderProcessCallCount = new AtomicInteger();
    addDecoderFailingOnSecondBuffer(
        FAILING_DECODER_NAME,
        failingDecoderProcessCallCount,
        createCodecException(/* errorCode= */ 0, /* actionCode= */ 0));
    addDecoder(OTHER_DECODER_NAME, otherDecoderProcessCallCount);
    mediaCodecVideoRenderer =
        createRendererWithDecoderFallback(FAILING_DECODER_NAME, OTHER_DECODER_NAME);
    enableAndStartRenderer(VIDEO_H264, createKeyFrameSampleStream(VIDEO_H264));

    // Render until all samples of the first stream are read. The failing decoder fails on its
    // second sample, so the rest of the stream is decoded by the other decoder.
    long positionUs = 0;
    while (!mediaCodecVideoRenderer.hasReadStreamToEnd()) {
      renderAndIdle(positionUs);
      positionUs += 10_000;
    }
    int failingDecoderProcessCallCountInFirstStream = failingDecoderProcessCallCount.get();
    assertThat(otherDecoderProcessCallCount.get()).isAtLeast(1);

    // Replace the stream with one that has a different MIME type, so the codec is reinitialized.
    Format nextStreamFormat =
        VIDEO_H264.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).build();
    mediaCodecVideoRenderer.replaceStream(
        new Format[] {nextStreamFormat},
        createKeyFrameSampleStream(nextStreamFormat),
        /* startPositionUs= */ 400_000,
        /* offsetUs= */ 400_000,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    while (!mediaCodecVideoRenderer.isEnded()) {
      renderAndIdle(positionUs);
      positionUs += 10_000;
    }

    // The failure in the first stream does not exclude the decoder from the next stream.
    assertThat(failingDecoderProcessCallCount.get())
        .isGreaterThan(failingDecoderProcessCallCountInFirstStream);
  }

  // TODO: b/390604981 - Run the test on older SDK levels to ensure it uses a MediaCodec shadow
  // with more than one buffer slot.
  @Config(minSdk = 30)
  @Test
  public void render_afterVeryLateBuffer_doesNotDropInputBuffers() throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(2_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 20_000))); // Very late buffer.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(50_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Ensure existing buffer will be 1 second late and new (not yet read) buffers are available
    // to be skipped and to skip to in the input stream.
    int posUs = 1_020_000;
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 30_000), // Dropped input buffer when skipping to keyframe.
            oneByteSample(/* timeUs= */ 1_020_000, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 1_040_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 1_060_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 2_000_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the new keyframe has been processed and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 1_000;
    }

    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(5);
    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(1);
  }

  @Test
  public void render_afterVeryLateBuffer_countsDroppedInputBuffersCorrectly() throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(3_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 20_000))); // Late buffer.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(
                    new ForwardingSynchronousMediaCodecAdapterWithReordering.Factory())
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(-5_000_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(10_000, SystemClock.elapsedRealtime() * 1000);
    }
    fakeSampleStream.append(
        ImmutableList.of(
            // Dropped input buffer.
            oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 300_000), // Render.
            oneByteSample(/* timeUs= */ 400_000) // Very late buffer.
            ));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Render until the frame at time 300_000 us is displayed.
    int posUs = 300_000;
    while (decoderCounters.renderedOutputBufferCount < 2) {
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(
                /* timeUs= */ 1_000_000), // Dropped input buffer when skipping to keyframe.
            oneByteSample(/* timeUs= */ 2_020_000, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 3_000_000),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    posUs = 2_020_000;
    while (decoderCounters.renderedOutputBufferCount + decoderCounters.skippedOutputBufferCount
        < 3) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 1_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(1);
  }

  @Test
  public void
      render_withLateBufferAndOutOfOrderSamplesWithoutDependencies_dropsInputBuffersAndRendersLast()
          throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(
                    /* timeUs= */ 20_000))); // Late buffer triggers input buffer dropping.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(
                    new ForwardingSynchronousMediaCodecAdapterWithReordering.Factory())
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(30_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    long offsetUs = 1_000_000_000L;
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ offsetUs,
        offsetUs,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(offsetUs, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(offsetUs + 10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Ensure existing buffer will be ~280ms late and new (not yet read) buffers are available
    // to be dropped.
    // The last two processed buffers have (pts, early) = [(0, -10_000), (20_000, -280_000)]
    // VideoFrameReleaseEarlyTimeForecaster will compute the rate of change as
    // SMOOTHING_FACTOR * 0 + (1 - SMOOTHING_FACTOR) * 1 = 0.8
    // VideoFrameReleaseEarlyTimeForecaster assumes realtime processing, so the predicted earlyUs
    // will be on a line passing through (20_000, -280_000) with slope 0.8.
    // That is, earlyUs(X) = -280_000 + (x - 20_000) * 0.8;
    // earlyUs(330_000) = -32_000
    long posUs = offsetUs + 300_000;
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 300_000), // Render.
            oneByteSample(/* timeUs= */ 320_000), // Render.
            // Drop consecutive input buffers that aren't consecutive output buffers.
            oneByteSample(/* timeUs= */ 310_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 330_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            // Last buffer is always rendered.
            oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the first frame is reached and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(3);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  public void render_samplesWithoutDependencies_afterStop_doesNotDropInputBuffers()
      throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(
                    /* timeUs= */ 20_000))); // Late buffer triggers input buffer dropping.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(
                    new ForwardingSynchronousMediaCodecAdapterWithReordering.Factory())
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(30_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    long offsetUs = 1_000_000_000L;
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ offsetUs,
        offsetUs,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(offsetUs, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(offsetUs + 10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Make sure that stopping / starting the renderer resets the forecaster state and doesn't drop
    // future frames. If not reset, forecaster would predict earlyUs(330_000) = -32_000 and input
    // buffers would be dropped.
    mediaCodecVideoRenderer.stop();
    mediaCodecVideoRenderer.start();
    long posUs = offsetUs + 300_000;
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 300_000),
            oneByteSample(/* timeUs= */ 310_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 320_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 330_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the first frame is reached and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  public void render_samplesWithoutDependencies_afterFormatChange_doesNotDropInputBuffers()
      throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(
                    /* timeUs= */ 20_000))); // Late buffer triggers input buffer dropping.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(
                    new ForwardingSynchronousMediaCodecAdapterWithReordering.Factory())
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(30_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    long offsetUs = 1_000_000_000L;
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ offsetUs,
        offsetUs,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(offsetUs, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(offsetUs + 10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Make sure that changing the video format resets the forecaster state and doesn't drop
    // future frames. If not reset, forecaster would predict earlyUs(330_000) = -32_000 and input
    // buffers would be dropped.
    long posUs = offsetUs + 300_000;
    fakeSampleStream.append(
        ImmutableList.of(
            format(VIDEO_H264.buildUpon().setWidth(1280).build()),
            oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 310_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 320_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 330_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the first frame is reached and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  public void render_samplesWithoutDependencies_afterReplaceStream_doesNotDropInputBuffers()
      throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(
                    /* timeUs= */ 20_000))); // Late buffer triggers input buffer dropping.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 310_000, C.BUFFER_FLAG_KEY_FRAME), // Render.
                oneByteSample(/* timeUs= */ 320_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 330_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(
                    new ForwardingSynchronousMediaCodecAdapterWithReordering.Factory())
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(30_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    long offsetUs = 1_000_000_000L;
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ offsetUs,
        offsetUs,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(offsetUs, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(offsetUs + 10_000, SystemClock.elapsedRealtime() * 1000);
    }
    long posUs = offsetUs + 300_000;
    fakeSampleStream.append(
        ImmutableList.of(oneByteSample(/* timeUs= */ 300_000), END_OF_STREAM_ITEM)); // Render.
    while (decoderCounters.droppedBufferCount == 0) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    // Make sure that replacing the stream resets the forecaster state. If not reset, the forecaster
    // would predict earlyUs(330_000) = -32_000 and input buffers would be dropped.
    mediaCodecVideoRenderer.replaceStream(
        new Format[] {VIDEO_H264},
        fakeSampleStream2,
        /* startPositionUs= */ posUs,
        offsetUs,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(/* periodIndex= */ 0)));
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the first frame is reached and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  public void render_afterSeek_samplesWithoutDependencies_doesNotDropFrames() throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 400_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                oneByteSample(/* timeUs= */ 600_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(
                    new ForwardingSynchronousMediaCodecAdapterWithReordering.Factory())
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(30_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    long offsetUs = 1_000_000_000L;
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ offsetUs,
        offsetUs,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    mediaCodecVideoRenderer.start();
    long posUs = offsetUs;
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }
    // Seek to the beginning.
    seekToUs(
        mediaCodecVideoRenderer,
        /* scrubbingModeParameters= */ null,
        fakeSampleStream,
        /* positionUs= */ offsetUs);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    posUs = offsetUs;
    // Output one more frame before starting the renderer.
    while (decoderCounters.renderedOutputBufferCount + decoderCounters.skippedOutputBufferCount
        == 7) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    mediaCodecVideoRenderer.start();
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(0);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  @Config(minSdk = 34)
  public void render_withDisabledMediaCodecBufferDecodeOnlyFlag_rendererSkipsEarlyBuffers()
      throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY);
    MediaCodecVideoRenderer mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEnableDecoderFallback(false)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000L),
                oneByteSample(/* timeUs= */ 80_000L),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 80_000L,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 80_000L,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 80_000L, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().queuedInputBufferCount).isEqualTo(3);
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(2);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  @Config(minSdk = 34)
  public void render_withEnabledSetMediaCodecBufferDecodeOnlyFlag_decoderSkipsEarlyBuffers()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY);
    MediaCodecVideoRenderer mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEnableDecoderFallback(false)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(200_000L)
                .build());
    mediaCodecVideoRenderer.setTimeline(timeline);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000L),
                oneByteSample(/* timeUs= */ 80_000L),
                oneByteSample(/* timeUs= */ 110_000L, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 140_000L),
                oneByteSample(/* timeUs= */ 170_000L),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 80_000L,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 80_000L,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    for (int i = 0; i < 6; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 80_000L, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    // The pts=110_000 buffer is also queued, so it's ready for when the position advances.
    assertThat(argumentDecoderCounters.getValue().queuedInputBufferCount).isEqualTo(4);
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(0);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(1);
  }

  // Testing behavior outlined in b/427470511
  // TODO: b/429350524 - Add a test with out-of-order frames at the end when it's supported by
  //  ShadowMediaCodec.
  @Test
  @Config(minSdk = 34)
  public void render_withEnabledSetMediaCodecBufferDecodeOnlyFlag_flagNotSetOnLastBuffer()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY);
    MediaCodecVideoRenderer mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEnableDecoderFallback(false)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(140_000L)
                .build());
    mediaCodecVideoRenderer.setTimeline(timeline);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000L),
                oneByteSample(/* timeUs= */ 80_000L),
                oneByteSample(/* timeUs= */ 110_000L),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    // Start playback from just after the final frame (common case when seeking to the end of a
    // piece of media).
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 110_001L,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 110_001L,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 110_001L, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().queuedInputBufferCount).isEqualTo(4);
    // TODO: b/428687290 - Remove this comment when DECODE_ONLY buffers are counted in
    //  skippedOutputBufferCount.
    // The 50ms and 80ms buffers are decoded and skipped afterwards because they are within 100ms of
    // of the end of the stream.
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(2);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void
      render_setPlaybackSpeedWithLateBufferAndOutOfOrderSamplesWithoutDependencies_rendersFramesAsExpected()
          throws Exception {
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(
                    /* timeUs= */ 20_000))); // Late buffer triggers input buffer dropping.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(
                    new ForwardingSynchronousMediaCodecAdapterWithReordering.Factory())
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .experimentalSetLateThresholdToDropDecoderInputUs(30_000)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };

    long offsetUs = 1_000_000_000L;
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ offsetUs,
        offsetUs,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(offsetUs, SystemClock.elapsedRealtime() * 1000);
    while (decoderCounters.renderedOutputBufferCount == 0) {
      mediaCodecVideoRenderer.render(offsetUs + 10_000, SystemClock.elapsedRealtime() * 1000);
    }
    // Ensure existing buffer will be ~280ms late and new (not yet read) buffers are available
    // to be dropped.
    // The last two processed buffers have (pts, early) = [(0, -10_000), (20_000, -280_000)]
    // VideoFrameReleaseEarlyTimeForecaster will compute the rate of change as
    // SMOOTHING_FACTOR * 0 + (1 - SMOOTHING_FACTOR) * 1 = 0.8
    // VideoFrameReleaseEarlyTimeForecaster assumes realtime processing, so the predicted earlyUs
    // will be on a line passing through (20_000, -280_000) with slope 0.8.
    // That is, earlyUs(X) = -280_000 + (x - 20_000) * 0.8;
    // earlyUs(330_000) = -32_000
    long posUs = offsetUs + 300_000;
    // Change playback speed to reset the frame early forecaster state.
    mediaCodecVideoRenderer.setPlaybackSpeed(
        /* currentPlaybackSpeed= */ 0.9f, /* targetPlaybackSpeed= */ 0.9f);
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 300_000), // Render.
            oneByteSample(/* timeUs= */ 320_000), // Render.
            oneByteSample(/* timeUs= */ 310_000, C.BUFFER_FLAG_NOT_DEPENDED_ON), // Render.
            oneByteSample(/* timeUs= */ 330_000, C.BUFFER_FLAG_NOT_DEPENDED_ON), // Render.
            // Last buffer is always rendered.
            oneByteSample(/* timeUs= */ 500_000, C.BUFFER_FLAG_NOT_DEPENDED_ON),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Render until the first frame is reached and then increase time to reach the end.
    while (decoderCounters.renderedOutputBufferCount < 2) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      posUs += 2_000;
    }
    shadowOf(testMainLooper).idle();

    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.maxConsecutiveDroppedBufferCount).isEqualTo(1);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  @Test
  public void render_afterSeekWithFlushingEnabledAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
      throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Set scrubbing mode but with flushing enabled.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(false)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 200_000);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(200_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void
      render_afterSeekWithFlushingAndDecodeOnlyFlagDisabledAndNonZeroMaxNumReorderSamples_rendersFramesAsExpected()
          throws Exception {
    Format h264FormatWithNonZeroMaxNumReorderSamples =
        VIDEO_H264.buildUpon().setMaxNumReorderSamples(2).build();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ h264FormatWithNonZeroMaxNumReorderSamples,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {h264FormatWithNonZeroMaxNumReorderSamples},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Set scrubbing mode with flushing disabled.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 200_000);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(200_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void render_afterSeekWithFlushingAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
      throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Disable flushing so that the seek will skip the 50_000 us sample.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 200_000);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(200_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(2);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void
      render_afterSeekBackwardsWithFlushingAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 150_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 150_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Skip first three samples.
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 100_000);

    for (int i = 0; i < 7; i++) {
      mediaCodecVideoRenderer.render(100_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(6);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void
      render_afterSeekBackwardsWithFlushingAndDecodeOnlyFlagDisabledToSamePresentationTimeUs_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 100_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 100_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Skip first three samples.
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 8; i++) {
      mediaCodecVideoRenderer.render(100_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 150_000);

    for (int i = 0; i < 4; i++) {
      mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(3);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void
      render_afterSeekBackwardsWithFlushingAndDecodeOnlyFlagDisabledAndZeroInputBuffersQueued_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM)) {
          @Override
          public int readData(
              FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
            int result = super.readData(formatHolder, buffer, readFlags);
            if (result == C.RESULT_BUFFER_READ && buffer.timeUs >= 200_000) {
              return C.RESULT_NOTHING_READ;
            }
            return result;
          }
        };
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 150_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 150_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Skip first three samples.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 100_000);

    for (int i = 0; i < 7; i++) {
      mediaCodecVideoRenderer.render(100_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(5);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void
      render_afterSeekBackwardsTwiceWithFlushingAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 350_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 200_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 200_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 12; i++) {
      mediaCodecVideoRenderer.render(200_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Disable flushing and seek should be ready to process the 150_000 us sample.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 150_000);
    for (int i = 0; i < 4; i++) {
      mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Seek should skip 200_000 us sample.
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 50_000);
    for (int i = 0; i < 6; i++) {
      mediaCodecVideoRenderer.render(50_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(7);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(3);
  }

  @Test
  public void
      render_afterSeekBackwardsFromLastSampleWithFlushingAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 200_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 200_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(200_000, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(200_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    assertThat(mediaCodecVideoRenderer.hasReadStreamToEnd()).isTrue();
    assertThat(mediaCodecVideoRenderer.isEnded()).isFalse();

    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 100_000);

    for (int i = 0; i < 8; i++) {
      mediaCodecVideoRenderer.render(100_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(5);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void
      render_afterSeekBackwardsFromEoSWithFlushingAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 200_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 200_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 12; i++) {
      mediaCodecVideoRenderer.render(200_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    assertThat(mediaCodecVideoRenderer.hasReadStreamToEnd()).isTrue();
    assertThat(mediaCodecVideoRenderer.isEnded()).isTrue();

    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 100_000);

    for (int i = 0; i < 8; i++) {
      mediaCodecVideoRenderer.render(100_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(5);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void render_afterSeekToEoSWithFlushingAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
      throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Disable flushing so that the seek will skip the 50_000 us sample.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 300_000);

    for (int i = 0; i < 7; i++) {
      mediaCodecVideoRenderer.render(300_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(3);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void
      render_afterSeeksWithFlushingDisabledThenEnabledAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 350_000),
                oneByteSample(/* timeUs= */ 400_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Disable flushing so that the seek will skip the 50_000 us sample.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 200_000);

    // Enable flushing so that new seek will flush the 50_000 us sample.
    scrubbingModeParameters =
        scrubbingModeParameters.buildUpon().setAllowSkippingMediaCodecFlush(false).build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 350_000);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(350_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void
      render_afterSeeksWithFlushingEnabledThenDisabledAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 350_000),
                oneByteSample(/* timeUs= */ 400_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Enable flushing so that new seek will flush the 50_000 us sample.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(false)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 200_000);

    // Disable flushing but there should be zero samples to drop with the seek.
    scrubbingModeParameters =
        scrubbingModeParameters.buildUpon().setAllowSkippingMediaCodecFlush(true).build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 350_000);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(350_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void
      render_afterSeekWithFlushingDisabledAndSkippedFlushOffsetOverflowAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 350_000),
                oneByteSample(/* timeUs= */ 400_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    fakeSampleStream.seekToUs(/* positionUs= */ 150_000, true);
    long duration = (Long.MAX_VALUE - 200_001) / 2 - 123 * C.MICROS_PER_SECOND;
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .build()
                .buildUpon()
                .setDurationUs(duration)
                .build());
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 150_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 150_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Disable flushing and seek to 0.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            // Set decode-only flag to false so that we ensure skip frame due to flush.
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer, scrubbingModeParameters, fakeSampleStream, /* positionUs= */ 0);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    // Seek to 300_000 but because skippedOffset has potential for overflow, the codec will be
    // flushed and the 50_000 us sample will be dropped.
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 300_000);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(300_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(3);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void
      render_afterSeekWithFlushingAndDecodeOnlyFlagDisabledAndLastSampleFlushResetsSkippedFlushOffset_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 350_000),
                oneByteSample(/* timeUs= */ 400_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    fakeSampleStream.seekToUs(/* positionUs= */ 150_000, true);
    long duration = (Long.MAX_VALUE - 250_002) / 2 - 123 * C.MICROS_PER_SECOND;
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .build()
                .buildUpon()
                .setDurationUs(duration)
                .build());
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 150_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 150_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(150_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Disable flushing and seek to 0 thereby incrementing skipFlushOffset to 200_001.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(false)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer, scrubbingModeParameters, fakeSampleStream, /* positionUs= */ 0);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    // Seek to the last sample, 400_000 us, to ensure that subsequent seek will flush and reset
    // the skippedFlushOffset.
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ 400_000);

    for (int i = 0; i < 7; i++) {
      mediaCodecVideoRenderer.render(400_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    // Seek to the same presentation time thrice to increase the skippedFlushOffset by 100_002 us;
    for (int i = 0; i < 3; i++) {
      seekToUs(
          mediaCodecVideoRenderer,
          scrubbingModeParameters,
          fakeSampleStream,
          /* positionUs= */ 300_000);
      for (int j = 0; j < 5; j++) {
        mediaCodecVideoRenderer.render(300_000, SystemClock.elapsedRealtime() * 1000);
        codecAdapterFactory.idleQueueingAndCallbackThreads();
      }
      shadowOf(testMainLooper).idle();
    }

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(6);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(6);
  }

  @Test
  @Config(minSdk = 34)
  public void render_afterSeekWithFlushingDisabled_dropsStalePreSeekFrames() throws Exception {
    AtomicReference<StaleFrameTestingMediaCodecAdapter> adapter = new AtomicReference<>();
    MediaCodecAdapter.Factory customCodecAdapterFactory =
        configuration -> {
          MediaCodecAdapter mediaCodecAdapter = codecAdapterFactory.createAdapter(configuration);
          StaleFrameTestingMediaCodecAdapter staleFrameTestingMediaCodecAdapter =
              new StaleFrameTestingMediaCodecAdapter(mediaCodecAdapter);
          adapter.set(staleFrameTestingMediaCodecAdapter);
          return staleFrameTestingMediaCodecAdapter;
        };
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(customCodecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    FakeSampleStream fakeSampleStream1 =
        createFakeSampleStream(
            VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 10_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 20_000),
                oneByteSample(/* timeUs= */ 30_000), // largestQueued = 30,000
                oneByteSample(/* timeUs= */ 40_000),
                oneByteSample(/* timeUs= */ 50_000)));
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();
    mediaCodecVideoRenderer.start();

    // Render once to populate a few input buffers.
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    // Output the format change, followed by the first frame.
    adapter.get().allowFormatChange = true;
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    adapter.get().allowFirstFrameOutput = true;
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);

    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder().setAllowSkippingMediaCodecFlush(true).build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer, scrubbingModeParameters, fakeSampleStream1, /* positionUs= */ 0);

    FakeSampleStream fakeSampleStream2 =
        createFakeSampleStream(
            VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 12_800, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    mediaCodecVideoRenderer.replaceStream(
        new Format[] {VIDEO_H264},
        fakeSampleStream2,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    adapter.get().availableInputBufferCount = 1;
    // Render to queue the new 12,800 frame and calculate the offset.
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    // Force the adapter to output the STALE frame.
    adapter.get().allowStaleFrameOutput = true;
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);

    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void
      render_withVideoSinkAndTransientInvalidOutputFormat_waitsForValidFormatBeforeHandlingFrame()
          throws Exception {
    AtomicReference<StaleFrameTestingMediaCodecAdapter> adapter = new AtomicReference<>();
    MediaCodecAdapter.Factory customCodecAdapterFactory =
        configuration -> {
          MediaCodecAdapter mediaCodecAdapter = codecAdapterFactory.createAdapter(configuration);
          StaleFrameTestingMediaCodecAdapter customAdapter =
              new StaleFrameTestingMediaCodecAdapter(mediaCodecAdapter);
          customAdapter.mediaFormat.setInteger(MediaFormat.KEY_WIDTH, 0);
          customAdapter.mediaFormat.setInteger(MediaFormat.KEY_HEIGHT, 0);
          adapter.set(customAdapter);
          return customAdapter;
        };
    FakeVideoSink fakeVideoSink = new FakeVideoSink(surface);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(customCodecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setVideoSink(fakeVideoSink)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder().setDurationUs(1_000_000).build());
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 10_000, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();

    mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    adapter.get().allowFormatChange = true;
    adapter.get().allowFirstFrameOutput = true;
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    boolean handledFrameWhileFormatInvalid = !fakeVideoSink.handledFrameTimestampsUs.isEmpty();
    adapter.get().mediaFormat.setInteger(MediaFormat.KEY_WIDTH, 1920);
    adapter.get().mediaFormat.setInteger(MediaFormat.KEY_HEIGHT, 1080);
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(handledFrameWhileFormatInvalid).isFalse();
    assertThat(fakeVideoSink.inputStreamFormats).hasSize(1);
    assertThat(fakeVideoSink.inputStreamFormats.get(0).width).isEqualTo(1920);
    assertThat(fakeVideoSink.inputStreamFormats.get(0).height).isEqualTo(1080);
    assertThat(fakeVideoSink.handledFrameTimestampsUs).containsExactly(10_000L);
  }

  @Test
  public void
      render_afterSeekWithSkipKeyFrameResetAndDecodeOnlyFlagDisabled_rendersFramesAsExpected()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Enable skip key frame reset
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingKeyFrameReset(true)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    long seekPositionUs = 100_000;
    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(seekPositionUs))
        .isTrue();
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream,
        /* positionUs= */ seekPositionUs);

    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(seekPositionUs, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void
      render_withSeekAfterReplaceStreamAndSkipKeyFrameResetAndDecodeOnlyFlagDisabled_doesNotRenderFirstFrameOfNewStream()
          throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    ShadowLooper shadowLooper = shadowOf(testMainLooper);
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 300_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 300_000),
                oneByteSample(/* timeUs= */ 600_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId1 = new MediaSource.MediaPeriodId(new Object());
    MediaSource.MediaPeriodId mediaPeriodId2 = new MediaSource.MediaPeriodId(new Object());
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId1);
    mediaCodecVideoRenderer.start();
    boolean replacedStream = false;
    for (int i = 0; i < 8; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ i * 100_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      if (!replacedStream && mediaCodecVideoRenderer.hasReadStreamToEnd()) {
        mediaCodecVideoRenderer.replaceStream(
            new Format[] {VIDEO_H264},
            fakeSampleStream2,
            /* startPositionUs= */ 2_000_000,
            /* offsetUs= */ 2_000_000,
            mediaPeriodId2);
        replacedStream = true;
      }
    }

    shadowLooper.idle();
    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());

    // Skip keyframe reset to ensure first frames of new stream are decode-only.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(false)
            .setAllowSkippingKeyFrameReset(true)
            .setUseDecodeOnlyFlag(false)
            .build();
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    seekToUs(
        mediaCodecVideoRenderer,
        scrubbingModeParameters,
        fakeSampleStream2,
        /* positionUs= */ 2_600_000);
    for (int i = 0; i < 6; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 2_600_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    shadowLooper.idle();
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(3);
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(2);
    verify(eventListener, times(2))
        .onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Test
  @Config(minSdk = 34)
  public void render_afterSeekWithFlushingDisabledAndDecodeOnlyFlags_playsFrameAsExpected()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY);
    MediaCodecVideoRenderer mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEnableDecoderFallback(false)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(300_000L)
                .build());
    mediaCodecVideoRenderer.setTimeline(timeline);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 60_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 60_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));

    mediaCodecVideoRenderer.start();
    // Execute render() enough times to dequeue & render the pts=100_000 buffer.
    // Empirically, this seems to be at least 2*(The number of frames to process).
    for (int i = 0; i < 6; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 60_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    mediaCodecVideoRenderer.handleMessage(
        Renderer.MSG_SET_SCRUBBING_MODE,
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setUseDecodeOnlyFlag(true)
            .build());

    if (mediaCodecVideoRenderer.getState() == Renderer.STATE_STARTED) {
      mediaCodecVideoRenderer.stop();
    }
    fakeSampleStream.seekToUs(200_000, true);
    mediaCodecVideoRenderer.resetPosition(200_000, /* sampleStreamIsResetToKeyFrame= */ true);

    // Execute render() enough times to dequeue & render the pts=200_000 buffer.
    for (int i = 0; i < 4; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 200_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  @Config(minSdk = 34)
  public void render_afterBackwardsSeekWithFlushingDisabledAndDecodeOnlyFlags_playsFrameAsExpected()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY);
    MediaCodecVideoRenderer mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEnableDecoderFallback(false)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeTimeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setWindowPositionInFirstPeriodUs(0)
                .setDurationUs(300_000L)
                .build());
    mediaCodecVideoRenderer.setTimeline(timeline);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 170_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 170_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));

    mediaCodecVideoRenderer.start();
    // Execute render() enough times to dequeue & render the pts=200_000 buffer.
    // Empirically, this seems to be at least 2*(The number of frames to process).
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 170_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    mediaCodecVideoRenderer.handleMessage(
        Renderer.MSG_SET_SCRUBBING_MODE,
        new ScrubbingModeParameters.Builder()
            .setAllowSkippingMediaCodecFlush(true)
            .setUseDecodeOnlyFlag(true)
            .build());

    if (mediaCodecVideoRenderer.getState() == Renderer.STATE_STARTED) {
      mediaCodecVideoRenderer.stop();
    }
    fakeSampleStream.seekToUs(100_000, true);
    mediaCodecVideoRenderer.resetPosition(100_000, /* sampleStreamIsResetToKeyFrame= */ true);

    // Execute render() enough times to dequeue & render the pts=100_000 buffer.
    for (int i = 0; i < 6; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ 100_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());

    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(0);
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
  }

  @Test
  public void render_withStrictDuration_skipsBuffersAfterDuration() throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(90_000)
                .setWindowPositionInFirstPeriodUs(0)
                .build());
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    fakeSampleStream.setFlags(SampleStream.FLAG_STRICT_DURATION);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    int posUs = 0;
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      posUs += 10_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(2);
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(1);
  }

  @Test
  public void render_withoutStrictDuration_rendersBuffersAfterDuration() throws Exception {
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    FakeTimeline fakeTimeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(90_000)
                .setWindowPositionInFirstPeriodUs(0)
                .build());
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));

    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    int posUs = 0;
    while (!mediaCodecVideoRenderer.isEnded()) {
      mediaCodecVideoRenderer.render(posUs, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      posUs += 10_000;
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    assertThat(argumentDecoderCounters.getValue().renderedOutputBufferCount).isEqualTo(3);
    assertThat(argumentDecoderCounters.getValue().skippedOutputBufferCount).isEqualTo(0);
  }

  @Test
  public void supportsResetPositionWithoutKeyFrameReset_withEarlierPosition_returnsFalse()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(50_000L)).isTrue();
  }

  @Test
  public void supportsResetPositionWithoutKeyFrameReset_withAdvancingPosition_returnsTrue()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(100_000)).isTrue();
  }

  @Test
  public void supportsResetPositionWithoutKeyFrameReset_priorToQueuingAnyFrames_returnsFalse()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();

    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(50_000L))
        .isFalse();
  }

  @Test
  public void
      supportsResetPositionWithoutKeyFrameReset_withPositionPrecedingResetPosition_returnsFalse()
          throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 50_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 50_000,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(50_000, SystemClock.elapsedRealtime() * 1000);

    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(40_000L))
        .isFalse();
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void
      supportsResetPositionWithoutKeyFrameReset_afterDroppingDueToVeryLateBufferWithPrecedingPosition_returnsFalse()
          throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 20_000),
                oneByteSample(/* timeUs= */ 30_000),
                oneByteSample(/* timeUs= */ 1_020_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_200_000),
                END_OF_STREAM_ITEM)); // Very late buffer.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    while (decoderCounters.queuedInputBufferCount < 2) {
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Ensure existing buffer will be really late so that renderer will drop to keyframe.
    while (decoderCounters.queuedInputBufferCount < 3) {
      mediaCodecVideoRenderer.render(1_020_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    shadowOf(testMainLooper).idle();

    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(1);
    assertThat(decoderCounters.queuedInputBufferCount).isEqualTo(3);
    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(50_000L))
        .isFalse();
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void
      supportsResetPositionWithoutKeyFrameReset_afterDroppingDueToVeryLateBufferWithLaterPosition_returnsTrue()
          throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 20_000),
                oneByteSample(/* timeUs= */ 30_000),
                oneByteSample(/* timeUs= */ 1_020_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_200_000),
                END_OF_STREAM_ITEM)); // Very late buffer.
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    mediaCodecVideoRenderer.start();
    while (decoderCounters.queuedInputBufferCount < 2) {
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    // Ensure existing buffer will be really late so that renderer will drop to keyframe.
    while (decoderCounters.queuedInputBufferCount < 3) {
      mediaCodecVideoRenderer.render(1_020_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    shadowOf(testMainLooper).idle();

    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(1);
    assertThat(decoderCounters.queuedInputBufferCount).isEqualTo(3);
    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(1_200_000))
        .isTrue();
  }

  @Test
  public void supportsResetPositionWithoutKeyFrameReset_postFlush_returnsFalse() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 250_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    FakeTimeline fakeTimeline = new FakeTimeline();
    mediaCodecVideoRenderer.setTimeline(fakeTimeline);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    // Render first sample and decode the second.
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
    for (int i = 0; i < 5; i++) {
      mediaCodecVideoRenderer.render(40_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    mediaCodecVideoRenderer.stop();
    mediaCodecVideoRenderer.disable();
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 40_000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    mediaCodecVideoRenderer.start();

    assertThat(mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(50_000L))
        .isFalse();
  }

  @Test
  public void enable_withMayRenderStartOfStream_rendersFirstFrameBeforeStart() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Config(minSdk = 30)
  @Test
  public void enable_withoutMayRenderStartOfStream_doesNotRenderFirstFrameBeforeStart()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener, never()).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Test
  public void enable_withoutMayRenderStartOfStream_rendersFirstFrameAfterStart() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Test
  public void enable_withPrerollSamplesLessThanStartPosition_rendersFirstFrame() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ -500, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 500),
                oneByteSample(/* timeUs= */ 1500)));
    fakeSampleStream.writeData(/* startPositionUs= */ -500);

    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 2000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 2000,
        /* offsetUs= */ 1000,
        new MediaSource.MediaPeriodId(new Object()));
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    shadowOf(testMainLooper).idle();

    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Test
  public void replaceStream_rendersFirstFrameOnlyAfterStartPosition() throws Exception {
    ShadowLooper shadowLooper = shadowOf(testMainLooper);
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 1_000_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId1 = new MediaSource.MediaPeriodId(new Object());
    MediaSource.MediaPeriodId mediaPeriodId2 = new MediaSource.MediaPeriodId(new Object());
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId1);
    mediaCodecVideoRenderer.start();

    boolean replacedStream = false;
    // Render to just before the specified start position.
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ i * 10, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      if (!replacedStream && mediaCodecVideoRenderer.hasReadStreamToEnd()) {
        mediaCodecVideoRenderer.replaceStream(
            new Format[] {VIDEO_H264},
            fakeSampleStream2,
            /* startPositionUs= */ 100,
            /* offsetUs= */ 50,
            mediaPeriodId2);
        replacedStream = true;
      }
    }

    // Assert that only one first frame was rendered so far.
    shadowLooper.idle();
    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());

    // Render at start position.
    mediaCodecVideoRenderer.render(/* positionUs= */ 100, SystemClock.elapsedRealtime() * 1000);

    // Assert the new first frame was rendered.
    shadowLooper.idle();
    verify(eventListener, times(2))
        .onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Test
  public void replaceStream_whenNotStarted_doesNotRenderFirstFrameOfNewStream() throws Exception {
    ShadowLooper shadowLooper = shadowOf(testMainLooper);
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream1.writeData(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId1 = new MediaSource.MediaPeriodId(new Object());
    MediaSource.MediaPeriodId mediaPeriodId2 = new MediaSource.MediaPeriodId(new Object());
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId1);

    boolean replacedStream = false;
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(
          /* positionUs= */ i * 10, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      if (!replacedStream && mediaCodecVideoRenderer.hasReadStreamToEnd()) {
        mediaCodecVideoRenderer.replaceStream(
            new Format[] {VIDEO_H264},
            fakeSampleStream2,
            /* startPositionUs= */ 100,
            /* offsetUs= */ 100,
            mediaPeriodId2);
        replacedStream = true;
      }
    }

    shadowLooper.idle();
    verify(eventListener).onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());

    // Render to streamOffsetUs and verify the new first frame gets rendered.
    mediaCodecVideoRenderer.render(/* positionUs= */ 100, SystemClock.elapsedRealtime() * 1000);

    shadowLooper.idle();
    verify(eventListener, times(2))
        .onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Test
  public void resetPosition_toBeforeOriginalStartPosition_rendersFirstFrame() throws Exception {
    ShadowLooper shadowLooper = shadowOf(testMainLooper);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(oneByteSample(/* timeUs= */ 1000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 1000,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 1000,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    // Render at the original start position.
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 1000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Reset the position to before the original start position and render at this position.
    mediaCodecVideoRenderer.resetPosition(500, /* sampleStreamIsResetToKeyFrame= */ true);
    fakeSampleStream.append(
        ImmutableList.of(oneByteSample(/* timeUs= */ 500, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 500);
    for (int i = 0; i < 10; i++) {
      mediaCodecVideoRenderer.render(/* positionUs= */ 500, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Assert that we rendered the first frame after the reset.
    shadowLooper.idle();
    verify(eventListener, times(2))
        .onRenderedFirstFrame(eq(surface), /* renderTimeMs= */ anyLong());
  }

  @Test
  public void resetPosition_beforeCodecReceivedInputBuffers_doesNotFlushCodec() throws Exception {
    MediaCodecAdapter mockCodecAdapter = mock(MediaCodecAdapter.class);
    when(mockCodecAdapter.dequeueInputBufferIndex()).thenReturn(INFO_TRY_AGAIN_LATER);
    when(mockCodecAdapter.dequeueOutputBufferIndex(any())).thenReturn(INFO_TRY_AGAIN_LATER);
    MediaCodecAdapter.Factory mockCodecAdapterFactory = mock(MediaCodecAdapter.Factory.class);
    when(mockCodecAdapterFactory.createAdapter(any())).thenReturn(mockCodecAdapter);
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(mockCodecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector));
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeTimeline fakeTimeline = new FakeTimeline();
    renderer.setTimeline(fakeTimeline);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(fakeTimeline.getUidOfPeriod(0)));
    renderer.start();
    // Render once to initialize the codec.
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    verify(mockCodecAdapterFactory).createAdapter(any());

    // Reset position with no input buffer queued.
    renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
    shadowOf(testMainLooper).idle();

    // Verify flush was not called during position reset (because we had no buffers).
    verify(mockCodecAdapter, never()).flush();
    clearInvocations(mockCodecAdapter);

    // Configure scrubbing mode and reset position.
    ScrubbingModeParameters scrubbingModeParameters =
        new ScrubbingModeParameters.Builder().setAllowSkippingMediaCodecFlush(false).build();
    renderer.handleMessage(Renderer.MSG_SET_SCRUBBING_MODE, scrubbingModeParameters);
    renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
    shadowOf(testMainLooper).idle();

    // Verify flush was not called.
    verify(mockCodecAdapter, never()).flush();
  }

  @Test
  public void getMediaFormat_dolbyVisionBaseLayerDecoder_omitsProfile(
      @TestParameter({"dvhe.04.06", "dvhe.07.06", "dvhe.08.06", "dvav.09.06", "dav1.10.06"})
          String codecs) {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs(codecs)
            .build();
    String baseLayerMimeType = checkNotNull(MediaCodecUtil.getAlternativeCodecMimeType(format));

    MediaFormat mediaFormat = getVideoMediaFormat(format, baseLayerMimeType);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
  }

  @Test
  public void getMediaFormat_dolbyVisionBaseLayerMixedCaseMimeType_omitsProfile() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.06")
            .build();

    MediaFormat mediaFormat = getVideoMediaFormat(format, "video/HEVC");

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
  }

  @Test
  public void getMediaFormat_dolbyVisionDecoder_setsProfile(
      @TestParameter({MimeTypes.VIDEO_DOLBY_VISION, "video/hevcdv", "video/dv_hevc"})
          String codecMimeType) {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.06")
            .build();

    MediaFormat mediaFormat = getVideoMediaFormat(format, codecMimeType);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(CodecProfileLevel.DolbyVisionProfileDvheDtb);
  }

  private MediaFormat getVideoMediaFormat(Format format, String codecMimeType) {
    return mediaCodecVideoRenderer.getMediaFormat(
        format,
        codecMimeType,
        new MediaCodecVideoRenderer.CodecMaxValues(3840, 2160, Format.NO_VALUE),
        /* codecOperatingRate= */ -1,
        /* deviceNeedsNoPostProcessWorkaround= */ false,
        C.AUDIO_SESSION_ID_UNSET);
  }

  @Test
  public void supportsFormat_withDolbyVisionMedia_returnsTrueWhenFallbackToAv1H265orH264Allowed()
      throws Exception {
    // Create Dolby media formats that could fall back to H265 or H264.
    Format formatDvheDtrFallbackToH265 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.04.01")
            .build();
    // Profile 7.6 (Limited Range PQ) which allows fallback to H265.
    Format formatDvheDtbFallbackToH265 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.01")
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .build())
            .build();
    // Profile 7.0 (Full Range PQ) which does NOT allow fallback.
    Format formatDvheDtbNoFallbackPossible =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.01")
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_FULL)
                    .build())
            .build();
    Format formatDvheStFallbackToH265 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.08.01")
            .build();
    Format formatDvavSeFallbackToH264 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvav.09.01")
            .build();
    // Profile 10.1 (Limited Range PQ) which allows fallback to AV1.
    Format formatDav1FallbackToAv1 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dav1.10.01")
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .build())
            .build();
    // Profile 10.0 (Full Range PQ) which does NOT allow fallback.
    Format formatDav1NoFallbackPossible =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dav1.10.01")
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_FULL)
                    .build())
            .build();
    Format formatNoFallbackPossible =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvav.01.01")
            .build();
    // Only provide H264 and H265 decoders with codec profiles needed for fallback.
    MediaCodecSelector mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          switch (mimeType) {
            case MimeTypes.VIDEO_H264:
              CodecCapabilities capabilitiesH264 = new CodecCapabilities();
              capabilitiesH264.profileLevels =
                  new CodecProfileLevel[] {
                    createCodecProfileLevel(AVCProfileBaseline, AVCLevel42),
                    createCodecProfileLevel(AVCProfileHigh, AVCLevel42)
                  };
              return ImmutableList.of(
                  MediaCodecInfo.newInstance(
                      /* name= */ "h264-codec",
                      /* mimeType= */ mimeType,
                      /* codecMimeType= */ mimeType,
                      /* capabilities= */ capabilitiesH264,
                      /* hardwareAccelerated= */ false,
                      /* softwareOnly= */ true,
                      /* vendor= */ false));
            case MimeTypes.VIDEO_H265:
              CodecCapabilities capabilitiesH265 = new CodecCapabilities();
              capabilitiesH265.profileLevels =
                  new CodecProfileLevel[] {
                    createCodecProfileLevel(HEVCProfileMain, HEVCMainTierLevel41),
                    createCodecProfileLevel(HEVCProfileMain10, HEVCHighTierLevel51)
                  };
              return ImmutableList.of(
                  MediaCodecInfo.newInstance(
                      /* name= */ "h265-codec",
                      /* mimeType= */ mimeType,
                      /* codecMimeType= */ mimeType,
                      /* capabilities= */ capabilitiesH265,
                      /* hardwareAccelerated= */ false,
                      /* softwareOnly= */ true,
                      /* vendor= */ false));
            case MimeTypes.VIDEO_AV1:
              CodecCapabilities capabilitiesAv1 = new CodecCapabilities();
              capabilitiesAv1.profileLevels =
                  new CodecProfileLevel[] {createCodecProfileLevel(AV1ProfileMain10, AV1Level2)};
              return ImmutableList.of(
                  MediaCodecInfo.newInstance(
                      /* name= */ "av1-codec",
                      /* mimeType= */ mimeType,
                      /* codecMimeType= */ mimeType,
                      /* capabilities= */ capabilitiesAv1,
                      /* hardwareAccelerated= */ false,
                      /* softwareOnly= */ true,
                      /* vendor= */ false));
            default:
              return ImmutableList.of();
          }
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    @Capabilities
    int capabilitiesDvheDtrFallbackToH265 = renderer.supportsFormat(formatDvheDtrFallbackToH265);
    @Capabilities
    int capabilitiesDvheDtbFallbackToH265 = renderer.supportsFormat(formatDvheDtbFallbackToH265);
    @Capabilities
    int capabilitiesDvheDtbNoFallbackToH265 =
        renderer.supportsFormat(formatDvheDtbNoFallbackPossible);
    @Capabilities
    int capabilitiesDvheStFallbackToH265 = renderer.supportsFormat(formatDvheStFallbackToH265);
    @Capabilities
    int capabilitiesDvavSeFallbackToH264 = renderer.supportsFormat(formatDvavSeFallbackToH264);
    @Capabilities
    int capabilitiesDav1FallbackToAv1 = renderer.supportsFormat(formatDav1FallbackToAv1);
    @Capabilities
    int capabilitiesDav1NoFallbackToAv1 = renderer.supportsFormat(formatDav1NoFallbackPossible);
    @Capabilities
    int capabilitiesNoFallbackPossible = renderer.supportsFormat(formatNoFallbackPossible);

    assertThat(RendererCapabilities.getFormatSupport(capabilitiesDvheDtrFallbackToH265))
        .isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getFormatSupport(capabilitiesDvheDtbFallbackToH265))
        .isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getFormatSupport(capabilitiesDvheDtbNoFallbackToH265))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
    assertThat(RendererCapabilities.getFormatSupport(capabilitiesDvheStFallbackToH265))
        .isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getFormatSupport(capabilitiesDvavSeFallbackToH264))
        .isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getFormatSupport(capabilitiesDav1FallbackToAv1))
        .isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getFormatSupport(capabilitiesDav1NoFallbackToAv1))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
    assertThat(RendererCapabilities.getFormatSupport(capabilitiesNoFallbackPossible))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  @Config(minSdk = 26) // TODO: b/511183087 - Enable this on API < 26 or remove this TODO.
  public void supportsFormat_withDolbyVision_setsDecoderSupportFlagsByDisplayDolbyVisionSupport()
      throws Exception {
    Format formatDvheDtr =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.04.01")
            .build();
    // Provide supporting Dolby Vision and fallback HEVC decoders
    MediaCodecSelector mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          switch (mimeType) {
            case MimeTypes.VIDEO_DOLBY_VISION:
              {
                CodecCapabilities capabilitiesDolby =
                    createCodecCapabilities(DolbyVisionProfileDvheDtr, DolbyVisionLevelFhd30);
                return ImmutableList.of(
                    MediaCodecInfo.newInstance(
                        /* name= */ "dvhe-codec",
                        /* mimeType= */ mimeType,
                        /* codecMimeType= */ mimeType,
                        /* capabilities= */ capabilitiesDolby,
                        /* hardwareAccelerated= */ true,
                        /* softwareOnly= */ false,
                        /* vendor= */ false));
              }
            case MimeTypes.VIDEO_H265:
              {
                CodecCapabilities capabilitiesH265 = new CodecCapabilities();
                capabilitiesH265.profileLevels =
                    new CodecProfileLevel[] {
                      createCodecProfileLevel(HEVCProfileMain, HEVCMainTierLevel41),
                      createCodecProfileLevel(HEVCProfileMain10, HEVCHighTierLevel51)
                    };
                return ImmutableList.of(
                    MediaCodecInfo.newInstance(
                        /* name= */ "h265-codec",
                        /* mimeType= */ mimeType,
                        /* codecMimeType= */ mimeType,
                        /* capabilities= */ capabilitiesH265,
                        /* hardwareAccelerated= */ true,
                        /* softwareOnly= */ false,
                        /* vendor= */ false));
              }
            default:
              return ImmutableList.of();
          }
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    @Capabilities int capabilitiesDvheDtr = renderer.supportsFormat(formatDvheDtr);

    assertThat(RendererCapabilities.getDecoderSupport(capabilitiesDvheDtr))
        .isEqualTo(RendererCapabilities.DECODER_SUPPORT_FALLBACK_MIMETYPE);

    // Set Display to have Dolby Vision support
    Context context = ApplicationProvider.getApplicationContext();
    DisplayManager displayManager =
        (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
    Display display = (displayManager != null) ? displayManager.getDisplay(DEFAULT_DISPLAY) : null;
    ShadowDisplay shadowDisplay = Shadows.shadowOf(display);
    int[] hdrCapabilities =
        new int[] {
          Display.HdrCapabilities.HDR_TYPE_HDR10, Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION
        };
    shadowDisplay.setDisplayHdrCapabilities(
        display.getDisplayId(),
        /* maxLuminance= */ 100f,
        /* maxAverageLuminance= */ 100f,
        /* minLuminance= */ 100f,
        hdrCapabilities);

    capabilitiesDvheDtr = renderer.supportsFormat(formatDvheDtr);

    assertThat(RendererCapabilities.getDecoderSupport(capabilitiesDvheDtr))
        .isEqualTo(RendererCapabilities.DECODER_SUPPORT_PRIMARY);
  }

  @Test
  @Config(minSdk = 26)
  public void
      supportsFormat_withMultipleDolbyVisionDecoders_returnsPrimaryDecoderForMatchingProfile()
          throws Exception {
    Format formatDvProfile8 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.08.01")
            .build();
    // Provide two Dolby Vision decoders: the first supports only Profile 4 (DvheDtr),
    // the second supports Profile 8 (DvheSt).
    MediaCodecSelector mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          if (mimeType.equals(MimeTypes.VIDEO_DOLBY_VISION)) {
            CodecCapabilities capabilitiesDolbyProfile4 =
                createCodecCapabilities(DolbyVisionProfileDvheDtr, DolbyVisionLevelFhd30);
            CodecCapabilities capabilitiesDolbyProfile8 =
                createCodecCapabilities(DolbyVisionProfileDvheSt, DolbyVisionLevelFhd30);
            return ImmutableList.of(
                MediaCodecInfo.newInstance(
                    /* name= */ "dv-p4-codec",
                    /* mimeType= */ mimeType,
                    /* codecMimeType= */ mimeType,
                    /* capabilities= */ capabilitiesDolbyProfile4,
                    /* hardwareAccelerated= */ true,
                    /* softwareOnly= */ false,
                    /* vendor= */ false),
                MediaCodecInfo.newInstance(
                    /* name= */ "dv-p8-codec",
                    /* mimeType= */ mimeType,
                    /* codecMimeType= */ mimeType,
                    /* capabilities= */ capabilitiesDolbyProfile8,
                    /* hardwareAccelerated= */ true,
                    /* softwareOnly= */ false,
                    /* vendor= */ false));
          }
          return ImmutableList.of();
        };
    // Set Display to have Dolby Vision support.
    Context context = ApplicationProvider.getApplicationContext();
    DisplayManager displayManager =
        (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
    Display display = (displayManager != null) ? displayManager.getDisplay(DEFAULT_DISPLAY) : null;
    ShadowDisplay shadowDisplay = Shadows.shadowOf(display);
    int[] hdrCapabilities =
        new int[] {
          Display.HdrCapabilities.HDR_TYPE_HDR10, Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION
        };
    shadowDisplay.setDisplayHdrCapabilities(
        display.getDisplayId(),
        /* maxLuminance= */ 100f,
        /* maxAverageLuminance= */ 100f,
        /* minLuminance= */ 100f,
        hdrCapabilities);
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(context)
            .setMediaCodecSelector(mediaCodecSelector)
            .build();
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    @Capabilities int capabilities = renderer.supportsFormat(formatDvProfile8);

    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getDecoderSupport(capabilities))
        .isEqualTo(RendererCapabilities.DECODER_SUPPORT_PRIMARY);
  }

  @Test
  public void
      supportsFormat_withIncompatibleDolbyVisionDecoderAndNoFallback_returnsUnsupportedSubtype()
          throws Exception {
    Format formatDvProfile5 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.05.01")
            .build();
    MediaCodecSelector mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          if (mimeType.equals(MimeTypes.VIDEO_DOLBY_VISION)) {
            CodecCapabilities capabilitiesDolbyProfile4 =
                createCodecCapabilities(DolbyVisionProfileDvheDtr, DolbyVisionLevelFhd30);
            return ImmutableList.of(
                MediaCodecInfo.newInstance(
                    /* name= */ "dv-p4-codec",
                    /* mimeType= */ mimeType,
                    /* codecMimeType= */ mimeType,
                    /* capabilities= */ capabilitiesDolbyProfile4,
                    /* hardwareAccelerated= */ true,
                    /* softwareOnly= */ false,
                    /* vendor= */ false));
          }
          return ImmutableList.of();
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaCodecSelector(mediaCodecSelector)
            .build();
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    @Capabilities int capabilities = renderer.supportsFormat(formatDvProfile5);

    assertThat(RendererCapabilities.getFormatSupport(capabilities))
        .isEqualTo(C.FORMAT_UNSUPPORTED_SUBTYPE);
  }

  @Test
  public void getDecoderInfo_withNonPerformantHardwareDecoder_returnsHardwareDecoderFirst()
      throws Exception {
    // AVC Format, Profile: 8, Level: 8192
    Format avcFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setCodecs("avc1.64002a")
            .build();
    // Provide hardware and software AVC decoders
    MediaCodecSelector mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          if (!mimeType.equals(MimeTypes.VIDEO_H264)) {
            return ImmutableList.of();
          }
          // Hardware decoder supports above format functionally but not performantly as
          // it supports MIME type & Profile but not Level
          // Software decoder supports format functionally and peformantly as it supports
          // MIME type, Profile, and Level(assuming resolution/frame rate support too)
          return ImmutableList.of(
              H264_PROFILE8_LEVEL4_HW_MEDIA_CODEC_INFO, H264_PROFILE8_LEVEL5_SW_MEDIA_CODEC_INFO);
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    List<MediaCodecInfo> mediaCodecInfoList =
        renderer.getDecoderInfos(mediaCodecSelector, avcFormat, false);
    @Capabilities int capabilities = renderer.supportsFormat(avcFormat);

    assertThat(mediaCodecInfoList).hasSize(2);
    assertThat(mediaCodecInfoList.get(0).hardwareAccelerated).isTrue();
    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getDecoderSupport(capabilities))
        .isEqualTo(RendererCapabilities.DECODER_SUPPORT_FALLBACK);
  }

  @Test
  public void getDecoderInfo_softwareDecoderPreferred_returnsSoftwareDecoderFirst()
      throws Exception {
    // AVC Format, Profile: 8, Level: 8192
    Format avcFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setCodecs("avc1.64002a")
            .build();
    // Provide software and hardware AVC decoders
    MediaCodecSelector mediaCodecSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          if (!mimeType.equals(MimeTypes.VIDEO_H264)) {
            return ImmutableList.of();
          }
          // Hardware decoder supports above format functionally but not performantly as
          // it supports MIME type & Profile but not Level
          // Software decoder supports format functionally and peformantly as it supports
          // MIME type, Profile, and Level(assuming resolution/frame rate support too)
          return ImmutableList.of(
              H264_PROFILE8_LEVEL5_SW_MEDIA_CODEC_INFO, H264_PROFILE8_LEVEL4_HW_MEDIA_CODEC_INFO);
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)
            .build();
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    List<MediaCodecInfo> mediaCodecInfoList =
        renderer.getDecoderInfos(mediaCodecSelector, avcFormat, false);
    @Capabilities int capabilities = renderer.supportsFormat(avcFormat);

    assertThat(mediaCodecInfoList).hasSize(2);
    assertThat(mediaCodecInfoList.get(0).hardwareAccelerated).isFalse();
    assertThat(RendererCapabilities.getFormatSupport(capabilities)).isEqualTo(C.FORMAT_HANDLED);
    assertThat(RendererCapabilities.getDecoderSupport(capabilities))
        .isEqualTo(RendererCapabilities.DECODER_SUPPORT_PRIMARY);
  }

  @Test
  public void setVideoOutput_withNoEffects_updatesSurfaceOnMediaCodec()
      throws ExoPlaybackException {
    ArrayList<Surface> surfacesSet = new ArrayList<>();
    MediaCodecAdapter.Factory codecAdapterFactory =
        configuration ->
            new ForwardingMediaCodecAdapter(
                new SynchronousMediaCodecAdapter.Factory().createAdapter(configuration)) {
              @Override
              public void setOutputSurface(Surface surface) {
                super.setOutputSurface(surface);
                surfacesSet.add(surface);
              }
            };
    MediaCodecVideoRenderer mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .setAssumedMinimumCodecOperatingRate(30)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            /* fakeSampleStreamItems= */ ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 50_000), // Late buffer.
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    Surface newSurface = new Surface(new SurfaceTexture(/* texName= */ 0));
    try {
      mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, newSurface);

      assertThat(surfacesSet).containsExactly(newSurface);
    } finally {
      newSurface.release();
    }
  }

  @Test
  public void build_calledTwice_throwsIllegalStateException() throws Exception {
    MediaCodecVideoRenderer.Builder mediaCodecVideoRendererBuilder =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext());
    mediaCodecVideoRendererBuilder.build();

    assertThrows(IllegalStateException.class, mediaCodecVideoRendererBuilder::build);
  }

  private void seekToUs(
      MediaCodecVideoRenderer mediaCodecVideoRenderer,
      @Nullable ScrubbingModeParameters scrubbingModeParameters,
      FakeSampleStream fakeSampleStream,
      long positionUs)
      throws ExoPlaybackException {
    if (mediaCodecVideoRenderer.getState() == STATE_STARTED) {
      mediaCodecVideoRenderer.stop();
    }
    boolean sampleStreamIsResetToKeyFrame = true;
    if (scrubbingModeParameters != null
        && scrubbingModeParameters.allowSkippingKeyFrameReset
        && mediaCodecVideoRenderer.supportsResetPositionWithoutKeyFrameReset(positionUs)) {
      sampleStreamIsResetToKeyFrame = false;
    } else {
      fakeSampleStream.seekToUs(positionUs, true);
    }
    mediaCodecVideoRenderer.resetPosition(positionUs, sampleStreamIsResetToKeyFrame);
  }

  private static CodecCapabilities createCodecCapabilities(int profile, int level) {
    CodecCapabilities capabilities = new CodecCapabilities();
    capabilities.profileLevels = new CodecProfileLevel[] {createCodecProfileLevel(profile, level)};
    return capabilities;
  }

  @Test
  public void getCodecMaxInputSize_videoH263() {
    MediaCodecInfo codecInfo = createMediaCodecInfo(MimeTypes.VIDEO_H263);

    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_H263, /* width= */ 640, /* height= */ 480)))
        .isEqualTo(230400);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_H263, /* width= */ 1280, /* height= */ 720)))
        .isEqualTo(691200);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_H263, 1920, 1080)))
        .isEqualTo(1555200);
  }

  @Test
  public void getCodecMaxInputSize_videoH264() {
    MediaCodecInfo codecInfo = createMediaCodecInfo(MimeTypes.VIDEO_H264);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_H264, /* width= */ 640, /* height= */ 480)))
        .isEqualTo(230400);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_H264, /* width= */ 1280, /* height= */ 720)))
        .isEqualTo(691200);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_H264, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(1566720);
  }

  @Test
  public void getCodecMaxInputSize_videoHevc() {
    MediaCodecInfo codecInfo = createMediaCodecInfo(MimeTypes.VIDEO_H265);

    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_H265, /* width= */ 640, /* height= */ 480)))
        .isEqualTo(2097152);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_H265, /* width= */ 1280, /* height= */ 720)))
        .isEqualTo(2097152);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_H265, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(2097152);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_H265, /* width= */ 3840, /* height= */ 2160)))
        .isEqualTo(6220800);
  }

  @Test
  public void getCodecMaxInputSize_videoMp4v() {
    MediaCodecInfo codecInfo = createMediaCodecInfo(MimeTypes.VIDEO_MP4V);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_MP4V, /* width= */ 640, /* height= */ 480)))
        .isEqualTo(230400);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_MP4V, /* width= */ 1280, /* height= */ 720)))
        .isEqualTo(691200);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_MP4V, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(1555200);
  }

  @Test
  public void getCodecMaxInputSize_videoAv1() {
    MediaCodecInfo codecInfo = createMediaCodecInfo(MimeTypes.VIDEO_AV1);

    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_MP4V, /* width= */ 640, /* height= */ 480)))
        .isEqualTo(230400);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_MP4V, /* width= */ 1280, /* height= */ 720)))
        .isEqualTo(691200);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_MP4V, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(1555200);
  }

  @Test
  public void getCodecMaxInputSize_videoVp8() {
    MediaCodecInfo vp8CodecInfo = createMediaCodecInfo(MimeTypes.VIDEO_VP8);

    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                vp8CodecInfo,
                createFormat(MimeTypes.VIDEO_VP8, /* width= */ 640, /* height= */ 480)))
        .isEqualTo(230400);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                vp8CodecInfo,
                createFormat(MimeTypes.VIDEO_VP8, /* width= */ 1280, /* height= */ 720)))
        .isEqualTo(691200);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                vp8CodecInfo,
                createFormat(MimeTypes.VIDEO_VP8, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(1555200);
  }

  @Test
  public void getCodecMaxInputSize_dolbyVision_fallBack() {
    MediaCodecInfo dvCodecInfo = createMediaCodecInfo(MimeTypes.VIDEO_DOLBY_VISION);
    int h264MaxSampleSize =
        MediaCodecVideoRenderer.getCodecMaxInputSize(
            createMediaCodecInfo(MimeTypes.VIDEO_H264),
            createFormat(MimeTypes.VIDEO_H264, /* width= */ 1920, /* height= */ 1080));
    int hevcMaxSampleSize =
        MediaCodecVideoRenderer.getCodecMaxInputSize(
            createMediaCodecInfo(MimeTypes.VIDEO_H265),
            createFormat(MimeTypes.VIDEO_H265, /* width= */ 1920, /* height= */ 1080));

    // DV format without codec string fallbacks to HEVC.
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
    // DV profiles "00", "01" and "09" fallback to H264.
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.00.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(h264MaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.01.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(h264MaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.09.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(h264MaxSampleSize);
    // DV profiles "02", "03", "04", "05", "06, "07" and "08" fallback to HEVC.
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.02.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.03.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.04.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.05.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.06.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.07.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                dvCodecInfo,
                new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                    .setCodecs("dvhe.08.01")
                    .setWidth(1920)
                    .setHeight(1080)
                    .build()))
        .isEqualTo(hevcMaxSampleSize);
  }

  @Test
  public void getCodecMaxInputSize_videoVp9() {
    MediaCodecInfo codecInfo = createMediaCodecInfo(MimeTypes.VIDEO_VP9);

    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_VP9, /* width= */ 640, /* height= */ 480)))
        .isEqualTo(115200);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo, createFormat(MimeTypes.VIDEO_VP9, /* width= */ 1280, /* height= */ 720)))
        .isEqualTo(345600);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                codecInfo,
                createFormat(MimeTypes.VIDEO_VP9, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(777600);
  }

  @Test
  public void getCodecMaxInputSize_withUnsupportedFormat_returnsNoValue() {
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_MP43),
                createFormat(MimeTypes.VIDEO_MP43, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_MP42),
                createFormat(MimeTypes.VIDEO_MP42, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_MJPEG),
                createFormat(MimeTypes.VIDEO_MJPEG, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_AVI),
                createFormat(MimeTypes.VIDEO_AVI, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_OGG),
                createFormat(MimeTypes.VIDEO_OGG, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_FLV),
                createFormat(MimeTypes.VIDEO_FLV, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_VC1),
                createFormat(MimeTypes.VIDEO_VC1, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_MPEG2),
                createFormat(MimeTypes.VIDEO_MPEG2, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_PS),
                createFormat(MimeTypes.VIDEO_PS, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_MPEG),
                createFormat(MimeTypes.VIDEO_MPEG, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_MP2T),
                createFormat(MimeTypes.VIDEO_MP2T, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_WEBM),
                createFormat(MimeTypes.VIDEO_WEBM, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
    assertThat(
            MediaCodecVideoRenderer.getCodecMaxInputSize(
                createMediaCodecInfo(MimeTypes.VIDEO_DIVX),
                createFormat(MimeTypes.VIDEO_DIVX, /* width= */ 1920, /* height= */ 1080)))
        .isEqualTo(Format.NO_VALUE);
  }

  @Test
  @Config(minSdk = 29)
  public void
      getCodecMaxValues_streamFormatWithIncompleteMatchingHdrColorInfo_includesStreamFormatMaxDimensions() {
    MediaFormat adaptiveFormat =
        MediaFormat.createVideoFormat(MimeTypes.VIDEO_H265, /* width= */ 3840, /* height= */ 2160);
    adaptiveFormat.setFeatureEnabled(CodecCapabilities.FEATURE_AdaptivePlayback, true);
    CodecCapabilities capabilities =
        MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(adaptiveFormat)
            .setColorFormats(new int[0])
            .setProfileLevels(new CodecProfileLevel[0])
            .build();
    MediaCodecInfo adaptiveCodecInfo =
        MediaCodecInfo.newInstance(
            /* name= */ MimeTypes.VIDEO_H265,
            /* mimeType= */ MimeTypes.VIDEO_H265,
            /* codecMimeType= */ MimeTypes.VIDEO_H265,
            capabilities,
            /* hardwareAccelerated= */ true,
            /* softwareOnly= */ false,
            /* vendor= */ true);
    Format extracted1080pFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(1920)
            .setHeight(1080)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setHdrStaticInfo(new byte[] {1, 2, 3})
                    .setLumaBitdepth(10)
                    .setChromaBitdepth(10)
                    .build())
            .build();
    Format manifest4kStreamFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(3840)
            .setHeight(2160)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .build())
            .build();

    MediaCodecVideoRenderer.CodecMaxValues codecMaxValues =
        mediaCodecVideoRenderer.getCodecMaxValues(
            adaptiveCodecInfo,
            extracted1080pFormat,
            new Format[] {extracted1080pFormat, manifest4kStreamFormat});

    assertThat(codecMaxValues.width).isEqualTo(3840);
    assertThat(codecMaxValues.height).isEqualTo(2160);
  }

  @Test
  @Config(minSdk = 29)
  public void
      getCodecMaxValues_streamFormatWithMismatchedHdrColorTransfer_excludesStreamFormatMaxDimensions() {
    MediaFormat adaptiveFormat =
        MediaFormat.createVideoFormat(MimeTypes.VIDEO_H265, /* width= */ 3840, /* height= */ 2160);
    adaptiveFormat.setFeatureEnabled(CodecCapabilities.FEATURE_AdaptivePlayback, true);
    CodecCapabilities capabilities =
        MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(adaptiveFormat)
            .setColorFormats(new int[0])
            .setProfileLevels(new CodecProfileLevel[0])
            .build();
    MediaCodecInfo adaptiveCodecInfo =
        MediaCodecInfo.newInstance(
            /* name= */ MimeTypes.VIDEO_H265,
            /* mimeType= */ MimeTypes.VIDEO_H265,
            /* codecMimeType= */ MimeTypes.VIDEO_H265,
            capabilities,
            /* hardwareAccelerated= */ true,
            /* softwareOnly= */ false,
            /* vendor= */ true);
    Format extracted1080pPqFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(1920)
            .setHeight(1080)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setLumaBitdepth(10)
                    .setChromaBitdepth(10)
                    .build())
            .build();
    Format manifest4kHlgStreamFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(3840)
            .setHeight(2160)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_HLG)
                    .build())
            .build();

    MediaCodecVideoRenderer.CodecMaxValues codecMaxValues =
        mediaCodecVideoRenderer.getCodecMaxValues(
            adaptiveCodecInfo,
            extracted1080pPqFormat,
            new Format[] {extracted1080pPqFormat, manifest4kHlgStreamFormat});

    assertThat(codecMaxValues.width).isEqualTo(1920);
    assertThat(codecMaxValues.height).isEqualTo(1080);
  }

  @Test
  public void onCodecParametersChanged_dispatchesToVideoRendererEventListener() {
    CodecParameters codecParameters =
        new CodecParameters.Builder().setInteger("test-key", 456).build();

    mediaCodecVideoRenderer.onCodecParametersChanged(codecParameters);

    shadowOf(Looper.getMainLooper()).idle();
    verify(eventListener).onVideoCodecParametersChanged(codecParameters);
  }

  @Test
  public void getDurationToProgressUs_withWaitingOutputBuffer_returnsCalculatedDuration()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(40_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withDurationToProgressUsDisabledAndWaitingOutputBuffer_returnsDefaultDuration()
          throws Exception {
    Flags.disableFlag(Flags.FLAG_VIDEO_RENDERER_DURATION_TO_PROGRESS);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat) {
            super.onOutputFormatChanged(format, mediaFormat);
            currentOutputFormat = format;
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withWaitingOutputBufferAndDoublePlaybackSpeed_returnsCalculatedDuration()
          throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 125_000),
                oneByteSample(/* timeUs= */ 250_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.setPlaybackSpeed(2.0f, 2.0f);
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(32_500L);
  }

  @Test
  public void
      getDurationToProgressUs_withWaitingOutputBufferAndPlaybackAdvancement_returnsCalculatedDuration()
          throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ true);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat) {
            super.onOutputFormatChanged(format, mediaFormat);
            currentOutputFormat = format;
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, fakeClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Simulate playback progressing between render() and getDurationToProgressUs call
    long rendererPositionElapsedRealtimeUs = fakeClock.elapsedRealtime() * 1000;
    fakeClock.advanceTime(/* timeDiffMs= */ 10);
    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            rendererPositionElapsedRealtimeUs,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(40_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withWaitingOutputBufferWhenNotStarted_returnsDefaultIdleDuration()
          throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(1_000_000L);
  }

  @Test
  public void getDurationToProgressUs_afterRenderToEndOfStream_returnsCalculatedDuration()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    for (int i = 0; i < 3; i++) {
      // Render first frame and process up to second frame.
      // Need to call with initial position to set VideoFrameReleaseControl up for position
      // progression.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      // Render to end of stream.
      mediaCodecVideoRenderer.render(50_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 50_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(25_000L);
  }

  @Test
  public void
      getDurationToProgressUs_afterRenderToEndOfStreamAndWithDoubleSpeed_returnsCalculatedDuration()
          throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.setPlaybackSpeed(2.0f, 2.0f);
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    for (int i = 0; i < 3; i++) {
      // Render first frame and process up to second frame.
      // Need to call with initial position to set VideoFrameReleaseControl up for position
      // progression.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      // Render to end of stream.
      mediaCodecVideoRenderer.render(50_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 50_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(12_500L);
  }

  @Test
  public void
      getDurationToProgressUs_afterRenderToEndOfStreamAndPlaybackAdvancement_returnsCalculatedDuration()
          throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ true);
    mediaCodecVideoRenderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat) {
            super.onOutputFormatChanged(format, mediaFormat);
            currentOutputFormat = format;
          }
        };
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    for (int i = 0; i < 3; i++) {
      // Render first frame and process up to second frame.
      // Need to call with initial position to set VideoFrameReleaseControl up for position
      // progression.
      mediaCodecVideoRenderer.render(0, fakeClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      // Render to end of stream.
      mediaCodecVideoRenderer.render(50_000, fakeClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Simulate playback progressing between render() and getDurationToProgressUs call
    long rendererPositionElapsedRealtimeUs = fakeClock.elapsedRealtime() * 1000;
    fakeClock.advanceTime(/* timeDiffMs= */ 10);
    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 50_000,
            rendererPositionElapsedRealtimeUs,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(25_000L);
  }

  @Test
  public void
      getDurationToProgressUs_afterRenderToEndOfStreamWithPositionAfterLastFrame_returnsDefaultDuration()
          throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();

    for (int i = 0; i < 3; i++) {
      // Render first frame and process up to second frame.
      // Need to call with initial position to set VideoFrameReleaseControl up for position
      // progression.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      // Render to end of stream.
      mediaCodecVideoRenderer.render(50_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 110_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void getDurationToProgressUs_withStopAfterRenderToEndOfStream_returnsDefaultIdleDuration()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 100_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    for (int i = 0; i < 3; i++) {
      // Render first frame and process up to second frame.
      // Need to call with initial position to set VideoFrameReleaseControl up for position
      // progression.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }
    while (!mediaCodecVideoRenderer.isEnded()) {
      // Render to end of stream.
      mediaCodecVideoRenderer.render(50_000, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    mediaCodecVideoRenderer.stop();

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 50_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    shadowOf(testMainLooper).idle();
    assertThat(durationToProgressUs).isEqualTo(1_000_000L);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when timeout is fixed.
  public void getDurationToProgressUs_withDropToKeyFrameWithoutOutputSurface_returnsDefaultDuration(
      @TestParameter boolean useImageReaderPlaceholderSurface) throws Exception {
    setImageReaderPlaceholderSurfaceEnabled(useImageReaderPlaceholderSurface);
    // Remove surface from MediaCodecVideoRenderer.
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, null);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 300_000),
                oneByteSample(/* timeUs= */ 400_000, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 500_000),
                oneByteSample(/* timeUs= */ 600_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    while (decoderCounters.skippedInputBufferCount < 3) {
      // Drop to second keyframe as first frame is very late.
      mediaCodecVideoRenderer.render(500_001, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      shadowOf(testMainLooper).idle();
    }

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 500_001,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  @Config(minSdk = 31) // TODO: b/511055213 - Run on all API levels when Robolectric is fixed.
  public void getDurationToProgressUs_withDropToKeyFrame_returnsDefaultDuration() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 300_000),
                oneByteSample(/* timeUs= */ 400_000, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 500_000),
                oneByteSample(/* timeUs= */ 600_000),
                oneByteSample(/* timeUs= */ 700_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 6; i++) {
      // Render first frame and process to second.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Invocation should return 0 as current output buffer is very, very late and needs dropping.
    long durationToProgressBeforeDropUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 600_001,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    mediaCodecVideoRenderer.render(600_001, SystemClock.elapsedRealtime() * 1000);

    long durationToProgressPostDropUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 600_001,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(3);
    assertThat(durationToProgressBeforeDropUs).isEqualTo(0);
    assertThat(durationToProgressPostDropUs).isEqualTo(10_000);
  }

  @Test
  public void getDurationToProgressUs_whenFrameBecomesSchedulable_doesNotSkipFrameOnNextRender()
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 150_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 6; i++) {
      // Render first frame (0 us) and process up to second frame (75_000 us), which is held with
      // TRY_AGAIN_LATER because earlyUs (75_000) > 50_000.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Query duration at positionUs = 30_000 so earlyUs = 45_000 <= 50_000 (FRAME_RELEASE_SCHEDULED)
    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 30_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);
    // Subsequent render at positionUs = 30_000 should schedule the 75_000 us frame, not skip it.
    mediaCodecVideoRenderer.render(30_000, SystemClock.elapsedRealtime() * 1000);

    shadowOf(testMainLooper).idle();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();
    assertThat(durationToProgressUs).isEqualTo(0);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(0);
  }

  @Test
  public void getDurationToProgressUs_afterSkippedFrame_returnsDefaultDuration() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 150_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));

    mediaCodecVideoRenderer.start();
    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    long preSkipDurationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    // Skip second frame.
    mediaCodecVideoRenderer.render(105_001, SystemClock.elapsedRealtime() * 1000);

    long postSkipDurationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 105_001,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    shadowOf(testMainLooper).idle();
    verify(eventListener).onDroppedFrames(eq(1), anyLong());
    assertThat(preSkipDurationToProgressUs).isEqualTo(40_000L);
    assertThat(postSkipDurationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void getDurationToProgressUs_afterResetPosition_returnsDefaultDuration() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 150_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();

    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Simulate a seek through resetPosition which should flush the decoder.
    mediaCodecVideoRenderer.stop();
    mediaCodecVideoRenderer.resetPosition(
        /* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    shadowOf(testMainLooper).idle();
    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void getDurationToProgressUs_afterDisable_returnsDefaultDuration() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ VIDEO_H264,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), // First buffer.
                oneByteSample(/* timeUs= */ 75_000),
                oneByteSample(/* timeUs= */ 150_000), // Last buffer.
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();

    for (int i = 0; i < 6; i++) {
      // Render first frame and process up to second frame.
      mediaCodecVideoRenderer.render(0, SystemClock.elapsedRealtime() * 1000);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
    }

    // Simulate a track reselection forcing a disable which should flush the decoder.
    mediaCodecVideoRenderer.stop();
    mediaCodecVideoRenderer.disable();

    long durationToProgressUs =
        mediaCodecVideoRenderer.getDurationToProgressUs(
            /* positionUs= */ 10_000,
            SystemClock.elapsedRealtime() * 1000,
            /* isOnBufferAvailableListenerRegistered= */ true);

    shadowOf(testMainLooper).idle();
    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void handlesHagcSupplementalData() throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    List<Bundle> capturedParameters = new ArrayList<>();
    MediaCodecVideoRenderer renderer =
        createAndStartRendererCapturingSetParameters(VIDEO_H264, capturedParameters);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    byte[] hagcMagic = createByteArray(0xB5, 0x00, 0x90, 0x00, 0x01);
    byte[] payload = createByteArray(0x0A, 0x0B, 0x0C);
    buffer.supplementalData = ByteBuffer.wrap(Bytes.concat(hagcMagic, payload));
    renderer.handleInputBufferSupplementalData(buffer);

    assertThat(capturedParameters).hasSize(1);
    assertThat(capturedParameters.get(0).getByteArray("hdr-st2094-50-info"))
        .isEqualTo(new byte[] {0x0A, 0x0B, 0x0C});
  }

  @Test
  public void handlesAv1HighBitdepthInBandHagcMetadata() throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    List<Bundle> capturedParameters = new ArrayList<>();
    MediaCodecVideoRenderer renderer =
        createAndStartRendererCapturingSetParameters(
            createAv1Format(/* bitdepth= */ 10), capturedParameters);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    buffer.data = ByteBuffer.wrap(createAv1HagcMetadataObu());

    renderer.onQueueInputBuffer(buffer);

    assertThat(capturedParameters).hasSize(1);
    assertThat(capturedParameters.get(0).getByteArray("hdr-st2094-50-info"))
        .isEqualTo(new byte[] {0x0A, 0x0B, 0x0C});
    assertThat(buffer.data.get(2)).isEqualTo((byte) 0x1F);
  }

  @Test
  public void handlesAv1HighBitdepthInBandHagcAndHdr10PlusMetadata() throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    List<Bundle> capturedParameters = new ArrayList<>();
    MediaCodecVideoRenderer renderer =
        createAndStartRendererCapturingSetParameters(
            createAv1Format(/* bitdepth= */ 10), capturedParameters);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    byte[] av1Hdr10PlusMetadataObu =
        createByteArray(
            // AV1 metadata OBU (0x2A)
            0x2A,
            // OBU size 10 (0x0A)
            0x0A,
            // metadata_type = 4 (0x04)
            0x04,
            // HDR10+ T.35 header
            0xB5,
            0x00,
            0x3C,
            0x00,
            0x01,
            0x04,
            // HDR10+ payload
            0x01,
            0x02,
            // OBU trailing bits (0x80)
            0x80);
    // HDR10+ metadata OBU (bytes 0-11) followed by HAGC metadata OBU (bytes 12-23).
    buffer.data =
        ByteBuffer.wrap(Bytes.concat(av1Hdr10PlusMetadataObu, createAv1HagcMetadataObu()));

    renderer.onQueueInputBuffer(buffer);

    assertThat(capturedParameters).hasSize(1);
    assertThat(capturedParameters.get(0).getByteArray("hdr-st2094-50-info"))
        .isEqualTo(new byte[] {0x0A, 0x0B, 0x0C});
    // Both the HDR10+ and the HAGC metadata OBUs are rewritten as unknown metadata OBUs.
    assertThat(buffer.data.get(2)).isEqualTo((byte) 0x1F);
    assertThat(buffer.data.get(14)).isEqualTo((byte) 0x1F);
  }

  @Test
  public void av1EightBitInBandHagcMetadata_isIgnored() throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    List<Bundle> capturedParameters = new ArrayList<>();
    MediaCodecVideoRenderer renderer =
        createAndStartRendererCapturingSetParameters(
            createAv1Format(/* bitdepth= */ 8), capturedParameters);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    buffer.data = ByteBuffer.wrap(createAv1HagcMetadataObu());

    renderer.onQueueInputBuffer(buffer);

    assertThat(capturedParameters).isEmpty();
    assertThat(buffer.data).isEqualTo(ByteBuffer.wrap(createAv1HagcMetadataObu()));
  }

  @Test
  public void av1HighBitdepthInBandHagcMetadata_withContainerHagc_usesContainerHagc()
      throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    List<Bundle> capturedParameters = new ArrayList<>();
    MediaCodecVideoRenderer renderer =
        createAndStartRendererCapturingSetParameters(
            createAv1Format(/* bitdepth= */ 10), capturedParameters);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    byte[] hagcMagic = createByteArray(0xB5, 0x00, 0x90, 0x00, 0x01);
    byte[] containerPayload = createByteArray(0x01, 0x02, 0x03);
    buffer.supplementalData = ByteBuffer.wrap(Bytes.concat(hagcMagic, containerPayload));
    buffer.data = ByteBuffer.wrap(createAv1HagcMetadataObu());

    renderer.handleInputBufferSupplementalData(buffer);
    renderer.onQueueInputBuffer(buffer);

    assertThat(capturedParameters).hasSize(1);
    assertThat(capturedParameters.get(0).getByteArray("hdr-st2094-50-info"))
        .isEqualTo(containerPayload);
    // The in-band HAGC metadata OBU is still rewritten as an unknown metadata OBU.
    assertThat(buffer.data.get(2)).isEqualTo((byte) 0x1F);
  }

  /**
   * Constructs a real {@link MediaCodec.CodecException} via reflection, since its constructor is
   * not public. This matches what a real device raises when a decoder fails at runtime; a plain
   * {@link IllegalStateException} thrown from application code is not recognized the same way.
   */
  private static MediaCodec.CodecException createCodecException(int errorCode, int actionCode) {
    try {
      Constructor<MediaCodec.CodecException> constructor =
          MediaCodec.CodecException.class.getDeclaredConstructor(
              Integer.TYPE, Integer.TYPE, String.class);
      constructor.setAccessible(true);
      return constructor.newInstance(
          errorCode, actionCode, /* detailMessage= */ "Simulated decoder failure");
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  /** Registers a decoder that counts the buffers it processes. */
  private static void addDecoder(String name, AtomicInteger processCallCount) {
    ShadowMediaCodec.addDecoder(
        name,
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 2_000_000,
            /* outputBufferSize= */ 2_000_000,
            /* codec= */ (in, out) -> processCallCount.incrementAndGet()));
  }

  /**
   * Registers a decoder that counts the buffers it processes, and that throws the given exception
   * for the second one. It therefore fails after initializing and decoding successfully.
   */
  private static void addDecoderFailingOnSecondBuffer(
      String name, AtomicInteger processCallCount, MediaCodec.CodecException exception) {
    ShadowMediaCodec.addDecoder(
        name,
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 2_000_000,
            /* outputBufferSize= */ 2_000_000,
            /* codec= */ (in, out) -> {
              if (processCallCount.incrementAndGet() == 2) {
                throw exception;
              }
            }));
  }

  /**
   * Creates a renderer with decoder fallback enabled, for which the decoders with the given names
   * are available in priority order.
   */
  private MediaCodecVideoRenderer createRendererWithDecoderFallback(String... decoderNames) {
    MediaCodecSelector decoderSelector =
        (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          ImmutableList.Builder<MediaCodecInfo> decoderInfos = ImmutableList.builder();
          for (String decoderName : decoderNames) {
            decoderInfos.add(
                MediaCodecInfo.newInstance(
                    /* name= */ decoderName,
                    /* mimeType= */ mimeType,
                    /* codecMimeType= */ mimeType,
                    /* capabilities= */ null,
                    /* hardwareAccelerated= */ false,
                    /* softwareOnly= */ true,
                    /* vendor= */ false,
                    /* forceDisableAdaptive= */ false,
                    /* forceSecure= */ requiresSecureDecoder));
          }
          return decoderInfos.build();
        };
    return new MediaCodecVideoRenderer(
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(decoderSelector)
            .setAllowedJoiningTimeMs(0)
            .setEnableDecoderFallback(true)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(1)) {
      @Override
      protected @Capabilities int supportsFormat(
          MediaCodecSelector mediaCodecSelector, Format format) {
        return RendererCapabilities.create(C.FORMAT_HANDLED);
      }
    };
  }

  /** Creates a stream of ten key frames in the given format. */
  private static FakeSampleStream createKeyFrameSampleStream(Format format) {
    List<FakeSampleStream.FakeSampleStreamItem> samples = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      samples.add(oneByteSample(/* timeUs= */ i * 33_333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    samples.add(END_OF_STREAM_ITEM);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ format,
            samples);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    return fakeSampleStream;
  }

  private void enableAndStartRenderer(Format format, FakeSampleStream fakeSampleStream)
      throws Exception {
    mediaCodecVideoRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.start();
  }

  private void renderAndIdle(long positionUs) throws ExoPlaybackException {
    mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
    codecAdapterFactory.idleQueueingAndCallbackThreads();
    ShadowLooper.idleMainLooper();
  }

  private static MediaCodecInfo createMediaCodecInfo(String mimeType) {
    return MediaCodecInfo.newInstance(
        /* name= */ mimeType,
        /* mimeType= */ mimeType,
        /* codecMimeType= */ mimeType,
        /* capabilities= */ new CodecCapabilities(),
        /* hardwareAccelerated= */ true,
        /* softwareOnly= */ false,
        /* vendor= */ true);
  }

  private static Format createFormat(String mimeType, int width, int height) {
    return new Format.Builder()
        .setSampleMimeType(mimeType)
        .setWidth(width)
        .setHeight(height)
        .build();
  }

  private static final class ForwardingSynchronousMediaCodecAdapterWithReordering
      extends ForwardingMediaCodecAdapter {
    /** A factory for {@link ForwardingSynchronousMediaCodecAdapterWithReordering} instances. */
    public static final class Factory implements MediaCodecAdapter.Factory {
      @Override
      public MediaCodecAdapter createAdapter(Configuration configuration) throws IOException {
        return new ForwardingSynchronousMediaCodecAdapterWithReordering(
            new SynchronousMediaCodecAdapter.Factory().createAdapter(configuration));
      }
    }

    private final PriorityQueue<Long> timestamps;

    ForwardingSynchronousMediaCodecAdapterWithReordering(MediaCodecAdapter adapter) {
      super(adapter);
      timestamps = new PriorityQueue<>();
    }

    @Override
    public int dequeueOutputBufferIndex(MediaCodec.BufferInfo bufferInfo) {
      int outputBufferIndex = super.dequeueOutputBufferIndex(bufferInfo);
      Long smallestTimestamp = timestamps.peek();
      if (smallestTimestamp != null && outputBufferIndex != INFO_TRY_AGAIN_LATER) {
        bufferInfo.presentationTimeUs = smallestTimestamp;
      }
      return outputBufferIndex;
    }

    @Override
    public void queueInputBuffer(
        int index, int offset, int size, long presentationTimeUs, int flags) {
      if ((flags & C.BUFFER_FLAG_END_OF_STREAM) == 0) {
        timestamps.add(presentationTimeUs);
      }
      super.queueInputBuffer(index, offset, size, presentationTimeUs, flags);
    }

    @Override
    public void releaseOutputBuffer(int index, boolean render) {
      timestamps.poll();
      super.releaseOutputBuffer(index, render);
    }

    @Override
    public void releaseOutputBuffer(int index, long renderTimeStampNs) {
      timestamps.poll();
      super.releaseOutputBuffer(index, renderTimeStampNs);
    }

    @Override
    public void flush() {
      timestamps.clear();
      super.flush();
    }

    @Override
    public void release() {
      timestamps.clear();
      super.release();
    }
  }

  private static final class ForwardingSynchronousMediaCodecAdapterWithBufferLimit
      extends ForwardingMediaCodecAdapter {
    /** A factory for {@link ForwardingSynchronousMediaCodecAdapterWithBufferLimit} instances. */
    public static final class Factory implements MediaCodecAdapter.Factory {
      private final int bufferLimit;

      Factory(int bufferLimit) {
        this.bufferLimit = bufferLimit;
      }

      @Override
      public MediaCodecAdapter createAdapter(Configuration configuration) throws IOException {
        return new ForwardingSynchronousMediaCodecAdapterWithBufferLimit(
            bufferLimit, new SynchronousMediaCodecAdapter.Factory().createAdapter(configuration));
      }
    }

    private int bufferCounter;

    ForwardingSynchronousMediaCodecAdapterWithBufferLimit(
        int bufferCounter, MediaCodecAdapter adapter) {
      super(adapter);
      this.bufferCounter = bufferCounter;
    }

    @Override
    public int dequeueInputBufferIndex() {
      if (bufferCounter > 0) {
        bufferCounter--;
        return super.dequeueInputBufferIndex();
      }
      return -1;
    }

    @Override
    public int dequeueOutputBufferIndex(MediaCodec.BufferInfo bufferInfo) {
      int outputIndex = super.dequeueOutputBufferIndex(bufferInfo);
      if (outputIndex >= 0) {
        bufferCounter++;
      }
      return outputIndex;
    }
  }

  @Test
  public void render_withFormatFrameRate_usesFormatOperatingRate() throws Exception {
    Format formatWithFrameRate = VIDEO_H264.buildUpon().setFrameRate(30.0f).build();
    List<FakeSampleStream.FakeSampleStreamItem> samples = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      samples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    samples.add(END_OF_STREAM_ITEM);
    List<Float> configuredOperatingRates = new ArrayList<>();
    setupRendererForOperatingRateMonitoring(
        formatWithFrameRate, new Format[] {formatWithFrameRate}, samples, configuredOperatingRates);

    mediaCodecVideoRenderer.start();
    renderUntilEnded(/* startPositionUs= */ 0);

    assertThat(configuredOperatingRates).containsExactly(30.0f);
  }

  @Test
  public void render_withFallbackFrameRateEstimate_updatesCodecOperatingRate() throws Exception {
    Format formatNoFrameRate = VIDEO_H264.buildUpon().setFrameRate(Format.NO_VALUE).build();
    List<FakeSampleStream.FakeSampleStreamItem> samples = new ArrayList<>();
    for (int i = 0; i < 35; i++) {
      samples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    samples.add(END_OF_STREAM_ITEM);
    List<Float> parameterOperatingRates = new ArrayList<>();
    setupRendererForOperatingRateMonitoring(
        formatNoFrameRate, new Format[] {formatNoFrameRate}, samples, parameterOperatingRates);

    mediaCodecVideoRenderer.start();
    renderUntilEnded(/* startPositionUs= */ 0);

    assertThat(parameterOperatingRates).hasSize(1);
    assertThat(parameterOperatingRates.get(0)).isWithin(1.0f).of(30.0f);
  }

  @Test
  public void render_transitionFromFormatWithFrameRateToWithout_recalculatesEstimate()
      throws Exception {
    Format formatWithFrameRate = VIDEO_H264.buildUpon().setFrameRate(30.0f).build();
    Format formatNoFrameRate = VIDEO_H264.buildUpon().setFrameRate(Format.NO_VALUE).build();
    List<FakeSampleStream.FakeSampleStreamItem> firstSegmentSamples = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      firstSegmentSamples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    firstSegmentSamples.add(END_OF_STREAM_ITEM);
    List<FakeSampleStream.FakeSampleStreamItem> secondSegmentSamples = new ArrayList<>();
    secondSegmentSamples.add(format(formatNoFrameRate));
    long currentUs = 10 * 33333L;
    for (int i = 0; i < 45; i++) {
      secondSegmentSamples.add(oneByteSample(/* timeUs= */ currentUs, C.BUFFER_FLAG_KEY_FRAME));
      currentUs += 16666L;
    }
    secondSegmentSamples.add(END_OF_STREAM_ITEM);
    List<Float> configuredOperatingRates = new ArrayList<>();
    setupRendererForOperatingRateMonitoring(
        formatWithFrameRate,
        new Format[] {formatWithFrameRate, formatNoFrameRate},
        firstSegmentSamples,
        configuredOperatingRates);

    mediaCodecVideoRenderer.start();
    long positionUs = waitUntilHasReadStreamToEnd(/* startPositionUs= */ 0);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            formatNoFrameRate,
            secondSegmentSamples);
    fakeSampleStream2.writeData(positionUs);
    mediaCodecVideoRenderer.replaceStream(
        new Format[] {formatNoFrameRate},
        fakeSampleStream2,
        /* startPositionUs= */ positionUs,
        /* offsetUs= */ positionUs,
        new MediaSource.MediaPeriodId(new Object()));
    renderUntilEnded(positionUs);

    assertThat(configuredOperatingRates).hasSize(2);
    assertThat(configuredOperatingRates.get(0)).isEqualTo(30.0f);
    assertThat(configuredOperatingRates.get(1)).isWithin(2.0f).of(60.0f);
  }

  @Test
  public void render_transitionFromFormatWithoutFrameRateToWith_overridesEstimate()
      throws Exception {
    Format formatNoFrameRate = VIDEO_H264.buildUpon().setFrameRate(Format.NO_VALUE).build();
    Format formatWithFrameRate = VIDEO_H264.buildUpon().setFrameRate(60.0f).build();
    List<FakeSampleStream.FakeSampleStreamItem> firstSegmentSamples = new ArrayList<>();
    for (int i = 0; i < 35; i++) {
      firstSegmentSamples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    firstSegmentSamples.add(END_OF_STREAM_ITEM);
    List<Float> configuredOperatingRates = new ArrayList<>();
    setupRendererForOperatingRateMonitoring(
        formatNoFrameRate,
        new Format[] {formatNoFrameRate},
        firstSegmentSamples,
        configuredOperatingRates);

    mediaCodecVideoRenderer.start();
    long positionUs = waitUntilHasReadStreamToEnd(/* startPositionUs= */ 0);

    assertThat(configuredOperatingRates).hasSize(1);
    assertThat(configuredOperatingRates.get(0)).isWithin(1.0f).of(30.0f);

    List<FakeSampleStream.FakeSampleStreamItem> secondSegmentSamples = new ArrayList<>();
    secondSegmentSamples.add(format(formatWithFrameRate));
    for (int i = 35; i < 45; i++) {
      secondSegmentSamples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    secondSegmentSamples.add(END_OF_STREAM_ITEM);
    FakeSampleStream fakeSampleStream2 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            formatWithFrameRate,
            secondSegmentSamples);
    fakeSampleStream2.writeData(/* startPositionUs= */ 35 * 33333L);

    mediaCodecVideoRenderer.replaceStream(
        new Format[] {formatWithFrameRate},
        fakeSampleStream2,
        /* startPositionUs= */ positionUs,
        /* offsetUs= */ positionUs,
        new MediaSource.MediaPeriodId(new Object()));
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    renderUntilEnded(positionUs);

    assertThat(configuredOperatingRates).hasSize(2);
    assertThat(configuredOperatingRates.get(0)).isWithin(1.0f).of(30.0f);
    assertThat(configuredOperatingRates.get(1)).isEqualTo(60.0f);
  }

  @Test
  public void render_transitionWithoutFrameRateShifts_doesNotUpdateOperatingRate()
      throws Exception {
    Format formatNoFrameRate = VIDEO_H264.buildUpon().setFrameRate(Format.NO_VALUE).build();
    Format formatWithFrameRate = VIDEO_H264.buildUpon().setFrameRate(30.0f).build();
    List<FakeSampleStream.FakeSampleStreamItem> firstSegmentSamples = new ArrayList<>();
    for (int i = 0; i < 35; i++) {
      firstSegmentSamples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    firstSegmentSamples.add(END_OF_STREAM_ITEM);
    List<Float> configuredOperatingRates = new ArrayList<>();
    FakeSampleStream fakeSampleStream =
        setupRendererForOperatingRateMonitoring(
            formatNoFrameRate,
            new Format[] {formatNoFrameRate, formatWithFrameRate},
            firstSegmentSamples,
            configuredOperatingRates);

    mediaCodecVideoRenderer.start();
    long positionUs = waitUntilHasReadStreamToEnd(/* startPositionUs= */ 0);

    assertThat(configuredOperatingRates).hasSize(1);
    assertThat(configuredOperatingRates.get(0)).isWithin(1.0f).of(30.0f);

    List<FakeSampleStream.FakeSampleStreamItem> secondSegmentSamples = new ArrayList<>();
    secondSegmentSamples.add(format(formatWithFrameRate));
    for (int i = 35; i < 45; i++) {
      secondSegmentSamples.add(oneByteSample(/* timeUs= */ i * 33333L, C.BUFFER_FLAG_KEY_FRAME));
    }
    secondSegmentSamples.add(END_OF_STREAM_ITEM);
    fakeSampleStream.append(secondSegmentSamples);
    fakeSampleStream.writeData(/* startPositionUs= */ 35 * 33333L);
    mediaCodecVideoRenderer.setCurrentStreamFinal();
    renderUntilEnded(positionUs);

    assertThat(configuredOperatingRates).hasSize(1);
  }

  @Test
  public void render_dynamicFrameRateChangeWithinStream_recomputesEstimate() throws Exception {
    Format formatNoFrameRate = VIDEO_H264.buildUpon().setFrameRate(Format.NO_VALUE).build();
    List<FakeSampleStream.FakeSampleStreamItem> samples = new ArrayList<>();
    long currentUs = 0;
    // Segment 1: 35 samples at 30 FPS
    for (int i = 0; i < 35; i++) {
      samples.add(oneByteSample(/* timeUs= */ currentUs, C.BUFFER_FLAG_KEY_FRAME));
      currentUs += 33333L;
    }
    // Segment 2: 60 samples at 60 FPS
    for (int i = 0; i < 60; i++) {
      samples.add(oneByteSample(/* timeUs= */ currentUs, C.BUFFER_FLAG_KEY_FRAME));
      currentUs += 16666L;
    }
    samples.add(END_OF_STREAM_ITEM);
    List<Float> parameterOperatingRates = new ArrayList<>();
    setupRendererForOperatingRateMonitoring(
        formatNoFrameRate, new Format[] {formatNoFrameRate}, samples, parameterOperatingRates);

    mediaCodecVideoRenderer.start();
    renderUntilEnded(/* startPositionUs= */ 0);

    assertThat(parameterOperatingRates).hasSize(2);
    assertThat(parameterOperatingRates.get(0)).isWithin(1.0f).of(30.0f);
    assertThat(parameterOperatingRates.get(1)).isWithin(2.0f).of(60.0f);
  }

  private class TestVideoRenderer extends MediaCodecVideoRenderer {
    private TestVideoRenderer(
        Context context,
        MediaCodecAdapter.Factory codecAdapterFactory,
        MediaCodecSelector mediaCodecSelector,
        Handler eventHandler,
        VideoRendererEventListener eventListener,
        float assumedMinimumCodecOperatingRate) {
      super(
          new MediaCodecVideoRenderer.Builder(context)
              .setCodecAdapterFactory(codecAdapterFactory)
              .setMediaCodecSelector(mediaCodecSelector)
              .setAllowedJoiningTimeMs(0)
              .setEnableDecoderFallback(false)
              .setEventHandler(eventHandler)
              .setEventListener(eventListener)
              .setMaxDroppedFramesToNotify(1)
              .experimentalSetLateThresholdToDropDecoderInputUs(100_000)
              .setAssumedMinimumCodecOperatingRate(assumedMinimumCodecOperatingRate));
    }

    @Override
    protected @Capabilities int supportsFormat(
        MediaCodecSelector mediaCodecSelector, Format format) {
      return RendererCapabilities.create(C.FORMAT_HANDLED);
    }

    @Override
    protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat) {
      super.onOutputFormatChanged(format, mediaFormat);
      currentOutputFormat = format;
    }
  }

  private MediaCodecVideoRenderer createMediaCodecVideoRenderer(
      MediaCodecAdapter.Factory customAdapterFactory) {
    TestVideoRenderer renderer =
        new TestVideoRenderer(
            ApplicationProvider.getApplicationContext(),
            customAdapterFactory,
            mediaCodecSelector,
            new Handler(testMainLooper),
            eventListener,
            0.0f);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    return renderer;
  }

  private MediaCodecAdapter.Factory createRateCapturingAdapterFactory(
      List<Float> rateList, MediaCodecAdapter.Factory baseFactory) {
    return configuration -> {
      MediaCodecAdapter adapter = baseFactory.createAdapter(configuration);
      if (configuration.mediaFormat.containsKey(MediaFormat.KEY_OPERATING_RATE)) {
        rateList.add(configuration.mediaFormat.getFloat(MediaFormat.KEY_OPERATING_RATE));
      }
      return new ForwardingMediaCodecAdapter(adapter) {
        @Override
        public void setParameters(Bundle params) {
          super.setParameters(params);
          if (params.containsKey(MediaFormat.KEY_OPERATING_RATE)) {
            rateList.add(params.getFloat(MediaFormat.KEY_OPERATING_RATE));
          }
        }
      };
    };
  }

  @CanIgnoreReturnValue
  private FakeSampleStream setupRendererForOperatingRateMonitoring(
      Format initialFormat,
      Format[] streamFormats,
      List<FakeSampleStream.FakeSampleStreamItem> samples,
      List<Float> capturedRates)
      throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            initialFormat,
            samples);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    MediaCodecAdapter.Factory customAdapterFactory =
        createRateCapturingAdapterFactory(capturedRates, codecAdapterFactory);

    mediaCodecVideoRenderer = createMediaCodecVideoRenderer(customAdapterFactory);
    mediaCodecVideoRenderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);

    mediaCodecVideoRenderer.enable(
        RendererConfiguration.DEFAULT,
        streamFormats,
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        /* mediaPeriodId= */ new MediaSource.MediaPeriodId(new Object()));

    return fakeSampleStream;
  }

  @Test
  public void setVideoOutput_seamless_rendersNextFrameImmediately() throws Exception {
    ArrayList<Surface> surfacesSet = new ArrayList<>();
    List<Long> queuedInputBuffers = new ArrayList<>();
    MediaCodecAdapter.Factory customCodecAdapterFactory =
        configuration -> {
          MediaCodecAdapter adapter = codecAdapterFactory.createAdapter(configuration);
          return new ForwardingMediaCodecAdapter(adapter) {
            @Override
            public void setOutputSurface(Surface surface) {
              super.setOutputSurface(surface);
              surfacesSet.add(surface);
            }

            @Override
            public void queueInputBuffer(
                int index, int offset, int size, long presentationTimeUs, int flags) {
              super.queueInputBuffer(index, offset, size, presentationTimeUs, flags);
              queuedInputBuffers.add(presentationTimeUs);
            }
          };
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(customCodecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(5000)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .setAssumedMinimumCodecOperatingRate(30)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);

    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            VIDEO_H264_30FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000)));

    enableAndStartRenderer(renderer, VIDEO_H264_30FPS, fakeSampleStream);

    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    long positionUs =
        renderAndAdvance(
            renderer,
            fakeClock,
            /* startPositionUs= */ 0,
            () -> decoderCounters.renderedOutputBufferCount >= 2,
            /* maxIterations= */ 30);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(2);

    Surface newSurface =
        new Surface(new SurfaceTexture(/* texName= */ 0)) {
          @Override
          public boolean isValid() {
            return true;
          }
        };
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, newSurface);
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 200_000),
            oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    // Verify that the next frame (200ms) is rendered immediately upon setting the new surface,
    // even though the playback position (approx 110ms) has not reached the frame timestamp (200ms).
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        positionUs,
        () -> decoderCounters.renderedOutputBufferCount >= 3,
        /* maxIterations= */ 10);

    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(3);
    assertThat(surfacesSet).containsExactly(newSurface);

    // Play to the end of the stream.
    renderAndAdvance(
        renderer,
        fakeClock,
        positionUs,
        () -> decoderCounters.renderedOutputBufferCount >= 4,
        /* maxIterations= */ 100);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(4);
    // Verify that all frames in the stream were queued to the codec.
    assertThat(queuedInputBuffers).containsExactly(0L, 100_000L, 200_000L, 300_000L);

    newSurface.release();
  }

  @Test
  public void setVideoOutput_nonSeamless_doesNotRenderNextFrameImmediately() throws Exception {
    ArrayList<Surface> surfacesSet = new ArrayList<>();
    List<Long> queuedInputBuffers = new ArrayList<>();
    MediaCodecAdapter.Factory customCodecAdapterFactory =
        configuration -> {
          MediaCodecAdapter adapter = codecAdapterFactory.createAdapter(configuration);
          return new ForwardingMediaCodecAdapter(adapter) {
            @Override
            public void setOutputSurface(Surface surface) {
              super.setOutputSurface(surface);
              surfacesSet.add(surface);
            }

            @Override
            public void queueInputBuffer(
                int index, int offset, int size, long presentationTimeUs, int flags) {
              super.queueInputBuffer(index, offset, size, presentationTimeUs, flags);
              queuedInputBuffers.add(presentationTimeUs);
            }
          };
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(customCodecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(5000)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .setAssumedMinimumCodecOperatingRate(30)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          protected boolean codecNeedsSetOutputSurfaceWorkaround(String name) {
            return true;
          }
        };
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);

    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            VIDEO_H264_30FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000)));

    enableAndStartRenderer(renderer, VIDEO_H264_30FPS, fakeSampleStream);

    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    long positionUs =
        renderAndAdvance(
            renderer,
            fakeClock,
            /* startPositionUs= */ 0,
            () -> decoderCounters.renderedOutputBufferCount >= 2,
            /* maxIterations= */ 30);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(2);

    Surface newSurface =
        new Surface(new SurfaceTexture(/* texName= */ 0)) {
          @Override
          public boolean isValid() {
            return true;
          }
        };
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, newSurface);
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 200_000),
            oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    renderWithoutAdvancing(renderer, fakeClock, positionUs, () -> false, /* maxIterations= */ 10);

    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(2);
    assertThat(surfacesSet).isEmpty();

    // Advance position to 300ms (300,000 Us)
    positionUs =
        renderAndAdvance(
            renderer,
            fakeClock,
            positionUs,
            () -> decoderCounters.renderedOutputBufferCount >= 3,
            /* maxIterations= */ 50);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(3);

    // Play to the end of the stream.
    renderAndAdvance(
        renderer,
        fakeClock,
        positionUs,
        () -> renderer.hasReadStreamToEnd(),
        /* maxIterations= */ 100);
    assertThat(decoderCounters.renderedOutputBufferCount).isEqualTo(3);
    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(1);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(0);
    // Verify that the 200ms frame (non-keyframe after codec reset) was skipped/discarded
    // before being queued to the new codec.
    assertThat(queuedInputBuffers).containsExactly(0L, 100_000L, 300_000L);

    newSurface.release();
  }

  @Test
  public void joining_veryLateFrames_countedAsSkipped() throws Exception {
    MediaCodecAdapter.Factory customCodecAdapterFactory =
        configuration -> {
          MediaCodecAdapter adapter = codecAdapterFactory.createAdapter(configuration);
          return new CapacityLimitingMediaCodecAdapter(adapter, /* capacity= */ 1);
        };

    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(customCodecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(5000)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(1)
                .setAssumedMinimumCodecOperatingRate(30)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);

    // Stream: 0 (Key) -> 100ms -> 200ms -> 300ms (Key) -> 400ms -> EOS
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            VIDEO_H264_30FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000),
                oneByteSample(/* timeUs= */ 200_000),
                oneByteSample(/* timeUs= */ 300_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 400_000)));

    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    ShadowLooper.idleMainLooper();

    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();

    long positionUs = 1_000_000;
    renderAndAdvance(
        renderer, fakeClock, positionUs, () -> renderer.isEnded(), /* maxIterations= */ 100);

    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(2); // 100, 200
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(3); // 0, 300, 400
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(0);
  }

  @Test
  public void render_withOutputFormatWithoutWidthOrHeight_fallsBackToFormatDimensions()
      throws Exception {
    Format h264Format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1280)
            .setHeight(720)
            .build();
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(configuration ->
                new ForwardingMediaCodecAdapter(codecAdapterFactory.createAdapter(configuration)) {
                  @Override
                  public MediaFormat getOutputFormat() {
                    MediaFormat formatWithoutDimensions = new MediaFormat();
                    formatWithoutDimensions.setString(MediaFormat.KEY_MIME, MimeTypes.VIDEO_H264);
                    return formatWithoutDimensions;
                  }
                })
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .build();
    try {
      renderer.init(/* index= */ 0, PlayerId.UNSET, new FakeClock(/* initialTimeMs= */ 0));
      renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
      FakeSampleStream fakeSampleStream =
          createFakeSampleStream(
              h264Format,
              ImmutableList.of(
                  oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

      enableAndStartRenderer(renderer, h264Format, fakeSampleStream);
      for (int i = 0; i < 6; i++) {
        renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
        codecAdapterFactory.idleQueueingAndCallbackThreads();
        shadowOf(testMainLooper).idle();
      }

      verify(eventListener).onVideoSizeChanged(new VideoSize(1280, 720));
    } finally {
      stopDisableResetAndRelease(renderer);
    }
  }

  @Test
  public void render_withUnifiedFlagEnabled_rendersPlatformCodecToSurface() throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(0)
            .setEventHandler(new Handler(testMainLooper))
            .setEventListener(eventListener)
            .build();
    try {
      renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
      renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
      FakeSampleStream fakeSampleStream =
          createFakeSampleStream(
              VIDEO_H264,
              ImmutableList.of(
                  oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

      enableAndStartRenderer(renderer, VIDEO_H264, fakeSampleStream);
      renderer.setCurrentStreamFinal();
      renderAndAdvance(
          renderer,
          fakeClock,
          /* startPositionUs= */ 0,
          renderer::isEnded,
          /* maxIterations= */ 20);

      assertThat(renderer.isEnded()).isTrue();
      verify(eventListener).onRenderedFirstFrame(eq(surface), anyLong());
    } finally {
      stopDisableResetAndRelease(renderer);
    }
  }

  @Test
  public void render_withUnifiedFlagEnabledAndVideoSink_rendersPlatformCodecToVideoSink()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    SurfaceTexture sinkInputSurfaceTexture = new SurfaceTexture(/* texName= */ 1);
    try {
      Surface sinkInputSurface = new Surface(sinkInputSurfaceTexture);
      try {
        FakeVideoSink fakeVideoSink = new FakeVideoSink(sinkInputSurface);
        MediaCodecVideoRenderer renderer =
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(0)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(eventListener)
                .setVideoSink(fakeVideoSink)
                .build();
        try {
          renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
          renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
          FakeSampleStream fakeSampleStream =
              createFakeSampleStream(
                  VIDEO_H264,
                  ImmutableList.of(
                      oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));

          enableAndStartRenderer(renderer, VIDEO_H264, fakeSampleStream);
          renderer.setCurrentStreamFinal();
          renderAndAdvance(
              renderer,
              fakeClock,
              /* startPositionUs= */ 0,
              () ->
                  renderer.hasReadStreamToEnd()
                      && !fakeVideoSink.handledFrameTimestampsUs.isEmpty(),
              /* maxIterations= */ 20);

          assertThat(renderer.hasReadStreamToEnd()).isTrue();
          assertThat(fakeVideoSink.handledFrameTimestampsUs).containsExactly(0L);
        } finally {
          stopDisableResetAndRelease(renderer);
        }
      } finally {
        sinkInputSurface.release();
      }
    } finally {
      sinkInputSurfaceTexture.release();
    }
  }

  private static void stopDisableResetAndRelease(MediaCodecVideoRenderer renderer) {
    @Nullable Throwable firstError = null;
    try {
      if (renderer.getState() == STATE_STARTED) {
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
    if (firstError instanceof RuntimeException) {
      throw (RuntimeException) firstError;
    } else if (firstError instanceof Error) {
      throw (Error) firstError;
    } else if (firstError != null) {
      throw new RuntimeException(firstError);
    }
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

  @Test
  public void render_pastJoiningDeadline_dropsCatchUpFrames() throws Exception {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    MediaCodecVideoRenderer renderer =
        createJoiningRenderer(
            fakeClock,
            eventListener,
            /* maxDroppedFramesToNotify= */ 50,
            /* videoGraphFactory= */ null);
    List<Long> renderedPresentationTimesUs = new ArrayList<>();
    renderer.handleMessage(
        Renderer.MSG_SET_VIDEO_FRAME_METADATA_LISTENER,
        (VideoFrameMetadataListener)
            (presentationTimeUs, releaseTimeNs, format, mediaFormat) ->
                renderedPresentationTimesUs.add(presentationTimeUs));
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(VIDEO_H264_30FPS, ImmutableList.of());
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    ShadowLooper.idleMainLooper();

    // Advance past allowedJoiningTimeMs without any video frames while audio advances by 5 s.
    long bufferingPositionUs = 5_000_000L;
    fakeClock.advanceTime(5_000);
    renderer.render(bufferingPositionUs, msToUs(fakeClock.elapsedRealtime()));
    boolean isReadyAtJoiningDeadline = renderer.isReady();
    renderer.stop();
    // Delayed segment starting at 0 arrives while buffering at 5 s, including both an early GOP
    // (dropped to keyframe at 4.9 s) and a late post-keyframe buffer (dropped individually) before
    // the caught-up frame at 5 s.
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 100_000L),
            oneByteSample(/* timeUs= */ 200_000L),
            oneByteSample(/* timeUs= */ 4_900_000L, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 4_950_000L),
            oneByteSample(bufferingPositionUs),
            oneByteSample(bufferingPositionUs + 33_333L),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isReady,
        /* maxIterations= */ 20);
    boolean isReadyAfterCatchUp = renderer.isReady();
    renderer.start();
    renderAndAdvance(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isEnded,
        /* maxIterations= */ 100);
    renderer.stop();
    renderer.disable();
    renderer.reset();
    renderer.release();
    ShadowLooper.idleMainLooper();

    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    verify(eventListener).onDroppedFrames(eq(5), anyLong());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();
    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(isReadyAfterCatchUp).isTrue();
    // Only caught-up frames from bufferingPositionUs onward are rendered (no stale frame at 0).
    assertThat(renderedPresentationTimesUs)
        .containsExactly(bufferingPositionUs, bufferingPositionUs + 33_333L)
        .inOrder();
    // Catch-up frames after the joining deadline expired are counted as dropped rather than
    // skipped.
    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(5);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(1);
  }

  @Test
  public void render_pastJoiningDeadlineFlagDisabled_forcesStaleFrame() throws Exception {
    Flags.disableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    MediaCodecVideoRenderer renderer =
        createJoiningRenderer(
            fakeClock,
            eventListener,
            /* maxDroppedFramesToNotify= */ 50,
            /* videoGraphFactory= */ null);
    List<Long> renderedPresentationTimesUs = new ArrayList<>();
    renderer.handleMessage(
        Renderer.MSG_SET_VIDEO_FRAME_METADATA_LISTENER,
        (VideoFrameMetadataListener)
            (presentationTimeUs, releaseTimeNs, format, mediaFormat) ->
                renderedPresentationTimesUs.add(presentationTimeUs));
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(VIDEO_H264_30FPS, ImmutableList.of());
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    ShadowLooper.idleMainLooper();

    long bufferingPositionUs = 5_000_000L;
    fakeClock.advanceTime(5_000);
    renderer.render(bufferingPositionUs, msToUs(fakeClock.elapsedRealtime()));
    boolean isReadyAtJoiningDeadline = renderer.isReady();
    renderer.stop();
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 100_000L),
            oneByteSample(/* timeUs= */ 200_000L),
            oneByteSample(/* timeUs= */ 4_900_000L, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 4_950_000L),
            oneByteSample(bufferingPositionUs),
            oneByteSample(bufferingPositionUs + 33_333L),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isReady,
        /* maxIterations= */ 20);
    boolean isReadyAfterFirstSample = renderer.isReady();
    renderer.start();
    renderAndAdvance(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isEnded,
        /* maxIterations= */ 100);
    renderer.stop();
    renderer.disable();
    renderer.reset();
    renderer.release();
    ShadowLooper.idleMainLooper();

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(isReadyAfterFirstSample).isTrue();
    // Exiting buffering prematurely on stale frame 0 resumes advancing positionUs while catching
    // up, so bufferingPositionUs also falls >30 ms behind before decoding completes.
    assertThat(renderedPresentationTimesUs)
        .containsExactly(0L, bufferingPositionUs + 33_333L)
        .inOrder();
  }

  @Test
  public void disable_stoppedAfterCatchUpDrops_flushesDroppedFrames() throws Exception {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    List<String> recordedEvents = new ArrayList<>();
    VideoRendererEventListener recordingListener =
        new VideoRendererEventListener() {
          @Override
          public void onDroppedFrames(int count, long elapsedMs) {
            recordedEvents.add("droppedFrames:" + count);
          }

          @Override
          public void onVideoDisabled(DecoderCounters counters) {
            recordedEvents.add("videoDisabled");
          }
        };
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    MediaCodecVideoRenderer renderer =
        createJoiningRenderer(
            fakeClock,
            recordingListener,
            /* maxDroppedFramesToNotify= */ 3,
            /* videoGraphFactory= */ null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(VIDEO_H264_30FPS, ImmutableList.of());
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    ShadowLooper.idleMainLooper();

    long bufferingPositionUs = 5_000_000L;
    fakeClock.advanceTime(5_000);
    renderer.render(bufferingPositionUs, msToUs(fakeClock.elapsedRealtime()));
    renderer.stop();
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 100_000L),
            oneByteSample(/* timeUs= */ 200_000L),
            oneByteSample(/* timeUs= */ 4_900_000L, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 4_950_000L),
            oneByteSample(bufferingPositionUs),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isReady,
        /* maxIterations= */ 20);
    ShadowLooper.idleMainLooper();
    boolean notifiedWhileStopped = !recordedEvents.isEmpty();
    renderer.disable();
    renderer.reset();
    renderer.release();
    ShadowLooper.idleMainLooper();

    assertThat(notifiedWhileStopped).isFalse();
    assertThat(recordedEvents).containsExactly("droppedFrames:5", "videoDisabled").inOrder();
  }

  @Test
  public void start_stoppedDropsAtThreshold_flushesDroppedFrames() throws Exception {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    List<String> recordedEvents = new ArrayList<>();
    VideoRendererEventListener recordingListener =
        new VideoRendererEventListener() {
          @Override
          public void onDroppedFrames(int count, long elapsedMs) {
            recordedEvents.add("droppedFrames:" + count);
          }
        };
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    MediaCodecVideoRenderer renderer =
        createJoiningRenderer(
            fakeClock,
            recordingListener,
            /* maxDroppedFramesToNotify= */ 3,
            /* videoGraphFactory= */ null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(VIDEO_H264_30FPS, ImmutableList.of());
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    ShadowLooper.idleMainLooper();

    long bufferingPositionUs = 5_000_000L;
    fakeClock.advanceTime(5_000);
    renderer.render(bufferingPositionUs, msToUs(fakeClock.elapsedRealtime()));
    renderer.stop();
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 100_000L),
            oneByteSample(/* timeUs= */ 200_000L),
            oneByteSample(/* timeUs= */ 4_900_000L, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 4_950_000L),
            oneByteSample(bufferingPositionUs),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isReady,
        /* maxIterations= */ 20);
    ShadowLooper.idleMainLooper();
    boolean notifiedWhileStopped = !recordedEvents.isEmpty();
    renderer.start();
    ShadowLooper.idleMainLooper();
    ImmutableList<String> eventsOnStart = ImmutableList.copyOf(recordedEvents);
    renderAndAdvance(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isEnded,
        /* maxIterations= */ 100);
    renderer.stop();
    renderer.disable();
    renderer.reset();
    renderer.release();
    ShadowLooper.idleMainLooper();

    assertThat(notifiedWhileStopped).isFalse();
    assertThat(eventsOnStart).containsExactly("droppedFrames:5");
    assertThat(recordedEvents).containsExactly("droppedFrames:5");
  }

  // Verifies re-enabling with joining=true when owning an initialized PlaybackVideoGraphWrapper
  // flushes the sink so stale first-frame state does not stay ready past the joining deadline.
  @Test
  public void enable_reEnableJoiningWithOwnedVideoSink_resetsReady() throws Exception {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    PassthroughVideoGraphFactory videoGraphFactory = new PassthroughVideoGraphFactory(surface);
    MediaCodecVideoRenderer renderer =
        createJoiningRenderer(
            fakeClock, eventListener, /* maxDroppedFramesToNotify= */ 50, videoGraphFactory);
    List<Long> renderedPresentationTimesUs = new ArrayList<>();
    renderer.handleMessage(
        Renderer.MSG_SET_VIDEO_FRAME_METADATA_LISTENER,
        (VideoFrameMetadataListener)
            (presentationTimeUs, releaseTimeNs, format, mediaFormat) ->
                renderedPresentationTimesUs.add(presentationTimeUs));
    renderer.setVideoEffects(ImmutableList.of());
    videoGraphFactory.queueOutputTimestampsUs(0L);
    FakeSampleStream firstStream =
        createFakeSampleStream(
            VIDEO_H264_30FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    enableAndStartRenderer(renderer, VIDEO_H264_30FPS, firstStream);
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        /* positionUs= */ 0,
        /* stopCondition= */ renderer::isReady,
        /* maxIterations= */ 20);
    boolean isReadyOnFirstStream = renderer.isReady();
    renderer.stop();
    renderer.disable();
    renderer.reset();
    renderedPresentationTimesUs.clear();

    long bufferingPositionUs = 5_000_000L;
    videoGraphFactory.emitOutputFrames = false;
    FakeSampleStream secondStream =
        createFakeSampleStream(
            VIDEO_H264_30FPS,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(bufferingPositionUs, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(bufferingPositionUs + 33_333L),
                END_OF_STREAM_ITEM));
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        secondStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.setCurrentStreamFinal();
    renderer.start();
    ShadowLooper.idleMainLooper();
    for (int i = 0; i < 5; i++) {
      renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      ShadowLooper.idleMainLooper();
    }
    boolean isReadyWithinDeadline = renderer.isReady();
    fakeClock.advanceTime(5_000);
    renderer.render(bufferingPositionUs, msToUs(fakeClock.elapsedRealtime()));
    boolean isReadyAfterDeadline = renderer.isReady();
    renderer.stop();
    videoGraphFactory.queueOutputTimestampsUs(0L, bufferingPositionUs);
    videoGraphFactory.flushQueuedOutputFrames();
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isReady,
        /* maxIterations= */ 20);
    boolean isReadyAfterCatchUp = renderer.isReady();
    renderer.disable();
    renderer.reset();
    renderer.release();
    ShadowLooper.idleMainLooper();

    assertThat(isReadyOnFirstStream).isTrue();
    assertThat(isReadyWithinDeadline).isTrue();
    assertThat(isReadyAfterDeadline).isFalse();
    assertThat(isReadyAfterCatchUp).isTrue();
    assertThat(renderedPresentationTimesUs).containsExactly(bufferingPositionUs);
  }

  @Test
  public void enable_joiningExternalVideoSink_doesNotFlushSink() throws Exception {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    FakeVideoSink fakeVideoSink = new FakeVideoSink(surface);
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(5000)
                .setVideoSink(fakeVideoSink)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }
        };
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    FakeSampleStream sampleStream = createFakeSampleStream(VIDEO_H264_30FPS, ImmutableList.of());

    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        sampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.disable();
    renderer.reset();
    renderer.release();

    assertThat(fakeVideoSink.flushCount).isEqualTo(0);
  }

  @Test
  public void render_pastDeadlineNoSurface_skipsCatchUpFrames(
      @TestParameter boolean useImageReaderPlaceholderSurface) throws Exception {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    setImageReaderPlaceholderSurfaceEnabled(useImageReaderPlaceholderSurface);
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    MediaCodecVideoRenderer renderer =
        createJoiningRenderer(
            fakeClock,
            eventListener,
            /* maxDroppedFramesToNotify= */ 3,
            /* videoGraphFactory= */ null);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(VIDEO_H264_30FPS, ImmutableList.of());
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {VIDEO_H264_30FPS},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ true,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    ShadowLooper.idleMainLooper();

    long bufferingPositionUs = 5_000_000L;
    fakeClock.advanceTime(5_000);
    renderer.render(bufferingPositionUs, msToUs(fakeClock.elapsedRealtime()));
    boolean isReadyAtJoiningDeadline = renderer.isReady();
    renderer.stop();
    fakeSampleStream.append(
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 100_000L),
            oneByteSample(/* timeUs= */ 200_000L),
            oneByteSample(/* timeUs= */ 4_900_000L, C.BUFFER_FLAG_KEY_FRAME),
            oneByteSample(/* timeUs= */ 4_950_000L),
            oneByteSample(bufferingPositionUs),
            oneByteSample(bufferingPositionUs + 33_333L),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderWithoutAdvancing(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isReady,
        /* maxIterations= */ 20);
    boolean isReadyAfterCatchUp = renderer.isReady();
    ArgumentCaptor<DecoderCounters> argumentDecoderCounters =
        ArgumentCaptor.forClass(DecoderCounters.class);
    verify(eventListener).onVideoEnabled(argumentDecoderCounters.capture());
    DecoderCounters decoderCounters = argumentDecoderCounters.getValue();
    int skippedOutputBeforeStart = decoderCounters.skippedOutputBufferCount;
    renderer.start();
    renderAndAdvance(
        renderer,
        fakeClock,
        bufferingPositionUs,
        /* stopCondition= */ renderer::isEnded,
        /* maxIterations= */ 100);
    renderer.stop();
    renderer.disable();
    renderer.reset();
    renderer.release();
    ShadowLooper.idleMainLooper();

    verify(eventListener, never()).onDroppedFrames(anyInt(), anyLong());
    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(isReadyAfterCatchUp).isTrue();
    assertThat(skippedOutputBeforeStart).isEqualTo(3);
    assertThat(decoderCounters.skippedInputBufferCount).isEqualTo(2);
    assertThat(decoderCounters.skippedOutputBufferCount).isEqualTo(5);
    assertThat(decoderCounters.droppedInputBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedBufferCount).isEqualTo(0);
    assertThat(decoderCounters.droppedToKeyframeCount).isEqualTo(0);
  }

  private MediaCodecVideoRenderer createJoiningRenderer(
      FakeClock fakeClock,
      VideoRendererEventListener listener,
      int maxDroppedFramesToNotify,
      VideoGraph.@Nullable Factory videoGraphFactory)
      throws ExoPlaybackException {
    MediaCodecAdapter.Factory customCodecAdapterFactory =
        configuration -> {
          MediaCodecAdapter adapter = codecAdapterFactory.createAdapter(configuration);
          return new CapacityLimitingMediaCodecAdapter(adapter, /* capacity= */ 1);
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(customCodecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(5000)
                .setEnableDecoderFallback(false)
                .setEventHandler(new Handler(testMainLooper))
                .setEventListener(listener)
                .setMaxDroppedFramesToNotify(maxDroppedFramesToNotify)
                .setAssumedMinimumCodecOperatingRate(30)) {
          @Override
          protected @Capabilities int supportsFormat(
              MediaCodecSelector mediaCodecSelector, Format format) {
            return RendererCapabilities.create(C.FORMAT_HANDLED);
          }

          @Override
          protected PlaybackVideoGraphWrapper createPlaybackVideoGraphWrapper(
              Context context, VideoFrameReleaseControl videoFrameReleaseControl) {
            if (videoGraphFactory == null) {
              return super.createPlaybackVideoGraphWrapper(context, videoFrameReleaseControl);
            }
            return new PlaybackVideoGraphWrapper.Builder(context, videoFrameReleaseControl)
                .setVideoGraphFactory(videoGraphFactory)
                .setEnablePlaylistMode(true)
                .setClock(getClock())
                .build();
          }
        };
    renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    return renderer;
  }

  // setUp() attaches a non-null display Surface to mediaCodecVideoRenderer, so most tests in this
  // class never instantiate a PlaceholderSurfaceInterface. Only the tests that run without an
  // output surface are parameterized with useImageReaderPlaceholderSurface to avoid doubling the
  // runtime of the entire test suite across all SDK levels (and @BindFlag only targets fields).
  private static void setImageReaderPlaceholderSurfaceEnabled(boolean enabled) {
    if (enabled) {
      Flags.enableFlag(Flags.FLAG_IMAGE_READER_PLACEHOLDER_SURFACE);
    } else {
      Flags.disableFlag(Flags.FLAG_IMAGE_READER_PLACEHOLDER_SURFACE);
    }
  }

  @CanIgnoreReturnValue
  private long waitUntilHasReadStreamToEnd(long startPositionUs) throws Exception {
    long positionUs = startPositionUs;
    int waitCount = 0;
    while (!mediaCodecVideoRenderer.hasReadStreamToEnd() && waitCount < 500) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(10));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      ShadowLooper.idleMainLooper();
      positionUs += 10000L;
      waitCount++;
    }
    return positionUs;
  }

  @CanIgnoreReturnValue
  private long renderUntilEnded(long startPositionUs) throws Exception {
    long positionUs = startPositionUs;
    int waitCount = 0;
    while (!mediaCodecVideoRenderer.isEnded() && waitCount < 1000) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(10));
      mediaCodecVideoRenderer.render(positionUs, msToUs(SystemClock.elapsedRealtime()));
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      ShadowLooper.idleMainLooper();
      positionUs += 10000L;
      waitCount++;
    }
    return positionUs;
  }

  private static DrmSessionManager getFakeDrmSessionManager() {
    return new DrmSessionManager() {
      @Override
      public void setPlayer(Looper playbackLooper, PlayerId playerId) {}

      @Override
      public @Nullable DrmSession acquireSession(
          DrmSessionEventListener.@Nullable EventDispatcher eventDispatcher, Format format) {
        DrmSession session = mock(DrmSession.class);
        when(session.getState()).thenReturn(DrmSession.STATE_OPENED_WITH_KEYS);
        when(session.getCryptoConfig()).thenReturn(new FakeCryptoConfig());
        when(session.requiresSecureDecoder(any())).thenReturn(true);
        return session;
      }

      @Override
      public @C.CryptoType int getCryptoType(Format format) {
        return C.CRYPTO_TYPE_CUSTOM_BASE;
      }
    };
  }

  private MediaCodecVideoRenderer createAndStartRendererCapturingSetParameters(
      Format format, List<Bundle> capturedParameters) throws Exception {
    MediaCodecAdapter.Factory customAdapterFactory =
        configuration -> {
          MediaCodecAdapter adapter = codecAdapterFactory.createAdapter(configuration);
          return new ForwardingMediaCodecAdapter(adapter) {
            @Override
            public void setParameters(Bundle params) {
              capturedParameters.add(params);
              super.setParameters(params);
            }
          };
        };
    MediaCodecVideoRenderer renderer =
        new MediaCodecVideoRenderer(
            new MediaCodecVideoRenderer.Builder(ApplicationProvider.getApplicationContext())
                .setCodecAdapterFactory(customAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector));
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    renderer.handleMessage(Renderer.MSG_SET_VIDEO_OUTPUT, surface);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            format, ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    enableAndStartRenderer(renderer, format, fakeSampleStream);
    renderAndAdvance(
        renderer,
        fakeClock,
        /* startPositionUs= */ 0,
        /* stopCondition= */ () -> renderer.hasReadStreamToEnd(),
        /* maxIterations= */ 100);
    return renderer;
  }

  private static Format createAv1Format(int bitdepth) {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_AV1)
        .setWidth(1920)
        .setHeight(1080)
        .setColorInfo(
            new ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorRange(C.COLOR_RANGE_LIMITED)
                .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .setLumaBitdepth(bitdepth)
                .setChromaBitdepth(bitdepth)
                .build())
        .build();
  }

  private static byte[] createAv1HagcMetadataObu() {
    return createByteArray(
        // AV1 metadata OBU (0x2A)
        0x2A,
        // OBU size 10 (0x0A)
        0x0A,
        // metadata_type = 4 (0x04)
        0x04,
        // HAGC T.35 header
        0xB5,
        0x00,
        0x90,
        0x00,
        0x01,
        // HAGC payload
        0x0A,
        0x0B,
        0x0C,
        // OBU trailing bits (0x80)
        0x80);
  }

  private FakeSampleStream createFakeSampleStream(
      Format format, List<FakeSampleStream.FakeSampleStreamItem> samples) {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format,
            samples);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    return fakeSampleStream;
  }

  private void enableAndStartRenderer(
      MediaCodecVideoRenderer renderer, Format format, FakeSampleStream sampleStream)
      throws Exception {
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        sampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();
    ShadowLooper.idleMainLooper();
  }

  @CanIgnoreReturnValue
  private long renderAndAdvance(
      MediaCodecVideoRenderer renderer,
      FakeClock clock,
      long startPositionUs,
      Supplier<Boolean> stopCondition,
      int maxIterations)
      throws Exception {
    long positionUs = startPositionUs;
    int renderCount = 0;
    while (!stopCondition.get() && renderCount < maxIterations) {
      clock.advanceTime(10);
      renderer.render(positionUs, msToUs(clock.elapsedRealtime()));
      positionUs += 10_000;
      renderCount++;
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      ShadowLooper.idleMainLooper();
    }
    return positionUs;
  }

  private void renderWithoutAdvancing(
      MediaCodecVideoRenderer renderer,
      FakeClock clock,
      long positionUs,
      Supplier<Boolean> stopCondition,
      int maxIterations)
      throws Exception {
    int renderCount = 0;
    while (!stopCondition.get() && renderCount < maxIterations) {
      renderer.render(positionUs, msToUs(clock.elapsedRealtime()));
      renderCount++;
      codecAdapterFactory.idleQueueingAndCallbackThreads();
      ShadowLooper.idleMainLooper();
    }
  }

  private static final class CapacityLimitingMediaCodecAdapter extends ForwardingMediaCodecAdapter {
    private final int capacity;
    private int pendingBufferCount;

    CapacityLimitingMediaCodecAdapter(MediaCodecAdapter delegate, int capacity) {
      super(delegate);
      this.capacity = capacity;
    }

    @Override
    public int dequeueInputBufferIndex() {
      if (pendingBufferCount >= capacity) {
        return MediaCodec.INFO_TRY_AGAIN_LATER;
      }
      return super.dequeueInputBufferIndex();
    }

    @Override
    public void queueInputBuffer(
        int index, int offset, int size, long presentationTimeUs, int flags) {
      super.queueInputBuffer(index, offset, size, presentationTimeUs, flags);
      pendingBufferCount++;
    }

    @Override
    public void releaseOutputBuffer(int index, boolean render) {
      super.releaseOutputBuffer(index, render);
      pendingBufferCount--;
    }

    @Override
    public void releaseOutputBuffer(int index, long renderTimestampNs) {
      super.releaseOutputBuffer(index, renderTimestampNs);
      pendingBufferCount--;
    }

    @Override
    public void flush() {
      super.flush();
      pendingBufferCount = 0;
    }
  }

  /**
   * A custom MediaCodecAdapter that bypasses 1-in 1-out limitations and allows precise, manual
   * dispatching of output buffers for testing stale frame boundaries.
   */
  private static class StaleFrameTestingMediaCodecAdapter extends ForwardingMediaCodecAdapter {

    private boolean allowFormatChange = false;
    private boolean allowFirstFrameOutput = false;
    private boolean allowStaleFrameOutput = false;
    private int availableInputBufferCount = 4;
    private int inputBufferIndexCounter = 0;
    private final MediaFormat mediaFormat = new MediaFormat();
    private final ByteBuffer buffer = ByteBuffer.allocate(1024);

    private StaleFrameTestingMediaCodecAdapter(MediaCodecAdapter delegate) {
      super(delegate);
      mediaFormat.setInteger(MediaFormat.KEY_WIDTH, 1920);
      mediaFormat.setInteger(MediaFormat.KEY_HEIGHT, 1080);
    }

    @Override
    public <E extends Exception> void useBuffer(ThrowingRunnable<E> runnable) throws E {
      runnable.run();
    }

    @Override
    public int dequeueInputBufferIndex() {
      if (availableInputBufferCount > 0) {
        availableInputBufferCount--;
        return inputBufferIndexCounter++;
      }
      return MediaCodec.INFO_TRY_AGAIN_LATER;
    }

    @Override
    public int dequeueOutputBufferIndex(MediaCodec.BufferInfo bufferInfo) {
      if (allowFormatChange) {
        allowFormatChange = false;
        return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED;
      }
      if (allowFirstFrameOutput) {
        allowFirstFrameOutput = false;
        bufferInfo.set(0, 100, 10_000L, 0);
        return 0;
      }
      if (allowStaleFrameOutput) {
        allowStaleFrameOutput = false;
        bufferInfo.set(0, 100, 30_000L, 0);
        return 0;
      }
      return MediaCodec.INFO_TRY_AGAIN_LATER;
    }

    @Override
    public MediaFormat getOutputFormat() {
      return mediaFormat;
    }

    @Override
    public @Nullable ByteBuffer getInputBuffer(int index) {
      return buffer;
    }

    @Override
    public @Nullable ByteBuffer getOutputBuffer(int index) {
      return buffer;
    }

    @Override
    public void queueInputBuffer(
        int index, int offset, int size, long presentationTimeUs, int flags) {
      // No-op: prevent Robolectric's strict state checks from crashing on fake indices
    }

    @Override
    public void releaseOutputBuffer(int index, boolean render) {
      // No-op
    }

    @Override
    public void releaseOutputBuffer(int index, long renderTimeStampNs) {
      // No-op
    }
  }

  private static final class FakeVideoSink implements VideoSink {

    private final Surface inputSurface;
    private final List<Format> inputStreamFormats = new ArrayList<>();
    private final List<Long> handledFrameTimestampsUs = new ArrayList<>();
    private boolean initialized;
    private int flushCount;

    private FakeVideoSink(Surface inputSurface) {
      this.inputSurface = inputSurface;
    }

    @Override
    public void startRendering() {}

    @Override
    public void stopRendering() {}

    @Override
    public void setListener(Listener listener, Executor executor) {}

    @Override
    public boolean initialize(Format sourceFormat) {
      initialized = true;
      return true;
    }

    @Override
    public boolean isInitialized() {
      return initialized;
    }

    @Override
    public void redraw() {}

    @Override
    public void flush(boolean resetPosition) {
      flushCount++;
    }

    @Override
    public boolean isReady(boolean otherwiseReady) {
      return otherwiseReady;
    }

    @Override
    public void signalEndOfCurrentInputStream() {}

    @Override
    public void signalEndOfInput() {}

    @Override
    public boolean isEnded() {
      return false;
    }

    @Override
    public Surface getInputSurface() {
      return inputSurface;
    }

    @Override
    public void setVideoFrameMetadataListener(
        VideoFrameMetadataListener videoFrameMetadataListener) {}

    @Override
    public void setPlaybackSpeed(float speed) {}

    @Override
    public void setVideoEffects(List<Effect> videoEffects) {}

    @Override
    public void setBufferTimestampAdjustmentUs(long bufferTimestampAdjustmentUs) {}

    @Override
    public void setOutputSurfaceInfo(Surface outputSurface, Size outputResolution) {}

    @Override
    public void clearOutputSurfaceInfo() {}

    @Override
    public void setChangeFrameRateStrategy(int changeFrameRateStrategy) {}

    @Override
    public void onInputStreamChanged(
        @InputType int inputType,
        Format format,
        long startPositionUs,
        @FirstFrameReleaseInstruction int firstFrameReleaseInstruction,
        List<Effect> videoEffects) {
      inputStreamFormats.add(format);
    }

    @Override
    public void allowReleaseFirstFrameBeforeStarted() {}

    @Override
    public boolean handleInputFrame(
        long bufferPresentationTimeUs, VideoFrameHandler videoFrameHandler) {
      checkState(!inputStreamFormats.isEmpty());
      handledFrameTimestampsUs.add(bufferPresentationTimeUs);
      videoFrameHandler.render(/* renderTimestampNs= */ 0);
      return true;
    }

    @Override
    public boolean handleInputBitmap(
        Bitmap inputBitmap, TimestampIterator bufferTimestampIterator) {
      return false;
    }

    @Override
    public void render(long positionUs, long elapsedRealtimeUs) {}

    @Override
    public void join(boolean renderNextFrameImmediately) {}

    @Override
    public void release() {}
  }

  private static final class PassthroughVideoGraphFactory
      implements VideoGraph.Factory, VideoGraph {

    private final Surface inputSurface;
    private final ArrayDeque<Long> outputTimestampsUs = new ArrayDeque<>();
    private boolean emitOutputFrames = true;
    private VideoGraph.@Nullable Listener listener;
    private @Nullable Executor listenerExecutor;

    private PassthroughVideoGraphFactory(Surface inputSurface) {
      this.inputSurface = inputSurface;
    }

    private void queueOutputTimestampsUs(long... timestampsUs) {
      for (long timestampUs : timestampsUs) {
        outputTimestampsUs.addLast(timestampUs);
      }
    }

    private void flushQueuedOutputFrames() {
      while (!outputTimestampsUs.isEmpty()) {
        long timestampUs = outputTimestampsUs.removeFirst();
        checkNotNull(listenerExecutor)
            .execute(() ->
                checkNotNull(listener)
                    .onOutputFrameAvailableForRendering(timestampUs, /* isRedrawnFrame= */ false));
      }
    }

    @Override
    public VideoGraph create(
        Context context,
        ColorInfo outputColorInfo,
        DebugViewProvider debugViewProvider,
        VideoGraph.Listener listener,
        Executor listenerExecutor,
        long initialTimestampOffsetUs,
        boolean renderFramesAutomatically) {
      this.listener = listener;
      this.listenerExecutor = listenerExecutor;
      return this;
    }

    @Override
    public boolean supportsMultipleInputs() {
      return false;
    }

    @Override
    public void initialize() throws VideoFrameProcessingException {}

    @Override
    public void registerInput(int inputIndex) throws VideoFrameProcessingException {}

    @Override
    public void setOutputSurfaceInfo(@Nullable SurfaceInfo outputSurfaceInfo) {}

    @Override
    public void setOnInputSurfaceReadyListener(int inputIndex, Runnable listener) {}

    @Override
    public Surface getInputSurface(int inputIndex) {
      return inputSurface;
    }

    @Override
    public void setOnInputFrameProcessedListener(
        int inputIndex, OnInputFrameProcessedListener listener) {}

    @Override
    public void setCompositionEffects(List<Effect> compositionEffects) {}

    @Override
    public void setCompositorSettings(VideoCompositorSettings videoCompositorSettings) {}

    @Override
    public void registerInputStream(
        int inputIndex, int inputType, Format format, List<Effect> effects, long offsetToAddUs) {}

    @Override
    public int getPendingInputFrameCount(int inputIndex) {
      return 0;
    }

    @Override
    public boolean registerInputFrame(int inputIndex) {
      if (emitOutputFrames && !outputTimestampsUs.isEmpty()) {
        long timestampUs = outputTimestampsUs.removeFirst();
        checkNotNull(listenerExecutor)
            .execute(() ->
                checkNotNull(listener)
                    .onOutputFrameAvailableForRendering(timestampUs, /* isRedrawnFrame= */ false));
      }
      return true;
    }

    @Override
    public boolean queueInputBitmap(
        int inputIndex, Bitmap inputBitmap, TimestampIterator timestampIterator) {
      return false;
    }

    @Override
    public boolean queueInputTexture(int inputIndex, int textureId, long presentationTimeUs) {
      return false;
    }

    @Override
    public void renderOutputFrame(long renderTimeNs) {}

    @Override
    public void redraw() {}

    @Override
    public boolean hasProducedFrameWithTimestampZero() {
      return false;
    }

    @Override
    public void flush() {}

    @Override
    public void signalEndOfInput(int inputIndex) {}

    @Override
    public void release() {}
  }
}
