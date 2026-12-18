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

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Instrumentation tests for {@link LibopusCodecAdapter}. */
@RunWith(AndroidJUnit4.class)
public final class LibopusCodecAdapterAndroidTest {

  private static final int DECODED_SAMPLES_PER_CHANNEL = 960;
  private static final int CHANNELS = 2;

  // OpusHead header: stereo, 0 pre-skip samples, 48000 Hz, 0 gain, channel mapping family 0.
  private static final byte[] OPUS_HEADER_NO_PRESKIP =
      new byte[] {79, 112, 117, 115, 72, 101, 97, 100, 1, 2, 0, 0, -128, -69, 0, 0, 0, 0, 0};

  // Single 20 ms 48 kHz stereo Opus frame (960 samples per channel).
  private static final byte[] VALID_OPUS_PACKET = new byte[] {-4};

  // TOC byte 0x03 (arbitrary frame count) without the mandatory frame-count byte.
  private static final byte[] CORRUPT_OPUS_PACKET = new byte[] {0x03};

  private @Nullable MediaCodecAdapter adapter;

  @Before
  public void setUp() {
    assertWithMessage("Opus library not available").that(OpusLibrary.isAvailable()).isTrue();
  }

  @After
  public void tearDown() {
    if (adapter != null) {
      adapter.release();
      adapter = null;
    }
  }

  @Test(timeout = 10_000)
  public void createAdapter_withDefaultSettings_decodes16BitPcmOutput() throws Exception {
    MediaCodecAdapter adapter = createAdapter();
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);
    MediaFormat outputFormat = adapter.getOutputFormat();

