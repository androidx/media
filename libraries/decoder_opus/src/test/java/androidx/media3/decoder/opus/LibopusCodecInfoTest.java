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

import static androidx.media3.exoplayer.DecoderReuseEvaluation.DISCARD_REASON_REUSE_NOT_IMPLEMENTED;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_NO;
import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link LibopusCodecInfo}. */
@RunWith(AndroidJUnit4.class)
public final class LibopusCodecInfoTest {

  private static final Format OPUS_FORMAT = createOpusFormatBuilder().build();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private Context context;
  private LibopusCodecInfo codecInfo;

  @Before
  public void setUp() {
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    context = ApplicationProvider.getApplicationContext();
    codecInfo = new LibopusCodecInfo();
  }

  @After
  public void tearDown() {
    OpusLibrary.resetForTesting();
  }

  @Test
  public void constructor_createsInstanceWithExpectedProperties() {
    LibopusCodecInfo result = new LibopusCodecInfo();

    assertThat(result.name).isEqualTo(LibopusCodecInfo.NAME);
    assertThat(result.mimeType).isEqualTo(MimeTypes.AUDIO_OPUS);
    assertThat(result.codecMimeType).isEqualTo(MimeTypes.AUDIO_OPUS);
    assertThat(result.hardwareAccelerated).isFalse();
    assertThat(result.softwareOnly).isTrue();
    assertThat(result.vendor).isFalse();
    assertThat(result.adaptive).isFalse();
    assertThat(result.tunneling).isFalse();
    assertThat(result.secure).isFalse();
    assertThat(result.detachedSurfaceSupported).isFalse();
    assertThat(result.isSeamlessAdaptationSupported(OPUS_FORMAT)).isFalse();
    assertThat(result.needsVorbisToAndroidChannelMappingWorkaround()).isTrue();
  }

  @Test
  public void getExtensionDecoderInfos_forAudioOpusWhenLibraryAvailable_returnsLibopusCodecInfo() {
    OpusLibrary.setAvailableForTesting(true);

    List<MediaCodecInfo> decoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            MimeTypes.AUDIO_OPUS,
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ false);

