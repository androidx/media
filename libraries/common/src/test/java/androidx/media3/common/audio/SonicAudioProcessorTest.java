/*
 * Copyright (C) 2017 The Android Open Source Project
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
package androidx.media3.common.audio;

import static androidx.media3.test.utils.TestUtil.createByteBuffer;
import static androidx.media3.test.utils.TestUtil.getPeriodicSamplesBuffer;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import androidx.media3.common.audio.AudioProcessor.StreamMetadata;
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.nio.ByteBuffer;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit test for {@link SonicAudioProcessor}. */
@RunWith(AndroidJUnit4.class)
public final class SonicAudioProcessorTest {

  private static final AudioFormat AUDIO_FORMAT_22050_HZ =
      new AudioFormat(
          /* sampleRate= */ 22050, /* channelCount= */ 2, /* encoding= */ C.ENCODING_PCM_16BIT);
  private static final AudioFormat AUDIO_FORMAT_44100_HZ =
      new AudioFormat(
          /* sampleRate= */ 44100, /* channelCount= */ 2, /* encoding= */ C.ENCODING_PCM_16BIT);
  private static final AudioFormat AUDIO_FORMAT_FLOAT_PCM_44100_HZ =
      new AudioFormat(
          /* sampleRate= */ 44100, /* channelCount= */ 2, /* encoding= */ C.ENCODING_PCM_FLOAT);
  private static final AudioFormat AUDIO_FORMAT_48000_HZ =
      new AudioFormat(
          /* sampleRate= */ 48000, /* channelCount= */ 2, /* encoding= */ C.ENCODING_PCM_16BIT);

  private SonicAudioProcessor sonicAudioProcessor;

  @Before
  public void setUp() {
    sonicAudioProcessor = new SonicAudioProcessor();
  }

  @Test
  public void reconfigureWithSameSampleRate() throws Exception {
    // When configured for resampling from 44.1 kHz to 48 kHz, the output sample rate is correct.
    sonicAudioProcessor.setOutputSampleRateHz(48000);
    AudioFormat outputAudioFormat = sonicAudioProcessor.configure(AUDIO_FORMAT_44100_HZ);
    assertThat(sonicAudioProcessor.isActive()).isTrue();
    assertThat(outputAudioFormat.sampleRate).isEqualTo(48000);
    // When reconfigured with 48 kHz input, there is no resampling.
    outputAudioFormat = sonicAudioProcessor.configure(AUDIO_FORMAT_48000_HZ);
    assertThat(sonicAudioProcessor.isActive()).isFalse();
    assertThat(outputAudioFormat.sampleRate).isEqualTo(48000);
    // When reconfigure with 44.1 kHz input, resampling is enabled again.
    outputAudioFormat = sonicAudioProcessor.configure(AUDIO_FORMAT_44100_HZ);
    assertThat(sonicAudioProcessor.isActive()).isTrue();
    assertThat(outputAudioFormat.sampleRate).isEqualTo(48000);
  }

  @Test
  public void configure_withFloatPcmSamples_returnsFloatPcmOutputEncoding() throws Exception {
    sonicAudioProcessor.setOutputSampleRateHz(48000);
    AudioFormat outputAudioFormat = sonicAudioProcessor.configure(AUDIO_FORMAT_FLOAT_PCM_44100_HZ);
    assertThat(sonicAudioProcessor.isActive()).isTrue();
    assertThat(outputAudioFormat.encoding).isEqualTo(C.ENCODING_PCM_FLOAT);
  }

  @Test
  public void noSampleRateChange() throws Exception {
    // Configure for resampling 44.1 kHz to 48 kHz.
    sonicAudioProcessor.setOutputSampleRateHz(48000);
    sonicAudioProcessor.configure(AUDIO_FORMAT_44100_HZ);
    assertThat(sonicAudioProcessor.isActive()).isTrue();
    // Reconfigure to not modify the sample rate.
    sonicAudioProcessor.setOutputSampleRateHz(SonicAudioProcessor.SAMPLE_RATE_NO_CHANGE);
    sonicAudioProcessor.configure(AUDIO_FORMAT_22050_HZ);
    // The sample rate is unmodified, and the audio processor is not active.
    assertThat(sonicAudioProcessor.isActive()).isFalse();
  }

  @Test
  public void isActiveWithSpeedChange() throws Exception {
    sonicAudioProcessor.setSpeed(1.5f);
    sonicAudioProcessor.configure(AUDIO_FORMAT_44100_HZ);
    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    assertThat(sonicAudioProcessor.isActive()).isTrue();
  }

  @Test
  public void isActive_withDefaultParameters_returnsFalse() throws Exception {
    sonicAudioProcessor.configure(AUDIO_FORMAT_44100_HZ);
    assertThat(sonicAudioProcessor.isActive()).isFalse();
  }

  @Test
  public void isActive_keepActiveWithDefaultParameters_returnsTrue() throws Exception {
    SonicAudioProcessor processor =
        new SonicAudioProcessor(/* keepActiveWithDefaultParameters= */ true);
    processor.configure(AUDIO_FORMAT_44100_HZ);
    assertThat(processor.isActive()).isTrue();
  }

