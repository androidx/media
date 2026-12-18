/*
 * Copyright 2025 The Android Open Source Project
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

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.util.Util.msToUs;
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED;
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_WHEN_STARTED;
import static androidx.media3.transformer.TransformerUtil.END_OF_STREAM_ASYNC_FRAME;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;

import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame.DefaultPlane;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameProcessor;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.video.VideoFrameReleaseControl;
import androidx.media3.exoplayer.video.VideoFrameReleaseControl.FrameTimingEvaluator;
import androidx.media3.test.utils.CapturingFrameProcessor;
import androidx.media3.test.utils.CapturingFrameProcessor.EosEvent;
import androidx.media3.test.utils.CapturingFrameProcessor.Event;
import androidx.media3.test.utils.CapturingFrameProcessor.FramesEvent;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeFrameProcessor;
import androidx.media3.transformer.CompositionVideoPacketReleaseControl.Listener;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link CompositionVideoPacketReleaseControl}. */
@RunWith(AndroidJUnit4.class)
@Config(sdk = Config.ALL_SDKS) // TODO(b/507008072): Remove when ALL_SDKS is the default.
public class CompositionVideoPacketReleaseControlTest {

  private static final Format IMAGE_PLANES_FORMAT =
      new Format.Builder().setWidth(1).setHeight(1).setPixelFormat(PixelFormat.RGBA_8888).build();

