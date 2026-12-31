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
package androidx.media3.exoplayer.e2etest;

import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.robolectric.CapturingRenderersFactory;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.test.core.app.ApplicationProvider;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Playback of independently timed and untimed PGS samples on one Matroska track. */
@RunWith(RobolectricTestRunner.class)
public final class PgsOverlapPlaybackTest {
  @Rule
  public ShadowMediaCodecConfig mediaCodecConfig =
      ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

  @Test
  public void play_overlappingPgsBlocks_expiresEachBitmapIndependently() throws Exception {
    List<CueGroup> groups = play("sample_with_overlapping_pgs.mkv");

    // The top bitmap lasts 100-900 ms. The bottom one lasts 300-600 ms, with BlockDuration
    // preceding Block. The final pair of SimpleBlocks show and clear an untimed bitmap.
    assertThat(groups).hasSize(6);
    assertGroup(groups.get(0), 100_000, 0.1f);
    assertGroup(groups.get(1), 300_000, 0.1f, 0.75f);
    assertGroup(groups.get(2), 600_000, 0.1f);
    assertGroup(groups.get(3), 900_000);
    assertGroup(groups.get(4), 1_000_000, 0.75f);
    assertGroup(groups.get(5), 1_200_000);
  }

  @Test
  public void play_untimedPgs_reusesReferencedObjectsAndGroupsEqualTimestamps() throws Exception {
    List<CueGroup> groups = play("sample_with_untimed_pgs.mkv");

    // At 300 ms only the bottom bitmap is sent. At 600 and 800 ms neither is sent.
    // Two independent display sets start at 1000 ms.
    assertThat(groups).hasSize(7);
    assertGroup(groups.get(0), 100_000, 0.1f);
    assertGroup(groups.get(1), 300_000, 0.1f, 0.75f);
    assertGroup(groups.get(2), 600_000, 0.1f);
    assertGroup(groups.get(3), 800_000, 0.75f);
    assertGroup(groups.get(4), 900_000);
    assertGroup(groups.get(5), 1_000_000, 0.1f, 0.75f);
    assertGroup(groups.get(6), 1_200_000);
  }

  private static List<CueGroup> play(String fileName) throws Exception {
    Context applicationContext = ApplicationProvider.getApplicationContext();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    CapturingRenderersFactory capturingRenderersFactory =
        new CapturingRenderersFactory(applicationContext, clock);

    ExoPlayer player =
        new ExoPlayer.Builder(applicationContext, capturingRenderersFactory)
            .setClock(clock)
            .build();
    List<CueGroup> groups = new ArrayList<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onCues(CueGroup group) {
            // Ignore the renderer's initial reset.
            if (!groups.isEmpty() || !group.cues.isEmpty()) {
              groups.add(group);
            }
          }
        });

    try {
      player.setMediaItem(MediaItem.fromUri("asset:///media/mkv/" + fileName));
      player.prepare();
      advance(player).untilState(Player.STATE_READY);
      player.play();
      advance(player).untilState(Player.STATE_ENDED);
    } finally {
      player.release();
    }

    return groups;
  }

  private static void assertGroup(CueGroup group, long timeUs, float... lines) {
    assertThat(group.presentationTimeUs).isEqualTo(timeUs);
    assertThat(group.cues).hasSize(lines.length);
    for (int i = 0; i < lines.length; i++) {
      assertThat(group.cues.get(i).line).isEqualTo(lines[i]);
    }
  }
}
