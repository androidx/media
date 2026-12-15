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

import static androidx.media3.effect.BaseGlTextureFrameProcessor.ACCEPTED;
import static androidx.media3.effect.BaseGlTextureFrameProcessor.PASSTHROUGH;
import static androidx.media3.effect.BaseGlTextureFrameProcessor.TRY_AGAIN_LATER;
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_FRAME_DISCONTINUITY_NUMBER;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.effect.GlFrameProcessorTestUtil.FakeGlTextureFrameConsumer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link BaseGlTextureFrameProcessor}. */
@RunWith(AndroidJUnit4.class)
public final class BaseGlTextureFrameProcessorTest {

  private static final int TEXTURE_WIDTH = 16;
  private static final int TEXTURE_HEIGHT = 8;
  private static final Format TEST_FORMAT =
      new Format.Builder().setWidth(TEXTURE_WIDTH).setHeight(TEXTURE_HEIGHT).build();

  private ArrayDeque<Runnable> queuedGlTasks;
  private Executor glExecutor;
  private ArrayDeque<Runnable> queuedWakeupTasks;
  private Executor wakeupExecutor;
  private ArrayDeque<Runnable> queuedErrorTasks;
  private Executor errorExecutor;
  private FakeGlTextureFrameConsumer downstreamConsumer;
  private AtomicReference<VideoFrameProcessingException> errorReference;
  private FakeGlTextureFrameProcessor processor;

  @Before
  public void setUp() {
    queuedGlTasks = new ArrayDeque<>();
    glExecutor = queuedGlTasks::add;
    queuedWakeupTasks = new ArrayDeque<>();
    wakeupExecutor = queuedWakeupTasks::add;
    queuedErrorTasks = new ArrayDeque<>();
    errorExecutor = queuedErrorTasks::add;
    downstreamConsumer = new FakeGlTextureFrameConsumer(/* frameWriter= */ null);
    errorReference = new AtomicReference<>();
    processor =
        new FakeGlTextureFrameProcessor(
            glExecutor, errorExecutor, /* errorConsumer= */ errorReference::set);
    processor.setOutput(downstreamConsumer);
  }

  @After
  public void tearDown() throws Exception {
    processor.close();
  }

