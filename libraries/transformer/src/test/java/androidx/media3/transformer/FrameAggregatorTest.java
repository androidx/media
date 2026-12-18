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
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX;
import static androidx.media3.transformer.Composition.KEY_COMPOSITION_ITEM_INDEX;
import static androidx.media3.transformer.FrameAggregator.STRATEGY_EXPECT_NO_FRAMES;
import static androidx.media3.transformer.FrameAggregator.STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET;
import static androidx.media3.transformer.FrameAggregator.STRATEGY_MATCH_FRAME_CLOSEST_TO_TARGET;
import static androidx.media3.transformer.TransformerUtil.END_OF_STREAM_ASYNC_FRAME;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;

import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.util.Rational;
import androidx.media3.common.Format;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame.DefaultPlane;
import androidx.media3.common.video.Frame;
import androidx.media3.transformer.FrameAggregator.AggregationStrategy;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Iterables;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link FrameAggregator}. */
@RunWith(AndroidJUnit4.class)
@Config(sdk = Config.ALL_SDKS) // TODO(b/507008072): Remove when ALL_SDKS is the default.
public class FrameAggregatorTest {

  private static final Format IMAGE_PLANES_FORMAT =
      new Format.Builder().setWidth(1).setHeight(1).setPixelFormat(PixelFormat.RGBA_8888).build();

  /**
   * The set of timestamps that have been released. This is a List in order to preserve duplicates,
   * but the order in which frames are released is not tested.
   */
  private List<Long> releasedFrameTimestamps;

  private ArrayList<List<AsyncFrame>> outputFrames;
  private ArrayList<Integer> flushedSequences;
  private @Nullable HardwareBuffer placeholderBuffer;

  @Before
  public void setUp() {
    releasedFrameTimestamps = new ArrayList<>();
    outputFrames = new ArrayList<>();
    flushedSequences = new ArrayList<>();
    if (SDK_INT >= 28) {
      placeholderBuffer =
          HardwareBuffer.create(
              /* width= */ 16,
              /* height= */ 16,
              /* format= */ HardwareBuffer.RGBA_8888,
              /* layers= */ 1,
              /* usage= */ 0);
    }
  }

  @After
  public void tearDown() {
    if (placeholderBuffer != null) {
      placeholderBuffer.close();
    }
  }

