/*
 * Copyright 2020 The Android Open Source Project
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

import static androidx.media3.test.utils.TestUtil.createByteArray;
import static androidx.media3.test.utils.TestUtil.createByteBuffer;
import static androidx.media3.test.utils.TestUtil.createFloatArray;
import static androidx.media3.test.utils.TestUtil.createInt24Array;
import static androidx.media3.test.utils.TestUtil.createInt24ByteBuffer;
import static androidx.media3.test.utils.TestUtil.createIntArray;
import static androidx.media3.test.utils.TestUtil.createShortArray;
import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import androidx.media3.common.audio.AudioProcessor.StreamMetadata;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link TrimmingAudioProcessor}. */
@RunWith(AndroidJUnit4.class)
public final class TrimmingAudioProcessorTest {

  private static final AudioFormat STEREO_PCM8_FORMAT =
      new AudioFormat(/* sampleRate= */ 44100, /* channelCount= */ 2, C.ENCODING_PCM_8BIT);
  private static final AudioFormat STEREO_PCM16_FORMAT =
      new AudioFormat(/* sampleRate= */ 44100, /* channelCount= */ 2, C.ENCODING_PCM_16BIT);
  private static final AudioFormat STEREO_PCM24_FORMAT =
      new AudioFormat(/* sampleRate= */ 44100, /* channelCount= */ 2, C.ENCODING_PCM_24BIT);
  private static final AudioFormat STEREO_PCM32_FORMAT =
      new AudioFormat(/* sampleRate= */ 44100, /* channelCount= */ 2, C.ENCODING_PCM_32BIT);
  private static final AudioFormat STEREO_PCM_FLOAT_FORMAT =
      new AudioFormat(/* sampleRate= */ 44100, /* channelCount= */ 2, C.ENCODING_PCM_FLOAT);
  private static final int TRACK_ONE_UNTRIMMED_FRAME_COUNT = 1024;
  private static final int TRACK_ONE_TRIM_START_FRAME_COUNT = 64;
  private static final int TRACK_ONE_TRIM_END_FRAME_COUNT = 32;
  private static final int TRACK_TWO_TRIM_START_FRAME_COUNT = 128;
  private static final int TRACK_TWO_TRIM_END_FRAME_COUNT = 16;

  private static final int TRACK_ONE_BUFFER_SIZE_BYTES =
      STEREO_PCM16_FORMAT.bytesPerFrame * TRACK_ONE_UNTRIMMED_FRAME_COUNT;
  private static final int TRACK_ONE_TRIMMED_BUFFER_SIZE_BYTES =
      TRACK_ONE_BUFFER_SIZE_BYTES
          - STEREO_PCM16_FORMAT.bytesPerFrame
              * (TRACK_ONE_TRIM_START_FRAME_COUNT + TRACK_ONE_TRIM_END_FRAME_COUNT);

  @Test
  public void flushTwice_trimsStartAndEnd() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(
        TRACK_ONE_TRIM_START_FRAME_COUNT, TRACK_ONE_TRIM_END_FRAME_COUNT);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    // Feed and drain the processor, simulating a gapless transition to another track.
    ByteBuffer inputBuffer = ByteBuffer.allocate(TRACK_ONE_BUFFER_SIZE_BYTES);
    int outputSize = 0;
    while (!trimmingAudioProcessor.isEnded()) {
      if (inputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(inputBuffer);
        if (!inputBuffer.hasRemaining()) {
          // Reconfigure for a next track then begin draining.
          trimmingAudioProcessor.setTrimFrameCount(
              TRACK_TWO_TRIM_START_FRAME_COUNT, TRACK_TWO_TRIM_END_FRAME_COUNT);
          trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      ByteBuffer outputBuffer = trimmingAudioProcessor.getOutput();
      outputSize += outputBuffer.remaining();
      outputBuffer.clear();
    }
    trimmingAudioProcessor.reset();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount())
        .isEqualTo(TRACK_ONE_TRIM_START_FRAME_COUNT + TRACK_ONE_TRIM_END_FRAME_COUNT);
    assertThat(outputSize).isEqualTo(TRACK_ONE_TRIMMED_BUFFER_SIZE_BYTES);
  }

