/*
 * Copyright 2023 The Android Open Source Project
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

import static androidx.media3.common.util.Util.msToUs;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.media.AudioFormat;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.os.SystemClock;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.util.Util;
import androidx.media3.test.utils.FakeClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link AudioTrackPositionTracker}. */
@RunWith(AndroidJUnit4.class)
public class AudioTrackPositionTrackerTest {
  private static final long LARGE_WRITTEN_FRAMES = 1_000_000_000L;
  private static final android.media.AudioAttributes AUDIO_ATTRIBUTES =
      AudioAttributes.DEFAULT.getPlatformAudioAttributes();
  private static final int BYTES_PER_FRAME_16_BIT = 2;
  private static final int CHANNEL_COUNT_STEREO = 2;
  private static final int OUTPUT_PCM_FRAME_SIZE =
      Util.getPcmFrameSize(C.ENCODING_PCM_16BIT, CHANNEL_COUNT_STEREO);
  private static final int SAMPLE_RATE = 44100;
  private static final long START_TIME_MS = 9999L;
  private static final long TIME_TO_ADVANCE_MS = 1000L;
  private static final int MIN_BUFFER_SIZE =
      AudioTrack.getMinBufferSize(
          SAMPLE_RATE, Util.getAudioTrackChannelConfig(CHANNEL_COUNT_STEREO), C.ENCODING_PCM_16BIT);
  private static final AudioFormat AUDIO_FORMAT =
      Util.getAudioFormat(
          SAMPLE_RATE, Util.getAudioTrackChannelConfig(CHANNEL_COUNT_STEREO), C.ENCODING_PCM_16BIT);
  private static final long DEFAULT_TIMEOUT_MS = 10_000;

  private final FakeClock clock =
      new FakeClock(/* initialTimeMs= */ START_TIME_MS, /* isAutoAdvancing= */ true);
  private final AudioTrack audioTrack = createDefaultAudioTrack();

  @Test
  public void getCurrentPositionUs_withoutExpectRawPlaybackHeadReset_doesNotReturnWrappedValue() {
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Advance and write to audio track at least twice.
    for (int i = 0; i < 2; i++) {
      writeBytesAndAdvanceTime(audioTrack);
      long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    }

    // Reset audio track and write bytes without expecting playback head reset.
    audioTrack.flush();
    writeBytesAndAdvanceTime(audioTrack);

    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isLessThan(Util.sampleCountToDurationUs(1L << 32, SAMPLE_RATE));
  }

  @Test
  public void getCurrentPositionUs_withExpectRawPlaybackHeadReset_returnsAccumulatedPosition() {
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Advance and write to audio track at least twice to move rawHeadPosition past wrap point.
    for (int i = 0; i < 2; i++) {
      writeBytesAndAdvanceTime(audioTrack);
      long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    }

    // Reset audio track to simulate track reuse and transition.
    // Set tracker to expect playback head reset.
    audioTrack.flush();
    audioTrackPositionTracker.expectRawPlaybackHeadReset();
    writeBytesAndAdvanceTime(audioTrack);

    // Expected position is msToUs(# of writes)*TIME_TO_ADVANCE_MS.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isEqualTo(3000000L);
  }

  @Test
  public void getCurrentPositionUs_withExpectPositionResetThenPause_returnsCorrectPosition() {
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Advance and write to audio track at least twice to move rawHeadPosition past wrap point.
    for (int i = 0; i < 2; i++) {
      writeBytesAndAdvanceTime(audioTrack);
      long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    }
    // Reset audio track to simulate track transition and set tracker to expect playback head reset.
    audioTrack.flush();
    audioTrackPositionTracker.expectRawPlaybackHeadReset();
    writeBytesAndAdvanceTime(audioTrack);
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isEqualTo(3000000L);

    // Pause tracker, pause audio track, and advance time to test that position does not change
    // during pause
    audioTrackPositionTracker.pause();
    audioTrack.pause();
    clock.advanceTime(TIME_TO_ADVANCE_MS);

    // Expected position is msToUs(# of writes)*TIME_TO_ADVANCE_MS.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isEqualTo(3000000L);
  }

  @Test
  public void getCurrentPositionUs_withAudioTrackFlushAndResettingTracker_returnsCorrectPosition() {
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Advance and write to audio track at least twice to move rawHeadPosition past wrap point.
    for (int i = 0; i < 2; i++) {
      writeBytesAndAdvanceTime(audioTrack);
      long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    }
    // Reset audio track and set tracker to expect playback head reset to simulate track transition.
    audioTrack.flush();
    audioTrackPositionTracker.expectRawPlaybackHeadReset();
    writeBytesAndAdvanceTime(audioTrack);
    // Test for correct setup with current position being accumulated position.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isEqualTo(3000000L);

    // Set new audio track and reset position tracker to simulate transition to new AudioTrack.
    audioTrack.flush();
    audioTrackPositionTracker.reset();
    audioTrackPositionTracker.start();
    audioTrack.play();
    writeBytesAndAdvanceTime(audioTrack);

    // Expected position is msToUs(1 write)*TIME_TO_ADVANCE_MS.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isEqualTo(1000000L);
  }

