/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.media3.ui.compose.material3.indicator

import androidx.compose.foundation.clickable
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.test.utils.FakePlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [TimeText]. */
@RunWith(AndroidJUnit4::class)
class TimeTextTest {
  private val testDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
  @get:Rule
  val composeTestRule = createComposeRule(ComposeUiTestConfig(effectContext = testDispatcher))

  @Test
  fun textDisplayed_position() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent { PositionText(player, Modifier.testTag("position")) }

    composeTestRule.onNodeWithTag("position").assertTextEquals("00:00")
  }

  @Test
  fun textDisplayed_duration() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent { DurationText(player, Modifier.testTag("duration")) }

    composeTestRule.onNodeWithTag("duration").assertTextEquals("00:10")
  }

  @Test
  fun textDisplayed_remaining() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )
    player.setPosition(3_000)

    composeTestRule.setContent { RemainingDurationText(player, Modifier.testTag("remaining")) }

    composeTestRule.onNodeWithTag("remaining").assertTextEquals("00:07")
  }

  @Test
  fun textDisplayed_remainingNegative() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )
    player.setPosition(3_000)

    composeTestRule.setContent {
      RemainingDurationText(player, Modifier.testTag("remaining"), showNegative = true)
    }

    composeTestRule.onNodeWithTag("remaining").assertTextEquals("-00:07")
  }

  @Test
  fun textDisplayed_combined() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )
    player.setPosition(3_000)

    composeTestRule.setContent {
      PositionAndDurationText(player, Modifier.testTag("combined"), separator = " / ")
    }

    composeTestRule.onNodeWithTag("combined").assertTextEquals("00:03 / 00:10")
  }

  @Test
  fun textDisplayed_combined_customizeSeparator() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
            )
        )
      player.setPosition(3_000)

      lateinit var separator: MutableState<String>
      composeTestRule.setContent {
        separator = remember { mutableStateOf(" / ") }
        PositionAndDurationText(player, Modifier.testTag("combined"), separator = separator.value)
      }

      composeTestRule.onNodeWithTag("combined").assertTextEquals("00:03 / 00:10")

      separator.value = " - "
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("combined").assertTextEquals("00:03 - 00:10")
    }

  @Test
  fun textDisplayed_combined_durationBecomesKnown() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(playlist = listOf(SimpleBasePlayer.MediaItemData.Builder("SingleItem").build()))
      composeTestRule.setContent { PositionAndDurationText(player, Modifier.testTag("combined")) }
      composeTestRule.onNodeWithTag("combined").assertTextEquals("00:00 / 00:00")

      player.setDuration("SingleItem", 12_340)
      testScheduler.runCurrent()

      composeTestRule.onNodeWithTag("combined").assertTextEquals("00:00 / 00:12")
    }

  @Test
  fun textDisplayed_positionMoves() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playbackState = Player.STATE_READY,
          playWhenReady = true,
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
            ),
        )
      player.setPositionSupplierDrivenBy(testDispatcher.scheduler)
      composeTestRule.setContent {
        PositionAndDurationText(player, Modifier.testTag("combined"), scope = backgroundScope)
      }
      composeTestRule.onNodeWithTag("combined").assertTextEquals("00:00 / 00:10")

      testScheduler.advanceTimeBy(2345.milliseconds)
      testScheduler.runCurrent()

      composeTestRule.onNodeWithTag("combined").assertTextEquals("00:02 / 00:10")
    }

  @Test
  fun textDisplayed_onClick_togglesFromPositionToRemaining() =
    runTest(testDispatcher) {
      val player =
        FakePlayer(
          playlist =
            listOf(
              SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
            )
        )
      player.setPosition(3_000)
      composeTestRule.setContent {
        var showRemaining by remember { mutableStateOf(false) }
        TimeText(
          player = player,
          timeFormat = if (showRemaining) TimeFormat.remaining() else TimeFormat.position(),
          modifier =
            Modifier.testTag(if (showRemaining) "remaining" else "position").clickable {
              showRemaining = !showRemaining
            },
        )
      }
      composeTestRule.onNodeWithTag("position").assertTextEquals("00:03")

      composeTestRule.onNodeWithTag("position").performClick()

      composeTestRule.onNodeWithTag("position").assertDoesNotExist()
      composeTestRule.onNodeWithTag("remaining").assertTextEquals("00:07")
    }

  @Test
  fun positionAndDurationText_localeChanges_updatesFormattedDigits() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )
    player.setPosition(3_000)
    var currentLocale by mutableStateOf(Locale("en-US"))
    composeTestRule.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(currentLocale))) {
        PositionAndDurationText(player, Modifier.testTag("combined"))
      }
    }
    composeTestRule.onNodeWithTag("combined").assertTextEquals("00:03 / 00:10")

    currentLocale = Locale("fa-IR")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("combined").assertTextEquals("۰۰:۰۳ / ۰۰:۱۰")
  }

  @Test
  fun positionText_customStyle_appliesStyleWithDefaultTabularNumerals() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent {
      PositionText(
        player = player,
        modifier = Modifier.testTag("position"),
        style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End),
      )
    }

    val resolvedStyle = getResolvedTextStyle("position")
    assertThat(resolvedStyle.fontSize).isEqualTo(12.sp)
    assertThat(resolvedStyle.fontWeight).isEqualTo(FontWeight.Bold)
    assertThat(resolvedStyle.fontFeatureSettings).isEqualTo("tnum")
    assertThat(resolvedStyle.textAlign).isEqualTo(TextAlign.End)
  }

  @Test
  fun durationText_customStyle_appliesStyleWithDefaultTabularNumerals() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent {
      DurationText(
        player = player,
        modifier = Modifier.testTag("duration"),
        style = TextStyle(fontSize = 14.sp),
      )
    }

    val resolvedStyle = getResolvedTextStyle("duration")
    assertThat(resolvedStyle.fontSize).isEqualTo(14.sp)
    assertThat(resolvedStyle.fontFeatureSettings).isEqualTo("tnum")
  }

  @Test
  fun remainingDurationText_customStyle_appliesStyleWithDefaultTabularNumerals() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent {
      RemainingDurationText(
        player = player,
        modifier = Modifier.testTag("remaining"),
        style = TextStyle(fontSize = 16.sp),
      )
    }

    val resolvedStyle = getResolvedTextStyle("remaining")
    assertThat(resolvedStyle.fontSize).isEqualTo(16.sp)
    assertThat(resolvedStyle.fontFeatureSettings).isEqualTo("tnum")
  }

  @Test
  fun positionAndDurationText_customStyle_appliesStyleWithDefaultTabularNumerals() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent {
      PositionAndDurationText(
        player = player,
        modifier = Modifier.testTag("combined"),
        style = TextStyle(fontSize = 20.sp),
      )
    }

    val resolvedStyle = getResolvedTextStyle("combined")
    assertThat(resolvedStyle.fontSize).isEqualTo(20.sp)
    assertThat(resolvedStyle.fontFeatureSettings).isEqualTo("tnum")
  }

  @Test
  fun remainingDurationText_localTextStyle_inheritsAndAppliesTabularNumerals() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent {
      ProvideTextStyle(TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium)) {
        RemainingDurationText(player = player, modifier = Modifier.testTag("remaining"))
      }
    }

    val resolvedStyle = getResolvedTextStyle("remaining")
    assertThat(resolvedStyle.fontSize).isEqualTo(18.sp)
    assertThat(resolvedStyle.fontWeight).isEqualTo(FontWeight.Medium)
    assertThat(resolvedStyle.fontFeatureSettings).isEqualTo("tnum")
  }

  @Test
  fun timeText_customFontFeatureSettings_overridesDefaultTabularNumerals() {
    val player =
      FakePlayer(
        playlist =
          listOf(
            SimpleBasePlayer.MediaItemData.Builder("SingleItem").setDurationUs(10_000_000).build()
          )
      )

    composeTestRule.setContent {
      TimeText(
        player = player,
        modifier = Modifier.testTag("time"),
        timeFormat = TimeFormat.position(),
        style = TextStyle(fontFeatureSettings = "pnum"),
      )
    }

    val resolvedStyle = getResolvedTextStyle("time")
    assertThat(resolvedStyle.fontFeatureSettings).isEqualTo("pnum")
  }

  private fun getResolvedTextStyle(testTag: String): TextStyle {
    val layoutResults = mutableListOf<TextLayoutResult>()
    composeTestRule
      .onNodeWithTag(testTag)
      .fetchSemanticsNode()
      .config[SemanticsActions.GetTextLayoutResult]
      .action
      ?.invoke(layoutResults)
    return layoutResults.single().layoutInput.style
  }
}