  @Test
  public void trim_withPcm8Samples_removesExpectedSamples() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(1, 2);
    trimmingAudioProcessor.configure(STEREO_PCM8_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    ByteBuffer inputBuffer = createByteBuffer(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
    while (!trimmingAudioProcessor.isEnded()) {
      if (inputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(inputBuffer);
        if (!inputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(3);
    assertThat(createByteArray(resultBuffer)).isEqualTo(new byte[] {3, 4, 5, 6});
  }

  @Test
  public void trim_withPcm16Samples_removesExpectedSamples() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(1, 2);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    ByteBuffer inputBuffer = createByteBuffer(new short[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
    while (!trimmingAudioProcessor.isEnded()) {
      if (inputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(inputBuffer);
        if (!inputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(3);
    assertThat(createShortArray(resultBuffer)).isEqualTo(new short[] {3, 4, 5, 6});
  }

  @Test
  public void trim_withPcm24Samples_removesExpectedSamples() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(1, 2);
    trimmingAudioProcessor.configure(STEREO_PCM24_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    ByteBuffer inputBuffer = createInt24ByteBuffer(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
    while (!trimmingAudioProcessor.isEnded()) {
      if (inputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(inputBuffer);
        if (!inputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(3);
    assertThat(createInt24Array(resultBuffer)).isEqualTo(new int[] {3, 4, 5, 6});
  }

  @Test
  public void trim_withPcm32Samples_removesExpectedSamples() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(1, 2);
    trimmingAudioProcessor.configure(STEREO_PCM32_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    ByteBuffer inputBuffer = createByteBuffer(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
    while (!trimmingAudioProcessor.isEnded()) {
      if (inputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(inputBuffer);
        if (!inputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(3);
    assertThat(createIntArray(resultBuffer)).isEqualTo(new int[] {3, 4, 5, 6});
  }

  @Test
  public void trim_withPcmFloatSamples_removesExpectedSamples() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(2, 2);
    trimmingAudioProcessor.configure(STEREO_PCM_FLOAT_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    ByteBuffer inputBuffer =
        createByteBuffer(new float[] {1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f});
    while (!trimmingAudioProcessor.isEnded()) {
      if (inputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(inputBuffer);
        if (!inputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(4);
    assertThat(createFloatArray(resultBuffer)).isEqualTo(new float[] {5f, 6f});
  }

  @Test
  public void configure_withZeroTrimFrames_isInactive() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 0);

    AudioFormat outputFormat = trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    assertThat(outputFormat).isEqualTo(AudioFormat.NOT_SET);
    assertThat(trimmingAudioProcessor.isActive()).isFalse();
  }

  @Test
  public void setTrimFrameCount_toZeroThenFlush_deactivatesProcessor() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 2);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    assertThat(trimmingAudioProcessor.isActive()).isTrue();

    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    assertThat(trimmingAudioProcessor.isActive()).isFalse();
  }

  @Test
  public void reset_thenFlushWithTrimEndFrames_succeeds() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 2);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    trimmingAudioProcessor.reset();
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    assertThat(trimmingAudioProcessor.isActive()).isFalse();
  }

  @Test
  public void reset_withPopulatedEndBufferAndPendingReconfiguration_clearsState() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 2);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    trimmingAudioProcessor.queueInput(createByteBuffer(new short[] {1, 2, 3, 4, 5, 6}));
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);

    trimmingAudioProcessor.reset();
    boolean isActiveAfterReset = trimmingAudioProcessor.isActive();
    // Reconfigure with only start trim and verify no stale endBuffer bytes or pending flags leak.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    trimmingAudioProcessor.queueInput(createByteBuffer(new short[] {7, 8, 9, 10}));

    assertThat(isActiveAfterReset).isFalse();
    assertThat(createShortArray(trimmingAudioProcessor.getOutput())).isEqualTo(new short[] {9, 10});
  }

  @Test
  public void setTrimFrameCount_midStreamUpdate_trimsEndWithoutRetrimmingStart() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    ByteBuffer firstInputBuffer = createByteBuffer(new short[] {1, 2, 3, 4});
    trimmingAudioProcessor.queueInput(firstInputBuffer);
    resultBuffer.put(trimmingAudioProcessor.getOutput());

    // Update end trim frame count mid-stream without flushing or reconfiguring.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 2);
    ByteBuffer secondInputBuffer = createByteBuffer(new short[] {5, 6, 7, 8, 9, 10});
    while (!trimmingAudioProcessor.isEnded()) {
      if (secondInputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(secondInputBuffer);
        if (!secondInputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(3);
    assertThat(createShortArray(resultBuffer)).isEqualTo(new short[] {3, 4, 5, 6});
  }

  @Test
  public void setTrimFrameCount_midStreamShrink_outputsFreedEndBufferFramesAndTrimsUpdatedCount()
      throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 3);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    ByteBuffer firstInputBuffer = createByteBuffer(new short[] {1, 2, 3, 4, 5, 6});
    trimmingAudioProcessor.queueInput(firstInputBuffer);
    resultBuffer.put(trimmingAudioProcessor.getOutput());

    // Shrink end trim frame count mid-stream from 3 to 1 and queue 2 more frames.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 1);
    ByteBuffer secondInputBuffer = createByteBuffer(new short[] {7, 8, 9, 10});
    while (!trimmingAudioProcessor.isEnded()) {
      if (secondInputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(secondInputBuffer);
        if (!secondInputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(1);
    assertThat(createShortArray(resultBuffer)).isEqualTo(new short[] {1, 2, 3, 4, 5, 6, 7, 8});
  }

  @Test
  public void setTrimFrameCount_whileReconfigurationPending_preservesPreviousTrackEndTrim()
      throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 2);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    ByteBuffer firstInputBuffer = createByteBuffer(new short[] {1, 2, 3, 4, 5, 6});
    trimmingAudioProcessor.queueInput(firstInputBuffer);
    resultBuffer.put(trimmingAudioProcessor.getOutput());

    // Configure next track with different trim counts before current track finishes queueing input.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 1);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    ByteBuffer secondInputBuffer = createByteBuffer(new short[] {7, 8, 9, 10});
    trimmingAudioProcessor.queueInput(secondInputBuffer);
    resultBuffer.put(trimmingAudioProcessor.getOutput());
    trimmingAudioProcessor.queueEndOfStream();
    resultBuffer.put(trimmingAudioProcessor.getOutput());
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(3);
    assertThat(createShortArray(resultBuffer)).isEqualTo(new short[] {3, 4, 5, 6});
  }

  @Test
  public void trim_withTrimEndFramesExceedingInputFrames_trimsAllAvailableFrames()
      throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 10);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    // Queue 4 stereo frames (8 shorts), which is fewer than trimEndFrames (10).
    ByteBuffer inputBuffer = createByteBuffer(new short[] {1, 2, 3, 4, 5, 6, 7, 8});
    while (!trimmingAudioProcessor.isEnded()) {
      if (inputBuffer.hasRemaining()) {
        trimmingAudioProcessor.queueInput(inputBuffer);
        if (!inputBuffer.hasRemaining()) {
          trimmingAudioProcessor.queueEndOfStream();
        }
      }
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(4);
    assertThat(resultBuffer.remaining()).isEqualTo(0);
  }

  @Test
  public void flush_whenDeactivatedBeforeReconfiguration_clearsEndBuffer() throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 2);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    // Deactivate for the second stream and flush, then stage a reconfiguration for a third stream.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    ByteBuffer inputBuffer = createByteBuffer(new short[] {1, 2, 3, 4});

    trimmingAudioProcessor.queueInput(inputBuffer);
    ByteBuffer output = trimmingAudioProcessor.getOutput();

    assertThat(createShortArray(output)).isEqualTo(new short[] {1, 2, 3, 4});
  }

  @Test
  public void
      setTrimFrameCount_decreasedBeforeEndOfStream_outputsRemainingEndBufferAndTrimsUpdatedCount()
          throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 3);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    ByteBuffer inputBuffer = createByteBuffer(new short[] {1, 2, 3, 4, 5, 6, 7, 8});
    trimmingAudioProcessor.queueInput(inputBuffer);
    resultBuffer.put(trimmingAudioProcessor.getOutput());

    // Decrease trimEndFrames from 3 to 1 immediately before queueing end of stream.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 1);
    trimmingAudioProcessor.queueEndOfStream();
    while (!trimmingAudioProcessor.isEnded()) {
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(1);
    assertThat(createShortArray(resultBuffer)).isEqualTo(new short[] {1, 2, 3, 4, 5, 6});
  }

  @Test
  public void queueEndOfStream_calledTwiceAfterDecreasingTrimEndFrames_doesNotDoubleTrimEndBuffer()
      throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    ByteBuffer resultBuffer = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder());
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 3);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    ByteBuffer inputBuffer = createByteBuffer(new short[] {1, 2, 3, 4, 5, 6, 7, 8});
    trimmingAudioProcessor.queueInput(inputBuffer);
    resultBuffer.put(trimmingAudioProcessor.getOutput());

    // Decrease trimEndFrames from 3 to 1 and call queueEndOfStream() twice before draining.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 0, /* trimEndFrames= */ 1);
    trimmingAudioProcessor.queueEndOfStream();
    trimmingAudioProcessor.queueEndOfStream();
    while (!trimmingAudioProcessor.isEnded()) {
      resultBuffer.put(trimmingAudioProcessor.getOutput());
    }
    resultBuffer.flip();

    assertThat(trimmingAudioProcessor.getTrimmedFrameCount()).isEqualTo(1);
    assertThat(createShortArray(resultBuffer)).isEqualTo(new short[] {1, 2, 3, 4, 5, 6});
  }

  @Test
  public void isActive_withOnlyTrimStartFrames_deactivatesAfterStartFramesTrimmedAndOutputConsumed()
      throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    boolean isActiveAfterFlush = trimmingAudioProcessor.isActive();
    trimmingAudioProcessor.queueInput(createByteBuffer(new short[] {1, 2, 3, 4}));
    boolean isActiveBeforeGetOutput = trimmingAudioProcessor.isActive();
    ByteBuffer output = trimmingAudioProcessor.getOutput();

    assertThat(isActiveAfterFlush).isTrue();
    assertThat(isActiveBeforeGetOutput).isTrue();
    assertThat(createShortArray(output)).isEqualTo(new short[] {3, 4});
    assertThat(trimmingAudioProcessor.isActive()).isFalse();
    assertThat(trimmingAudioProcessor.getDurationAfterProcessorApplied(1_000_000))
        .isEqualTo(999_978);
  }

  @Test
  public void getDurationAfterProcessorApplied_beforeFlush_returnsUnchangedDuration()
      throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);

    long durationAfterProcessorAppliedUs =
        trimmingAudioProcessor.getDurationAfterProcessorApplied(1_000_000);

    assertThat(durationAfterProcessorAppliedUs).isEqualTo(1_000_000);
  }

  @Test
  public void queueInput_withExactTrimStartFramesAfterReusedBuffer_deactivatesAndEndsCleanly()
      throws Exception {
    TrimmingAudioProcessor trimmingAudioProcessor = new TrimmingAudioProcessor();
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);
    // Queue a buffer larger than trimStartFrames so the internal output buffer is allocated.
    trimmingAudioProcessor.queueInput(createByteBuffer(new short[] {1, 2, 3, 4}));
    ByteBuffer firstOutput = trimmingAudioProcessor.getOutput();
    firstOutput.position(firstOutput.limit());
    // Reconfigure and flush for a second stream with only start trim.
    trimmingAudioProcessor.setTrimFrameCount(/* trimStartFrames= */ 1, /* trimEndFrames= */ 0);
    trimmingAudioProcessor.configure(STEREO_PCM16_FORMAT);
    trimmingAudioProcessor.flush(StreamMetadata.DEFAULT);

    // Queue a buffer with exact trimStartFrames and end the stream without calling getOutput().
    trimmingAudioProcessor.queueInput(createByteBuffer(new short[] {5, 6}));
    boolean isActiveAfterExactStartTrim = trimmingAudioProcessor.isActive();
    trimmingAudioProcessor.queueEndOfStream();

    assertThat(isActiveAfterExactStartTrim).isFalse();
    assertThat(trimmingAudioProcessor.isEnded()).isTrue();
  }
}
