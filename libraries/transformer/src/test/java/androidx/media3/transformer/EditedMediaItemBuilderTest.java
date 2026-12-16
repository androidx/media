/*
 * Copyright 2023 The Android Open Source Project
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

import static androidx.media3.transformer.Effects.createExperimentalSpeedChangingEffect;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.SpeedParameters;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.SpeedChangingAudioProcessor;
import androidx.media3.common.audio.SpeedProvider;
import androidx.media3.common.audio.ToInt16PcmAudioProcessor;
import androidx.media3.effect.TimestampAdjustment;
import androidx.media3.test.utils.TestSpeedProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit test for {@link EditedMediaItem.Builder}. */
@RunWith(AndroidJUnit4.class)
public final class EditedMediaItemBuilderTest {

  private static final SpeedProvider SPEED_PROVIDER_2X =
      new SpeedProvider() {
        @Override
        public float getSpeed(long timeUs) {
          return 2f;
        }

        @Override
        public long getNextSpeedChangeTimeUs(long timeUs) {
          return C.TIME_UNSET;
        }
      };

  private static final SpeedProvider SPEED_PROVIDER_WITH_SPEED_UP_AND_SLOW_DOWN =
      new SpeedProvider() {
        @Override
        public float getSpeed(long timeUs) {
          if (timeUs >= 5_000_000) {
            return 2f;
          }
          return 0.25f;
        }

        @Override
        public long getNextSpeedChangeTimeUs(long timeUs) {
          if (timeUs >= 5_000_000) {
            return C.TIME_UNSET;
          }
          return 5_000_000;
        }
      };

  @Test
  public void build_removeAudioAndVideo_throws() {
    MediaItem mediaItem = MediaItem.fromUri("uri");

    assertThrows(
        IllegalStateException.class,
        () ->
            new EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(true)
                .setRemoveVideo(true)
                .build());
  }

  @Test
  public void setFlattenForSlowMotion_forClippedMediaItem_throws() {
    MediaItem.ClippingConfiguration clippingConfiguration =
        new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1000).build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri("Uri")
            .setClippingConfiguration(clippingConfiguration)
            .build();

