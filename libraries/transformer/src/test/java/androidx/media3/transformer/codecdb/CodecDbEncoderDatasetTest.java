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
package androidx.media3.transformer.codecdb;

import static android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR;
import static android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.media.MediaCodecInfo.CodecProfileLevel;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.transformer.VideoEncoderSettings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link CodecDbEncoderDataset}. */
@RunWith(AndroidJUnit4.class)
public class CodecDbEncoderDatasetTest {

  private static final ColorInfo HDR_HLG_COLOR_INFO =
      new ColorInfo.Builder()
          .setColorSpace(C.COLOR_SPACE_BT2020)
          .setColorRange(C.COLOR_RANGE_LIMITED)
          .setColorTransfer(C.COLOR_TRANSFER_HLG)
          .build();

  private static final ColorInfo HDR_HLG_10BIT_COLOR_INFO =
      HDR_HLG_COLOR_INFO.buildUpon().setLumaBitdepth(10).setChromaBitdepth(10).build();

  private static final ColorInfo HDR_PQ_COLOR_INFO =
      new ColorInfo.Builder()
          .setColorSpace(C.COLOR_SPACE_BT2020)
          .setColorRange(C.COLOR_RANGE_LIMITED)
          .setColorTransfer(C.COLOR_TRANSFER_ST2084)
          .setLumaBitdepth(10)
          .setChromaBitdepth(10)
          .build();

