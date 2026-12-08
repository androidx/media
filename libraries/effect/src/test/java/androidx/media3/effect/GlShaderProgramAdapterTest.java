/*
 * Copyright 2026 The Android Open Source Project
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
package androidx.media3.effect;

import static androidx.media3.common.C.INDEX_UNSET;
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_FRAME_DISCONTINUITY_NUMBER;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;

import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import androidx.media3.common.C.ColorTransfer;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link GlShaderProgramAdapter}. */
@RunWith(AndroidJUnit4.class)
public class GlShaderProgramAdapterTest {

  private static final FakeGlObjectsProvider FAKE_GL_OBJECTS_PROVIDER = new FakeGlObjectsProvider();
  private static final int TEXTURE_SIZE = 16;

  private ArrayDeque<Runnable> glExecutorTasks;
  private Executor glExecutor;
  private GlShaderProgramAdapter glShaderProgramAdapter;
  private FakeGlShaderProgram fakeGlShaderProgram;
  private FakeGlTextureFrameConsumer downstreamConsumer;
  private AtomicReference<VideoFrameProcessingException> errorReference;

  @Before
  public void setUp() {
    glExecutorTasks = new ArrayDeque<>();
    glExecutor = glExecutorTasks::add;
    fakeGlShaderProgram = new FakeGlShaderProgram();
    downstreamConsumer = new FakeGlTextureFrameConsumer();
    errorReference = new AtomicReference<>();

    glShaderProgramAdapter =
        new GlShaderProgramAdapter(
            fakeGlShaderProgram,
            FAKE_GL_OBJECTS_PROVIDER,
            glExecutor,
            /* outputColorInfo= */ ColorInfo.SDR_BT709_LIMITED,
            /* errorConsumerExecutor= */ directExecutor(),
            errorReference::set);
    glShaderProgramAdapter.setOutput(downstreamConsumer);
  }

  @After
  public void tearDown() throws Exception {
    glShaderProgramAdapter.close();
  }

  @Test
  public void queue_withCapacity_queuesToShaderProgramAndReturnsTrue() throws Exception {
    AtomicBoolean frameReleased = new AtomicBoolean();
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, frameReleased);

