/*
 * Copyright (C) 2026 The Android Open Source Project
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

import static androidx.media3.exoplayer.audio.TrueHdTestUtil.IEC61937_TRUEHD_PREAMBLE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_END_CODE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_END_CODE_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_FIRST_DATA_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_MIDDLE_CODE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_MIDDLE_CODE_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_START_CODE;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.MAT_START_CODE_OFFSET;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.NO_OUTPUT_TIMING;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.RATEBITS_44_1_KHZ;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.RATEBITS_48_KHZ;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.createAccessUnit;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.slice;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.toBigEndianBytes;
import static androidx.media3.exoplayer.audio.TrueHdTestUtil.toInputBuffer;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import androidx.annotation.NonNull;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig;
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig;
import androidx.media3.test.utils.FakeClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowAudioTrack;

/** Unit tests for {@link TrueHdMatAudioOutput}. */
@RunWith(AndroidJUnit4.class)
public final class TrueHdMatAudioOutputTest {

  private static final int MAT_FRAME_SIZE = 61_440;
  private static final int ACCESS_UNIT_SIZE = 100;
  private static final int ACCESS_UNITS_PER_BUFFER = 16;
  private static final int INITIAL_DTS = 1_000;
  private static final int INITIAL_PTS = 1_100;

  private final FakeClock clock =
      new FakeClock(/* initialTimeMs= */ 0, /* isAutoAdvancing= */ true);
  private final ByteArrayOutputStream trackWrittenData = new ByteArrayOutputStream();
  private final ShadowAudioTrack.OnAudioDataWrittenListener audioDataListener =
      (audioTrack, audioData, format) -> {
        if (format.getEncoding() == AudioFormat.ENCODING_IEC61937) {
          trackWrittenData.write(audioData, 0, audioData.length);
        }
      };

  private int nextAccessUnitIndex;