  @Test
  public void queueEndOfStream_calledTwice_onlyProducesOutputOnceUntilFlush() throws Exception {
    sonicAudioProcessor.setPitch(0.3f);
    sonicAudioProcessor.configure(AUDIO_FORMAT_44100_HZ);
    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    ByteBuffer silentFrame = createByteBuffer(new short[] {0, 0});
    sonicAudioProcessor.queueInput(silentFrame);
    sonicAudioProcessor.queueEndOfStream();
    assertThat(sonicAudioProcessor.getOutput().hasRemaining()).isTrue();
    assertThat(sonicAudioProcessor.isEnded()).isTrue();

    sonicAudioProcessor.queueEndOfStream();

    assertThat(sonicAudioProcessor.getOutput().remaining()).isEqualTo(0);
    assertThat(sonicAudioProcessor.isEnded()).isTrue();

    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    assertThat(sonicAudioProcessor.isEnded()).isFalse();
    silentFrame.rewind();
    sonicAudioProcessor.queueInput(silentFrame);
    sonicAudioProcessor.queueEndOfStream();
    assertThat(sonicAudioProcessor.getOutput().hasRemaining()).isTrue();
    assertThat(sonicAudioProcessor.isEnded()).isTrue();
  }

  @Test
  public void queueEndOfStream_withOutputFrameCountUnderflow_setsIsEndedToTrue() throws Exception {
    sonicAudioProcessor.setSpeed(0.95f);
    sonicAudioProcessor.configure(AUDIO_FORMAT_48000_HZ);
    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);

    // Multiply by channel count.
    sonicAudioProcessor.queueInput(
        getPeriodicSamplesBuffer(/* sampleCount= */ 1700 * 2, /* period= */ 192 * 2));
    // Drain output, so that pending output frame count is 0.
    assertThat(sonicAudioProcessor.getOutput().hasRemaining()).isTrue();
    sonicAudioProcessor.queueEndOfStream();

    assertThat(sonicAudioProcessor.isEnded()).isTrue();
  }

  @Test
  public void flush_afterTransitionFromActiveToInactiveAndBackToActive_releasesBufferAndProcesses()
      throws Exception {
    sonicAudioProcessor.setSpeed(1.5f);
    sonicAudioProcessor.configure(AUDIO_FORMAT_48000_HZ);
    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    sonicAudioProcessor.queueInput(
        getPeriodicSamplesBuffer(/* sampleCount= */ 3400 * 2, /* period= */ 192 * 2));
    int firstOutputCapacity = sonicAudioProcessor.getOutput().capacity();
    assertThat(firstOutputCapacity).isGreaterThan(0);

    sonicAudioProcessor.setSpeed(1f);
    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    assertThat(sonicAudioProcessor.isActive()).isFalse();
    assertThat(sonicAudioProcessor.getProcessedInputBytes()).isEqualTo(0);
    sonicAudioProcessor.setSpeed(1.5f);
    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    sonicAudioProcessor.queueInput(
        getPeriodicSamplesBuffer(/* sampleCount= */ 1700 * 2, /* period= */ 192 * 2));
    sonicAudioProcessor.queueEndOfStream();
    ByteBuffer secondOutput = sonicAudioProcessor.getOutput();

    assertThat(sonicAudioProcessor.isActive()).isTrue();
    assertThat(secondOutput.hasRemaining()).isTrue();
    assertThat(secondOutput.capacity()).isLessThan(firstOutputCapacity);
    assertThat(sonicAudioProcessor.isEnded()).isTrue();
  }

  @Test
  public void flush_withUnchangedParameters_producesIdenticalOutput() throws Exception {
    sonicAudioProcessor.setSpeed(1.5f);
    sonicAudioProcessor.configure(AUDIO_FORMAT_48000_HZ);
    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    sonicAudioProcessor.queueInput(
        getPeriodicSamplesBuffer(/* sampleCount= */ 1700 * 2, /* period= */ 192 * 2));
    sonicAudioProcessor.queueEndOfStream();
    ByteBuffer firstOutput = sonicAudioProcessor.getOutput();
    byte[] firstOutputBytes = new byte[firstOutput.remaining()];
    firstOutput.get(firstOutputBytes);

    sonicAudioProcessor.flush(StreamMetadata.DEFAULT);
    sonicAudioProcessor.queueInput(
        getPeriodicSamplesBuffer(/* sampleCount= */ 1700 * 2, /* period= */ 192 * 2));
    sonicAudioProcessor.queueEndOfStream();
    ByteBuffer secondOutput = sonicAudioProcessor.getOutput();
    byte[] secondOutputBytes = new byte[secondOutput.remaining()];
    secondOutput.get(secondOutputBytes);

    assertThat(secondOutputBytes).isNotEmpty();
    assertThat(secondOutputBytes).isEqualTo(firstOutputBytes);
    assertThat(sonicAudioProcessor.isEnded()).isTrue();
  }

  @Test
  public void configure_withNonSupportedEncodings_throwsUnhandledFormatException() {
    assertThrows(
        UnhandledAudioFormatException.class,
        () ->
            sonicAudioProcessor.configure(
                new AudioFormat(
                    /* sampleRate= */ 44100,
                    /* channelCount= */ 2,
                    /* encoding= */ C.ENCODING_PCM_8BIT)));

    assertThrows(
        UnhandledAudioFormatException.class,
        () ->
            sonicAudioProcessor.configure(
                new AudioFormat(
                    /* sampleRate= */ 44100,
                    /* channelCount= */ 2,
                    /* encoding= */ C.ENCODING_PCM_24BIT)));

    assertThrows(
        UnhandledAudioFormatException.class,
        () ->
            sonicAudioProcessor.configure(
                new AudioFormat(
                    /* sampleRate= */ 44100,
                    /* channelCount= */ 2,
                    /* encoding= */ C.ENCODING_PCM_32BIT)));
  }
}