    assertThrows(
        IllegalArgumentException.class,
        () -> new EditedMediaItem.Builder(mediaItem).setFlattenForSlowMotion(true).build());
  }

  @Test
  public void presentationDurationUs_withoutClippingConfiguration() {
    MediaItem mediaItem = MediaItem.fromUri("Uri");

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000).build();

    assertThat(editedMediaItem.getPresentationDurationUs()).isEqualTo(1_000);
  }

  @Test
  public void presentationDurationUs_withClippingConfigurationAndEndPosition() {
    MediaItem.ClippingConfiguration clippingConfiguration =
        new MediaItem.ClippingConfiguration.Builder().setEndPositionMs(500).build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri("Uri")
            .setClippingConfiguration(clippingConfiguration)
            .build();

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000).build();

    assertThat(editedMediaItem.getPresentationDurationUs()).isEqualTo(500_000);
  }

  @Test
  public void presentationDurationUs_withClippingConfigurationAndStartEndPosition() {
    MediaItem.ClippingConfiguration clippingConfiguration =
        new MediaItem.ClippingConfiguration.Builder()
            // 300_000us
            .setStartPositionMs(300)
            // 500_000us
            .setEndPositionMs(500)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri("Uri")
            .setClippingConfiguration(clippingConfiguration)
            .build();

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000).build();

    assertThat(editedMediaItem.getPresentationDurationUs()).isEqualTo(200_000);
  }

  @Test
  public void presentationDurationUs_withClippingConfigurationAndStartEndPositionInUs() {
    MediaItem.ClippingConfiguration clippingConfiguration =
        new MediaItem.ClippingConfiguration.Builder()
            .setStartPositionUs(300_000)
            .setEndPositionUs(500_000)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri("Uri")
            .setClippingConfiguration(clippingConfiguration)
            .build();

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000).build();

    assertThat(editedMediaItem.getPresentationDurationUs()).isEqualTo(200_000);
  }

  @Test
  public void presentationDurationUs_withClippingConfigurationAndStartPosition() {
    MediaItem.ClippingConfiguration clippingConfiguration =
        new MediaItem.ClippingConfiguration.Builder()
            // 300_000us
            .setStartPositionMs(300)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri("Uri")
            .setClippingConfiguration(clippingConfiguration)
            .build();

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setDurationUs(1_000_000).build();

    assertThat(editedMediaItem.getPresentationDurationUs()).isEqualTo(700_000);
  }

  @Test
  public void presentationDurationUs_withClippingConfigurationAndDurationAdjustingEffect() {
    MediaItem.ClippingConfiguration clippingConfiguration =
        new MediaItem.ClippingConfiguration.Builder().setStartPositionUs(200_000).build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri("Uri")
            .setClippingConfiguration(clippingConfiguration)
            .build();
    ImmutableList<AudioProcessor> audioProcessors =
        ImmutableList.of(
            new SpeedChangingAudioProcessor(
                TestSpeedProvider.createWithStartTimes(new long[] {0L}, new float[] {2f})));
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setDurationUs(1_000_000)
            .setRemoveVideo(true)
            .setEffects(new Effects(audioProcessors, /* videoEffects= */ ImmutableList.of()))
            .build();

    assertThat(editedMediaItem.getPresentationDurationUs()).isEqualTo(400_000);
  }

  @Test
  public void presentationDurationUs_withDurationAdjustingEffect() {
    MediaItem mediaItem = new MediaItem.Builder().setUri("Uri").build();
    ImmutableList<AudioProcessor> audioProcessors =
        ImmutableList.of(
            new SpeedChangingAudioProcessor(
                TestSpeedProvider.createWithStartTimes(new long[] {0L}, new float[] {2f})));
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setDurationUs(1_000_000)
            .setRemoveVideo(true)
            .setEffects(new Effects(audioProcessors, /* videoEffects= */ ImmutableList.of()))
            .build();

    assertThat(editedMediaItem.getPresentationDurationUs()).isEqualTo(500_000);
  }

  @Test
  public void getPresentationDurationUs_withSetSpeed_returnsSpeedAdjustedDuration() {
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setDurationUs(10_000_000)
            .setSpeed(SPEED_PROVIDER_WITH_SPEED_UP_AND_SLOW_DOWN)
            .build();

    assertThat(item.getPresentationDurationUs()).isEqualTo(22_500_000);
  }

  @Test
  public void getPresentationDurationUs_withSetSpeedAndClipping_returnsSpeedAdjustedDuration() {
    MediaItem.ClippingConfiguration clippingConfiguration =
        new MediaItem.ClippingConfiguration.Builder()
            .setStartPositionUs(1_000_000)
            .setEndPositionUs(8_000_000)
            .build();
    EditedMediaItem item =
        new EditedMediaItem.Builder(
                MediaItem.EMPTY.buildUpon().setClippingConfiguration(clippingConfiguration).build())
            .setDurationUs(10_000_000)
            .setSpeed(SPEED_PROVIDER_WITH_SPEED_UP_AND_SLOW_DOWN)
            .build();

    assertThat(item.getPresentationDurationUs()).isEqualTo(21_000_000);
  }

  @Test
  public void getPresentationDurationUs_withDurationUnset_throws() {
    EditedMediaItem item = new EditedMediaItem.Builder(MediaItem.EMPTY).build();
    assertThrows(IllegalStateException.class, item::getPresentationDurationUs);
  }

  @Test
  public void setSpeed_withSpeedChangingAudioProcessor_throws() {
    SpeedChangingAudioProcessor processor = new SpeedChangingAudioProcessor(SpeedProvider.DEFAULT);
    Effects effects = new Effects(ImmutableList.of(processor), ImmutableList.of());
    assertThrows(
        IllegalStateException.class,
        () ->
            new EditedMediaItem.Builder(MediaItem.EMPTY)
                .setSpeed(SPEED_PROVIDER_2X)
                .setEffects(effects)
                .build());
  }

  @SuppressWarnings("deprecation") // Testing deprecated TimestampAdjustment
  @Test
  public void setSpeed_withTimestampAdjustment_throws() {
    TimestampAdjustment timestampAdjustment =
        new TimestampAdjustment((inputTimeUs, outputTimeConsumer) -> {}, SpeedProvider.DEFAULT);
    Effects effects = new Effects(ImmutableList.of(), ImmutableList.of(timestampAdjustment));
    assertThrows(
        IllegalStateException.class,
        () ->
            new EditedMediaItem.Builder(MediaItem.EMPTY)
                .setSpeed(SPEED_PROVIDER_2X)
                .setEffects(effects)
                .build());
  }

  @Test
  public void setSpeed_withSpeedProvider_setsSpeedParametersWithoutMaintainingPitch() {
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY).setSpeed(SPEED_PROVIDER_2X).build();
    assertThat(item.speedParameters.speedProvider).isSameInstanceAs(SPEED_PROVIDER_2X);
    assertThat(item.speedParameters.shouldMaintainPitch).isFalse();
  }

  @Test
  public void setSpeed_withSpeedParameters_setsSpeedProviderAndParameters() {
    SpeedParameters speedParameters =
        new SpeedParameters(SPEED_PROVIDER_2X, /* shouldMaintainPitch= */ true);
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY).setSpeed(speedParameters).build();
    assertThat(item.speedProvider).isSameInstanceAs(SPEED_PROVIDER_2X);
    assertThat(item.speedParameters).isSameInstanceAs(speedParameters);
  }

  @Test
  public void setPreProcessingAudioProcessors_populatesPreProcessingAudioProcessors() {
    ToInt16PcmAudioProcessor processor = new ToInt16PcmAudioProcessor();
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setPreProcessingAudioProcessors(ImmutableList.of(processor))
            .build();

    assertThat(item.preProcessingAudioProcessors).containsExactly(processor);

    EditedMediaItem duplicateItem = item.buildUpon().build();

    assertThat(duplicateItem.preProcessingAudioProcessors).containsExactly(processor);
  }

  @Test
  public void getDurationAfterEffectsApplied_withoutEffects_returnsInputDuration() {
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(MediaItem.EMPTY).build();
    assertThat(editedMediaItem.getDurationAfterEffectsApplied(1_000_000)).isEqualTo(1_000_000);
  }

  @SuppressWarnings("deprecation") // Testing deprecated createExperimentalSpeedChangingEffect
  @Test
  public void getDurationAfterEffectsApplied_withSpeedChangingEffects_returnsAdjustedDuration() {
    Pair<AudioProcessor, Effect> effects = createExperimentalSpeedChangingEffect(SPEED_PROVIDER_2X);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setEffects(
                new Effects(ImmutableList.of(effects.first), ImmutableList.of(effects.second)))
            .build();
    assertThat(editedMediaItem.getDurationAfterEffectsApplied(1_000_000)).isEqualTo(500_000);
  }

  @SuppressWarnings("deprecation") // Testing deprecated createExperimentalSpeedChangingEffect
  @Test
  public void getDurationAfterEffectsApplied_withMismatchingDurations_returnsMaximumDuration() {
    Pair<AudioProcessor, Effect> effects = createExperimentalSpeedChangingEffect(SPEED_PROVIDER_2X);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setEffects(new Effects(ImmutableList.of(), ImmutableList.of(effects.second)))
            .build();
    assertThat(editedMediaItem.getDurationAfterEffectsApplied(1_000_000)).isEqualTo(1_000_000);
  }

  @Test
  public void getDurationAfterEffectsApplied_withSetSpeed_returnsInputDuration() {
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.EMPTY).setSpeed(SPEED_PROVIDER_2X).build();
    assertThat(editedMediaItem.getDurationAfterEffectsApplied(1_000_000)).isEqualTo(1_000_000);
  }
}
