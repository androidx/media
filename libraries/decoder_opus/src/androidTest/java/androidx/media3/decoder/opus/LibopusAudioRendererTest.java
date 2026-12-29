/*
 * Copyright 2026 The Android Open Source Project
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
package androidx.media3.decoder.opus;

import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.format;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.sample;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.test.utils.CapturingAudioSink;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link LibopusAudioRenderer}. */
@RunWith(AndroidJUnit4.class)
public final class LibopusAudioRendererTest {

  private static final byte[] HEADER =
      new byte[] {79, 112, 117, 115, 72, 101, 97, 100, 0, 2, 1, 56, 0, 0, -69, -128, 0, 0, 0};
  // A 20 ms packet that decodes to 960 samples.
  private static final byte[] ENCODED_DATA = new byte[] {-4};
  private static final int SAMPLES_PER_PACKET = 960;
  private static final long PACKET_DURATION_US = 20_000;
  private static final int PRE_SKIP_SAMPLES = 312;
  private static final int SEEK_PRE_ROLL_SAMPLES = 200;
  private static final long SEEK_PRE_ROLL_DURATION_US =
      Util.sampleCountToDurationUs(SEEK_PRE_ROLL_SAMPLES, OpusDecoder.SAMPLE_RATE);
  private static final Format FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_OPUS)
          .setChannelCount(2)
          .setSampleRate(OpusDecoder.SAMPLE_RATE)
          .setInitializationData(
              ImmutableList.of(
                  HEADER,
                  buildNativeOrderByteArray(sampleCountToNanoseconds(PRE_SKIP_SAMPLES)),
                  buildNativeOrderByteArray(sampleCountToNanoseconds(SEEK_PRE_ROLL_SAMPLES))))
          .build();
  // A format with Opus's default 80 ms (3840-sample, 4-packet) seek pre-roll.
  private static final Format FORMAT_WITH_DEFAULT_SEEK_PRE_ROLL =
      FORMAT
          .buildUpon()
          .setInitializationData(
              ImmutableList.of(
                  HEADER,
                  buildNativeOrderByteArray(sampleCountToNanoseconds(PRE_SKIP_SAMPLES)),
                  buildNativeOrderByteArray(sampleCountToNanoseconds(/* sampleCount= */ 3840))))
          .build();
  // A format that the test renderer can't decode with the decoder it created for FORMAT.
  private static final Format OTHER_FORMAT = FORMAT.buildUpon().setLabel("other").build();
  private static final long SECOND_STREAM_OFFSET_US = 1_000_000;
  private static final long THIRD_STREAM_OFFSET_US = 2_000_000;
  // The first packet of a stream that's read from its start starts 10 ms after the stream offset.
  private static final long POSITIVE_FIRST_PACKET_TIME_US = 10_000;
  private static final long TIMEOUT_MS = 10_000;

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Before
  public void setUp() {
    assertWithMessage("Opus library not available").that(OpusLibrary.isAvailable()).isTrue();
    Flags.enableFlag(Flags.FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP);
  }

  @Test
  public void resetPosition_afterNextStreamOffsetQueued_trimsPreSkip() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          // Stream 1 starts mid-stream, so its decoder isn't set up to trim the pre-skip on a
          // later reset to a stream start.
          enable(
              renderer,
              createSampleStream(FORMAT, 0, PACKET_DURATION_US, 2 * PACKET_DURATION_US),
              /* startPositionUs= */ PACKET_DURATION_US,
              /* offsetUs= */ 0);
          renderUntil(renderer, PACKET_DURATION_US, renderer::hasReadStreamToEnd);
          // Stream 2's offset is queued while stream 1's buffers are still in the decoder.
          replaceStream(
              renderer,
              createSampleStream(FORMAT, 0, PACKET_DURATION_US, 2 * PACKET_DURATION_US),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);

          // Reset to the start of stream 2 before any of its samples are read.
          renderer.resetPosition(
              SECOND_STREAM_OFFSET_US, /* sampleStreamIsResetToKeyFrame= */ true);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
        });

    // The pre-skip is trimmed rather than the seek pre-roll, without moving the timestamp.
    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers, SECOND_STREAM_OFFSET_US, /* expectedTimeUs= */ SECOND_STREAM_OFFSET_US);
  }

  @Test
  public void enable_atStreamStartWithPositiveFirstPacketTime_trimsPreSkip() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enable(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ 0,
              /* offsetUs= */ 0);
          renderUntilBufferAtOrAfter(renderer, /* timeUs= */ 0);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers, /* timeUs= */ 0, /* expectedTimeUs= */ POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void resetPosition_toStreamStartWithPositiveFirstTime_trimsPreSkip() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          FakeSampleStream sampleStream = createPositiveFirstPacketTimeSampleStream(FORMAT);
          enable(renderer, sampleStream, /* startPositionUs= */ 0, /* offsetUs= */ 0);
          renderUntil(renderer, /* positionUs= */ 0, renderer::hasReadStreamToEnd);

          // Seek back to the start of the stream, which flushes the decoder.
          assertThat(sampleStream.seekToUs(POSITIVE_FIRST_PACKET_TIME_US, false)).isTrue();
          renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntilBufferAtOrAfter(renderer, /* timeUs= */ 0);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers, /* timeUs= */ 0, /* expectedTimeUs= */ POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void resetPosition_midStreamWithPositiveFirstTime_trimsSeekPreRoll() throws Exception {
    long seekPositionUs = POSITIVE_FIRST_PACKET_TIME_US + PACKET_DURATION_US;
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          FakeSampleStream sampleStream = createPositiveFirstPacketTimeSampleStream(FORMAT);
          enable(renderer, sampleStream, /* startPositionUs= */ 0, /* offsetUs= */ 0);
          renderUntil(renderer, /* positionUs= */ 0, renderer::hasReadStreamToEnd);

          // Seek to the second packet, which flushes the decoder.
          assertThat(sampleStream.seekToUs(seekPositionUs, false)).isTrue();
          renderer.resetPosition(seekPositionUs, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntilBufferAtOrAfter(renderer, seekPositionUs);
        });

    assertFirstBufferAtOrAfterTrimsSeekPreRoll(buffers, seekPositionUs);
  }

  @Test
  public void replaceStream_fromEmptyMidStreamStartToStreamStart_trimsPreSkip() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          // Stream 1 has no samples (or format), so the decoder is only created for stream 2.
          enable(
              renderer,
              createSampleStream(FORMAT),
              /* startPositionUs= */ PACKET_DURATION_US,
              /* offsetUs= */ 0);
          renderUntil(renderer, PACKET_DURATION_US, renderer::hasReadStreamToEnd);
          replaceStream(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers,
        SECOND_STREAM_OFFSET_US,
        /* expectedTimeUs= */ SECOND_STREAM_OFFSET_US + POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void replaceStream_afterResetWithoutSamples_trimsPreSkip() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enableMidStream(renderer);
          renderUntil(renderer, PACKET_DURATION_US, renderer::hasReadStreamToEnd);
          // Seek past stream 1's last sample, so the flushed decoder doesn't receive any more
          // buffers before the stream changes.
          long resetPositionUs = 4 * PACKET_DURATION_US;
          renderer.resetPosition(resetPositionUs, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntil(renderer, resetPositionUs, renderer::hasReadStreamToEnd);
          replaceStream(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers,
        SECOND_STREAM_OFFSET_US,
        /* expectedTimeUs= */ SECOND_STREAM_OFFSET_US + POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void replaceStream_fromMidStreamStartToStreamStart_trimsPreSkip() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enableMidStream(renderer);
          renderUntil(renderer, PACKET_DURATION_US, renderer::hasReadStreamToEnd);
          replaceStream(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers,
        SECOND_STREAM_OFFSET_US,
        /* expectedTimeUs= */ SECOND_STREAM_OFFSET_US + POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void replaceStream_fromStreamStartToMidStreamStart_trimsSeekPreRoll() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enable(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ 0,
              /* offsetUs= */ 0);
          renderUntil(renderer, /* positionUs= */ 0, renderer::hasReadStreamToEnd);
          replaceStream(
              renderer,
              createMidStreamSampleStream(FORMAT),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US + PACKET_DURATION_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
        });

    assertFirstBufferAtOrAfterTrimsSeekPreRoll(
        buffers, SECOND_STREAM_OFFSET_US + PACKET_DURATION_US);
  }

  @Test
  public void replaceStream_afterEmptyMidStream_trimsPreSkipAtNextStart() throws Exception {
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enableMidStream(renderer);
          renderUntil(renderer, PACKET_DURATION_US, renderer::hasReadStreamToEnd);
          // Stream 2 starts mid-stream and has no samples.
          replaceStream(
              renderer,
              createSampleStream(FORMAT),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US + PACKET_DURATION_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderUntil(renderer, PACKET_DURATION_US, renderer::hasReadStreamToEnd);
          replaceStream(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ THIRD_STREAM_OFFSET_US,
              /* offsetUs= */ THIRD_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, THIRD_STREAM_OFFSET_US);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers,
        THIRD_STREAM_OFFSET_US,
        /* expectedTimeUs= */ THIRD_STREAM_OFFSET_US + POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void resetPosition_recreatingDecoder_trimsPreSkipAtNextStreamStart() throws Exception {
    long resetPositionUs = 3 * PACKET_DURATION_US;
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          // Stream 1 changes to a format that needs a new decoder after its first samples.
          enable(
              renderer,
              createSampleStream(
                  ImmutableList.of(
                      sample(PACKET_DURATION_US, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      sample(2 * PACKET_DURATION_US, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      format(OTHER_FORMAT),
                      sample(resetPositionUs, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      sample(4 * PACKET_DURATION_US, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      END_OF_STREAM_ITEM)),
              /* startPositionUs= */ PACKET_DURATION_US,
              /* offsetUs= */ 0);
          renderUntil(
              renderer, PACKET_DURATION_US, () -> renderer.nonReusableFormatChangeCount > 0);

          // Reset while the old decoder is waiting to be replaced, so the reset recreates it.
          renderer.resetPosition(resetPositionUs, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntil(renderer, resetPositionUs, renderer::hasReadStreamToEnd);
          replaceStream(
              renderer,
              createPositiveFirstPacketTimeSampleStream(OTHER_FORMAT),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
        });

    assertFirstBufferAtOrAfterTrimsSeekPreRoll(buffers, resetPositionUs);
    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers,
        SECOND_STREAM_OFFSET_US,
        /* expectedTimeUs= */ SECOND_STREAM_OFFSET_US + POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void replaceStream_multiPacketSeekPreRoll_updatesSinkOffset() throws Exception {
    List<Long> outputStreamOffsetsUs = new ArrayList<>();
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enable(
              renderer,
              FORMAT_WITH_DEFAULT_SEEK_PRE_ROLL,
              createPositiveFirstPacketTimeSampleStream(FORMAT_WITH_DEFAULT_SEEK_PRE_ROLL),
              /* startPositionUs= */ 0,
              /* offsetUs= */ 0);
          renderUntil(renderer, /* positionUs= */ 0, renderer::hasReadStreamToEnd);
          // Stream 2 starts mid-stream with an 80 ms (4-packet) seek pre-roll, so the first 4
          // packets (including the one marked BUFFER_FLAG_FIRST_SAMPLE) are skipped completely.
          replaceStream(
              renderer,
              FORMAT_WITH_DEFAULT_SEEK_PRE_ROLL,
              createSampleStream(
                  FORMAT_WITH_DEFAULT_SEEK_PRE_ROLL,
                  PACKET_DURATION_US,
                  2 * PACKET_DURATION_US,
                  3 * PACKET_DURATION_US,
                  4 * PACKET_DURATION_US,
                  5 * PACKET_DURATION_US),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US + PACKET_DURATION_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
          outputStreamOffsetsUs.addAll(renderer.audioSink.outputStreamOffsetsUs);
        });

    assertThat(outputStreamOffsetsUs).containsAtLeast(0L, SECOND_STREAM_OFFSET_US).inOrder();
    RenderedBuffer buffer =
        checkNotNull(findFirstBufferAtOrAfter(buffers, SECOND_STREAM_OFFSET_US));
    assertThat(buffer.timeUs).isEqualTo(SECOND_STREAM_OFFSET_US + 5 * PACKET_DURATION_US);
    assertThat(buffer.frameCount).isEqualTo(SAMPLES_PER_PACKET);
  }

  @Test
  public void render_inStreamFormatChangeAfterStart_trimsSeekPreRoll() throws Exception {
    long formatChangeTimeUs = 2 * PACKET_DURATION_US;
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enable(
              renderer,
              createSampleStream(
                  ImmutableList.of(
                      sample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      sample(PACKET_DURATION_US, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      format(OTHER_FORMAT),
                      sample(formatChangeTimeUs, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      sample(3 * PACKET_DURATION_US, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      END_OF_STREAM_ITEM)),
              /* startPositionUs= */ 0,
              /* offsetUs= */ 0);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, formatChangeTimeUs);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(buffers, /* timeUs= */ 0, /* expectedTimeUs= */ 0);
    assertFirstBufferAtOrAfterTrimsSeekPreRoll(buffers, formatChangeTimeUs);
  }

  @Test
  public void resetPosition_recreatingDecoderToStreamStart_trimsPreSkip() throws Exception {
    long midStreamPositionUs = POSITIVE_FIRST_PACKET_TIME_US + PACKET_DURATION_US;
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          // Start mid-stream on FORMAT, trigger a non-reusable change to OTHER_FORMAT, then seek
          // back to the start of the stream (which already uses OTHER_FORMAT so the decoder
          // recreated during resetPosition decodes the first packet).
          FakeSampleStream sampleStream =
              createSampleStream(
                  OTHER_FORMAT,
                  ImmutableList.of(
                      sample(POSITIVE_FIRST_PACKET_TIME_US, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      format(FORMAT),
                      sample(midStreamPositionUs, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      format(OTHER_FORMAT),
                      sample(
                          POSITIVE_FIRST_PACKET_TIME_US + 2 * PACKET_DURATION_US,
                          C.BUFFER_FLAG_KEY_FRAME,
                          ENCODED_DATA),
                      END_OF_STREAM_ITEM));
          assertThat(sampleStream.seekToUs(midStreamPositionUs, /* allowTimeBeyondBuffer= */ false))
              .isTrue();
          enable(
              renderer,
              sampleStream,
              /* startPositionUs= */ midStreamPositionUs,
              /* offsetUs= */ 0);
          renderUntil(
              renderer, midStreamPositionUs, () -> renderer.nonReusableFormatChangeCount > 0);

          assertThat(
                  sampleStream.seekToUs(
                      POSITIVE_FIRST_PACKET_TIME_US, /* allowTimeBeyondBuffer= */ false))
              .isTrue();
          renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntilBufferAtOrAfter(renderer, /* timeUs= */ 0);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers, /* timeUs= */ 0, /* expectedTimeUs= */ POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void resetPosition_flushedDecoderWithFormatChange_trimsPreSkip() throws Exception {
    long midStreamPositionUs = POSITIVE_FIRST_PACKET_TIME_US + PACKET_DURATION_US;
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          // Start mid-stream on FORMAT with an active decoder, seek back to stream start (which
          // flushes the decoder without recreating it), then hit a non-reusable format change to
          // OTHER_FORMAT on the first read after onPositionReset() has returned.
          FakeSampleStream sampleStream =
              createSampleStream(
                  OTHER_FORMAT,
                  ImmutableList.of(
                      sample(POSITIVE_FIRST_PACKET_TIME_US, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      format(FORMAT),
                      sample(midStreamPositionUs, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA),
                      END_OF_STREAM_ITEM));
          assertThat(sampleStream.seekToUs(midStreamPositionUs, /* allowTimeBeyondBuffer= */ false))
              .isTrue();
          enable(
              renderer,
              sampleStream,
              /* startPositionUs= */ midStreamPositionUs,
              /* offsetUs= */ 0);
          renderUntilBufferAtOrAfter(renderer, midStreamPositionUs);

          assertThat(
                  sampleStream.seekToUs(
                      POSITIVE_FIRST_PACKET_TIME_US, /* allowTimeBeyondBuffer= */ false))
              .isTrue();
          renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntilBufferAtOrAfter(renderer, /* timeUs= */ 0);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers, /* timeUs= */ 0, /* expectedTimeUs= */ POSITIVE_FIRST_PACKET_TIME_US);
  }

  // The following tests check that with the flag off, the renderer behaves as before the flag
  // was added.

  @Test
  public void enable_withFlagOffAndPositiveFirstPacketTime_trimsPreSkip() throws Exception {
    Flags.disableFlag(Flags.FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP);
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enable(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ 0,
              /* offsetUs= */ 0);
          renderUntilBufferAtOrAfter(renderer, /* timeUs= */ 0);
        });

    assertFirstBufferAtOrAfterTrimsPreSkip(
        buffers, /* timeUs= */ 0, /* expectedTimeUs= */ POSITIVE_FIRST_PACKET_TIME_US);
  }

  @Test
  public void resetPosition_withFlagOffToStreamStart_trimsSeekPreRoll() throws Exception {
    Flags.disableFlag(Flags.FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP);
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          FakeSampleStream sampleStream = createPositiveFirstPacketTimeSampleStream(FORMAT);
          enable(renderer, sampleStream, /* startPositionUs= */ 0, /* offsetUs= */ 0);
          renderUntil(renderer, /* positionUs= */ 0, renderer::hasReadStreamToEnd);

          assertThat(sampleStream.seekToUs(POSITIVE_FIRST_PACKET_TIME_US, false)).isTrue();
          renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntilBufferAtOrAfter(renderer, /* timeUs= */ 0);
        });

    // Without the flag, the seek pre-roll is trimmed without advancing the timestamp.
    RenderedBuffer buffer = checkNotNull(findFirstBufferAtOrAfter(buffers, /* timeUs= */ 0));
    assertThat(buffer.timeUs).isEqualTo(POSITIVE_FIRST_PACKET_TIME_US);
    assertThat(buffer.frameCount).isEqualTo(SAMPLES_PER_PACKET - SEEK_PRE_ROLL_SAMPLES);
  }

  @Test
  public void resetPosition_withFlagOffMidStream_trimsSeekPreRoll() throws Exception {
    Flags.disableFlag(Flags.FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP);
    long seekPositionUs = POSITIVE_FIRST_PACKET_TIME_US + PACKET_DURATION_US;
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          FakeSampleStream sampleStream = createPositiveFirstPacketTimeSampleStream(FORMAT);
          enable(renderer, sampleStream, /* startPositionUs= */ 0, /* offsetUs= */ 0);
          renderUntil(renderer, /* positionUs= */ 0, renderer::hasReadStreamToEnd);

          assertThat(sampleStream.seekToUs(seekPositionUs, false)).isTrue();
          renderer.resetPosition(seekPositionUs, /* sampleStreamIsResetToKeyFrame= */ true);
          renderUntilBufferAtOrAfter(renderer, seekPositionUs);
        });

    // Without the flag, the seek pre-roll is trimmed without advancing the timestamp.
    RenderedBuffer buffer = checkNotNull(findFirstBufferAtOrAfter(buffers, seekPositionUs));
    assertThat(buffer.timeUs).isEqualTo(seekPositionUs);
    assertThat(buffer.frameCount).isEqualTo(SAMPLES_PER_PACKET - SEEK_PRE_ROLL_SAMPLES);
  }

  @Test
  public void replaceStream_withFlagOff_doesNotTrimPreSkipOnReusedDecoder() throws Exception {
    Flags.disableFlag(Flags.FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP);
    List<RenderedBuffer> buffers =
        runOnPlaybackThread(renderer -> {
          enable(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ 0,
              /* offsetUs= */ 0);
          renderUntil(renderer, /* positionUs= */ 0, renderer::hasReadStreamToEnd);
          replaceStream(
              renderer,
              createPositiveFirstPacketTimeSampleStream(FORMAT),
              /* startPositionUs= */ SECOND_STREAM_OFFSET_US,
              /* offsetUs= */ SECOND_STREAM_OFFSET_US);
          renderer.setCurrentStreamFinal();
          renderUntilBufferAtOrAfter(renderer, SECOND_STREAM_OFFSET_US);
        });

    RenderedBuffer buffer =
        checkNotNull(findFirstBufferAtOrAfter(buffers, SECOND_STREAM_OFFSET_US));
    assertThat(buffer.timeUs).isEqualTo(SECOND_STREAM_OFFSET_US + POSITIVE_FIRST_PACKET_TIME_US);
    assertThat(buffer.frameCount).isEqualTo(SAMPLES_PER_PACKET);
  }

  /** Enables the renderer for a stream that starts at a mid-stream position. */
  private static void enableMidStream(TestRenderer renderer) throws Exception {
    enable(
        renderer,
        createMidStreamSampleStream(FORMAT),
        /* startPositionUs= */ PACKET_DURATION_US,
        /* offsetUs= */ 0);
  }

  private static void enable(
      TestRenderer renderer, FakeSampleStream sampleStream, long startPositionUs, long offsetUs)
      throws Exception {
    enable(renderer, FORMAT, sampleStream, startPositionUs, offsetUs);
  }

  private static void enable(
      TestRenderer renderer,
      Format format,
      FakeSampleStream sampleStream,
      long startPositionUs,
      long offsetUs)
      throws Exception {
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        sampleStream,
        /* positionUs= */ startPositionUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        startPositionUs,
        offsetUs,
        new MediaSource.MediaPeriodId(new Object()));
  }

  private static void replaceStream(
      TestRenderer renderer, FakeSampleStream sampleStream, long startPositionUs, long offsetUs)
      throws Exception {
    replaceStream(renderer, FORMAT, sampleStream, startPositionUs, offsetUs);
  }

  private static void replaceStream(
      TestRenderer renderer,
      Format format,
      FakeSampleStream sampleStream,
      long startPositionUs,
      long offsetUs)
      throws Exception {
    renderer.replaceStream(
        new Format[] {format},
        sampleStream,
        startPositionUs,
        offsetUs,
        new MediaSource.MediaPeriodId(new Object()));
  }

  private static void renderUntil(TestRenderer renderer, long positionUs, BooleanSupplier condition)
      throws Exception {
    long deadlineMs = SystemClock.elapsedRealtime() + TIMEOUT_MS;
    while (!condition.getAsBoolean()) {
      assertThat(SystemClock.elapsedRealtime()).isLessThan(deadlineMs);
      renderer.render(positionUs, SystemClock.elapsedRealtime() * 1000);
    }
  }

  private static void renderUntilBufferAtOrAfter(TestRenderer renderer, long timeUs)
      throws Exception {
    renderUntil(
        renderer,
        timeUs,
        () -> findFirstBufferAtOrAfter(renderer.audioSink.renderedBuffers, timeUs) != null);
  }

  private static void assertFirstBufferAtOrAfterTrimsPreSkip(
      List<RenderedBuffer> buffers, long timeUs, long expectedTimeUs) {
    RenderedBuffer buffer = checkNotNull(findFirstBufferAtOrAfter(buffers, timeUs));
    // The pre-skip is trimmed without moving the timestamp.
    assertThat(buffer.timeUs).isEqualTo(expectedTimeUs);
    assertThat(buffer.frameCount).isEqualTo(SAMPLES_PER_PACKET - PRE_SKIP_SAMPLES);
  }

  private static void assertFirstBufferAtOrAfterTrimsSeekPreRoll(
      List<RenderedBuffer> buffers, long packetTimeUs) {
    RenderedBuffer buffer = checkNotNull(findFirstBufferAtOrAfter(buffers, packetTimeUs));
    // The seek pre-roll is trimmed and the timestamp is advanced past it.
    assertThat(buffer.timeUs).isEqualTo(packetTimeUs + SEEK_PRE_ROLL_DURATION_US);
    assertThat(buffer.frameCount).isEqualTo(SAMPLES_PER_PACKET - SEEK_PRE_ROLL_SAMPLES);
  }

  private static @Nullable RenderedBuffer findFirstBufferAtOrAfter(
      List<RenderedBuffer> buffers, long timeUs) {
    for (RenderedBuffer buffer : buffers) {
      if (buffer.timeUs >= timeUs) {
        return buffer;
      }
    }
    return null;
  }

  /**
   * Runs {@code test} on a thread with a {@link android.os.Looper}, as renderers require, and
   * returns the buffers rendered since the last position reset.
   */
  private static List<RenderedBuffer> runOnPlaybackThread(RendererTest test) throws Exception {
    HandlerThread playbackThread = new HandlerThread("LibopusAudioRendererTest");
    playbackThread.start();
    try {
      FutureTask<List<RenderedBuffer>> task =
          new FutureTask<>(() -> {
            TestRenderer renderer = new TestRenderer(new RecordingAudioSink());
            renderer.init(/* index= */ 0, PlayerId.UNSET, Clock.DEFAULT);
            try {
              test.run(renderer);
              return new ArrayList<>(renderer.audioSink.renderedBuffers);
            } finally {
              if (renderer.getState() != TestRenderer.STATE_DISABLED) {
                renderer.disable();
              }
              renderer.reset();
            }
          });
      new Handler(playbackThread.getLooper()).post(task);
      try {
        return task.get();
      } catch (ExecutionException e) {
        Throwable cause = e.getCause();
        if (cause instanceof Exception) {
          throw (Exception) cause;
        } else if (cause instanceof Error) {
          throw (Error) cause;
        }
        throw e;
      }
    } finally {
      playbackThread.quit();
    }
  }

  private interface RendererTest {
    void run(TestRenderer renderer) throws Exception;
  }

  /** Returns a stream read from its start whose first packet is after the stream offset. */
  private static FakeSampleStream createPositiveFirstPacketTimeSampleStream(Format format) {
    return createSampleStream(
        format,
        POSITIVE_FIRST_PACKET_TIME_US,
        POSITIVE_FIRST_PACKET_TIME_US + PACKET_DURATION_US,
        POSITIVE_FIRST_PACKET_TIME_US + 2 * PACKET_DURATION_US);
  }

  /** Returns a stream whose samples start at {@link #PACKET_DURATION_US}, for mid-stream starts. */
  private static FakeSampleStream createMidStreamSampleStream(Format format) {
    return createSampleStream(
        format, PACKET_DURATION_US, 2 * PACKET_DURATION_US, 3 * PACKET_DURATION_US);
  }

  private static FakeSampleStream createSampleStream(Format format, long... sampleTimesUs) {
    List<FakeSampleStreamItem> items = new ArrayList<>();
    for (long sampleTimeUs : sampleTimesUs) {
      items.add(sample(sampleTimeUs, C.BUFFER_FLAG_KEY_FRAME, ENCODED_DATA));
    }
    items.add(END_OF_STREAM_ITEM);
    return createSampleStream(format, items);
  }

  private static FakeSampleStream createSampleStream(List<FakeSampleStreamItem> items) {
    return createSampleStream(FORMAT, items);
  }

  private static FakeSampleStream createSampleStream(
      Format format, List<FakeSampleStreamItem> items) {
    FakeSampleStream sampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format,
            items);
    sampleStream.writeData(/* startPositionUs= */ 0);
    return sampleStream;
  }

  private static long sampleCountToNanoseconds(long sampleCount) {
    return (sampleCount * C.NANOS_PER_SECOND) / OpusDecoder.SAMPLE_RATE;
  }

  private static byte[] buildNativeOrderByteArray(long value) {
    return ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).array();
  }

  /** A renderer that reuses its decoder across streams with the same format. */
  private static final class TestRenderer extends LibopusAudioRenderer {

    private final RecordingAudioSink audioSink;
    private int nonReusableFormatChangeCount;

    TestRenderer(RecordingAudioSink audioSink) {
      super(/* eventHandler= */ null, /* eventListener= */ null, audioSink);
      this.audioSink = audioSink;
    }

    @Override
    protected DecoderReuseEvaluation canReuseDecoder(
        String decoderName, Format oldFormat, Format newFormat) {
      if (oldFormat.equals(newFormat)) {
        return new DecoderReuseEvaluation(
            decoderName,
            oldFormat,
            newFormat,
            DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
            /* discardReasons= */ 0);
      }
      nonReusableFormatChangeCount++;
      return super.canReuseDecoder(decoderName, oldFormat, newFormat);
    }
  }

  private static final class RenderedBuffer {

    final long timeUs;
    final int frameCount;

    RenderedBuffer(long timeUs, int frameCount) {
      this.timeUs = timeUs;
      this.frameCount = frameCount;
    }
  }

  /**
   * An audio sink that records the timestamp and frame count of each buffer since the last flush,
   * and consumes the buffers without playing them.
   */
  private static final class RecordingAudioSink extends ForwardingAudioSink {

    private final List<RenderedBuffer> renderedBuffers;
    private final List<Long> outputStreamOffsetsUs;
    private int pcmFrameSize;

    RecordingAudioSink() {
      super(CapturingAudioSink.create());
      renderedBuffers = new ArrayList<>();
      outputStreamOffsetsUs = new ArrayList<>();
    }

    @Override
    public void configure(AudioSinkConfig audioSinkConfig) throws ConfigurationException {
      super.configure(audioSinkConfig);
      pcmFrameSize =
          Util.getPcmFrameSize(
              audioSinkConfig.format.pcmEncoding, audioSinkConfig.format.channelCount);
    }

    @Override
    public void setOutputStreamOffsetUs(long outputStreamOffsetUs) {
      super.setOutputStreamOffsetUs(outputStreamOffsetUs);
      outputStreamOffsetsUs.add(outputStreamOffsetUs);
    }

    @Override
    public boolean handleBuffer(
        ByteBuffer buffer, long presentationTimeUs, int encodedAccessUnitCount) {
      if (buffer.hasRemaining()) {
        renderedBuffers.add(
            new RenderedBuffer(presentationTimeUs, buffer.remaining() / pcmFrameSize));
        buffer.position(buffer.limit());
      }
      return true;
    }

    @Override
    public void flush() {
      super.flush();
      renderedBuffers.clear();
    }
  }
}