    assertThat(outputFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(CHANNELS);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).isEqualTo(48_000);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_16BIT);
    assertThat(bufferInfo.presentationTimeUs).isEqualTo(0L);
    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void createAdapter_withOutputFloatTrue_decodesFloatPcmOutput() throws Exception {
    MediaCodecAdapter adapter =
        createAdapter(
            new LibopusCodecAdapter.Factory().setOutputFloat(true),
            createStereoOpusFormat(),
            new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);
    MediaFormat outputFormat = adapter.getOutputFormat();

    assertThat(outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 4);
  }

  @Test(timeout = 10_000)
  public void createAdapter_withFloatPcmMediaFormat_decodesFloatPcmOutput() throws Exception {
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);
    MediaCodecAdapter adapter =
        createAdapter(new LibopusCodecAdapter.Factory(), createStereoOpusFormat(), mediaFormat);
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);
    MediaFormat outputFormat = adapter.getOutputFormat();

    assertThat(outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 4);
  }

  @Test(timeout = 10_000)
  public void createAdapter_monoHeaderUnsetChannels_usesHeaderChannelCount() throws Exception {
    byte[] monoHeader = OPUS_HEADER_NO_PRESKIP.clone();
    monoHeader[9] = 1;
    Format monoFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setSampleRate(48_000)
            .setInitializationData(ImmutableList.of(monoHeader))
            .build();
    MediaCodecAdapter adapter =
        createAdapter(new LibopusCodecAdapter.Factory(), monoFormat, new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);
    MediaFormat outputFormat = adapter.getOutputFormat();

    assertThat(outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(1);
    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * 2);
  }

  @Test(timeout = 10_000)
  public void createAdapter_customBuffers_notifiesListenerAndEnforcesPool() throws Exception {
    LibopusCodecAdapter.Factory factory =
        new LibopusCodecAdapter.Factory()
            .setNumInputBuffers(2)
            .setNumOutputBuffers(2)
            .setInitialInputBufferSize(1024);
    CountDownLatch twoInputsReleasedLatch = new CountDownLatch(2);
    CountDownLatch twoOutputsAvailableLatch = new CountDownLatch(2);
    MediaCodecAdapter adapter = createAdapter(factory, createStereoOpusFormat(), new MediaFormat());
    boolean registered =
        adapter.registerOnBufferAvailableListener(
            new MediaCodecAdapter.OnBufferAvailableListener() {
              @Override
              public void onInputBufferAvailable() {
                twoInputsReleasedLatch.countDown();
              }

              @Override
              public void onOutputBufferAvailable() {
                twoOutputsAvailableLatch.countDown();
              }
            });

    int firstInputIndex = adapter.dequeueInputBufferIndex();
    ByteBuffer firstInputBuffer = checkNotNull(adapter.getInputBuffer(firstInputIndex));
    int inputCapacity = firstInputBuffer.capacity();
    firstInputBuffer.put(VALID_OPUS_PACKET);
    adapter.queueInputBuffer(
        firstInputIndex,
        /* offset= */ 0,
        VALID_OPUS_PACKET.length,
        /* presentationTimeUs= */ 0L,
        /* flags= */ 0);
    queueImmediateValidPacket(adapter, /* presentationTimeUs= */ 20_000L);
    boolean twoInputsReleased = twoInputsReleasedLatch.await(5, SECONDS);
    boolean twoOutputsAvailable = twoOutputsAvailableLatch.await(5, SECONDS);
    // Both output buffers are full, so queuing 2 more inputs exhausts the 2-buffer input pool.
    queueImmediateValidPacket(adapter, /* presentationTimeUs= */ 40_000L);
    queueImmediateValidPacket(adapter, /* presentationTimeUs= */ 60_000L);
    int exhaustedInputResult = adapter.dequeueInputBufferIndex();

    assertThat(registered).isTrue();
    assertThat(inputCapacity).isEqualTo(1024);
    assertThat(twoInputsReleased).isTrue();
    assertThat(twoOutputsAvailable).isTrue();
    assertThat(exhaustedInputResult).isEqualTo(MediaCodec.INFO_TRY_AGAIN_LATER);
  }

  @Test(timeout = 10_000)
  public void queueInputBuffer_withNonZeroOffset_decodesPacketFromOffset() throws Exception {
    MediaCodecAdapter adapter = createAdapter();
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    int offset = 7;
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    int inputIndex = waiter.awaitDequeueInput();
    ByteBuffer inputBuffer = checkNotNull(adapter.getInputBuffer(inputIndex));
    for (int i = 0; i < offset; i++) {
      inputBuffer.put(CORRUPT_OPUS_PACKET[0]);
    }
    inputBuffer.put(VALID_OPUS_PACKET);
    adapter.queueInputBuffer(
        inputIndex, offset, VALID_OPUS_PACKET.length, /* presentationTimeUs= */ 0L, /* flags= */ 0);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);

    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void queueInputBuffer_nonZeroStart_decodesFirstPacketImmediately() throws Exception {
    MediaCodecAdapter adapter = createAdapter();
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 50_000L);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);

    assertThat(bufferInfo.presentationTimeUs).isEqualTo(50_000L);
    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void queueInputBuffer_endOfStreamFlag_propagatesBufferInfo() throws Exception {
    MediaCodecAdapter adapter = createAdapter();
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    int eosInputIndex = waiter.awaitDequeueInput();
    adapter.queueInputBuffer(
        eosInputIndex,
        /* offset= */ 0,
        /* size= */ 0,
        /* presentationTimeUs= */ 20_000L,
        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
    int firstOutputSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);
    int eosOutputIndex = waiter.awaitDequeueOutput(bufferInfo);
    int eosBufferSize = bufferInfo.size;
    int eosBufferFlags = bufferInfo.flags;
    adapter.releaseOutputBuffer(eosOutputIndex, /* render= */ false);

    assertThat(firstOutputSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 2);
    assertThat(eosOutputIndex).isAtLeast(0);
    assertThat(eosBufferSize).isEqualTo(0);
    assertThat(eosBufferFlags & MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        .isEqualTo(MediaCodec.BUFFER_FLAG_END_OF_STREAM);
  }

  @Test(timeout = 10_000)
  public void flush_holdingOutputBuffer_returnsBufferAndSkipsSeekPreRoll() throws Exception {
    // Single output buffer verifies that flush() returns the held output buffer back to the pool.
    MediaCodecAdapter adapter =
        createAdapter(
            new LibopusCodecAdapter.Factory().setNumOutputBuffers(1),
            createStereoOpusFormat(),
            new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    int formatChangedResult = waiter.awaitDequeueOutput(bufferInfo);
    int heldOutputIndex = waiter.awaitDequeueOutput(bufferInfo);
    adapter.flush();
    // Default Opus seek pre-roll is 3840 samples (4 x 20 ms packets = 80 ms), so the first 4
    // post-flush packets at non-zero timestamps are skipped and the 5th packet is emitted.
    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 80_000L);
    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 100_000L);
    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 120_000L);
    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 140_000L);
    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 160_000L);
    int postFlushIndex = waiter.awaitDequeueOutput(bufferInfo);
    long postFlushTimeUs = bufferInfo.presentationTimeUs;
    adapter.releaseOutputBuffer(postFlushIndex, /* render= */ false);

    assertThat(formatChangedResult).isEqualTo(MediaCodec.INFO_OUTPUT_FORMAT_CHANGED);
    assertThat(heldOutputIndex).isAtLeast(0);
    assertThat(postFlushTimeUs).isEqualTo(160_000L);
  }

  @Test(timeout = 10_000)
  public void dequeueOutputBufferIndex_corruptPacket_throws() throws Exception {
    MediaCodecAdapter adapter = createAdapter();
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, CORRUPT_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    IllegalStateException thrown =
        assertThrows(IllegalStateException.class, () -> waiter.awaitDequeueOutput(bufferInfo));

    assertThat(thrown).hasCauseThat().isInstanceOf(OpusDecoderException.class);
  }

  @Test(timeout = 10_000)
  public void onOutputStreamOffsetUsChanged_midStreamPacket_skipsSeekPreRoll() throws Exception {
    LibopusCodecAdapter adapter = (LibopusCodecAdapter) createAdapter();
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    long streamOffsetUs = 1_000_000_000_000L;
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    adapter.onOutputStreamOffsetUsChanged(streamOffsetUs);
    // Mid-stream packet (> streamOffsetUs, no BUFFER_FLAG_FIRST_SAMPLE) triggers 80 ms seek
    // pre-roll skipping (4 packets of 20 ms each), so the 5th packet is the first output.
    for (int i = 0; i < 5; i++) {
      queuePacket(
          adapter,
          waiter,
          VALID_OPUS_PACKET,
          /* presentationTimeUs= */ streamOffsetUs + 50_000L + i * 20_000L);
    }
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);

    assertThat(bufferInfo.presentationTimeUs).isEqualTo(streamOffsetUs + 130_000L);
    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void queueInputBuffer_threeBufferInitDataNonZeroPreSkip_trimsSamples() throws Exception {
    byte[] preSkipNsBytes =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(10_000_000L).array();
    byte[] seekPreRollNsBytes =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(80_000_000L).array();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(CHANNELS)
            .setSampleRate(48_000)
            .setInitializationData(
                ImmutableList.of(OPUS_HEADER_NO_PRESKIP, preSkipNsBytes, seekPreRollNsBytes))
            .build();
    MediaCodecAdapter adapter =
        createAdapter(new LibopusCodecAdapter.Factory(), format, new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    queuePacket(adapter, waiter, VALID_OPUS_PACKET, /* presentationTimeUs= */ 0L);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);

    // 10 ms pre-skip trims 480 of the 960 decoded samples per channel.
    assertThat(outputBufferSize).isEqualTo((DECODED_SAMPLES_PER_CHANNEL - 480) * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void queueInputBuffer_firstSampleAfterStreamOffset_trimsPreSkip() throws Exception {
    LibopusCodecAdapter adapter =
        (LibopusCodecAdapter)
            createAdapter(
                new LibopusCodecAdapter.Factory(),
                createStereoOpusFormatWithPreSkipAndSeekPreRoll(),
                new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    long streamOffsetUs = 1_000_000_000_000L;
    // The stream starts at its start, but its first packet starts 10 ms after the stream offset.
    long firstPacketTimeUs = streamOffsetUs + 10_000L;

    adapter.onOutputStreamOffsetUsChanged(streamOffsetUs);
    queuePackets(adapter, waiter, firstPacketTimeUs);
    int outputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);

    // The 10 ms pre-skip (480 samples) is trimmed rather than the 80 ms seek pre-roll.
    assertThat(bufferInfo.presentationTimeUs).isEqualTo(firstPacketTimeUs);
    assertThat(outputBufferSize).isEqualTo((DECODED_SAMPLES_PER_CHANNEL - 480) * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void flush_thenFirstSampleAfterStreamOffset_trimsPreSkip() throws Exception {
    LibopusCodecAdapter adapter =
        (LibopusCodecAdapter)
            createAdapter(
                new LibopusCodecAdapter.Factory(),
                createStereoOpusFormatWithPreSkipAndSeekPreRoll(),
                new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    long streamOffsetUs = 1_000_000_000_000L;
    long firstPacketTimeUs = streamOffsetUs + 10_000L;
    adapter.onOutputStreamOffsetUsChanged(streamOffsetUs);
    queuePackets(adapter, waiter, firstPacketTimeUs);
    int unusedOutputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);

    // Seek back to the start of the stream.
    adapter.flush();
    queuePackets(adapter, waiter, firstPacketTimeUs);
    int outputIndex = waiter.awaitDequeueOutput(bufferInfo);
    int outputBufferSize = checkNotNull(adapter.getOutputBuffer(outputIndex)).remaining();
    adapter.releaseOutputBuffer(outputIndex, /* render= */ false);

    assertThat(bufferInfo.presentationTimeUs).isEqualTo(firstPacketTimeUs);
    assertThat(outputBufferSize).isEqualTo((DECODED_SAMPLES_PER_CHANNEL - 480) * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void flush_thenMidStreamPacketAfterStreamOffset_trimsSeekPreRoll() throws Exception {
    LibopusCodecAdapter adapter =
        (LibopusCodecAdapter)
            createAdapter(
                new LibopusCodecAdapter.Factory(),
                createStereoOpusFormatWithPreSkipAndSeekPreRoll(),
                new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    long streamOffsetUs = 1_000_000_000_000L;
    adapter.onOutputStreamOffsetUsChanged(streamOffsetUs);
    queuePackets(adapter, waiter, streamOffsetUs + 10_000L);
    int unusedOutputBufferSize = awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);

    // Seek to 500 ms. MediaCodecRenderer doesn't set BUFFER_FLAG_FIRST_SAMPLE on a mid-stream seek.
    adapter.flush();
    long seekPacketTimeUs = streamOffsetUs + 500_000L;
    for (int i = 0; i < 5; i++) {
      queuePacket(adapter, waiter, VALID_OPUS_PACKET, seekPacketTimeUs + i * 20_000L);
    }
    int outputIndex = waiter.awaitDequeueOutput(bufferInfo);
    int outputBufferSize = checkNotNull(adapter.getOutputBuffer(outputIndex)).remaining();
    adapter.releaseOutputBuffer(outputIndex, /* render= */ false);

    // The 80 ms seek pre-roll covers the first 4 packets.
    assertThat(bufferInfo.presentationTimeUs).isEqualTo(seekPacketTimeUs + 80_000L);
    assertThat(outputBufferSize).isEqualTo(DECODED_SAMPLES_PER_CHANNEL * CHANNELS * 2);
  }

  @Test(timeout = 10_000)
  public void onOutputStreamOffsetUsChanged_nextStreamFirstSampleAfterOffset_trimsPreSkip()
      throws Exception {
    LibopusCodecAdapter adapter =
        (LibopusCodecAdapter)
            createAdapter(
                new LibopusCodecAdapter.Factory(),
                createStereoOpusFormatWithPreSkipAndSeekPreRoll(),
                new MediaFormat());
    AdapterBufferWaiter waiter = new AdapterBufferWaiter(adapter);
    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    adapter.onOutputStreamOffsetUsChanged(firstStreamOffsetUs);
    queuePackets(adapter, waiter, firstStreamOffsetUs + 10_000L);
    int unusedFirstOutputBufferSize =
        awaitFormatChangedAndFirstOutputSize(adapter, waiter, bufferInfo);
    for (int i = 1; i < 5; i++) {
      int outputIndex = waiter.awaitDequeueOutput(bufferInfo);
      adapter.releaseOutputBuffer(outputIndex, /* render= */ false);
    }

    // The second stream starts at its start, with its first packet 10 ms after its offset.
    adapter.onOutputStreamOffsetUsChanged(secondStreamOffsetUs);
    long secondStreamFirstPacketTimeUs = secondStreamOffsetUs + 10_000L;
    queuePackets(adapter, waiter, secondStreamFirstPacketTimeUs);
    int outputIndex = waiter.awaitDequeueOutput(bufferInfo);
    int outputBufferSize = checkNotNull(adapter.getOutputBuffer(outputIndex)).remaining();
    adapter.releaseOutputBuffer(outputIndex, /* render= */ false);

    assertThat(bufferInfo.presentationTimeUs).isEqualTo(secondStreamFirstPacketTimeUs);
    assertThat(outputBufferSize).isEqualTo((DECODED_SAMPLES_PER_CHANNEL - 480) * CHANNELS * 2);
  }

  private MediaCodecAdapter createAdapter() throws Exception {
    return createAdapter(
        new LibopusCodecAdapter.Factory(), createStereoOpusFormat(), new MediaFormat());
  }

  private MediaCodecAdapter createAdapter(
      LibopusCodecAdapter.Factory factory, Format format, MediaFormat mediaFormat)
      throws Exception {
    MediaCodecAdapter createdAdapter =
        factory.createAdapter(
            MediaCodecAdapter.Configuration.createForAudioDecoding(
                new LibopusCodecInfo(),
                mediaFormat,
                format,
                /* crypto= */ null,
                /* loudnessCodecController= */ null));
    adapter = createdAdapter;
    return createdAdapter;
  }

  private static Format createStereoOpusFormat() {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_OPUS)
        .setChannelCount(CHANNELS)
        .setSampleRate(48_000)
        .setInitializationData(ImmutableList.of(OPUS_HEADER_NO_PRESKIP))
        .build();
  }

  /** Returns a stereo Opus format with a 10 ms pre-skip and an 80 ms seek pre-roll. */
  private static Format createStereoOpusFormatWithPreSkipAndSeekPreRoll() {
    byte[] preSkipNsBytes =
        ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(10_000_000L).array();
    byte[] seekPreRollNsBytes =
        ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000L).array();
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_OPUS)
        .setChannelCount(CHANNELS)
        .setSampleRate(48_000)
        .setInitializationData(
            ImmutableList.of(OPUS_HEADER_NO_PRESKIP, preSkipNsBytes, seekPreRollNsBytes))
        .build();
  }

  /**
   * Queues five consecutive 20 ms packets starting at {@code firstPacketTimeUs}, with the first
   * marked with {@link C#BUFFER_FLAG_FIRST_SAMPLE} as {@code MediaCodecRenderer} does at the start
   * of a stream.
   */
  private static void queuePackets(
      MediaCodecAdapter adapter, AdapterBufferWaiter waiter, long firstPacketTimeUs)
      throws Exception {
    for (int i = 0; i < 5; i++) {
      int inputIndex = waiter.awaitDequeueInput();
      if (i == 0) {
        ((ExtensionCodecAdapter) adapter)
            .getDequeuedInputBuffer()
            .addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
      }
      ByteBuffer inputBuffer = checkNotNull(adapter.getInputBuffer(inputIndex));
      inputBuffer.put(VALID_OPUS_PACKET);
      adapter.queueInputBuffer(
          inputIndex,
          /* offset= */ 0,
          VALID_OPUS_PACKET.length,
          /* presentationTimeUs= */ firstPacketTimeUs + i * 20_000L,
          /* flags= */ 0);
    }
  }

  private static void queueImmediateValidPacket(
      MediaCodecAdapter adapter, long presentationTimeUs) {
    int inputIndex = adapter.dequeueInputBufferIndex();
    ByteBuffer inputBuffer = checkNotNull(adapter.getInputBuffer(inputIndex));
    inputBuffer.put(VALID_OPUS_PACKET);
    adapter.queueInputBuffer(
        inputIndex, /* offset= */ 0, VALID_OPUS_PACKET.length, presentationTimeUs, /* flags= */ 0);
  }

  private static int awaitFormatChangedAndFirstOutputSize(
      MediaCodecAdapter adapter, AdapterBufferWaiter waiter, MediaCodec.BufferInfo bufferInfo)
      throws InterruptedException {
    int formatChangedResult = waiter.awaitDequeueOutput(bufferInfo);
    assertThat(formatChangedResult).isEqualTo(MediaCodec.INFO_OUTPUT_FORMAT_CHANGED);
    int outputIndex = waiter.awaitDequeueOutput(bufferInfo);
    int outputBufferSize = checkNotNull(adapter.getOutputBuffer(outputIndex)).remaining();
    adapter.releaseOutputBuffer(outputIndex, /* render= */ false);
    return outputBufferSize;
  }

  private static void queuePacket(
      MediaCodecAdapter adapter, AdapterBufferWaiter waiter, byte[] packet, long presentationTimeUs)
      throws InterruptedException {
    int inputIndex = waiter.awaitDequeueInput();
    ByteBuffer inputBuffer = checkNotNull(adapter.getInputBuffer(inputIndex));
    inputBuffer.put(packet);
    adapter.queueInputBuffer(
        inputIndex, /* offset= */ 0, packet.length, presentationTimeUs, /* flags= */ 0);
  }

  private static final class AdapterBufferWaiter {
    private final MediaCodecAdapter adapter;
    private final Object monitor = new Object();

    AdapterBufferWaiter(MediaCodecAdapter adapter) {
      this.adapter = adapter;
      checkState(
          adapter.registerOnBufferAvailableListener(
              new MediaCodecAdapter.OnBufferAvailableListener() {
                @Override
                public void onInputBufferAvailable() {
                  synchronized (monitor) {
                    monitor.notifyAll();
                  }
                }

                @Override
                public void onOutputBufferAvailable() {
                  synchronized (monitor) {
                    monitor.notifyAll();
                  }
                }
              }));
    }

    int awaitDequeueInput() throws InterruptedException {
      long deadlineMs = SystemClock.elapsedRealtime() + 5_000;
      synchronized (monitor) {
        while (true) {
          int index = adapter.dequeueInputBufferIndex();
          if (index >= 0) {
            return index;
          }
          long remainingMs = deadlineMs - SystemClock.elapsedRealtime();
          if (remainingMs <= 0) {
            throw new AssertionError("Timed out waiting for input buffer");
          }
          monitor.wait(Math.min(remainingMs, 100L));
        }
      }
    }

    int awaitDequeueOutput(MediaCodec.BufferInfo bufferInfo) throws InterruptedException {
      long deadlineMs = SystemClock.elapsedRealtime() + 5_000;
      synchronized (monitor) {
        while (true) {
          int result = adapter.dequeueOutputBufferIndex(bufferInfo);
          if (result != MediaCodec.INFO_TRY_AGAIN_LATER) {
            return result;
          }
          long remainingMs = deadlineMs - SystemClock.elapsedRealtime();
          if (remainingMs <= 0) {
            throw new AssertionError("Timed out waiting for output buffer");
          }
          monitor.wait(Math.min(remainingMs, 100L));
        }
      }
    }
  }
}