  @Before
  public void setUp() {
    ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_IEC61937);
    ShadowAudioTrack.addAudioDataListener(audioDataListener);
  }

  @After
  public void tearDown() {
    ShadowAudioTrack.removeAudioDataListener(audioDataListener);
  }

  @Test
  public void create_withNonTrueHdEncoding_throws() {
    OutputConfig config =
        createTrueHdConfig(/* sampleRate= */ 48_000).buildUpon().setEncoding(C.ENCODING_AC3).build();

    assertThrows(
        IllegalArgumentException.class,
        () -> TrueHdMatAudioOutput.create(config, /* capabilityChangeListener= */ null, clock));
  }

  @Test
  public void create_withUnsupportedSampleRate_throws() {
    OutputConfig config = createTrueHdConfig(/* sampleRate= */ 32_000);

    assertThrows(
        IllegalArgumentException.class,
        () -> TrueHdMatAudioOutput.create(config, /* capabilityChangeListener= */ null, clock));
  }

  @Test
  public void constructor_withUnsupportedSampleRate_throws() {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput(/* bufferSizeInFrames= */ 4096);

    assertThrows(
        IllegalArgumentException.class,
        () -> new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 32_000));
  }

  @Test
  public void getOutputConfig_returnsExpectedDefaultAndCustomConfigs() {
    Format trueHdFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
            .setChannelCount(8)
            .setSampleRate(48_000)
            .build();

    OutputConfig defaultConfig =
        TrueHdMatAudioOutput.getOutputConfig(
            new FormatConfig.Builder(trueHdFormat)
                .setAudioSessionId(42)
                .setEnableOffload(true)
                .setEnablePlaybackParameters(true)
                .build());

    assertThat(defaultConfig.encoding).isEqualTo(C.ENCODING_DOLBY_TRUEHD);
    assertThat(defaultConfig.sampleRate).isEqualTo(48_000);
    assertThat(defaultConfig.channelMask).isEqualTo(TrueHdMatAudioOutput.CHANNEL_MASK_IEC61937);
    assertThat(defaultConfig.bufferSize).isEqualTo(12 * TrueHdMatAudioOutput.IEC_61937_MAT_SIZE);
    assertThat(defaultConfig.audioSessionId).isEqualTo(42);
    assertThat(defaultConfig.isTunneling).isFalse();
    assertThat(defaultConfig.isOffload).isFalse();
    assertThat(defaultConfig.usePlaybackParameters).isFalse();

    OutputConfig customConfig =
        TrueHdMatAudioOutput.getOutputConfig(
            new FormatConfig.Builder(trueHdFormat)
                .setPreferredBufferSize(500_000)
                .setEnableTunneling(true)
                .setAudioSessionId(99)
                .build());

    assertThat(customConfig.bufferSize).isEqualTo(500_000);
    assertThat(customConfig.isTunneling).isTrue();
    assertThat(customConfig.audioSessionId).isEqualTo(99);
  }

  @Test
  public void create_48KhzStream_usesIec61937TrackAt192Khz() throws Exception {
    TrueHdMatAudioOutput output = createOutput(/* sampleRate= */ 48_000);

    AudioFormat format = writeUntilFirstMatFrame(output, /* sampleRate= */ 48_000);

    assertThat(format.getEncoding()).isEqualTo(AudioFormat.ENCODING_IEC61937);
    assertThat(format.getSampleRate()).isEqualTo(192_000);
    assertThat(format.getChannelCount()).isEqualTo(8);
    output.release();
  }

  @Test
  public void create_44_1KhzStream_usesIec61937TrackAt176_4Khz() throws Exception {
    TrueHdMatAudioOutput output = createOutput(/* sampleRate= */ 44_100);

    AudioFormat format = writeUntilFirstMatFrame(output, /* sampleRate= */ 44_100);

    assertThat(format.getEncoding()).isEqualTo(AudioFormat.ENCODING_IEC61937);
    assertThat(format.getSampleRate()).isEqualTo(176_400);
    assertThat(format.getChannelCount()).isEqualTo(8);
    output.release();
  }

  @Test
  public void getSampleRate_returnsTrueHdSampleRate() throws Exception {
    TrueHdMatAudioOutput output = createOutput(/* sampleRate= */ 96_000);

    assertThat(output.getSampleRate()).isEqualTo(96_000);
    output.release();
  }

  @Test
  public void isOffloadedPlayback_returnsFalse() throws Exception {
    TrueHdMatAudioOutput output = createOutput(/* sampleRate= */ 48_000);

    assertThat(output.isOffloadedPlayback()).isFalse();
    output.release();
  }

  @Test
  public void getBufferSizeInFrames_scalesFromIecSampleRateToTrueHdSampleRate() {
    RecordingAudioOutput underlying48k = new RecordingAudioOutput(/* bufferSizeInFrames= */ 16_000);
    TrueHdMatAudioOutput output48k = new TrueHdMatAudioOutput(underlying48k, /* frequency= */ 48_000);
    assertThat(output48k.getBufferSizeInFrames()).isEqualTo(4_000);

    RecordingAudioOutput underlying96k = new RecordingAudioOutput(/* bufferSizeInFrames= */ 16_000);
    TrueHdMatAudioOutput output96k = new TrueHdMatAudioOutput(underlying96k, /* frequency= */ 96_000);
    assertThat(output96k.getBufferSizeInFrames()).isEqualTo(8_000);

    RecordingAudioOutput underlying44k = new RecordingAudioOutput(/* bufferSizeInFrames= */ 16_000);
    TrueHdMatAudioOutput output44k = new TrueHdMatAudioOutput(underlying44k, /* frequency= */ 44_100);
    assertThat(output44k.getBufferSizeInFrames()).isEqualTo(4_000);
  }

  @Test
  public void write_accessUnitsBeforeFirstMajorSync_areDiscarded() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[][] accessUnits = new byte[ACCESS_UNITS_PER_BUFFER][];
    for (int i = 0; i < accessUnits.length; i++) {
      accessUnits[i] = createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ INITIAL_DTS + i * 40);
    }
    ByteBuffer buffer = toInputBuffer(accessUnits);

    assertThat(output.write(buffer, ACCESS_UNITS_PER_BUFFER, /* presentationTimeUs= */ 0)).isTrue();
    assertThat(buffer.hasRemaining()).isFalse();
    output.stop();

    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void write_majorSyncWithoutRestartHeader_doesNotInitializeClock() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[] majorSyncNoRestart =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ INITIAL_DTS,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            NO_OUTPUT_TIMING);
    byte[] followUp = createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ INITIAL_DTS + 40);

    assertThat(output.write(toInputBuffer(majorSyncNoRestart, followUp), 2, 0)).isTrue();
    output.stop();

    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void write_majorSyncShorterThan64Bytes_doesNotInitializeClock() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[] shortMajorSync =
        createAccessUnit(
            /* size= */ 40,
            /* frameTime= */ INITIAL_DTS,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            INITIAL_PTS);

    assertThat(output.write(toInputBuffer(shortMajorSync), 1, 0)).isTrue();
    output.stop();

    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void write_majorSyncWithInvalidRestartSyncWord_doesNotInitializeClock() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[] invalidRestartSync =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ INITIAL_DTS,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            INITIAL_PTS);
    // Corrupt restart_sync_word (keep block_header_exists and restart_header_exists set).
    invalidRestartSync[34] = (byte) 0xC0;
    invalidRestartSync[35] = 0x00;

    assertThat(output.write(toInputBuffer(invalidRestartSync), 1, 0)).isTrue();
    output.stop();

    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void write_majorSyncWithZeroOutputTiming_initializesClock() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[] zeroTimingMajorSync =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ INITIAL_DTS,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            /* outputTiming= */ 0);

    assertThat(output.write(toInputBuffer(zeroTimingMajorSync), 1, 100_000L)).isTrue();
    output.stop();

    assertThat(recordingOutput.packets).hasSize(1);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE))
        .isEqualTo(zeroTimingMajorSync);
  }

  @Test
  public void write_majorSyncWithExtraChannelMeaningAndMultipleSubstreams_initializesClock()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[] complexMajorSync = createComplexMajorSyncAccessUnit();
    // Write 24 additional AUs to complete the first MAT packet.
    byte[][] stream = new byte[25][];
    stream[0] = complexMajorSync;
    for (int i = 1; i < stream.length; i++) {
      stream[i] = createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ INITIAL_DTS + i * 40);
    }

    assertThat(output.write(toInputBuffer(stream), stream.length, /* presentationTimeUs= */ 500_000L))
        .isTrue();

    assertThat(recordingOutput.packets).hasSize(1);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(complexMajorSync);
  }

  @Test
  public void write_48KhzContinuousStream_writesCompleteMatFramesWithTimingPaddingAndPts()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    // 6 buffers of 16 access units = 96 access units (48 kHz -> 24 AUs per 20 ms MAT packet).
    long initialPtsUs = 5_000_000L;
    byte[] firstAu = null;
    byte[] secondAu = null;
    for (int i = 0; i < 6; i++) {
      byte[][] accessUnits = createNextAccessUnits(/* sampleRate= */ 48_000);
      if (i == 0) {
        firstAu = accessUnits[0];
        secondAu = accessUnits[1];
      }
      assertThat(
              output.write(
                  toInputBuffer(accessUnits),
                  ACCESS_UNITS_PER_BUFFER,
                  initialPtsUs + i * 13_333L))
          .isTrue();
    }

    assertThat(recordingOutput.packets).hasSize(3);
    assertThat(recordingOutput.ptsUsList)
        .containsExactly(initialPtsUs, initialPtsUs + 20_000L, initialPtsUs + 40_000L)
        .inOrder();
    assertThat(recordingOutput.encodedAccessUnitCounts).containsExactly(1, 1, 1);

    for (byte[] rawPacket : recordingOutput.packets) {
      byte[] packet = toBigEndianBytes(rawPacket);
      assertThat(packet).hasLength(MAT_FRAME_SIZE);
      assertThat(slice(packet, 0, IEC61937_TRUEHD_PREAMBLE.length))
          .isEqualTo(IEC61937_TRUEHD_PREAMBLE);
      assertThat(slice(packet, MAT_START_CODE_OFFSET, MAT_START_CODE.length))
          .isEqualTo(MAT_START_CODE);
      assertThat(slice(packet, MAT_MIDDLE_CODE_OFFSET, MAT_MIDDLE_CODE.length))
          .isEqualTo(MAT_MIDDLE_CODE);
      assertThat(slice(packet, MAT_END_CODE_OFFSET, MAT_END_CODE.length)).isEqualTo(MAT_END_CODE);
    }

    // Verify first AU (including bytes 0..64 preserved after parseMajorSync) and second AU spacing:
    // At 48 kHz: 40 ticks * 64 bytes/tick = 2560 bytes from start of packet.
    byte[] firstPacket = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(firstPacket, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(firstAu);
    int paddingStart = MAT_FIRST_DATA_OFFSET + ACCESS_UNIT_SIZE;
    int secondAuOffset = 2_560;
    assertThat(slice(firstPacket, paddingStart, secondAuOffset - paddingStart))
        .isEqualTo(new byte[secondAuOffset - paddingStart]);
    assertThat(slice(firstPacket, secondAuOffset, ACCESS_UNIT_SIZE)).isEqualTo(secondAu);
  }

  @Test
  public void write_96KhzContinuousStream_usesHalfBytesPerTickAndDoubleFrameTicks()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 96_000);

    // At 96 kHz: frameTicks = 80, bytesPerTick = 32 -> still 2560 bytes per access unit slot.
    byte[][] accessUnits = new byte[25][];
    for (int i = 0; i < accessUnits.length; i++) {
      accessUnits[i] =
          createAccessUnit(
              ACCESS_UNIT_SIZE,
              /* frameTime= */ (INITIAL_DTS + i * 80) & 0xFFFF,
              /* isMajorSync= */ i % 8 == 0,
              RATEBITS_48_KHZ,
              i % 8 == 0 ? (INITIAL_PTS + i * 80) & 0xFFFF : NO_OUTPUT_TIMING);
    }

    assertThat(output.write(toInputBuffer(accessUnits), accessUnits.length, 1_000_000L)).isTrue();

    assertThat(recordingOutput.packets).hasSize(1);
    byte[] firstPacket = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(firstPacket, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE))
        .isEqualTo(accessUnits[0]);
    assertThat(slice(firstPacket, 2_560, ACCESS_UNIT_SIZE)).isEqualTo(accessUnits[1]);
  }

  @Test
  public void write_44_1KhzContinuousStream_incrementsPtsBy44_1KhzMatDuration() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 44_100);

    long initialPtsUs = 1_000_000L;
    for (int i = 0; i < 4; i++) {
      byte[][] accessUnits = createNextAccessUnits(/* sampleRate= */ 44_100);
      assertThat(
              output.write(
                  toInputBuffer(accessUnits), ACCESS_UNITS_PER_BUFFER, initialPtsUs + i * 14_512L))
          .isTrue();
    }

    assertThat(recordingOutput.packets).hasSize(2);
    // bytesPerSecond = 176_400 * 16 = 2_822_400; 2_822_400 / 61_440 = 45; 1_000_000 / 45 = 22_222.
    assertThat(recordingOutput.ptsUsList)
        .containsExactly(initialPtsUs, initialPtsUs + 22_222L)
        .inOrder();
  }

  @Test
  public void write_dtsWrapAround16Bit_computesPositivePadding() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    int startDts = 0xFFF0;
    int startPts = 0x0040;
    byte[][] accessUnits = new byte[25][];
    for (int i = 0; i < accessUnits.length; i++) {
      int dts = (startDts + i * 40) & 0xFFFF;
      int pts = (startPts + i * 40) & 0xFFFF;
      accessUnits[i] =
          createAccessUnit(
              ACCESS_UNIT_SIZE,
              dts,
              /* isMajorSync= */ i == 0,
              RATEBITS_48_KHZ,
              i == 0 ? pts : NO_OUTPUT_TIMING);
    }

    assertThat(output.write(toInputBuffer(accessUnits), accessUnits.length, 0)).isTrue();

    assertThat(recordingOutput.packets).hasSize(1);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(accessUnits[0]);
    // AU 1 wraps past 0xFFFF to 0x0018 (advance = +40 ticks -> offset 2560).
    assertThat(slice(packet, 2_560, ACCESS_UNIT_SIZE)).isEqualTo(accessUnits[1]);
  }

  @Test
  public void write_dtsMovesBackwards_resetsPaddingAndPlacesNextAccessUnitImmediately()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[][] accessUnits = new byte[26][];
    // AU 0 at DTS 1000, PTS 1100.
    accessUnits[0] =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ 1_000,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            /* outputTiming= */ 1_100);
    // AU 1 jumps backwards to DTS 900 -> padding reset to 0, placed immediately after AU 0.
    accessUnits[1] = createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ 900);
    for (int i = 2; i < accessUnits.length; i++) {
      accessUnits[i] = createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ 900 + (i - 1) * 40);
    }

    assertThat(output.write(toInputBuffer(accessUnits), accessUnits.length, 0)).isTrue();

    assertThat(recordingOutput.packets).hasSize(1);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(accessUnits[0]);
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET + ACCESS_UNIT_SIZE, ACCESS_UNIT_SIZE))
        .isEqualTo(accessUnits[1]);
  }

  @Test
  public void write_seamlessBranchClockJump_adjustsLeadTimingAndPadding() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[][] accessUnits = new byte[26][];
    // AU 0: DTS = 1000, PTS = 1100 -> priorLead = (1100 + 40) - 1000 = 140 after AU 0.
    accessUnits[0] =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ 1_000,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            /* outputTiming= */ 1_100);
    // AU 1: Seamless branch major sync where PTS jumps from expected 1140 to 2000 (jump != 0),
    // with currentLead = 2000 - 1940 = 60.
    // newLead = priorLead (140) - currentLead (60) = 80 ticks -> 80 * 64 = 5120 bytes offset.
    accessUnits[1] =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ 1_940,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            /* outputTiming= */ 2_000);
    for (int i = 2; i < accessUnits.length; i++) {
      accessUnits[i] = createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ 1_940 + (i - 1) * 40);
    }

    assertThat(output.write(toInputBuffer(accessUnits), accessUnits.length, 0)).isTrue();

    assertThat(recordingOutput.packets).hasSize(1);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(accessUnits[0]);
    // 80 ticks * 64 bytes/tick = 5120 bytes from start of packet.
    assertThat(slice(packet, 5_120, ACCESS_UNIT_SIZE)).isEqualTo(accessUnits[1]);
  }

  @Test
  public void write_whenUnderlyingOutputRejectsFullPacket_resumesIdenticallyToUnstalledRun()
      throws Exception {
    // Prepare 4 buffers (64 AUs -> 2 full MAT packets).
    List<byte[][]> batches = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      batches.add(createNextAccessUnits(/* sampleRate= */ 48_000));
    }

    // Reference unstalled run.
    RecordingAudioOutput referenceOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput reference =
        new TrueHdMatAudioOutput(referenceOutput, /* frequency= */ 48_000);
    for (int i = 0; i < batches.size(); i++) {
      assertThat(
              reference.write(toInputBuffer(batches.get(i)), ACCESS_UNITS_PER_BUFFER, i * 13_333L))
          .isTrue();
    }

    // Stalled run where the underlying output rejects writes until unblocked on each retry.
    RecordingAudioOutput stalledOutput = new RecordingAudioOutput();
    stalledOutput.acceptWrites = false;
    TrueHdMatAudioOutput stalled = new TrueHdMatAudioOutput(stalledOutput, /* frequency= */ 48_000);
    int falseReturns = 0;
    for (int i = 0; i < batches.size(); i++) {
      ByteBuffer buffer = toInputBuffer(batches.get(i));
      long ptsUs = i * 13_333L;
      while (!stalled.write(buffer, ACCESS_UNITS_PER_BUFFER, ptsUs)) {
        falseReturns++;
        assertThat(buffer.hasRemaining()).isTrue();
        stalledOutput.acceptWrites = true;
      }
      assertThat(buffer.hasRemaining()).isFalse();
      stalledOutput.acceptWrites = false;
    }

    assertThat(falseReturns).isEqualTo(2);
    assertThat(stalledOutput.packets).hasSize(referenceOutput.packets.size());
    for (int i = 0; i < referenceOutput.packets.size(); i++) {
      assertThat(stalledOutput.packets.get(i)).isEqualTo(referenceOutput.packets.get(i));
    }
    assertThat(stalledOutput.ptsUsList).isEqualTo(referenceOutput.ptsUsList);
  }

  @Test
  public void write_whenUnderlyingOutputRejectsMidAccessUnit_resumesWithoutCorruptingAccessUnit()
      throws Exception {
    // Use 300-byte access units with 24th AU straddling the 61,440-byte MAT packet boundary:
    // At 48 kHz each AU slot is 2560 bytes, so AU 23 starts at 23 * 2560 = 58,880, and
    // if AU 23 is 2600 bytes long (2560 + 40), it crosses the end of packet 0 (61,440) mid-AU.
    int straddlingSize = 2_600;
    byte[][] accessUnits = new byte[49][];
    for (int i = 0; i < accessUnits.length; i++) {
      boolean isMajorSync = i % 8 == 0;
      int size = i == 23 ? straddlingSize : ACCESS_UNIT_SIZE;
      accessUnits[i] =
          createAccessUnit(
              size,
              /* frameTime= */ (INITIAL_DTS + i * 40) & 0xFFFF,
              isMajorSync,
              RATEBITS_48_KHZ,
              isMajorSync ? (INITIAL_PTS + i * 40) & 0xFFFF : NO_OUTPUT_TIMING);
    }

    // Reference unstalled run.
    RecordingAudioOutput referenceOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput reference =
        new TrueHdMatAudioOutput(referenceOutput, /* frequency= */ 48_000);
    assertThat(reference.write(toInputBuffer(accessUnits), accessUnits.length, 100_000L)).isTrue();

    // Stalled run rejecting the write when AU 23 fills packet 0 mid-access-unit.
    RecordingAudioOutput stalledOutput = new RecordingAudioOutput();
    stalledOutput.acceptWrites = false;
    TrueHdMatAudioOutput stalled = new TrueHdMatAudioOutput(stalledOutput, /* frequency= */ 48_000);
    ByteBuffer input = toInputBuffer(accessUnits);

    assertThat(stalled.write(input, accessUnits.length, 100_000L)).isFalse();
    assertThat(input.hasRemaining()).isTrue();

    stalledOutput.acceptWrites = true;
    assertThat(stalled.write(input, accessUnits.length, 100_000L)).isTrue();
    assertThat(input.hasRemaining()).isFalse();

    assertThat(stalledOutput.packets).hasSize(referenceOutput.packets.size());
    for (int i = 0; i < referenceOutput.packets.size(); i++) {
      assertThat(stalledOutput.packets.get(i)).isEqualTo(referenceOutput.packets.get(i));
    }
    assertThat(stalledOutput.ptsUsList).isEqualTo(referenceOutput.ptsUsList);
  }

  @Test
  public void flush_afterBackpressureMidAccessUnit_clearsStateWithoutWritingAndDelegatesFlush()
      throws Exception {
    // AU 23 (2600 bytes) starts at offset 58,880 and fills packet 0 mid-AU.
    byte[][] accessUnits = new byte[24][];
    for (int i = 0; i < accessUnits.length; i++) {
      boolean isMajorSync = i % 8 == 0;
      int size = i == 23 ? 2_600 : ACCESS_UNIT_SIZE;
      accessUnits[i] =
          createAccessUnit(
              size,
              /* frameTime= */ (INITIAL_DTS + i * 40) & 0xFFFF,
              isMajorSync,
              RATEBITS_48_KHZ,
              isMajorSync ? (INITIAL_PTS + i * 40) & 0xFFFF : NO_OUTPUT_TIMING);
    }

    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    recordingOutput.acceptWrites = false;
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    ByteBuffer input = toInputBuffer(accessUnits);

    assertThat(output.write(input, accessUnits.length, 200_000L)).isFalse();
    assertThat(recordingOutput.packets).isEmpty();

    // Unblock and flush: partial MAT packet and mid-AU state are discarded without writing.
    recordingOutput.acceptWrites = true;
    output.flush();

    assertThat(recordingOutput.flushCount).isEqualTo(1);
    assertThat(recordingOutput.packets).isEmpty();

    // Non-major-sync AUs written after flush are discarded until a new major sync arrives.
    byte[] nonMajorSync = createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ INITIAL_DTS + 1000);
    assertThat(output.write(toInputBuffer(nonMajorSync), 1, 300_000L)).isTrue();
    output.stop();
    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void write_withShortBufferLessThan8Bytes_discardsRemainderAndReturnsTrue()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    ByteBuffer shortBuffer = ByteBuffer.allocateDirect(6).order(ByteOrder.nativeOrder());

    boolean fullyHandled = output.write(shortBuffer, /* encodedAccessUnitCount= */ 1, 0);

    assertThat(fullyHandled).isTrue();
    assertThat(shortBuffer.hasRemaining()).isFalse();
  }

  @Test
  public void write_withAccessUnitHeaderLengthLessThan8Bytes_discardsRemainderAndReturnsTrue()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    byte[] shortLengthHeader = new byte[16];
    // 12-bit length = 2 words (4 bytes), below MIN_ACCESS_UNIT_SIZE (8).
    shortLengthHeader[0] = (byte) 0xF0;
    shortLengthHeader[1] = 0x02;
    ByteBuffer buffer = toInputBuffer(shortLengthHeader);

    boolean fullyHandled = output.write(buffer, /* encodedAccessUnitCount= */ 1, 0);

    assertThat(fullyHandled).isTrue();
    assertThat(buffer.hasRemaining()).isFalse();
    output.stop();
    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void write_withInvalidAccessUnitLength_keepsPriorAccessUnitsAndDropsRestOfBuffer()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    byte[][] validAUs = createNextAccessUnits(/* sampleRate= */ 48_000);
    byte[] invalidAccessUnit =
        createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ INITIAL_DTS + 640);
    // Claims to be longer than the remaining buffer.
    invalidAccessUnit[0] = (byte) 0xFF;
    invalidAccessUnit[1] = (byte) 0xFF;
    byte[][] combined = Arrays.copyOf(validAUs, validAUs.length + 1);
    combined[validAUs.length] = invalidAccessUnit;
    ByteBuffer buffer = toInputBuffer(combined);

    boolean fullyHandled = output.write(buffer, combined.length, /* presentationTimeUs= */ 0);

    assertThat(fullyHandled).isTrue();
    assertThat(buffer.hasRemaining()).isFalse();

    // The 16 valid AUs (> half a MAT packet) are still flushed on stop().
    output.stop();
    assertThat(recordingOutput.packets).hasSize(1);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(validAUs[0]);
  }

  @Test
  public void stop_flushesPaddedPartialMatPacketAndDelegatesStop() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    byte[][] accessUnits = createNextAccessUnits(/* sampleRate= */ 48_000);
    assertThat(output.write(toInputBuffer(accessUnits), ACCESS_UNITS_PER_BUFFER, 123_000L))
        .isTrue();
    assertThat(recordingOutput.packets).isEmpty();

    output.stop();

    assertThat(recordingOutput.stopCount).isEqualTo(1);
    assertThat(recordingOutput.packets).hasSize(1);
    assertThat(recordingOutput.ptsUsList).containsExactly(123_000L);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(packet).hasLength(MAT_FRAME_SIZE);
    assertThat(slice(packet, 0, IEC61937_TRUEHD_PREAMBLE.length))
        .isEqualTo(IEC61937_TRUEHD_PREAMBLE);
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(accessUnits[0]);
    assertThat(slice(packet, MAT_END_CODE_OFFSET, MAT_END_CODE.length)).isEqualTo(MAT_END_CODE);
  }

  @Test
  public void stop_withSmallDataOnlyInFirstPayload_padsFullPacketAndDelegatesStop()
      throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    byte[] majorSync =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ INITIAL_DTS,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            INITIAL_PTS);
    assertThat(output.write(toInputBuffer(majorSync), 1, 222_000L)).isTrue();
    assertThat(recordingOutput.packets).isEmpty();

    output.stop();

    assertThat(recordingOutput.stopCount).isEqualTo(1);
    assertThat(recordingOutput.packets).hasSize(1);
    assertThat(recordingOutput.ptsUsList).containsExactly(222_000L);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(packet).hasLength(MAT_FRAME_SIZE);
    assertThat(slice(packet, 0, IEC61937_TRUEHD_PREAMBLE.length))
        .isEqualTo(IEC61937_TRUEHD_PREAMBLE);
    assertThat(slice(packet, MAT_START_CODE_OFFSET, MAT_START_CODE.length))
        .isEqualTo(MAT_START_CODE);
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(majorSync);
    assertThat(
            slice(
                packet,
                MAT_FIRST_DATA_OFFSET + ACCESS_UNIT_SIZE,
                MAT_MIDDLE_CODE_OFFSET - (MAT_FIRST_DATA_OFFSET + ACCESS_UNIT_SIZE)))
        .isEqualTo(new byte[MAT_MIDDLE_CODE_OFFSET - (MAT_FIRST_DATA_OFFSET + ACCESS_UNIT_SIZE)]);
    assertThat(slice(packet, MAT_MIDDLE_CODE_OFFSET, MAT_MIDDLE_CODE.length))
        .isEqualTo(MAT_MIDDLE_CODE);
    assertThat(
            slice(
                packet,
                MAT_MIDDLE_CODE_OFFSET + MAT_MIDDLE_CODE.length,
                MAT_END_CODE_OFFSET - (MAT_MIDDLE_CODE_OFFSET + MAT_MIDDLE_CODE.length)))
        .isEqualTo(new byte[MAT_END_CODE_OFFSET - (MAT_MIDDLE_CODE_OFFSET + MAT_MIDDLE_CODE.length)]);
    assertThat(slice(packet, MAT_END_CODE_OFFSET, MAT_END_CODE.length)).isEqualTo(MAT_END_CODE);
  }

  @Test
  public void stop_whenMatPacketIsEmpty_delegatesStopWithoutWriting() {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);

    output.stop();

    assertThat(recordingOutput.stopCount).isEqualTo(1);
    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void stop_whenUnderlyingWriteThrows_clearsStateAndStillDelegatesStop() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    byte[] majorSync =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ INITIAL_DTS,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            INITIAL_PTS);
    assertThat(output.write(toInputBuffer(majorSync), 1, 333_000L)).isTrue();
    recordingOutput.throwOnWrite = true;

    output.stop();

    assertThat(recordingOutput.stopCount).isEqualTo(1);
    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void stop_followedByNewStream_resetsTimingAndPaddingState() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    byte[][] firstStream = createNextAccessUnits(/* sampleRate= */ 48_000);
    assertThat(output.write(toInputBuffer(firstStream), ACCESS_UNITS_PER_BUFFER, 100_000L))
        .isTrue();

    output.stop();
    assertThat(recordingOutput.packets).hasSize(1);

    // Start a new stream after stop() and verify accessUnitBytes/padding were reset cleanly.
    byte[] newMajorSync =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ INITIAL_DTS + 4_000,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            INITIAL_PTS + 4_000);
    byte[] secondAu =
        createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ INITIAL_DTS + 4_040);
    assertThat(output.write(toInputBuffer(newMajorSync, secondAu), 2, 900_000L)).isTrue();
    output.stop();

    assertThat(recordingOutput.stopCount).isEqualTo(2);
    assertThat(recordingOutput.packets).hasSize(2);
    assertThat(recordingOutput.ptsUsList).containsExactly(100_000L, 900_000L).inOrder();
    byte[] secondPacket = toBigEndianBytes(recordingOutput.packets.get(1));
    assertThat(slice(secondPacket, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE))
        .isEqualTo(newMajorSync);
    assertThat(slice(secondPacket, 2_560, ACCESS_UNIT_SIZE)).isEqualTo(secondAu);
  }

  @Test
  public void flush_discardsPartialMatPacketResetsStateAndDelegatesFlush() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    byte[][] accessUnits = createNextAccessUnits(/* sampleRate= */ 48_000);
    assertThat(output.write(toInputBuffer(accessUnits), ACCESS_UNITS_PER_BUFFER, 456_000L))
        .isTrue();
    assertThat(recordingOutput.packets).isEmpty();

    output.flush();

    assertThat(recordingOutput.flushCount).isEqualTo(1);
    assertThat(recordingOutput.packets).isEmpty();

    // After flush, a new major sync re-initializes the clock with the new PTS and exact padding.
    byte[] newMajorSync =
        createAccessUnit(
            ACCESS_UNIT_SIZE,
            /* frameTime= */ INITIAL_DTS + 2_000,
            /* isMajorSync= */ true,
            RATEBITS_48_KHZ,
            INITIAL_PTS + 2_000);
    byte[] secondAu =
        createAccessUnit(ACCESS_UNIT_SIZE, /* frameTime= */ INITIAL_DTS + 2_040);
    assertThat(output.write(toInputBuffer(newMajorSync, secondAu), 2, 789_000L)).isTrue();
    output.stop();

    assertThat(recordingOutput.packets).hasSize(1);
    assertThat(recordingOutput.ptsUsList).containsExactly(789_000L);
    byte[] packet = toBigEndianBytes(recordingOutput.packets.get(0));
    assertThat(slice(packet, MAT_FIRST_DATA_OFFSET, ACCESS_UNIT_SIZE)).isEqualTo(newMajorSync);
    // 40 ticks * 64 bytes/tick = 2560 bytes; verifies accessUnitBytes and padding were reset.
    assertThat(slice(packet, 2_560, ACCESS_UNIT_SIZE)).isEqualTo(secondAu);
  }

  @Test
  public void release_clearsPartialMatPacketWithoutWritingAndDelegatesRelease() throws Exception {
    RecordingAudioOutput recordingOutput = new RecordingAudioOutput();
    TrueHdMatAudioOutput output = new TrueHdMatAudioOutput(recordingOutput, /* frequency= */ 48_000);
    byte[][] accessUnits = createNextAccessUnits(/* sampleRate= */ 48_000);
    assertThat(output.write(toInputBuffer(accessUnits), ACCESS_UNITS_PER_BUFFER, 0)).isTrue();

    output.release();

    assertThat(recordingOutput.releaseCount).isEqualTo(1);
    assertThat(recordingOutput.packets).isEmpty();
  }

  @Test
  public void write_tunneling_writesAvSyncHeaderAndMatFrame() throws Exception {
    OutputConfig config =
        createTrueHdConfig(/* sampleRate= */ 48_000)
            .buildUpon()
            .setIsTunneling(true)
            .setAudioSessionId(1234)
            .build();
    TrueHdMatAudioOutput output =
        TrueHdMatAudioOutput.create(config, /* capabilityChangeListener= */ null, clock);
    output.play();

    for (int i = 0; i < 2; i++) {
      assertThat(
              output.write(
                  toInputBuffer(createNextAccessUnits(/* sampleRate= */ 48_000)),
                  ACCESS_UNITS_PER_BUFFER,
                  1_000_000L + i * 13_333L))
          .isTrue();
    }

    // 32 access units complete one MAT frame, preceded by the platform's AV sync header (version 2,
    // padded to the 16-byte IEC 61937 frame size).
    byte[] written = trackWrittenData.toByteArray();
    int headerSize = 32;
    assertThat(written).hasLength(headerSize + MAT_FRAME_SIZE);
    ByteBuffer header = ByteBuffer.wrap(written, 0, headerSize).order(ByteOrder.BIG_ENDIAN);
    assertThat(header.getInt(0)).isEqualTo(0x55550002);
    assertThat(header.getInt(4)).isEqualTo(MAT_FRAME_SIZE);
    assertThat(header.getLong(8)).isEqualTo(1_000_000_000L);
    byte[] frame = toBigEndianBytes(slice(written, headerSize, MAT_FRAME_SIZE));
    assertThat(slice(frame, 0, IEC61937_TRUEHD_PREAMBLE.length))
        .isEqualTo(IEC61937_TRUEHD_PREAMBLE);
    output.release();
  }

  private TrueHdMatAudioOutput createOutput(int sampleRate) throws Exception {
    return TrueHdMatAudioOutput.create(
        createTrueHdConfig(sampleRate), /* capabilityChangeListener= */ null, clock);
  }

  private static OutputConfig createTrueHdConfig(int sampleRate) {
    return new OutputConfig.Builder()
        .setEncoding(C.ENCODING_DOLBY_TRUEHD)
        .setSampleRate(sampleRate)
        .setChannelMask(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND)
        .setBufferSize(12 * MAT_FRAME_SIZE)
        .setAudioAttributes(AudioAttributes.DEFAULT)
        .build();
  }

  /** Writes buffers until the first MAT frame is written and returns the track format. */
  private AudioFormat writeUntilFirstMatFrame(TrueHdMatAudioOutput output, int sampleRate)
      throws Exception {
    AudioFormat[] format = new AudioFormat[1];
    ShadowAudioTrack.OnAudioDataWrittenListener formatListener =
        (audioTrack, audioData, audioFormat) -> format[0] = audioFormat;
    ShadowAudioTrack.addAudioDataListener(formatListener);
    try {
      output.play();
      for (int i = 0; i < 4 && format[0] == null; i++) {
        output.write(
            toInputBuffer(createNextAccessUnits(sampleRate)),
            ACCESS_UNITS_PER_BUFFER,
            i * 13_333L);
      }
    } finally {
      ShadowAudioTrack.removeAudioDataListener(formatListener);
    }
    assertThat(format[0]).isNotNull();
    return format[0];
  }

  /** Creates a batch of continuous access units with major syncs every 8th unit. */
  private byte[][] createNextAccessUnits(int sampleRate) {
    int ratebits = sampleRate % 44_100 == 0 ? RATEBITS_44_1_KHZ : RATEBITS_48_KHZ;
    byte[][] accessUnits = new byte[ACCESS_UNITS_PER_BUFFER][];
    for (int i = 0; i < accessUnits.length; i++) {
      int index = nextAccessUnitIndex++;
      boolean isMajorSync = index % 8 == 0;
      accessUnits[i] =
          createAccessUnit(
              ACCESS_UNIT_SIZE,
              /* frameTime= */ (INITIAL_DTS + index * 40) & 0xFFFF,
              isMajorSync,
              ratebits,
              isMajorSync ? (INITIAL_PTS + index * 40) & 0xFFFF : NO_OUTPUT_TIMING);
    }
    return accessUnits;
  }

  /**
   * Builds a major sync access unit with extra channel meaning bytes (length 1 -> 4 bytes) and two
   * substream directory entries (with an extra substream word on the first substream).
   */
  private static byte[] createComplexMajorSyncAccessUnit() {
    int extraChannelMeaningLength = 1;
    int substreams = 2;
    byte[] data = new byte[ACCESS_UNIT_SIZE];
    Arrays.fill(data, TrueHdTestUtil.PAYLOAD_FILL);
    int lengthInWords = ACCESS_UNIT_SIZE / 2;
    data[0] = (byte) (0xF0 | ((lengthInWords >> 8) & 0x0F));
    data[1] = (byte) lengthInWords;
    data[2] = (byte) (INITIAL_DTS >> 8);
    data[3] = (byte) INITIAL_DTS;
    // Major sync word: 0xF8726FBA
    data[4] = (byte) 0xF8;
    data[5] = (byte) 0x72;
    data[6] = (byte) 0x6F;
    data[7] = (byte) 0xBA;
    // Byte 20 high nibble = substreams.
    data[20] = (byte) ((substreams & 0x0F) << 4);
    // Byte 29 LSB = extra_channel_meaning_present (1).
    data[29] = 0x01;
    int offset = 30;
    // First 4 bits at offset 30 = extraChannelMeaningLength; total extra bytes = (len + 1) * 2.
    data[offset] = (byte) ((extraChannelMeaningLength & 0x0F) << 4);
    offset += (extraChannelMeaningLength + 1) * 2;
    // 2 bytes major_sync_info_CRC.
    offset += 2;
    // Substream directory (substream 0 has extra word, substream 1 does not).
    data[offset] = (byte) 0x80;
    data[offset + 1] = 0x00;
    offset += 4;
    data[offset] = 0x00;
    data[offset + 1] = 0x00;
    offset += 2;
    // block_header_exists (1), restart_header_exists (1), restart_sync_word (0x31EA),
    // output_timing (16).
    data[offset] = (byte) 0xF1;
    data[offset + 1] = (byte) 0xEA;
    data[offset + 2] = (byte) (INITIAL_PTS >> 8);
    data[offset + 3] = (byte) INITIAL_PTS;
    return data;
  }

  /** Minimal fake {@link AudioOutput} that records written packets and simulates backpressure. */
  private static final class RecordingAudioOutput implements AudioOutput {

    final List<byte[]> packets = new ArrayList<>();
    final List<Long> ptsUsList = new ArrayList<>();
    final List<Integer> encodedAccessUnitCounts = new ArrayList<>();
    private final long bufferSizeInFrames;
    boolean acceptWrites = true;
    boolean throwOnWrite = false;
    int flushCount;
    int stopCount;
    int releaseCount;

    RecordingAudioOutput() {
      this(/* bufferSizeInFrames= */ 4096);
    }

    RecordingAudioOutput(long bufferSizeInFrames) {
      this.bufferSizeInFrames = bufferSizeInFrames;
    }

    @Override
    public void play() {}

    @Override
    public void pause() {}

    @Override
    public boolean write(
        @NonNull ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
        throws WriteException {
      if (throwOnWrite) {
        throw new WriteException(/* errorCode= */ -1, /* isRecoverable= */ false);
      }
      if (!acceptWrites) {
        return false;
      }
      byte[] copy = new byte[buffer.remaining()];
      buffer.get(copy);
      packets.add(copy);
      ptsUsList.add(presentationTimeUs);
      encodedAccessUnitCounts.add(encodedAccessUnitCount);
      return true;
    }

    @Override
    public void flush() {
      flushCount++;
    }

    @Override
    public void stop() {
      stopCount++;
    }

    @Override
    public void release() {
      releaseCount++;
    }

    @Override
    public void setVolume(float volume) {}

    @Override
    public boolean isOffloadedPlayback() {
      return false;
    }

    @Override
    public int getAudioSessionId() {
      return C.AUDIO_SESSION_ID_UNSET;
    }

    @Override
    public int getSampleRate() {
      return 192_000;
    }

    @Override
    public long getBufferSizeInFrames() {
      return bufferSizeInFrames;
    }

    @Override
    public long getPositionUs() {
      return 0;
    }

    @NonNull
    @Override
    public PlaybackParameters getPlaybackParameters() {
      return PlaybackParameters.DEFAULT;
    }

    @Override
    public boolean isStalled() {
      return false;
    }

    @Override
    public void addListener(@NonNull Listener listener) {}

    @Override
    public void removeListener(@NonNull Listener listener) {}

    @Override
    public void setPlaybackParameters(@NonNull PlaybackParameters playbackParams) {}

    @Override
    public void setOffloadDelayPadding(int delayInFrames, int paddingInFrames) {}

    @Override
    public void setOffloadEndOfStream() {}

    @Override
    public void attachAuxEffect(int effectId) {}

    @Override
    public void setAuxEffectSendLevel(float level) {}

    @Override
    public void setPreferredDevice(@Nullable AudioDeviceInfo preferredDevice) {}
  }
}
