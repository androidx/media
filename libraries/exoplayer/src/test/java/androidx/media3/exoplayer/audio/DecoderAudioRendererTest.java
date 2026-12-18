/*
 * Copyright (C) 2017 The Android Open Source Project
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

import static androidx.media3.common.C.FORMAT_HANDLED;
import static androidx.media3.exoplayer.RendererCapabilities.ADAPTIVE_NOT_SEAMLESS;
import static androidx.media3.exoplayer.RendererCapabilities.DECODER_SUPPORT_PRIMARY;
import static androidx.media3.exoplayer.RendererCapabilities.TUNNELING_SUPPORTED;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.util.Clock;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoder;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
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

/** Unit test for {@link DecoderAudioRenderer}. */
@RunWith(AndroidJUnit4.class)
public class DecoderAudioRendererTest {

  private static final Format FORMAT =
      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).build();

  private final AtomicReference<AudioSink.Listener> audioSinkListener = new AtomicReference<>();

  @Rule public final MockitoRule mockito = MockitoJUnit.rule();
  @Mock private AudioSink mockAudioSink;
  private DecoderAudioRenderer<FakeDecoder> audioRenderer;

  @Before
  public void setUp() throws Exception {
    doAnswer(invocation -> {
          audioSinkListener.set(invocation.getArgument(0, AudioSink.Listener.class));
          return null;
        })
        .when(mockAudioSink)
        .setListener(any(AudioSink.Listener.class));
    audioRenderer = createAudioRenderer(mockAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
  }

  @Config(sdk = Config.OLDEST_SDK)
  @Test
  public void supportsFormat() {
    assertThat(audioRenderer.supportsFormat(FORMAT))
        .isEqualTo(
            ADAPTIVE_NOT_SEAMLESS | TUNNELING_SUPPORTED | FORMAT_HANDLED | DECODER_SUPPORT_PRIMARY);
  }

  @Test
  public void immediatelyReadEndOfStreamPlaysAudioSinkToEndOfStream() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            FORMAT,
            ImmutableList.of(END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    audioRenderer.setCurrentStreamFinal();
    when(mockAudioSink.isEnded()).thenReturn(true);
    while (!audioRenderer.isEnded()) {
      audioRenderer.render(0, 0);
    }
    verify(mockAudioSink, times(1)).playToEndOfStream();
    audioRenderer.disable();
    audioRenderer.reset();
    verify(mockAudioSink, times(1)).reset();
  }

  @Test
  public void firstSampleOfStreamSignalsDiscontinuityAndSetOutputStreamOffsetToAudioSink()
      throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.isEnded()).thenReturn(true);
    InOrder inOrderAudioSink = inOrder(mockAudioSink);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    audioRenderer.setCurrentStreamFinal();
    while (!audioRenderer.isEnded()) {
      audioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    inOrderAudioSink.verify(mockAudioSink, times(1)).setOutputStreamOffsetUs(0);
    inOrderAudioSink.verify(mockAudioSink, times(1)).handleDiscontinuity();
    inOrderAudioSink.verify(mockAudioSink, times(2)).handleBuffer(any(), anyLong(), anyInt());
  }

  @Test
  public void
      firstSampleOfReplacementStreamSignalsDiscontinuityAndSetOutputStreamOffsetToAudioSink()
          throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.isEnded()).thenReturn(true);
    InOrder inOrderAudioSink = inOrder(mockAudioSink);
    FakeSampleStream fakeSampleStream1 =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            FORMAT,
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
            FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 1_000_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 1_001_000),
                END_OF_STREAM_ITEM));
    fakeSampleStream2.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId = new MediaSource.MediaPeriodId(new Object());
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream1,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        mediaPeriodId);

    while (!audioRenderer.hasReadStreamToEnd()) {
      audioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }
    audioRenderer.replaceStream(
        new Format[] {FORMAT},
        fakeSampleStream2,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        mediaPeriodId);
    audioRenderer.setCurrentStreamFinal();
    while (!audioRenderer.isEnded()) {
      audioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    inOrderAudioSink.verify(mockAudioSink, times(1)).setOutputStreamOffsetUs(0);
    inOrderAudioSink.verify(mockAudioSink, times(1)).handleDiscontinuity();
    inOrderAudioSink.verify(mockAudioSink, times(2)).handleBuffer(any(), anyLong(), anyInt());
    inOrderAudioSink.verify(mockAudioSink, times(1)).handleDiscontinuity();
    inOrderAudioSink.verify(mockAudioSink, times(1)).setOutputStreamOffsetUs(1_000_000);
    inOrderAudioSink.verify(mockAudioSink, times(2)).handleBuffer(any(), anyLong(), anyInt());
  }

  @Test
  public void getDurationToProgressUs_usingAudioTrackBufferDurationUs_returnsCalculatedDuration()
      throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150000 us sample.
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150000), anyInt()))
        .thenReturn(false);
    audioRenderer.start();
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(50_000L);
  }

  @Test
  public void
      getDurationToProgressUs_usingAudioTrackBufferDurationUsAndDoublePlaybackSpeed_returnsCalculatedDuration()
          throws Exception {
    when(mockAudioSink.isEnded()).thenReturn(true);
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    PlaybackParameters playbackParametersWithDoubleSpeed =
        new PlaybackParameters(/* speed= */ 2.0f);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(playbackParametersWithDoubleSpeed);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150000 us sample.
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150000), anyInt()))
        .thenReturn(false);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    audioRenderer.start();
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(25_000L);
  }

  @Test
  public void getDurationToProgressUs_beforeAudioPositionAdvances_returnsDefaultDuration()
      throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    // Represents audio sink buffers being full when trying to write 150000 us sample.
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150000), anyInt()))
        .thenReturn(false);
    audioRenderer.start();
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void
      getDurationToProgressUs_usingAudioTrackBufferDurationUsUnsupported_returnsDefaultDuration()
          throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(C.TIME_UNSET);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150000 us sample.
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150000), anyInt()))
        .thenReturn(false);
    audioRenderer.start();
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void getDurationToProgressUs_writtenFullBufferDurationWhenNotStarted_returnsIdleDuration()
      throws Exception {
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(1_000_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationWhenStarted_returnsDefaultDuration()
          throws Exception {
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being accepted, simulating a sink that isn't full yet.
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    audioRenderer.start();
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationWhenNotStarted_returnsDefaultDuration()
          throws Exception {
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250_000, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being accepted, simulating a sink that isn't full yet.
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationAfterRenderToEndOfStreamAndNotStarted_returnsIdleDuration()
          throws Exception {
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    AtomicBoolean hasCalledPlayToEndOfStream = new AtomicBoolean();
    ForwardingAudioSink forwardingAudioSink =
        new ForwardingAudioSink(mockAudioSink) {
          @Override
          public void playToEndOfStream() throws WriteException {
            super.playToEndOfStream();
            hasCalledPlayToEndOfStream.set(true);
          }
        };
    audioRenderer = createAudioRenderer(forwardingAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    audioRenderer.setCurrentStreamFinal();
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being accepted, simulating a sink that isn't full yet.
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    while (!hasCalledPlayToEndOfStream.get()) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(1_000_000L);
  }

  @Test
  public void
      getDurationToProgressUs_writtenLessThanBufferDurationAfterProcessEndOfStream_returnsCalculatedDuration()
          throws Exception {
    when(mockAudioSink.isEnded()).thenReturn(true);
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.getAudioTrackBufferSizeUs()).thenReturn(100_000L);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    AtomicBoolean hasCalledPlayToEndOfStream = new AtomicBoolean();
    ForwardingAudioSink forwardingAudioSink =
        new ForwardingAudioSink(mockAudioSink) {
          @Override
          public void playToEndOfStream() throws WriteException {
            super.playToEndOfStream();
            hasCalledPlayToEndOfStream.set(true);
          }
        };
    audioRenderer = createAudioRenderer(forwardingAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 250000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    audioRenderer.start();
    audioRenderer.setCurrentStreamFinal();
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    while (!hasCalledPlayToEndOfStream.get()) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 200_000L, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(25_000L);
  }

  @Test
  public void getDurationToProgressUs_afterResetPosition_returnsDefaultDuration() throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    audioRenderer.start();
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    // Simulate a seek through resetPosition which should flush the audio sink.
    audioRenderer.stop();
    audioRenderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void getDurationToProgressUs_afterDisable_returnsDefaultDuration() throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.getPlaybackParameters()).thenReturn(PlaybackParameters.DEFAULT);
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    CountDownLatch latchDecode = new CountDownLatch(4);
    ForwardingAudioSinkWithCountdownLatch countdownLatchAudioSink =
        new ForwardingAudioSinkWithCountdownLatch(mockAudioSink, latchDecode);
    audioRenderer = createAudioRenderer(countdownLatchAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            /* initialFormat= */ FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 50_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 150_000, C.BUFFER_FLAG_KEY_FRAME),
                oneByteSample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 50_000), anyInt()))
        .thenAnswer(invocation -> {
          audioSinkListener.get().onPositionAdvancing(0);
          return true;
        });
    // Represents audio sink buffers being full when trying to write 150_000 us sample.
    when(mockAudioSink.handleBuffer(
            any(), longThat(presentationTimeUs -> presentationTimeUs == 150_000), anyInt()))
        .thenReturn(false);
    audioRenderer.start();
    while (latchDecode.getCount() != 0) {
      audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);
    }
    audioRenderer.render(/* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    // Simulate a seek through resetPosition which should flush the audio sink.
    audioRenderer.stop();
    audioRenderer.disable();
    long durationToProgressUs =
        audioRenderer.getDurationToProgressUs(
            /* positionUs= */ 0, SystemClock.elapsedRealtime() * 1000);

    assertThat(durationToProgressUs).isEqualTo(10_000L);
  }

  @Test
  public void maybeInitDecoder_setsCallbackOnDecoder() throws Exception {
    AtomicReference<Decoder.Callback> callbackReference = new AtomicReference<>();
    AtomicReference<Executor> executorReference = new AtomicReference<>();

    DecoderAudioRenderer<Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>>
        testRenderer =
            new DecoderAudioRenderer<
                Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>>(
                null, null, mockAudioSink) {
              @Override
              public String getName() {
                return "TestAudioRenderer";
              }

              @Override
              protected @C.FormatSupport int supportsFormatInternal(Format format) {
                return FORMAT_HANDLED;
              }

              @Override
              protected Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>
                  createDecoder(Format format, @Nullable CryptoConfig cryptoConfig) {
                return new Decoder<
                    DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>() {
                  @Override
                  public void setCallback(Decoder.Callback callback, Executor executor) {
                    callbackReference.set(callback);
                    executorReference.set(executor);
                  }

                  @Override
                  public String getName() {
                    return "TestDecoder";
                  }

                  @Override
                  public void setOutputStartTimeUs(long outputStartTimeUs) {}

                  @Override
                  public DecoderInputBuffer dequeueInputBuffer() throws DecoderException {
                    return null;
                  }

                  @Override
                  public void queueInputBuffer(DecoderInputBuffer inputBuffer)
                      throws DecoderException {}

                  @Override
                  public SimpleDecoderOutputBuffer dequeueOutputBuffer() throws DecoderException {
                    return null;
                  }

                  @Override
                  public void flush() {}

                  @Override
                  public void release() {}
                };
              }

              @Override
              protected Format getOutputFormat(
                  Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>
                      decoder) {
                return FORMAT;
              }
            };
    testRenderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);

    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            FORMAT,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    testRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));

    testRenderer.render(0, 0);

    assertThat(callbackReference.get()).isNotNull();
    assertThat(executorReference.get()).isNotNull();
  }

  private static DecoderAudioRenderer<FakeDecoder> createAudioRenderer(AudioSink audioSink) {
    return new DecoderAudioRenderer<FakeDecoder>(null, null, audioSink) {
      @Override
      public String getName() {
        return "TestAudioRenderer";
      }

      @Override
      protected @C.FormatSupport int supportsFormatInternal(Format format) {
        return FORMAT_HANDLED;
      }

      @Override
      protected FakeDecoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig) {
        return new FakeDecoder();
      }

      @Override
      protected Format getOutputFormat(FakeDecoder decoder) {
        return FORMAT;
      }
    };
  }

  @Test
  public void isReady_withoutPreviousReadyState_returnsFalse() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    when(mockAudioSink.hasPendingData()).thenReturn(false);

    assertThat(audioRenderer.isReady()).isFalse();
  }

  @Test
  public void isReady_duringTransientUnderrun_returnsTrueForGracePeriodDuration() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    assertThat(audioRenderer.isReady()).isTrue();

    // 2. Transition to dry (underrun) state
    when(mockAudioSink.hasPendingData()).thenReturn(false);

    // First call to isReady in underrun triggers the grace period
    assertThat(audioRenderer.isReady()).isTrue();

    // Advance clock, still within grace period (< 100ms)
    fakeClock.advanceTime(99);
    assertThat(audioRenderer.isReady()).isTrue();
  }

  @Test
  public void isReady_persistentUnderrun_returnsFalseAfterGracePeriodDuration() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    assertThat(audioRenderer.isReady()).isTrue();

    // 2. Transition to dry (underrun) state
    when(mockAudioSink.hasPendingData()).thenReturn(false);

    // First call triggers grace period
    assertThat(audioRenderer.isReady()).isTrue();

    // Advance clock past the grace period (>= 100ms)
    fakeClock.advanceTime(100);
    assertThat(audioRenderer.isReady()).isFalse();
  }

  @Test
  public void isReady_onPositionReset_resetsGracePeriodState() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    assertThat(audioRenderer.isReady()).isTrue();

    // 2. Perform position reset
    audioRenderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);

    // 3. Transition to dry state
    when(mockAudioSink.hasPendingData()).thenReturn(false);

    // Should return false immediately (no grace period) because grace period state was reset
    assertThat(audioRenderer.isReady()).isFalse();
  }

  @Test
  public void isReady_onStopped_resetsGracePeriodState() throws Exception {
    FakeClock fakeClock = new FakeClock(/* initialTimeMs= */ 100, /* isAutoAdvancing= */ false);
    setupRendererWithFakeClock(fakeClock);
    enableAndStartRenderer();

    // 1. Transition to ready state
    when(mockAudioSink.hasPendingData()).thenReturn(true);
    assertThat(audioRenderer.isReady()).isTrue();

    // 2. Stop and start renderer
    audioRenderer.stop();
    audioRenderer.start();

    // 3. Transition to dry state
    when(mockAudioSink.hasPendingData()).thenReturn(false);

    // Should return false immediately (no grace period) because grace period state was reset
    assertThat(audioRenderer.isReady()).isFalse();
  }

  @Test
  public void render_decodedFromCompressedFormat_setsOriginalMimeTypeOnAudioSinkConfig()
      throws Exception {
    Format opusFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).build();
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.isEnded()).thenReturn(true);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            opusFormat,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {opusFormat},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    audioRenderer.setCurrentStreamFinal();

    while (!audioRenderer.isEnded()) {
      audioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(mockAudioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().originalMimeType).isEqualTo(MimeTypes.AUDIO_OPUS);
  }

  @Test
  public void render_rawPcmFormat_doesNotSetOriginalMimeTypeOnAudioSinkConfig() throws Exception {
    when(mockAudioSink.handleBuffer(any(), anyLong(), anyInt())).thenReturn(true);
    when(mockAudioSink.isEnded()).thenReturn(true);
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            FORMAT,
            ImmutableList.of(
                oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    audioRenderer.setCurrentStreamFinal();

    while (!audioRenderer.isEnded()) {
      audioRenderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    }

    ArgumentCaptor<AudioSink.AudioSinkConfig> configCaptor =
        ArgumentCaptor.forClass(AudioSink.AudioSinkConfig.class);
    verify(mockAudioSink).configure(configCaptor.capture());
    assertThat(configCaptor.getValue().originalMimeType).isNull();
  }

  @Test
  public void handleMessage_queryAudibleOutputWithAudibleSink_reportsTrue() throws Exception {
    DecoderAudioRenderer<FakeDecoder> renderer =
        createAudioRenderer(
            new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).build());
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    AtomicReference<@Nullable Boolean> reportedValue = new AtomicReference<>();

    renderer.handleMessage(
        Renderer.MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT, (Consumer<Boolean>) reportedValue::set);
    renderer.release();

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
    DecoderAudioRenderer<FakeDecoder> renderer = createAudioRenderer(nonAudibleSink);
    renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
    AtomicReference<@Nullable Boolean> reportedValue = new AtomicReference<>();

    renderer.handleMessage(
        Renderer.MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT, (Consumer<Boolean>) reportedValue::set);
    renderer.release();

    assertThat(reportedValue.get()).isFalse();
  }

  private void setupRendererWithFakeClock(FakeClock fakeClock) {
    audioRenderer = createAudioRenderer(mockAudioSink);
    audioRenderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
  }

  private void enableAndStartRenderer() throws Exception {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            FORMAT,
            ImmutableList.of(oneByteSample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME)));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    audioRenderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ false,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    audioRenderer.start();
  }

  private static final class FakeDecoder
      extends SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException> {

    public FakeDecoder() {
      super(new DecoderInputBuffer[1], new SimpleDecoderOutputBuffer[1]);
    }

    @Override
    public String getName() {
      return "FakeDecoder";
    }

    @Override
    protected DecoderInputBuffer createInputBuffer() {
      return new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT);
    }

    @Override
    protected SimpleDecoderOutputBuffer createOutputBuffer() {
      return new SimpleDecoderOutputBuffer(this::releaseOutputBuffer);
    }

    @Override
    protected DecoderException createUnexpectedDecodeException(Throwable error) {
      return new DecoderException("Unexpected decode error", error);
    }

    @Override
    protected DecoderException decode(
        DecoderInputBuffer inputBuffer, SimpleDecoderOutputBuffer outputBuffer, boolean reset) {
      if (inputBuffer.isEndOfStream()) {
        outputBuffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM);
      }
      return null;
    }
  }

  private static final class ForwardingAudioSinkWithCountdownLatch extends ForwardingAudioSink {

    private final CountDownLatch latchDecode;

    public ForwardingAudioSinkWithCountdownLatch(AudioSink audioSink, CountDownLatch latchDecode) {
      super(audioSink);
      this.latchDecode = latchDecode;
    }

    @Override
    public boolean handleBuffer(
        ByteBuffer buffer, long presentationTimeUs, int encodedAccessUnitCount)
        throws InitializationException, WriteException {
      if (latchDecode.getCount() > 0) {
        latchDecode.countDown();
      }
      return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount);
    }
  }
}