  @Test
  public void constructor_directGlExecutor_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new FakeGlTextureFrameProcessor(
                directExecutor(), errorExecutor, /* errorConsumer= */ errorReference::set));
  }

  @Test
  public void setOutput_noInFlightFrames_forwardsFramesToNewDownstream() {
    FakeGlTextureFrameConsumer newDownstream =
        new FakeGlTextureFrameConsumer(/* frameWriter= */ null);
    GlTextureFrame outputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());

    processor.setOutput(newDownstream);
    processor.queueOutputFrame(outputFrame);

    assertThat(newDownstream.framesReceived).isEqualTo(1);
    assertThat(newDownstream.lastReceivedFrame).isSameInstanceAs(outputFrame);
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
  }

  @Test
  public void setOutput_whenHasInFlightFrames_throwsIllegalStateException() {
    processor.hasInFlightFrames = true;
    FakeGlTextureFrameConsumer newDownstream =
        new FakeGlTextureFrameConsumer(/* frameWriter= */ null);

    assertThrows(IllegalStateException.class, () -> processor.setOutput(newDownstream));
  }

  @Test
  public void setOutput_pendingOutputFrames_throwsIllegalStateException() {
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    processor.queueOutputFrame(
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger()));
    FakeGlTextureFrameConsumer newDownstream =
        new FakeGlTextureFrameConsumer(/* frameWriter= */ null);

    assertThrows(IllegalStateException.class, () -> processor.setOutput(newDownstream));
  }

  @Test
  public void queue_withDirectExecutor_throwsIllegalArgumentException() {
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    Executor directExecutor = directExecutor();

    assertThrows(
        IllegalArgumentException.class,
        () -> processor.queue(inputFrame, directExecutor, /* wakeupListener= */ () -> {}));
  }

  @Test
  public void queue_beforeSetOutput_throwsIllegalStateException() {
    FakeGlTextureFrameProcessor unconfiguredProcessor =
        new FakeGlTextureFrameProcessor(
            glExecutor, errorExecutor, /* errorConsumer= */ errorReference::set);
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());

    assertThrows(
        IllegalStateException.class,
        () ->
            unconfiguredProcessor.queue(
                inputFrame, wakeupExecutor, /* wakeupListener= */ () -> {}));
  }

  @Test
  public void queue_whenOnQueueFrameAccepts_queuesFrameWithoutInvokingWakeupListener()
      throws Exception {
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    boolean queued =
        processor.queue(
            inputFrame, wakeupExecutor, /* wakeupListener= */ () -> wakeupCalled.set(true));
    // Verify wakeupListener was not stored when the frame was accepted.
    processor.maybeInvokePendingWakeupListener();

    assertThat(queued).isTrue();
    assertThat(processor.attemptedQueuedFrames).containsExactly(inputFrame);
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(wakeupCalled.get()).isFalse();
    assertThat(queuedErrorTasks).isEmpty();
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_whenPassthroughAndDownstreamAccepts_forwardsFrame() throws Exception {
    processor.nextQueueResult = PASSTHROUGH;
    AtomicInteger releaseCount = new AtomicInteger();
    GlTextureFrame inputFrame = createFrame(/* metadata= */ ImmutableMap.of(), releaseCount);
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    boolean queued =
        processor.queue(
            inputFrame, wakeupExecutor, /* wakeupListener= */ () -> wakeupCalled.set(true));
    // On pass-through, downstreamConsumer (not processor) owns wakeupListener, so processor must
    // not cache or invoke it.
    processor.maybeInvokePendingWakeupListener();

    assertThat(queued).isTrue();
    assertThat(processor.attemptedQueuedFrames).containsExactly(inputFrame);
    assertThat(downstreamConsumer.framesReceived).isEqualTo(1);
    assertThat(downstreamConsumer.lastReceivedFrame).isSameInstanceAs(inputFrame);
    assertThat(releaseCount.get()).isEqualTo(1);
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(wakeupCalled.get()).isFalse();
  }

  @Test
  public void queue_whenPassthroughAndDownstreamRejects_forwardsWakeup() throws Exception {
    processor.nextQueueResult = PASSTHROUGH;
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    AtomicInteger releaseCount = new AtomicInteger();
    GlTextureFrame inputFrame = createFrame(/* metadata= */ ImmutableMap.of(), releaseCount);
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    boolean queued =
        processor.queue(
            inputFrame, wakeupExecutor, /* wakeupListener= */ () -> wakeupCalled.set(true));

    assertThat(queued).isFalse();
    // Verify wakeupListener is owned by downstreamConsumer rather than cached in processor.
    processor.maybeInvokePendingWakeupListener();
    assertThat(queuedWakeupTasks).isEmpty();

    downstreamConsumer.triggerWakeup();
    assertThat(queuedWakeupTasks).hasSize(1);
    queuedWakeupTasks.remove().run();
    assertThat(wakeupCalled.get()).isTrue();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(releaseCount.get()).isEqualTo(0);
  }

  @Test
  public void queue_withStaleDiscontinuityNumber_dropsAndReleasesFrame() throws Exception {
    AtomicInteger currentReleaseCount = new AtomicInteger();
    AtomicInteger staleReleaseCount = new AtomicInteger();
    GlTextureFrame currentFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 2),
            currentReleaseCount);
    GlTextureFrame staleFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 1), staleReleaseCount);

    boolean queuedCurrent =
        processor.queue(currentFrame, wakeupExecutor, /* wakeupListener= */ () -> {});
    boolean queuedStale =
        processor.queue(staleFrame, wakeupExecutor, /* wakeupListener= */ () -> {});

    assertThat(queuedCurrent).isTrue();
    assertThat(queuedStale).isTrue();
    assertThat(processor.onFrameDiscontinuityCount).isEqualTo(1);
    assertThat(processor.attemptedQueuedFrames).containsExactly(currentFrame);
    assertThat(currentReleaseCount.get()).isEqualTo(0);
    assertThat(staleReleaseCount.get()).isEqualTo(1);
  }

  @Test
  public void queue_withStaleDiscontinuityAndPendingWakeup_preservesWakeupListener()
      throws Exception {
    processor.nextQueueResult = TRY_AGAIN_LATER;
    AtomicInteger staleReleaseCount = new AtomicInteger();
    AtomicBoolean wakeupCalled = new AtomicBoolean();
    GlTextureFrame currentFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 2),
            /* releaseCount= */ new AtomicInteger());
    GlTextureFrame staleFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 1), staleReleaseCount);

    boolean queuedCurrent =
        processor.queue(
            currentFrame, wakeupExecutor, /* wakeupListener= */ () -> wakeupCalled.set(true));
    boolean queuedStale =
        processor.queue(staleFrame, wakeupExecutor, /* wakeupListener= */ () -> {});
    processor.maybeInvokePendingWakeupListener();
    queuedWakeupTasks.remove().run();

    assertThat(queuedCurrent).isFalse();
    assertThat(queuedStale).isTrue();
    assertThat(staleReleaseCount.get()).isEqualTo(1);
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(wakeupCalled.get()).isTrue();
    assertThat(processor.attemptedQueuedFrames).containsExactly(currentFrame);
  }

  @Test
  public void queue_withHigherDiscontinuity_notifiesDiscontinuityClearsWakeupAndQueues()
      throws Exception {
    GlTextureFrame firstFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 0),
            /* releaseCount= */ new AtomicInteger());
    GlTextureFrame secondFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 1),
            /* releaseCount= */ new AtomicInteger());
    AtomicBoolean firstWakeupCalled = new AtomicBoolean();
    processor.nextQueueResult = TRY_AGAIN_LATER;
    // Force trigger wakeup to verify the wakeup is cleared.
    processor.triggerWakeupInOnFrameDiscontinuity = true;
    assertThat(
            processor.queue(
                firstFrame,
                wakeupExecutor,
                /* wakeupListener= */ () -> firstWakeupCalled.set(true)))
        .isFalse();
    processor.nextQueueResult = ACCEPTED;

    boolean queuedSecond =
        processor.queue(secondFrame, wakeupExecutor, /* wakeupListener= */ () -> {});
    processor.maybeInvokePendingWakeupListener();

    assertThat(queuedSecond).isTrue();
    assertThat(processor.onFrameDiscontinuityCount).isEqualTo(2);
    assertThat(processor.attemptedQueuedFrames).containsExactly(firstFrame, secondFrame).inOrder();
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(firstWakeupCalled.get()).isFalse();
  }

  @Test
  public void queue_withEqualDiscontinuityNumber_queuesFrameWithoutOnFrameDiscontinuity()
      throws Exception {
    GlTextureFrame streamFrame1 =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 1),
            /* releaseCount= */ new AtomicInteger());
    GlTextureFrame streamFrame2 =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 1),
            /* releaseCount= */ new AtomicInteger());

    boolean queuedStream1 =
        processor.queue(streamFrame1, wakeupExecutor, /* wakeupListener= */ () -> {});
    boolean queuedStream2 =
        processor.queue(streamFrame2, wakeupExecutor, /* wakeupListener= */ () -> {});

    assertThat(queuedStream1).isTrue();
    assertThat(queuedStream2).isTrue();
    assertThat(processor.onFrameDiscontinuityCount).isEqualTo(1);
    assertThat(processor.attemptedQueuedFrames)
        .containsExactly(streamFrame1, streamFrame2)
        .inOrder();
  }

  @Test
  public void queue_rejectedTriggersWakeupTwice_invokesWakeupListenerExactlyOnceOnExecutor()
      throws Exception {
    processor.nextQueueResult = TRY_AGAIN_LATER;
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    AtomicInteger wakeupCount = new AtomicInteger();

    boolean queued =
        processor.queue(
            inputFrame, wakeupExecutor, /* wakeupListener= */ wakeupCount::incrementAndGet);
    processor.maybeInvokePendingWakeupListener();
    processor.maybeInvokePendingWakeupListener();
    queuedWakeupTasks.remove().run();

    assertThat(queued).isFalse();
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(wakeupCount.get()).isEqualTo(1);
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_sameFrameQueuedTwice_overwritesPreviousWakeupListener() throws Exception {
    processor.nextQueueResult = TRY_AGAIN_LATER;
    GlTextureFrame frame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    AtomicBoolean firstWakeupCalled = new AtomicBoolean();
    AtomicBoolean secondWakeupCalled = new AtomicBoolean();

    boolean queuedFirst =
        processor.queue(
            frame, wakeupExecutor, /* wakeupListener= */ () -> firstWakeupCalled.set(true));
    boolean queuedSecond =
        processor.queue(
            frame, wakeupExecutor, /* wakeupListener= */ () -> secondWakeupCalled.set(true));
    processor.maybeInvokePendingWakeupListener();
    queuedWakeupTasks.remove().run();

    assertThat(queuedFirst).isFalse();
    assertThat(queuedSecond).isFalse();
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(firstWakeupCalled.get()).isFalse();
    assertThat(secondWakeupCalled.get()).isTrue();
    assertThat(errorReference.get()).isNull();
  }

  @Test
  public void queue_whenAcceptedAfterPriorRejection_clearsStaleWakeupListener() throws Exception {
    processor.nextQueueResult = TRY_AGAIN_LATER;
    GlTextureFrame frame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    AtomicBoolean firstWakeupCalled = new AtomicBoolean();
    assertThat(
            processor.queue(
                frame, wakeupExecutor, /* wakeupListener= */ () -> firstWakeupCalled.set(true)))
        .isFalse();
    processor.nextQueueResult = ACCEPTED;

    boolean queuedSecond = processor.queue(frame, wakeupExecutor, /* wakeupListener= */ () -> {});
    processor.maybeInvokePendingWakeupListener();

    assertThat(queuedSecond).isTrue();
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(firstWakeupCalled.get()).isFalse();
  }

  @Test
  public void queue_syncWakeupInOnQueueFrame_throwsIllegalStateException() throws Exception {
    processor.triggerWakeupInOnQueueFrame = true;
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());

    assertThrows(
        IllegalStateException.class,
        () -> processor.queue(inputFrame, wakeupExecutor, /* wakeupListener= */ () -> {}));
    // Verify isQueueingFrame is reset after the exception so subsequent calls succeed.
    processor.triggerWakeupInOnQueueFrame = false;
    assertThat(processor.queue(inputFrame, wakeupExecutor, /* wakeupListener= */ () -> {}))
        .isTrue();
    processor.maybeInvokePendingWakeupListener();
  }

  @Test
  public void maybeInvokePendingWakeupListener_whenListenerThrowsRuntimeException_reportsError()
      throws Exception {
    processor.nextQueueResult = TRY_AGAIN_LATER;
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    IllegalStateException failure = new IllegalStateException("wakeup failure");
    assertThat(
            processor.queue(
                inputFrame,
                wakeupExecutor,
                /* wakeupListener= */ () -> {
                  throw failure;
                }))
        .isFalse();

    processor.maybeInvokePendingWakeupListener();
    queuedWakeupTasks.remove().run();
    assertThat(errorReference.get()).isNull();
    assertThat(queuedErrorTasks).hasSize(1);

    queuedErrorTasks.remove().run();
    assertThat(errorReference.get()).hasCauseThat().isSameInstanceAs(failure);
  }

  @Test
  public void onError_withException_dispatchesOnErrorConsumerExecutor() {
    IllegalStateException failure = new IllegalStateException("processing failure");

    processor.reportError(failure);
    assertThat(errorReference.get()).isNull();
    assertThat(queuedErrorTasks).hasSize(1);

    queuedErrorTasks.remove().run();
    assertThat(errorReference.get()).hasCauseThat().isSameInstanceAs(failure);
  }

  @Test
  public void signalEndOfStream_afterSetOutput_delegatesToOnEndOfStream() {
    processor.signalEndOfStream();

    assertThat(processor.onEndOfStreamCount).isEqualTo(1);
    assertThat(downstreamConsumer.signalEndOfStreamCalled).isTrue();
  }

  @Test
  public void signalEndOfStream_pendingOutput_defersUntilOutputDrained() {
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    processor.queueOutputFrame(
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger()));

    processor.signalEndOfStream();
    assertThat(downstreamConsumer.signalEndOfStreamCalled).isFalse();

    downstreamConsumer.shouldAcceptIncomingFrames = true;
    downstreamConsumer.triggerWakeup();
    queuedGlTasks.remove().run();

    assertThat(downstreamConsumer.framesReceived).isEqualTo(1);
    assertThat(downstreamConsumer.signalEndOfStreamCalled).isTrue();
  }

  @Test
  public void signalEndOfStream_beforeSetOutput_throwsIllegalStateException() {
    FakeGlTextureFrameProcessor unconfiguredProcessor =
        new FakeGlTextureFrameProcessor(
            glExecutor, errorExecutor, /* errorConsumer= */ errorReference::set);

    assertThrows(IllegalStateException.class, unconfiguredProcessor::signalEndOfStream);
  }

  @Test
  public void queueOutputFrame_downstreamAccepts_forwardsOutputToDownstream() throws Exception {
    GlTextureFrame outputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    processor.outputFrameToQueueInOnQueueFrame = outputFrame;
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());

    boolean queued = processor.queue(inputFrame, wakeupExecutor, /* wakeupListener= */ () -> {});

    assertThat(queued).isTrue();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(1);
    assertThat(downstreamConsumer.lastReceivedFrame).isSameInstanceAs(outputFrame);
    assertThat(queuedGlTasks).isEmpty();
    assertThat(queuedWakeupTasks).isEmpty();
  }

  @Test
  public void queue_downstreamRejectsThenWakeupListener_upstreamQueuesFrame() throws Exception {
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    GlTextureFrame outputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    processor.queueOutputFrame(outputFrame);
    processor.nextQueueResult = TRY_AGAIN_LATER;
    AtomicBoolean upstreamQueuedFrame = new AtomicBoolean();
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    assertThat(
            processor.queue(
                inputFrame,
                wakeupExecutor,
                /* wakeupListener= */ () -> {
                  try {
                    upstreamQueuedFrame.set(
                        processor.queue(
                            inputFrame, wakeupExecutor, /* wakeupListener= */ () -> {}));
                  } catch (VideoFrameProcessingException e) {
                    throw new AssertionError(e);
                  }
                }))
        .isFalse();

    // Downstream regains capacity and triggers its wakeup listener. Running the posted GL task
    // drains the buffered outputFrame downstream and posts the upstream wakeup listener, which
    // retries queueing inputFrame once processor has capacity again.
    downstreamConsumer.shouldAcceptIncomingFrames = true;
    downstreamConsumer.triggerWakeup();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(queuedGlTasks).hasSize(1);
    queuedGlTasks.remove().run();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(1);
    assertThat(downstreamConsumer.lastReceivedFrame).isSameInstanceAs(outputFrame);
    assertThat(queuedWakeupTasks).hasSize(1);
    assertThat(upstreamQueuedFrame.get()).isFalse();

    processor.nextQueueResult = ACCEPTED;
    queuedWakeupTasks.remove().run();

    assertThat(upstreamQueuedFrame.get()).isTrue();
    assertThat(processor.attemptedQueuedFrames).containsExactly(inputFrame, inputFrame).inOrder();
  }

  @Test
  public void queue_passthroughWithPendingOutput_waitsForPendingOutputToDrain() throws Exception {
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    GlTextureFrame outputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    processor.queueOutputFrame(outputFrame);
    processor.nextQueueResult = PASSTHROUGH;
    AtomicInteger passthroughReleaseCount = new AtomicInteger();
    GlTextureFrame passthroughFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), passthroughReleaseCount);
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    // Verify a pass-through frame cannot overtake a buffered outputFrame: processor rejects it
    // without forwarding or releasing it while pendingOutputFrames is non-empty.
    boolean queuedBeforeDrain =
        processor.queue(
            passthroughFrame, wakeupExecutor, /* wakeupListener= */ () -> wakeupCalled.set(true));
    assertThat(queuedBeforeDrain).isFalse();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(passthroughReleaseCount.get()).isEqualTo(0);

    // Once downstream accepts frames and triggers wakeup, running the GL task drains outputFrame
    // first and wakes upstream; retrying then forwards passthroughFrame second in order.
    downstreamConsumer.shouldAcceptIncomingFrames = true;
    downstreamConsumer.triggerWakeup();
    queuedGlTasks.remove().run();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(1);
    assertThat(downstreamConsumer.lastReceivedFrame).isSameInstanceAs(outputFrame);
    queuedWakeupTasks.remove().run();
    boolean queuedAfterDrain =
        processor.queue(passthroughFrame, wakeupExecutor, /* wakeupListener= */ () -> {});

    assertThat(wakeupCalled.get()).isTrue();
    assertThat(queuedAfterDrain).isTrue();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(2);
    assertThat(downstreamConsumer.lastReceivedFrame).isSameInstanceAs(passthroughFrame);
  }

  @Test
  public void queueOutputFrame_drainsPendingBeforeWakeup_wakesUpstream() throws Exception {
    // Buffer outputFrame1 while downstream is full, then block an upstream PASSTHROUGH frame.
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    GlTextureFrame outputFrame1 =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    processor.queueOutputFrame(outputFrame1);
    processor.nextQueueResult = PASSTHROUGH;
    GlTextureFrame passthroughFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    AtomicInteger wakeupCount = new AtomicInteger();
    assertThat(
            processor.queue(
                passthroughFrame,
                wakeupExecutor,
                /* wakeupListener= */ wakeupCount::incrementAndGet))
        .isFalse();

    // Downstream regains capacity and posts onDownstreamWakeup, but a second async
    // queueOutputFrame drains both pending outputs before that posted GL task runs.
    downstreamConsumer.shouldAcceptIncomingFrames = true;
    downstreamConsumer.triggerWakeup();
    GlTextureFrame outputFrame2 =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    processor.queueOutputFrame(outputFrame2);
    queuedGlTasks.remove().run();
    while (!queuedWakeupTasks.isEmpty()) {
      queuedWakeupTasks.remove().run();
    }

    assertThat(downstreamConsumer.framesReceived).isEqualTo(2);
    assertThat(downstreamConsumer.lastReceivedFrame).isSameInstanceAs(outputFrame2);
    assertThat(wakeupCount.get()).isEqualTo(1);
  }

  @Test
  public void queue_withFrameDiscontinuity_releasesPendingOutputAndResetsEos() throws Exception {
    // Queue a frame in stream 0, then block downstreamConsumer so processor holds a pending output
    // frame and a pending EOS for stream 0 (downstreamConsumer has received neither).
    GlTextureFrame firstFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 0),
            /* releaseCount= */ new AtomicInteger());
    assertThat(processor.queue(firstFrame, wakeupExecutor, /* wakeupListener= */ () -> {}))
        .isTrue();
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    AtomicInteger outputReleaseCount = new AtomicInteger();
    processor.queueOutputFrame(createFrame(/* metadata= */ ImmutableMap.of(), outputReleaseCount));
    processor.signalEndOfStream();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(downstreamConsumer.signalEndOfStreamCalled).isFalse();

    // Queueing a frame from stream 1 triggers a discontinuity: processor releases the pending
    // stream-0 output frame and clears pending EOS. A subsequent downstream wakeup forwards
    // nothing and does not signal EOS to downstreamConsumer.
    GlTextureFrame secondFrame =
        createFrame(
            /* metadata= */ ImmutableMap.of(KEY_FRAME_DISCONTINUITY_NUMBER, 1),
            /* releaseCount= */ new AtomicInteger());
    boolean queuedSecond =
        processor.queue(secondFrame, wakeupExecutor, /* wakeupListener= */ () -> {});
    downstreamConsumer.shouldAcceptIncomingFrames = true;
    downstreamConsumer.triggerWakeup();
    queuedGlTasks.remove().run();

    assertThat(queuedSecond).isTrue();
    assertThat(outputReleaseCount.get()).isEqualTo(1);
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(downstreamConsumer.signalEndOfStreamCalled).isFalse();
  }

  @Test
  public void queueOutputFrame_downstreamThrows_releasesFrameAndPropagatesError() {
    AtomicInteger outputReleaseCount = new AtomicInteger();
    VideoFrameProcessingException failure = new VideoFrameProcessingException("downstream failed");
    downstreamConsumer.exceptionToThrowOnQueueing = failure;

    processor.queueOutputFrame(createFrame(/* metadata= */ ImmutableMap.of(), outputReleaseCount));
    queuedErrorTasks.remove().run();

    assertThat(outputReleaseCount.get()).isEqualTo(1);
    assertThat(errorReference.get()).isSameInstanceAs(failure);
  }

  @Test
  public void close_withPendingWakeupListener_invokesOnCloseClearsWakeupAndLeavesDownstreamOpen()
      throws Exception {
    processor.nextQueueResult = TRY_AGAIN_LATER;
    GlTextureFrame inputFrame =
        createFrame(/* metadata= */ ImmutableMap.of(), /* releaseCount= */ new AtomicInteger());
    AtomicBoolean wakeupCalled = new AtomicBoolean();
    assertThat(
            processor.queue(
                inputFrame, wakeupExecutor, /* wakeupListener= */ () -> wakeupCalled.set(true)))
        .isFalse();

    processor.close();
    // Verify close() cleared the pending wakeup listener.
    processor.maybeInvokePendingWakeupListener();

    assertThat(processor.onCloseCount).isEqualTo(1);
    assertThat(downstreamConsumer.closeThread).isNull();
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(wakeupCalled.get()).isFalse();
  }

  @Test
  public void close_withPendingOutput_releasesFramesAndIgnoresLateWakeup() throws Exception {
    downstreamConsumer.shouldAcceptIncomingFrames = false;
    AtomicInteger pendingReleaseCount = new AtomicInteger();
    processor.queueOutputFrame(createFrame(/* metadata= */ ImmutableMap.of(), pendingReleaseCount));
    processor.signalEndOfStream();
    AtomicInteger lateReleaseCount = new AtomicInteger();

    processor.close();
    processor.queueOutputFrame(createFrame(/* metadata= */ ImmutableMap.of(), lateReleaseCount));
    downstreamConsumer.shouldAcceptIncomingFrames = true;
    downstreamConsumer.triggerWakeup();
    queuedGlTasks.remove().run();

    assertThat(pendingReleaseCount.get()).isEqualTo(1);
    assertThat(lateReleaseCount.get()).isEqualTo(1);
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(downstreamConsumer.signalEndOfStreamCalled).isFalse();
  }

  @Test
  public void queue_afterClose_ignoresFrameAndWakeupListener() throws Exception {
    processor.close();
    AtomicInteger releaseCount = new AtomicInteger();
    GlTextureFrame inputFrame = createFrame(/* metadata= */ ImmutableMap.of(), releaseCount);
    AtomicBoolean wakeupCalled = new AtomicBoolean();

    boolean queued =
        processor.queue(
            inputFrame, wakeupExecutor, /* wakeupListener= */ () -> wakeupCalled.set(true));
    processor.maybeInvokePendingWakeupListener();

    assertThat(queued).isFalse();
    assertThat(processor.attemptedQueuedFrames).isEmpty();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(queuedWakeupTasks).isEmpty();
    assertThat(wakeupCalled.get()).isFalse();
    assertThat(releaseCount.get()).isEqualTo(0);
  }

  @Test
  public void close_whenCalledRepeatedly_ignoresSubsequentQueueAndEndOfStream() throws Exception {
    AtomicInteger releaseCount = new AtomicInteger();
    GlTextureFrame inputFrame = createFrame(/* metadata= */ ImmutableMap.of(), releaseCount);

    processor.close();
    processor.close();
    boolean queuedAfterClose =
        processor.queue(inputFrame, wakeupExecutor, /* wakeupListener= */ () -> {});
    processor.signalEndOfStream();

    assertThat(queuedAfterClose).isFalse();
    assertThat(processor.onCloseCount).isEqualTo(1);
    assertThat(processor.attemptedQueuedFrames).isEmpty();
    assertThat(downstreamConsumer.framesReceived).isEqualTo(0);
    assertThat(downstreamConsumer.signalEndOfStreamCalled).isFalse();
    assertThat(releaseCount.get()).isEqualTo(0);
  }

  private static GlTextureFrame createFrame(
      Map<String, Object> metadata, AtomicInteger releaseCount) {
    return new GlTextureFrame.Builder(
            new GlTextureInfo(
                /* texId= */ 100,
                /* fboId= */ C.INDEX_UNSET,
                /* rboId= */ C.INDEX_UNSET,
                /* width= */ TEXTURE_WIDTH,
                /* height= */ TEXTURE_HEIGHT),
            /* releaseTextureExecutor= */ directExecutor(),
            /* releaseTextureCallback= */ unused -> releaseCount.incrementAndGet())
        .setPresentationTimeUs(/* presentationTimeUs= */ 0)
        .setFormat(TEST_FORMAT)
        .setMetadata(metadata)
        .build();
  }

  private static final class FakeGlTextureFrameProcessor extends BaseGlTextureFrameProcessor {

    final List<GlTextureFrame> attemptedQueuedFrames;
    boolean hasInFlightFrames;
    @QueueResult int nextQueueResult;
    boolean triggerWakeupInOnFrameDiscontinuity;
    boolean triggerWakeupInOnQueueFrame;
    @Nullable GlTextureFrame outputFrameToQueueInOnQueueFrame;
    int onFrameDiscontinuityCount;
    int onEndOfStreamCount;
    int onCloseCount;

    FakeGlTextureFrameProcessor(
        Executor glExecutor,
        Executor errorConsumerExecutor,
        Consumer<VideoFrameProcessingException> errorConsumer) {
      super(glExecutor, errorConsumerExecutor, errorConsumer);
      attemptedQueuedFrames = new ArrayList<>();
      nextQueueResult = ACCEPTED;
    }

    void reportError(Exception exception) {
      onError(exception);
    }

    @Override
    protected boolean hasInFlightFrames() {
      return hasInFlightFrames;
    }

    @Override
    protected void onFrameDiscontinuity() {
      onFrameDiscontinuityCount++;
      if (triggerWakeupInOnFrameDiscontinuity) {
        maybeInvokePendingWakeupListener();
      }
    }

    @Override
    protected @QueueResult int onQueueFrame(GlTextureFrame frame) {
      attemptedQueuedFrames.add(frame);
      if (outputFrameToQueueInOnQueueFrame != null) {
        queueOutputFrame(outputFrameToQueueInOnQueueFrame);
        outputFrameToQueueInOnQueueFrame = null;
      }
      if (triggerWakeupInOnQueueFrame) {
        maybeInvokePendingWakeupListener();
      }
      return nextQueueResult;
    }

    @Override
    protected void onEndOfStream() {
      onEndOfStreamCount++;
      super.onEndOfStream();
    }

    @Override
    protected void onClose() {
      onCloseCount++;
    }
  }
}
