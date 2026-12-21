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

import static android.media.AudioFormat.CHANNEL_OUT_STEREO;
import static androidx.media3.exoplayer.audio.AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY;
import static androidx.media3.exoplayer.audio.AudioOutputProvider.FORMAT_UNSUPPORTED;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.audio.AudioOutputProvider.ConfigurationException;
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig;
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowAudioTrack;
import org.robolectric.shadows.ShadowSystemProperties;

/** Unit tests for {@link AudioTrackAudioOutputProvider}. */
@RunWith(AndroidJUnit4.class)
public class AudioTrackAudioOutputProviderTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private Context context;
  private AudioTrackAudioOutputProvider audioOutputProvider;
  private AudioManager audioManager;

  private static final AudioAttributes TEST_ATTRIBUTES =
      new AudioAttributes.Builder()
          .setUsage(C.USAGE_MEDIA)
          .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
          .build();
  private static final Format PCM_48_KHZ_STEREO_16_BIT_FORMAT =
      Util.getPcmFormat(C.ENCODING_PCM_16BIT, /* channels= */ 2, /* sampleRate= */ 48_000);
  // 48,000 Hz * 2 channels * 2 bytes/sample = 192,000 bytes/s.
  private static final int PCM_DEFAULT_BUFFER_SIZE_BYTES = 96_000; // 0.5 s.
  private static final int PCM_OFFLOAD_BUFFER_SIZE_BYTES = 9_600_000; // 50 s.

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    audioOutputProvider = new AudioTrackAudioOutputProvider.Builder(context).build();
  }

  @Test
  public void hasAudibleOutput_returnsTrue() {
    assertThat(audioOutputProvider.hasAudibleOutput()).isTrue();
  }

  @Test
  public void getFormatSupport_pcm16Bit_isSupportedDirectly() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();

    FormatConfig config =
        new FormatConfig.Builder(format).setAudioAttributes(TEST_ATTRIBUTES).build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_pcm8BitWithHighResolutionPcmOutputDisabled_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_8BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(false)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Test
  public void getFormatSupport_pcm8BitWithHighResolutionPcmOutputEnabled_isSupportedDirectly() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_8BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_pcm24BitWithHighResolutionPcmOutputDisabled_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(false)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Config(minSdk = 31)
  @Test
  public void getFormatSupport_pcm24BitWithHighResolutionPcmOutputEnabled_isSupportedDirectly() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Config(maxSdk = 30)
  @Test
  public void
      getFormatSupport_pcm24BitWithHighResolutionPcmOutputEnabledBeforeIntroduced_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Test
  public void getFormatSupport_pcm24BitBigEndianWithHighResolutionPcmOutputEnabled_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_24BIT_BIG_ENDIAN)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Test
  public void getFormatSupport_pcm32BitWithHighResolutionPcmOutputDisabled_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_32BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(false)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Config(minSdk = 31)
  @Test
  public void getFormatSupport_pcm32BitWithHighResolutionPcmOutputEnabled_isSupportedDirectly() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_32BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Config(maxSdk = 30)
  @Test
  public void
      getFormatSupport_pcm32BitWithHighResolutionPcmOutputEnabledBeforeIntroduced_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_32BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Test
  public void getFormatSupport_pcm32BitBigEndianWithHighResolutionPcmOutputEnabled_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_32BIT_BIG_ENDIAN)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Test
  public void getFormatSupport_floatPcmWithHighResolutionPcmOutputDisabled_isUnsupported() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(false)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_UNSUPPORTED);
  }

  @Test
  public void getFormatSupport_floatPcmWithHighResolutionPcmOutputEnabled_isSupportedDirectly() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThat(audioOutputProvider.getFormatSupport(config).supportLevel)
        .isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void configure_throwsConfigurationException_withInvalidInput() {
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableHighResolutionPcmOutput(true)
            .build();

    assertThrows(ConfigurationException.class, () -> audioOutputProvider.getOutputConfig(config));
  }

  @Test
  public void audioCapabilitiesChange_callsListener() throws Exception {
    AudioCapabilitiesListener listener = new AudioCapabilitiesListener();
    audioOutputProvider.addListener(listener);
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format).setAudioAttributes(TEST_ATTRIBUTES).build();
    // This initializes and registers AudioCapabilitiesReceiver
    AudioOutputProvider.FormatSupport unused = audioOutputProvider.getFormatSupport(config);
    // Active AudioOutput needed to register for capabilities changes.
    AudioOutput unusedOutput =
        audioOutputProvider.getAudioOutput(
            new OutputConfig.Builder()
                .setEncoding(C.ENCODING_PCM_16BIT)
                .setSampleRate(44100)
                .setChannelMask(CHANNEL_OUT_STEREO)
                .setBufferSize(1024)
                .build());

    setOutputDevices(AudioDeviceInfo.TYPE_HDMI);
    configureHdmiConnection(
        /* maxChannelCount= */ 6,
        /* encodings...= */ AudioFormat.ENCODING_AC3,
        AudioFormat.ENCODING_DTS,
        AudioFormat.ENCODING_E_AC3);

    AudioDeviceInfo hdmiDevice =
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_HDMI).build();
    ShadowAudioTrack.setRoutedDevice(hdmiDevice);

    runMainLooperUntil(() -> listener.hasFormatChanged);
  }

  @SuppressWarnings("deprecation") // Testing that it uses the deprecated AudioTrackProvider.
  @Test
  public void getAudioOutput_withAudioTrackProvider_usesProvider() throws Exception {
    AtomicBoolean audioTrackProviderCalled = new AtomicBoolean();
    @SuppressLint("WrongConstant") // Converting Media3 constant to AudioTrack constant
    DefaultAudioSink.AudioTrackProvider audioTrackProvider =
        (audioTrackConfig, audioAttributes, audioSessionId, context) -> {
          audioTrackProviderCalled.set(true);
          return new AudioTrack.Builder()
              .setAudioAttributes(audioAttributes.getPlatformAudioAttributes())
              .setAudioFormat(
                  new AudioFormat.Builder()
                      .setEncoding(audioTrackConfig.encoding)
                      .setSampleRate(audioTrackConfig.sampleRate)
                      .setChannelMask(audioTrackConfig.channelConfig)
                      .build())
              .setBufferSizeInBytes(audioTrackConfig.bufferSize)
              .build();
        };
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(context)
            .setAudioTrackProvider(audioTrackProvider)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format).setAudioAttributes(TEST_ATTRIBUTES).build();

    AudioOutput unusedOutput =
        audioOutputProvider.getAudioOutput(audioOutputProvider.getOutputConfig(config));

    assertThat(audioTrackProviderCalled.get()).isTrue();
  }

  @SuppressWarnings("deprecation") // Testing AudioTrack buffer reuse via deprecated provider.
  @Test
  public void getAudioOutput_consecutiveOutputs_reusesVolumeRampBuffer() throws Exception {
    List<AudioTrack> createdTracks = new ArrayList<>();
    @SuppressLint("WrongConstant") // Converting Media3 constant to AudioTrack constant
    DefaultAudioSink.AudioTrackProvider audioTrackProvider =
        (audioTrackConfig, audioAttributes, audioSessionId, context) -> {
          AudioTrack audioTrack =
              spy(
                  new AudioTrack.Builder()
                      .setAudioAttributes(audioAttributes.getPlatformAudioAttributes())
                      .setAudioFormat(
                          new AudioFormat.Builder()
                              .setEncoding(audioTrackConfig.encoding)
                              .setSampleRate(audioTrackConfig.sampleRate)
                              .setChannelMask(audioTrackConfig.channelConfig)
                              .build())
                      .setBufferSizeInBytes(audioTrackConfig.bufferSize)
                      .build());
          createdTracks.add(audioTrack);
          return audioTrack;
        };
    AudioTrackAudioOutputProvider provider =
        new AudioTrackAudioOutputProvider.Builder(context)
            .setAudioTrackProvider(audioTrackProvider)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format).setAudioAttributes(TEST_ATTRIBUTES).build();
    OutputConfig outputConfig = provider.getOutputConfig(config);
    int sampleBytes10Ms = 441 * 4;
    ByteBuffer firstInput =
        ByteBuffer.allocateDirect(sampleBytes10Ms).order(ByteOrder.nativeOrder());
    ByteBuffer secondInput =
        ByteBuffer.allocateDirect(sampleBytes10Ms).order(ByteOrder.nativeOrder());

    AudioOutput firstOutput = provider.getAudioOutput(outputConfig);
    firstOutput.play();
    boolean wroteFirst =
        firstOutput.write(firstInput, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    firstOutput.release();
    AudioOutput secondOutput = provider.getAudioOutput(outputConfig);
    secondOutput.play();
    boolean wroteSecond =
        secondOutput.write(
            secondInput, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    secondOutput.release();
    runMainLooperUntil(() -> !provider.hasPendingReleases());

    ArgumentCaptor<ByteBuffer> firstBufferCaptor = ArgumentCaptor.forClass(ByteBuffer.class);
    ArgumentCaptor<ByteBuffer> secondBufferCaptor = ArgumentCaptor.forClass(ByteBuffer.class);
    assertThat(wroteFirst).isTrue();
    assertThat(wroteSecond).isTrue();
    assertThat(createdTracks).hasSize(2);
    verify(createdTracks.get(0))
        .write(firstBufferCaptor.capture(), anyInt(), eq(AudioTrack.WRITE_NON_BLOCKING));
    verify(createdTracks.get(1))
        .write(secondBufferCaptor.capture(), anyInt(), eq(AudioTrack.WRITE_NON_BLOCKING));
    assertThat(secondBufferCaptor.getValue()).isSameInstanceAs(firstBufferCaptor.getValue());
  }

  @Test
  public void release_clearsVolumeRampBuffer() throws Exception {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format).setAudioAttributes(TEST_ATTRIBUTES).build();
    AudioOutput audioOutput =
        audioOutputProvider.getAudioOutput(audioOutputProvider.getOutputConfig(config));
    audioOutput.play();
    ByteBuffer inputBuffer = ByteBuffer.allocateDirect(441 * 4).order(ByteOrder.nativeOrder());
    boolean wroteAll =
        audioOutput.write(
            inputBuffer, /* encodedAccessUnitCount= */ 1, /* presentationTimeUs= */ 0);
    assertThat(wroteAll).isTrue();
    audioOutput.release();
    runMainLooperUntil(() -> !audioOutputProvider.hasPendingReleases());
    assertThat(audioOutputProvider.volumeRampBuffer.getBuffer())
        .isNotSameInstanceAs(AudioProcessor.EMPTY_BUFFER);

    audioOutputProvider.release();

    assertThat(audioOutputProvider.volumeRampBuffer.getBuffer())
        .isSameInstanceAs(AudioProcessor.EMPTY_BUFFER);
  }

  // Adding the permission to the test AndroidManifest.xml doesn't work to appease lint. The
  // deprecated sendStickyBroadcast is needed to simulate the sticky HDMI audio plug broadcast.
  @SuppressWarnings({"deprecation", "StickyBroadcast", "MissingPermission"})
  private void configureHdmiConnection(int maxChannelCount, int... encodings) {
    Intent intent = new Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG);
    intent.putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 1);
    intent.putExtra(AudioManager.EXTRA_ENCODINGS, encodings);
    intent.putExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, maxChannelCount);
    ApplicationProvider.getApplicationContext().sendStickyBroadcast(intent);
  }

  /**
   * Sets all the available output devices and uses the first as the default routed device for the
   * given {@link AudioAttributes}
   */
  private void setOutputDevices(int... types) {
    ImmutableList.Builder<AudioDeviceInfo> audioDeviceInfos = ImmutableList.builder();
    for (int type : types) {
      audioDeviceInfos.add(AudioDeviceInfoBuilder.newBuilder().setType(type).build());
    }
    shadowOf(audioManager).setOutputDevices(audioDeviceInfos.build());
  }

  @Test
  @Config(minSdk = 29)
  public void getOutputConfig_heAacOffloadAndExplicitAacDisabled_forcesImplicitSignaling()
      throws Exception {
    ShadowSystemProperties.override("persist.audio.compressed_offload_implicit_aac", "true");
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setSampleRate(48000)
            .setChannelCount(2)
            .setCodecs("mp4a.40.5")
            .build();
    DefaultAudioSink.AudioOffloadSupportProvider offloadSupportProvider =
        (f, attributes) ->
            new AudioOffloadSupport.Builder()
                .setIsFormatSupported(true)
                .setIsGaplessSupported(false)
                .setIsSpeedChangeSupported(false)
                .build();
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(context)
            .setAudioOffloadSupportProvider(offloadSupportProvider)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableOffload(true)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isTrue();
    assertThat(outputConfig.encoding).isEqualTo(C.ENCODING_AAC_LC);
    assertThat(outputConfig.sampleRate).isEqualTo(24000);
    assertThat(outputConfig.channelMask).isEqualTo(CHANNEL_OUT_STEREO);
  }

  @Test
  @Config(minSdk = 29)
  public void getOutputConfig_heAacV2OffloadAndExplicitAacDisabled_forcesImplicitSignalingAndMono()
      throws Exception {
    ShadowSystemProperties.override("persist.audio.compressed_offload_implicit_aac", "true");
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setSampleRate(48000)
            .setChannelCount(2)
            .setCodecs("mp4a.40.29")
            .build();
    DefaultAudioSink.AudioOffloadSupportProvider offloadSupportProvider =
        (f, attributes) ->
            new AudioOffloadSupport.Builder()
                .setIsFormatSupported(true)
                .setIsGaplessSupported(false)
                .setIsSpeedChangeSupported(false)
                .build();
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(context)
            .setAudioOffloadSupportProvider(offloadSupportProvider)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableOffload(true)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isTrue();
    assertThat(outputConfig.encoding).isEqualTo(C.ENCODING_AAC_LC);
    assertThat(outputConfig.sampleRate).isEqualTo(24000);
    assertThat(outputConfig.channelMask).isEqualTo(AudioFormat.CHANNEL_OUT_MONO);
  }

  @Ignore("TODO: b/519514605 - Enable when SDK 38 is supported by Robolectric")
  @Test
  @Config(minSdk = 38)
  public void getOutputConfig_heAacOffloadAndExplicitAacEnabled_usesExplicitSignaling()
      throws Exception {
    ShadowSystemProperties.override("persist.audio.compressed_offload_implicit_aac", "false");
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setSampleRate(48000)
            .setChannelCount(2)
            .setCodecs("mp4a.40.5")
            .build();
    DefaultAudioSink.AudioOffloadSupportProvider offloadSupportProvider =
        (f, attributes) ->
            new AudioOffloadSupport.Builder()
                .setIsFormatSupported(true)
                .setIsGaplessSupported(false)
                .setIsSpeedChangeSupported(false)
                .build();
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(context)
            .setAudioOffloadSupportProvider(offloadSupportProvider)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableOffload(true)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isTrue();
    assertThat(outputConfig.encoding).isEqualTo(C.ENCODING_AAC_HE_V1);
    assertThat(outputConfig.sampleRate).isEqualTo(48000);
  }

  @Test
  @Config(minSdk = 37)
  public void getOutputConfig_spatializedMultichannelPcmWithOriginalMimeType_setsOriginalMimeType()
      throws Exception {
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(6)
            .setSampleRate(48000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setOriginalMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.originalMimeType).isEqualTo(MimeTypes.AUDIO_E_AC3_JOC);
  }

  @Test
  @Config(minSdk = 37) // Codec provenance (originalMimeType) requires API 37+.
  public void getOutputConfig_pcmOffloadWithOriginalMimeType_setsOriginalMimeType()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    DefaultAudioSink.AudioOffloadSupportProvider offloadSupportProvider =
        (f, attributes) -> new AudioOffloadSupport.Builder().setIsFormatSupported(true).build();
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .setAudioOffloadSupportProvider(offloadSupportProvider)
            .build();
    Format format =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, /* channels= */ 6, /* sampleRate= */ 48_000);
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setEnableOffload(true)
            .setOriginalMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isTrue();
    assertThat(outputConfig.originalMimeType).isEqualTo(MimeTypes.AUDIO_E_AC3_JOC);
  }

  @Test
  @Config(minSdk = 37)
  public void getAudioOutput_withOriginalMimeType_setsCodecProvenanceOnAudioTrack()
      throws Exception {
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(6)
            .setSampleRate(48000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    OutputConfig outputConfig =
        audioOutputProvider.getOutputConfig(
            new FormatConfig.Builder(format)
                .setAudioAttributes(TEST_ATTRIBUTES)
                .setOriginalMimeType(MimeTypes.AUDIO_E_AC3_JOC)
                .build());

    AudioTrackAudioOutput audioOutput = audioOutputProvider.getAudioOutput(outputConfig);

    assertThat(audioOutput.getAudioTrack().getCodecProvenance())
        .isEqualTo(MimeTypes.AUDIO_E_AC3_JOC);
  }

  @Test
  @Config(minSdk = 37)
  public void getOutputConfig_rawPcmOriginalMimeType_doesNotSetOriginalMimeType() throws Exception {
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(6)
            .setSampleRate(48000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setOriginalMimeType(MimeTypes.AUDIO_RAW)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.originalMimeType).isNull();
  }

  @Test
  @Config(minSdk = 37)
  public void getOutputConfig_stereoPcmWithSpatializerActive_doesNotSetOriginalMimeType()
      throws Exception {
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(48000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setOriginalMimeType(MimeTypes.AUDIO_AAC)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.originalMimeType).isNull();
  }

  @Test
  @Config(minSdk = 37)
  public void getOutputConfig_contentAlreadySpatialized_doesNotSetOriginalMimeType()
      throws Exception {
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(6)
            .setSampleRate(48000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    AudioAttributes preSpatializedAttributes =
        TEST_ATTRIBUTES.buildUpon().setIsContentSpatialized(true).build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(preSpatializedAttributes)
            .setOriginalMimeType(MimeTypes.AUDIO_IAMF)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.originalMimeType).isNull();
  }

  @Test
  @Config(minSdk = 37)
  public void getOutputConfig_spatializationBehaviorNever_doesNotSetOriginalMimeType()
      throws Exception {
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(6)
            .setSampleRate(48000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    AudioAttributes neverSpatializeAttributes =
        TEST_ATTRIBUTES
            .buildUpon()
            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(neverSpatializeAttributes)
            .setOriginalMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.originalMimeType).isNull();
  }

  @Test
  @Config(maxSdk = 36)
  public void getOutputConfig_beforeApi37_doesNotSetOriginalMimeType() throws Exception {
    AudioCapabilities audioCapabilities =
        AudioCapabilities.getCapabilities(
            context,
            TEST_ATTRIBUTES,
            /* routedDevice= */ null,
            /* spatializerChannelMasks= */ ImmutableList.of(AudioFormat.CHANNEL_OUT_5POINT1));
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(/* context= */ null)
            .setAudioCapabilities(audioCapabilities)
            .build();
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(6)
            .setSampleRate(48000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FormatConfig config =
        new FormatConfig.Builder(format)
            .setAudioAttributes(TEST_ATTRIBUTES)
            .setOriginalMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.originalMimeType).isNull();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getOutputConfig_pcmOffloadFlagEnabledAndSupported_enablesPcmOffload()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    audioOutputProvider =
        createProviderWithOffloadSupport((f, attributes) ->
            new AudioOffloadSupport.Builder()
                .setIsFormatSupported(true)
                .setIsGaplessSupported(true)
                .build());
    FormatConfig config = createPcmFormatConfig(/* enableOffload= */ true);

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isTrue();
    assertThat(outputConfig.encoding).isEqualTo(C.ENCODING_PCM_16BIT);
    assertThat(outputConfig.sampleRate).isEqualTo(48000);
    assertThat(outputConfig.channelMask).isEqualTo(CHANNEL_OUT_STEREO);
    assertThat(outputConfig.bufferSize).isEqualTo(PCM_OFFLOAD_BUFFER_SIZE_BYTES);
    assertThat(outputConfig.usePlaybackParameters).isFalse();
    assertThat(outputConfig.useOffloadGapless).isFalse();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getOutputConfig_pcmOffloadFlagDisabled_disablesOffload() throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    AtomicBoolean offloadSupportQueried = new AtomicBoolean();
    audioOutputProvider =
        createProviderWithOffloadSupport((f, attributes) -> {
          offloadSupportQueried.set(true);
          return new AudioOffloadSupport.Builder().setIsFormatSupported(true).build();
        });
    FormatConfig config = createPcmFormatConfig(/* enableOffload= */ true);

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isFalse();
    assertThat(outputConfig.bufferSize).isEqualTo(PCM_DEFAULT_BUFFER_SIZE_BYTES);
    assertThat(offloadSupportQueried.get()).isFalse();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getOutputConfig_pcmOffloadNotRequested_disablesOffload() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    AtomicBoolean offloadSupportQueried = new AtomicBoolean();
    audioOutputProvider =
        createProviderWithOffloadSupport((f, attributes) -> {
          offloadSupportQueried.set(true);
          return new AudioOffloadSupport.Builder().setIsFormatSupported(true).build();
        });
    FormatConfig config = createPcmFormatConfig(/* enableOffload= */ false);

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isFalse();
    assertThat(outputConfig.bufferSize).isEqualTo(PCM_DEFAULT_BUFFER_SIZE_BYTES);
    assertThat(offloadSupportQueried.get()).isFalse();
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getOutputConfig_pcmOffloadFlagEnabledButUnsupported_disablesOffload()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    audioOutputProvider =
        createProviderWithOffloadSupport(
            (f, attributes) -> AudioOffloadSupport.DEFAULT_UNSUPPORTED);
    FormatConfig config = createPcmFormatConfig(/* enableOffload= */ true);

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isFalse();
    assertThat(outputConfig.bufferSize).isEqualTo(PCM_DEFAULT_BUFFER_SIZE_BYTES);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getOutputConfig_pcmOffloadCustomBufferProvider_usesDefault() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    DefaultAudioSink.AudioTrackBufferSizeProvider customBufferSizeProvider =
        (minBufferSizeInBytes,
            encoding,
            outputMode,
            pcmFrameSize,
            sampleRate,
            bitrate,
            maxAudioTrackPlaybackSpeed) -> {
          throw new IllegalArgumentException("Unexpected output mode: " + outputMode);
        };
    audioOutputProvider =
        new AudioTrackAudioOutputProvider.Builder(context)
            .setAudioOffloadSupportProvider((f, attributes) ->
                new AudioOffloadSupport.Builder().setIsFormatSupported(true).build())
            .setAudioTrackBufferSizeProvider(customBufferSizeProvider)
            .build();
    FormatConfig config = createPcmFormatConfig(/* enableOffload= */ true);

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isTrue();
    assertThat(outputConfig.bufferSize).isEqualTo(PCM_OFFLOAD_BUFFER_SIZE_BYTES);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getOutputConfig_pcmOffload_ignoresEnablePlaybackParameters() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    audioOutputProvider =
        createProviderWithOffloadSupport((f, attributes) ->
            new AudioOffloadSupport.Builder().setIsFormatSupported(true).build());
    FormatConfig config =
        createPcmFormatConfig(/* enableOffload= */ true)
            .buildUpon()
            .setEnablePlaybackParameters(true)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isTrue();
    assertThat(outputConfig.usePlaybackParameters).isFalse();
    assertThat(outputConfig.bufferSize).isEqualTo(PCM_OFFLOAD_BUFFER_SIZE_BYTES);
  }

  @Test
  @Config(minSdk = 29) // Audio offload is only supported on API 29+.
  public void getOutputConfig_pcmOffloadUnsupported_preservesPlaybackParameters() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD);
    audioOutputProvider =
        createProviderWithOffloadSupport(
            (f, attributes) -> AudioOffloadSupport.DEFAULT_UNSUPPORTED);
    FormatConfig config =
        createPcmFormatConfig(/* enableOffload= */ true)
            .buildUpon()
            .setEnablePlaybackParameters(true)
            .build();

    OutputConfig outputConfig = audioOutputProvider.getOutputConfig(config);

    assertThat(outputConfig.isOffload).isFalse();
    assertThat(outputConfig.usePlaybackParameters).isTrue();
    // Scaled by DefaultAudioSink.MAX_PLAYBACK_SPEED (8x) when audio output playback params apply.
    assertThat(outputConfig.bufferSize).isEqualTo(PCM_DEFAULT_BUFFER_SIZE_BYTES * 8);
  }

  private AudioTrackAudioOutputProvider createProviderWithOffloadSupport(
      DefaultAudioSink.AudioOffloadSupportProvider offloadSupportProvider) {
    return new AudioTrackAudioOutputProvider.Builder(context)
        .setAudioOffloadSupportProvider(offloadSupportProvider)
        .build();
  }

  private static FormatConfig createPcmFormatConfig(boolean enableOffload) {
    return new FormatConfig.Builder(PCM_48_KHZ_STEREO_16_BIT_FORMAT)
        .setAudioAttributes(TEST_ATTRIBUTES)
        .setEnableOffload(enableOffload)
        .build();
  }

  private static final class AudioCapabilitiesListener implements AudioOutputProvider.Listener {
    private boolean hasFormatChanged = false;

    @Override
    public void onFormatSupportChanged() {
      this.hasFormatChanged = true;
    }
  }
}
