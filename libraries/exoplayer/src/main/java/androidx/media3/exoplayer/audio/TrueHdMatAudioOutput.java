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

import static com.google.common.base.Preconditions.checkArgument;

import android.media.AudioFormat;
import android.media.AudioTrack;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.ParsableBitArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig;
import androidx.media3.exoplayer.audio.AudioOutputProvider.InitializationException;
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig;
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput.CapabilityChangeListener;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * An {@link AudioOutput} that passes Dolby TrueHD through as IEC 61937 MAT bursts, typically using
 * an {@link AudioTrack} with {@link AudioFormat#ENCODING_IEC61937}.
 *
 * <p>Incoming TrueHD access units written to this output are parsed for their length, input timing
 * (DTS), and major sync restart headers, then packed with timing-derived zero-padding into
 * fixed-size 61,440-byte IEC 61937 {@link MatPacket} bursts (each carrying an 8-byte IEC 61937
 * header, 61,424-byte MAT payload, and 8-byte footer). Access units received before the first major
 * sync frame are discarded until the MAT clock is initialized. Seamless branch clock jumps detected
 * at major sync frames adjust decoder lead timing automatically. Malformed access units (shorter
 * than 8 bytes or extending past the input buffer limit) discard the remainder of the buffer.
 *
 * <p>If the wrapped {@link AudioOutput} cannot immediately accept a completed {@link MatPacket},
 * {@link #write(ByteBuffer, int, long)} records progress within the current access unit and returns
 * {@code false} so the caller can retry with the same buffer. On {@link #flush()} and {@link
 * #stop()}, any partially written access unit is rolled back to the last complete access unit
 * boundary and a non-empty {@link MatPacket} is zero-padded and written out before delegating to
 * the wrapped output.
 *
 * <p>When created via {@link #create(OutputConfig, CapabilityChangeListener, Clock)}, the IEC 61937
 * {@link AudioTrack} runs as an 8-channel, 16-bit stream at 192 kHz (for 48 kHz-based streams, 20
 * ms per MAT packet) or 176.4 kHz (for 44.1 kHz-based streams, ~21.77 ms per MAT packet), driven
 * through an {@link AudioTrackAudioOutput} configured as 8-channel 16-bit PCM so that position
 * tracking works on the IEC 61937 frame count. Towards the caller, this output reports the TrueHD
 * stream sample rate and scales {@link #getBufferSizeInFrames()} accordingly so positions and frame
 * counts match the encoded frames written by the sink.
 *
 * <p>Tunneling is supported if the device accepts {@link
 * android.media.AudioAttributes#FLAG_HW_AV_SYNC} on an IEC 61937 track. Because MAT packets do not
 * align with input buffers, each {@link MatPacket} is written with its own presentation timestamp,
 * initialized from the first input buffer's timestamp and incremented by the fixed MAT packet
 * duration. Offload is not supported.
 *
 * <p>Requires API 24 for {@link AudioFormat#ENCODING_IEC61937}. Multi-channel (8-channel) IEC 61937
 * output support depends on the platform and device.
 */
@UnstableApi
public final class TrueHdMatAudioOutput extends ForwardingAudioOutput {

  // This is a hack necessary because I don't have access to the FormatConfig in getOutputConfig()
  // This is overridden with the correct value in TrueHdMatAudioOutput
  public static final int CHANNEL_MASK_IEC61937 = -1;

  private static final String TAG = "TrueHdMatAudioOutput";

  // Per the Android spec this has to be CHANNEL_OUT_STEREO, but the IEC61937 spec says
  // it has to be CHANNEL_OUT_7POINT1_SURROUND and the decoder hangs if it isn't.
  // https://developer.android.com/reference/android/media/AudioFormat#ENCODING_IEC61937
  private static final int IEC61937_CHANNEL_MASK = AudioFormat.CHANNEL_OUT_7POINT1_SURROUND;
  // 8 channels of 16-bit samples.
  private static final int IEC61937_FRAME_SIZE = 16;
  // Number of MAT frames the IEC 61937 track should be able to hold at least.
  private static final int MIN_BUFFERED_MAT_FRAMES = 4;

  private static final int ACCESS_UNIT_NEW = -1;

  /** IEC 61937 data type for Dolby TrueHD (MAT). */
  public static final short TYPE_TRUEHD = 0x16;
  private static final byte[] IEC_61937_HEADER = PassthroughAudioOutputProvider.getIec61937Header(
      TYPE_TRUEHD, (short)MatPacket.MAT_PACKET_SIZE);
  private static final byte[] IEC_61937_FOOTER = new byte[8];

  public static final int IEC_61937_MAT_SIZE = IEC_61937_HEADER.length + MatPacket.MAT_PACKET_SIZE +
      IEC_61937_FOOTER.length;

  // Default IEC 61937 track buffer size, 12 MAT frames (240 ms for 48 kHz based streams).
  private static final int DEFAULT_BUFFER_SIZE = 12 * IEC_61937_MAT_SIZE;
  private static final int MIN_ACCESS_UNIT_SIZE = 8;

  private static final int MAJOR_SYNC = 0xF8726FBA;
  private static final int RESTART_SYNC_WORD_0 = 0x31EA;
  private static final boolean IS_NATIVE_ORDER_LITTLE_ENDIAN =
      ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

  private static android.media.AudioAttributes getTunnelingAudioAttributes() {
    return new android.media.AudioAttributes.Builder()
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
        .setFlags(android.media.AudioAttributes.FLAG_HW_AV_SYNC)
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .build();
  }

  /**
   * Creates an instance, including its 8-channel IEC 61937 {@link AudioTrack}.
   *
   * @param trueHdConfig The output configuration for the TrueHD stream, with {@link
   *     OutputConfig#encoding} set to {@link C#ENCODING_DOLBY_TRUEHD} and {@link
   *     OutputConfig#sampleRate} set to the TrueHD sample rate (a multiple of 48,000 Hz or 44,100
   *     Hz).
   * @param capabilityChangeListener An optional {@link CapabilityChangeListener}.
   * @param clock The {@link Clock}.
   * @return The new instance.
   * @throws IllegalArgumentException If {@link OutputConfig#encoding} is not {@link
   *     C#ENCODING_DOLBY_TRUEHD} or {@link OutputConfig#sampleRate} is unsupported.
   * @throws InitializationException If the {@link AudioTrack} could not be created or initialized,
   *     for example because the device doesn't support 8-channel IEC 61937 or tunneling on IEC
   *     61937 tracks.
   */
  public static TrueHdMatAudioOutput create(
      OutputConfig trueHdConfig,
      @Nullable CapabilityChangeListener capabilityChangeListener,
      Clock clock)
      throws InitializationException {
    checkArgument(trueHdConfig.encoding == C.ENCODING_DOLBY_TRUEHD);
    int iecSampleRate = PassthroughAudioOutputProvider.getIecSampleRate(trueHdConfig.sampleRate);
    int minBufferSize = IEC_61937_MAT_SIZE * MIN_BUFFERED_MAT_FRAMES;
    int bufferSize =
        Util.ceilDivide(Math.max(trueHdConfig.bufferSize, minBufferSize), IEC61937_FRAME_SIZE)
            * IEC61937_FRAME_SIZE;

    AudioTrack audioTrack;
    try {
      audioTrack =
          new AudioTrack.Builder()
              .setAudioAttributes(
                  trueHdConfig.isTunneling
                      ? getTunnelingAudioAttributes()
                      : trueHdConfig.audioAttributes.getPlatformAudioAttributes())
              .setAudioFormat(
                  new AudioFormat.Builder()
                      .setEncoding(AudioFormat.ENCODING_IEC61937)
                      .setSampleRate(iecSampleRate)
                      .setChannelMask(IEC61937_CHANNEL_MASK)
                      .build())
              .setTransferMode(AudioTrack.MODE_STREAM)
              .setBufferSizeInBytes(bufferSize)
              .setSessionId(trueHdConfig.audioSessionId)
              .build();
    } catch (UnsupportedOperationException | IllegalArgumentException e) {
      throw new InitializationException(e);
    }
    if (audioTrack.getState() != AudioTrack.STATE_INITIALIZED) {
      audioTrack.release();
      throw new InitializationException();
    }

    // The IEC 61937 stream is handled like 8 channel 16-bit PCM for writing and position tracking.
    OutputConfig iecConfig =
        trueHdConfig
            .buildUpon()
            .setEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(iecSampleRate)
            .setChannelMask(IEC61937_CHANNEL_MASK)
            .setBufferSize(bufferSize)
            .setIsOffload(false)
            .setUsePlaybackParameters(false)
            .setUseOffloadGapless(false)
            .build();
    AudioTrackAudioOutput iecOutput =
        new AudioTrackAudioOutput(
            audioTrack,
            iecConfig,
            capabilityChangeListener,
            /* maxPlaybackSpeed= */ 1f,
            clock);
    return new TrueHdMatAudioOutput(iecOutput, trueHdConfig.sampleRate);
  }

  public static OutputConfig getOutputConfig(FormatConfig formatConfig) {
    return new OutputConfig.Builder()
        .setEncoding(C.ENCODING_DOLBY_TRUEHD)
        .setSampleRate(formatConfig.format.sampleRate)
        .setChannelMask(CHANNEL_MASK_IEC61937)
        .setBufferSize(
            formatConfig.preferredBufferSize != C.LENGTH_UNSET
                ? formatConfig.preferredBufferSize
                : DEFAULT_BUFFER_SIZE)
        .setAudioSessionId(formatConfig.audioSessionId)
        .setAudioAttributes(formatConfig.audioAttributes)
        .setVirtualDeviceId(formatConfig.virtualDeviceId)
        .setIsTunneling(formatConfig.enableTunneling)
        .setIsOffload(false)
        .setUsePlaybackParameters(false)
        .build();
  }

  private final AudioOutput passthroughOutput;
  // padding bytes per clock tick
  private final int bytesPerTick;
  // Number of clock ticks in a frame
  private final short frameTicks;
  // TrueHD stream frequency (48kHz)
  private final int frequency;
  // MAT packet duration in micro seconds
  private final long matUs;

  private final MatPacket matPacket = new MatPacket(IEC_61937_HEADER, IEC_61937_FOOTER);

  // true if the clockIsValid (we have started packing)
  private boolean clockValid = false;
  private short clock;
  // last timing_info value (DTS)
  private short lastDts;
  // Number of access unit bytes written to the MAT/IEC 61937 stream.  This includes the MAT/IEC
  // overhead and is used for calculating the amount of padding to keep the IEC stream in sync.
  private int streamAccessUnitBytes = 0;
  // Remaining amount of padding to write
  private int padding = 0;

  // The number of access unit bytes previously written to the MatPacket
  // This allows us to recreate the access unit buffer across write()s.
  // ACCESS_UNIT_NEW is a special flag indicating this is the first time
  // we have encountered this access unit and we need to call processTiming().
  private int accessUnitWritten = ACCESS_UNIT_NEW;

  /**
   * Creates an instance wrapping the given passthrough {@link AudioOutput}.
   *
   * @param audioOutput The underlying {@link AudioOutput} that receives packed IEC 61937 MAT
   *     packets (typically an {@link AudioTrackAudioOutput} wrapping an 8-channel {@link
   *     AudioFormat#ENCODING_IEC61937} {@link AudioTrack} configured as 8-channel 16-bit PCM).
   * @param frequency The sample rate of the TrueHD stream in Hz. Must be a multiple of 48,000 or
   *     44,100.
   * @throws IllegalArgumentException If {@code frequency} is not a multiple of 48,000 or 44,100.
   */
  public TrueHdMatAudioOutput(AudioOutput audioOutput, int frequency) {
    super(audioOutput);
    this.passthroughOutput = audioOutput;
    this.frequency = frequency;
    final int bytesPerSecond;
    int clockFreqNum, clockFreqDenom;
    if (frequency % 48000 == 0) {
      clockFreqNum = 1;
      clockFreqDenom = 1200;
      bytesPerSecond = 192_000 * 8 * 2;
    } else if (frequency % 44100 == 0) {
      clockFreqNum = 10;
      clockFreqDenom = 11025;
      bytesPerSecond = 176_400 * 8 * 2;
    } else {
      throw new IllegalArgumentException("Unsupported frequency: " + frequency);
    }
    frameTicks = (short) (frequency * clockFreqNum / clockFreqDenom);
    bytesPerTick = bytesPerSecond / frequency;
    matUs = C.MICROS_PER_SECOND / (bytesPerSecond / matPacket.size());
  }

  /**
   * Ensures {@link #matPacket} has remaining capacity, writing the completed packet to {@link
   * #passthroughOutput} if it is full.
   *
   * @return {@code true} if capacity is available; {@code false} if {@link #matPacket} is full and
   *     {@link #passthroughOutput} could not accept it yet.
   * @throws WriteException If writing the completed {@link MatPacket} fails.
   */
  private boolean ensureMatCapacity() throws WriteException {
    if (matPacket.hasRemaining()) {
      return true;
    }
    long ptsUs = matPacket.getPtsUs();
    if (passthroughOutput.write(matPacket.getByteBuffer(), 1, matPacket.getPtsUs())) {
      matPacket.clear();
      matPacket.setPtsUs(ptsUs + matUs);
      return true;
    } else {
      return false;
    }
  }

  /**
   * Writes any remaining inter-access-unit zero-padding bytes into {@link #matPacket}, writing
   * completed packets to {@link #passthroughOutput} as needed.
   *
   * @return {@code true} if all pending padding has been written; {@code false} if {@link
   *     #passthroughOutput} could not accept a full {@link MatPacket}.
   * @throws WriteException If writing a completed {@link MatPacket} fails.
   */
  private boolean writePadding() throws WriteException {
    while (ensureMatCapacity()) {
      if (padding > 0) {
        padding -= matPacket.pad(padding);
      } else {
        return true;
      }
    }
    return false;
 }

  /**
   * Appends the remaining bytes of {@code accessUnitBuffer} into {@link #matPacket}, writing
   * completed packets to {@link #passthroughOutput} as needed and tracking written bytes in {@link
   * #streamAccessUnitBytes}.
   *
   * @param accessUnitBuffer A buffer containing the remaining bytes of the current TrueHD access
   *     unit.
   * @return {@code true} if the entire access unit buffer was consumed; {@code false} if {@link
   *     #passthroughOutput} could not accept a full {@link MatPacket}.
   * @throws WriteException If writing a completed {@link MatPacket} fails.
   */
  private boolean writeAccessUnit(ByteBuffer accessUnitBuffer) throws WriteException {
    while (ensureMatCapacity()) {
      if (accessUnitBuffer.hasRemaining()) {
        streamAccessUnitBytes += matPacket.append(accessUnitBuffer);
      } else {
        return true;
      }
    }
    return false;
  }

  /**
   * Discards the remainder of {@code buffer}, logs a warning, and resets {@link
   * #accessUnitWritten} so the next buffer is treated as starting a new access unit.
   *
   * @param buffer The input buffer whose remaining bytes should be skipped.
   * @param message The warning message to log.
   */
  private void badAccessUnit(ByteBuffer buffer, String message) {
    buffer.position(buffer.limit());
    Log.w(TAG, message);
    accessUnitWritten = -1;
  }

  @Override
  public boolean write(ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs) throws WriteException {
    if (matPacket.getPtsUs() == C.TIME_UNSET) {
      matPacket.setPtsUs(presentationTimeUs);
    }

    ByteBuffer accessUnit;
    final int limit = buffer.limit();
    do {
      if (buffer.remaining() < MIN_ACCESS_UNIT_SIZE) {
        badAccessUnit(buffer, "Buffer Too Short");
        return true;
      }
      int pos = buffer.position();
      int len = ((IS_NATIVE_ORDER_LITTLE_ENDIAN ? Short.reverseBytes(buffer.getShort(pos)) :
          buffer.getShort(pos)) & 0xfff) * 2;

      if (len < MIN_ACCESS_UNIT_SIZE) {
        badAccessUnit(buffer, "Access Unit Too Short");
        return true;
      }
      if (len > buffer.remaining()) {
        badAccessUnit(buffer, "Access Unit Overrun.");
        return true;
      }
      try {
        buffer.limit(pos + len);
        accessUnit = buffer.slice();
      } finally {
        buffer.limit(limit);
      }
      if (accessUnitWritten == ACCESS_UNIT_NEW) {
        processTiming(accessUnit);
      } else {
        accessUnit.position(accessUnitWritten);
      }
      if (writePadding() && writeAccessUnit(accessUnit)) {
        // Access unit written to MatPacket.
        buffer.position(buffer.position() + accessUnit.limit());
        accessUnitWritten = ACCESS_UNIT_NEW;
      } else {
        accessUnitWritten = accessUnit.position();
        break;
      }
    } while (buffer.hasRemaining());
    return !buffer.hasRemaining();
  }

  /**
   * Updates MAT timing and padding state for the next TrueHD access unit.
   *
   * <p>Major sync frames are parsed to initialize or resynchronize the MAT clock (handling seamless
   * branch clock jumps). Access units encountered before the first valid major sync frame are
   * discarded by advancing {@code accessUnit}'s position to its limit.
   *
   * @param accessUnit A buffer containing a single TrueHD access unit.
   */
  private void processTiming(ByteBuffer accessUnit) {
    short timingInfo = accessUnit.getShort(2);
    int syncInfo = accessUnit.getInt(4);
    if (syncInfo == MAJOR_SYNC) {
      int syncClockInt = parseMajorSync(accessUnit);
      if (syncClockInt >=  0) {
        short syncClock = (short)syncClockInt;
        if (clockValid) {
          short jump = (short)(syncClock - clock);
          if (jump != 0) {
            // Handle difference in decoder lead ticks after clock jump
            short priorLead = (short)(clock - lastDts);
            short currentLead = (short)(syncClock - timingInfo);
            short newLead = (short)(priorLead - currentLead);
            // Manually set the lastDts so padding is calculated correctly based on the new lead
            lastDts = (short)(timingInfo - newLead);
            Log.i(TAG, "Branch: drift=" + jump + " newLead=" + newLead + " priorLead=" + priorLead);
          }
        } else {
          clockValid = true;
          lastDts = timingInfo; // Creates a zero padding scenario for first access unit
        }
        clock = syncClock;
      }
    }
    if (!clockValid) {
      accessUnit.position(accessUnit.limit());
      return;
    }
    if (streamAccessUnitBytes > 0) {
      short decoderAdvance = (short)(timingInfo - lastDts);
      if (decoderAdvance < 0) {
        padding = 0;
        Log.w(TAG, "timingInfo time went backwards! advance=" + decoderAdvance);
      } else {
        int auPadding = decoderAdvance * bytesPerTick - streamAccessUnitBytes;
        if (auPadding < 0) {
          Log.w(TAG,"Warning: negative padding=" + auPadding);
        }
        padding += auPadding;
      }
      streamAccessUnitBytes = 0;
    }
    clock += frameTicks;
    lastDts = timingInfo;
  }

  /**
   * Reset the state information to its initial value.
   */
  private void resetState() {
    matPacket.clear();
    clockValid = false;
    lastDts = clock = 0; // Not necessary, but added for completeness.
    accessUnitWritten = ACCESS_UNIT_NEW;
    streamAccessUnitBytes = padding = 0;
  }

  @Override
  public void flush() {
    resetState();
    super.flush();
  }

  @Override
  public void stop() {
    try {
      if (!matPacket.isEmpty()) {
        // AI found a bug here.  You can't just set padding=remaining() and call writePadding()
        // writePadding() uses packet bytes which is != payload bytes.
        // Also, need to pad() in a loop because it doesn't guarantee it will write all the bytes
        for (int remaining = matPacket.remaining(); remaining > 0;
            remaining = matPacket.remaining()) {
          matPacket.pad(remaining);
        }
        // this will write the packet because the MapPacket will be full.
        ensureMatCapacity();
      }
    } catch (WriteException e) {
      Log.w(TAG, "Failed to write MatPacket", e);
    } finally {
      resetState();
    }
    super.stop();
  }

  @Override
  public void release() {
    matPacket.clear();
    super.release();
  }

  @Override
  public int getSampleRate() {
    return frequency;
  }

  @Override
  public long getBufferSizeInFrames() {
    return Util.scaleLargeValue(
        super.getBufferSizeInFrames(), frequency,
        PassthroughAudioOutputProvider.getIecSampleRate(frequency), RoundingMode.DOWN);
  }

  /**
   * Parses a TrueHD major sync access unit and returns the output timing (PTS) from its first
   * substream's restart header.
   *
   * @param accessUnit A {@link ByteBuffer} positioned at the start of a major sync access unit with
   *     at least 64 remaining bytes.
   * @return The 16-bit unsigned PTS in MAT clock ticks, or {@code -1} if {@code accessUnit} is too
   *     short or no valid restart header could be parsed.
   */
  private static int parseMajorSync(ByteBuffer accessUnit) {
    if (accessUnit.remaining() < 64) {
      Log.w(TAG, "Major Sync too short: " + accessUnit.remaining());
      return -1;
    }
    // check_nibble (4), access_unit_length (12), input_timing (16)
    // major_sync_info()
    //  format_sync (32), format_info (32), signature (16), flags (16), reserved (16), variable_rate (1),
    //  peak_data_rate (15)
    int skipBytes = (4 + 12 + 16 + 32 + 32 + 16 + 16 + 16 + 1 + 15) / 8; // 20
    int pos = accessUnit.position();
    accessUnit.position(pos + skipBytes);
    byte[] buffer = new byte[64 - skipBytes];
    accessUnit.get(buffer);
    accessUnit.position(pos);
    ParsableBitArray bitStream = new ParsableBitArray(buffer);

    int substreams = bitStream.readBits(4);
    //  reserved (2), extended_substream_info (2), substream_info (8)
    // channel_meaning()
    //  reserved (6), 2ch_control_enabled (1), 6ch_control_enabled (1), 8ch_control_enabled (1),
    //  reserved (1), drc_start_up_gain (7), 2ch_dialogue_norm (6), 2ch_mix_level (6),
    //  6ch_dialogue_norm (5), 6ch_mix_level (6), 6ch_source_format (5), 8ch_dialogue_norm (5),
    //  8ch_mix_level (6), 8ch_source_format (6), reserved (1)
    bitStream.skipBits(2 + 2 + 8 + 6 + 1 + 1 + 1 + 1 + 7 + 6 + 6 + 5 + 6 + 5 + 5 + 6 + 6 + 1);
    int extraChannelMeaningPresent = bitStream.readBits(1);
    if (extraChannelMeaningPresent == 1) {
      int extraChannelMeaningLength = bitStream.readBits(4);
      bitStream.skipBits((extraChannelMeaningLength + 1)*2*8 - 4);
    }
    //  major_sync_info_CRC (16)
    bitStream.skipBits(16);
    // substream_directory
    for (int ss = 0;ss < substreams;ss++) {
      int extraSubstreamWord = bitStream.readBits(1);
      // restart_nonexistent (1), crc_present (1), reserved (1), substream_end_ptr(12)
      bitStream.skipBits(1 + 1 + 1 + 12);
      if (extraSubstreamWord == 1) {
        bitStream.skipBits(16);
      }
    }
    // start -> substream_start[0] -> substream_segment -> block
    int blockHeaderExists = bitStream.readBits(1);
    if (blockHeaderExists == 1) {
      int restartHeaderExist = bitStream.readBits(1);
      if (restartHeaderExist == 1) {
        // restart_header()
        int syncWord = bitStream.readBits(14);
        if (syncWord != RESTART_SYNC_WORD_0) {
          // Sanity check
          Log.w(TAG, "Invalid Restart Sync!");
          return -1;
        }
        return bitStream.readBits(16);
      }
    }
    return -1;
  }
}