    // Fake shader program starts with capacity of 1 when setInputListener is called.
    boolean queued = glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {});

    assertThat(queued).isTrue();
    assertThat(fakeGlShaderProgram.queuedFrames).hasSize(1);
    assertThat(fakeGlShaderProgram.queuedFrames.get(0).textureInfo.texId).isEqualTo(1);
    assertThat(fakeGlShaderProgram.queuedFrames.get(0).presentationTimeUs).isEqualTo(1000L);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_withoutCapacity_returnsFalseAndRegistersWakeupListener() throws Exception {
    ArrayDeque<Runnable> queuedWakeupTasks = new ArrayDeque<>();
    Executor testExecutor = queuedWakeupTasks::add;
    AtomicBoolean frame1Released = new AtomicBoolean();
    GlTextureFrame inputFrame1 =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, frame1Released);
    AtomicBoolean frame2Released = new AtomicBoolean();
    GlTextureFrame inputFrame2 =
        createTestFrame(/* texId= */ 2, /* timestampUs= */ 2000L, frame2Released);

    AtomicBoolean wakeupCalled = new AtomicBoolean();

    // First frame consumes the single capacity.
    assertThat(glShaderProgramAdapter.queue(inputFrame1, testExecutor, () -> {})).isTrue();
    // Second frame should fail to queue.
    assertThat(
            glShaderProgramAdapter.queue(inputFrame2, testExecutor, () -> wakeupCalled.set(true)))
        .isFalse();

    assertThat(fakeGlShaderProgram.queuedFrames).hasSize(1);

    // Signal that a frame is processed to trigger the wakeup listener.
    glShaderProgramAdapter.onInputFrameProcessed(inputFrame1.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();

    // The wakeup task is now queued. Execute it manually.
    assertThat(queuedWakeupTasks).hasSize(1);
    queuedWakeupTasks.remove().run();

    assertThat(wakeupCalled.get()).isTrue();
    assertThat(frame1Released.get()).isTrue();
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_whenShaderSignalsReadySynchronously_acceptsWithoutWakeup() throws Exception {
    ArrayDeque<Runnable> queuedWakeupTasks = new ArrayDeque<>();
    Executor testExecutor = queuedWakeupTasks::add;
    FakeGlShaderProgram shaderProgram =
        new FakeGlShaderProgram() {
          @Override
          public void queueInputFrame(
              GlObjectsProvider glObjectsProvider,
              GlTextureInfo inputTexture,
              long presentationTimeUs) {
            super.queueInputFrame(glObjectsProvider, inputTexture, presentationTimeUs);
            inputListener.onInputFrameProcessed(inputTexture);
            inputListener.onReadyToAcceptInputFrame();
          }
        };
    GlShaderProgramAdapter adapter =
        new GlShaderProgramAdapter(
            shaderProgram,
            FAKE_GL_OBJECTS_PROVIDER,
            glExecutor,
            /* outputColorInfo= */ ColorInfo.SDR_BT709_LIMITED,
            /* errorConsumerExecutor= */ directExecutor(),
            errorReference::set);
    adapter.setOutput(downstreamConsumer);
    GlTextureFrame inputFrame1 =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, new AtomicBoolean());
    GlTextureFrame inputFrame2 =
        createTestFrame(/* texId= */ 2, /* timestampUs= */ 2000L, new AtomicBoolean());
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    try {
      boolean firstQueued = adapter.queue(inputFrame1, testExecutor, () -> wakeupCalled.set(true));
      boolean secondQueued = adapter.queue(inputFrame2, testExecutor, () -> wakeupCalled.set(true));

      assertThat(firstQueued).isTrue();
      assertThat(secondQueued).isTrue();
      assertThat(shaderProgram.queuedFrames).hasSize(2);
      assertThat(glExecutorTasks).isEmpty();
      assertThat(queuedWakeupTasks).isEmpty();
      assertThat(wakeupCalled.get()).isFalse();
      assertThat(errorReference.get()).isNull();
    } finally {
      adapter.close();
    }
  }

  @Test
  public void onOutputFrameAvailable_whenDownstreamHasCapacity_forwardsCorrectFormat()
      throws Exception {
    AtomicBoolean frameReleased = new AtomicBoolean();
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, frameReleased);
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    int outputSize = TEXTURE_SIZE * 4;
    GlTextureInfo outputTexture =
        new GlTextureInfo(
            /* texId= */ 101,
            /* fboId= */ -1,
            /* rboId= */ -1,
            /* width= */ outputSize,
            /* height= */ outputSize);

    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, /* presentationTimeUs= */ 1000L);

    assertThat(downstreamConsumer.queuedFrames).hasSize(1);
    GlTextureFrame forwardedFrame = downstreamConsumer.queuedFrames.get(0);
    assertThat(forwardedFrame.glTextureInfo).isEqualTo(outputTexture);
    assertThat(forwardedFrame.presentationTimeUs).isEqualTo(1000L);

    assertThat(forwardedFrame.format.width).isEqualTo(outputSize);
    assertThat(forwardedFrame.format.height).isEqualTo(outputSize);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void onOutputFrameAvailable_withConfiguredOutputColorInfo_updatesFormatColorInfo()
      throws Exception {
    GlShaderProgramAdapter adapter =
        new GlShaderProgramAdapter(
            fakeGlShaderProgram,
            FAKE_GL_OBJECTS_PROVIDER,
            glExecutor,
            /* outputColorInfo= */ DefaultGlFrameProcessor.BT2020_HLG,
            /* errorConsumerExecutor= */ directExecutor(),
            errorReference::set);
    adapter.setOutput(downstreamConsumer);
    Format inputFormat =
        new Format.Builder()
            .setWidth(TEXTURE_SIZE)
            .setHeight(TEXTURE_SIZE)
            .setColorInfo(DefaultGlFrameProcessor.BT709_SRGB)
            .build();
    GlTextureFrame inputFrame =
        createTestFrameWithFormat(
            /* texId= */ 1,
            /* timestampUs= */ 1000L,
            /* format= */ inputFormat,
            /* released= */ new AtomicBoolean());

    assertThat(
            adapter.queue(
                inputFrame, /* listenerExecutor= */ task -> {}, /* wakeupListener= */ () -> {}))
        .isTrue();
    adapter.onOutputFrameAvailable(
        new GlTextureInfo(
            /* texId= */ 101,
            /* fboId= */ INDEX_UNSET,
            /* rboId= */ INDEX_UNSET,
            /* width= */ TEXTURE_SIZE,
            /* height= */ TEXTURE_SIZE),
        /* presentationTimeUs= */ 1000L);

    assertThat(downstreamConsumer.queuedFrames).hasSize(1);
    assertThat(downstreamConsumer.queuedFrames.get(0).format.colorInfo)
        .isEqualTo(DefaultGlFrameProcessor.BT2020_HLG);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void onOutputFrameAvailable_whenDownstreamNoCapacity_queuesPendingAndForwardsOnWakeup()
      throws Exception {
    AtomicBoolean frameReleased = new AtomicBoolean();
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, frameReleased);
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    // Force the downstream capacity to block queueing
    downstreamConsumer.setCapacity(0);
    int outputSize = TEXTURE_SIZE * 4;
    GlTextureInfo outputTexture =
        new GlTextureInfo(
            /* texId= */ 101,
            /* fboId= */ -1,
            /* rboId= */ -1,
            /* width= */ outputSize,
            /* height= */ outputSize);
    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, 1000L);

    assertThat(downstreamConsumer.queuedFrames).isEmpty();

    // Sets a new capacity and this triggers onWakeupListener.
    downstreamConsumer.setCapacity(1);

    assertThat(downstreamConsumer.queuedFrames).hasSize(1);
    GlTextureFrame queuedFrame = downstreamConsumer.queuedFrames.get(0);
    assertThat(queuedFrame.glTextureInfo).isEqualTo(outputTexture);
    assertThat(queuedFrame.presentationTimeUs).isEqualTo(1000L);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void onCurrentOutputStreamEnded_withPendingFrame_onlySignalsEosOnce() throws Exception {
    AtomicBoolean frameReleased = new AtomicBoolean();
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, frameReleased);
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    // Force the downstream capacity to block queueing
    downstreamConsumer.setCapacity(0);
    GlTextureInfo outputTexture =
        new GlTextureInfo(
            /* texId= */ 101,
            /* fboId= */ -1,
            /* rboId= */ -1,
            /* width= */ 100,
            /* height= */ 100);
    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, 1000L);

    // Call onCurrentOutputStreamEnded while there is a pending frame, EOS shouldn't be signaled yet
    glShaderProgramAdapter.signalEndOfStream();

    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(0);

    // Make capacity available, the queued frame and EOS should now be processed.
    downstreamConsumer.setCapacity(1);

    assertThat(downstreamConsumer.queuedFrames).hasSize(1);
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void onCurrentOutputStreamEnded_signalsEndOfStreamToDownstream() {
    glShaderProgramAdapter.signalEndOfStream();
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void signalEndOfStream_signalsEndOfInputStreamToShaderProgram() {
    glShaderProgramAdapter.signalEndOfStream();
    assertThat(fakeGlShaderProgram.eosSignalsReceived).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void shaderProgramError_propagatedToErrorConsumer() {
    VideoFrameProcessingException exception = new VideoFrameProcessingException("test error");
    fakeGlShaderProgram.forceException(exception);
    assertThat(errorReference.get()).isEqualTo(exception);
  }

  @Test
  public void close_releasesInFlightAndPendingOutputFrames() throws Exception {
    AtomicBoolean inputFrameReleased = new AtomicBoolean();
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, inputFrameReleased);
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    // Force downstream capacity to 0 so output frame becomes pending in glshaderProgramAdapter.
    downstreamConsumer.setCapacity(0);
    int outputSize = TEXTURE_SIZE * 4;
    GlTextureInfo outputTexture =
        new GlTextureInfo(
            /* texId= */ 101,
            /* fboId= */ -1,
            /* rboId= */ -1,
            /* width= */ outputSize,
            /* height= */ outputSize);
    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, /* presentationTimeUs= */ 1000L);

    assertThat(inputFrameReleased.get()).isFalse();
    assertThat(fakeGlShaderProgram.releasedFrames).isEmpty();

    glShaderProgramAdapter.close();

    assertThat(inputFrameReleased.get()).isTrue();
    assertThat(fakeGlShaderProgram.releasedFrames).containsExactly(outputTexture);
  }

  @Test
  public void close_withPendingPassthroughOutputFrame_releasesInputFrameOnce() throws Exception {
    GlShaderProgramAdapter adapter =
        new GlShaderProgramAdapter(
            new PassthroughShaderProgram(),
            FAKE_GL_OBJECTS_PROVIDER,
            glExecutor,
            /* outputColorInfo= */ ColorInfo.SDR_BT709_LIMITED,
            /* errorConsumerExecutor= */ directExecutor(),
            errorReference::set);
    adapter.setOutput(downstreamConsumer);
    // Force downstream capacity to 0 so the passthrough output frame stays pending until close().
    downstreamConsumer.setCapacity(0);
    AtomicInteger releaseCount = new AtomicInteger();
    GlTextureFrame inputFrame =
        new GlTextureFrame.Builder(
                new GlTextureInfo(
                    /* texId= */ 1,
                    /* fboId= */ INDEX_UNSET,
                    /* rboId= */ INDEX_UNSET,
                    /* width= */ TEXTURE_SIZE,
                    /* height= */ TEXTURE_SIZE),
                /* releaseTextureExecutor= */ directExecutor(),
                /* releaseTextureCallback= */ unused -> releaseCount.incrementAndGet())
            .setPresentationTimeUs(/* presentationTimeUs= */ 1000L)
            .setFormat(new Format.Builder().setWidth(TEXTURE_SIZE).setHeight(TEXTURE_SIZE).build())
            .build();
    assertThat(
            adapter.queue(
                inputFrame, /* listenerExecutor= */ task -> {}, /* wakeupListener= */ () -> {}))
        .isTrue();
    assertThat(releaseCount.get()).isEqualTo(0);

    // Pending output frames must be released before onClose() clears inFlightFrames, because
    // PassthroughShaderProgram.releaseOutputFrame() synchronously calls onInputFrameProcessed().
    adapter.close();

    assertThat(releaseCount.get()).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void setOutput_whenFramesAreInFlight_throwsIllegalStateException() throws Exception {
    AtomicBoolean frameReleased = new AtomicBoolean();
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, frameReleased);
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    FakeGlTextureFrameConsumer newDownstreamConsumer = new FakeGlTextureFrameConsumer();

    assertThrows(
        IllegalStateException.class, () -> glShaderProgramAdapter.setOutput(newDownstreamConsumer));
  }

  @Test
  public void onOutputFrameAvailable_whenDownstreamThrowsException_propagatesToErrorConsumer()
      throws Exception {
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, new AtomicBoolean());
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    VideoFrameProcessingException exception = new VideoFrameProcessingException("downstream error");
    downstreamConsumer.setExceptionToThrowOnQueue(exception);

    GlTextureInfo outputTexture =
        new GlTextureInfo(/* texId= */ 101, -1, -1, TEXTURE_SIZE, TEXTURE_SIZE);

    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, /* presentationTimeUs= */ 1000L);

    assertThat(errorReference.get()).isEqualTo(exception);
  }

  @Test
  public void queueDownstream_whenDownstreamThrowsException_propagatesToErrorConsumer()
      throws Exception {
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, new AtomicBoolean());
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    // Force output frames become pending in glShaderProgramAdapter.
    downstreamConsumer.setCapacity(0);

    GlTextureInfo outputTexture =
        new GlTextureInfo(/* texId= */ 101, -1, -1, TEXTURE_SIZE, TEXTURE_SIZE);
    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, /* presentationTimeUs= */ 1000L);

    VideoFrameProcessingException exception =
        new VideoFrameProcessingException("downstream error on wakeup");
    downstreamConsumer.setExceptionToThrowOnQueue(exception);

    // Restore capacity, which triggers onWakeupListener
    downstreamConsumer.setCapacity(1);

    assertThat(errorReference.get()).isEqualTo(exception);
  }

  @Test
  public void queue_withHigherDiscontinuityNumber_triggersFlush() throws Exception {
    Executor testExecutor = task -> {};
    GlTextureFrame frame1 =
        createTestFrameWithDiscontinuityNumber(
            /* texId= */ 1,
            /* timestampUs= */ 1000L,
            /* discontinuityNumber= */ 0,
            /* released= */ null);
    assertThat(glShaderProgramAdapter.queue(frame1, testExecutor, () -> {})).isTrue();

    // Reset flush flag, as transitioning from C.INDEX_UNSET to 0 already triggered the initial
    // flush.
    fakeGlShaderProgram.flushed = false;

    GlTextureFrame frame2 =
        createTestFrameWithDiscontinuityNumber(
            /* texId= */ 2,
            /* timestampUs= */ 2000L,
            /* discontinuityNumber= */ 1,
            /* released= */ null);

    // Queuing frame2 with higher discontinuity number (1 > 0) triggers a flush.
    assertThat(glShaderProgramAdapter.queue(frame2, testExecutor, () -> {})).isTrue();

    assertThat(fakeGlShaderProgram.flushed).isTrue();
  }

  @Test
  public void queue_afterDiscontinuityNumberIncrement_propagatesNewFormatCorrectly()
      throws Exception {
    Executor testExecutor = task -> {};
    AtomicBoolean frame1Released = new AtomicBoolean();
    Format format1 =
        new Format.Builder()
            .setWidth(TEXTURE_SIZE)
            .setHeight(TEXTURE_SIZE)
            .setColorInfo(ColorInfo.SRGB_BT709_FULL)
            .build();
    GlTextureFrame frame1 =
        new GlTextureFrame.Builder(
                new GlTextureInfo(
                    /* texId= */ 1, /* fboId= */ -1, /* rboId= */ -1, TEXTURE_SIZE, TEXTURE_SIZE),
                directExecutor(),
                textureInfo -> frame1Released.set(true))
            .setPresentationTimeUs(1000L)
            .setFormat(format1)
            .setMetadata(ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 0))
            .build();
    assertThat(glShaderProgramAdapter.queue(frame1, testExecutor, () -> {})).isTrue();

    // Seek occurs, queueing a new frame with higher discontinuity number and new dimensions/format.
    int newWidth = TEXTURE_SIZE * 2;
    int newHeight = TEXTURE_SIZE * 2;
    Format format2 =
        new Format.Builder()
            .setWidth(newWidth)
            .setHeight(newHeight)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    AtomicBoolean frame2Released = new AtomicBoolean();
    GlTextureFrame frame2 =
        new GlTextureFrame.Builder(
                new GlTextureInfo(
                    /* texId= */ 2, /* fboId= */ -1, /* rboId= */ -1, newWidth, newHeight),
                directExecutor(),
                textureInfo -> frame2Released.set(true))
            .setPresentationTimeUs(2000L)
            .setFormat(format2)
            .setMetadata(ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 1))
            .build();
    assertThat(glShaderProgramAdapter.queue(frame2, testExecutor, () -> {})).isTrue();

    // New output frame becomes available.
    int outputWidth = newWidth * 2;
    int outputHeight = newHeight * 2;
    GlTextureInfo outputTexture =
        new GlTextureInfo(
            /* texId= */ 102,
            /* fboId= */ -1,
            /* rboId= */ -1,
            /* width= */ outputWidth,
            /* height= */ outputHeight);
    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, /* presentationTimeUs= */ 2000L);

    // Verify that the format forwarded downstream is based on the new format format2.
    assertThat(downstreamConsumer.queuedFrames).hasSize(1);
    GlTextureFrame forwardedFrame = downstreamConsumer.queuedFrames.get(0);
    assertThat(forwardedFrame.glTextureInfo).isEqualTo(outputTexture);
    assertThat(forwardedFrame.presentationTimeUs).isEqualTo(2000L);
    assertThat(forwardedFrame.format.width).isEqualTo(outputWidth);
    assertThat(forwardedFrame.format.height).isEqualTo(outputHeight);
    assertThat(forwardedFrame.format.colorInfo).isEqualTo(ColorInfo.SDR_BT709_LIMITED);
  }

  @Test
  public void queue_withHigherDiscontinuityNumber_releasesInFlightFrames() throws Exception {
    Executor testExecutor = task -> {};
    AtomicBoolean frame1Released = new AtomicBoolean();
    GlTextureFrame frame1 =
        createTestFrameWithDiscontinuityNumber(
            /* texId= */ 1, /* timestampUs= */ 1000L, /* discontinuityNumber= */ 0, frame1Released);
    assertThat(glShaderProgramAdapter.queue(frame1, testExecutor, () -> {})).isTrue();
    assertThat(frame1Released.get()).isFalse();

    AtomicBoolean frame2Released = new AtomicBoolean();
    GlTextureFrame frame2 =
        createTestFrameWithDiscontinuityNumber(
            /* texId= */ 2, /* timestampUs= */ 2000L, /* discontinuityNumber= */ 1, frame2Released);

    // Queuing frame2 with higher discontinuity number triggers a flush, which should release
    // frame1.
    assertThat(glShaderProgramAdapter.queue(frame2, testExecutor, () -> {})).isTrue();

    assertThat(frame1Released.get()).isTrue();
    assertThat(frame2Released.get()).isFalse();
  }

  @Test
  public void queue_withDifferentFormat_signalsEosRejectsFrameAndWakesUp() throws Exception {
    ArrayDeque<Runnable> queuedWakeupTasks = new ArrayDeque<>();
    Executor testExecutor = queuedWakeupTasks::add;
    Format formatA = new Format.Builder().setWidth(100).setHeight(100).build();
    Format formatB = new Format.Builder().setWidth(200).setHeight(200).build();
    AtomicBoolean frame1Released = new AtomicBoolean();
    GlTextureFrame inputFrame1 =
        createTestFrameWithFormat(
            /* texId= */ 1, /* timestampUs= */ 1000L, formatA, frame1Released);
    AtomicBoolean frame2Released = new AtomicBoolean();
    GlTextureFrame inputFrame2 =
        createTestFrameWithFormat(
            /* texId= */ 2, /* timestampUs= */ 2000L, formatB, frame2Released);
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    assertThat(glShaderProgramAdapter.queue(inputFrame1, testExecutor, () -> {})).isTrue();
    assertThat(
            glShaderProgramAdapter.queue(inputFrame2, testExecutor, () -> wakeupCalled.set(true)))
        .isFalse();

    assertThat(fakeGlShaderProgram.eosSignalsReceived).isEqualTo(1);
    assertThat(queuedWakeupTasks).isEmpty();
    drainGlExecutor();

    assertThat(queuedWakeupTasks).hasSize(1);
    queuedWakeupTasks.remove().run();

    assertThat(wakeupCalled.get()).isTrue();
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void onOutputFrameAvailable_calledMultipleTimes_repeatsSameOutputFrame() throws Exception {
    GlTextureFrame inputFrame =
        createTestFrame(/* texId= */ 1, /* timestampUs= */ 1000L, new AtomicBoolean());
    assertThat(glShaderProgramAdapter.queue(inputFrame, task -> {}, () -> {})).isTrue();

    int outputSize = 64;
    GlTextureInfo outputTexture =
        new GlTextureInfo(/* texId= */ 101, -1, -1, outputSize, outputSize);

    // Increase the downstream consumer's capacity to accept both frames.
    downstreamConsumer.setCapacity(2);

    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, /* presentationTimeUs= */ 1000L);
    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, /* presentationTimeUs= */ 2000L);

    assertThat(downstreamConsumer.queuedFrames).hasSize(2);
    assertThat(downstreamConsumer.queuedFrames.get(0).presentationTimeUs).isEqualTo(1000L);
    assertThat(downstreamConsumer.queuedFrames.get(0).format.width).isEqualTo(outputSize);
    assertThat(downstreamConsumer.queuedFrames.get(1).presentationTimeUs).isEqualTo(2000L);
    assertThat(downstreamConsumer.queuedFrames.get(1).format.width).isEqualTo(outputSize);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void onCurrentOutputStreamEnded_withDroppedFrames_completesWithoutError()
      throws Exception {
    Executor testExecutor = task -> {};
    Format format = new Format.Builder().setWidth(100).setHeight(100).build();
    AtomicBoolean frame1Released = new AtomicBoolean();
    AtomicBoolean frame2Released = new AtomicBoolean();

    GlTextureFrame inputFrame1 = createTestFrameWithFormat(1, 1000L, format, frame1Released);
    GlTextureFrame inputFrame2 = createTestFrameWithFormat(2, 2000L, format, frame2Released);

    assertThat(glShaderProgramAdapter.queue(inputFrame1, testExecutor, () -> {})).isTrue();

    glShaderProgramAdapter.onInputFrameProcessed(inputFrame1.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();

    assertThat(glShaderProgramAdapter.queue(inputFrame2, testExecutor, () -> {})).isTrue();

    // Simulates the shader program dropping a frame and outputting just one frame.
    int outputSize = 50;
    GlTextureInfo outputTexture =
        new GlTextureInfo(/* texId= */ 101, -1, -1, outputSize, outputSize);
    glShaderProgramAdapter.onOutputFrameAvailable(outputTexture, 1000L);
    glShaderProgramAdapter.onInputFrameProcessed(inputFrame2.glTextureInfo);

    glShaderProgramAdapter.signalEndOfStream();

    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(1);
    assertThat(downstreamConsumer.queuedFrames).hasSize(1);
    assertThat(downstreamConsumer.queuedFrames.get(0).presentationTimeUs).isEqualTo(1000L);
    assertThat(frame1Released.get()).isTrue();
    assertThat(frame2Released.get()).isTrue();
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_afterStreamEnded_acceptsNewFormat() throws Exception {
    ArrayDeque<Runnable> queuedWakeupTasks = new ArrayDeque<>();
    Executor testExecutor = queuedWakeupTasks::add;
    Format formatA = new Format.Builder().setWidth(100).setHeight(100).build();
    Format formatB = new Format.Builder().setWidth(200).setHeight(200).build();

    GlTextureFrame inputFrame1 = createTestFrameWithFormat(1, 1000L, formatA, new AtomicBoolean());
    GlTextureFrame inputFrame2 = createTestFrameWithFormat(2, 2000L, formatB, new AtomicBoolean());
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    assertThat(glShaderProgramAdapter.queue(inputFrame1, testExecutor, () -> {})).isTrue();

    // Simulate the shader processing the frame to restore capacity.
    glShaderProgramAdapter.onInputFrameProcessed(inputFrame1.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();

    // This queue attempt correctly fails due to the format change (despite having capacity).
    assertThat(
            glShaderProgramAdapter.queue(inputFrame2, testExecutor, () -> wakeupCalled.set(true)))
        .isFalse();

    drainGlExecutor();
    assertThat(queuedWakeupTasks).hasSize(1);
    queuedWakeupTasks.remove().run();

    assertThat(wakeupCalled.get()).isTrue();
    assertThat(glShaderProgramAdapter.queue(inputFrame2, testExecutor, () -> {})).isTrue();
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_withDifferentFormat_wakeupListenerRequeuesFrameSuccessfully() throws Exception {
    ArrayDeque<Runnable> queuedWakeupTasks = new ArrayDeque<>();
    Executor testExecutor = queuedWakeupTasks::add;
    Format formatA = new Format.Builder().setWidth(100).setHeight(100).build();
    Format formatB = new Format.Builder().setWidth(200).setHeight(200).build();
    GlTextureFrame inputFrame1 = createTestFrameWithFormat(1, 1000L, formatA, new AtomicBoolean());
    GlTextureFrame inputFrame2 = createTestFrameWithFormat(2, 2000L, formatB, new AtomicBoolean());
    AtomicBoolean frame2Queued = new AtomicBoolean();

    // Queue first frame.
    assertThat(
            glShaderProgramAdapter.queue(inputFrame1, testExecutor, /* wakeupListener= */ () -> {}))
        .isTrue();
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(0);

    // Simulate the shader processing the frame to restore capacity.
    glShaderProgramAdapter.onInputFrameProcessed(inputFrame1.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();

    // Queue second frame (different format). This rejects the frame and registers the wakeup
    // listener. In the wakeup listener, we attempt to queue inputFrame2 again.
    assertThat(
            glShaderProgramAdapter.queue(
                inputFrame2,
                testExecutor,
                () -> {
                  try {
                    frame2Queued.set(
                        glShaderProgramAdapter.queue(
                            inputFrame2, testExecutor, /* wakeupListener= */ () -> {}));
                  } catch (VideoFrameProcessingException e) {
                    throw new AssertionError(e);
                  }
                }))
        .isFalse();

    drainGlExecutor();
    assertThat(queuedWakeupTasks).hasSize(1);
    // Suppressed EOS on format change, so EOS is not forwarded downstream yet.
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(0);

    // Execute the wakeup listener. It should requeue the frame successfully since currentFormat
    // is now null and capacity has been restored.
    queuedWakeupTasks.remove().run();

    assertThat(frame2Queued.get()).isTrue();
    glShaderProgramAdapter.signalEndOfStream();
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void signalEndOfStream_afterFormatChange_doesNotDoubleSignal() throws Exception {
    Executor testExecutor = task -> {};
    Format formatA = new Format.Builder().setWidth(100).setHeight(100).build();
    Format formatB = new Format.Builder().setWidth(200).setHeight(200).build();

    GlTextureFrame inputFrame1 = createTestFrameWithFormat(1, 1000L, formatA, new AtomicBoolean());
    GlTextureFrame inputFrame2 = createTestFrameWithFormat(2, 2000L, formatB, new AtomicBoolean());

    // First frame with formatA is accepted.
    assertThat(glShaderProgramAdapter.queue(inputFrame1, testExecutor, () -> {})).isTrue();
    // Second frame with formatB is rejected because it triggers the end of the stream
    // for formatA. The adapter returns false and awaits the stream to end.
    assertThat(glShaderProgramAdapter.queue(inputFrame2, testExecutor, () -> {})).isFalse();

    // Calling signalEndOfStream() should not double-signal the underlying glShaderProgram.
    glShaderProgramAdapter.signalEndOfStream();

    assertThat(fakeGlShaderProgram.eosSignalsReceived).isEqualTo(1);
    // The format-change EOS already cleared currentFormat, so onEndOfStream() forwards EOS
    // downstream directly without signaling the wrapped shader again.
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_withDifferentMetadata_propagatesMetadataCorrectly() throws Exception {
    Executor testExecutor = task -> {};
    ImmutableMap<String, Object> metadata1 = ImmutableMap.of("key1", "value1");
    AtomicBoolean frame1Released = new AtomicBoolean();
    GlTextureFrame inputFrame1 =
        new GlTextureFrame.Builder(
                new GlTextureInfo(/* texId= */ 1, -1, -1, TEXTURE_SIZE, TEXTURE_SIZE),
                directExecutor(),
                textureInfo -> frame1Released.set(true))
            .setPresentationTimeUs(1000L)
            .setFormat(new Format.Builder().setWidth(TEXTURE_SIZE).setHeight(TEXTURE_SIZE).build())
            .setMetadata(metadata1)
            .build();
    assertThat(glShaderProgramAdapter.queue(inputFrame1, testExecutor, () -> {})).isTrue();

    glShaderProgramAdapter.onInputFrameProcessed(inputFrame1.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();
    glShaderProgramAdapter.onOutputFrameAvailable(
        new GlTextureInfo(/* texId= */ 101, -1, -1, TEXTURE_SIZE, TEXTURE_SIZE),
        /* presentationTimeUs= */ 1000L);

    ImmutableMap<String, Object> metadata2 = ImmutableMap.of("key2", "value2");
    AtomicBoolean frame2Released = new AtomicBoolean();
    GlTextureFrame inputFrame2 =
        new GlTextureFrame.Builder(
                new GlTextureInfo(/* texId= */ 2, -1, -1, TEXTURE_SIZE, TEXTURE_SIZE),
                directExecutor(),
                textureInfo -> frame2Released.set(true))
            .setPresentationTimeUs(2000L)
            .setFormat(new Format.Builder().setWidth(TEXTURE_SIZE).setHeight(TEXTURE_SIZE).build())
            .setMetadata(metadata2)
            .build();
    downstreamConsumer.setCapacity(2);
    assertThat(glShaderProgramAdapter.queue(inputFrame2, testExecutor, () -> {})).isTrue();

    // Purposefully notify in the reversed order from frame1.
    glShaderProgramAdapter.onOutputFrameAvailable(
        new GlTextureInfo(/* texId= */ 102, -1, -1, TEXTURE_SIZE, TEXTURE_SIZE),
        /* presentationTimeUs= */ 2000L);
    glShaderProgramAdapter.onInputFrameProcessed(inputFrame2.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();

    assertThat(downstreamConsumer.queuedFrames).hasSize(2);
    assertThat(downstreamConsumer.queuedFrames.get(0).getMetadata()).isEqualTo(metadata1);
    assertThat(downstreamConsumer.queuedFrames.get(1).getMetadata()).isEqualTo(metadata2);
  }

  @Test
  public void signalEndOfStream_followedByNewFormatWithDiscontinuity_isReusable() throws Exception {
    Executor testExecutor = task -> {};
    Format format1 = new Format.Builder().setWidth(100).setHeight(100).build();
    Format format2 = new Format.Builder().setWidth(200).setHeight(200).build();

    GlTextureFrame inputFrame1 =
        createTestFrameWithFormat(
                /* texId= */ 1, /* timestampUs= */ 1000L, format1, new AtomicBoolean())
            .buildUpon()
            .setMetadata(ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 0))
            .build();

    GlTextureFrame inputFrame2 =
        createTestFrameWithFormat(
                /* texId= */ 2, /* timestampUs= */ 2000L, format2, new AtomicBoolean())
            .buildUpon()
            // Format change is not accompanied by a discontinuity
            .setMetadata(ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 0))
            .build();

    assertThat(
            glShaderProgramAdapter.queue(
                inputFrame1, /* listenerExecutor= */ testExecutor, /* wakeupListener= */ () -> {}))
        .isTrue();
    glShaderProgramAdapter.onInputFrameProcessed(inputFrame1.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();
    glShaderProgramAdapter.onOutputFrameAvailable(
        new GlTextureInfo(
            /* texId= */ 100,
            /* fboId= */ -1,
            /* rboId= */ -1,
            /* width= */ 100,
            /* height= */ 100),
        /* presentationTimeUs= */ 1000L);

    downstreamConsumer.setCapacity(1);
    // Queue format change should return false.
    assertThat(
            glShaderProgramAdapter.queue(
                inputFrame2, /* listenerExecutor= */ testExecutor, /* wakeupListener= */ () -> {}))
        .isFalse();
    drainGlExecutor();

    // Queueing the second time succeeds, as the states are reset internally.
    assertThat(
            glShaderProgramAdapter.queue(
                inputFrame2, /* listenerExecutor= */ testExecutor, /* wakeupListener= */ () -> {}))
        .isTrue();

    // Format change signals shader.onCurrentInputStreamEnded, but doesn't signal EOS to downstream
    // consumer
    assertThat(fakeGlShaderProgram.eosSignalsReceived).isEqualTo(1);
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(0);

    glShaderProgramAdapter.onInputFrameProcessed(inputFrame2.glTextureInfo);
    glShaderProgramAdapter.onReadyToAcceptInputFrame();
    glShaderProgramAdapter.onOutputFrameAvailable(
        new GlTextureInfo(
            /* texId= */ 200,
            /* fboId= */ -1,
            /* rboId= */ -1,
            /* width= */ 200,
            /* height= */ 200),
        /* presentationTimeUs= */ 2000L);

    glShaderProgramAdapter.signalEndOfStream();
    assertThat(fakeGlShaderProgram.eosSignalsReceived).isEqualTo(2);
    assertThat(downstreamConsumer.eosSignalsReceived).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  private void drainGlExecutor() {
    while (!glExecutorTasks.isEmpty()) {
      glExecutorTasks.remove().run();
    }
  }

  private static GlTextureFrame createTestFrameWithDiscontinuityNumber(
      int texId, long timestampUs, int discontinuityNumber, @Nullable AtomicBoolean released) {
    return new GlTextureFrame.Builder(
            new GlTextureInfo(
                texId,
                /* fboId= */ -1,
                /* rboId= */ -1,
                /* width= */ TEXTURE_SIZE,
                /* height= */ TEXTURE_SIZE),
            directExecutor(),
            /* releaseTextureCallback= */ textureInfo -> {
              if (released != null) {
                released.set(true);
              }
            })
        .setPresentationTimeUs(timestampUs)
        .setFormat(new Format.Builder().setWidth(TEXTURE_SIZE).setHeight(TEXTURE_SIZE).build())
        .setMetadata(ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, discontinuityNumber))
        .build();
  }

  private static GlTextureFrame createTestFrame(
      int texId, long timestampUs, AtomicBoolean released) {
    return createTestFrameWithFormat(
        texId,
        timestampUs,
        new Format.Builder().setWidth(TEXTURE_SIZE).setHeight(TEXTURE_SIZE).build(),
        released);
  }

  private static GlTextureFrame createTestFrameWithFormat(
      int texId, long timestampUs, Format format, AtomicBoolean released) {
    return new GlTextureFrame.Builder(
            new GlTextureInfo(
                texId,
                /* fboId= */ -1,
                /* rboId= */ -1,
                /* width= */ format.width,
                /* height= */ format.height),
            directExecutor(),
            textureInfo -> released.set(true))
        .setPresentationTimeUs(timestampUs)
        .setFormat(format)
        .build();
  }

  private static final class FakeGlObjectsProvider implements GlObjectsProvider {
    @Override
    public EGLContext createEglContext(
        EGLDisplay eglDisplay, int openGlVersion, int[] configAttributes) {
      throw new UnsupportedOperationException();
    }

    @Override
    public EGLSurface createEglSurface(
        EGLDisplay eglDisplay,
        Object surface,
        @ColorTransfer int colorTransfer,
        boolean isEncoderInputSurface) {
      throw new UnsupportedOperationException();
    }

    @Override
    public EGLSurface createFocusedPlaceholderEglSurface(
        EGLContext eglContext, EGLDisplay eglDisplay) {
      throw new UnsupportedOperationException();
    }

    @Override
    public GlTextureInfo createBuffersForTexture(int texId, int width, int height) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void release(EGLDisplay eglDisplay) {
      throw new UnsupportedOperationException();
    }
  }

  private static final class FakeGlTextureFrameConsumer implements GlTextureFrameConsumer {

    final List<GlTextureFrame> queuedFrames;

    private @Nullable Runnable pendingWakeupListener;
    private int capacity = 1;
    int eosSignalsReceived;
    private @Nullable VideoFrameProcessingException exceptionToThrowOnQueue;

    FakeGlTextureFrameConsumer() {
      queuedFrames = new ArrayList<>();
    }

    void setCapacity(int capacity) {
      this.capacity = capacity;
      if (pendingWakeupListener != null) {
        pendingWakeupListener.run();
      }
    }

    void setExceptionToThrowOnQueue(VideoFrameProcessingException exception) {
      this.exceptionToThrowOnQueue = exception;
    }

    @Override
    public boolean queue(GlTextureFrame frame, Executor listenerExecutor, Runnable wakeupListener)
        throws VideoFrameProcessingException {
      if (exceptionToThrowOnQueue != null) {
        throw exceptionToThrowOnQueue;
      }
      if (capacity > 0) {
        capacity--;
        queuedFrames.add(frame);
        return true;
      }
      pendingWakeupListener = wakeupListener;
      return false;
    }

    @Override
    public void signalEndOfStream() {
      eosSignalsReceived++;
    }

    @Override
    public void close() {}
  }

  private static class FakeGlShaderProgram implements GlShaderProgram {
    static class QueuedFrameInfo {
      final GlTextureInfo textureInfo;
      final long presentationTimeUs;

      QueuedFrameInfo(GlTextureInfo textureInfo, long presentationTimeUs) {
        this.textureInfo = textureInfo;
        this.presentationTimeUs = presentationTimeUs;
      }
    }

    final List<QueuedFrameInfo> queuedFrames;
    final List<GlTextureInfo> releasedFrames;
    InputListener inputListener;
    private OutputListener outputListener;
    private @Nullable ErrorListener errorListener;
    int eosSignalsReceived;
    boolean flushed;

    FakeGlShaderProgram() {
      queuedFrames = new ArrayList<>();
      releasedFrames = new ArrayList<>();
      flushed = false;
      inputListener = new InputListener() {};
    }

    void forceException(VideoFrameProcessingException e) {
      if (errorListener != null) {
        errorListener.onError(e);
      }
    }

    @Override
    public void setInputListener(InputListener inputListener) {
      this.inputListener = inputListener;
      // Starts with capacity = 1
      inputListener.onReadyToAcceptInputFrame();
    }

    @Override
    public void setOutputListener(OutputListener outputListener) {
      this.outputListener = outputListener;
    }

    @Override
    public void setErrorListener(Executor executor, ErrorListener errorListener) {
      this.errorListener = errorListener;
    }

    @Override
    public void queueInputFrame(
        GlObjectsProvider glObjectsProvider, GlTextureInfo inputTexture, long presentationTimeUs) {
      queuedFrames.add(new QueuedFrameInfo(inputTexture, presentationTimeUs));
    }

    @Override
    public void releaseOutputFrame(GlTextureInfo outputTexture) {
      releasedFrames.add(outputTexture);
    }

    @Override
    public void signalEndOfCurrentInputStream() {
      eosSignalsReceived++;
      if (outputListener != null) {
        outputListener.onCurrentOutputStreamEnded();
      }
    }

    @Override
    public void flush() {
      flushed = true;
      inputListener.onFlush();
      inputListener.onReadyToAcceptInputFrame();
    }

    @Override
    public void release() {}
  }
}
