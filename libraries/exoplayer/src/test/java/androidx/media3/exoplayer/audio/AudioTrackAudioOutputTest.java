/*
 * Copyright 2025 The Android Open Source Project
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

import static androidx.media3.exoplayer.audio.DefaultAudioSink.MAX_PLAYBACK_SPEED;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.robolectric.RobolectricUtil;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAudioSystem;
import org.robolectric.shadows.ShadowAudioTrack;

/** Unit tests for {@link AudioTrackAudioOutput}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class AudioTrackAudioOutputTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @TestParameter
  @BindFlag(Flags.FLAG_PLAY_PAUSE_AUDIO_TRACK_ON_INIT)
  private boolean playPauseAudioTrackOnInit;

  private AudioTrack audioTrack;
  private AudioTrackAudioOutput audioTrackAudioOutput;
  private final FakeClock clock =
      new FakeClock(/* initialTimeMs= */ START_TIME_MS, /* isAutoAdvancing= */ true);
  private static final long TIME_TO_ADVANCE_MS = 1000L;
  private static final long START_TIME_MS = 9999L;
  private static final int ONE_SECOND_BUFFER = 44100 * 2 * 2;

  @Test
  public void init_regularPcm_playsAndPausesAudioTrackIfFlagEnabled() {
    audioTrack =
        spy(
            createAudioTrack(
                /* audioFormatEncoding= */ AudioFormat.ENCODING_PCM_16BIT,
                /* channelMask= */ AudioFormat.CHANNEL_OUT_STEREO,
                /* sampleRate= */ 44100));

    audioTrackAudioOutput =
        createAudioTrackAudioOutput(
            audioTrack,
            /* listener= */ null,
            /* encoding= */ C.ENCODING_PCM_16BIT,
            /* channelMask= */ AudioFormat.CHANNEL_OUT_STEREO,
            /* sampleRate= */ 44100,
            /* isOffload= */ false,
            /* isTunneling= */ false);

    if (playPauseAudioTrackOnInit) {
      InOrder inOrder = inOrder(audioTrack);
      inOrder.verify(audioTrack).play();
      inOrder.verify(audioTrack).pause();
      assertThat(audioTrack.getPlayState()).isEqualTo(AudioTrack.PLAYSTATE_PAUSED);
    } else {
      verify(audioTrack, never()).play();
      verify(audioTrack, never()).pause();
      assertThat(audioTrack.getPlayState()).isEqualTo(AudioTrack.PLAYSTATE_STOPPED);
    }
  }

  @Test
  public void init_nonPcmOrOffloadOrTunneling_doesNotPlayOrPauseAudioTrack(
      @TestParameter boolean isOutputPcm,
      @TestParameter boolean isOffload,
      @TestParameter boolean isTunneling) {
    assumeFalse(isOutputPcm && !isOffload && !isTunneling);
    if (!isOutputPcm) {
      ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_AC3);
    }
    int audioFormatEncoding =
        isOutputPcm ? AudioFormat.ENCODING_PCM_16BIT : AudioFormat.ENCODING_AC3;
    int encoding = isOutputPcm ? C.ENCODING_PCM_16BIT : C.ENCODING_AC3;
    audioTrack =
        spy(
            createAudioTrack(
                audioFormatEncoding,
                /* channelMask= */ AudioFormat.CHANNEL_OUT_STEREO,
                /* sampleRate= */ 44100));

    audioTrackAudioOutput =
        createAudioTrackAudioOutput(
            audioTrack,
            /* listener= */ null,
            encoding,
            /* channelMask= */ AudioFormat.CHANNEL_OUT_STEREO,
            /* sampleRate= */ 44100,
            isOffload,
            isTunneling);

    verify(audioTrack, never()).play();
    verify(audioTrack, never()).pause();
    assertThat(audioTrack.getPlayState()).isEqualTo(AudioTrack.PLAYSTATE_STOPPED);
  }

  @Test
  public void getAudioSessionId_returnsAudioTrackSessionId() {
    initializeAudioTrackAudioOutput();
    assertThat(audioTrackAudioOutput.getAudioSessionId()).isEqualTo(audioTrack.getAudioSessionId());
  }

  @Test
  public void write_beforePlay_positionRemainsZero() throws Exception {
    initializeAudioTrackAudioOutput();

    ByteBuffer buffer = createByteBuffer(ONE_SECOND_BUFFER);
    boolean fullyWritten =
        audioTrackAudioOutput.write(
            buffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    clock.advanceTime(TIME_TO_ADVANCE_MS);

    assertThat(fullyWritten).isTrue();
    assertThat(audioTrackAudioOutput.getPositionUs()).isEqualTo(0L);
  }

  @Test
  public void flush_whilePaused_positionRemainsZeroUntilPlay() throws Exception {
    initializeAudioTrackAudioOutput();
    audioTrackAudioOutput.play();
    boolean unused =
        audioTrackAudioOutput.write(
            createByteBuffer(ONE_SECOND_BUFFER),
            /* encodedAccessUnitCount= */ 1,
            /* presentationTimeUs= */ 0);
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    audioTrackAudioOutput.pause();

    audioTrackAudioOutput.flush();
    unused =
        audioTrackAudioOutput.write(
            createByteBuffer(ONE_SECOND_BUFFER),
            /* encodedAccessUnitCount= */ 1,
            /* presentationTimeUs= */ 0);
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionWhilePausedAfterFlushUs = audioTrackAudioOutput.getPositionUs();
    audioTrackAudioOutput.play();
    clock.advanceTime(TIME_TO_ADVANCE_MS);
    long positionAfterPlayUs = audioTrackAudioOutput.getPositionUs();

    assertThat(positionWhilePausedAfterFlushUs).isEqualTo(0L);
    assertThat(positionAfterPlayUs).isEqualTo(1_000_000L);
  }

  @Test
  public void write_withPcmData_positionAdvances() throws Exception {
    initializeAudioTrackAudioOutput();
    audioTrackAudioOutput.play();

    ByteBuffer buffer1 = createByteBuffer(ONE_SECOND_BUFFER);
    boolean fullyWritten =
        audioTrackAudioOutput.write(
            buffer1, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    assertThat(fullyWritten).isEqualTo(true);
    assertThat(buffer1.remaining()).isEqualTo(0);
    clock.advanceTime(TIME_TO_ADVANCE_MS);

    ByteBuffer buffer2 = createByteBuffer(ONE_SECOND_BUFFER);
    fullyWritten =
        audioTrackAudioOutput.write(
            buffer2, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    assertThat(fullyWritten).isEqualTo(true);
    assertThat(buffer2.remaining()).isEqualTo(0);
    clock.advanceTime(TIME_TO_ADVANCE_MS);

    assertThat(audioTrackAudioOutput.getPositionUs()).isEqualTo(2_000_000L);
  }

  @Test
  @Config(minSdk = 29)
  public void release_fromApi29WithSkipFlushFlagEnabled_skipsFlushBeforeRelease() throws Exception {
    Flags.enableFlag(Flags.FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE);
    initializeAudioTrackAudioOutput();
    audioTrackAudioOutput.play();
    boolean unused =
        audioTrackAudioOutput.write(
            createByteBuffer(ONE_SECOND_BUFFER),
            /* encodedAccessUnitCount= */ 1,
            /* presentationTimeUs= */ 0);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(44100);

    releaseAndAwaitCompletion(audioTrackAudioOutput);

    assertThat(audioTrack.getState()).isEqualTo(AudioTrack.STATE_UNINITIALIZED);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(44100);
  }

  @Test
  @Config(minSdk = 29)
  public void release_fromApi29WithSkipFlushFlagDisabled_flushesBeforeRelease() throws Exception {
    Flags.disableFlag(Flags.FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE);
    initializeAudioTrackAudioOutput();
    audioTrackAudioOutput.play();
    boolean unused =
        audioTrackAudioOutput.write(
            createByteBuffer(ONE_SECOND_BUFFER),
            /* encodedAccessUnitCount= */ 1,
            /* presentationTimeUs= */ 0);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(44100);

    releaseAndAwaitCompletion(audioTrackAudioOutput);

    assertThat(audioTrack.getState()).isEqualTo(AudioTrack.STATE_UNINITIALIZED);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(0);
  }

  @Test
  @Config(maxSdk = 28)
  public void release_upToApi28WithSkipFlushFlagEnabled_flushesBeforeRelease() throws Exception {
    Flags.enableFlag(Flags.FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE);
    initializeAudioTrackAudioOutput();
    audioTrackAudioOutput.play();
    boolean unused =
        audioTrackAudioOutput.write(
            createByteBuffer(ONE_SECOND_BUFFER),
            /* encodedAccessUnitCount= */ 1,
            /* presentationTimeUs= */ 0);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(44100);

    releaseAndAwaitCompletion(audioTrackAudioOutput);

    assertThat(audioTrack.getState()).isEqualTo(AudioTrack.STATE_UNINITIALIZED);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(0);
  }

  @Test
  @Config(minSdk = 29)
  public void release_offloadedPlaybackWithSkipFlushFlagDisabled_skipsFlushBeforeRelease()
      throws Exception {
    Flags.disableFlag(Flags.FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE);
    android.media.AudioAttributes platformAttributes =
        new android.media.AudioAttributes.Builder()
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .build();
    AudioFormat platformFormat =
        new AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_AAC_LC)
            .setSampleRate(44100)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build();
    ShadowAudioSystem.setOffloadSupported(
        platformFormat, platformAttributes, /* supported= */ true);
    ShadowAudioSystem.setOffloadPlaybackSupport(
        platformFormat, platformAttributes, AudioManager.PLAYBACK_OFFLOAD_SUPPORTED);
    ShadowAudioSystem.setDirectPlaybackSupport(
        platformFormat, platformAttributes, AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED);
    audioTrack =
        new AudioTrack.Builder()
            .setAudioAttributes(platformAttributes)
            .setAudioFormat(platformFormat)
            .setBufferSizeInBytes(1024)
            .setOffloadedPlayback(true)
            .build();
    audioTrackAudioOutput =
        new AudioTrackAudioOutput(
            audioTrack,
            new OutputConfig.Builder()
                .setEncoding(C.ENCODING_AAC_LC)
                .setSampleRate(44100)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setBufferSize(1024)
                .setIsOffload(true)
                .setAudioAttributes(
                    new AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .setUsage(C.USAGE_MEDIA)
                        .build())
                .build(),
            /* capabilityChangeListener= */ null,
            MAX_PLAYBACK_SPEED,
            /* clock= */ clock);
    audioTrackAudioOutput.play();
    boolean unused =
        audioTrackAudioOutput.write(
            createByteBuffer(256), /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(256);

    releaseAndAwaitCompletion(audioTrackAudioOutput);

    assertThat(audioTrack.getState()).isEqualTo(AudioTrack.STATE_UNINITIALIZED);
    assertThat(audioTrack.getPlaybackHeadPosition()).isEqualTo(256);
  }

  @Test
  public void write_withPcmData_rampsUpFirst20MsAndLeavesRemainderUnmodified() throws Exception {
    initializeAudioTrackAudioOutput();
    audioTrackAudioOutput.play();
    ByteArrayOutputStream writtenBytes = new ByteArrayOutputStream();
    ShadowAudioTrack.addAudioDataListener(
        (track, audioData, format) -> writtenBytes.write(audioData, 0, audioData.length));
    int totalFrames = 1200;
    int rampFrames = 882; // 20ms at 44100 Hz
    ByteBuffer inputBuffer = createStereo16BitPcmBuffer(totalFrames, Short.MAX_VALUE);
    byte[] originalInputBytes = toByteArray(inputBuffer);
    byte[] expectedWrittenBytes = createExpectedRampedBytes(inputBuffer, rampFrames);

    boolean fullyWritten =
        audioTrackAudioOutput.write(
            inputBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);

    assertThat(fullyWritten).isTrue();
    assertThat(inputBuffer.remaining()).isEqualTo(0);
    ByteBuffer postWriteDuplicate = inputBuffer.duplicate();
    postWriteDuplicate.position(0);
    assertThat(toByteArray(postWriteDuplicate)).isEqualTo(originalInputBytes);
    assertThat(writtenBytes.toByteArray()).isEqualTo(expectedWrittenBytes);
  }

  @Test
  public void write_afterFlush_rampsUpFirst20MsAgain() throws Exception {
    initializeAudioTrackAudioOutput();
    audioTrackAudioOutput.play();
    List<byte[]> writeEvents = new ArrayList<>();
    ShadowAudioTrack.addAudioDataListener(
        (track, audioData, format) -> writeEvents.add(Arrays.copyOf(audioData, audioData.length)));
    int initialFrames = 1000;
    int unRampedFrames = 100;
    int rampFrames = 882; // 20ms at 44100 Hz
    ByteBuffer unRampedBuffer = createStereo16BitPcmBuffer(unRampedFrames, Short.MAX_VALUE);
    byte[] expectedUnRampedBytes = toByteArray(unRampedBuffer);
    ByteBuffer afterFlushBuffer = createStereo16BitPcmBuffer(initialFrames, Short.MAX_VALUE);
    byte[] expectedAfterFlushBytes = createExpectedRampedBytes(afterFlushBuffer, rampFrames);
    boolean wroteInitial =
        audioTrackAudioOutput.write(
            createStereo16BitPcmBuffer(initialFrames, Short.MAX_VALUE),
            /* encodedAccessUnitCount= */ 1,
            /* presentationTimeUs= */ 0);
    boolean wroteUnRamped =
        audioTrackAudioOutput.write(
            unRampedBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    assertThat(wroteInitial).isTrue();
    assertThat(wroteUnRamped).isTrue();

    audioTrackAudioOutput.flush();
    audioTrackAudioOutput.play();
    boolean wroteAfterFlush =
        audioTrackAudioOutput.write(
            afterFlushBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);

    assertThat(wroteAfterFlush).isTrue();
    assertThat(writeEvents).hasSize(3);
    assertThat(writeEvents.get(1)).isEqualTo(expectedUnRampedBytes);
    assertThat(writeEvents.get(2)).isEqualTo(expectedAfterFlushBytes);
  }

  @Test
  public void write_partialWritesDuringVolumeRamp_advancesBufferPositionAndContinuesRamp()
      throws Exception {
    AudioTrack spiedAudioTrack =
        spy(
            createAudioTrack(
                AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO, 44100));
    ByteArrayOutputStream writtenBytes = new ByteArrayOutputStream();
    AtomicInteger writeCallCount = new AtomicInteger();
    int firstAcceptedBytes = 400 * 4;
    int remainingAcceptedBytes = 600 * 4;
    doAnswer(invocation -> {
          ByteBuffer writtenBuffer = invocation.getArgument(0);
          int sizeInBytes = invocation.getArgument(1);
          int callIndex = writeCallCount.getAndIncrement();
          int acceptedBytes;
          if (callIndex == 0) {
            acceptedBytes = Math.min(sizeInBytes, firstAcceptedBytes);
          } else if (callIndex == 1) {
            acceptedBytes = 0;
          } else {
            acceptedBytes = Math.min(sizeInBytes, remainingAcceptedBytes);
          }
          byte[] chunk = new byte[acceptedBytes];
          writtenBuffer.get(chunk);
          writtenBytes.write(chunk, 0, acceptedBytes);
          return acceptedBytes;
        })
        .when(spiedAudioTrack)
        .write(any(ByteBuffer.class), anyInt(), eq(AudioTrack.WRITE_NON_BLOCKING));
    audioTrackAudioOutput =
        createAudioTrackAudioOutput(
            spiedAudioTrack,
            /* listener= */ null,
            C.ENCODING_PCM_16BIT,
            AudioFormat.CHANNEL_OUT_STEREO,
            44100,
            /* isOffload= */ false,
            /* isTunneling= */ false);
    audioTrackAudioOutput.play();
    int initialPosition = 16;
    int totalFrames = 1000;
    int rampFrames = 882; // 20ms at 44100 Hz
    ByteBuffer inputBuffer =
        createStereo16BitPcmBufferWithPrefix(initialPosition, totalFrames, Short.MAX_VALUE);
    byte[] expectedWrittenBytes = createExpectedRampedBytes(inputBuffer, rampFrames);

    boolean firstResult =
        audioTrackAudioOutput.write(
            inputBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    int positionAfterFirstWrite = inputBuffer.position();
    boolean secondResult =
        audioTrackAudioOutput.write(
            inputBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    int positionAfterSecondWrite = inputBuffer.position();
    boolean thirdResult =
        audioTrackAudioOutput.write(
            inputBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    int positionAfterThirdWrite = inputBuffer.position();

    assertThat(firstResult).isFalse();
    assertThat(positionAfterFirstWrite).isEqualTo(initialPosition + firstAcceptedBytes);
    assertThat(secondResult).isFalse();
    assertThat(positionAfterSecondWrite).isEqualTo(initialPosition + firstAcceptedBytes);
    assertThat(thirdResult).isTrue();
    assertThat(positionAfterThirdWrite)
        .isEqualTo(initialPosition + firstAcceptedBytes + remainingAcceptedBytes);
    assertThat(writtenBytes.toByteArray()).isEqualTo(expectedWrittenBytes);
  }

  @Test
  public void write_errorDuringVolumeRamp_restoresBufferPositionAndThrowsWriteException()
      throws Exception {
    AudioTrack spiedAudioTrack =
        spy(
            createAudioTrack(
                AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO, 44100));
    doReturn(AudioTrack.ERROR_INVALID_OPERATION)
        .when(spiedAudioTrack)
        .write(any(ByteBuffer.class), anyInt(), eq(AudioTrack.WRITE_NON_BLOCKING));
    audioTrackAudioOutput =
        createAudioTrackAudioOutput(
            spiedAudioTrack,
            /* listener= */ null,
            C.ENCODING_PCM_16BIT,
            AudioFormat.CHANNEL_OUT_STEREO,
            44100,
            /* isOffload= */ false,
            /* isTunneling= */ false);
    audioTrackAudioOutput.play();
    int initialPosition = 16;
    ByteBuffer inputBuffer =
        createStereo16BitPcmBufferWithPrefix(
            initialPosition, /* frameCount= */ 256, Short.MAX_VALUE);

    AudioOutput.WriteException thrown =
        assertThrows(
            AudioOutput.WriteException.class,
            () ->
                audioTrackAudioOutput.write(
                    inputBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0));

    assertThat(thrown.errorCode).isEqualTo(AudioTrack.ERROR_INVALID_OPERATION);
    assertThat(inputBuffer.position()).isEqualTo(initialPosition);
  }

  @Test
  public void write_nonPcmData_doesNotRampBytes() throws Exception {
    ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_AC3);
    initializeAudioTrackAudioOutput(
        /* listener= */ null,
        AudioFormat.ENCODING_AC3,
        C.ENCODING_AC3,
        AudioFormat.CHANNEL_OUT_STEREO,
        44100);
    audioTrackAudioOutput.play();
    ByteArrayOutputStream writtenBytes = new ByteArrayOutputStream();
    ShadowAudioTrack.addAudioDataListener(
        (track, audioData, format) -> writtenBytes.write(audioData, 0, audioData.length));
    byte[] expectedBytes = new byte[1024];
    for (int i = 0; i < expectedBytes.length; i++) {
      expectedBytes[i] = (byte) ((i % 250) + 1);
    }
    ByteBuffer inputBuffer = createByteBuffer(expectedBytes.length);
    inputBuffer.put(expectedBytes);
    inputBuffer.flip();

    boolean fullyWritten =
        audioTrackAudioOutput.write(
            inputBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);

    assertThat(fullyWritten).isTrue();
    assertThat(writtenBytes.toByteArray()).isEqualTo(expectedBytes);
  }

  @Test
  public void write_dtsHdWithDifferentCoreBlockCounts_usesCachedCountWhenOffloaded(
      @TestParameter boolean isOffload) throws Exception {
    ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_DTS_HD);
    audioTrack =
        spy(createAudioTrack(AudioFormat.ENCODING_DTS_HD, AudioFormat.CHANNEL_OUT_STEREO, 96_000));
    doReturn(AudioTrack.PLAYSTATE_PLAYING).when(audioTrack).getPlayState();
    doReturn(4096).when(audioTrack).getPlaybackHeadPosition();
    audioTrackAudioOutput =
        createAudioTrackAudioOutput(
            audioTrack,
            /* listener= */ null,
            C.ENCODING_DTS_HD,
            AudioFormat.CHANNEL_OUT_STEREO,
            /* sampleRate= */ 96_000,
            isOffload,
            /* isTunneling= */ false);
    audioTrackAudioOutput.play();

    assertThat(
            audioTrackAudioOutput.write(
                createDtsHdBuffer(/* coreBlockCount= */ 16),
                /* encodedAccessUnitCount= */ 1,
                /* presentationTimeUs= */ 0))
        .isTrue();
    assertThat(
            audioTrackAudioOutput.write(
                createDtsHdBuffer(/* coreBlockCount= */ 32),
                /* encodedAccessUnitCount= */ 1,
                /* presentationTimeUs= */ 10_666))
        .isTrue();

    assertThat(audioTrackAudioOutput.getPositionUs()).isEqualTo(isOffload ? 10_666 : 32_000);
  }

  /* package */ static ByteBuffer createDtsHdBuffer(int coreBlockCount) {
    ByteBuffer buffer = ByteBuffer.allocateDirect(160);
    buffer.putInt(0x7FFE8001).putInt(0xFC0007F0 | ((coreBlockCount - 1) << 18)).put((byte) 0x34);
    buffer.position(128);
    buffer.putInt(0x64582025).put((byte) 0).putInt((11 << 21) | (31 << 5));
    buffer.putInt(140, 0x41A29547);
    buffer.rewind();
    return buffer.order(ByteOrder.nativeOrder());
  }

  private void initializeAudioTrackAudioOutput() {
    initializeAudioTrackAudioOutput(
        /* listener= */ null,
        /* audioFormatEncoding= */ AudioFormat.ENCODING_PCM_16BIT,
        /* encoding= */ C.ENCODING_PCM_16BIT,
        /* channelMask= */ AudioFormat.CHANNEL_OUT_STEREO,
        /* sampleRate= */ 44100);
  }

  private void initializeAudioTrackAudioOutput(
      AudioTrackAudioOutput.@Nullable CapabilityChangeListener listener,
      int audioFormatEncoding,
      int encoding,
      int channelMask,
      int sampleRate) {
    audioTrack = createAudioTrack(audioFormatEncoding, channelMask, sampleRate);
    audioTrackAudioOutput =
        createAudioTrackAudioOutput(
            audioTrack,
            listener,
            encoding,
            channelMask,
            sampleRate,
            /* isOffload= */ false,
            /* isTunneling= */ false);
  }

  private static AudioTrack createAudioTrack(
      int audioFormatEncoding, int channelMask, int sampleRate) {
    return new AudioTrack.Builder()
        .setAudioAttributes(
            new android.media.AudioAttributes.Builder()
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .build())
        .setAudioFormat(
            new AudioFormat.Builder()
                .setEncoding(audioFormatEncoding)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build())
        .setBufferSizeInBytes(1024)
        .build();
  }

  private AudioTrackAudioOutput createAudioTrackAudioOutput(
      AudioTrack audioTrack,
      AudioTrackAudioOutput.@Nullable CapabilityChangeListener listener,
      int encoding,
      int channelMask,
      int sampleRate,
      boolean isOffload,
      boolean isTunneling) {
    return new AudioTrackAudioOutput(
        audioTrack,
        new OutputConfig.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .setBufferSize(1024)
            .setIsOffload(isOffload)
            .setIsTunneling(isTunneling)
            .setAudioAttributes(
                new AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build())
            .build(),
        listener,
        MAX_PLAYBACK_SPEED,
        /* clock= */ clock);
  }

  private static void releaseAndAwaitCompletion(AudioTrackAudioOutput output) throws Exception {
    AtomicBoolean released = new AtomicBoolean();
    output.addListener(
        new AudioOutput.Listener() {
          @Override
          public void onPositionAdvancing(long playoutStartSystemTimeMs) {}

          @Override
          public void onOffloadDataRequest() {}

          @Override
          public void onOffloadPresentationEnded() {}

          @Override
          public void onUnderrun() {}

          @Override
          public void onReleased() {
            released.set(true);
          }
        });
    output.release();
    RobolectricUtil.runMainLooperUntil(released::get);
  }

  private static ByteBuffer createStereo16BitPcmBuffer(int frameCount, short sampleValue) {
    return createStereo16BitPcmBufferWithPrefix(/* prefixByteCount= */ 0, frameCount, sampleValue);
  }

  private static ByteBuffer createStereo16BitPcmBufferWithPrefix(
      int prefixByteCount, int frameCount, short sampleValue) {
    int frameByteCount = 4;
    ByteBuffer buffer = createByteBuffer(prefixByteCount + frameCount * frameByteCount);
    buffer.position(prefixByteCount);
    ByteBuffer duplicate = buffer.duplicate();
    duplicate.order(ByteOrder.nativeOrder());
    ShortBuffer shortBuffer = duplicate.asShortBuffer();
    for (int i = 0; i < frameCount * 2; i++) {
      shortBuffer.put(sampleValue);
    }
    return buffer;
  }

  private static byte[] createExpectedRampedBytes(ByteBuffer inputBuffer, int rampFrameCount) {
    return toByteArray(
        PcmAudioUtil.rampUpVolume(
            inputBuffer.duplicate(),
            C.ENCODING_PCM_16BIT,
            /* pcmFrameSize= */ 4,
            /* startFrameIndex= */ 0,
            rampFrameCount));
  }

  private static byte[] toByteArray(ByteBuffer buffer) {
    ByteBuffer duplicate = buffer.duplicate();
    byte[] bytes = new byte[duplicate.remaining()];
    duplicate.get(bytes);
    return bytes;
  }

  private static ByteBuffer createByteBuffer(int size) {
    return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
  }
}