  @Test
  public void getCurrentPositionUs_withPlaybackHeadPositionWrapAround_returnsWrappedValue() {
    AudioTrack audioTrack = mock(AudioTrack.class);
    when(audioTrack.getSampleRate()).thenReturn(SAMPLE_RATE);
    when(audioTrack.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(audioTrack.getPlaybackHeadPosition())
        .thenReturn(-1) // 0xFFFFFFFFL (4,294,967,295 frames)
        .thenReturn(SAMPLE_RATE); // 44100 frames (wrapped around past 2^32)
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();

    long writtenFrames = 5_000_000_000L;
    // Advance and sample to establish rawHeadPosition near 2^32.
    long unused = audioTrackPositionTracker.getCurrentPositionUs(writtenFrames);
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionUs = audioTrackPositionTracker.getCurrentPositionUs(writtenFrames);

    assertThat(positionUs).isGreaterThan(Util.sampleCountToDurationUs(1L << 32, SAMPLE_RATE));
  }

  @Test
  public void getCurrentPositionUs_withDecreasingPlaybackHeadPosition_doesNotReturnWrappedValue() {
    AudioTrack audioTrack = mock(AudioTrack.class);
    when(audioTrack.getSampleRate()).thenReturn(SAMPLE_RATE);
    when(audioTrack.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(audioTrack.getPlaybackHeadPosition()).thenReturn(SAMPLE_RATE * 2).thenReturn(SAMPLE_RATE);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();

    long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionUs = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    assertThat(positionUs).isLessThan(Util.sampleCountToDurationUs(1L << 32, SAMPLE_RATE));
  }

  @Test
  public void
      getCurrentPositionUs_withResidualPlaybackHeadPositionResettingToZero_doesNotReturnWrappedValue() {
    AudioTrack audioTrack = mock(AudioTrack.class);
    when(audioTrack.getSampleRate()).thenReturn(SAMPLE_RATE);
    when(audioTrack.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    // Simulate initial residual head position from a prior track on direct/passthrough HAL stream,
    // which then resets to 0.
    when(audioTrack.getPlaybackHeadPosition()).thenReturn(24_576).thenReturn(0);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();

    long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionUs = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    assertThat(positionUs).isLessThan(Util.sampleCountToDurationUs(1L << 32, SAMPLE_RATE));
    // Verify that the position is within normal elapsed time (< 5s), not wrapped past 2^32 frames
    // (~27 hours) or clamped to LARGE_WRITTEN_FRAMES (~6.3 hours).
    assertThat(positionUs).isLessThan(Util.msToUs(5000));
  }

  @Test
  public void
      getCurrentPositionUs_withUnexpectedDecreasingPlaybackHeadPosition_clearsStaleOffsets() {
    AudioTrack audioTrack = mock(AudioTrack.class);
    when(audioTrack.getSampleRate()).thenReturn(SAMPLE_RATE);
    when(audioTrack.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(audioTrack.getPlaybackHeadPosition())
        .thenReturn(SAMPLE_RATE * 2)
        .thenReturn(SAMPLE_RATE)
        .thenReturn(SAMPLE_RATE + (SAMPLE_RATE / 2));
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();

    // Sample initial head position to populate playhead offset.
    long initialPositionUs = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    assertThat(initialPositionUs).isEqualTo(2_000_000L);

    clock.advanceTime(TIME_TO_ADVANCE_MS);
    // Head position unexpectedly drops to SAMPLE_RATE (1 second). Tracker should reset sync params
    // and report 1 second instead of averaging with or extrapolating from the stale playhead offset
    // (which would report 2 seconds).
    long positionUs = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    assertThat(positionUs).isEqualTo(1_000_000L);

    clock.advanceTime(500L);
    long postDropPositionUs = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    assertThat(postDropPositionUs).isEqualTo(1_500_000L);
  }

  @Test
  public void getCurrentPositionUs_afterHandleEndOfStreamWithPause_returnsCorrectPosition() {
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    for (int i = 0; i < 2; i++) {
      writeBytesAndAdvanceTime(audioTrack);
    }
    audioTrackPositionTracker.handleEndOfStream(2_000_000L);

    audioTrackPositionTracker.pause();
    audioTrack.pause();
    // Advance time during paused state.
    clock.advanceTime(2_000L);

    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isEqualTo(2_000_000L);
  }

  @Test
  public void getCurrentPositionUs_afterHandleEndOfStreamWithPausePlay_returnsCorrectPosition() {
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    for (int i = 0; i < 2; i++) {
      writeBytesAndAdvanceTime(audioTrack);
    }
    // Provide Long.MAX_VALUE so that tracker relies on estimation and not total duration.
    audioTrackPositionTracker.handleEndOfStream(Long.MAX_VALUE);

    audioTrackPositionTracker.pause();
    audioTrack.pause();
    // Advance time during paused state.
    clock.advanceTime(2_000L);
    audioTrackPositionTracker.start();
    audioTrack.play();

    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isEqualTo(2_000_000L);
  }

  @Test
  public void onPositionAdvancing_isTriggeredWhenPlaying() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            listener,
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    // Start the tracker to set the initial position for advancing check.
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Write data to advance the position.
    writeBytesAndAdvanceTime(audioTrack);

    // Call getCurrentPositionUs() to request an update.
    long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    verify(listener).onPositionAdvancing(anyLong());
  }

  @Test
  public void onPositionAdvancing_isNotTriggeredWhenPaused() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            listener,
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    // Start the tracker to set the initial position for advancing check.
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Write data to advance the position.
    writeBytesAndAdvanceTime(audioTrack);
    // Pause the tracker and audio track.
    audioTrackPositionTracker.pause();
    audioTrack.pause();

    // Call getCurrentPositionUs() while stopped to request an update.
    long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    verify(listener, never()).onPositionAdvancing(anyLong());
  }

  @Test
  public void onPositionAdvancing_isTriggeredAgainAfterPauseAndResume() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            listener,
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    // Start the tracker to set the initial position for advancing check.
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Write data to advance the position.
    writeBytesAndAdvanceTime(audioTrack);
    // Call getCurrentPositionUs() to request an initial update.
    long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    // Pause the tracker and audio track.
    audioTrackPositionTracker.pause();
    audioTrack.pause();
    // Call getCurrentPositionUs() while paused to request an update.
    unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    // Write some more data to advance the position again.
    writeBytesAndAdvanceTime(audioTrack);
    // Start the tracker again.
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Call getCurrentPositionUs() to request another update.
    unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    verify(listener, times(2)).onPositionAdvancing(anyLong());
  }

  @Test
  public void onPositionAdvancing_isTriggeredWhenStopped() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            listener,
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    // Start the tracker to set the initial position for advancing check.
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Write data to advance the position.
    writeBytesAndAdvanceTime(audioTrack);
    // Simulate stopping the track before the advancing callback is triggered.
    audioTrackPositionTracker.handleEndOfStream(/* writtenFrames= */ SAMPLE_RATE);
    audioTrack.stop();
    verify(listener, never()).onPositionAdvancing(anyLong());

    // Call getCurrentPositionUs() while the track is stopped to request an update.
    long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    verify(listener).onPositionAdvancing(anyLong());
  }

