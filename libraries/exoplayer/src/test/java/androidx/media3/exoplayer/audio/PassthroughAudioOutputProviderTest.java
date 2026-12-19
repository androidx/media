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

import static androidx.media3.exoplayer.audio.AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig;
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatSupport;
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig;
import androidx.media3.test.utils.FakeClock;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowAudioTrack;

/** Unit tests for {@link PassthroughAudioOutputProvider}. */
@RunWith(AndroidJUnit4.class)
public final class PassthroughAudioOutputProviderTest {

  private static final Format TRUEHD_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
          .setChannelCount(8)
          .setSampleRate(48_000)
          .build();

  private static final Format PCM_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_RAW)
          .setPcmEncoding(C.ENCODING_PCM_16BIT)
          .setChannelCount(2)
          .setSampleRate(48_000)
          .build();

  private Context context;
  private AudioManager audioManager;
  private PassthroughAudioOutputProvider provider;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    shadowOf(audioManager).setOutputDevices(ImmutableList.of());
    ShadowAudioTrack.addAllowedNonPcmEncoding(AudioFormat.ENCODING_IEC61937);
    provider = new PassthroughAudioOutputProvider(context);
  }

  @Test
  public void getFormatSupport_pcm_isDelegated() {
    assertThat(provider.getFormatSupport(new FormatConfig.Builder(PCM_FORMAT).build()).supportLevel)
        .isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getOutputConfigAndAudioOutput_pcm_isDelegated() throws Exception {
    OutputConfig outputConfig =
        provider.getOutputConfig(new FormatConfig.Builder(PCM_FORMAT).build());
    AudioOutput audioOutput = provider.getAudioOutput(outputConfig);

    assertThat(outputConfig.encoding).isEqualTo(C.ENCODING_PCM_16BIT);
    assertThat(outputConfig.channelMask).isNotEqualTo(TrueHdMatAudioOutput.CHANNEL_MASK_IEC61937);
    assertThat(audioOutput).isInstanceOf(AudioTrackAudioOutput.class);
    audioOutput.release();
  }

  @Test
  public void getFormatSupport_trueHdWithoutDeviceSupport_isNotSupportedDirectly() {
    assertThat(
            provider.getFormatSupport(new FormatConfig.Builder(TRUEHD_FORMAT).build()).supportLevel)
        .isNotEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_trueHdWithoutDeviceSupport_isDelegated() {
    AudioOutputProvider delegate = new AudioTrackAudioOutputProvider.Builder(context).build();
    FormatConfig formatConfig = new FormatConfig.Builder(TRUEHD_FORMAT).build();

    assertThat(provider.getFormatSupport(formatConfig).supportLevel)
        .isEqualTo(delegate.getFormatSupport(formatConfig).supportLevel);
  }

  @Test
  public void getFormatSupport_deviceWithTrueHdAndIec61937Encodings_isSupportedDirectly() {
    addOutputDevice(AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.ENCODING_IEC61937);

    FormatSupport formatSupport =
        provider.getFormatSupport(new FormatConfig.Builder(TRUEHD_FORMAT).build());

    assertThat(formatSupport.supportLevel).isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
    assertThat(formatSupport.isFormatSupportedForOffload).isFalse();
  }

  @Test
  public void getFormatSupport_deviceWithTrueHdEncodingOnly_isNotSupportedDirectly() {
    addOutputDevice(AudioFormat.ENCODING_DOLBY_TRUEHD);

    assertThat(
            provider.getFormatSupport(new FormatConfig.Builder(TRUEHD_FORMAT).build()).supportLevel)
        .isNotEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_deviceWithIec61937EncodingOnly_isNotSupportedDirectly() {
    addOutputDevice(AudioFormat.ENCODING_IEC61937);

    assertThat(
            provider.getFormatSupport(new FormatConfig.Builder(TRUEHD_FORMAT).build()).supportLevel)
        .isNotEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_deviceWithOtherEncodingsOnly_isNotSupportedDirectly() {
    addOutputDevice(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_E_AC3);

    assertThat(
            provider.getFormatSupport(new FormatConfig.Builder(TRUEHD_FORMAT).build()).supportLevel)
        .isNotEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_separateDevicesWithTrueHdAndIec61937_isNotSupportedDirectly() {
    setOutputDevices(
        createOutputDevice(AudioFormat.ENCODING_DOLBY_TRUEHD),
        createOutputDevice(AudioFormat.ENCODING_IEC61937));

    assertThat(
            provider.getFormatSupport(new FormatConfig.Builder(TRUEHD_FORMAT).build()).supportLevel)
        .isNotEqualTo(FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void getFormatSupport_multipleDevicesWithOneSupportingBoth_isSupportedDirectly() {
    setOutputDevices(
        createOutputDevice(AudioFormat.ENCODING_DOLBY_TRUEHD),
        createOutputDevice(AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.ENCODING_IEC61937));

    FormatSupport formatSupport =
        provider.getFormatSupport(new FormatConfig.Builder(TRUEHD_FORMAT).build());

    assertThat(formatSupport.supportLevel).isEqualTo(FORMAT_SUPPORTED_DIRECTLY);
    assertThat(formatSupport.isFormatSupportedForOffload).isFalse();
  }

  @Test
  public void getOutputConfig_trueHd_returnsIec61937Config() throws Exception {
    addDeviceSupport();
    FormatConfig formatConfig =
        new FormatConfig.Builder(TRUEHD_FORMAT)
            .setAudioSessionId(42)
            .setEnablePlaybackParameters(true)
            .setEnableOffload(true)
            .build();

    OutputConfig outputConfig = provider.getOutputConfig(formatConfig);

    assertThat(outputConfig.encoding).isEqualTo(C.ENCODING_DOLBY_TRUEHD);
    assertThat(outputConfig.sampleRate).isEqualTo(48_000);
    assertThat(outputConfig.channelMask).isEqualTo(TrueHdMatAudioOutput.CHANNEL_MASK_IEC61937);
    assertThat(outputConfig.bufferSize).isEqualTo(12 * TrueHdMatAudioOutput.IEC_61937_MAT_SIZE);
    assertThat(outputConfig.audioSessionId).isEqualTo(42);
    assertThat(outputConfig.isTunneling).isFalse();
    assertThat(outputConfig.isOffload).isFalse();
    assertThat(outputConfig.usePlaybackParameters).isFalse();
  }

  @Test
  public void getOutputConfig_trueHdWithPreferredBufferSize_usesPreferredBufferSize()
      throws Exception {
    addDeviceSupport();
    FormatConfig formatConfig =
        new FormatConfig.Builder(TRUEHD_FORMAT).setPreferredBufferSize(500_000).build();

    assertThat(provider.getOutputConfig(formatConfig).bufferSize).isEqualTo(500_000);
  }

  @Test
  public void getOutputConfig_trueHdWithTunneling_returnsTunnelingConfig() throws Exception {
    addDeviceSupport();
    FormatConfig formatConfig =
        new FormatConfig.Builder(TRUEHD_FORMAT)
            .setEnableTunneling(true)
            .setAudioSessionId(42)
            .build();

    OutputConfig outputConfig = provider.getOutputConfig(formatConfig);

    assertThat(outputConfig.isTunneling).isTrue();
    assertThat(outputConfig.audioSessionId).isEqualTo(42);
  }

  @Test
  public void getOutputConfig_trueHdWithoutDeviceSupport_doesNotUseIec61937ChannelMask() {
    OutputConfig outputConfig;
    try {
      outputConfig = provider.getOutputConfig(new FormatConfig.Builder(TRUEHD_FORMAT).build());
    } catch (AudioOutputProvider.ConfigurationException e) {
      // The delegate may reject TrueHD altogether, which is also fine.
      return;
    }

    assertThat(outputConfig.channelMask).isNotEqualTo(TrueHdMatAudioOutput.CHANNEL_MASK_IEC61937);
  }

  @Test
  public void getAudioOutput_trueHd_returnsTrueHdMatAudioOutput() throws Exception {
    addDeviceSupport();
    OutputConfig outputConfig =
        provider.getOutputConfig(new FormatConfig.Builder(TRUEHD_FORMAT).build());

    AudioOutput audioOutput = provider.getAudioOutput(outputConfig);

    assertThat(audioOutput).isInstanceOf(TrueHdMatAudioOutput.class);
    assertThat(audioOutput.getSampleRate()).isEqualTo(48_000);
    audioOutput.release();
  }

  @Test
  public void getAudioOutput_trueHdWithTunneling_returnsTrueHdMatAudioOutput() throws Exception {
    addDeviceSupport();
    OutputConfig outputConfig =
        provider.getOutputConfig(
            new FormatConfig.Builder(TRUEHD_FORMAT)
                .setEnableTunneling(true)
                .setAudioSessionId(42)
                .build());

    AudioOutput audioOutput = provider.getAudioOutput(outputConfig);

    assertThat(audioOutput).isInstanceOf(TrueHdMatAudioOutput.class);
    assertThat(audioOutput.getAudioSessionId()).isEqualTo(42);
    audioOutput.release();
  }

  @Test
  public void getAudioOutput_trueHdWithoutIec61937ChannelMask_isDelegated() throws Exception {
    AudioOutputProvider delegate = mock(AudioOutputProvider.class);
    AudioOutput delegatedOutput = mock(AudioOutput.class);
    OutputConfig config =
        new OutputConfig.Builder()
            .setEncoding(C.ENCODING_DOLBY_TRUEHD)
            .setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND)
            .build();
    when(delegate.getAudioOutput(config)).thenReturn(delegatedOutput);
    PassthroughAudioOutputProvider providerWithDelegate =
        new PassthroughAudioOutputProvider(context, delegate);

    AudioOutput audioOutput = providerWithDelegate.getAudioOutput(config);

    assertThat(audioOutput).isSameInstanceAs(delegatedOutput);
    verify(delegate).getAudioOutput(config);
  }

  @Test
  public void setClock_delegatesToWrappedProvider() {
    AudioOutputProvider delegate = mock(AudioOutputProvider.class);
    PassthroughAudioOutputProvider providerWithDelegate =
        new PassthroughAudioOutputProvider(context, delegate);
    FakeClock clock = new FakeClock(/* initialTimeMs= */ 0);

    providerWithDelegate.setClock(clock);

    verify(delegate).setClock(clock);
  }

  @Test
  public void getIec61937Header_returnsExpectedHeaderBytes() {
    byte[] header =
        PassthroughAudioOutputProvider.getIec61937Header(
            TrueHdMatAudioOutput.TYPE_TRUEHD, (short) MatPacket.MAT_PACKET_SIZE);

    assertThat(header)
        .isEqualTo(
            new byte[] {
              (byte) 0xF8, 0x72, 0x4E, 0x1F, 0x00, 0x16, (byte) 0xEF, (byte) 0xF0
            });
  }

  @Test
  public void getIecSampleRate_returnsExpectedSampleRate() {
    assertThat(PassthroughAudioOutputProvider.getIecSampleRate(48_000)).isEqualTo(192_000);
    assertThat(PassthroughAudioOutputProvider.getIecSampleRate(96_000)).isEqualTo(192_000);
    assertThat(PassthroughAudioOutputProvider.getIecSampleRate(192_000)).isEqualTo(192_000);
    assertThat(PassthroughAudioOutputProvider.getIecSampleRate(44_100)).isEqualTo(176_400);
    assertThat(PassthroughAudioOutputProvider.getIecSampleRate(88_200)).isEqualTo(176_400);
    assertThat(PassthroughAudioOutputProvider.getIecSampleRate(176_400)).isEqualTo(176_400);
  }

  /** Makes TrueHD IEC 61937 passthrough supported on the current output device. */
  private void addDeviceSupport() {
    addOutputDevice(AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.ENCODING_IEC61937);
  }

  /** Adds an HDMI output device whose {@link AudioDeviceInfo#getEncodings()} returns encodings. */
  private void addOutputDevice(int... encodings) {
    setOutputDevices(createOutputDevice(encodings));
  }

  private void setOutputDevices(AudioDeviceInfo... devices) {
    shadowOf(audioManager).setOutputDevices(ImmutableList.copyOf(devices));
  }

  private static AudioDeviceInfo createOutputDevice(int... encodings) {
    AudioDeviceInfo device = mock(AudioDeviceInfo.class);
    when(device.getType()).thenReturn(AudioDeviceInfo.TYPE_HDMI);
    when(device.isSink()).thenReturn(true);
    when(device.getEncodings()).thenReturn(encodings);
    return device;
  }
}