  @Test
  public void constructor_withZeroSequences_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new FrameAggregator(
                /* numSequences= */ 0,
                /* frameRate= */ null,
                /* downstreamConsumer= */ this::recordOutputFrames,
                /* onFlush= */ flushedSequences::add));
  }

  @Test
  public void constructor_withNegativeNumSequences_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new FrameAggregator(
                /* numSequences= */ -1,
                /* frameRate= */ null,
                /* downstreamConsumer= */ this::recordOutputFrames,
                /* onFlush= */ flushedSequences::add));
  }

  @Test
  public void queueFrame_withInvalidSequenceIndex_throwsIllegalArgumentException() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    AsyncFrame frame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    assertThrows(IllegalArgumentException.class, () -> frameAggregator.queueFrame(frame, 2));
  }

  @Test
  public void queueFrame_singleSequence_passesFramesThrough() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    AsyncFrame frame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame frame2 =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);

    frameAggregator.queueFrame(frame1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(frame2, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(0)).containsExactly(frame1);
    assertThat(outputFrames.get(1)).containsExactly(frame2);
  }

  @Test
  public void queueFrame_waitsForAllSequencesBeforeAggregating() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);

    // Should not output a frame yet because the secondary sequence is missing.
    assertThat(outputFrames).isEmpty();

    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame));
  }

  @Test
  public void queueFrame_retentionDisabled_dropsSecondaryFramesWithEarlierPresentationTimeUs() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 50, /* sequencePresentationTimeUs= */ 50);
    AsyncFrame secondaryFrame2 =
        createFrame(/* presentationTimeUs= */ 80, /* sequencePresentationTimeUs= */ 80);
    AsyncFrame secondaryFrame3 =
        createFrame(/* presentationTimeUs= */ 110, /* sequencePresentationTimeUs= */ 110);

    frameAggregator.queueFrame(secondaryFrame1, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame2, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);

    // Frames before the primary frame should be dropped and released.
    assertThat(releasedFrameTimestamps)
        .containsExactly(
            getPresentationTimeUs(secondaryFrame1), getPresentationTimeUs(secondaryFrame2));
    assertThat(outputFrames).isEmpty();

    frameAggregator.queueFrame(secondaryFrame3, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame3));
  }

  @Test
  public void queueFrame_selectsSecondaryFrameWithEqualPresentationTimeUs() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 199, /* sequencePresentationTimeUs= */ 199);
    AsyncFrame secondaryFrame2 =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    AsyncFrame secondaryFrame3 =
        createFrame(/* presentationTimeUs= */ 201, /* sequencePresentationTimeUs= */ 201);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame1, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame2, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame3, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame2));
    assertThat(releasedFrameTimestamps).containsExactly(getPresentationTimeUs(secondaryFrame1));
  }

  @Test
  public void queueFrame_retentionDisabled_selectsSecondaryFrameWithGreaterPresentationTimeUs() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 199, /* sequencePresentationTimeUs= */ 199);
    AsyncFrame secondaryFrame2 =
        createFrame(/* presentationTimeUs= */ 201, /* sequencePresentationTimeUs= */ 201);
    AsyncFrame secondaryFrame3 =
        createFrame(/* presentationTimeUs= */ 202, /* sequencePresentationTimeUs= */ 202);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame1, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame2, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame3, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame2));
    assertThat(releasedFrameTimestamps).containsExactly(getPresentationTimeUs(secondaryFrame1));
  }

  @Test
  public void queueFrame_previousFrameCloserThanNextCandidate_selectsPreviousFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    // 199 is 1us before the target, 205 is 5us after it.
    AsyncFrame secondaryFrameBefore =
        createFrame(
            /* presentationTimeUs= */ 199,
            /* sequencePresentationTimeUs= */ 199,
            /* sequenceIndex= */ 1);
    AsyncFrame secondaryFrameAfter =
        createFrame(
            /* presentationTimeUs= */ 205,
            /* sequencePresentationTimeUs= */ 205,
            /* sequenceIndex= */ 1);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    // The earlier frame is retained rather than matched, because a closer frame might follow.
    frameAggregator.queueFrame(secondaryFrameBefore, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrameAfter, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrameBefore));
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void queueFrame_framesWithEqualDistanceToTarget_selectsPreviousFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 50, /* sequencePresentationTimeUs= */ 50);
    // Both 40 and 60 have an absolute distance of 10 from target 50.
    AsyncFrame secondaryFramePrevious =
        createFrame(
            /* presentationTimeUs= */ 40,
            /* sequencePresentationTimeUs= */ 40,
            /* sequenceIndex= */ 1);
    AsyncFrame secondaryFrameNext =
        createFrame(
            /* presentationTimeUs= */ 60,
            /* sequencePresentationTimeUs= */ 60,
            /* sequenceIndex= */ 1);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFramePrevious, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrameNext, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> outputPacket = outputFrames.get(0);
    assertThat(getPresentationTimeUs(outputPacket.get(1))).isEqualTo(40);
  }

  @Test
  public void queueFrame_noCandidateAtOrAfterTargetTime_retainsPreviousFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame0 =
        createFrame(/* presentationTimeUs= */ 40, /* sequencePresentationTimeUs= */ 40);
    AsyncFrame secondaryFrame =
        createFrame(
            /* presentationTimeUs= */ 40,
            /* sequencePresentationTimeUs= */ 40,
            /* sequenceIndex= */ 1);
    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 50, /* sequencePresentationTimeUs= */ 50);

    frameAggregator.queueFrame(primaryFrame0, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(primaryFrame1, /* sequenceIndex= */ 0);

    // Primary 40 and secondary 40 are output. When primary advances to 50, secondary frame 40 is
    // still retained in the queue awaiting future candidates and not released.
    assertThat(outputFrames).hasSize(1);
    assertThat(getPresentationTimeUs(outputFrames.get(0).get(1))).isEqualTo(40);
    assertThat(releasedFrameTimestamps).doesNotContain(40L);
  }

  @Test
  public void
      queueFrame_multiplePastFramesWithCloserCandidate_discardsOlderFramesAndMatchesCandidate() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 35, /* sequencePresentationTimeUs= */ 35);
    AsyncFrame secondaryFrame10 =
        createFrame(
            /* presentationTimeUs= */ 10,
            /* sequencePresentationTimeUs= */ 10,
            /* sequenceIndex= */ 1);
    AsyncFrame secondaryFrame20 =
        createFrame(
            /* presentationTimeUs= */ 20,
            /* sequencePresentationTimeUs= */ 20,
            /* sequenceIndex= */ 1);
    AsyncFrame secondaryFrame30 =
        createFrame(
            /* presentationTimeUs= */ 30,
            /* sequencePresentationTimeUs= */ 30,
            /* sequenceIndex= */ 1);
    AsyncFrame secondaryFrame36 =
        createFrame(
            /* presentationTimeUs= */ 36,
            /* sequencePresentationTimeUs= */ 36,
            /* sequenceIndex= */ 1);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame10, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame20, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame30, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondaryFrame36, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> outputPacket = outputFrames.get(0);
    assertThat(getPresentationTimeUs(outputPacket.get(1))).isEqualTo(36);
    assertThat(releasedFrameTimestamps).containsAtLeast(10L, 20L, 30L);
  }

  @Test
  public void queueFrame_upsampling_reusesFutureSecondaryFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame primaryFrame2 =
        createFrame(/* presentationTimeUs= */ 101, /* sequencePresentationTimeUs= */ 101);
    AsyncFrame primaryFrame3 =
        createFrame(/* presentationTimeUs= */ 102, /* sequencePresentationTimeUs= */ 102);
    AsyncFrame secondaryFrame =
        createFrame(/* presentationTimeUs= */ 102, /* sequencePresentationTimeUs= */ 102);

    frameAggregator.queueFrame(primaryFrame1, 0);
    frameAggregator.queueFrame(primaryFrame2, 0);
    frameAggregator.queueFrame(primaryFrame3, 0);

    // Aggregator must wait for a frame >= target timestamps
    assertThat(outputFrames).isEmpty();

    frameAggregator.queueFrame(secondaryFrame, 1);

    assertThat(outputFrames).hasSize(3);
    assertThat(getPresentationTimeUs(outputFrames.get(0).get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame));
    assertThat(getPresentationTimeUs(outputFrames.get(1).get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame));
    assertThat(getPresentationTimeUs(outputFrames.get(2).get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame));
  }

  @Test
  public void queueFrame_downsamplingAndRetentionDisabled_dropsIntermediateFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 102, /* sequencePresentationTimeUs= */ 102);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame2 =
        createFrame(/* presentationTimeUs= */ 101, /* sequencePresentationTimeUs= */ 101);
    AsyncFrame secondaryFrame3 =
        createFrame(/* presentationTimeUs= */ 102, /* sequencePresentationTimeUs= */ 102);

    frameAggregator.queueFrame(primaryFrame, 0);
    frameAggregator.queueFrame(secondaryFrame1, 1);
    frameAggregator.queueFrame(secondaryFrame2, 1);

    // Frames 100 and 101 are strictly in the past for target 102. They should be dropped.
    assertThat(outputFrames).isEmpty();
    assertThat(releasedFrameTimestamps)
        .containsExactly(
            getPresentationTimeUs(secondaryFrame1), getPresentationTimeUs(secondaryFrame2));

    frameAggregator.queueFrame(secondaryFrame3, 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame3));
  }

  @Test
  public void queueFrame_mismatchedDuration_omitsEndedSecondary() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame primaryFrame2 =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    AsyncFrame secondaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(primaryFrame1, 0);
    frameAggregator.queueFrame(secondaryFrame, 1);

    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).hasSize(2);

    // Secondary sequence ends earlier than primary.
    frameAggregator.queueEndOfStream(1);
    frameAggregator.queueFrame(primaryFrame2, 0);

    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(1)).containsExactly(primaryFrame2);
  }

  @Test
  public void queueFrame_throughputStress_1fpsSecondary() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    // Queue one second of primary frames (30 packets).
    for (int i = 0; i < 30; i++) {
      long presentationTimeUs = i * 33333L;
      frameAggregator.queueFrame(
          createFrame(presentationTimeUs, /* sequencePresentationTimeUs= */ presentationTimeUs), 0);
    }

    // Pipeline is stalled waiting for the secondary frame.
    assertThat(outputFrames).isEmpty();

    // Arrival of the secondary frame triggers a burst of all 30 pending packets.
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 1000000L, /* sequencePresentationTimeUs= */ 1000000L),
        1);

    assertThat(outputFrames).hasSize(30);
    // Every primary frame in the first second paired with the 1s secondary frame.
    for (int i = 0; i < 30; i++) {
      assertThat(getPresentationTimeUs(outputFrames.get(i).get(1))).isEqualTo(1000000L);
    }
  }

  @Test
  public void queueFrame_interleavedTimestampsAndRetentionDisabled_aggregatesCorrectly() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    // Simulate ~30fps for primary sequence
    long[] primaryTimestampsUs = {0, 33_333, 66_667, 100_000, 133_333, 166_667, 200_000};
    // Simulate ~20fps for secondary sequence
    long[] secondaryTimestampsUs = {0, 50_000, 100_000, 150_000, 200_000};
    long[] expectedSecondaryMatches = {0, 50_000, 100_000, 100_000, 150_000, 200_000, 200_000};
    int primaryIndex = 0;
    int secondaryIndex = 0;

    // Iterate through both lists and queue the frames in chronological order
    // simulating two sequences working normally.
    while (primaryIndex < primaryTimestampsUs.length
        || secondaryIndex < secondaryTimestampsUs.length) {
      long nextPrimaryUs =
          primaryIndex < primaryTimestampsUs.length
              ? primaryTimestampsUs[primaryIndex]
              : Long.MAX_VALUE;
      long nextSecondaryUs =
          secondaryIndex < secondaryTimestampsUs.length
              ? secondaryTimestampsUs[secondaryIndex]
              : Long.MAX_VALUE;
      if (nextPrimaryUs <= nextSecondaryUs) {
        frameAggregator.queueFrame(
            createFrame(
                /* presentationTimeUs= */ nextPrimaryUs,
                /* sequencePresentationTimeUs= */ nextPrimaryUs),
            /* sequenceIndex= */ 0);
        primaryIndex++;
      } else {
        frameAggregator.queueFrame(
            createFrame(
                /* presentationTimeUs= */ nextSecondaryUs,
                /* sequencePresentationTimeUs= */ nextSecondaryUs),
            /* sequenceIndex= */ 1);
        secondaryIndex++;
      }
    }

    assertThat(outputFrames).hasSize(primaryTimestampsUs.length);
    for (int i = 0; i < primaryTimestampsUs.length; i++) {
      List<AsyncFrame> aggregatedPacket = outputFrames.get(i);
      assertThat(getPresentationTimeUs(aggregatedPacket.get(0))).isEqualTo(primaryTimestampsUs[i]);
      assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
          .isEqualTo(expectedSecondaryMatches[i]);
    }
  }

  @Test
  public void queueFrame_interleavedTimestamps_selectsClosestSecondaryFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    // Simulate ~30fps for primary sequence
    long[] primaryTimestampsUs = {0, 33_333, 66_667, 100_000, 133_333, 166_667, 200_000};
    // Simulate ~20fps for secondary sequence
    long[] secondaryTimestampsUs = {0, 50_000, 100_000, 150_000, 200_000};
    // Each primary frame is matched with the secondary frame closest to it in time, which is the
    // earlier one when both neighbours are equidistant.
    long[] expectedSecondaryMatches = {0, 50_000, 50_000, 100_000, 150_000, 150_000, 200_000};
    int primaryIndex = 0;
    int secondaryIndex = 0;

    // Iterate through both lists and queue the frames in chronological order
    // simulating two sequences working normally.
    while (primaryIndex < primaryTimestampsUs.length
        || secondaryIndex < secondaryTimestampsUs.length) {
      long nextPrimaryUs =
          primaryIndex < primaryTimestampsUs.length
              ? primaryTimestampsUs[primaryIndex]
              : Long.MAX_VALUE;
      long nextSecondaryUs =
          secondaryIndex < secondaryTimestampsUs.length
              ? secondaryTimestampsUs[secondaryIndex]
              : Long.MAX_VALUE;
      if (nextPrimaryUs <= nextSecondaryUs) {
        frameAggregator.queueFrame(
            createFrame(
                /* presentationTimeUs= */ nextPrimaryUs,
                /* sequencePresentationTimeUs= */ nextPrimaryUs),
            /* sequenceIndex= */ 0);
        primaryIndex++;
      } else {
        frameAggregator.queueFrame(
            createFrame(
                /* presentationTimeUs= */ nextSecondaryUs,
                /* sequencePresentationTimeUs= */ nextSecondaryUs),
            /* sequenceIndex= */ 1);
        secondaryIndex++;
      }
    }

    assertThat(outputFrames).hasSize(primaryTimestampsUs.length);
    for (int i = 0; i < primaryTimestampsUs.length; i++) {
      List<AsyncFrame> aggregatedPacket = outputFrames.get(i);
      assertThat(getPresentationTimeUs(aggregatedPacket.get(0))).isEqualTo(primaryTimestampsUs[i]);
      assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
          .isEqualTo(expectedSecondaryMatches[i]);
    }
  }

  @Test
  public void queueFrame_withStallsAndRetentionDisabled_waitsForMissingFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    long[] primaryUs = {0, 33_333, 66_667, 100_000};
    long[] secondaryUs = {0, 50_000, 100_000};

    // Queue first frames, expect immediate output
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ primaryUs[0], /* sequencePresentationTimeUs= */ primaryUs[0]),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ secondaryUs[0],
            /* sequencePresentationTimeUs= */ secondaryUs[0]),
        /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);

    // Intentionally add a stall: Queue primary frames faster than secondary
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ primaryUs[1], /* sequencePresentationTimeUs= */ primaryUs[1]),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ primaryUs[2], /* sequencePresentationTimeUs= */ primaryUs[2]),
        /* sequenceIndex= */ 0);

    // Assert pipeline is stalled waiting for secondary frame
    assertThat(outputFrames).hasSize(1);

    // Queue secondary frame, resolving the stall for one primary frame
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ secondaryUs[1],
            /* sequencePresentationTimeUs= */ secondaryUs[1]),
        /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(2);

    // Queue next secondary frame, resolving the stall for the other primary frame
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ secondaryUs[2],
            /* sequencePresentationTimeUs= */ secondaryUs[2]),
        /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(3);

    // Secondary sequence is now ahead. It stalls waiting for the next primary.
    // Queue primary frame, resolving the stall
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ primaryUs[3], /* sequencePresentationTimeUs= */ primaryUs[3]),
        /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(4);
    assertThat(getPresentationTimeUs(outputFrames.get(0).get(1))).isEqualTo(secondaryUs[0]);
    assertThat(getPresentationTimeUs(outputFrames.get(1).get(1))).isEqualTo(secondaryUs[1]);
    assertThat(getPresentationTimeUs(outputFrames.get(2).get(1))).isEqualTo(secondaryUs[2]);
    assertThat(getPresentationTimeUs(outputFrames.get(3).get(1))).isEqualTo(secondaryUs[2]);
  }

  @Test
  public void queueFrame_multiItemPrimarySequenceAndRetentionDisabled_matchesUsingSequenceTime() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    // Primary Sequence with two items:
    // Item 1: presentation time 0 -> 33_333, sequence time 0 -> 33_333
    AsyncFrame primary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame primary2 =
        createFrame(/* presentationTimeUs= */ 33_333, /* sequencePresentationTimeUs= */ 33_333);
    // Item 2: presentation time resets to 0 -> 33_333, sequence time continues 66_667 -> 100_000
    AsyncFrame primary3 =
        createFrame(
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 66_667,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 1);
    AsyncFrame primary4 =
        createFrame(
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 100_000,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 1);
    // Secondary Sequence with one item
    AsyncFrame secondary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame secondary2 =
        createFrame(/* presentationTimeUs= */ 50_000, /* sequencePresentationTimeUs= */ 50_000);
    AsyncFrame secondary3 =
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);

    frameAggregator.queueFrame(primary1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primary2, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primary3, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primary4, /* sequenceIndex= */ 0);
    // Matches primary 0 with secondary 0
    frameAggregator.queueFrame(secondary1, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0).get(0).frame.getContentTimeUs()).isEqualTo(0);
    assertThat(outputFrames.get(0).get(1).frame.getContentTimeUs()).isEqualTo(0);

    // Matches primary 33_333 with secondary 50_000
    frameAggregator.queueFrame(secondary2, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(1).get(0).frame.getContentTimeUs()).isEqualTo(33_333);
    assertThat(outputFrames.get(1).get(1).frame.getContentTimeUs()).isEqualTo(50_000);

    // Matches primary 66_667 with secondary 100_000, and primary 100_000 with secondary 100_000
    frameAggregator.queueFrame(secondary3, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(4);
    assertThat(outputFrames.get(2).get(0).frame.getContentTimeUs()).isEqualTo(66_667);
    assertThat(outputFrames.get(2).get(1).frame.getContentTimeUs()).isEqualTo(100_000);
    assertThat(outputFrames.get(3).get(0).frame.getContentTimeUs()).isEqualTo(100_000);
    assertThat(outputFrames.get(3).get(1).frame.getContentTimeUs()).isEqualTo(100_000);
  }

  @Test
  public void queueFrame_multiItemSecondarySequenceAndRetentionDisabled_matchesUsingSequenceTime() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    // Primary Sequence with one item spanning the whole duration
    AsyncFrame primary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame primary2 =
        createFrame(/* presentationTimeUs= */ 50_000, /* sequencePresentationTimeUs= */ 50_000);
    AsyncFrame primary3 =
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    // Secondary Sequence with two items:
    // Item 1: presentation time 0 -> 33_333, sequence time 0 -> 33_333
    AsyncFrame secondary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame secondary2 =
        createFrame(/* presentationTimeUs= */ 33_333, /* sequencePresentationTimeUs= */ 33_333);
    // Item 2: presentation time resets to 0 -> 33_333, sequence time continues 66_667 -> 100_000
    AsyncFrame secondary3 =
        createFrame(
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 66_667,
            /* sequenceIndex= */ 1,
            /* itemIndex= */ 1);
    AsyncFrame secondary4 =
        createFrame(
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 100_000,
            /* sequenceIndex= */ 1,
            /* itemIndex= */ 1);

    // Queue primary frames
    frameAggregator.queueFrame(primary1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primary2, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primary3, /* sequenceIndex= */ 0);
    // Matches primary 0 with secondary 0
    frameAggregator.queueFrame(secondary1, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0).get(0).frame.getContentTimeUs()).isEqualTo(0);
    assertThat(outputFrames.get(0).get(1).frame.getContentTimeUs()).isEqualTo(0);

    frameAggregator.queueFrame(secondary2, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondary3, /* sequenceIndex= */ 1);

    // secondary2 (33_333) < primary2 (50_000), so it gets dropped.
    // secondary3 (66_667) >= primary2 (50_000), so it correctly matches.
    // If we relied on the reset presentation time, secondary3's `0` would be dropped!
    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(1).get(0).frame.getContentTimeUs()).isEqualTo(50_000);
    assertThat(outputFrames.get(1).get(1).frame.getContentTimeUs()).isEqualTo(66_667);

    // Matches primary 100_000 with secondary 100_000
    frameAggregator.queueFrame(secondary4, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(3);
    assertThat(outputFrames.get(2).get(0).frame.getContentTimeUs()).isEqualTo(100_000);
    assertThat(outputFrames.get(2).get(1).frame.getContentTimeUs()).isEqualTo(100_000);
  }

  @Test
  public void queueFrame_multiItemSecondarySequence_matchesClosestUsingSequenceTime() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    // Primary Sequence with one item spanning the whole duration
    AsyncFrame primary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame primary2 =
        createFrame(/* presentationTimeUs= */ 50_000, /* sequencePresentationTimeUs= */ 50_000);
    AsyncFrame primary3 =
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    // Secondary Sequence with two items:
    // Item 1: presentation time 0 -> 33_333, sequence time 0 -> 33_333
    AsyncFrame secondary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame secondary2 =
        createFrame(/* presentationTimeUs= */ 33_333, /* sequencePresentationTimeUs= */ 33_333);
    // Item 2: presentation time resets to 0 -> 33_333, sequence time continues 66_667 -> 100_000
    AsyncFrame secondary3 =
        createFrame(
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 66_667,
            /* sequenceIndex= */ 1,
            /* itemIndex= */ 1);
    AsyncFrame secondary4 =
        createFrame(
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 100_000,
            /* sequenceIndex= */ 1,
            /* itemIndex= */ 1);

    frameAggregator.queueFrame(primary1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primary2, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primary3, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondary1, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondary2, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondary3, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(secondary4, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(3);
    assertThat(outputFrames.get(0).get(0).frame.getContentTimeUs()).isEqualTo(0);
    assertThat(outputFrames.get(0).get(1).frame.getContentTimeUs()).isEqualTo(0);
    // secondary2 (33_333) and secondary3 (66_667) are equidistant from primary2 (50_000), so the
    // earlier one is selected even though it precedes the primary frame. The selection spans the
    // item boundary because it uses sequence time, not the presentation time that resets to 0.
    assertThat(outputFrames.get(1).get(0).frame.getContentTimeUs()).isEqualTo(50_000);
    assertThat(outputFrames.get(1).get(1).frame.getContentTimeUs()).isEqualTo(33_333);
    assertThat(outputFrames.get(2).get(0).frame.getContentTimeUs()).isEqualTo(100_000);
    assertThat(outputFrames.get(2).get(1).frame.getContentTimeUs()).isEqualTo(100_000);
  }

  @Test
  public void close_releasesAllHeldFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 3,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 3);
    AsyncFrame frame0 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame frame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame frame2 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame frame3 =
        createFrame(/* presentationTimeUs= */ 150, /* sequencePresentationTimeUs= */ 150);
    AsyncFrame frame4 =
        createFrame(/* presentationTimeUs= */ 150, /* sequencePresentationTimeUs= */ 150);

    frameAggregator.queueFrame(frame0, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(frame1, /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(frame2, /* sequenceIndex= */ 2);
    frameAggregator.queueFrame(frame3, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(frame4, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(3);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(frame0));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(frame1));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(2)))
        .isEqualTo(getPresentationTimeUs(frame2));

    frameAggregator.close();

    assertThat(releasedFrameTimestamps)
        .containsExactly(getPresentationTimeUs(frame3), getPresentationTimeUs(frame4));
    assertThat(outputFrames).hasSize(1);
  }

  @Test
  public void close_withRetainedPreviousFrame_releasesRetainedFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame =
        createFrame(
            /* presentationTimeUs= */ 30,
            /* sequencePresentationTimeUs= */ 30,
            /* sequenceIndex= */ 1);
    // The secondary frame is retained rather than matched, because a closer candidate might still
    // arrive.
    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);

    frameAggregator.close();

    assertThat(outputFrames).isEmpty();
    assertThat(releasedFrameTimestamps).containsExactly(100L, 30L);
  }

  @Test
  public void registerSequence_afterClose_throwsIllegalStateException() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);

    frameAggregator.close();

    assertThrows(
        IllegalStateException.class,
        () ->
            frameAggregator.registerSequence(
                /* sequenceIndex= */ 0, STRATEGY_MATCH_FRAME_CLOSEST_TO_TARGET));
  }

  @Test
  public void queueFrame_afterClose_releasesFrameImmediately() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    frameAggregator.close();

    AsyncFrame frame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0);

    assertThat(outputFrames).isEmpty();
    assertThat(releasedFrameTimestamps).containsExactly(getPresentationTimeUs(frame));
  }

  @Test
  public void queueEndOfStream_afterClose_isIgnored() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    frameAggregator.close();

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);

    assertThat(outputFrames).isEmpty();
  }

  @Test
  public void flush_afterClose_isIgnored() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    frameAggregator.close();

    frameAggregator.flush(/* sequenceIndex= */ 0);

    assertThat(flushedSequences).isEmpty();
  }

  @Test
  public void flush_thenQueueFramesWithEarlierPresentationTimeUs_aggregatesCorrectly() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(primaryFrame1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame1, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket1 = outputFrames.get(0);
    assertThat(aggregatedPacket1).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket1.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame1));
    assertThat(getPresentationTimeUs(aggregatedPacket1.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame1));

    frameAggregator.flush(/* sequenceIndex= */ 0);
    frameAggregator.flush(/* sequenceIndex= */ 1);

    assertThat(flushedSequences).containsExactly(0, 1).inOrder();

    AsyncFrame primaryFrame2 =
        createFrame(/* presentationTimeUs= */ 50, /* sequencePresentationTimeUs= */ 50);
    AsyncFrame secondaryFrame2 =
        createFrame(/* presentationTimeUs= */ 50, /* sequencePresentationTimeUs= */ 50);

    frameAggregator.queueFrame(primaryFrame2, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame2, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(2);
    List<AsyncFrame> aggregatedPacket2 = outputFrames.get(1);
    assertThat(aggregatedPacket2).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket2.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame2));
    assertThat(getPresentationTimeUs(aggregatedPacket2.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame2));
  }

  @Test
  public void flush_withQueuedFrames_releasesQueuedFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    List<AsyncFrame> secondaryFrames =
        createFrameList(/* numFrames= */ 3, /* frameRate= */ 30, /* sequenceIndex= */ 1);
    secondaryFrames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 1));

    frameAggregator.flush(/* sequenceIndex= */ 1);

    assertThat(outputFrames).isEmpty();
    assertThat(releasedFrameTimestamps).containsExactly(0L, 33_333L, 66_667L);
  }

  @Test
  public void flush_withRetainedPreviousFrame_releasesRetainedFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame =
        createFrame(
            /* presentationTimeUs= */ 30,
            /* sequencePresentationTimeUs= */ 30,
            /* sequenceIndex= */ 1);

    // The secondary frame is retained rather than matched, because a closer candidate might still
    // arrive.
    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);

    frameAggregator.flush(/* sequenceIndex= */ 0);
    frameAggregator.flush(/* sequenceIndex= */ 1);

    assertThat(outputFrames).isEmpty();
    assertThat(releasedFrameTimestamps).containsExactly(100L, 30L);
  }

  @Test
  public void queueEndOfStream_withInvalidSequenceIndex_throwsIllegalArgumentException() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    assertThrows(IllegalArgumentException.class, () -> frameAggregator.queueEndOfStream(2));
  }

  @Test
  public void queueEndOfStream_secondaryStream_aggregatesWithoutSecondaryFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);

    assertThat(outputFrames).isEmpty();

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).containsExactly(primaryFrame);
  }

  @Test
  public void queueEndOfStream_oneOfTwoSecondaryStreams_aggregatesWithAvailableFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 3,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 3);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame1, /* sequenceIndex= */ 1);

    assertThat(outputFrames).isEmpty();

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 2);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame1));
  }

  @Test
  public void queueEndOfStream_thenFlush_resetsEndedState() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame primaryFrame2 =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    AsyncFrame secondaryFrame =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);

    frameAggregator.queueFrame(primaryFrame1, /* sequenceIndex= */ 0);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);

    frameAggregator.flush(/* sequenceIndex= */ 1);

    frameAggregator.queueFrame(primaryFrame2, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(1);

    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(2);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(1);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame2));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame));

    assertThat(flushedSequences).containsExactly(1);
  }

  @Test
  public void queueEndOfStream_secondaryStreamAlreadyHasFrames_usesFramesBeforeSkipping() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame primaryFrame2 =
        createFrame(/* presentationTimeUs= */ 200, /* sequencePresentationTimeUs= */ 200);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(primaryFrame1, 0);
    frameAggregator.queueFrame(primaryFrame2, 0);

    frameAggregator.queueFrame(secondaryFrame1, 1);

    assertThat(outputFrames).hasSize(1);
    List<AsyncFrame> aggregatedPacket = outputFrames.get(0);
    assertThat(aggregatedPacket).hasSize(2);
    assertThat(getPresentationTimeUs(aggregatedPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame1));
    assertThat(getPresentationTimeUs(aggregatedPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame1));

    frameAggregator.queueEndOfStream(1);

    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(1)).containsExactly(primaryFrame2);
  }

  @Test
  public void queueEndOfStream_secondarySequenceEndsEarlier_retainsLastSecondaryFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    List<AsyncFrame> primaryFrames =
        createFrameList(/* numFrames= */ 2, /* frameRate= */ 10, /* sequenceIndex= */ 0);
    List<AsyncFrame> secondaryFrames =
        createFrameList(/* numFrames= */ 2, /* frameRate= */ 30, /* sequenceIndex= */ 1);

    primaryFrames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));
    secondaryFrames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 1));
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);
    outputFrames.forEach(packet ->
        packet.forEach(
            frame -> TransformerUtil.releaseIfNeeded(frame.frame, /* releaseFence= */ null)));

    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(1)).containsExactly(primaryFrames.get(1));
    // The superseded secondary frame is released, while the last frame remains queued until the
    // aggregator is flushed or closed.
    assertThat(releasedFrameTimestamps).contains(0L);
    assertThat(releasedFrameTimestamps).doesNotContain(33_333L);
  }

  @Test
  public void queueEndOfStream_primarySequence_outputsEndOfStreamFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueEndOfStream_primarySequenceAfterFrames_outputsFramesThenEndOfStream() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    AsyncFrame frame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(frame1, /* sequenceIndex= */ 0);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(0)).containsExactly(frame1);
    assertThat(outputFrames.get(1)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueEndOfStream_primarySequence_ignoresSubsequentFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    AsyncFrame frame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).containsExactly(END_OF_STREAM_ASYNC_FRAME);

    frameAggregator.queueFrame(frame1, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(1);
  }

  @Test
  public void queueEndOfStream_primarySequence_idempotent() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueEndOfStream_thenFlushPrimary_allowsNewFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    assertThat(outputFrames.get(0)).containsExactly(END_OF_STREAM_ASYNC_FRAME);

    frameAggregator.flush(/* sequenceIndex= */ 0);

    AsyncFrame frame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    frameAggregator.queueFrame(frame1, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);
    assertThat(outputFrames.get(1)).containsExactly(frame1);

    assertThat(flushedSequences).containsExactly(0);
  }

  @Test
  public void queueEndOfStream_primaryEndsWhileWaitingForSecondary_outputsFramesThenEos() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame = createFrame(100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame = createFrame(100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.queueFrame(primaryFrame, 0);
    frameAggregator.queueEndOfStream(0);

    assertThat(outputFrames).isEmpty();

    frameAggregator.queueFrame(secondaryFrame, 1);

    assertThat(outputFrames).hasSize(2);
    List<AsyncFrame> dataPacket = outputFrames.get(0);
    assertThat(dataPacket).hasSize(2);
    assertThat(getPresentationTimeUs(dataPacket.get(0)))
        .isEqualTo(getPresentationTimeUs(primaryFrame));
    assertThat(getPresentationTimeUs(dataPacket.get(1)))
        .isEqualTo(getPresentationTimeUs(secondaryFrame));
    List<AsyncFrame> eosPacket = outputFrames.get(1);
    assertThat(eosPacket).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueFrame_beforeRegisterSequence_throwsIllegalStateException() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    assertThrows(
        IllegalStateException.class,
        () -> frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0));
  }

  @Test
  public void queueEndOfStream_beforeRegisterSequence_throwsIllegalStateException() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);

    assertThrows(
        IllegalStateException.class,
        () -> frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0));
  }

  @Test
  public void registerSequence_withInvalidSequenceIndex_throwsIllegalArgumentException() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);

    assertThrows(
        IllegalArgumentException.class,
        () -> frameAggregator.registerSequence(/* sequenceIndex= */ 2, STRATEGY_EXPECT_NO_FRAMES));
    assertThrows(
        IllegalArgumentException.class,
        () -> frameAggregator.registerSequence(/* sequenceIndex= */ -1, STRATEGY_EXPECT_NO_FRAMES));
  }

  @Test
  public void registerSequence_withExpectNoFramesStrategy_doesNotWaitForSecondarySequence() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);

    frameAggregator.registerSequence(
        /* sequenceIndex= */ 0, STRATEGY_MATCH_FRAME_CLOSEST_TO_TARGET);
    frameAggregator.registerSequence(/* sequenceIndex= */ 1, STRATEGY_EXPECT_NO_FRAMES);
    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);

    // The aggregator should not wait for sequence 1 and should output the primary frame
    // immediately.
    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).containsExactly(primaryFrame);
  }

  @Test
  public void handlePrimaryEndOfStream_withPendingSecondaryFrames_doesNotReleaseSecondaryFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame secondary1 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);

    frameAggregator.queueFrame(primary1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondary1, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);

    // Simulate a seek: The secondary sequence flushes first and queues new frames BEFORE the
    // primary EOS arrives.
    frameAggregator.flush(/* sequenceIndex= */ 1);
    AsyncFrame postSeekSecondary =
        createFrame(/* presentationTimeUs= */ 50_000, /* sequencePresentationTimeUs= */ 50_000);
    frameAggregator.queueFrame(postSeekSecondary, /* sequenceIndex= */ 1);
    // A delayed EOS arrives from the slow primary sequence.
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);

    // The primary sequence flushes and queues its new frames.
    frameAggregator.flush(/* sequenceIndex= */ 0);
    AsyncFrame postSeekPrimary =
        createFrame(/* presentationTimeUs= */ 50_000, /* sequencePresentationTimeUs= */ 50_000);
    frameAggregator.queueFrame(postSeekPrimary, /* sequenceIndex= */ 0);

    // The post-seek frames should successfully aggregate.
    // outputFrames now contains: [initial data packet], [EOS packet], [post-seek data packet]
    assertThat(outputFrames).hasSize(3);
    assertThat(outputFrames.get(0).get(0).frame.getContentTimeUs()).isEqualTo(0);
    assertThat(outputFrames.get(0).get(1).frame.getContentTimeUs()).isEqualTo(0);
    assertThat(outputFrames.get(1)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
    assertThat(outputFrames.get(2).get(0).frame.getContentTimeUs()).isEqualTo(50_000);
    assertThat(outputFrames.get(2).get(1).frame.getContentTimeUs()).isEqualTo(50_000);
  }

  @Test
  public void
      queueFrame_withFrameRateAndRetentionDisabled_upsamplesMatchesAndDownsamplesInputStreams() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 3,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 3, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks:         [Tick 0: 0us]    [Tick 1: 33_333us]    [Tick 2: 66_667us]
     * ----------------------------------------------------------------------------------
     * Seq 0 (15 FPS, up):    |--- 0us ---|    |--- 66_667us ---|    | (hold 66_667us)|
     * Seq 1 (30 FPS, exact): |--- 0us ---|    |--- 33_333us ---|    |--- 66_667us ---|
     * Seq 2 (60 FPS, drop):  |0| (16_667)|    |--- 33_333us ---|    |(50_000)| 66_667|
     */

    List<AsyncFrame> seq0Frames =
        createFrameList(/* numFrames= */ 2, /* frameRate= */ 15, /* sequenceIndex= */ 0);
    List<AsyncFrame> seq1Frames =
        createFrameList(/* numFrames= */ 3, /* frameRate= */ 30, /* sequenceIndex= */ 1);
    List<AsyncFrame> seq2Frames =
        createFrameList(/* numFrames= */ 5, /* frameRate= */ 60, /* sequenceIndex= */ 2);

    // Queue initial frame batch for Virtual Tick 0 (0us)
    frameAggregator.queueFrame(seq0Frames.get(0), /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(seq1Frames.get(0), /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(seq2Frames.get(0), /* sequenceIndex= */ 2);

    assertOutputPacket(
        Iterables.getLast(outputFrames),
        /* expectedSize= */ 3,
        /* expectedTimeUs= */ 0,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0),
        new SourceFrame(
            /* sequenceIndex= */ 1,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0),
        new SourceFrame(
            /* sequenceIndex= */ 2,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0));

    // Queue next frame batch for Virtual Tick 1 (33_333us)
    // Seq 0 (15 FPS): Queues Frame 2 (66_667us >= 33_333us), which is matched for Virtual Tick 1
    // (33_333us).
    // Seq 2 (60 FPS): Frame 2 (16_667us) is dropped (downsampled).
    frameAggregator.queueFrame(seq0Frames.get(1), /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(seq1Frames.get(1), /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(seq2Frames.get(1), /* sequenceIndex= */ 2);
    frameAggregator.queueFrame(seq2Frames.get(2), /* sequenceIndex= */ 2);

    assertThat(outputFrames).hasSize(2); // Virtual Ticks 0 and 1 emitted
    assertOutputPacket(
        Iterables.getLast(outputFrames),
        /* expectedSize= */ 3,
        /* expectedTimeUs= */ 33_333,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 66_667,
            /* sequencePresentationTimeUs= */ 66_667),
        new SourceFrame(
            /* sequenceIndex= */ 1,
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 33_333),
        new SourceFrame(
            /* sequenceIndex= */ 2,
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 33_333));
    assertThat(releasedFrameTimestamps).contains(getPresentationTimeUs(seq2Frames.get(1)));

    // Queue final frame batch for Virtual Tick 2 (66_667us)
    // Seq 0 (15 FPS): Holds (reuses) Frame 2 (66_667us == 66_667us).
    // Seq 2 (60 FPS): Frame 4 (50_000us) is dropped.
    frameAggregator.queueFrame(seq1Frames.get(2), /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(seq2Frames.get(3), /* sequenceIndex= */ 2);
    frameAggregator.queueFrame(seq2Frames.get(4), /* sequenceIndex= */ 2);

    assertThat(outputFrames).hasSize(3); // Virtual Ticks 0, 1, and 2 emitted
    assertOutputPacket(
        Iterables.getLast(outputFrames),
        /* expectedSize= */ 3,
        /* expectedTimeUs= */ 66_667,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 66_667,
            /* sequencePresentationTimeUs= */ 66_667),
        new SourceFrame(
            /* sequenceIndex= */ 1,
            /* presentationTimeUs= */ 66_667,
            /* sequencePresentationTimeUs= */ 66_667),
        new SourceFrame(
            /* sequenceIndex= */ 2,
            /* presentationTimeUs= */ 66_667,
            /* sequencePresentationTimeUs= */ 66_667));
    assertThat(releasedFrameTimestamps).contains(getPresentationTimeUs(seq2Frames.get(3)));

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 2);

    assertThat(outputFrames).hasSize(4);
    assertThat(Iterables.getLast(outputFrames)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueFrame_withFrameRateAndSecondarySequenceEndsEarly_outputsOnlyPrimaryFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks:         [Tick 0: 0us]         [Tick 1: 33_333us]
     * ---------------------------------------------------------------
     * Seq 0 (Primary):       |--- 0us ---|         |--- 33_333us ---|
     * Seq 1 (Secondary):     |--- 0us ---| (EOS)
     */

    List<AsyncFrame> primaryFrames =
        createFrameList(/* numFrames= */ 2, /* frameRate= */ 30, /* sequenceIndex= */ 0);
    List<AsyncFrame> secondaryFrames =
        createFrameList(/* numFrames= */ 1, /* frameRate= */ 30, /* sequenceIndex= */ 1);

    frameAggregator.queueFrame(primaryFrames.get(0), /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrames.get(0), /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1); // Virtual Tick 0 emitted
    assertOutputPacket(
        Iterables.getLast(outputFrames), /* expectedSize= */ 2, /* expectedTimeUs= */ 0);

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);
    frameAggregator.queueFrame(primaryFrames.get(1), /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2); // Virtual Ticks 0 and 1 emitted
    assertOutputPacket(
        Iterables.getLast(outputFrames),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 33_333,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 33_333));
  }

  @Test
  public void queueFrame_withFrameRateAndPrimarySequenceEndsEarly_outputsOnlySecondaryFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks:         [Tick 0: 0us]         [Tick 1: 33_333us]
     * ---------------------------------------------------------------
     * Seq 0 (Primary):       |--- 0us ---| (EOS)
     * Seq 1 (Secondary):     |--- 0us ---|         |--- 33_333us ---|
     */

    List<AsyncFrame> primaryFrames =
        createFrameList(/* numFrames= */ 1, /* frameRate= */ 30, /* sequenceIndex= */ 0);
    List<AsyncFrame> secondaryFrames =
        createFrameList(/* numFrames= */ 2, /* frameRate= */ 30, /* sequenceIndex= */ 1);

    frameAggregator.queueFrame(primaryFrames.get(0), /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrames.get(0), /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1); // Virtual Tick 0 emitted
    assertOutputPacket(
        Iterables.getLast(outputFrames), /* expectedSize= */ 2, /* expectedTimeUs= */ 0);

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrames.get(1), /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(2); // Virtual Ticks 0 and 1 emitted
    assertOutputPacket(
        Iterables.getLast(outputFrames),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 33_333,
        new SourceFrame(
            /* sequenceIndex= */ 1,
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 33_333));
  }

  @Test
  public void queueFrame_withFrameRateAndStartsAtVirtualTick_exactMatch() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks:         [Tick 1: 33_333us]
     * -----------------------------------------
     * Seq 0 (Primary):       |--- 33_333us ---|
     * Seq 1 (Secondary):     |--- 33_333us ---|
     */

    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 33_333, /* sequencePresentationTimeUs= */ 33_333);
    AsyncFrame secondaryFrame =
        createFrame(/* presentationTimeUs= */ 33_333, /* sequencePresentationTimeUs= */ 33_333);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1);
    assertOutputPacket(
        Iterables.getLast(outputFrames), /* expectedSize= */ 2, /* expectedTimeUs= */ 33_333);
  }

  @Test
  public void queueFrame_withFrameRateAndStartsAtVirtualTick_retainsAndOutputsFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks:         [Tick 2: 66_667us]    [Tick 3: 100_000us]
     * ----------------------------------------------------------------
     * Seq 0 (Primary):       | 66_667us        |
     * Seq 1 (Secondary):     | 66_667us        |
     */
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 66_667, /* sequencePresentationTimeUs= */ 66_667);
    AsyncFrame secondaryFrame =
        createFrame(/* presentationTimeUs= */ 66_667, /* sequencePresentationTimeUs= */ 66_667);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);

    // Frame 2 at 66_667us is retained and emitted for Tick 2.
    assertThat(outputFrames).hasSize(1);
    assertOutputPacket(
        outputFrames.get(0),
        /* expectedSize= */ 2,
        /* expectedPresentationTimeUs= */ 66_667,
        /* expectedSequencePresentationTimeUs= */ 66_667);
    assertThat(releasedFrameTimestamps).isEmpty();
  }

  @Test
  public void
      queueFrame_withFrameRateAndTruncatedTimestampsAtFrameBoundary_retainsAndOutputsFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    // A rounding error on microsecond presentation time (e.g. 66_666 us vs 66_667 us at 30 fps)
    // should not cause a frame drop.
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 33_333, /* sequencePresentationTimeUs= */ 33_333),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 66_666, /* sequencePresentationTimeUs= */ 66_666),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000),
        /* sequenceIndex= */ 0);

    assertThat(releasedFrameTimestamps).doesNotContain(66_666L);
    assertThat(outputFrames).hasSize(4);
    assertOutputPacket(
        outputFrames.get(2),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 66_667,
        /* expectedSequencePresentationTimeUs= */ 66_667,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 66_666,
            /* sequencePresentationTimeUs= */ 66_666));
  }

  @Test
  public void queueFrame_withFrameRateAndTruncatedTimestampAndRetentionDisabled_dropsFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 1, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);
    AsyncFrame frame0 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame frame1 =
        createFrame(/* presentationTimeUs= */ 33_333, /* sequencePresentationTimeUs= */ 33_333);
    AsyncFrame frame2 =
        createFrame(/* presentationTimeUs= */ 66_666, /* sequencePresentationTimeUs= */ 66_666);
    AsyncFrame frame3 =
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);

    frameAggregator.queueFrame(frame0, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(frame1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(frame2, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(frame3, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(4);
    // Without retention, Frame 2 (66_666us) is dropped immediately because 66_666 < 66_667.
    assertThat(releasedFrameTimestamps).contains(66_666L);
    // Frame 3 (100_000us) is matched to tick 2 (66_667us).
    assertOutputPacket(
        outputFrames.get(2),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 66_667,
        /* expectedSequencePresentationTimeUs= */ 66_667,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 100_000,
            /* sequencePresentationTimeUs= */ 100_000));
  }

  @Test
  public void
      queueFrame_withFrameRateAndRoundsUpToVirtualTickAndRetentionDisabled_dropsPrecedingFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 2, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks (30 FPS):   [  Tick 3: 100_000us  ]      [ Tick 4: 133_333us ]
     * ---------------------------------------------------------------------------------
     * Seq 0 (Primary):          | 82_000us | 100_000us|      |---- 133_333us ----|
     * Seq 1 (Secondary):        | (Wait)   | 133_333us|      |---- 133_333us ----|
     */

    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 82_000, /* sequencePresentationTimeUs= */ 82_000);
    AsyncFrame primaryFrame2 =
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000);
    AsyncFrame primaryFrame3 =
        createFrame(/* presentationTimeUs= */ 133_333, /* sequencePresentationTimeUs= */ 133_333);
    AsyncFrame secondaryFrame1 =
        createFrame(/* presentationTimeUs= */ 133_333, /* sequencePresentationTimeUs= */ 133_333);

    // Queue secondary frame [133_333]. Output is empty.
    frameAggregator.queueFrame(secondaryFrame1, /* sequenceIndex= */ 1);

    assertThat(outputFrames).isEmpty();

    // Queue primary frame [82_000].
    // timeUs * frameRate / 1_000_000.0 = 82_000 * 30 / 1M = 2.46.
    // This ceils to index 3 (target time 100_000us) to ensure the virtual clock
    // never produces frames with timestamps earlier than the current available frames.
    // Because 82_000 < 100_000, it is dropped.
    frameAggregator.queueFrame(primaryFrame1, /* sequenceIndex= */ 0);

    assertThat(outputFrames).isEmpty();
    assertThat(releasedFrameTimestamps).containsExactly(82_000L);

    // Queue primary frame [100_000]. Output matches S1[100_000] + S2[133_333] at Target 100_000.
    frameAggregator.queueFrame(primaryFrame2, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(1);
    assertOutputPacket(outputFrames.get(0), /* expectedSize= */ 2, /* expectedTimeUs= */ 100_000);

    // Queue primary frame [133_333]. Output matches S1[133_333] + S2[133_333] at Target 133_333.
    // The previous primary frame [100_000] is released.
    frameAggregator.queueFrame(primaryFrame3, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);
    assertOutputPacket(outputFrames.get(1), /* expectedSize= */ 2, /* expectedTimeUs= */ 133_333);
    assertThat(releasedFrameTimestamps).containsExactly(82_000L);
  }

  @Test
  public void flush_withFrameRate_resetsToSeekTimestampVirtualTick() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks:         [Tick 0: 0us]    <SEEK>    [Tick 3: 100_000us]
     * ---------------------------------------------------------------------
     * Seq 0 (Primary):       |--- 0us ---|    <SEEK>    |--- 100_000us ---|
     * Seq 1 (Secondary):     |--- 0us ---|    <SEEK>    |--- 100_000us ---|
     */

    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0),
        /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(1); // Pre-seek Virtual Tick emitted

    // Seek to 100_000us
    frameAggregator.flush(/* sequenceIndex= */ 0);
    frameAggregator.flush(/* sequenceIndex= */ 1);

    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000),
        /* sequenceIndex= */ 1);

    assertThat(outputFrames).hasSize(2); // Post-seek Virtual Tick emitted
    assertOutputPacket(
        Iterables.getLast(outputFrames), /* expectedSize= */ 2, /* expectedTimeUs= */ 100_000);
  }

  @Test
  public void
      flush_withFrameRateAndSeekToFrameAlignedWithRoundedMicrosecond_retainsAndOutputsFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0),
        /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(1); // Pre-seek Virtual Tick emitted

    // Seek to 66_667us (Frame 2 at 30fps)
    frameAggregator.flush(/* sequenceIndex= */ 0);

    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 66_667, /* sequencePresentationTimeUs= */ 66_667),
        /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);
    assertOutputPacket(
        Iterables.getLast(outputFrames), /* expectedSize= */ 1, /* expectedTimeUs= */ 66_667);
  }

  @Test
  public void queueFrame_withFrameRateAndMultipleItemsAndRetentionDisabled_retimesTimestamps() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(10, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(
        frameAggregator, /* numSequences= */ 1, STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 10 FPS):
     *
     * Virtual Ticks (10 FPS):  [ Tick 0: 0us ]                      [ Tick 1: 100_000us ]
     * -----------------------------------------------------------------------------------
     * Item 1 (30 FPS):         |--- 0us ---| (33) | (66) |
     * Item 2 (30 FPS, offset):                         | (90) |     |---- 123_333us ----|
     */

    List<AsyncFrame> item1Frames =
        createFrameList(/* numFrames= */ 3, /* frameRate= */ 30, /* sequenceIndex= */ 0);
    List<AsyncFrame> item2Frames =
        createFrameList(
            /* numFrames= */ 2,
            /* frameRate= */ 30,
            /* sequenceIndex= */ 0,
            /* sequencePresentationTimeOffsetUs= */ 90_000,
            /* itemIndex= */ 1);

    item1Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));
    item2Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));

    assertThat(outputFrames).hasSize(2); // Virtual Ticks 0 and 1 emitted

    // Virtual Tick 0 (0us): Matches Item 1 Frame 0 (SeqPTS = 0us).
    assertOutputPacket(
        outputFrames.get(0),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 0,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0));

    // Virtual Tick 1 (100_000us):
    // Intermediate 30 FPS frames (Item 1 Frames 1 & 2 at 33_333us & 66_667us;
    // Item 2 Frame 0 at 90_000us) are dropped because SeqPTS < 100_000us.
    // Item 2 Frame 1 (SeqPTS = 90_000 + 33_333 = 123_333us >= 100_000us) matches.
    // shiftDeltaUs = 100_000 - 123_333 = -23_333us.
    // Retimed PTS = 33_333 - 23_333 = 10_000us.
    assertOutputPacket(
        outputFrames.get(1),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 10_000,
        /* expectedSequencePresentationTimeUs= */ 100_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 33_333,
            /* sequencePresentationTimeUs= */ 123_333));
  }

  @Test
  public void queueFrame_withFrameRateAndMultipleItems_matchesClosestAndRetimesTimestamps() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(10, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 10 FPS):
     *
     * Virtual Ticks: [ Tick 0: 0us ]                          [ Tick 1: 100_000us ]
     * --------------------------------------------------------------------------------------------
     * Seq 0:         |-- 0us --| (33_333us) | |-- 90_000us --|                         (123_333us)
     *                \_______ Item 1 _______/ \_____________________ Item 2 _____________________/
     */

    List<AsyncFrame> item1Frames =
        createFrameList(/* numFrames= */ 2, /* frameRate= */ 30, /* sequenceIndex= */ 0);
    List<AsyncFrame> item2Frames =
        createFrameList(
            /* numFrames= */ 2,
            /* frameRate= */ 30,
            /* sequenceIndex= */ 0,
            /* sequencePresentationTimeOffsetUs= */ 90_000,
            /* itemIndex= */ 1);

    item1Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));
    item2Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));

    assertThat(outputFrames).hasSize(2); // Virtual Ticks 0 and 1 emitted

    // Virtual Tick 0 (0us): Matches Item 1 Frame 0 (SeqPTS = 0us).
    assertOutputPacket(
        outputFrames.get(0),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 0,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0));

    // Virtual Tick 1 (100_000us): Item 2 Frame 0 (SeqPTS = 90_000us) is 10_000us before the tick
    // and Item 2 Frame 1 (SeqPTS = 123_333us) is 23_333us after it, so Frame 0 is selected.
    // Its sequence timestamp is retimed onto the tick (100_000us), and its item-relative timestamp
    // is shifted by the same delta (0 + (100_000 - 90_000) = 10_000us).
    assertOutputPacket(
        outputFrames.get(1),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 10_000,
        /* expectedSequencePresentationTimeUs= */ 100_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 90_000));
  }

  @Test
  public void
      queueFrame_withFrameRateAcrossItemBoundaryAndTickInOutgoingItem_prioritizesOutgoingItemFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(10, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 10 FPS):
     *
     * Virtual Ticks: [ Tick 0: 0us ]                    [ Tick 1: 100_000us ]    [ Tick 2: 200_000us ]
     * ------------------------------------------------------------------------------------------------
     * Seq 0:         |-- 0us --| (33_333us) |-- 66_667us --| | (110_000us) ... |-- 210_000us --|
     *                \__________ Item 1 (0..110_000us) ____/ \______ Item 2 (110_000us..) ______/
     */

    List<AsyncFrame> item1Frames =
        createFrameList(
            /* numFrames= */ 3,
            /* frameRate= */ 30,
            /* sequenceIndex= */ 0,
            /* sequencePresentationTimeOffsetUs= */ 0,
            /* itemIndex= */ 0);
    List<AsyncFrame> item2Frames =
        createFrameList(
            /* numFrames= */ 4,
            /* frameRate= */ 30,
            /* sequenceIndex= */ 0,
            /* sequencePresentationTimeOffsetUs= */ 110_000,
            /* itemIndex= */ 1);

    item1Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));
    item2Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));

    assertThat(outputFrames).hasSize(3);

    // Virtual Tick 0 (0us): Matches Item 1 Frame 0 (SeqPTS = 0us).
    assertOutputPacket(
        outputFrames.get(0),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 0,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0));
    assertThat(getItemIndex(outputFrames.get(0).get(0))).isEqualTo(0);

    // Virtual Tick 1 (100_000us): Even though Item 2 Frame 0 (SeqPTS = 110_000us, diff = 10_000us)
    // is closer to 100_000us than Item 1 Frame 2 (SeqPTS = 66_667us, diff = 33_333us), the tick
    // at 100_000us is still within Item 1 (< 110_000us), so Item 1 Frame 2 is prioritized.
    assertOutputPacket(
        outputFrames.get(1),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 100_000,
        /* expectedSequencePresentationTimeUs= */ 100_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 66_667,
            /* sequencePresentationTimeUs= */ 66_667));
    assertThat(getItemIndex(outputFrames.get(1).get(0))).isEqualTo(0);

    // Virtual Tick 2 (200_000us): Now within Item 2, matches closest Item 2 Frame 3 (SeqPTS =
    // 210_000us, PTS = 100_000us), retimed by -10_000us to PTS = 90_000us.
    assertOutputPacket(
        outputFrames.get(2),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 90_000,
        /* expectedSequencePresentationTimeUs= */ 200_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 100_000,
            /* sequencePresentationTimeUs= */ 210_000));
    assertThat(getItemIndex(outputFrames.get(2).get(0))).isEqualTo(1);
  }

  @Test
  public void
      queueFrame_withFrameRateAcrossItemBoundaryAndTickInIncomingItem_prioritizesIncomingItemFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(10, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 10 FPS):
     *
     * Virtual Ticks: [ Tick 0: 0us ]              [ Tick 1: 100_000us ]
     * -----------------------------------------------------------------------
     * Seq 0:         |-- 0us --|    (95_000us) |  |       |-- 120_000us --|
     *                \__ Item 1 (0..98_000us) _/  \__ Item 2 (98_000us..) __/
     */

    AsyncFrame item1Frame0 =
        createFrame(
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 0);
    AsyncFrame item1Frame1 =
        createFrame(
            /* presentationTimeUs= */ 95_000,
            /* sequencePresentationTimeUs= */ 95_000,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 0);
    // Item 2 starts at sequence offset 98_000us; its first frame is at item-relative 22_000us
    // (sequence time 120_000us).
    AsyncFrame item2Frame0 =
        createFrame(
            /* presentationTimeUs= */ 22_000,
            /* sequencePresentationTimeUs= */ 120_000,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 1);

    frameAggregator.queueFrame(item1Frame0, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(item1Frame1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(item2Frame0, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);

    // Virtual Tick 1 (100_000us): Even though Item 1 Frame 1 (SeqPTS = 95_000us, diff = 5_000us)
    // is closer to 100_000us than Item 2 Frame 0 (SeqPTS = 120_000us, diff = 20_000us), the tick
    // at 100_000us is already within Item 2 (>= 98_000us), so Item 2 Frame 0 is prioritized and
    // Item 1 Frame 1 is released.
    assertOutputPacket(
        outputFrames.get(1),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 2_000,
        /* expectedSequencePresentationTimeUs= */ 100_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 22_000,
            /* sequencePresentationTimeUs= */ 120_000));
    assertThat(getItemIndex(outputFrames.get(1).get(0))).isEqualTo(1);
    assertThat(releasedFrameTimestamps).contains(95_000L);
  }

  @Test
  public void
      queueFrame_withFrameRateAcrossSingleItemLoopBoundaryAndTickInOutgoingIteration_prioritizesOutgoingIterationFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(10, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    List<AsyncFrame> iteration0Frames =
        createFrameList(
            /* numFrames= */ 3,
            /* frameRate= */ 30,
            /* sequenceIndex= */ 0,
            /* sequencePresentationTimeOffsetUs= */ 0,
            /* itemIndex= */ 0);
    List<AsyncFrame> iteration1Frames =
        createFrameList(
            /* numFrames= */ 4,
            /* frameRate= */ 30,
            /* sequenceIndex= */ 0,
            /* sequencePresentationTimeOffsetUs= */ 110_000,
            /* itemIndex= */ 0);

    iteration0Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));
    iteration1Frames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));

    assertThat(outputFrames).hasSize(3);
    assertOutputPacket(
        outputFrames.get(0),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 0,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0));
    // Virtual Tick 1 (100_000us) is still within loop iteration 0 (< 110_000us), so iteration 0's
    // last frame (SeqPTS = 66_667us) is prioritized over iteration 1's closer first frame (SeqPTS =
    // 110_000us) even though KEY_COMPOSITION_ITEM_INDEX is 0 for both iterations.
    assertOutputPacket(
        outputFrames.get(1),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 100_000,
        /* expectedSequencePresentationTimeUs= */ 100_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 66_667,
            /* sequencePresentationTimeUs= */ 66_667));
    assertOutputPacket(
        outputFrames.get(2),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 90_000,
        /* expectedSequencePresentationTimeUs= */ 200_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 100_000,
            /* sequencePresentationTimeUs= */ 210_000));
  }

  @Test
  public void
      queueFrame_withFrameRateAcrossSingleItemLoopBoundaryAndTickInIncomingIteration_prioritizesIncomingIterationFrame() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 1,
            /* frameRate= */ new Rational(10, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 1);
    AsyncFrame iteration0Frame0 =
        createFrame(
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 0);
    AsyncFrame iteration0Frame1 =
        createFrame(
            /* presentationTimeUs= */ 95_000,
            /* sequencePresentationTimeUs= */ 95_000,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 0);
    // Loop iteration 1 starts at sequence offset 98_000us with itemIndex = 0; its first frame is at
    // item-relative 22_000us (sequence time 120_000us).
    AsyncFrame iteration1Frame0 =
        createFrame(
            /* presentationTimeUs= */ 22_000,
            /* sequencePresentationTimeUs= */ 120_000,
            /* sequenceIndex= */ 0,
            /* itemIndex= */ 0);

    frameAggregator.queueFrame(iteration0Frame0, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(iteration0Frame1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(iteration1Frame0, /* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(2);
    // Virtual Tick 1 (100_000us) is already within loop iteration 1 (>= 98_000us), so iteration 1's
    // first frame (SeqPTS = 120_000us) is prioritized over iteration 0's closer frame (SeqPTS =
    // 95_000us) even though KEY_COMPOSITION_ITEM_INDEX is 0 for both iterations.
    assertOutputPacket(
        outputFrames.get(1),
        /* expectedSize= */ 1,
        /* expectedPresentationTimeUs= */ 2_000,
        /* expectedSequencePresentationTimeUs= */ 100_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 22_000,
            /* sequencePresentationTimeUs= */ 120_000));
    assertThat(releasedFrameTimestamps).contains(95_000L);
  }

  @Test
  public void queueEndOfStream_withFrameRateAndNoQueuedFrames_outputsEndOfStream() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);

    // The virtual clock never started, so no tick is generated and no aggregation pass can report
    // the end of the stream.
    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueEndOfStream_withFrameRateAfterFlush_outputsEndOfStream() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0,
            /* sequenceIndex= */ 1),
        /* sequenceIndex= */ 1);
    frameAggregator.flush(/* sequenceIndex= */ 0);
    frameAggregator.flush(/* sequenceIndex= */ 1);
    outputFrames.clear();

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);

    // Flushing resets the virtual clock, so this is the seek-to-the-end case.
    assertThat(outputFrames).hasSize(1);
    assertThat(outputFrames.get(0)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueEndOfStream_withFrameRateAndFrameAheadOfVirtualClock_outputsCatchUpFrames() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);

    /*
     * Pacing / Retiming Timeline (Target Virtual Clock: 30 FPS):
     *
     * Virtual Ticks:     [Tick 0: 0us] [Tick 1: 33_333us] [Tick 2: 66_667us] [Tick 3: 100_000us]
     * -------------------------------------------------------------------------------------------
     * Seq 0 (Primary):   |--- 0us ---| |----- 0us ------| |-- 100_000us ---| |--- 100_000us ---|
     * Seq 1 (Secondary): |--- 0us ---| |---- (Ended) ---| |---- (Ended) ---| |---- (Ended) ----|
     */

    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0),
        /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(
        createFrame(
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0,
            /* sequenceIndex= */ 1),
        /* sequenceIndex= */ 1);
    frameAggregator.queueFrame(
        createFrame(/* presentationTimeUs= */ 100_000, /* sequencePresentationTimeUs= */ 100_000),
        /* sequenceIndex= */ 0);
    // Only the tick at 0us can be aggregated so far, because Sequence 1 has neither a frame at or
    // after 33_333us nor ended.

    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);

    // The virtual clock is at 33_333us when the sequences end, so it keeps ticking until it passes
    // the frame queued at 100_000us, which is duplicated at 66_667us and 100_000us. The end of the
    // stream is reported by the first tick that matches no frame at all, rather than by the
    // sequences ending.
    assertThat(outputFrames).hasSize(5);
    assertOutputPacket(outputFrames.get(0), /* expectedSize= */ 2, /* expectedTimeUs= */ 0);
    assertOutputPacket(
        outputFrames.get(1),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 33_333,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 0,
            /* sequencePresentationTimeUs= */ 0));
    assertOutputPacket(
        outputFrames.get(2),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 66_667,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 100_000,
            /* sequencePresentationTimeUs= */ 100_000));
    assertOutputPacket(
        outputFrames.get(3),
        /* expectedSize= */ 1,
        /* expectedTimeUs= */ 100_000,
        new SourceFrame(
            /* sequenceIndex= */ 0,
            /* presentationTimeUs= */ 100_000,
            /* sequencePresentationTimeUs= */ 100_000));
    assertThat(outputFrames.get(4)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueEndOfStream_withFrameRateAfterAllFramesEmitted_outputsEndOfStream() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ new Rational(30, 1),
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    List<AsyncFrame> primaryFrames =
        createFrameList(/* numFrames= */ 3, /* frameRate= */ 30, /* sequenceIndex= */ 0);
    List<AsyncFrame> secondaryFrames =
        createFrameList(/* numFrames= */ 2, /* frameRate= */ 30, /* sequenceIndex= */ 1);

    primaryFrames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 0));
    secondaryFrames.forEach(frame -> frameAggregator.queueFrame(frame, /* sequenceIndex= */ 1));
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 1);
    frameAggregator.queueEndOfStream(/* sequenceIndex= */ 0);

    assertThat(outputFrames).hasSize(4);
    assertOutputPacket(outputFrames.get(0), /* expectedSize= */ 2, /* expectedTimeUs= */ 0);
    assertOutputPacket(outputFrames.get(1), /* expectedSize= */ 2, /* expectedTimeUs= */ 33_333);
    assertOutputPacket(outputFrames.get(2), /* expectedSize= */ 1, /* expectedTimeUs= */ 66_667);
    assertThat(outputFrames.get(3)).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void queueFrame_upsampledSecondaryFrame_releasesOnlyAfterAllHandlesReleased() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    // Secondary frame at 200us (>= both 0us and 100us) is matched into both output packets and
    // also kept in sequence 1's queue until close().
    AsyncFrame primaryFrame0 =
        createFrame(/* presentationTimeUs= */ 0, /* sequencePresentationTimeUs= */ 0);
    AsyncFrame primaryFrame1 =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame secondaryFrame =
        createFrame(
            /* presentationTimeUs= */ 200,
            /* sequencePresentationTimeUs= */ 200,
            /* sequenceIndex= */ 1);

    frameAggregator.queueFrame(primaryFrame0, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(primaryFrame1, /* sequenceIndex= */ 0);
    frameAggregator.queueFrame(secondaryFrame, /* sequenceIndex= */ 1);
    frameAggregator.close();
    outputFrames
        .get(0)
        .forEach(frame -> TransformerUtil.releaseIfNeeded(frame.frame, /* releaseFence= */ null));
    ImmutableList<Long> releasedAfterFirstPacket = ImmutableList.copyOf(releasedFrameTimestamps);
    outputFrames
        .get(1)
        .forEach(frame -> TransformerUtil.releaseIfNeeded(frame.frame, /* releaseFence= */ null));

    assertThat(outputFrames).hasSize(2);
    assertThat(releasedAfterFirstPacket).containsExactly(0L);
    assertThat(releasedFrameTimestamps).containsExactly(0L, 100L, 200L);
  }

  @Test
  public void queueFrame_unsupportedSecondaryFrame_throwsIllegalArgumentException() {
    FrameAggregator frameAggregator =
        new FrameAggregator(
            /* numSequences= */ 2,
            /* frameRate= */ null,
            /* downstreamConsumer= */ this::recordOutputFrames,
            /* onFlush= */ flushedSequences::add);
    registerAllSequences(frameAggregator, /* numSequences= */ 2);
    AsyncFrame primaryFrame =
        createFrame(/* presentationTimeUs= */ 100, /* sequencePresentationTimeUs= */ 100);
    AsyncFrame unsupportedFrame =
        new AsyncFrame(
            new Frame() {
              @Override
              public Format getFormat() {
                return IMAGE_PLANES_FORMAT;
              }

              @Override
              public ImmutableMap<String, Object> getMetadata() {
                return createFrameMetadata(
                    /* presentationTimeUs= */ 100,
                    /* sequencePresentationTimeUs= */ 100,
                    /* sequenceIndex= */ 1,
                    /* itemIndex= */ 0);
              }

              @Override
              public long getContentTimeUs() {
                return 100;
              }
            },
            /* acquireFence= */ null);

    frameAggregator.queueFrame(primaryFrame, /* sequenceIndex= */ 0);
    IllegalArgumentException thrown =
        assertThrows(
            IllegalArgumentException.class,
            () -> frameAggregator.queueFrame(unsupportedFrame, /* sequenceIndex= */ 1));

    assertThat(thrown).hasMessageThat().contains("Unsupported frame type");
  }

  private static void assertOutputPacket(
      List<AsyncFrame> outputPacket,
      int expectedSize,
      long expectedTimeUs,
      SourceFrame... expectedSourceFrames) {
    assertOutputPacket(
        outputPacket,
        expectedSize,
        /* expectedPresentationTimeUs= */ expectedTimeUs,
        /* expectedSequencePresentationTimeUs= */ expectedTimeUs,
        expectedSourceFrames);
  }

  private static void assertOutputPacket(
      List<AsyncFrame> outputPacket,
      int expectedSize,
      long expectedPresentationTimeUs,
      long expectedSequencePresentationTimeUs,
      SourceFrame... expectedSourceFrames) {
    assertThat(outputPacket).hasSize(expectedSize);
    for (AsyncFrame asyncFrame : outputPacket) {
      assertThat(getPresentationTimeUs(asyncFrame)).isEqualTo(expectedPresentationTimeUs);
      assertThat(asyncFrame.frame.getContentTimeUs()).isEqualTo(expectedSequencePresentationTimeUs);
    }
    if (expectedSourceFrames.length > 0) {
      List<SourceFrame> actualSourceFrames = new ArrayList<>();
      for (AsyncFrame asyncFrame : outputPacket) {
        actualSourceFrames.add(getSourceFrame(asyncFrame));
      }
      assertThat(actualSourceFrames).containsExactlyElementsIn(expectedSourceFrames).inOrder();
    }
  }

  private AsyncFrame createFrame(long presentationTimeUs, long sequencePresentationTimeUs) {
    return createFrame(presentationTimeUs, sequencePresentationTimeUs, /* sequenceIndex= */ 0);
  }

  private AsyncFrame createFrame(
      long presentationTimeUs, long sequencePresentationTimeUs, int sequenceIndex) {
    return createFrame(
        presentationTimeUs, sequencePresentationTimeUs, sequenceIndex, /* itemIndex= */ 0);
  }

  private AsyncFrame createFrame(
      long presentationTimeUs, long sequencePresentationTimeUs, int sequenceIndex, int itemIndex) {
    if (SDK_INT < 28) {
      return createImagePlanesFrame(
          presentationTimeUs, sequencePresentationTimeUs, sequenceIndex, itemIndex);
    }
    DefaultHardwareBufferFrame frame =
        new DefaultHardwareBufferFrame.Builder(
                checkNotNull(placeholderBuffer),
                directExecutor(),
                /* releaseCallback= */ () -> releasedFrameTimestamps.add(presentationTimeUs))
            .setContentTimeUs(sequencePresentationTimeUs)
            .setMetadata(
                createFrameMetadata(
                    presentationTimeUs, sequencePresentationTimeUs, sequenceIndex, itemIndex))
            .setInternalImage(this)
            .build();
    return new AsyncFrame(frame, /* acquireFence= */ null);
  }

  private AsyncFrame createImagePlanesFrame(
      long presentationTimeUs, long sequencePresentationTimeUs, int sequenceIndex, int itemIndex) {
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
                createFrameMetadata(
                    presentationTimeUs, sequencePresentationTimeUs, sequenceIndex, itemIndex))
            .setInternalImage(this)
            .build();
    return new AsyncFrame(frame, /* acquireFence= */ null);
  }

  private static ImmutableMap<String, Object> createFrameMetadata(
      long presentationTimeUs, long sequencePresentationTimeUs, int sequenceIndex, int itemIndex) {
    return ImmutableMap.of(
        Frame.KEY_PRESENTATION_TIME_US,
        presentationTimeUs,
        Frame.KEY_DISPLAY_TIME_NS,
        sequencePresentationTimeUs * 1_000L,
        KEY_COMPOSITION_SEQUENCE_INDEX,
        sequenceIndex,
        KEY_COMPOSITION_ITEM_INDEX,
        itemIndex,
        "SOURCE_FRAME_METADATA",
        new SourceFrame(sequenceIndex, presentationTimeUs, sequencePresentationTimeUs));
  }

  private List<AsyncFrame> createFrameList(int numFrames, float frameRate, int sequenceIndex) {
    return createFrameList(
        numFrames,
        frameRate,
        sequenceIndex,
        /* sequencePresentationTimeOffsetUs= */ 0,
        /* itemIndex= */ 0);
  }

  private List<AsyncFrame> createFrameList(
      int numFrames,
      float frameRate,
      int sequenceIndex,
      long sequencePresentationTimeOffsetUs,
      int itemIndex) {
    List<AsyncFrame> frames = new ArrayList<>();
    for (int i = 0; i < numFrames; i++) {
      long timeUs = Math.round(i * 1_000_000.0 / frameRate);
      frames.add(
          createFrame(
              /* presentationTimeUs= */ timeUs,
              /* sequencePresentationTimeUs= */ sequencePresentationTimeOffsetUs + timeUs,
              sequenceIndex,
              itemIndex));
    }
    return frames;
  }

  private static SourceFrame getSourceFrame(AsyncFrame frame) {
    return (SourceFrame) frame.frame.getMetadata().get("SOURCE_FRAME_METADATA");
  }

  private static long getPresentationTimeUs(AsyncFrame asyncFrame) {
    return (Long) asyncFrame.frame.getMetadata().get(Frame.KEY_PRESENTATION_TIME_US);
  }

  private static int getItemIndex(AsyncFrame asyncFrame) {
    return (Integer) asyncFrame.frame.getMetadata().get(KEY_COMPOSITION_ITEM_INDEX);
  }

  private static void registerAllSequences(FrameAggregator frameAggregator, int numSequences) {
    registerAllSequences(frameAggregator, numSequences, STRATEGY_MATCH_FRAME_CLOSEST_TO_TARGET);
  }

  private static void registerAllSequences(
      FrameAggregator frameAggregator,
      int numSequences,
      @AggregationStrategy int aggregationStrategy) {
    for (int i = 0; i < numSequences; i++) {
      frameAggregator.registerSequence(i, aggregationStrategy);
    }
  }

  private static final class SourceFrame {
    final int sequenceIndex;
    final long presentationTimeUs;
    final long sequencePresentationTimeUs;

    SourceFrame(int sequenceIndex, long presentationTimeUs, long sequencePresentationTimeUs) {
      this.sequenceIndex = sequenceIndex;
      this.presentationTimeUs = presentationTimeUs;
      this.sequencePresentationTimeUs = sequencePresentationTimeUs;
    }

    @Override
    @SuppressWarnings("PatternMatchingInstanceof")
    public boolean equals(@Nullable Object obj) {
      if (!(obj instanceof SourceFrame)) {
        return false;
      }
      SourceFrame other = (SourceFrame) obj;
      return sequenceIndex == other.sequenceIndex
          && presentationTimeUs == other.presentationTimeUs
          && sequencePresentationTimeUs == other.sequencePresentationTimeUs;
    }

    @Override
    public int hashCode() {
      return Objects.hash(sequenceIndex, presentationTimeUs, sequencePresentationTimeUs);
    }

    @Override
    public String toString() {
      return "SourceFrame[sequence="
          + sequenceIndex
          + ", pts="
          + presentationTimeUs
          + ", seqPts="
          + sequencePresentationTimeUs
          + "]";
    }
  }

  private void recordOutputFrames(ImmutableList<AsyncFrame> asyncFrames) {
    outputFrames.add(asyncFrames);
  }
}
