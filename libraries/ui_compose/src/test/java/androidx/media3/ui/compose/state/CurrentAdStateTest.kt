/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.media3.ui.compose.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.AdPlaybackState.SkipInfo
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.compose.testutils.createReadyPlayerPlayingAd
import androidx.media3.ui.compose.testutils.createReadyPlayerWithAds
import androidx.media3.ui.compose.testutils.createReadyPlayerWithSingleItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [CurrentAdState]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CurrentAdStateTest {

  @Test
  fun rememberCurrentAdState_nullPlayer_returnsDefaults() = runComposeUiTest {
    lateinit var state: CurrentAdState

    setContent { state = rememberCurrentAdState(player = null) }

    assertThat(state.isPlayingAd).isFalse()
    assertThat(state.adGroupIndex).isEqualTo(C.INDEX_UNSET)
    assertThat(state.adIndexInAdGroup).isEqualTo(C.INDEX_UNSET)
    assertThat(state.adCountInAdGroup).isEqualTo(C.LENGTH_UNSET)
    assertThat(state.skipInfo).isNull()
  }

  @Test
  fun rememberCurrentAdState_playingContent_returnsUnsetAdProperties() = runComposeUiTest {
    val player = createReadyPlayerWithSingleItem(durationUs = 60_000_000L)
    lateinit var state: CurrentAdState

    setContent { state = rememberCurrentAdState(player) }

    assertThat(state.isPlayingAd).isFalse()
    assertThat(state.adGroupIndex).isEqualTo(C.INDEX_UNSET)
    assertThat(state.adIndexInAdGroup).isEqualTo(C.INDEX_UNSET)
    assertThat(state.adCountInAdGroup).isEqualTo(C.LENGTH_UNSET)
    assertThat(state.skipInfo).isNull()
  }

  @Test
  fun rememberCurrentAdState_playingAdPodWithSkipInfo_exposesAllProperties() = runComposeUiTest {
    val skipInfo =
      SkipInfo(
        /* skipOffsetUs= */ 5_000_000L,
        /* skipDurationUs= */ 10_000_000L,
        /* labelId= */ "skip",
      )
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L, 30_000_000L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L)
        .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 3)
        .withAdDurationsUs(/* adGroupIndex= */ 1, 5_000_000L, 15_000_000L, 10_000_000L)
        .withAdSkipInfo(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 1, skipInfo)
    val player =
      createReadyPlayerWithAds(adPlaybackState, durationUs = 60_000_000L).apply {
        setCurrentAd(adGroupIndex = 1, adIndexInAdGroup = 1)
      }
    lateinit var state: CurrentAdState

    setContent { state = rememberCurrentAdState(player) }

    assertThat(state.isPlayingAd).isTrue()
    assertThat(state.adGroupIndex).isEqualTo(1)
    assertThat(state.adIndexInAdGroup).isEqualTo(1)
    assertThat(state.adCountInAdGroup).isEqualTo(3)
    assertThat(state.skipInfo).isEqualTo(skipInfo)
  }

  @Test
  fun rememberCurrentAdState_adStartsAndEnds_updatesAndResetsState() = runComposeUiTest {
    val skipInfo =
      SkipInfo(
        /* skipOffsetUs= */ 3_000_000L,
        /* skipDurationUs= */ C.TIME_UNSET,
        /* labelId= */ null,
      )
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
        .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L, 8_000_000L)
        .withAdSkipInfo(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, skipInfo)
    val player = createReadyPlayerWithAds(adPlaybackState, durationUs = 60_000_000L)
    lateinit var state: CurrentAdState
    setContent { state = rememberCurrentAdState(player) }
    check(!state.isPlayingAd)

    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0)

    runOnIdle {
      assertThat(state.isPlayingAd).isTrue()
      assertThat(state.adGroupIndex).isEqualTo(0)
      assertThat(state.adIndexInAdGroup).isEqualTo(0)
      assertThat(state.adCountInAdGroup).isEqualTo(2)
      assertThat(state.skipInfo).isEqualTo(skipInfo)
    }

    player.setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 1)

    runOnIdle {
      assertThat(state.adIndexInAdGroup).isEqualTo(1)
      assertThat(state.skipInfo).isNull()
    }

    player.setCurrentAd(adGroupIndex = C.INDEX_UNSET, adIndexInAdGroup = C.INDEX_UNSET)

    runOnIdle {
      assertThat(state.isPlayingAd).isFalse()
      assertThat(state.adGroupIndex).isEqualTo(C.INDEX_UNSET)
      assertThat(state.adIndexInAdGroup).isEqualTo(C.INDEX_UNSET)
      assertThat(state.adCountInAdGroup).isEqualTo(C.LENGTH_UNSET)
      assertThat(state.skipInfo).isNull()
    }
  }

  @Test
  fun rememberCurrentAdState_timelineCommandUnavailable_omitsCountAndSkipInfo() = runComposeUiTest {
    val skipInfo =
      SkipInfo(
        /* skipOffsetUs= */ 5_000_000L,
        /* skipDurationUs= */ C.TIME_UNSET,
        /* labelId= */ null,
      )
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
        .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L, 10_000_000L)
        .withAdSkipInfo(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, skipInfo)
    val player =
      createReadyPlayerWithAds(adPlaybackState, durationUs = 60_000_000L).apply {
        setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0)
        removeCommands(Player.COMMAND_GET_TIMELINE)
      }
    lateinit var state: CurrentAdState

    setContent { state = rememberCurrentAdState(player) }

    assertThat(state.isPlayingAd).isTrue()
    assertThat(state.adGroupIndex).isEqualTo(0)
    assertThat(state.adIndexInAdGroup).isEqualTo(0)
    assertThat(state.adCountInAdGroup).isEqualTo(C.LENGTH_UNSET)
    assertThat(state.skipInfo).isNull()
  }

  @Test
  fun rememberCurrentAdState_currentMediaItemCommandUnavailable_returnsDefaults() =
    runComposeUiTest {
      val player =
        createReadyPlayerPlayingAd(adDurationUs = 10_000_000L).apply {
          removeCommands(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
        }
      lateinit var state: CurrentAdState

      setContent { state = rememberCurrentAdState(player) }

      assertThat(state.isPlayingAd).isFalse()
      assertThat(state.adGroupIndex).isEqualTo(C.INDEX_UNSET)
      assertThat(state.adIndexInAdGroup).isEqualTo(C.INDEX_UNSET)
      assertThat(state.adCountInAdGroup).isEqualTo(C.LENGTH_UNSET)
      assertThat(state.skipInfo).isNull()
    }

  @Test
  fun rememberCurrentAdState_playerChanges_observesNewPlayer() = runComposeUiTest {
    val adPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 3)
        .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L, 10_000_000L, 10_000_000L)
    val player1 = createReadyPlayerPlayingAd(adDurationUs = 10_000_000L)
    val player2 =
      createReadyPlayerWithAds(adPlaybackState, durationUs = 60_000_000L).apply {
        setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 2)
      }
    var currentPlayer by mutableStateOf<Player?>(player1)
    lateinit var state: CurrentAdState
    setContent { state = rememberCurrentAdState(currentPlayer) }
    check(state.adIndexInAdGroup == 0 && state.adCountInAdGroup == 1)

    currentPlayer = player2

    runOnIdle {
      assertThat(state.isPlayingAd).isTrue()
      assertThat(state.adIndexInAdGroup).isEqualTo(2)
      assertThat(state.adCountInAdGroup).isEqualTo(3)
    }

    player1.setCurrentAd(adGroupIndex = C.INDEX_UNSET, adIndexInAdGroup = C.INDEX_UNSET)

    runOnIdle {
      assertThat(state.isPlayingAd).isTrue()
      assertThat(state.adIndexInAdGroup).isEqualTo(2)
    }

    player2.setCurrentAd(adGroupIndex = C.INDEX_UNSET, adIndexInAdGroup = C.INDEX_UNSET)

    runOnIdle {
      assertThat(state.isPlayingAd).isFalse()
      assertThat(state.adIndexInAdGroup).isEqualTo(C.INDEX_UNSET)
    }
  }

  @Test
  fun rememberCurrentAdState_timelineUpdatedDuringAd_updatesCountAndSkipInfo() = runComposeUiTest {
    val initialAdPlaybackState =
      AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L)
    val player =
      createReadyPlayerWithAds(initialAdPlaybackState, durationUs = 60_000_000L).apply {
        setCurrentAd(adGroupIndex = 0, adIndexInAdGroup = 0)
      }
    lateinit var state: CurrentAdState
    setContent { state = rememberCurrentAdState(player) }
    check(state.adCountInAdGroup == 1 && state.skipInfo == null)

    val updatedSkipInfo =
      SkipInfo(
        /* skipOffsetUs= */ 5_000_000L,
        /* skipDurationUs= */ C.TIME_UNSET,
        /* labelId= */ "skip",
      )
    val updatedAdPlaybackState =
      initialAdPlaybackState
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 3)
        .withAdDurationsUs(/* adGroupIndex= */ 0, 10_000_000L, 10_000_000L, 10_000_000L)
        .withAdSkipInfo(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, updatedSkipInfo)
    player.setAdPlaybackState(player.currentTimeline.getUidOfPeriod(0), updatedAdPlaybackState)

    runOnIdle {
      assertThat(state.adCountInAdGroup).isEqualTo(3)
      assertThat(state.skipInfo).isEqualTo(updatedSkipInfo)
    }
  }
}
