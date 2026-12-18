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
package androidx.media3.transformer;

import static android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51;
import static android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionLevelUhd60;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvavSe;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtb;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheSt;
import static android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheStn;
import static android.media.MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51;
import static android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10;
import static androidx.media3.exoplayer.mediacodec.MediaCodecUtil.createCodecProfileLevel;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AVC;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_HEVC;
import static androidx.media3.transformer.DefaultDecoderFactory.KEY_EXYNOS_COMPRESSED_COLOR_FORMAT;
import static androidx.media3.transformer.ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CodecInfo;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.MediaCodecInfoBuilder;
import org.robolectric.shadows.ShadowMediaCodec;
import org.robolectric.shadows.ShadowSystemProperties;

/** Unit tests for {@link DefaultDecoderFactory}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class DefaultDecoderFactoryTest {

  private static final CodecInfo CODEC_INFO_DOLBY_VISION =
      new CodecInfo(
          /* codecName= */ "test.dolby.decoder",
          MimeTypes.VIDEO_DOLBY_VISION,
          ImmutableList.of(
              createCodecProfileLevel(DolbyVisionProfileDvheDtb, DolbyVisionLevelUhd60),
              createCodecProfileLevel(DolbyVisionProfileDvheSt, DolbyVisionLevelUhd60),
              createCodecProfileLevel(DolbyVisionProfileDvheStn, DolbyVisionLevelUhd60),
              createCodecProfileLevel(DolbyVisionProfileDvavSe, DolbyVisionLevelUhd60)),
          ImmutableList.of(CodecCapabilities.COLOR_FormatYUV420Flexible));

  private static final CodecInfo CODEC_INFO_HEVC_MAIN10 =
      new CodecInfo(
          /* codecName= */ "test.hevc.main10.decoder",
          MimeTypes.VIDEO_H265,
          ImmutableList.of(createCodecProfileLevel(HEVCProfileMain10, HEVCMainTierLevel51)),
          ImmutableList.of(CodecCapabilities.COLOR_FormatYUV420Flexible));

  private static final CodecInfo CODEC_INFO_AVC_HIGH =
      new CodecInfo(
          /* codecName= */ "test.avc.high.decoder",
          MimeTypes.VIDEO_H264,
          ImmutableList.of(createCodecProfileLevel(AVCProfileHigh, AVCLevel51)),
          ImmutableList.of(CodecCapabilities.COLOR_FormatYUV420Flexible));

  private static final CodecInfo CODEC_INFO_EXYNOS_AVC =
      new CodecInfo(
          /* codecName= */ "c2.exynos.h264.decoder",
          CODEC_INFO_AVC.mimeType,
          CODEC_INFO_AVC.profileLevels,
          CODEC_INFO_AVC.colorFormats);

  private static final Format DOLBY_VISION_PROFILE_8_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
          .setCodecs("dvhe.08.09")
          .setWidth(1_920)
          .setHeight(1_080)
          .setColorInfo(new ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_HLG).build())
          .build();

  private static final Format DOLBY_VISION_PROFILE_7_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
          .setCodecs("dvhe.07.06")
          .setWidth(1_920)
          .setHeight(1_080)
          .setColorInfo(
              new ColorInfo.Builder()
                  .setColorSpace(C.COLOR_SPACE_BT2020)
                  .setColorRange(C.COLOR_RANGE_LIMITED)
                  .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                  .build())
          .build();

  private static final Format DOLBY_VISION_PROFILE_9_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
          .setCodecs("dvav.09.04")
          .setWidth(1_920)
          .setHeight(1_080)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Rule
  public final ShadowMediaCodecConfig shadowMediaCodecConfig =
      ShadowMediaCodecConfig.withCodecs(
          /* decoders= */ ImmutableList.of(CODEC_INFO_AVC), /* encoders= */ ImmutableList.of());

  private final Context context = getApplicationContext();
  private SurfaceTexture surfaceTexture;
  private Surface surface;
  private @Nullable DefaultCodec codec;

  @Before
  public void setUp() {
    surfaceTexture = new SurfaceTexture(/* texName= */ 0);
    surface = new Surface(surfaceTexture);
  }

  @After
  public void tearDown() {
    if (codec != null) {
      codec.release();
    }
    surface.release();
    surfaceTexture.release();
    ShadowSystemProperties.reset();
  }

  @Test
  public void createForVideoDecoding_withDolbyVisionProfile20_throws() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvh1.20.01")
            .setWidth(1_920)
            .setHeight(1_080)
            .build();
    DefaultDecoderFactory decoderFactory = new DefaultDecoderFactory.Builder(context).build();

    ExportException exception =
        assertThrows(
            ExportException.class,
            () ->
                decoderFactory.createForVideoDecoding(
                    format, surface, /* requestSdrToneMapping= */ false, /* logSessionId= */ null));

    assertThat(exception.errorCode).isEqualTo(ERROR_CODE_DECODING_FORMAT_UNSUPPORTED);
  }

  @Test
  public void createForVideoDecoding_withDolbyVisionNullCodecs_throws() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setWidth(1_920)
            .setHeight(1_080)
            .build();
    DefaultDecoderFactory decoderFactory = new DefaultDecoderFactory.Builder(context).build();

    ExportException exception =
        assertThrows(
            ExportException.class,
            () ->
                decoderFactory.createForVideoDecoding(
                    format, surface, /* requestSdrToneMapping= */ false, /* logSessionId= */ null));

    assertThat(exception.errorCode).isEqualTo(ERROR_CODE_DECODING_FORMAT_UNSUPPORTED);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withDolbyVisionProfile8AndHardwareHevcMain10Decoder_prefersHevcDecoder(
          @TestParameter boolean requestSdrToneMapping) throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_HEVC_MAIN10);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160),
            createHardwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_8_FORMAT, requestSdrToneMapping);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H265);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, Format.NO_VALUE))
        .isEqualTo(requestSdrToneMapping ? MediaFormat.COLOR_TRANSFER_SDR_VIDEO : Format.NO_VALUE);
  }

  @Test
  @Config(minSdk = 31)
  public void createForVideoDecoding_withDolbyVisionProfile8AndFlagDisabled_usesDolbyVisionDecoder(
      @TestParameter boolean requestSdrToneMapping) throws Exception {
    Flags.disableFlag(Flags.FLAG_PREFER_DOLBY_VISION_BASE_LAYER_DECODER_IN_TRANSFORMER);
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_HEVC_MAIN10);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160),
            createHardwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_8_FORMAT, requestSdrToneMapping);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST))
        .isEqualTo(
            requestSdrToneMapping
                ? MediaFormat.COLOR_TRANSFER_SDR_VIDEO
                : MediaFormat.COLOR_TRANSFER_HLG);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withDolbyVisionProfile9AndHardwareAvcHighDecoder_prefersAvcDecoder()
          throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_AVC_HIGH);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 1_920, 1_080),
            createHardwareVideoDecoderInfo(CODEC_INFO_AVC_HIGH, 1_920, 1_080));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_9_FORMAT, /* requestSdrToneMapping= */ false);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, Format.NO_VALUE))
        .isEqualTo(Format.NO_VALUE);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withDolbyVisionProfile7AndHardwareHevcMain10Decoder_usesDolbyVisionDecoder()
          throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_HEVC_MAIN10);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160),
            createHardwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_7_FORMAT, /* requestSdrToneMapping= */ false);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST))
        .isEqualTo(MediaFormat.COLOR_TRANSFER_HLG);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withDolbyVisionProfile7AndNoDolbyVisionDecoder_fallsBackToHevcDecoder()
          throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_HEVC_MAIN10);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_7_FORMAT, /* requestSdrToneMapping= */ false);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H265);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, Format.NO_VALUE))
        .isEqualTo(Format.NO_VALUE);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withDolbyVisionProfile8AndSoftwareOnlyHevcDecoder_prefersHardwareDolbyVisionDecoder()
          throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_HEVC_MAIN10);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160),
            createSoftwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_8_FORMAT, /* requestSdrToneMapping= */ false);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST))
        .isEqualTo(MediaFormat.COLOR_TRANSFER_HLG);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withDolbyVisionProfile8AndOnlySoftwareHevcDecoder_fallsBackToSoftwareHevcDecoder()
          throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_HEVC_MAIN10);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createSoftwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_8_FORMAT, /* requestSdrToneMapping= */ false);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H265);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, Format.NO_VALUE))
        .isEqualTo(Format.NO_VALUE);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withBackwardCompatibleDolbyVisionAndOnly8BitHevcDecoder_usesDolbyVisionDecoder()
          throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_HEVC);
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160),
            createHardwareVideoDecoderInfo(CODEC_INFO_HEVC, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_8_FORMAT, /* requestSdrToneMapping= */ false);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST))
        .isEqualTo(MediaFormat.COLOR_TRANSFER_HLG);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withDecoderFallbackAndFailingHevcDecoder_fallsBackToDolbyVisionDecoder()
          throws Exception {
    shadowMediaCodecConfig.addCodec(
        CODEC_INFO_HEVC_MAIN10,
        /* isEncoder= */ false,
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 0,
            /* outputBufferSize= */ 0,
            new ShadowMediaCodec.CodecConfig.Codec() {
              @Override
              public void process(ByteBuffer in, ByteBuffer out) {}

              @Override
              public void onConfigured(
                  MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
                throw new IllegalArgumentException();
              }
            }));
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION);
    List<ExportException> initExceptions = new ArrayList<>();
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            /* enableDecoderFallback= */ true,
            (codecName, exceptions) -> initExceptions.addAll(exceptions),
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160),
            createHardwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, DOLBY_VISION_PROFILE_8_FORMAT, /* requestSdrToneMapping= */ false);

    assertThat(initExceptions).hasSize(1);
    assertThat(initExceptions.get(0)).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST))
        .isEqualTo(MediaFormat.COLOR_TRANSFER_HLG);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_withNonBackwardCompatibleDolbyVision_setsExpectedColorTransferRequest(
          @TestParameter boolean requestSdrToneMapping) throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_HEVC_MAIN10);
    Format profile5Format =
        DOLBY_VISION_PROFILE_8_FORMAT.buildUpon().setCodecs("dvhe.05.09").build();
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160),
            createHardwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 3_840, 2_160));

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(decoderFactory, profile5Format, requestSdrToneMapping);

    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST))
        .isEqualTo(
            requestSdrToneMapping
                ? MediaFormat.COLOR_TRANSFER_SDR_VIDEO
                : MediaFormat.COLOR_TRANSFER_HLG);
  }

  @Test
  @Config(minSdk = 31)
  public void
      createForVideoDecoding_with4kDolbyVisionAnd1080pOnlyHevcDecoder_prefers4kDolbyVisionDecoder()
          throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_DOLBY_VISION, CODEC_INFO_HEVC_MAIN10);
    Format uhdDolbyVisionFormat =
        DOLBY_VISION_PROFILE_8_FORMAT.buildUpon().setWidth(3_840).setHeight(2_160).build();
    List<String> queriedMimeTypes = new ArrayList<>();
    DefaultDecoderFactory decoderFactory =
        new DefaultDecoderFactory.Builder(context)
            .setMediaCodecSelector((mimeType, secure, tunneling) -> {
              queriedMimeTypes.add(mimeType);
              return mimeType.equals(MimeTypes.VIDEO_DOLBY_VISION)
                  ? ImmutableList.of(
                      createHardwareVideoDecoderInfo(CODEC_INFO_DOLBY_VISION, 3_840, 2_160))
                  : ImmutableList.of(
                      createHardwareVideoDecoderInfo(CODEC_INFO_HEVC_MAIN10, 1_920, 1_080));
            })
            .build();

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, uhdDolbyVisionFormat, /* requestSdrToneMapping= */ false);

    assertThat(queriedMimeTypes)
        .containsExactly(MimeTypes.VIDEO_DOLBY_VISION, MimeTypes.VIDEO_H265);
    assertThat(mediaFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST))
        .isEqualTo(MediaFormat.COLOR_TRANSFER_HLG);
  }

  @Test
  public void createForVideoDecoding_yuv420888_setsFlexibleYuvColorFormat() throws Exception {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1920)
            .setHeight(1080)
            .setPixelFormat(ImageFormat.YUV_420_888)
            .build();
    DefaultDecoderFactory decoderFactory = new DefaultDecoderFactory.Builder(context).build();

    codec =
        decoderFactory.createForVideoDecoding(
            format, surface, /* requestSdrToneMapping= */ false, /* logSessionId= */ null);

    assertThat(codec.getConfigurationMediaFormat().getInteger(MediaFormat.KEY_COLOR_FORMAT))
        .isEqualTo(CodecCapabilities.COLOR_FormatYUV420Flexible);
  }

  @Test
  public void createForVideoDecoding_noPixelFormat_omitsColorFormat() throws Exception {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1920)
            .setHeight(1080)
            .build();
    DefaultDecoderFactory decoderFactory = new DefaultDecoderFactory.Builder(context).build();

    codec =
        decoderFactory.createForVideoDecoding(
            format, surface, /* requestSdrToneMapping= */ false, /* logSessionId= */ null);

    assertThat(codec.getConfigurationMediaFormat().containsKey(MediaFormat.KEY_COLOR_FORMAT))
        .isFalse();
  }

  @Test
  public void createForVideoDecoding_unsupportedPixelFormat_throwsIllegalArgumentException() {
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1_920)
            .setHeight(1_080)
            .setPixelFormat(ImageFormat.YV12)
            .build();
    DefaultDecoderFactory decoderFactory = new DefaultDecoderFactory.Builder(context).build();

    assertThrows(
        IllegalArgumentException.class,
        /* runnable= */ () ->
            decoderFactory.createForVideoDecoding(
                format, surface, /* requestSdrToneMapping= */ false, /* logSessionId= */ null));
  }

  @Test
  @Config(sdk = 36)
  public void createForVideoDecoding_exynosPrivatePreApi36Vendor_disablesSbwc(
      @TestParameter({"1080", "2160"}) int height,
      @TestParameter({"34", "202404"}) String vendorApiLevel)
      throws Exception {
    ShadowSystemProperties.override("ro.vendor.api_level", vendorApiLevel);

    MediaFormat mediaFormat = decodeWithCodec(CODEC_INFO_EXYNOS_AVC, height, ImageFormat.PRIVATE);

    assertThat(mediaFormat.getInteger(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT)).isEqualTo(0);
  }

  @Test
  @Config(sdk = 36)
  public void createForVideoDecoding_exynosPrivateApi36Vendor_keepsSbwc(
      @TestParameter({"202504", "0"}) String vendorApiLevel) throws Exception {
    ShadowSystemProperties.override("ro.vendor.api_level", vendorApiLevel);

    MediaFormat mediaFormat =
        decodeWithCodec(CODEC_INFO_EXYNOS_AVC, /* height= */ 1_080, ImageFormat.PRIVATE);

    assertThat(mediaFormat.containsKey(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT)).isFalse();
  }

  @Test
  @Config(sdk = 35)
  public void createForVideoDecoding_exynosPrivateUnsetVendorApiLevel_usesSdkInt()
      throws Exception {
    MediaFormat mediaFormat =
        decodeWithCodec(CODEC_INFO_EXYNOS_AVC, /* height= */ 1_080, ImageFormat.PRIVATE);

    assertThat(mediaFormat.getInteger(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT)).isEqualTo(0);
  }

  @Test
  public void createForVideoDecoding_exynosNoPixelFormat_keepsSbwc() throws Exception {
    MediaFormat mediaFormat =
        decodeWithCodec(CODEC_INFO_EXYNOS_AVC, /* height= */ 1_080, Format.NO_VALUE);

    assertThat(mediaFormat.containsKey(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT)).isFalse();
  }

  @Test
  public void createForVideoDecoding_nonExynosPrivate_keepsSbwc() throws Exception {
    MediaFormat mediaFormat =
        decodeWithCodec(CODEC_INFO_AVC, /* height= */ 1_080, ImageFormat.PRIVATE);

    assertThat(mediaFormat.containsKey(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT)).isFalse();
  }

  @Test
  @Config(sdk = 36)
  public void createForVideoDecoding_exynosFallbackToNonExynos_clearsSbwcKey() throws Exception {
    ShadowSystemProperties.override("ro.vendor.api_level", "34");
    shadowMediaCodecConfig.addCodec(
        CODEC_INFO_EXYNOS_AVC,
        /* isEncoder= */ false,
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 0,
            /* outputBufferSize= */ 0,
            new ShadowMediaCodec.CodecConfig.Codec() {
              @Override
              public void process(ByteBuffer in, ByteBuffer out) {}

              @Override
              public void onConfigured(
                  MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
                throw new IllegalArgumentException();
              }
            }));
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            /* enableDecoderFallback= */ true,
            /* listener= */ (codecName, exceptions) -> {},
            createHardwareVideoDecoderInfo(
                CODEC_INFO_EXYNOS_AVC, /* maxWidth= */ 1_920, /* maxHeight= */ 1_080),
            createHardwareVideoDecoderInfo(
                CODEC_INFO_AVC, /* maxWidth= */ 1_920, /* maxHeight= */ 1_080));
    Format format =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1_920)
            .setHeight(1_080)
            .setPixelFormat(ImageFormat.PRIVATE)
            .build();

    MediaFormat mediaFormat =
        decodeAndGetConfigurationMediaFormat(
            decoderFactory, format, /* requestSdrToneMapping= */ false);

    assertThat(mediaFormat.containsKey(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT)).isFalse();
  }

  private MediaFormat decodeWithCodec(CodecInfo codecInfo, int height, int pixelFormat)
      throws ExportException {
    if (codecInfo != CODEC_INFO_AVC) {
      shadowMediaCodecConfig.addDecoders(codecInfo);
    }
    DefaultDecoderFactory decoderFactory =
        createDecoderFactoryWithDecoders(
            createHardwareVideoDecoderInfo(
                codecInfo, /* maxWidth= */ 3_840, /* maxHeight= */ 2_160));
    Format format =
        new Format.Builder()
            .setSampleMimeType(codecInfo.mimeType)
            .setWidth(height * 16 / 9)
            .setHeight(height)
            .setPixelFormat(pixelFormat)
            .build();
    return decodeAndGetConfigurationMediaFormat(
        decoderFactory, format, /* requestSdrToneMapping= */ false);
  }

  private MediaFormat decodeAndGetConfigurationMediaFormat(
      DefaultDecoderFactory decoderFactory, Format format, boolean requestSdrToneMapping)
      throws ExportException {
    DefaultCodec decoder =
        decoderFactory.createForVideoDecoding(
            format, surface, requestSdrToneMapping, /* logSessionId= */ null);
    try {
      return decoder.getConfigurationMediaFormat();
    } finally {
      decoder.release();
    }
  }

  private DefaultDecoderFactory createDecoderFactoryWithDecoders(MediaCodecInfo... decoderInfos) {
    return createDecoderFactoryWithDecoders(
        /* enableDecoderFallback= */ false, (codecName, exceptions) -> {}, decoderInfos);
  }

  private DefaultDecoderFactory createDecoderFactoryWithDecoders(
      boolean enableDecoderFallback,
      DefaultDecoderFactory.Listener listener,
      MediaCodecInfo... decoderInfos) {
    ImmutableList<MediaCodecInfo> registeredDecoders = ImmutableList.copyOf(decoderInfos);
    return new DefaultDecoderFactory.Builder(context)
        .setEnableDecoderFallback(enableDecoderFallback)
        .setListener(listener)
        .setMediaCodecSelector((mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
          ImmutableList.Builder<MediaCodecInfo> matchingDecoders = ImmutableList.builder();
          for (int i = 0; i < registeredDecoders.size(); i++) {
            MediaCodecInfo decoderInfo = registeredDecoders.get(i);
            if (decoderInfo.mimeType.equals(mimeType)) {
              matchingDecoders.add(decoderInfo);
            }
          }
          return matchingDecoders.build();
        })
        .build();
  }

  private static MediaCodecInfo createHardwareVideoDecoderInfo(
      CodecInfo codecInfo, int maxWidth, int maxHeight) {
    return createVideoDecoderInfo(codecInfo, maxWidth, maxHeight, /* hardwareAccelerated= */ true);
  }

  private static MediaCodecInfo createSoftwareVideoDecoderInfo(
      CodecInfo codecInfo, int maxWidth, int maxHeight) {
    return createVideoDecoderInfo(codecInfo, maxWidth, maxHeight, /* hardwareAccelerated= */ false);
  }

  private static MediaCodecInfo createVideoDecoderInfo(
      CodecInfo codecInfo, int maxWidth, int maxHeight, boolean hardwareAccelerated) {
    CodecCapabilities capabilities =
        MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createVideoFormat(codecInfo.mimeType, maxWidth, maxHeight))
            .setProfileLevels(codecInfo.profileLevels.toArray(new CodecProfileLevel[0]))
            .setColorFormats(new int[] {CodecCapabilities.COLOR_FormatYUV420Flexible})
            .build();
    return MediaCodecInfo.newInstance(
        codecInfo.codecName,
        codecInfo.mimeType,
        /* codecMimeType= */ codecInfo.mimeType,
        capabilities,
        hardwareAccelerated,
        /* softwareOnly= */ !hardwareAccelerated,
        /* vendor= */ hardwareAccelerated);
  }
}
