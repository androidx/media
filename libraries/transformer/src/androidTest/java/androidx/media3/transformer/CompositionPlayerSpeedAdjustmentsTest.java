/*
 * Copyright 2024 The Android Open Source Project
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

import static androidx.media3.test.utils.AssetInfo.MOV_WITH_PCM_AUDIO;
import static androidx.media3.test.utils.AssetInfo.MP4_ADVANCED_ASSET;
import static androidx.media3.test.utils.AssetInfo.MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S;
import static androidx.media3.test.utils.AssetInfo.WAV_ASSET;
import static androidx.media3.test.utils.FormatSupportAssumptions.assumeFormatsSupported;
import static androidx.media3.test.utils.PlayerFence.futureWhen;
import static androidx.media3.test.utils.TestUtil.createByteCountingAudioProcessor;
import static com.google.common.truth.Truth.assertThat;

import android.app.Instrumentation;
import android.content.Context;
import android.util.Pair;
import android.view.SurfaceView;
import androidx.media3.common.C;
import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.SpeedProvider;
import androidx.media3.effect.GlEffect;
import androidx.media3.test.utils.TestSpeedProvider;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.SettableFuture;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.junit.runner.RunWith;

/** Instrumentation tests for {@link CompositionPlayer} with Speed Adjustments. */
@RunWith(AndroidJUnit4.class)
public class CompositionPlayerSpeedAdjustmentsTest {

  @Rule public final TestName testName = new TestName();

  @Rule
  public ActivityScenarioRule<SurfaceTestActivity> rule =
      new ActivityScenarioRule<>(SurfaceTestActivity.class);

  private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
  private final Context applicationContext = instrumentation.getContext().getApplicationContext();

  private CompositionPlayer compositionPlayer;
  private SurfaceView surfaceView;
  private String testId;

  @Before
  public void setup() {
    testId = testName.getMethodName();
    rule.getScenario().onActivity(activity -> surfaceView = activity.getSurfaceView());
  }

  @After
  public void closeActivity() {
    if (compositionPlayer != null) {
      instrumentation.runOnMainSync(compositionPlayer::release);
    }
    rule.getScenario().close();
  }

