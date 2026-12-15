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
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link LibopusCodecAdapter}. */
@RunWith(AndroidJUnit4.class)
public final class LibopusCodecAdapterTest {

  private static final Format OPUS_FORMAT = createOpusFormatBuilder().build();

  private LibopusCodecInfo codecInfo;

  @Before
  public void setUp() {
    codecInfo = new LibopusCodecInfo();
  }

  @After
  public void tearDown() {
    OpusLibrary.setAvailableForTesting(null);
  }

  @Test
  public void getInputBufferSize_withLargerMediaFormatMaxInputSize_returnsMediaFormatSize() {
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
    MediaCodecAdapter.Configuration configuration = createConfiguration(mediaFormat);

    int inputBufferSize = new LibopusCodecAdapter.Factory().getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(16384);
  }

  @Test
  public void getInputBufferSize_withSmallerMediaFormatMaxInputSize_returnsDefaultSize() {
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1024);
    MediaCodecAdapter.Configuration configuration = createConfiguration(mediaFormat);

    int inputBufferSize = new LibopusCodecAdapter.Factory().getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(LibopusCodecAdapter.DEFAULT_INPUT_BUFFER_SIZE);
  }

  @Test
  public void getInputBufferSize_withNonPositiveMediaFormatMaxInputSize_usesFormatMaxInputSize() {
    Format format = createOpusFormatBuilder().setMaxInputSize(16384).build();
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 0);
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, mediaFormat);

    int inputBufferSize = new LibopusCodecAdapter.Factory().getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(16384);
  }

  @Test
  public void getInputBufferSize_withLargerFormatMaxInputSizeOnly_returnsFormatSize() {
    Format format = createOpusFormatBuilder().setMaxInputSize(16384).build();
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, new MediaFormat());

    int inputBufferSize = new LibopusCodecAdapter.Factory().getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(16384);
  }

  @Test
  public void getInputBufferSize_withSmallerFormatMaxInputSizeOnly_returnsDefaultSize() {
    Format format = createOpusFormatBuilder().setMaxInputSize(1024).build();
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, new MediaFormat());

    int inputBufferSize = new LibopusCodecAdapter.Factory().getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(LibopusCodecAdapter.DEFAULT_INPUT_BUFFER_SIZE);
  }

  @Test
  public void getInputBufferSize_withBothMaxInputSizes_prefersMediaFormatSize() {
    Format format = createOpusFormatBuilder().setMaxInputSize(32768).build();
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, mediaFormat);

    int inputBufferSize = new LibopusCodecAdapter.Factory().getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(16384);
  }

  @Test
  public void getInputBufferSize_withoutMaxInputSize_returnsDefaultSize() {
    MediaCodecAdapter.Configuration configuration = createConfiguration(new MediaFormat());

    int inputBufferSize = new LibopusCodecAdapter.Factory().getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(LibopusCodecAdapter.DEFAULT_INPUT_BUFFER_SIZE);
  }

  @Test
  public void shouldUseFloatOutput_withPcmFloatEncoding_returnsTrue() {
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);
    MediaCodecAdapter.Configuration configuration = createConfiguration(mediaFormat);

    boolean outputFloat = new LibopusCodecAdapter.Factory().shouldUseFloatOutput(configuration);

    assertThat(outputFloat).isTrue();
  }

  @Test
  public void shouldUseFloatOutput_withPcm16BitEncoding_returnsFalse() {
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
    MediaCodecAdapter.Configuration configuration = createConfiguration(mediaFormat);

    boolean outputFloat = new LibopusCodecAdapter.Factory().shouldUseFloatOutput(configuration);

    assertThat(outputFloat).isFalse();
  }

  @Test
  public void shouldUseFloatOutput_withoutPcmEncoding_returnsFalse() {
    MediaCodecAdapter.Configuration configuration = createConfiguration(new MediaFormat());

    boolean outputFloat = new LibopusCodecAdapter.Factory().shouldUseFloatOutput(configuration);

    assertThat(outputFloat).isFalse();
  }

  @Test
  public void shouldUseFloatOutput_withExplicitOutputFloatTrue_overrides16BitMediaFormat() {
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).build();
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, mediaFormat);

    boolean useFloat =
        new LibopusCodecAdapter.Factory().setOutputFloat(true).shouldUseFloatOutput(configuration);

    assertThat(useFloat).isTrue();
  }

  @Test
  public void shouldUseFloatOutput_withExplicitOutputFloatFalse_overridesFloatMediaFormat() {
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).build();
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, mediaFormat);

    boolean useFloat =
        new LibopusCodecAdapter.Factory().setOutputFloat(false).shouldUseFloatOutput(configuration);

    assertThat(useFloat).isFalse();
  }

  @Test
  public void getInputBufferSize_withCustomInitialInputBufferSize_usesCustomDefaultSize() {
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).build();
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, new MediaFormat());

    int inputBufferSize =
        new LibopusCodecAdapter.Factory()
            .setInitialInputBufferSize(12_000)
            .getInputBufferSize(configuration);

    assertThat(inputBufferSize).isEqualTo(12_000);
  }

  @Test
  public void getOutputFormat_with16BitPcm_returnsExpectedMediaFormat() {
    LibopusCodecAdapter adapter =
        new LibopusCodecAdapter(
            OPUS_FORMAT,
            new FakeImmediateOpusDecoder(),
            /* channelCount= */ 2,
            /* outputFloat= */ false);
    MediaFormat outputFormat;

    try {
      outputFormat = adapter.getOutputFormat();
    } finally {
      adapter.release();
    }

    assertThat(outputFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(2);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).isEqualTo(48_000);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_16BIT);
  }

  @Test
  public void getOutputFormat_withFloatPcm_returnsExpectedMediaFormat() {
    LibopusCodecAdapter adapter =
        new LibopusCodecAdapter(
            OPUS_FORMAT,
            new FakeImmediateOpusDecoder(),
            /* channelCount= */ 6,
            /* outputFloat= */ true);
    MediaFormat outputFormat;

    try {
      outputFormat = adapter.getOutputFormat();
    } finally {
      adapter.release();
    }

    assertThat(outputFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).isEqualTo(6);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).isEqualTo(48_000);
    assertThat(outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
        .isEqualTo(AudioFormat.ENCODING_PCM_FLOAT);
  }

  @SuppressLint("Range") // Deliberately testing out-of-range @IntRange inputs.
  @Test
  public void setNumInputBuffers_withNonPositiveValue_throwsIllegalArgumentException() {
    LibopusCodecAdapter.Factory factory = new LibopusCodecAdapter.Factory();

    assertThrows(IllegalArgumentException.class, () -> factory.setNumInputBuffers(0));
    assertThrows(IllegalArgumentException.class, () -> factory.setNumInputBuffers(-1));
  }

  @SuppressLint("Range") // Deliberately testing out-of-range @IntRange inputs.
  @Test
  public void setNumOutputBuffers_withNonPositiveValue_throwsIllegalArgumentException() {
    LibopusCodecAdapter.Factory factory = new LibopusCodecAdapter.Factory();

    assertThrows(IllegalArgumentException.class, () -> factory.setNumOutputBuffers(0));
    assertThrows(IllegalArgumentException.class, () -> factory.setNumOutputBuffers(-1));
  }

  @SuppressLint("Range") // Deliberately testing out-of-range @IntRange inputs.
  @Test
  public void setInitialInputBufferSize_withNonPositiveValue_throwsIllegalArgumentException() {
    LibopusCodecAdapter.Factory factory = new LibopusCodecAdapter.Factory();

    assertThrows(IllegalArgumentException.class, () -> factory.setInitialInputBufferSize(0));
    assertThrows(IllegalArgumentException.class, () -> factory.setInitialInputBufferSize(-1));
  }

  @Test
  public void dequeueOutputBufferIndex_updatedFormat_emitsFormatChangedOnce() {
    Format initialFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .build();
    Format updatedMetadataFormat = initialFormat.buildUpon().setSampleRate(16_000).build();
    FakeImmediateOpusDecoder fakeDecoder = new FakeImmediateOpusDecoder();
    LibopusCodecAdapter adapter =
        new LibopusCodecAdapter(
            initialFormat, fakeDecoder, /* channelCount= */ 2, /* outputFloat= */ false);
    int firstDequeueResult;
    int firstOutputIndex;
    int secondDequeueResult;
    MediaFormat outputFormatAfterSecondBuffer;

    try {
      int firstInputIndex = adapter.dequeueInputBufferIndex();
      checkNotNull(adapter.getInputBuffer(firstInputIndex)).put((byte) 1);
      adapter.queueInputBuffer(
          firstInputIndex,
          /* offset= */ 0,
          /* size= */ 1,
          /* presentationTimeUs= */ 0,
          /* flags= */ 0);
      int secondInputIndex = adapter.dequeueInputBufferIndex();
      checkNotNull(fakeDecoder.lastDequeuedInputBuffer).format = updatedMetadataFormat;
      checkNotNull(adapter.getInputBuffer(secondInputIndex)).put((byte) 2);
      adapter.queueInputBuffer(
          secondInputIndex,
          /* offset= */ 0,
          /* size= */ 1,
          /* presentationTimeUs= */ 20_000,
          /* flags= */ 0);
      MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
      firstDequeueResult = adapter.dequeueOutputBufferIndex(bufferInfo);
      firstOutputIndex = adapter.dequeueOutputBufferIndex(bufferInfo);
      adapter.releaseOutputBuffer(firstOutputIndex, /* render= */ false);
      secondDequeueResult = adapter.dequeueOutputBufferIndex(bufferInfo);
      outputFormatAfterSecondBuffer = adapter.getOutputFormat();
      adapter.releaseOutputBuffer(secondDequeueResult, /* render= */ false);
    } finally {
      adapter.release();
    }

    assertThat(firstDequeueResult).isEqualTo(MediaCodec.INFO_OUTPUT_FORMAT_CHANGED);
    assertThat(firstOutputIndex).isAtLeast(0);
    assertThat(secondDequeueResult).isAtLeast(0);
    assertThat(outputFormatAfterSecondBuffer.getInteger(MediaFormat.KEY_SAMPLE_RATE))
        .isEqualTo(48_000);
    assertThat(outputFormatAfterSecondBuffer.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        .isEqualTo(2);
  }

  @Test
  public void createAdapter_withNonLibopusCodecInfo_throwsIOException() {
    MediaCodecInfo otherCodecInfo =
        ExtensionCodecInfo.newInstance("c2.media3.other.decoder", MimeTypes.AUDIO_OPUS);
    MediaCodecAdapter.Configuration configuration =
        MediaCodecAdapter.Configuration.createForAudioDecoding(
            otherCodecInfo,
            new MediaFormat(),
            OPUS_FORMAT,
            /* crypto= */ null,
            /* loudnessCodecController= */ null);

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("LibopusCodecAdapter requires LibopusCodecInfo");
  }

  @Test
  public void createAdapter_withNonOpusMimeType_throwsIOException() {
    Format nonOpusFormat = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    MediaCodecAdapter.Configuration configuration =
        createConfiguration(nonOpusFormat, new MediaFormat());

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("Unsupported sample MIME type");
  }

  @Test
  public void createAdapter_withUnsupportedFormat_throwsIOExceptionWithoutSpawningThread() {
    OpusLibrary.setAvailableForTesting(true);
    Format unsupportedFormat = createOpusFormatBuilder().setChannelCount(256).build();
    MediaCodecAdapter.Configuration configuration =
        createConfiguration(unsupportedFormat, new MediaFormat());
    long initialSimpleDecoderThreadCount = countLiveSimpleDecoderThreads();

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("Unsupported Opus format");
    assertThat(countLiveSimpleDecoderThreads()).isEqualTo(initialSimpleDecoderThreadCount);
  }

  @Test
  public void createAdapter_withEncryptedFormat_throwsIOException() {
    Format encryptedFormat =
        createOpusFormatBuilder().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build();
    MediaCodecAdapter.Configuration configuration =
        createConfiguration(encryptedFormat, new MediaFormat());

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("does not support secure decode");
  }

  @Test
  public void createAdapter_withMediaCrypto_throwsIOException() throws Exception {
    MediaCrypto mediaCrypto = new MediaCrypto(C.WIDEVINE_UUID, new byte[0]);
    OpusDecoderException cause;
    try {
      MediaCodecAdapter.Configuration configuration =
          MediaCodecAdapter.Configuration.createForAudioDecoding(
              codecInfo,
              new MediaFormat(),
              OPUS_FORMAT,
              mediaCrypto,
              /* loudnessCodecController= */ null);

      cause = assertCreateAdapterThrowsOpusDecoderException(configuration);
    } finally {
      mediaCrypto.release();
    }

    assertThat(cause).hasMessageThat().contains("does not support secure decode");
  }

  @Test
  public void createAdapter_withDrmInitData_throwsIOException() {
    DrmInitData drmInitData =
        new DrmInitData(
            new DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.AUDIO_OPUS, new byte[] {1}));
    Format formatWithDrm = createOpusFormatBuilder().setDrmInitData(drmInitData).build();
    MediaCodecAdapter.Configuration configuration =
        createConfiguration(formatWithDrm, new MediaFormat());

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("does not support secure decode");
  }

  @Test
  public void createAdapter_whenLibraryNotAvailable_throwsIOException() {
    OpusLibrary.setAvailableForTesting(false);
    MediaCodecAdapter.Configuration configuration = createConfiguration(new MediaFormat());

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("Failed to load decoder native libraries");
  }

  @Test
  public void createAdapter_withLibopusCodecInfoWhenLibraryNotAvailable_throwsIOException() {
    OpusLibrary.setAvailableForTesting(false);
    MediaCodecAdapter.Configuration configuration = createConfiguration(new MediaFormat());
    DefaultMediaCodecAdapterFactory factory =
        new DefaultMediaCodecAdapterFactory(ApplicationProvider.getApplicationContext());

    IOException thrown =
        assertThrows(IOException.class, () -> factory.createAdapter(configuration));

    assertThat(thrown).hasCauseThat().isInstanceOf(OpusDecoderException.class);
  }

  @Test
  public void createAdapter_withInvalidInitData_throwsAndReleasesDecoderThread() {
    OpusLibrary.setAvailableForTesting(true);
    MediaCodecAdapter.Configuration configuration = createConfiguration(new MediaFormat());
    long initialSimpleDecoderThreadCount = countLiveSimpleDecoderThreads();

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("Invalid initialization data size");
    assertThat(countLiveSimpleDecoderThreads()).isEqualTo(initialSimpleDecoderThreadCount);
  }

  @Test
  public void createAdapter_shortInitDataHeader_throwsIOExceptionAndReleasesThread() {
    OpusLibrary.setAvailableForTesting(true);
    Format format =
        createOpusFormatBuilder().setInitializationData(ImmutableList.of(new byte[10])).build();
    MediaCodecAdapter.Configuration configuration = createConfiguration(format, new MediaFormat());
    long initialSimpleDecoderThreadCount = countLiveSimpleDecoderThreads();

    OpusDecoderException cause = assertCreateAdapterThrowsOpusDecoderException(configuration);

    assertThat(cause).hasMessageThat().contains("Invalid header length");
    assertThat(countLiveSimpleDecoderThreads()).isEqualTo(initialSimpleDecoderThreadCount);
  }

  @Test
  public void onOutputStreamOffsetUsChanged_nonOpusDecoder_isNoOp() {
    Format format = createOpusFormatBuilder().setChannelCount(2).setSampleRate(48_000).build();
    LibopusCodecAdapter adapter =
        new LibopusCodecAdapter(
            format,
            new FakeImmediateOpusDecoder(),
            /* channelCount= */ 2,
            /* outputFloat= */ false);

    adapter.onOutputStreamOffsetUsChanged(1_000_000L);
    adapter.release();
    adapter.onOutputStreamOffsetUsChanged(2_000_000L);
  }

  private static Format.Builder createOpusFormatBuilder() {
    return new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS);
  }

  private static OpusDecoderException assertCreateAdapterThrowsOpusDecoderException(
      MediaCodecAdapter.Configuration configuration) {
    IOException thrown =
        assertThrows(
            IOException.class,
            () -> new LibopusCodecAdapter.Factory().createAdapter(configuration));
    assertThat(thrown).hasCauseThat().isInstanceOf(OpusDecoderException.class);
    return (OpusDecoderException) checkNotNull(thrown.getCause());
  }

  private static long countLiveSimpleDecoderThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(thread -> thread.isAlive() && thread.getName().equals("ExoPlayer:SimpleDecoder"))
        .count();
  }

  private MediaCodecAdapter.Configuration createConfiguration(MediaFormat mediaFormat) {
    return createConfiguration(OPUS_FORMAT, mediaFormat);
  }

  private MediaCodecAdapter.Configuration createConfiguration(
      Format format, MediaFormat mediaFormat) {
    return MediaCodecAdapter.Configuration.createForAudioDecoding(
        codecInfo, mediaFormat, format, /* crypto= */ null, /* loudnessCodecController= */ null);
  }

  private static final class FakeImmediateOpusDecoder
      implements Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, OpusDecoderException> {
    private final ArrayDeque<SimpleDecoderOutputBuffer> outputBuffers = new ArrayDeque<>();
    @Nullable DecoderInputBuffer lastDequeuedInputBuffer;

    @Override
    public String getName() {
      return "FakeImmediateOpusDecoder";
    }

    @Override
    public DecoderInputBuffer dequeueInputBuffer() {
      DecoderInputBuffer buffer =
          new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
      buffer.ensureSpaceForWrite(16);
      lastDequeuedInputBuffer = buffer;
      return buffer;
    }

    @Override
    public void queueInputBuffer(DecoderInputBuffer inputBuffer) {
      SimpleDecoderOutputBuffer outputBuffer = new SimpleDecoderOutputBuffer(b -> {});
      ByteBuffer pcm = outputBuffer.init(inputBuffer.timeUs, /* size= */ 4);
      pcm.putInt(0);
      pcm.flip();
      outputBuffers.add(outputBuffer);
    }

    @Override
    public @Nullable SimpleDecoderOutputBuffer dequeueOutputBuffer() {
      return outputBuffers.pollFirst();
    }

    @Override
    public void flush() {
      outputBuffers.clear();
    }

    @Override
    public void release() {
      outputBuffers.clear();
    }

    @Override
    public void setOutputStartTimeUs(long outputStartTimeUs) {}
  }
}