  @Test
  public void onPositionAdvancing_isTriggeredAgainAfterStoppedPauseAndResume() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            listener,
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    // Start the tracker to set the initial position for advancing check.
    audioTrackPositionTracker.start();
    audioTrack.play();
    // Write data to advance the position.
    writeBytesAndAdvanceTime(audioTrack);
    // Simulate stopping the track before the advancing callback is triggered.
    audioTrackPositionTracker.handleEndOfStream(/* writtenFrames= */ SAMPLE_RATE);
    audioTrack.stop();
    // Call getCurrentPositionUs() to request an initial update.
    long unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    // Pause the tracker.
    audioTrackPositionTracker.pause();
    // Call getCurrentPositionUs() while paused to request an update.
    unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    // Start the tracker again.
    audioTrackPositionTracker.start();
    // Call getCurrentPositionUs() to request another update.
    unused = audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);

    verify(listener, times(2)).onPositionAdvancing(anyLong());
  }

  @Test
  public void getCurrentPositionUs_beforeHandleEndOfStream_returnsCorrectValue()
      throws TimeoutException {
    shadowOf(audioTrack).setLatency(200);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    for (int i = 0; i < 3; i++) {
      writeBytesAndAdvanceTime(audioTrack);
    }

    // Position should be less than the total duration. The written bytes have been fully played out
    // from the platform, but the output device hasn't played out them due to the latency.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isLessThan(3_000_000);
    // Position should finally catch up as the clock advancement should cover the latency of the
    // bytes being played out at the output device.
    assertSmoothlyIncrementsCurrentPositionUntilDuration(
        audioTrackPositionTracker, /* durationUs= */ 3_000_000, /* timeToAdvanceMs= */ 100);
  }

  @Test
  public void hasPendingData_afterHandleEndOfStream_returnsCorrectValue() throws TimeoutException {
    shadowOf(audioTrack).setLatency(200);
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    for (int i = 0; i < 3; i++) {
      writeBytesAndAdvanceTime(audioTrack);
    }

    audioTrackPositionTracker.handleEndOfStream(132_300L);

    // Position should be less than the total duration. The written bytes have been fully played out
    // from the platform, but the output device hasn't played out them due to the latency.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES))
        .isLessThan(3_000_000);
    // Position should finally catch up as the clock advancement should cover the latency of the
    // bytes being played out at the output device.
    assertSmoothlyIncrementsCurrentPositionUntilDuration(
        audioTrackPositionTracker, /* durationUs= */ 3_000_000, /* timeToAdvanceMs= */ 100);
  }

  @Test
  public void getCurrentPositionUs_duringUnderrun_clampsToWrittenFramesAndHaltsExtrapolation()
      throws Exception {
    // Create and configure the tracker with initial 1-second silent buffer.
    AudioTrack audioTrack = createDefaultAudioTrack();
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    writeBytesAndAdvanceTime(audioTrack);
    long initialWrittenFrames = SAMPLE_RATE;

    // Query position during normal playback.
    long normalPlaybackPositionUs =
        audioTrackPositionTracker.getCurrentPositionUs(initialWrittenFrames);

    // Verify position is exactly at the end of the 1-second written frames.
    assertThat(normalPlaybackPositionUs).isEqualTo(1_000_000L);

    // Advance time by 200ms without writing frames, triggering extrapolation underrun.
    clock.advanceTime(200);
    long underrunPositionUs = audioTrackPositionTracker.getCurrentPositionUs(initialWrittenFrames);

    // Verify position is clamped exactly to the 1-second duration.
    assertThat(underrunPositionUs).isEqualTo(1_000_000L);

    // Write another 1-second buffer and immediately query the position.
    long newWrittenFrames = SAMPLE_RATE * 2;
    ByteBuffer byteBuffer = createDefaultSilenceBuffer();
    audioTrack.write(byteBuffer, byteBuffer.remaining(), AudioTrack.WRITE_NON_BLOCKING);
    long recoveryPositionUs = audioTrackPositionTracker.getCurrentPositionUs(newWrittenFrames);

    // Verify clock snap is avoided (position is exactly the real hardware head position).
    assertThat(recoveryPositionUs).isEqualTo(1_000_000L);
  }

  @Test
  public void getCurrentPositionUs_atWrittenDuration_clampsUntilWrite() throws TimeoutException {
    shadowOf(audioTrack).setLatency(200);
    AudioTrackPositionTracker audioTrackPositionTracker = createPositionTracker(audioTrack);
    audioTrackPositionTracker.start();
    audioTrack.play();
    for (int i = 0; i < 3; i++) {
      writeBytesAndAdvanceTime(audioTrack);
    }
    long writtenFrames = 3L * SAMPLE_RATE;
    long writtenDurationUs = 3_000_000;

    // Advance time until the position reaches the duration of the written frames.
    long positionUs = advanceTimeUntilPositionReaches(audioTrackPositionTracker, writtenFrames);

    // Smoothing must not push the position past the duration of the written frames.
    assertThat(positionUs).isEqualTo(writtenDurationUs);
    // Keep querying without writing new frames. The position must not move back by the latency.
    for (int i = 0; i < 20; i++) {
      clock.advanceTime(10);
      assertWithMessage("iteration=%s", i)
          .that(audioTrackPositionTracker.getCurrentPositionUs(writtenFrames))
          .isEqualTo(writtenDurationUs);
    }

    // Write additional frames and verify the position resumes advancing past the previous clamp.
    writeBytesAndAdvanceTime(audioTrack);
    long updatedWrittenFrames = 4L * SAMPLE_RATE;
    long updatedWrittenDurationUs = 4_000_000;
    long resumedPositionUs = audioTrackPositionTracker.getCurrentPositionUs(updatedWrittenFrames);
    positionUs = advanceTimeUntilPositionReaches(audioTrackPositionTracker, updatedWrittenFrames);

    assertThat(resumedPositionUs).isGreaterThan(writtenDurationUs);
    assertThat(positionUs).isEqualTo(updatedWrittenDurationUs);
  }

  @Test
  public void getCurrentPositionUs_clampedAndPlaybackHeadResets_isNotClamped() {
    AudioTrack audioTrack = mock(AudioTrack.class);
    when(audioTrack.getSampleRate()).thenReturn(SAMPLE_RATE);
    when(audioTrack.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    // Simulate initial residual head position from a prior track on direct/passthrough HAL stream,
    // which is ahead of the written frames and then unexpectedly decreases.
    when(audioTrack.getPlaybackHeadPosition()).thenReturn(24_576).thenReturn(1_024);
    AudioTrackPositionTracker audioTrackPositionTracker = createPositionTracker(audioTrack);
    audioTrackPositionTracker.start();
    long writtenFrames = 4_096;

    long clampedPositionUs = audioTrackPositionTracker.getCurrentPositionUs(writtenFrames);
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionUs = audioTrackPositionTracker.getCurrentPositionUs(writtenFrames);

    assertThat(clampedPositionUs)
        .isEqualTo(Util.sampleCountToDurationUs(writtenFrames, SAMPLE_RATE));
    assertThat(positionUs).isEqualTo(Util.sampleCountToDurationUs(1_024, SAMPLE_RATE));
  }

  @Test
  public void getCurrentPositionUs_afterClampAndReset_isNotClamped() throws TimeoutException {
    shadowOf(audioTrack).setLatency(200);
    AudioTrackPositionTracker audioTrackPositionTracker = createPositionTracker(audioTrack);
    audioTrackPositionTracker.start();
    audioTrack.play();
    for (int i = 0; i < 3; i++) {
      writeBytesAndAdvanceTime(audioTrack);
    }
    long writtenFrames = 3L * SAMPLE_RATE;
    long writtenDurationUs = 3_000_000;
    // Clamp the position to the duration of the written frames.
    assertThat(advanceTimeUntilPositionReaches(audioTrackPositionTracker, writtenFrames))
        .isEqualTo(writtenDurationUs);

    // Flush and reset, then write the same number of frames again.
    audioTrackPositionTracker.pause();
    audioTrack.pause();
    audioTrack.flush();
    audioTrackPositionTracker.reset();
    audioTrackPositionTracker.start();
    audioTrack.play();
    for (int i = 0; i < 3; i++) {
      writeBytesAndAdvanceTime(audioTrack);
    }

    // The position must be estimated again (and lag by the latency) instead of staying clamped.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(writtenFrames))
        .isLessThan(writtenDurationUs);
  }

  @Test
  public void getCurrentPositionUs_afterLongClampAndNewWrite_resetsTimestampPoller() {
    AudioTrack audioTrack = mock(AudioTrack.class);
    long initialWrittenFrames = SAMPLE_RATE;
    when(audioTrack.getSampleRate()).thenReturn(SAMPLE_RATE);
    when(audioTrack.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(audioTrack.getPlaybackHeadPosition()).thenReturn((int) initialWrittenFrames);
    AtomicBoolean returnTimestamp = new AtomicBoolean(false);
    AtomicLong timestampFramePosition = new AtomicLong(0);
    when(audioTrack.getTimestamp(any()))
        .thenAnswer(invocation -> {
          if (!returnTimestamp.get()) {
            return false;
          }
          AudioTimestamp timestamp = invocation.getArgument(0);
          timestamp.framePosition = timestampFramePosition.get();
          timestamp.nanoTime = clock.nanoTime();
          return true;
        });
    AudioTrackPositionTracker audioTrackPositionTracker = createPositionTracker(audioTrack);
    audioTrackPositionTracker.start();

    // Clamp at initialWrittenFrames while getTimestamp returns false.
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(initialWrittenFrames))
        .isEqualTo(1_000_000L);
    // Stay clamped longer than INITIALIZING_DURATION_US (500 ms) and WAIT_FOR_ADVANCE_DURATION_US
    // (2000 ms).
    clock.advanceTime(3_000);
    assertThat(audioTrackPositionTracker.getCurrentPositionUs(initialWrittenFrames))
        .isEqualTo(1_000_000L);

    // Unclamp by writing new frames while the first getTimestamp call still returns false.
    long updatedWrittenFrames = 5L * SAMPLE_RATE;
    long unused = audioTrackPositionTracker.getCurrentPositionUs(updatedWrittenFrames);

    // If the poller was reset on unclamp, it remains in fast-poll STATE_INITIALIZING instead of
    // dropping to 10 s STATE_NO_TIMESTAMP, and locks onto the next two advancing timestamps.
    returnTimestamp.set(true);
    long offsetTimestampBaseFrames = initialWrittenFrames + (long) (1.5 * SAMPLE_RATE);
    long framesPer20Ms = SAMPLE_RATE / 50;
    clock.advanceTime(20);
    timestampFramePosition.set(offsetTimestampBaseFrames);
    unused = audioTrackPositionTracker.getCurrentPositionUs(updatedWrittenFrames);

    clock.advanceTime(20);
    timestampFramePosition.set(offsetTimestampBaseFrames + framesPer20Ms);
    long positionUs = audioTrackPositionTracker.getCurrentPositionUs(updatedWrittenFrames);

    verify(audioTrack, times(4)).getTimestamp(any());
    assertThat(positionUs)
        .isEqualTo(
            Util.sampleCountToDurationUs(offsetTimestampBaseFrames + framesPer20Ms, SAMPLE_RATE));
  }

  @Test
  public void getCurrentPositionUs_afterPlayAndPauseBeforeStart_returnsZeroUntilStarted() {
    AudioTrack audioTrack = createDefaultAudioTrack();
    audioTrack.play();
    audioTrack.pause();
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);

    writeBytesAndAdvanceTime(audioTrack);
    long positionBeforeStartUs = audioTrackPositionTracker.getCurrentPositionUs(SAMPLE_RATE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionAfterStartUs = audioTrackPositionTracker.getCurrentPositionUs(SAMPLE_RATE);

    assertThat(positionBeforeStartUs).isEqualTo(0L);
    assertThat(positionAfterStartUs).isEqualTo(1_000_000L);
  }

  @Test
  public void getCurrentPositionUs_afterResetWhilePaused_returnsZeroUntilRestarted() {
    AudioTrack audioTrack = createDefaultAudioTrack();
    AudioTrackPositionTracker audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            mock(AudioTrackPositionTracker.Listener.class),
            clock,
            audioTrack,
            C.ENCODING_PCM_16BIT,
            OUTPUT_PCM_FRAME_SIZE,
            MIN_BUFFER_SIZE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    writeBytesAndAdvanceTime(audioTrack);
    audioTrackPositionTracker.pause();
    audioTrack.pause();

    audioTrack.flush();
    audioTrackPositionTracker.reset();
    writeBytesAndAdvanceTime(audioTrack);
    long positionAfterResetWhilePausedUs =
        audioTrackPositionTracker.getCurrentPositionUs(SAMPLE_RATE);
    audioTrackPositionTracker.start();
    audioTrack.play();
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionAfterRestartUs = audioTrackPositionTracker.getCurrentPositionUs(SAMPLE_RATE);

    assertThat(positionAfterResetWhilePausedUs).isEqualTo(0L);
    assertThat(positionAfterRestartUs).isEqualTo(1_000_000L);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndResetObservedWithinPositionMismatchThreshold_returnsCorrectValueAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // Slow 10s polling runs at 0.04s (after two 20ms ticks), 10.04s, and 20.04s. Without a fast
    // reset polling interval, the 24s clip is treated as ending at the 20.04s poll, permanently
    // losing 3.96s (< 5s mismatch threshold) from the offset accumulated for the next clip.
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {24_000L, 16_000L},
            /* expectResetPositionsMs= */ new long[] {18_000L},
            /* pauseAtMs= */ C.TIME_UNSET,
            /* pauseDurationMs= */ 0L,
            listener);

    // No spurious timestamp mismatch triggered.
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Reported position preserves first clip duration across the reset.
    assertThat(result.finalReportedPositionUs).isWithin(50_000L).of(msToUs(40_000L));
    // Polling returns to the 10s slow interval after the reset.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isEqualTo(0);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndResetObservedBeyondPositionMismatchThreshold_avoidsMismatchAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // Slow 10s polling hits 20.04s before the 27s clip ends. Without a fast reset polling interval,
    // the 27s clip is treated as ending at 20.04s, losing 6.96s (> 5s mismatch threshold) from the
    // offset accumulated for the next clip and triggering a spurious mismatch.
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {27_000L, 13_000L},
            /* expectResetPositionsMs= */ new long[] {21_000L},
            /* pauseAtMs= */ C.TIME_UNSET,
            /* pauseDurationMs= */ 0L,
            listener);

    // No spurious timestamp mismatch triggered.
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Reported position preserves first clip duration across the reset.
    assertThat(result.finalReportedPositionUs).isWithin(50_000L).of(msToUs(40_000L));
    // Polling returns to the 10s slow interval after the reset.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isEqualTo(0);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndResetExpectedBeforeTimestampAdvancing_returnsCorrectValueAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // Clip 1 ends at 6s (< 10.04s first slow poll), so the reset is only captured if
    // STATE_TIMESTAMP_ADVANCING enters RESET_POLL_INTERVAL_US immediately upon transition.
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {6_000L, 16_000L},
            /* expectResetPositionsMs= */ new long[] {20L},
            /* pauseAtMs= */ C.TIME_UNSET,
            /* pauseDurationMs= */ 0L,
            listener);

    // No spurious timestamp mismatch triggered.
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Reported position preserves first clip duration across the reset.
    assertThat(result.finalReportedPositionUs).isWithin(50_000L).of(msToUs(22_000L));
    // Polling returns to the 10s slow interval after the reset.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isEqualTo(0);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndDelayedResetBeforeTimeout_returnsCorrectValueAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // Expect reset at 18s and observe it 55s later at 73s (within the 60s active-playback timeout,
    // covering a 50s offload buffer).
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {73_000L, 15_000L},
            /* expectResetPositionsMs= */ new long[] {18_000L},
            /* pauseAtMs= */ C.TIME_UNSET,
            /* pauseDurationMs= */ 0L,
            listener);

    // No spurious timestamp mismatch triggered.
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Reported position preserves first clip duration across the 55s wait without position loss.
    assertThat(result.finalReportedPositionUs).isWithin(50_000L).of(msToUs(88_000L));
    // Polling returns to the 10s slow interval after the reset.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isEqualTo(0);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndMonotonicTimestampAfterExpectReset_returnsCorrectValueAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // Monotonic HAL timestamp never resets; expect return to 10s slow polling after 60s timeout.
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {95_000L},
            /* expectResetPositionsMs= */ new long[] {18_000L},
            /* pauseAtMs= */ C.TIME_UNSET,
            /* pauseDurationMs= */ 0L,
            listener);

    // No spurious timestamp mismatch triggered.
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Reported position remains accurate through the timeout.
    assertThat(result.finalReportedPositionUs).isWithin(50_000L).of(msToUs(95_000L));
    // Polling falls back to the 10s slow interval after the 60s timeout.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isAtMost(1);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndDelayedResetAfterTimeout_preservesResetAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // Timeout expires at 78s (18s + 60s), returning to 10s slow polling, before clip 1 finally
    // resets at 80s (2s uncaptured after 78s, < 5s mismatch threshold).
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {80_000L, 15_000L},
            /* expectResetPositionsMs= */ new long[] {18_000L},
            /* pauseAtMs= */ C.TIME_UNSET,
            /* pauseDurationMs= */ 0L,
            listener);

    // No spurious timestamp mismatch triggered (< 5s deficit after 78s poll).
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Reset flag stays set after timeout so clip 1 accumulates without a 2^32 wrap-around.
    assertThat(result.finalReportedPositionUs).isAtLeast(msToUs(92_900L));
    assertThat(result.finalReportedPositionUs).isAtMost(msToUs(95_050L));
    // Polling remains on the 10s slow interval after the delayed reset.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isAtMost(1);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndPauseAfterExpectReset_returnsCorrectValueAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // A 70s pause (> 60s timeout) must not exhaust active reset-poll budget or clear reset flag.
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {24_000L, 16_000L},
            /* expectResetPositionsMs= */ new long[] {18_000L},
            /* pauseAtMs= */ 22_000L,
            /* pauseDurationMs= */ 70_000L,
            listener);

    // No spurious timestamp mismatch triggered.
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Delayed post-resume reset is captured without wrap-around or position loss.
    assertThat(result.finalReportedPositionUs).isWithin(50_000L).of(msToUs(40_000L));
    // Polling returns to the 10s slow interval after the delayed reset.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isEqualTo(0);
  }

  @Test
  public void
      getCurrentPositionUs_withOffloadAndConsecutiveExpectResets_returnsCorrectValueAndContinuesSlowPolling() {
    AudioTrackPositionTracker.Listener listener = mock(AudioTrackPositionTracker.Listener.class);

    // Play three clips (24s, 24s, 16s), expecting resets at 18s and 42s so
    // remainingResetPollDurationUs must be replenished and 30ms polling re-armed from 10s slow
    // polling for the second transition at 48s.
    OffloadClipTransitionResult result =
        simulateOffloadClipTransition(
            /* clipDurationsMs= */ new long[] {24_000L, 24_000L, 16_000L},
            /* expectResetPositionsMs= */ new long[] {18_000L, 42_000L},
            /* pauseAtMs= */ C.TIME_UNSET,
            /* pauseDurationMs= */ 0L,
            listener);

    // No spurious timestamp mismatch triggered across either transition.
    verify(listener, never()).onPositionFramesMismatch(anyLong(), anyLong(), anyLong(), anyLong());
    // Reported position preserves clip durations across both resets (up to 40ms quantization each).
    assertThat(result.finalReportedPositionUs).isWithin(100_000L).of(msToUs(64_000L));
    // Polling returns to the 10s slow interval after the second reset.
    assertThat(result.getTimestampCallCountDuringSlowPollCheck).isEqualTo(0);
  }

  private static OffloadClipTransitionResult simulateOffloadClipTransition(
      long[] clipDurationsMs,
      long[] expectResetPositionsMs,
      long pauseAtMs,
      long pauseDurationMs,
      AudioTrackPositionTracker.Listener listener) {
    FakeClock testClock = new FakeClock(/* isAutoAdvancing= */ false);
    AtomicLong simulatedPlaybackPositionMs = new AtomicLong();
    AtomicInteger totalGetTimestampCallCount = new AtomicInteger();

    AudioTrack mockAudioTrack = mock(AudioTrack.class);
    when(mockAudioTrack.getSampleRate()).thenReturn(SAMPLE_RATE);
    when(mockAudioTrack.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(mockAudioTrack.getPlaybackHeadPosition())
        .thenAnswer(invocation -> {
          long simulatedPlaybackPositionWithinClipMs =
              getSimulatedPlaybackPositionWithinClipMs(
                  simulatedPlaybackPositionMs.get(), clipDurationsMs);
          return (int)
              Util.durationUsToSampleCount(
                  msToUs(simulatedPlaybackPositionWithinClipMs), SAMPLE_RATE);
        });
    when(mockAudioTrack.getTimestamp(any()))
        .thenAnswer(invocation -> {
          AudioTimestamp timestamp = invocation.getArgument(0);
          long simulatedPlaybackPositionWithinClipMs =
              getSimulatedPlaybackPositionWithinClipMs(
                  simulatedPlaybackPositionMs.get(), clipDurationsMs);
          timestamp.framePosition =
              Util.durationUsToSampleCount(
                  msToUs(simulatedPlaybackPositionWithinClipMs), SAMPLE_RATE);
          timestamp.nanoTime = testClock.nanoTime();
          totalGetTimestampCallCount.incrementAndGet();
          return true;
        });

    AudioTrackPositionTracker tracker =
        new AudioTrackPositionTracker(
            listener,
            testClock,
            mockAudioTrack,
            C.ENCODING_MP3,
            /* outputPcmFrameSize= */ C.LENGTH_UNSET,
            MIN_BUFFER_SIZE);
    tracker.start();

    long totalDurationMs = 0L;
    for (int i = 0; i < clipDurationsMs.length; i++) {
      totalDurationMs += clipDurationsMs[i];
    }
    // Observe an 8.5s (< 10s slow-poll interval) window starting 1s after slow polling is expected
    // to resume (either at the last clip reset or after the 60s timeout when only one clip plays).
    long slowPollResumePositionMs =
        clipDurationsMs.length > 1
            ? totalDurationMs - clipDurationsMs[clipDurationsMs.length - 1]
            : expectResetPositionsMs[expectResetPositionsMs.length - 1] + 60_000L;
    long slowPollCheckStartPositionMs = slowPollResumePositionMs + 1_000L;
    long slowPollCheckEndPositionMs = slowPollCheckStartPositionMs + 8_500L;
    long lastReportedPositionUs = 0L;
    int totalGetTimestampCallCountAtCheckStart = 0;
    int totalGetTimestampCallCountAtCheckEnd = 0;
    boolean observedSlowPollCheckStart = false;
    boolean observedSlowPollCheckEnd = false;
    long stepMs = 20L;
    for (long elapsedMs = stepMs; elapsedMs <= totalDurationMs; elapsedMs += stepMs) {
      testClock.advanceTime(stepMs);
      simulatedPlaybackPositionMs.set(elapsedMs);
      for (int i = 0; i < expectResetPositionsMs.length; i++) {
        if (elapsedMs == expectResetPositionsMs[i]) {
          tracker.expectRawPlaybackHeadReset();
        }
      }
      if (elapsedMs == pauseAtMs) {
        tracker.pause();
        testClock.advanceTime(pauseDurationMs);
        tracker.start();
      }
      if (elapsedMs == slowPollCheckStartPositionMs) {
        totalGetTimestampCallCountAtCheckStart = totalGetTimestampCallCount.get();
        observedSlowPollCheckStart = true;
      }
      if (elapsedMs == slowPollCheckEndPositionMs) {
        totalGetTimestampCallCountAtCheckEnd = totalGetTimestampCallCount.get();
        observedSlowPollCheckEnd = true;
      }
      lastReportedPositionUs = tracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    }

    assertThat(observedSlowPollCheckStart).isTrue();
    assertThat(observedSlowPollCheckEnd).isTrue();
    return new OffloadClipTransitionResult(
        lastReportedPositionUs,
        totalGetTimestampCallCountAtCheckEnd - totalGetTimestampCallCountAtCheckStart);
  }

  private static long getSimulatedPlaybackPositionWithinClipMs(
      long simulatedPlaybackPositionMs, long[] clipDurationsMs) {
    long remainingMs = simulatedPlaybackPositionMs;
    for (int i = 0; i < clipDurationsMs.length - 1; i++) {
      if (remainingMs < clipDurationsMs[i]) {
        return remainingMs;
      }
      remainingMs -= clipDurationsMs[i];
    }
    return remainingMs;
  }

  private void assertSmoothlyIncrementsCurrentPositionUntilDuration(
      AudioTrackPositionTracker audioTrackPositionTracker, long durationUs, long timeToAdvanceMs)
      throws TimeoutException {
    long timeoutTimeMs = SystemClock.elapsedRealtime() + DEFAULT_TIMEOUT_MS;
    long currentPositionBeforeAdvanceUs =
        audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
    while (audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES) < durationUs) {
      if (SystemClock.elapsedRealtime() >= timeoutTimeMs) {
        throw new TimeoutException();
      }
      clock.advanceTime(timeToAdvanceMs);
      // Ensure that the AudioTrackPositionTracker increments the current position without a jump
      // larger than timeToAdvanceMs. The increment can be less than timeToAdvanceMs though due to
      // the logic of playback position smoothing.
      long currentPositionAfterAdvanceUs =
          audioTrackPositionTracker.getCurrentPositionUs(LARGE_WRITTEN_FRAMES);
      assertThat(currentPositionAfterAdvanceUs - currentPositionBeforeAdvanceUs)
          .isAtMost(msToUs(timeToAdvanceMs));
      currentPositionBeforeAdvanceUs = currentPositionAfterAdvanceUs;
    }
  }

  /**
   * Advances time in 10 ms steps until the position reaches the duration of {@code writtenFrames},
   * and returns the position from the last query.
   */
  private long advanceTimeUntilPositionReaches(
      AudioTrackPositionTracker audioTrackPositionTracker, long writtenFrames)
      throws TimeoutException {
    long writtenDurationUs = Util.sampleCountToDurationUs(writtenFrames, SAMPLE_RATE);
    long timeoutTimeMs = SystemClock.elapsedRealtime() + DEFAULT_TIMEOUT_MS;
    long positionUs = audioTrackPositionTracker.getCurrentPositionUs(writtenFrames);
    while (positionUs < writtenDurationUs) {
      if (SystemClock.elapsedRealtime() >= timeoutTimeMs) {
        throw new TimeoutException();
      }
      clock.advanceTime(10);
      positionUs = audioTrackPositionTracker.getCurrentPositionUs(writtenFrames);
    }
    return positionUs;
  }

  private AudioTrackPositionTracker createPositionTracker(AudioTrack audioTrack) {
    return new AudioTrackPositionTracker(
        mock(AudioTrackPositionTracker.Listener.class),
        clock,
        audioTrack,
        C.ENCODING_PCM_16BIT,
        OUTPUT_PCM_FRAME_SIZE,
        MIN_BUFFER_SIZE);
  }

  private void writeBytesAndAdvanceTime(AudioTrack audioTrack) {
    ByteBuffer byteBuffer = createDefaultSilenceBuffer();
    int bytesRemaining = byteBuffer.remaining();
    audioTrack.write(byteBuffer, bytesRemaining, AudioTrack.WRITE_NON_BLOCKING);
    clock.advanceTime(TIME_TO_ADVANCE_MS);
  }

  /** Creates a one second silence buffer for 44.1 kHz stereo 16-bit audio. */
  private static ByteBuffer createDefaultSilenceBuffer() {
    return ByteBuffer.allocateDirect(SAMPLE_RATE * CHANNEL_COUNT_STEREO * BYTES_PER_FRAME_16_BIT)
        .order(ByteOrder.nativeOrder());
  }

  /** Creates a basic {@link AudioTrack} with 16 bit PCM encoding type. */
  private static AudioTrack createDefaultAudioTrack() {
    return new AudioTrack.Builder()
        .setAudioAttributes(AUDIO_ATTRIBUTES)
        .setAudioFormat(AUDIO_FORMAT)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(MIN_BUFFER_SIZE)
        .build();
  }

  private static final class OffloadClipTransitionResult {
    /** The final playback position in microseconds reported at the end of the simulation. */
    private final long finalReportedPositionUs;

    /**
     * The number of {@link AudioTrack#getTimestamp} calls observed during the post-reset or
     * post-timeout slow-poll check window.
     */
    private final int getTimestampCallCountDuringSlowPollCheck;

    private OffloadClipTransitionResult(
        long finalReportedPositionUs, int getTimestampCallCountDuringSlowPollCheck) {
      this.finalReportedPositionUs = finalReportedPositionUs;
      this.getTimestampCallCountDuringSlowPollCheck = getTimestampCallCountDuringSlowPollCheck;
    }
  }
}