  @SuppressWarnings("deprecation") // Testing deprecated createExperimentalSpeedChangingEffect
  @Test
  public void videoPreview_withSpeedAdjustment_timestampsAreCorrect() throws Exception {
    Pair<AudioProcessor, Effect> effects =
        Effects.createExperimentalSpeedChangingEffect(
            TestSpeedProvider.createWithStartTimes(
                new long[] {0, 300_000L, 600_000L}, new float[] {2f, 1f, 0.5f}));
    EditedMediaItem video =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri))
            .setDurationUs(1_000_000)
            .setEffects(
                new Effects(ImmutableList.of(effects.first), ImmutableList.of(effects.second)))
            .build();

    ImmutableList<Long> timestampsFromCompositionPlayer = getTimestampsFromCompositionPlayer(video);

    assertThat(timestampsFromCompositionPlayer)
        .containsExactly(
            0L, 16683L, 33367L, 50050L, 66733L, 83417L, 100100L, 116783L, 133467L, 150300L, 183666L,
            217033L, 250400L, 283766L, 317133L, 350500L, 383866L, 417233L, 451200L, 517932L,
            584666L, 651400L, 718132L, 784866L, 851600L, 918332L, 985066L, 1051800L, 1118532L,
            1185266L);
  }

  @Test
  public void setSpeed_withAudioAndVideo_modifiesOutputCorrectly() throws Exception {
    assumeFormatsSupported(
        applicationContext, testId, MOV_WITH_PCM_AUDIO.videoFormat, /* outputFormat= */ null);

    AtomicInteger bytes = new AtomicInteger();
    AudioProcessor processor = createByteCountingAudioProcessor(bytes);
    SpeedProvider provider =
        TestSpeedProvider.createWithStartTimes(
            new long[] {0, 300_000L, 600_000L}, new float[] {2f, 1f, 0.5f});
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.fromUri(MOV_WITH_PCM_AUDIO.uri))
            .setDurationUs(2_000_000)
            .setEffects(new Effects(ImmutableList.of(processor), ImmutableList.of()))
            .setSpeed(provider)
            .build();

    ImmutableList<Long> timestampsFromCompositionPlayer = getTimestampsFromCompositionPlayer(item);

    // 3250 ms @ mono 48 KHz = 55125 samples
    // Allow a tolerance equal to number of speed regions.
    assertThat(bytes.get() / 4).isWithin(3).of(156000);
    assertThat(timestampsFromCompositionPlayer)
        .containsExactly(
            0L, 10000L, 20000L, 30000L, 40000L, 50000L, 60000L, 70000L, 80000L, 90000L, 100000L,
            110000L, 120000L, 130000L, 140000L, 150000L, 170000L, 190000L, 210000L, 230000L,
            250000L, 270000L, 290000L, 310000L, 330000L, 350000L, 370000L, 390000L, 410000L,
            430000L, 450000L, 490000L, 530000L, 570000L, 610000L, 650000L, 690000L, 730000L,
            770000L, 810000L, 850000L, 890000L, 930000L, 970000L, 1010000L, 1050000L, 1090000L,
            1130000L, 1170000L, 1210000L, 1250000L, 1290000L, 1330000L, 1370000L, 1410000L,
            1450000L, 1490000L, 1530000L, 1570000L, 1610000L, 1650000L, 1690000L, 1730000L,
            1770000L, 1810000L, 1850000L, 1890000L, 1930000L, 1970000L, 2010000L, 2050000L,
            2090000L, 2130000L, 2170000L, 2210000L, 2250000L, 2290000L, 2330000L, 2370000L,
            2410000L, 2450000L, 2490000L, 2530000L, 2570000L, 2610000L, 2650000L, 2690000L,
            2730000L, 2770000L, 2810000L, 2850000L, 2890000L, 2930000L, 2970000L, 3010000L,
            3050000L, 3090000L, 3130000L, 3170000L, 3210000L);
  }

  @Test
  public void setSpeed_withAudioOnly_outputsExpectedNumberOfSamples() throws Exception {
    AtomicInteger bytes = new AtomicInteger();
    AudioProcessor processor = createByteCountingAudioProcessor(bytes);
    SpeedProvider provider =
        TestSpeedProvider.createWithStartTimes(
            new long[] {0, 300_000L, 600_000L}, new float[] {2f, 1f, 0.5f});

    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
            .setDurationUs(1_000_000)
            .setEffects(new Effects(ImmutableList.of(processor), ImmutableList.of()))
            .setSpeed(provider)
            .build();

    SettableFuture<Void> endedFuture = SettableFuture.create();
    instrumentation.runOnMainSync(() -> {
      compositionPlayer = new CompositionPlayer.Builder(applicationContext).build();
      endedFuture.setFuture(futureWhen(compositionPlayer).entersPlaybackState(Player.STATE_ENDED));
      compositionPlayer.setComposition(
          new Composition.Builder(EditedMediaItemSequence.withAudioFrom(ImmutableList.of(item)))
              .build());
      compositionPlayer.prepare();
      compositionPlayer.play();
    });

    endedFuture.get();

    // 1250 ms @ mono 44.1 KHz = 55125 samples
    // Allow a tolerance equal to number of speed regions.
    assertThat(bytes.get() / 2).isWithin(3).of(55125);
  }

  @Test
  public void setSpeed_onSecondarySequence_outputsExpectedNumberOfSamples() throws Exception {
    AtomicInteger bytes = new AtomicInteger();
    AudioProcessor processor = createByteCountingAudioProcessor(bytes);
    SpeedProvider provider =
        TestSpeedProvider.createWithStartTimes(
            new long[] {0, 300_000L, 600_000L}, new float[] {2f, 1f, 0.5f});

    EditedMediaItem primaryItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
            .setDurationUs(1_000_000)
            .build();

    EditedMediaItem secondaryItem = primaryItem.buildUpon().setSpeed(provider).build();

    EditedMediaItemSequence primarySequence =
        EditedMediaItemSequence.withAudioFrom(ImmutableList.of(primaryItem));
    EditedMediaItemSequence secondarySequence =
        EditedMediaItemSequence.withAudioFrom(ImmutableList.of(secondaryItem));

    SettableFuture<Void> endedFuture = SettableFuture.create();
    instrumentation.runOnMainSync(() -> {
      compositionPlayer = new CompositionPlayer.Builder(applicationContext).build();
      endedFuture.setFuture(futureWhen(compositionPlayer).entersPlaybackState(Player.STATE_ENDED));
      compositionPlayer.setComposition(
          new Composition.Builder(primarySequence, secondarySequence)
              .setEffects(new Effects(ImmutableList.of(processor), ImmutableList.of()))
              .build());
      compositionPlayer.prepare();
      compositionPlayer.play();
    });
    endedFuture.get();

    // 1250 ms @ mono 44.1 KHz = 55125 samples
    // Allow a tolerance equal to number of speed regions.
    assertThat(bytes.get() / 2).isWithin(3).of(55125);
  }

  @Test
  public void setSpeed_withVideoOnly_modifiesOutputCorrectly() throws Exception {
    EditedMediaItem video =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri))
            .setDurationUs(1_000_000)
            .setRemoveAudio(true)
            .setSpeed(
                TestSpeedProvider.createWithStartTimes(
                    new long[] {0, 300_000L, 600_000L}, new float[] {2f, 1f, 0.5f}))
            .build();

    ImmutableList<Long> timestampsFromCompositionPlayer = getTimestampsFromCompositionPlayer(video);

    assertThat(timestampsFromCompositionPlayer)
        .containsExactly(
            0L, 16683L, 33367L, 50050L, 66733L, 83417L, 100100L, 116783L, 133467L, 150300L, 183666L,
            217033L, 250400L, 283766L, 317133L, 350500L, 383866L, 417233L, 451200L, 517932L,
            584666L, 651400L, 718132L, 784866L, 851600L, 918332L, 985066L, 1051800L, 1118532L,
            1185266L);
  }

  @Test
  public void setSpeed_withTargetFrameRate_outputFrameTimestampsAreCorrect() throws Exception {
    EditedMediaItem video =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S.uri))
            .setSpeed(TestSpeedProvider.createWithStartTimes(new long[] {0}, new float[] {5f}))
            .setFrameRate(30)
            .setDurationUs(5_019_000L)
            .build();

    ImmutableList<Long> timestampsFromCompositionPlayer = getTimestampsFromCompositionPlayer(video);

    // 5 sec video with 5X speed = 1 sec = ~30 frames
    assertThat(timestampsFromCompositionPlayer)
        .containsExactly(
            0L, 33_333L, 66_667L, 100_000L, 133_333L, 166_667L, 200_000L, 233_333L, 266_667L,
            300_000L, 333_333L, 366_667L, 400_000L, 433_333L, 466_667L, 500_000L, 533_333L,
            566_667L, 600_000L, 633_333L, 666_667L, 700_000L, 733_333L, 766_667L, 800_000L,
            833_333L, 866_667L, 900_000L, 933_333L, 966_667L, 996_667L)
        .inOrder();
  }

  @Test
  public void setSpeed_withHighSpeedAndTargetFrameRate_outputFrameTimestampsAreCorrect()
      throws Exception {
    EditedMediaItem video =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S.uri))
            .setSpeed(TestSpeedProvider.createWithStartTimes(new long[] {0}, new float[] {20f}))
            .setFrameRate(30)
            .setDurationUs(5_019_000L)
            .build();

    ImmutableList<Long> timestampsFromCompositionPlayer = getTimestampsFromCompositionPlayer(video);

    // 5 sec video with 20X speed = 0.25 sec = ~8 frames
    assertThat(timestampsFromCompositionPlayer)
        .containsExactly(
            0L, 33_333L, 66_667L, 100_000L, 133_333L, 166_667L, 200_000L, 233_333L, 249_167L)
        .inOrder();
  }

  @Test
  public void setSpeed_withVariableSpeedAndTargetFrameRate_outputFrameTimestampsAreCorrect()
      throws Exception {
    EditedMediaItem video =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S.uri))
            .setSpeed(
                TestSpeedProvider.createWithStartTimes(
                    new long[] {0, 2_500_000L, 4_500_000L}, new float[] {5f, 1f, 0.5f}))
            .setFrameRate(30)
            .setDurationUs(5_019_000L)
            .build();

    ImmutableList<Long> timestampsFromCompositionPlayer = getTimestampsFromCompositionPlayer(video);

    // (2.5 sec at 5X = 0.5 sec) + (2 sec at 1X = 2 sec) + (0.5 sec at 0.5X = 1 sec) = 3.5 sec =
    // ~105 frames
    assertThat(timestampsFromCompositionPlayer)
        .containsExactly(
            0L,
            33_333L,
            66_667L,
            100_000L,
            133_333L,
            166_667L,
            200_000L,
            233_333L,
            266_667L,
            300_000L,
            333_333L,
            366_667L,
            400_000L,
            433_333L,
            466_667L,
            500_000L,
            533_333L,
            566_666L,
            600_000L,
            633_333L,
            666_666L,
            700_000L,
            733_333L,
            766_666L,
            800_000L,
            833_333L,
            866_666L,
            900_000L,
            933_333L,
            966_666L,
            1_000_000L,
            1_033_333L,
            1_066_666L,
            1_100_000L,
            1_133_333L,
            1_166_666L,
            1_200_000L,
            1_233_333L,
            1_266_666L,
            1_300_000L,
            1_333_333L,
            1_366_666L,
            1_400_000L,
            1_433_333L,
            1_466_666L,
            1_500_000L,
            1_533_333L,
            1_566_666L,
            1_600_000L,
            1_633_333L,
            1_666_666L,
            1_700_000L,
            1_733_333L,
            1_766_666L,
            1_800_000L,
            1_833_333L,
            1_866_666L,
            1_900_000L,
            1_933_333L,
            1_966_666L,
            2_000_000L,
            2_033_333L,
            2_066_666L,
            2_100_000L,
            2_133_333L,
            2_166_666L,
            2_200_000L,
            2_233_333L,
            2_266_666L,
            2_300_000L,
            2_333_333L,
            2_366_666L,
            2_400_000L,
            2_433_333L,
            2_466_666L,
            2_500_000L,
            2_533_332L,
            2_566_666L,
            2_600_000L,
            2_633_332L,
            2_666_666L,
            2_700_000L,
            2_733_332L,
            2_766_666L,
            2_800_000L,
            2_833_332L,
            2_866_666L,
            2_900_000L,
            2_933_332L,
            2_966_666L,
            3_000_000L,
            3_033_332L,
            3_066_666L,
            3_100_000L,
            3_133_332L,
            3_166_666L,
            3_200_000L,
            3_233_332L,
            3_266_666L,
            3_300_000L,
            3_333_332L,
            3_366_666L,
            3_400_000L,
            3_433_332L,
            3_466_666L);
  }

  @Test
  public void setSpeed_withSlowThenFastSpeedAndTargetFrameRate_outputFrameTimestampsAreCorrect()
      throws Exception {
    EditedMediaItem video =
        new EditedMediaItem.Builder(
                MediaItem.fromUri(MP4_ASSET_WITH_INCREASING_TIMESTAMPS_320W_240H_5S.uri))
            .setSpeed(
                TestSpeedProvider.createWithStartTimes(
                    new long[] {0, 500_000L}, new float[] {0.25f, 5f}))
            .setFrameRate(30)
            .setDurationUs(5_019_000L)
            .build();

    ImmutableList<Long> timestampsFromCompositionPlayer = getTimestampsFromCompositionPlayer(video);

    // (0.5 sec at 0.25X = 2 sec at 15fps, so no frames are dropped) + (4.5 sec at 5X = 0.9 sec,
    // dropped to 30fps) = 2.9 sec = ~57 frames
    assertThat(timestampsFromCompositionPlayer)
        .containsExactly(
            0L,
            66_664L,
            133_332L,
            200_000L,
            266_664L,
            333_332L,
            400_000L,
            466_664L,
            533_332L,
            600_000L,
            666_664L,
            733_332L,
            800_000L,
            866_664L,
            933_332L,
            1_000_000L,
            1_066_664L,
            1_133_332L,
            1_200_000L,
            1_266_664L,
            1_333_332L,
            1_400_000L,
            1_466_664L,
            1_533_332L,
            1_600_000L,
            1_666_664L,
            1_733_332L,
            1_800_000L,
            1_866_664L,
            1_933_332L,
            2_000_000L,
            2_033_333L,
            2_066_667L,
            2_100_000L,
            2_133_333L,
            2_166_667L,
            2_200_000L,
            2_233_333L,
            2_266_667L,
            2_300_000L,
            2_333_333L,
            2_366_667L,
            2_400_000L,
            2_433_333L,
            2_466_667L,
            2_500_000L,
            2_533_333L,
            2_566_667L,
            2_600_000L,
            2_633_333L,
            2_666_667L,
            2_700_000L,
            2_733_333L,
            2_766_667L,
            2_800_000L,
            2_833_333L,
            2_866_667L,
            2_896_667L)
        .inOrder();
  }

  private ImmutableList<Long> getTimestampsFromCompositionPlayer(EditedMediaItem item)
      throws Exception {
    InputTimestampRecordingShaderProgram timestampRecordingShaderProgram =
        new InputTimestampRecordingShaderProgram();
    ImmutableList<EditedMediaItem> timestampRecordingEditedMediaItems =
        appendVideoEffects(
            item,
            /* effects= */ ImmutableList.of(
                (GlEffect) (context, useHdr) -> timestampRecordingShaderProgram));

    SettableFuture<Void> endedFuture = SettableFuture.create();
    instrumentation.runOnMainSync(() -> {
      compositionPlayer =
          new CompositionPlayer.Builder(applicationContext)
              .experimentalSetLateThresholdToDropInputUs(C.TIME_UNSET)
              .build();
      // Set a surface on the player even though there is no UI on this test. We need a surface
      // otherwise the player will skip/drop video frames.
      compositionPlayer.setVideoSurfaceView(surfaceView);
      endedFuture.setFuture(futureWhen(compositionPlayer).entersPlaybackState(Player.STATE_ENDED));
      compositionPlayer.setComposition(
          new Composition.Builder(
                  EditedMediaItemSequence.withAudioAndVideoFrom(timestampRecordingEditedMediaItems))
              .build());
      compositionPlayer.prepare();
      compositionPlayer.play();
    });

    endedFuture.get();

    return timestampRecordingShaderProgram.getInputTimestampsUs();
  }

  private static ImmutableList<EditedMediaItem> appendVideoEffects(
      EditedMediaItem item, List<Effect> effects) {
    return ImmutableList.of(
        item.buildUpon()
            .setEffects(
                new Effects(
                    item.effects.audioProcessors,
                    new ImmutableList.Builder<Effect>()
                        .addAll(item.effects.videoEffects)
                        .addAll(effects)
                        .build()))
            .build());
  }
}