  private CompositionVideoPacketReleaseControl compositionVideoPacketReleaseControl;
  private VideoFrameReleaseControl videoFrameReleaseControl;
  private FakeFrameTimingEvaluator fakeFrameTimingEvaluator;
  private FakeClock fakeClock;
  private CapturingFrameProcessor frameProcessor;
  private List<Long> releasedFrameTimestamps;
  private @Nullable HardwareBuffer placeholderBuffer;
  // The first packet is required to be sent to the CompositionVideoPacketReleaseControl to
  // initialize the VideoFrameReleaseControl so subsequent behaviour can be tested.
  private ImmutableList<AsyncFrame> firstPacket;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    releasedFrameTimestamps = new ArrayList<>();
    if (SDK_INT >= 28) {
      placeholderBuffer =
          HardwareBuffer.create(
              /* width= */ 16,
              /* height= */ 16,
              /* format= */ HardwareBuffer.RGBA_8888,
              /* layers= */ 1,
              /* usage= */ 0);
    }
    firstPacket = createPacket(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    fakeFrameTimingEvaluator = new FakeFrameTimingEvaluator();
    fakeClock = new FakeClock(/* initialTimeMs= */ 0);
    videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            context,
            fakeFrameTimingEvaluator,
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ false);
    videoFrameReleaseControl.setClock(fakeClock);
    FakeFrameProcessor.Factory fakeFrameProcessorFactory =
        new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ false);
    frameProcessor =
        new CapturingFrameProcessor.Factory(fakeFrameProcessorFactory)
            .create(
                new NoOpFrameWriter(),
                /* listenerExecutor= */ directExecutor(),
                new FrameProcessor.Listener() {
                  @Override
                  public void onWakeup() {}

                  @Override
                  public void onError(VideoFrameProcessingException e) {}

                  @Override
                  public void onFrameProcessed(
                      Frame frame, @Nullable SyncFenceWrapper onCompleteFence) {}
                });
    compositionVideoPacketReleaseControl =
        new CompositionVideoPacketReleaseControl(
            videoFrameReleaseControl,
            frameProcessor,
            new Listener() {
              @Override
              public void onFrameProcessed() {}

              @Override
              public void onError(Exception e) {
                throw new IllegalStateException(e);
              }
            });
  }

  private ImmutableList<AsyncFrame> getLastFrames() {
    ImmutableList<Event> events = frameProcessor.getQueuedEvents();
    assertThat(events).isNotEmpty();
    Event lastEvent = events.get(events.size() - 1);
    assertThat(lastEvent).isInstanceOf(FramesEvent.class);
    return ((FramesEvent) lastEvent).frames;
  }

  @After
  public void tearDown() {
    if (placeholderBuffer != null) {
      placeholderBuffer.close();
    }
  }

  @Test
  public void onRender_releaseActionDrop_releasesFrame() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 49_999, /* sequencePresentationTimeUs= */ 49_999);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));

    compositionVideoPacketReleaseControl.queue(packet);
    // Render called at position 100ms, so the frame is >50ms late.
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));
    assertThat(releasedFrameTimestamps).containsExactly(packet.get(0).frame.getContentTimeUs());
  }

  @Test
  public void onRender_releaseActionTryAgainLater_keepsFrame() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 200_000, /* sequencePresentationTimeUs= */ 200_000);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));

    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void onRender_releaseActionImmediate_forwardsFrameDownstream()
      throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));

    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(
        /* ignoreReleaseTime= */ true, toFramesEvent(firstPacket), toFramesEvent(packet));
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void onRender_releaseActionSchedule_forwardsFrameDownstreamWithReleaseTime()
      throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 120_000, /* sequencePresentationTimeUs= */ 120_000);
    ImmutableList<AsyncFrame> expectedPacket =
        updatePacketWithReleaseTime(packet, /* releaseTimeNs= */ 120_000_000);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));

    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    // Update the release time of the first packet to match, to verify that scheduled release time
    // is correct.
    FramesEvent firstEvent = (FramesEvent) frameProcessor.getQueuedEvents().get(0);
    Frame firstFrame = firstEvent.frames.get(0).frame;
    long releaseTimeNs = (Long) firstFrame.getMetadata().get(Frame.KEY_DISPLAY_TIME_NS);
    ImmutableList<AsyncFrame> expectedFirstFrame =
        updatePacketWithReleaseTime(firstPacket, releaseTimeNs);
    assertOutputEvents(
        /* ignoreReleaseTime= */ false,
        toFramesEvent(expectedFirstFrame),
        toFramesEvent(expectedPacket));
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void onRender_forwardsFirstFrameImmediately() throws ExoPlaybackException {
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);

    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(packet));
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void queue_backwardSeekWithoutFlush_doesNotReleaseHeldFrames() {
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.queue(packet2);

    // Held frames are not released automatically on an implicit backwards seek.
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void queueWhenStopped_afterFlush_forwardsFirstFrameAfterFlushImmediately()
      throws ExoPlaybackException {
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 200_000, /* sequencePresentationTimeUs= */ 200_000);
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.onStopped();

    // The first frame is always released immediately, so queue and release it now.
    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    // The next frame after the flush should also be released immediately.
    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);
    compositionVideoPacketReleaseControl.queue(packet2);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(
        /* ignoreReleaseTime= */ true, toFramesEvent(packet1), toFramesEvent(packet2));
    // packet1 is not released yet because it is in-flight.
    assertThat(releasedFrameTimestamps).isEmpty();

    // Complete packet1
    AsyncFrame asyncFrame1 = getFirstQueuedFrameInPacket(0);
    compositionVideoPacketReleaseControl.onFrameProcessed(asyncFrame1.frame, null);
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);
  }

  @Test
  public void queueWhenStopped_withoutFlush_doesNotForwardFirstFrame() throws ExoPlaybackException {
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 200_000, /* sequencePresentationTimeUs= */ 200_000);
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.onStopped();

    // The first frame is always released immediately, so queue and release it now.
    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    compositionVideoPacketReleaseControl.queue(packet2);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(packet1));
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void queue_lowerPresentationTimeButHigherSequenceTime_doesNotFlush() {
    // Simulate a frame from the end of the first media item.
    ImmutableList<AsyncFrame> packet1 =
        createPacket(
            /* presentationTimeUs= */ 2_000_000, /* sequencePresentationTimeUs= */ 2_000_000);
    // Simulate a frame from the start of the second media item.
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 2_033_333);

    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.queue(packet2);

    // Because the sequence presentation time increased, the packet queue should not
    // interpret this as a backward seek, so it shouldn't flush/release the first packet.
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void queue_lowerPresentationTimeButHigherSequenceTime_forwardsFrameDownstream()
      throws ExoPlaybackException {
    // Simulate a frame from the end of the first media item.
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    // Simulate a frame from the start of the second media item.
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 220_000);
    ImmutableList<AsyncFrame> expectedPacket1 =
        updatePacketWithReleaseTime(packet1, /* releaseTimeNs= */ 120_000_000);
    ImmutableList<AsyncFrame> expectedPacket2 =
        updatePacketWithReleaseTime(packet2, /* releaseTimeNs= */ 220_000_000);
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));
    fakeClock.advanceTime(/* timeDiffMs= */ 100);

    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(
        /* ignoreReleaseTime= */ true, toFramesEvent(firstPacket), toFramesEvent(expectedPacket1));
    fakeClock.advanceTime(/* timeDiffMs= */ 100);

    compositionVideoPacketReleaseControl.queue(packet2);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 220_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertOutputEvents(
        /* ignoreReleaseTime= */ true,
        toFramesEvent(firstPacket),
        toFramesEvent(expectedPacket1),
        toFramesEvent(expectedPacket2));
  }

  @Test
  public void flushPrimarySequence_releasesHeldFramesAndResetsReleaseControl()
      throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));
    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.queue(packet2);
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();

    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
    // Only packet1 and packet2 (which were in queue) are released.
    // firstPacket (in-flight) is NOT released.
    assertThat(releasedFrameTimestamps)
        .containsExactly(
            packet1.get(0).frame.getContentTimeUs(), packet2.get(0).frame.getContentTimeUs())
        .inOrder();

    // Now complete the in-flight frame.
    AsyncFrame asyncFrame = getFirstQueuedFrameInPacket(0);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame.frame, /* releaseFence= */ null);

    // Now it should be released.
    assertThat(releasedFrameTimestamps)
        .containsExactly(
            packet1.get(0).frame.getContentTimeUs(),
            packet2.get(0).frame.getContentTimeUs(),
            firstPacket.get(0).frame.getContentTimeUs())
        .inOrder();
  }

  @Test
  public void flushSecondarySequence_isIgnored() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));
    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.queue(packet2);
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();

    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 1);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void isEnded_initially_returnsFalse() {
    assertThat(compositionVideoPacketReleaseControl.isEnded()).isFalse();
  }

  @Test
  public void queue_eosPacket_doesNotIsEndedWhenOnRenderNotCalled() {
    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    assertThat(compositionVideoPacketReleaseControl.isEnded()).isFalse();
  }

  @Test
  public void onRender_eosPacket_setsIsEndedTrue() throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();
    assertOutputEvents(/* ignoreReleaseTime= */ true, new EosEvent());
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void onRender_eosPacketAfterFrames_setsIsEndedTrue() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));

    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();
    assertOutputEvents(
        /* ignoreReleaseTime= */ true,
        toFramesEvent(firstPacket),
        toFramesEvent(packet),
        new EosEvent());
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void onRender_eosPacketBeforeFrames_doesNotSetIsEndedTrue() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    assertOutputEvents(/* ignoreReleaseTime= */ true, toFramesEvent(firstPacket));

    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(compositionVideoPacketReleaseControl.isEnded()).isFalse();
    assertOutputEvents(
        /* ignoreReleaseTime= */ true, toFramesEvent(firstPacket), toFramesEvent(packet));
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void onStarted_afterEos_doesNotFlushIsEndedToFalse() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();

    compositionVideoPacketReleaseControl.onStarted();

    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();
    assertOutputEvents(/* ignoreReleaseTime= */ true, new EosEvent());
  }

  @Test
  public void flushPrimarySequence_afterEos_resetsIsEndedToFalse() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();

    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);

    assertThat(compositionVideoPacketReleaseControl.isEnded()).isFalse();
    assertOutputEvents(/* ignoreReleaseTime= */ true, new EosEvent());
  }

  @Test
  public void resetSecondarySequence_afterEos_doesNotFlushIsEndedToFalse()
      throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();

    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 1);

    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();
    assertOutputEvents(/* ignoreReleaseTime= */ true, new EosEvent());
  }

  @Test
  public void onRender_emptyQueueWhenEnded_isEndedRemainsTrue() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(ImmutableList.of(END_OF_STREAM_ASYNC_FRAME));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();

    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 10_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime() + 10_000),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(compositionVideoPacketReleaseControl.isEnded()).isTrue();
    assertOutputEvents(/* ignoreReleaseTime= */ true, new EosEvent());
  }

  @Test
  public void onFrameProcessed_completionListenerCalled_releasesMatchingFrame() throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    ImmutableList<AsyncFrame> lastFrames = getLastFrames();
    assertThat(lastFrames).hasSize(1);
    AsyncFrame asyncFrame = lastFrames.get(0);
    assertThat(releasedFrameTimestamps).isEmpty();

    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame.frame, /* releaseFence= */ null);

    // With caching, the frame is still held in cache.
    assertThat(releasedFrameTimestamps).isEmpty();

    // Flushing clears the cache and releases the frame.
    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);
  }

  @Test
  public void onFrameProcessed_multipleFramesInFlight_releasesInOrderAndOutOfOrder()
      throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    ImmutableList<AsyncFrame> packet2 =
        createPacket(/* presentationTimeUs= */ 200_000, /* sequencePresentationTimeUs= */ 200_000);

    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    compositionVideoPacketReleaseControl.queue(packet2);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 200_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(releasedFrameTimestamps).isEmpty();

    ImmutableList<Event> events = frameProcessor.getQueuedEvents();
    assertThat(events).hasSize(2);
    AsyncFrame asyncFrame2 = ((FramesEvent) events.get(1)).frames.get(0);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame2.frame, /* releaseFence= */ null);

    // 200_000 is still in cache, so it is not released.
    assertThat(releasedFrameTimestamps).isEmpty();

    AsyncFrame asyncFrame1 = ((FramesEvent) events.get(0)).frames.get(0);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame1.frame, /* releaseFence= */ null);

    // 100_000 is not in cache, so it is released.
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);

    // Flushing clears cache and releases 200_000.
    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);
    assertThat(releasedFrameTimestamps).containsExactly(100_000L, 200_000L);
  }

  @Test
  public void onFrameProcessed_nonMatchingFrame_ignoresFrame() throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    Frame nonMatchingFrame =
        createPacket(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0).get(0).frame;

    compositionVideoPacketReleaseControl.onFrameProcessed(
        nonMatchingFrame, /* releaseFence= */ null);

    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void close_withQueuedPacket_releasesPacket() {
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    compositionVideoPacketReleaseControl.queue(packet);

    compositionVideoPacketReleaseControl.close();

    assertThat(releasedFrameTimestamps).containsExactly(100_000L);
  }

  @Test
  public void onRender_whenTryAgainLater_doesNotCallOnFrameReleasedIsFirstFrame()
      throws ExoPlaybackException {
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);
    compositionVideoPacketReleaseControl.queue(
        createPacket(/* presentationTimeUs= */ 1000, /* sequencePresentationTimeUs= */ 1000));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ 0,
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isTrue();
  }

  @Test
  public void onRender_whenReleasedImmediately_callsOnFrameReleasedIsFirstFrame()
      throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(
        createPacket(/* presentationTimeUs= */ 2000, /* sequencePresentationTimeUs= */ 2000));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ 0,
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isFalse();
  }

  @Test
  public void onRender_whenReleasedScheduled_callsOnFrameReleasedIsFirstFrame()
      throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);

    compositionVideoPacketReleaseControl.queue(
        createPacket(/* presentationTimeUs= */ 120_000, /* sequencePresentationTimeUs= */ 120_000));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 200_000);

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isFalse();
  }

  @Test
  public void onRender_whenDropped_doesNotCallOnFrameReleasedIsFirstFrame()
      throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED);
    fakeClock.advanceTime(/* timeDiffMs= */ 100);

    compositionVideoPacketReleaseControl.queue(
        createPacket(/* presentationTimeUs= */ 49_999, /* sequencePresentationTimeUs= */ 49_999));
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 200_000);

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isTrue();
  }

  @Test
  public void onFrameProcessed_afterFlush_releasesFrame() throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    compositionVideoPacketReleaseControl.queue(packet);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    AsyncFrame asyncFrame = getLastFrames().get(0);
    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);
    // Not released yet.
    assertThat(releasedFrameTimestamps).isEmpty();

    // Release the frame after flush.
    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame.frame, /* releaseFence= */ null);
    // Now it is released.
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);
  }

  @Test
  public void redraw_withNoCachedFrame_doesNotQueueDownstream() {
    compositionVideoPacketReleaseControl.redraw();

    assertThat(frameProcessor.getQueuedEvents()).isEmpty();
  }

  @Test
  public void redraw_afterFrameReleased_queuesFrameImmediately() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    // Verify first packet is sent downstream.
    assertThat(frameProcessor.getQueuedEvents()).hasSize(1);

    compositionVideoPacketReleaseControl.redraw();

    // Verify that the packet was queued again (size should be 2 now).
    ImmutableList<Event> events = frameProcessor.getQueuedEvents();
    assertThat(events).hasSize(2);
    AsyncFrame redrawnFrame = ((FramesEvent) events.get(1)).frames.get(0);
    assertFramesEqual(
        redrawnFrame.frame,
        ((FramesEvent) events.get(0)).frames.get(0).frame,
        /* ignoreReleaseTime= */ true);
  }

  @Test
  public void redraw_afterFlush_ignoresRedraw() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(frameProcessor.getQueuedEvents()).hasSize(1);

    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);
    compositionVideoPacketReleaseControl.redraw();

    // Verify no new frame is sent downstream.
    assertThat(frameProcessor.getQueuedEvents()).hasSize(1);
  }

  @Test
  public void redraw_afterReset_ignoresRedraw() throws ExoPlaybackException {
    compositionVideoPacketReleaseControl.onStarted();
    compositionVideoPacketReleaseControl.queue(firstPacket);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 0,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(frameProcessor.getQueuedEvents()).hasSize(1);

    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);
    compositionVideoPacketReleaseControl.redraw();

    // Verify no new frame is sent downstream.
    assertThat(frameProcessor.getQueuedEvents()).hasSize(1);
  }

  @Test
  public void onRender_normalPlaybackAndRedraw_managesRefCountsCorrectly() throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet0 =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 200_000, /* sequencePresentationTimeUs= */ 200_000);

    compositionVideoPacketReleaseControl.queue(packet0);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    AsyncFrame asyncFrame0 = getFirstQueuedFrameInPacket(0);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame0.frame, /* releaseFence= */ null);
    // 100_000 still referenced by redraw frame, not released
    assertThat(releasedFrameTimestamps).isEmpty();

    compositionVideoPacketReleaseControl.redraw();
    AsyncFrame redrawedAsyncFrame0 = getFirstQueuedFrameInPacket(1);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        redrawedAsyncFrame0.frame, /* releaseFence= */ null);
    // 100_000 replayed, but is still kept for redraw.
    assertThat(releasedFrameTimestamps).isEmpty();

    // queue packet1, it evicts packet0 from the cache
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 200_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    // Queueing frame1 should purge frame0 - thus releasing it.
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);

    AsyncFrame asyncFrame1 = getFirstQueuedFrameInPacket(2);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame1.frame, /* releaseFence= */ null);
    // 200_000 is still in-cache for redraw, so not released
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);

    // Flush clears the cache and releases the frame
    compositionVideoPacketReleaseControl.flush(/* sequenceIndex= */ 0);
    assertThat(releasedFrameTimestamps).containsExactly(100_000L, 200_000L);
  }

  @Test
  public void onRender_multipleRedrawsWhilePaused_managesRefCountsCorrectly() throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet0 =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);

    // Initial render
    compositionVideoPacketReleaseControl.queue(packet0);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        getFirstQueuedFrameInPacket(0).frame, /* releaseFence= */ null);
    assertThat(releasedFrameTimestamps).isEmpty();

    // Multiple redraws while paused
    // The frame should not be released because it'll be ready for redraw.
    compositionVideoPacketReleaseControl.redraw();
    compositionVideoPacketReleaseControl.onFrameProcessed(
        getFirstQueuedFrameInPacket(1).frame, /* releaseFence= */ null);
    assertThat(releasedFrameTimestamps).isEmpty();

    compositionVideoPacketReleaseControl.redraw();
    compositionVideoPacketReleaseControl.onFrameProcessed(
        getFirstQueuedFrameInPacket(2).frame, /* releaseFence= */ null);
    assertThat(releasedFrameTimestamps).isEmpty();

    compositionVideoPacketReleaseControl.redraw();
    compositionVideoPacketReleaseControl.onFrameProcessed(
        getFirstQueuedFrameInPacket(3).frame, /* releaseFence= */ null);
    assertThat(releasedFrameTimestamps).isEmpty();

    // Queueing the next packet should evict the first.
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 200_000, /* sequencePresentationTimeUs= */ 200_000);
    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 200_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);
  }

  @Test
  public void queue_downstreamFails_releasesRetainedFrames() throws Exception {
    FrameProcessor rejectQueueingFrameProcessor =
        new FrameProcessor() {
          @Override
          public boolean queue(List<AsyncFrame> frames) {
            return false;
          }

          @Override
          public void signalEndOfStream() {}

          @Override
          public void close() {}
        };

    CompositionVideoPacketReleaseControl releaseControl =
        new CompositionVideoPacketReleaseControl(
            videoFrameReleaseControl,
            rejectQueueingFrameProcessor,
            new Listener() {
              @Override
              public void onFrameProcessed() {}

              @Override
              public void onError(Exception e) {}
            });

    releaseControl.onStarted();

    ImmutableList<AsyncFrame> packet =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);

    releaseControl.queue(packet);

    // The downstream rejects, so the frame has ref-count 1, waiting to be released.
    releaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    assertThat(releasedFrameTimestamps).isEmpty();

    for (AsyncFrame frame : packet) {
      TransformerUtil.releaseIfNeeded(frame.frame, /* releaseFence= */ null);
    }

    assertThat(releasedFrameTimestamps).containsExactly(100_000L);
  }

  @Test
  public void redraw_frameInFlightWhenNextPacketQueued_doesNotReleaseFrameUntilProcessed()
      throws Exception {
    compositionVideoPacketReleaseControl.onStarted();
    ImmutableList<AsyncFrame> packet0 =
        createPacket(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    ImmutableList<AsyncFrame> packet1 =
        createPacket(/* presentationTimeUs= */ 200_000, /* sequencePresentationTimeUs= */ 200_000);

    compositionVideoPacketReleaseControl.queue(packet0);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 100_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);
    AsyncFrame asyncFrame0 = getFirstQueuedFrameInPacket(0);
    compositionVideoPacketReleaseControl.onFrameProcessed(
        asyncFrame0.frame, /* releaseFence= */ null);

    compositionVideoPacketReleaseControl.redraw();
    AsyncFrame replayedFrame0 = getFirstQueuedFrameInPacket(1);

    // Queue and render packet1 to evict packet0 from the lastQueuedPacket cache
    fakeClock.advanceTime(/* timeDiffMs= */ 100);
    compositionVideoPacketReleaseControl.queue(packet1);
    compositionVideoPacketReleaseControl.onRender(
        /* compositionTimePositionUs= */ 200_000,
        /* elapsedRealtimeUs= */ msToUs(fakeClock.elapsedRealtime()),
        /* compositionTimeOutputStreamStartPositionUs= */ 0);

    // Assert that frame0 is not released yet because replayedFrame0 is still in flight
    assertThat(releasedFrameTimestamps).isEmpty();

    compositionVideoPacketReleaseControl.onFrameProcessed(
        replayedFrame0.frame, /* releaseFence= */ null);
    assertThat(releasedFrameTimestamps).containsExactly(100_000L);
  }

  private AsyncFrame getFirstQueuedFrameInPacket(int index) {
    return ((FramesEvent) frameProcessor.getQueuedEvents().get(index)).frames.get(0);
  }

  private ImmutableList<AsyncFrame> createPacket(
      long presentationTimeUs, long sequencePresentationTimeUs) {
    if (SDK_INT < 28) {
      return createImagePlanesPacket(presentationTimeUs, sequencePresentationTimeUs);
    }
    DefaultHardwareBufferFrame commonFrame =
        new DefaultHardwareBufferFrame.Builder(
                checkNotNull(placeholderBuffer),
                directExecutor(),
                /* releaseCallback= */ () -> releasedFrameTimestamps.add(presentationTimeUs))
            .setContentTimeUs(sequencePresentationTimeUs)
            .setMetadata(
                ImmutableMap.of(
                    Frame.KEY_PRESENTATION_TIME_US,
                    presentationTimeUs,
                    Frame.KEY_DISPLAY_TIME_NS,
                    C.TIME_UNSET))
            .build();
    return ImmutableList.of(new AsyncFrame(commonFrame, /* acquireFence= */ null));
  }

  private ImmutableList<AsyncFrame> createImagePlanesPacket(
      long presentationTimeUs, long sequencePresentationTimeUs) {
    DefaultPlane plane =
        new DefaultPlane(ByteBuffer.allocateDirect(4), /* rowStride= */ 4, /* pixelStride= */ 4);
    DefaultImagePlanesFrame frame =
        new DefaultImagePlanesFrame.Builder(
                ImmutableList.of(plane),
                IMAGE_PLANES_FORMAT,
                directExecutor(),
                /* releaseCallback= */ () -> releasedFrameTimestamps.add(presentationTimeUs))
            .setContentTimeUs(sequencePresentationTimeUs)
            .setMetadata(
                ImmutableMap.of(
                    Frame.KEY_PRESENTATION_TIME_US,
                    presentationTimeUs,
                    Frame.KEY_DISPLAY_TIME_NS,
                    C.TIME_UNSET))
            .build();
    return ImmutableList.of(new AsyncFrame(frame, /* acquireFence= */ null));
  }

  private static FramesEvent toFramesEvent(List<AsyncFrame> packet) {
    return new FramesEvent(ImmutableList.copyOf(packet));
  }

  /** Verifies that the {@link #frameProcessor} received the expected {@link Event}. */
  private void assertOutputEvents(boolean ignoreReleaseTime, Event... expectedEvents) {
    ImmutableList<Event> queuedEvents = frameProcessor.getQueuedEvents();
    assertThat(queuedEvents).hasSize(expectedEvents.length);
    for (int i = 0; i < expectedEvents.length; i++) {
      Event receivedEvent = queuedEvents.get(i);
      Event expectedEvent = expectedEvents[i];
      assertThat(receivedEvent).isInstanceOf(expectedEvent.getClass());
      if (expectedEvent instanceof FramesEvent) {
        FramesEvent framesEvent = (FramesEvent) expectedEvent;
        assertThat(receivedEvent).isInstanceOf(FramesEvent.class);
        ImmutableList<AsyncFrame> receivedFrames = ((FramesEvent) receivedEvent).frames;
        ImmutableList<AsyncFrame> expectedFrames = framesEvent.frames;
        assertThat(receivedFrames).hasSize(expectedFrames.size());
        for (int j = 0; j < receivedFrames.size(); j++) {
          AsyncFrame receivedAsyncFrame = receivedFrames.get(j);
          AsyncFrame expectedAsyncFrame = expectedFrames.get(j);
          assertFramesEqual(receivedAsyncFrame.frame, expectedAsyncFrame.frame, ignoreReleaseTime);
        }
      }
    }
  }

  /** Verifies that the fields on the received and expected {@link Frame} are equal. */
  private static void assertFramesEqual(Frame received, Frame expected, boolean ignoreReleaseTime) {
    assertThat(received.getClass()).isEqualTo(expected.getClass());
    assertThat(received.getContentTimeUs()).isEqualTo(expected.getContentTimeUs());
    assertThat(received.getFormat()).isEqualTo(expected.getFormat());
    if (SDK_INT >= 26 && received instanceof DefaultHardwareBufferFrame) {
      DefaultHardwareBufferFrame receivedHardwareBufferFrame =
          (DefaultHardwareBufferFrame) received;
      DefaultHardwareBufferFrame expectedHardwareBufferFrame =
          (DefaultHardwareBufferFrame) expected;
      assertThat(receivedHardwareBufferFrame.getHardwareBuffer())
          .isEqualTo(expectedHardwareBufferFrame.getHardwareBuffer());
      assertThat(receivedHardwareBufferFrame.getInternalImage())
          .isEqualTo(expectedHardwareBufferFrame.getInternalImage());
    } else if (received instanceof DefaultImagePlanesFrame) {
      DefaultImagePlanesFrame receivedImagePlanesFrame = (DefaultImagePlanesFrame) received;
      DefaultImagePlanesFrame expectedImagePlanesFrame = (DefaultImagePlanesFrame) expected;
      assertThat(receivedImagePlanesFrame.getPlanes())
          .isEqualTo(expectedImagePlanesFrame.getPlanes());
      assertThat(receivedImagePlanesFrame.getInternalImage())
          .isEqualTo(expectedImagePlanesFrame.getInternalImage());
    } else {
      throw new IllegalArgumentException("Unsupported frame type: " + received);
    }

    Long receivedPresentationTimeUs =
        (Long) received.getMetadata().get(Frame.KEY_PRESENTATION_TIME_US);
    Long expectedPresentationTimeUs =
        (Long) expected.getMetadata().get(Frame.KEY_PRESENTATION_TIME_US);
    assertThat(receivedPresentationTimeUs).isEqualTo(expectedPresentationTimeUs);

    if (!ignoreReleaseTime) {
      Long receivedReleaseTimeNs = (Long) received.getMetadata().get(Frame.KEY_DISPLAY_TIME_NS);
      Long expectedReleaseTimeNs = (Long) expected.getMetadata().get(Frame.KEY_DISPLAY_TIME_NS);
      assertThat(receivedReleaseTimeNs).isEqualTo(expectedReleaseTimeNs);
    }
  }

  private static ImmutableList<AsyncFrame> updatePacketWithReleaseTime(
      ImmutableList<AsyncFrame> packet, long releaseTimeNs) {
    ImmutableList.Builder<AsyncFrame> updatedPacketBuilder = new ImmutableList.Builder<>();
    for (AsyncFrame asyncFrame : packet) {
      ImmutableMap.Builder<String, Object> metadataBuilder =
          ImmutableMap.<String, Object>builder().putAll(asyncFrame.frame.getMetadata());
      metadataBuilder.put(Frame.KEY_DISPLAY_TIME_NS, releaseTimeNs);
      ImmutableMap<String, Object> updatedMetadata = metadataBuilder.buildKeepingLast();
      Frame updatedFrame;
      if (SDK_INT >= 26 && asyncFrame.frame instanceof DefaultHardwareBufferFrame) {
        DefaultHardwareBufferFrame commonFrame = (DefaultHardwareBufferFrame) asyncFrame.frame;
        updatedFrame =
            new DefaultHardwareBufferFrame.Builder(commonFrame.getHardwareBuffer())
                .setFormat(commonFrame.getFormat())
                .setContentTimeUs(commonFrame.getContentTimeUs())
                .setMetadata(updatedMetadata)
                .setInternalImage(commonFrame.getInternalImage())
                .build();
      } else if (asyncFrame.frame instanceof DefaultImagePlanesFrame) {
        DefaultImagePlanesFrame imagePlanesFrame = (DefaultImagePlanesFrame) asyncFrame.frame;
        updatedFrame =
            new DefaultImagePlanesFrame.Builder(
                    imagePlanesFrame.getPlanes(), imagePlanesFrame.getFormat())
                .setContentTimeUs(imagePlanesFrame.getContentTimeUs())
                .setMetadata(updatedMetadata)
                .setInternalImage(imagePlanesFrame.getInternalImage())
                .build();
      } else {
        throw new IllegalArgumentException("Unsupported frame type: " + asyncFrame.frame);
      }
      updatedPacketBuilder.add(new AsyncFrame(updatedFrame, asyncFrame.acquireFence));
    }
    return updatedPacketBuilder.build();
  }

  /** Empty {@link FrameWriter} implementation the returns no frames and always succeeds. */
  private static final class NoOpFrameWriter implements FrameWriter {
    @Override
    public Info getInfo() {
      return (format, usage) -> true;
    }

    @Override
    public void configure(Format format, @Frame.Usage long usage) {}

    @Override
    public @Nullable AsyncFrame dequeueInputFrame(
        Executor wakeupExecutor, Runnable wakeupListener) {
      return null;
    }

    @Override
    public void queueInputFrame(Frame frame, @Nullable SyncFenceWrapper writeCompleteFence) {}

    @Override
    public void signalEndOfStream() {}

    @Override
    public void close() {}
  }

  /**
   * A fake {@link FrameTimingEvaluator} for testing, that by default does not skip or force an
   * early release of frames.
   *
   * <p>Drops frames if they are more than 50ms late.
   */
  private static final class FakeFrameTimingEvaluator implements FrameTimingEvaluator {

    private final long lateThresholdUs;

    private FakeFrameTimingEvaluator() {
      this.lateThresholdUs = -50_000L;
    }

    @Override
    public boolean shouldForceReleaseFrame(long earlyUs, long elapsedSinceLastReleaseUs) {
      return false;
    }

    @Override
    public boolean shouldDropFrame(long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
      return earlyUs < lateThresholdUs;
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
}