  @Test
  public void findOptimalConfiguration_withNoBFrames_findsCorrectSettings() {
    ImmutableMap.Builder<VideoEncoderConfiguration, VideoEncoderQualityModel> configModels =
        ImmutableMap.builder();
    VideoEncoderConfiguration noBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(0)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        noBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -28438.088719117182,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 249.0,
                    /* minDistortion= */ 48.567283630371094),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -64292.67747459876,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 256.0,
                    /* minDistortion= */ 45.93724822998047),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149780.90500583098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 503.0,
                    /* minDistortion= */ 42.56543731689453),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -718448.9065150776,
                    /* b= */ 102.37698793558395,
                    /* minRateKbps= */ 5007.0,
                    /* minDistortion= */ 40.03440475463867))));

    VideoEncoderConfiguration oneBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(1)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        oneBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474494100195,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63487.683520828476,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149202.65970768215,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4985854008,
                    /* b= */ 101.68688833609218,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration twoBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(2)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        twoBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474370493732,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.102410446474,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -141404.24663191836,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4959058407,
                    /* b= */ 101.68688825097823,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration threeBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(3)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        threeBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474561910098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.10236343774,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149203.68220602974,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4128073071,
                    /* b= */ 101.68688658640522,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    CodecDbEncoderDataset dataset = createDataset(configModels.buildKeepingLast());
    assertThat(
            dataset.findOptimalConfiguration(
                VideoEncoderConstraintsPresets.forRealTimeCommunication(
                    /* width= */ 1920,
                    /* height= */ 1080,
                    /* frameRate= */ 30.0,
                    /* targetMaxBitrate= */ 5_991_000)))
        .isEqualTo(
            withResolutionAndBitrate(
                noBConfig,
                /* width= */ 1920,
                /* height= */ 1080,
                /* frameRate= */ 30.0,
                noBConfig
                    .videoEncoderSettings
                    .buildUpon()
                    .setiFrameIntervalSeconds(1.0f)
                    .setBitrateMode(BITRATE_MODE_CBR)
                    .build(),
                /* bitrate= */ 5_991_000));
  }

  @Test
  public void findOptimalConfiguration_withLimitedBFrames_findsCorrectSettings() {
    ImmutableMap.Builder<VideoEncoderConfiguration, VideoEncoderQualityModel> configModels =
        ImmutableMap.builder();
    VideoEncoderConfiguration noBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(0)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        noBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -28438.088719117182,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 249.0,
                    /* minDistortion= */ 48.567283630371094),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -64292.67747459876,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 256.0,
                    /* minDistortion= */ 45.93724822998047),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149780.90500583098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 503.0,
                    /* minDistortion= */ 42.56543731689453),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -718448.9065150776,
                    /* b= */ 102.37698793558395,
                    /* minRateKbps= */ 5007.0,
                    /* minDistortion= */ 40.03440475463867))));

    VideoEncoderConfiguration oneBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(1)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        oneBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474494100195,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63487.683520828476,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149202.65970768215,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4985854008,
                    /* b= */ 101.68688833609218,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration twoBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(2)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        twoBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474370493732,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.102410446474,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -141404.24663191836,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4959058407,
                    /* b= */ 101.68688825097823,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration threeBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(3)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        threeBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474561910098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.10236343774,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149203.68220602974,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4128073071,
                    /* b= */ 101.68688658640522,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    CodecDbEncoderDataset dataset = createDataset(configModels.buildKeepingLast());
    assertThat(
            dataset.findOptimalConfiguration(
                VideoEncoderConstraintsPresets.forEditing(
                        /* width= */ 1920, /* height= */ 1080, /* frameRate= */ 30.0)
                    .buildUpon()
                    .setTargetQuality(75)
                    .build()))
        .isEqualTo(
            withResolutionAndBitrate(
                twoBConfiguration,
                /* width= */ 1920,
                /* height= */ 1080,
                /* frameRate= */ 30.0,
                twoBConfiguration
                    .videoEncoderSettings
                    .buildUpon()
                    .setiFrameIntervalSeconds(1.0f)
                    .setBitrateMode(BITRATE_MODE_VBR)
                    .build(),
                /* bitrate= */ 5_657_000));
  }

  @Test
  public void findOptimalConfiguration_withBFrames_findsCorrectSettings() {
    ImmutableMap.Builder<VideoEncoderConfiguration, VideoEncoderQualityModel> configModels =
        ImmutableMap.builder();
    VideoEncoderConfiguration noBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(0)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        noBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -28438.088719117182,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 249.0,
                    /* minDistortion= */ 48.567283630371094),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -64292.67747459876,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 256.0,
                    /* minDistortion= */ 45.93724822998047),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149780.90500583098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 503.0,
                    /* minDistortion= */ 42.56543731689453),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -718448.9065150776,
                    /* b= */ 102.37698793558395,
                    /* minRateKbps= */ 5007.0,
                    /* minDistortion= */ 40.03440475463867))));

    VideoEncoderConfiguration oneBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(1)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        oneBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474494100195,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63487.683520828476,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149202.65970768215,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4985854008,
                    /* b= */ 101.68688833609218,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration twoBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(2)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        twoBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474370493732,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.102410446474,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -141404.24663191836,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4959058407,
                    /* b= */ 101.68688825097823,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration threeBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(3)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        threeBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474561910098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.10236343774,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149203.68220602974,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4128073071,
                    /* b= */ 101.68688658640522,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    CodecDbEncoderDataset dataset = createDataset(configModels.buildKeepingLast());

    assertThat(
            dataset.findOptimalConfiguration(
                VideoEncoderConstraintsPresets.forEditing(
                        /* width= */ 1920, /* height= */ 1080, /* frameRate= */ 30.0)
                    .buildUpon()
                    .setTargetQuality(75)
                    .build()))
        .isEqualTo(
            withResolutionAndBitrate(
                twoBConfiguration,
                /* width= */ 1920,
                /* height= */ 1080,
                /* frameRate= */ 30.0,
                twoBConfiguration
                    .videoEncoderSettings
                    .buildUpon()
                    .setiFrameIntervalSeconds(1.0f)
                    .setBitrateMode(BITRATE_MODE_VBR)
                    .build(),
                /* bitrate= */ 5_657_000));
  }

  @Test
  public void findOptimalConfiguration_withInterpolatedResolution_findsCorrectSettings() {
    ImmutableMap.Builder<VideoEncoderConfiguration, VideoEncoderQualityModel> configModels =
        ImmutableMap.builder();
    VideoEncoderConfiguration noBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(0)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        noBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -28438.088719117182,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 249.0,
                    /* minDistortion= */ 48.567283630371094),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -64292.67747459876,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 256.0,
                    /* minDistortion= */ 45.93724822998047),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149780.90500583098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 503.0,
                    /* minDistortion= */ 42.56543731689453),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -718448.9065150776,
                    /* b= */ 102.37698793558395,
                    /* minRateKbps= */ 5007.0,
                    /* minDistortion= */ 40.03440475463867))));

    VideoEncoderConfiguration oneBConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(1)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        oneBConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474494100195,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63487.683520828476,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149202.65970768215,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4985854008,
                    /* b= */ 101.68688833609218,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration twoBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(2)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        twoBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474370493732,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.102410446474,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -141404.24663191836,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4959058407,
                    /* b= */ 101.68688825097823,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    VideoEncoderConfiguration threeBConfiguration =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(3)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .setTemporalLayers(
                    /* numNonBidirectionalLayers= */ 1, /* numBidirectionalLayers= */ 2)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        threeBConfiguration,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                854 * 480 * 30,
                new PciRateDistortionModel(
                    /* a= */ -27603.474561910098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 250.0,
                    /* minDistortion= */ 46.361732482910156),
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -63483.10236343774,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 252.0,
                    /* minDistortion= */ 43.23570251464844),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149203.68220602974,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 504.0,
                    /* minDistortion= */ 39.62779998779297),
                3840 * 2160 * 30,
                new PciRateDistortionModel(
                    /* a= */ -682623.4128073071,
                    /* b= */ 101.68688658640522,
                    /* minRateKbps= */ 5000.0,
                    /* minDistortion= */ 40.48951721191406))));

    CodecDbEncoderDataset dataset = createDataset(configModels.buildKeepingLast());

    assertThat(
            dataset.findOptimalConfiguration(
                VideoEncoderConstraintsPresets.forEditing(
                        /* width= */ 954, /* height= */ 1920, /* frameRate= */ 30.0)
                    .buildUpon()
                    .setTargetQuality(Format.NO_VALUE)
                    .setMaxBitrate(4_000_000)
                    .build()))
        .isEqualTo(
            withResolutionAndBitrate(
                twoBConfiguration,
                /* width= */ 954,
                /* height= */ 1920,
                /* frameRate= */ 30.0,
                twoBConfiguration
                    .videoEncoderSettings
                    .buildUpon()
                    .setiFrameIntervalSeconds(1.0f)
                    .setBitrateMode(BITRATE_MODE_VBR)
                    .build(),
                /* bitrate= */ 4_000_000));
  }

  @Test
  public void findOptimalConfiguration_withHardConstraintViolated_returnsNull() {
    ImmutableMap.Builder<VideoEncoderConfiguration, VideoEncoderQualityModel> configModels =
        ImmutableMap.builder();
    VideoEncoderConfiguration hevcConfig =
        new VideoEncoderConfiguration(
            new VideoEncoderSettings.Builder()
                .setMaxBFrames(0)
                .setiFrameIntervalSeconds(1.0f)
                .setEncodingProfileLevel(/* encodingProfile= */ 1, /* encodingLevel= */ 65536)
                .build(),
            new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            /* isFallback= */ false);
    configModels.put(
        hevcConfig,
        new VideoEncoderQualityModel(
            ImmutableMap.of(
                1280 * 720 * 30,
                new PciRateDistortionModel(
                    /* a= */ -64292.67747459876,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 256.0,
                    /* minDistortion= */ 45.93724822998047),
                1920 * 1080 * 30,
                new PciRateDistortionModel(
                    /* a= */ -149780.90500583098,
                    /* b= */ 100.0,
                    /* minRateKbps= */ 503.0,
                    /* minDistortion= */ 42.56543731689453))));

    CodecDbEncoderDataset dataset = createDataset(configModels.buildKeepingLast());

    VideoEncoderConstraints editingConstraints =
        VideoEncoderConstraintsPresets.forEditing(
                /* width= */ 1920, /* height= */ 1080, /* frameRate= */ 30.0f)
            .buildUpon()
            // Request AVC, but we only have HEVC
            .setAllowedCodecs(C.VIDEO_CODEC_FLAG_H264)
            .setTargetQuality(80)
            .build();
    assertThat(dataset.findOptimalConfiguration(editingConstraints)).isNull();
  }

  @Test
  public void predictQualityFor_withoutBitrate_throwsIllegalArgumentException() {
    CodecDbEncoderDataset dataset = createDataset(ImmutableMap.of());
    VideoEncoderConfiguration configuration =
        new VideoEncoderConfiguration(
            VideoEncoderSettings.DEFAULT,
            new Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_H265)
                .setWidth(1920)
                .setHeight(1080)
                .setFrameRate(30.0f)
                .build(),
            /* isFallback= */ false);

    assertThrows(IllegalArgumentException.class, () -> dataset.predictQualityFor(configuration));
  }

  @Test
  public void findOptimalConfiguration_hlgOnSdrOnlyDataset_callsFallback() {
    VideoEncoderConfiguration fallbackConfig =
        new VideoEncoderConfiguration(
            VideoEncoderSettings.DEFAULT,
            create1080pHevcConfig(HDR_HLG_COLOR_INFO, /* bitrate= */ 8_000_000).format,
            /* isFallback= */ true);
    CodecDbEncoderDataset dataset =
        new CodecDbEncoderDataset(
            ImmutableMap.of(
                createHevcModel(/* colorInfo= */ null),
                createSimpleQualityModel(/* a720p= */ -60_000, /* a1080p= */ -140_000)),
            /* configFallbackProvider= */ constraints -> fallbackConfig,
            /* qualityFallbackProvider= */ configuration -> Double.NaN);

    VideoEncoderConfiguration result =
        dataset.findOptimalConfiguration(
            create1080pConstraints(HDR_HLG_COLOR_INFO, /* targetQuality= */ 80));

    assertThat(result).isEqualTo(fallbackConfig);
  }

  @Test
  public void findOptimalConfiguration_explicitOrPartialSdrColorInfo_matchesAndEchoesColorInfo() {
    CodecDbEncoderDataset dataset = createSdrOnlyDataset();
    ColorInfo fullRangeSdr =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT709)
            .setColorRange(C.COLOR_RANGE_FULL)
            .setColorTransfer(C.COLOR_TRANSFER_SDR)
            .setLumaBitdepth(8)
            .setChromaBitdepth(8)
            .build();
    ColorInfo partialUnsetTransferSdr =
        new ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT709).build();

    VideoEncoderConfiguration fullRangeResult =
        dataset.findOptimalConfiguration(
            create1080pConstraints(fullRangeSdr, /* targetQuality= */ 80));
    VideoEncoderConfiguration partialResult =
        dataset.findOptimalConfiguration(
            create1080pConstraints(partialUnsetTransferSdr, /* targetQuality= */ 80));

    assertThat(fullRangeResult).isNotNull();
    assertThat(fullRangeResult.isFallback).isFalse();
    assertThat(fullRangeResult.format.colorInfo).isEqualTo(fullRangeSdr);
    assertThat(partialResult).isNotNull();
    assertThat(partialResult.isFallback).isFalse();
    assertThat(partialResult.format.colorInfo).isEqualTo(partialUnsetTransferSdr);
  }

  @Test
  public void findOptimalConfiguration_sdrHlgAndPqModels_selectsMatchingTransfer() {
    // Give SDR the lowest bitrate so an incorrect filter would select it over HLG or PQ.
    CodecDbEncoderDataset dataset =
        createDataset(
            ImmutableMap.of(
                createHevcModel(CodecProfileLevel.HEVCProfileMain, /* colorInfo= */ null),
                createSimpleQualityModel(/* a720p= */ -50_000, /* a1080p= */ -100_000),
                createHevcModel(CodecProfileLevel.HEVCProfileMain10, HDR_HLG_10BIT_COLOR_INFO),
                createSimpleQualityModel(/* a720p= */ -80_000, /* a1080p= */ -160_000),
                createHevcModel(CodecProfileLevel.HEVCProfileMain10HDR10, HDR_PQ_COLOR_INFO),
                createSimpleQualityModel(/* a720p= */ -90_000, /* a1080p= */ -200_000)));
    ColorInfo pqWithStaticInfo =
        HDR_PQ_COLOR_INFO.buildUpon().setHdrStaticInfo(new byte[] {1, 2, 3}).build();

    VideoEncoderConfiguration hlgResult =
        dataset.findOptimalConfiguration(
            create1080pConstraints(HDR_HLG_COLOR_INFO, /* targetQuality= */ 80));
    VideoEncoderConfiguration pqResult =
        dataset.findOptimalConfiguration(
            create1080pConstraints(pqWithStaticInfo, /* targetQuality= */ 80));

    assertThat(hlgResult).isNotNull();
    assertThat(hlgResult.videoEncoderSettings.profile)
        .isEqualTo(CodecProfileLevel.HEVCProfileMain10);
    assertThat(hlgResult.format.averageBitrate).isEqualTo(8_000_000);
    assertThat(hlgResult.format.colorInfo).isEqualTo(HDR_HLG_COLOR_INFO);
    assertThat(pqResult).isNotNull();
    assertThat(pqResult.videoEncoderSettings.profile)
        .isEqualTo(CodecProfileLevel.HEVCProfileMain10HDR10);
    assertThat(pqResult.format.averageBitrate).isEqualTo(10_000_000);
    assertThat(pqResult.format.colorInfo).isEqualTo(pqWithStaticInfo);
  }

  @Test
  public void findOptimalConfiguration_mismatchedTransferOrBitdepth_returnsNull() {
    CodecDbEncoderDataset sdrDataset = createSdrOnlyDataset();
    CodecDbEncoderDataset hlgDataset =
        createDataset(
            ImmutableMap.of(
                createHevcModel(HDR_HLG_10BIT_COLOR_INFO),
                createSimpleQualityModel(/* a720p= */ -80_000, /* a1080p= */ -160_000)));
    ColorInfo tenBitSdr =
        ColorInfo.SDR_BT709_LIMITED.buildUpon().setLumaBitdepth(10).setChromaBitdepth(10).build();
    ColorInfo tenBitChromaSdr =
        ColorInfo.SDR_BT709_LIMITED.buildUpon().setLumaBitdepth(8).setChromaBitdepth(10).build();
    ColorInfo tenBitUnsetTransfer =
        new ColorInfo.Builder().setLumaBitdepth(10).setChromaBitdepth(10).build();
    ColorInfo linearColor =
        new ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_LINEAR).build();
    ColorInfo eightBitHlg =
        HDR_HLG_COLOR_INFO.buildUpon().setLumaBitdepth(8).setChromaBitdepth(8).build();

    VideoEncoderConfiguration tenBitSdrResult =
        sdrDataset.findOptimalConfiguration(
            create1080pConstraints(tenBitSdr, /* targetQuality= */ 80));
    VideoEncoderConfiguration tenBitChromaResult =
        sdrDataset.findOptimalConfiguration(
            create1080pConstraints(tenBitChromaSdr, /* targetQuality= */ 80));
    VideoEncoderConfiguration tenBitUnsetOnSdrResult =
        sdrDataset.findOptimalConfiguration(
            create1080pConstraints(tenBitUnsetTransfer, /* targetQuality= */ 80));
    VideoEncoderConfiguration tenBitUnsetOnHlgResult =
        hlgDataset.findOptimalConfiguration(
            create1080pConstraints(tenBitUnsetTransfer, /* targetQuality= */ 80));
    VideoEncoderConfiguration srgbResult =
        sdrDataset.findOptimalConfiguration(
            create1080pConstraints(ColorInfo.SRGB_BT709_FULL, /* targetQuality= */ 80));
    VideoEncoderConfiguration linearResult =
        sdrDataset.findOptimalConfiguration(
            create1080pConstraints(linearColor, /* targetQuality= */ 80));
    VideoEncoderConfiguration eightBitHlgResult =
        hlgDataset.findOptimalConfiguration(
            create1080pConstraints(eightBitHlg, /* targetQuality= */ 80));

    assertThat(tenBitSdrResult).isNull();
    assertThat(tenBitChromaResult).isNull();
    assertThat(tenBitUnsetOnSdrResult).isNull();
    assertThat(tenBitUnsetOnHlgResult).isNull();
    assertThat(srgbResult).isNull();
    assertThat(linearResult).isNull();
    assertThat(eightBitHlgResult).isNull();
  }

  @Test
  public void predictQualityFor_mismatchedColorInfoOnSdrDataset_returnsNaN() {
    CodecDbEncoderDataset dataset = createSdrOnlyDataset();
    ColorInfo tenBitLumaSdr =
        new ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_SDR).setLumaBitdepth(10).build();
    ColorInfo tenBitChromaSdr =
        new ColorInfo.Builder()
            .setColorTransfer(C.COLOR_TRANSFER_SDR)
            .setLumaBitdepth(8)
            .setChromaBitdepth(10)
            .build();

    double hlgQuality =
        dataset.predictQualityFor(
            create1080pHevcConfig(HDR_HLG_COLOR_INFO, /* bitrate= */ 8_000_000));
    double tenBitLumaQuality =
        dataset.predictQualityFor(create1080pHevcConfig(tenBitLumaSdr, /* bitrate= */ 8_000_000));
    double tenBitChromaQuality =
        dataset.predictQualityFor(create1080pHevcConfig(tenBitChromaSdr, /* bitrate= */ 8_000_000));

    assertThat(hlgQuality).isNaN();
    assertThat(tenBitLumaQuality).isNaN();
    assertThat(tenBitChromaQuality).isNaN();
  }

  @Test
  public void predictQualityFor_colorInfoMismatch_callsFallbackProvider() {
    CodecDbEncoderDataset dataset =
        new CodecDbEncoderDataset(
            ImmutableMap.of(
                createHevcModel(/* colorInfo= */ null),
                createSimpleQualityModel(/* a720p= */ -60_000, /* a1080p= */ -140_000)),
            /* configFallbackProvider= */ constraints -> null,
            /* qualityFallbackProvider= */ configuration -> 77.5);

    double quality =
        dataset.predictQualityFor(
            create1080pHevcConfig(HDR_HLG_COLOR_INFO, /* bitrate= */ 8_000_000));

    assertThat(quality).isEqualTo(77.5);
  }

  @Test
  public void predictQualityFor_hlgModel_usesMatchingHdrModel() {
    CodecDbEncoderDataset dataset =
        createDataset(
            ImmutableMap.of(
                createHevcModel(/* colorInfo= */ null),
                createSimpleQualityModel(/* a720p= */ -50_000, /* a1080p= */ -100_000),
                createHevcModel(HDR_HLG_10BIT_COLOR_INFO),
                createSimpleQualityModel(/* a720p= */ -80_000, /* a1080p= */ -160_000)));

    double hlgQuality =
        dataset.predictQualityFor(
            create1080pHevcConfig(HDR_HLG_COLOR_INFO, /* bitrate= */ 8_000_000));
    double pqQuality =
        dataset.predictQualityFor(
            create1080pHevcConfig(HDR_PQ_COLOR_INFO, /* bitrate= */ 8_000_000));

    assertThat(hlgQuality).isWithin(0.01).of(80.0);
    assertThat(pqQuality).isNaN();
  }

  private static CodecDbEncoderDataset createSdrOnlyDataset() {
    return createDataset(
        ImmutableMap.of(
            createHevcModel(/* colorInfo= */ null),
            createSimpleQualityModel(/* a720p= */ -60_000, /* a1080p= */ -140_000)));
  }

  private static VideoEncoderConstraints create1080pConstraints(
      @Nullable ColorInfo colorInfo, double targetQuality) {
    return VideoEncoderConstraintsPresets.forEditing(
            /* width= */ 1920, /* height= */ 1080, /* frameRate= */ 30.0)
        .buildUpon()
        .setTargetQuality(targetQuality)
        .setColorInfo(colorInfo)
        .build();
  }

  private static VideoEncoderConfiguration createHevcModel(@Nullable ColorInfo colorInfo) {
    return new VideoEncoderConfiguration(
        VideoEncoderSettings.DEFAULT,
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setColorInfo(colorInfo)
            .build(),
        /* isFallback= */ false);
  }

  private static VideoEncoderConfiguration createHevcModel(
      int profile, @Nullable ColorInfo colorInfo) {
    return new VideoEncoderConfiguration(
        new VideoEncoderSettings.Builder()
            .setEncodingProfileLevel(profile, CodecProfileLevel.HEVCMainTierLevel4)
            .build(),
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setColorInfo(colorInfo)
            .build(),
        /* isFallback= */ false);
  }

  private static VideoEncoderConfiguration create1080pHevcConfig(
      @Nullable ColorInfo colorInfo, int bitrate) {
    return new VideoEncoderConfiguration(
        VideoEncoderSettings.DEFAULT,
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(1920)
            .setHeight(1080)
            .setFrameRate(30.0f)
            .setAverageBitrate(bitrate)
            .setColorInfo(colorInfo)
            .build(),
        /* isFallback= */ false);
  }

  private static VideoEncoderQualityModel createSimpleQualityModel(double a720p, double a1080p) {
    return new VideoEncoderQualityModel(
        ImmutableMap.of(
            1280 * 720 * 30,
            new PciRateDistortionModel(
                /* a= */ a720p,
                /* b= */ 100.0,
                /* minRateKbps= */ 500.0,
                /* minDistortion= */ 40.0),
            1920 * 1080 * 30,
            new PciRateDistortionModel(
                /* a= */ a1080p,
                /* b= */ 100.0,
                /* minRateKbps= */ 500.0,
                /* minDistortion= */ 40.0)));
  }

  private static CodecDbEncoderDataset createDataset(
      Map<VideoEncoderConfiguration, VideoEncoderQualityModel> configModels) {
    return new CodecDbEncoderDataset(
        configModels,
        /* configFallbackProvider= */ constraints -> null,
        /* qualityFallbackProvider= */ configuration -> Double.NaN);
  }

  private static VideoEncoderConfiguration withResolutionAndBitrate(
      VideoEncoderConfiguration base,
      int width,
      int height,
      double frameRate,
      VideoEncoderSettings settings,
      int bitrate) {
    return new VideoEncoderConfiguration(
        settings,
        new Format.Builder()
            .setSampleMimeType(base.format.sampleMimeType)
            .setWidth(width)
            .setHeight(height)
            .setFrameRate((float) frameRate)
            .setAverageBitrate(bitrate)
            .build(),
        base.isFallback);
  }
}