    assertThat(decoders).hasSize(1);
    assertThat(decoders.get(0)).isInstanceOf(LibopusCodecInfo.class);
    assertThat(decoders.get(0).name).isEqualTo(LibopusCodecInfo.NAME);
  }

  @Test
  public void getExtensionDecoderInfos_withUpperCaseOpusMimeType_returnsLibopusCodecInfo() {
    OpusLibrary.setAvailableForTesting(true);

    List<MediaCodecInfo> decoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            "AUDIO/OPUS",
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ false);

    assertThat(decoders).hasSize(1);
    assertThat(decoders.get(0)).isInstanceOf(LibopusCodecInfo.class);
  }

  @Test
  public void getExtensionDecoderInfos_forAudioOpusWhenLibraryNotAvailable_returnsEmpty() {
    OpusLibrary.setAvailableForTesting(false);

    List<MediaCodecInfo> decoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            MimeTypes.AUDIO_OPUS,
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ false);

    assertThat(decoders).isEmpty();
  }

  @Test
  public void getExtensionDecoderInfos_availabilityChanges_reflectsLiveLibraryAvailability() {
    OpusLibrary.setAvailableForTesting(false);
    List<MediaCodecInfo> unavailableDecoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            MimeTypes.AUDIO_OPUS,
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ false);
    OpusLibrary.setAvailableForTesting(true);

    List<MediaCodecInfo> availableDecoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            MimeTypes.AUDIO_OPUS,
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ false);

    assertThat(unavailableDecoders).isEmpty();
    assertThat(availableDecoders).hasSize(1);
    assertThat(availableDecoders.get(0)).isInstanceOf(LibopusCodecInfo.class);
  }

  @Test
  public void isFormatSupported_withOpus_returnsTrue() {
    Format opusCodecFormat = createOpusFormatBuilder().setCodecs("opus").build();

    boolean isSupported = codecInfo.isFormatSupported(context, OPUS_FORMAT);
    boolean isOpusCodecSupported = codecInfo.isFormatSupported(context, opusCodecFormat);

    assertThat(isSupported).isTrue();
    assertThat(isOpusCodecSupported).isTrue();
  }

  @Test
  public void isFormatSupported_withEncryptedOpus_returnsFalse() {
    Format cryptoTypeFormat =
        createOpusFormatBuilder().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build();
    DrmInitData drmInitData =
        new DrmInitData(
            new DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.AUDIO_OPUS, new byte[] {1}));
    Format drmInitDataFormat = createOpusFormatBuilder().setDrmInitData(drmInitData).build();

    boolean isCryptoTypeSupported = codecInfo.isFormatSupported(context, cryptoTypeFormat);
    boolean isDrmInitDataSupported = codecInfo.isFormatSupported(context, drmInitDataFormat);

    assertThat(isCryptoTypeSupported).isFalse();
    assertThat(isDrmInitDataSupported).isFalse();
  }

  @Test
  public void isFormatSupported_withNonOpus_returnsFalse() {
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
    Format mismatchedCodecFormat = createOpusFormatBuilder().setCodecs("mp4a.40.2").build();

    boolean isSupported = codecInfo.isFormatSupported(context, format);
    boolean isMismatchedCodecSupported =
        codecInfo.isFormatSupported(context, mismatchedCodecFormat);

    assertThat(isSupported).isFalse();
    assertThat(isMismatchedCodecSupported).isFalse();
  }

  @Test
  public void isAudioSampleRateSupported_variousRates_returnsExpectedSupport() {
    boolean supported48000Hz = codecInfo.isAudioSampleRateSupported(/* sampleRate= */ 48_000);
    boolean supported44100Hz = codecInfo.isAudioSampleRateSupported(/* sampleRate= */ 44_100);
    boolean supported16000Hz = codecInfo.isAudioSampleRateSupported(/* sampleRate= */ 16_000);
    boolean supported8000Hz = codecInfo.isAudioSampleRateSupported(/* sampleRate= */ 8_000);
    boolean zeroSupported = codecInfo.isAudioSampleRateSupported(/* sampleRate= */ 0);
    boolean negativeSupported = codecInfo.isAudioSampleRateSupported(/* sampleRate= */ -2);

    assertThat(supported48000Hz).isTrue();
    assertThat(supported44100Hz).isTrue();
    assertThat(supported16000Hz).isTrue();
    assertThat(supported8000Hz).isTrue();
    assertThat(zeroSupported).isFalse();
    assertThat(negativeSupported).isFalse();
  }

  @Test
  public void isAudioChannelCountSupported_withBoundaryValues_returnsExpectedSupport() {
    boolean zeroSupported = codecInfo.isAudioChannelCountSupported(/* channelCount= */ 0);
    boolean oneSupported = codecInfo.isAudioChannelCountSupported(/* channelCount= */ 1);
    boolean eightSupported = codecInfo.isAudioChannelCountSupported(/* channelCount= */ 8);
    boolean maxSupported = codecInfo.isAudioChannelCountSupported(/* channelCount= */ 255);
    boolean aboveMaxSupported = codecInfo.isAudioChannelCountSupported(/* channelCount= */ 256);

    assertThat(zeroSupported).isFalse();
    assertThat(oneSupported).isTrue();
    assertThat(eightSupported).isTrue();
    assertThat(maxSupported).isTrue();
    assertThat(aboveMaxSupported).isFalse();
  }

  @Test
  public void isFormatSupported_withSampleRates_returnsExpectedSupport() {
    Format rate48kHzFormat = createOpusFormatBuilder().setSampleRate(48_000).build();
    Format rate16kHzFormat = createOpusFormatBuilder().setSampleRate(16_000).build();
    Format rate44100HzFormat = createOpusFormatBuilder().setSampleRate(44_100).build();
    Format zeroSampleRateFormat = createOpusFormatBuilder().setSampleRate(0).build();
    Format negativeSampleRateFormat = createOpusFormatBuilder().setSampleRate(-2).build();

    boolean rate48kHzSupported = codecInfo.isFormatSupported(context, rate48kHzFormat);
    boolean rate16kHzSupported = codecInfo.isFormatSupported(context, rate16kHzFormat);
    boolean rate44100HzSupported = codecInfo.isFormatSupported(context, rate44100HzFormat);
    boolean zeroSampleRateSupported = codecInfo.isFormatSupported(context, zeroSampleRateFormat);
    boolean negativeSampleRateSupported =
        codecInfo.isFormatSupported(context, negativeSampleRateFormat);

    assertThat(rate48kHzSupported).isTrue();
    assertThat(rate16kHzSupported).isTrue();
    assertThat(rate44100HzSupported).isTrue();
    assertThat(zeroSampleRateSupported).isFalse();
    assertThat(negativeSampleRateSupported).isFalse();
  }

  @Test
  public void isFormatSupported_withChannelCountBoundaries_returnsExpectedSupport() {
    Format zeroChannelsFormat = createOpusFormatBuilder().setChannelCount(0).build();
    Format maxChannelsFormat = createOpusFormatBuilder().setChannelCount(255).build();
    Format aboveMaxChannelsFormat = createOpusFormatBuilder().setChannelCount(256).build();

    boolean zeroChannelsSupported = codecInfo.isFormatSupported(context, zeroChannelsFormat);
    boolean maxChannelsSupported = codecInfo.isFormatSupported(context, maxChannelsFormat);
    boolean aboveMaxChannelsSupported =
        codecInfo.isFormatSupported(context, aboveMaxChannelsFormat);

    assertThat(zeroChannelsSupported).isFalse();
    assertThat(maxChannelsSupported).isTrue();
    assertThat(aboveMaxChannelsSupported).isFalse();
  }

  @Test
  public void isFormatSupported_withInitializationData_prefersHeaderChannelCountOverFormat() {
    byte[] twoChannelHeader = new byte[19];
    twoChannelHeader[9] = 2;
    byte[] maxChannelHeader = new byte[19];
    maxChannelHeader[9] = (byte) 255;
    byte[] zeroChannelHeader = new byte[19];
    zeroChannelHeader[9] = 0;
    Format validHeaderFormat =
        createOpusFormatBuilder().setInitializationData(ImmutableList.of(twoChannelHeader)).build();
    Format maxChannelHeaderFormat =
        createOpusFormatBuilder().setInitializationData(ImmutableList.of(maxChannelHeader)).build();
    Format zeroChannelHeaderWithContainerStereoFormat =
        createOpusFormatBuilder()
            .setChannelCount(2)
            .setInitializationData(ImmutableList.of(zeroChannelHeader))
            .build();

    boolean validHeaderSupported = codecInfo.isFormatSupported(context, validHeaderFormat);
    boolean maxChannelHeaderSupported =
        codecInfo.isFormatSupported(context, maxChannelHeaderFormat);
    boolean zeroChannelHeaderSupported =
        codecInfo.isFormatSupported(context, zeroChannelHeaderWithContainerStereoFormat);

    assertThat(validHeaderSupported).isTrue();
    assertThat(maxChannelHeaderSupported).isTrue();
    assertThat(zeroChannelHeaderSupported).isFalse();
  }

  @Test
  public void isFormatSupported_shortInitializationData_fallsBackToFormatChannelCount() {
    byte[] shortHeader = new byte[18];
    Format supportedFormat =
        createOpusFormatBuilder()
            .setChannelCount(2)
            .setInitializationData(ImmutableList.of(shortHeader))
            .build();
    Format unsupportedFormat =
        createOpusFormatBuilder()
            .setChannelCount(256)
            .setInitializationData(ImmutableList.of(shortHeader))
            .build();

    boolean supported = codecInfo.isFormatSupported(context, supportedFormat);
    boolean unsupported = codecInfo.isFormatSupported(context, unsupportedFormat);

    assertThat(supported).isTrue();
    assertThat(unsupported).isFalse();
  }

  @Test
  public void canReuseCodec_withOpusFormats_returnsReuseNoWithReuseNotImplemented() {
    DecoderReuseEvaluation evaluation = codecInfo.canReuseCodec(OPUS_FORMAT, OPUS_FORMAT);

    assertThat(evaluation.result).isEqualTo(REUSE_RESULT_NO);
    assertThat(evaluation.discardReasons).isEqualTo(DISCARD_REASON_REUSE_NOT_IMPLEMENTED);
  }

  @Test
  public void getExtensionDecoderInfos_withOpusForSecureOrTunneling_returnsEmptyList() {
    OpusLibrary.setAvailableForTesting(true);

    List<MediaCodecInfo> secureDecoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            MimeTypes.AUDIO_OPUS,
            /* requiresSecureDecoder= */ true,
            /* requiresTunnelingDecoder= */ false);
    List<MediaCodecInfo> tunnelingDecoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            MimeTypes.AUDIO_OPUS,
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ true);

    assertThat(secureDecoders).isEmpty();
    assertThat(tunnelingDecoders).isEmpty();
  }

  @Test
  public void getExtensionDecoderInfos_whenUnifiedFlagDisabled_returnsEmptyList() {
    Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER);
    OpusLibrary.setAvailableForTesting(true);

    List<MediaCodecInfo> decoders =
        MediaCodecUtil.getExtensionDecoderInfos(
            MimeTypes.AUDIO_OPUS,
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ false);

    assertThat(decoders).isEmpty();
  }

  private static Format.Builder createOpusFormatBuilder() {
    return new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS);
  }
}
