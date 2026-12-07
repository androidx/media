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

package androidx.media3.ui.compose.material3.indicator

import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.ui.compose.material3.PlayerTokens
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [ProgressSliderColors] and [ProgressSliderDefaults.colors]. */
@RunWith(AndroidJUnit4::class)
class ProgressSliderColorsTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun colors_unspecified_matchesMaterial3SliderColors() {
    lateinit var colors: ProgressSliderColors
    lateinit var expected: SliderColors
    composeTestRule.setContent {
      colors = ProgressSliderDefaults.colors()
      expected = SliderDefaults.colors()
    }

    assertThat(colors.thumbColor).isEqualTo(expected.thumbColor)
    assertThat(colors.activeTrackColor).isEqualTo(expected.activeTrackColor)
    assertThat(colors.inactiveTrackColor).isEqualTo(expected.inactiveTrackColor)
    assertThat(colors.disabledThumbColor).isEqualTo(expected.disabledThumbColor)
    assertThat(colors.disabledActiveTrackColor).isEqualTo(expected.disabledActiveTrackColor)
    assertThat(colors.disabledInactiveTrackColor).isEqualTo(expected.disabledInactiveTrackColor)
  }

  @Test
  fun colors_unspecifiedLabelColors_matchesPlayerTokens() {
    lateinit var colors: ProgressSliderColors
    var expectedContainerColor = Color.Unspecified
    var expectedContentColor = Color.Unspecified
    composeTestRule.setContent {
      colors = ProgressSliderDefaults.colors()
      expectedContainerColor = PlayerTokens.ValueIndicatorContainerColor
      expectedContentColor = PlayerTokens.ValueIndicatorLabelTextColor
    }

    assertThat(colors.labelContainerColor).isEqualTo(expectedContainerColor)
    assertThat(colors.labelContentColor).isEqualTo(expectedContentColor)
  }

  @Test
  fun colors_unspecified_derivesBufferedColorsFromTrackColors() {
    lateinit var colors: ProgressSliderColors
    lateinit var expected: SliderColors
    composeTestRule.setContent {
      colors = ProgressSliderDefaults.colors()
      expected = SliderDefaults.colors()
    }

    assertThat(colors.bufferedTrackColor.copy(alpha = 1f))
      .isEqualTo(expected.activeTrackColor.copy(alpha = 1f))
    assertThat(colors.bufferedTrackColor.alpha)
      .isWithin(0.01f)
      .of(expected.activeTrackColor.alpha * 0.5f)
    assertThat(colors.disabledBufferedTrackColor.copy(alpha = 1f))
      .isEqualTo(expected.disabledActiveTrackColor.copy(alpha = 1f))
    assertThat(colors.disabledBufferedTrackColor.alpha)
      .isWithin(0.01f)
      .of(expected.disabledActiveTrackColor.alpha * 0.5f)
  }

  @Test
  fun colors_customActiveTrack_derivesBufferedFromActiveAndDisabledFromDefault() {
    lateinit var colors: ProgressSliderColors
    lateinit var expected: SliderColors
    composeTestRule.setContent {
      colors = ProgressSliderDefaults.colors(activeTrackColor = Color.Red.copy(alpha = 0.8f))
      expected = SliderDefaults.colors()
    }

    assertThat(colors.bufferedTrackColor.copy(alpha = 1f)).isEqualTo(Color.Red)
    assertThat(colors.bufferedTrackColor.alpha).isWithin(0.01f).of(0.4f)
    assertThat(colors.disabledBufferedTrackColor.copy(alpha = 1f))
      .isEqualTo(expected.disabledActiveTrackColor.copy(alpha = 1f))
    assertThat(colors.disabledBufferedTrackColor.alpha)
      .isWithin(0.01f)
      .of(expected.disabledActiveTrackColor.alpha * 0.5f)
  }

  @Test
  fun colors_customDisabledActiveTrack_derivesDisabledBufferedAtHalfOpacity() {
    lateinit var colors: ProgressSliderColors
    composeTestRule.setContent {
      colors =
        ProgressSliderDefaults.colors(disabledActiveTrackColor = Color.Green.copy(alpha = 0.6f))
    }

    assertThat(colors.disabledBufferedTrackColor.copy(alpha = 1f)).isEqualTo(Color.Green)
    assertThat(colors.disabledBufferedTrackColor.alpha).isWithin(0.01f).of(0.3f)
  }

  @Test
  fun colors_customBufferedTrack_derivesDisabledBufferedAt38PercentOpacity() {
    lateinit var colors: ProgressSliderColors
    composeTestRule.setContent {
      colors = ProgressSliderDefaults.colors(bufferedTrackColor = Color.Blue.copy(alpha = 0.5f))
    }

    assertThat(colors.disabledBufferedTrackColor.copy(alpha = 1f)).isEqualTo(Color.Blue)
    assertThat(colors.disabledBufferedTrackColor.alpha).isWithin(0.01f).of(0.19f)
  }

  @Test
  fun colors_specified_areKept() {
    lateinit var colors: ProgressSliderColors
    composeTestRule.setContent {
      colors =
        ProgressSliderDefaults.colors(
          thumbColor = Color.Red,
          activeTrackColor = Color.Green,
          inactiveTrackColor = Color.Blue,
          bufferedTrackColor = Color.Yellow,
          labelContainerColor = Color.Cyan,
          labelContentColor = Color.Magenta,
          disabledThumbColor = Color.Black,
          disabledActiveTrackColor = Color.DarkGray,
          disabledInactiveTrackColor = Color.Gray,
          disabledBufferedTrackColor = Color.LightGray,
          adMarkerColor = Color(0xFF111111),
          playedAdMarkerColor = Color(0xFF222222),
          disabledAdMarkerColor = Color(0xFF333333),
          disabledPlayedAdMarkerColor = Color(0xFF444444),
        )
    }

    assertThat(colors.thumbColor).isEqualTo(Color.Red)
    assertThat(colors.activeTrackColor).isEqualTo(Color.Green)
    assertThat(colors.inactiveTrackColor).isEqualTo(Color.Blue)
    assertThat(colors.bufferedTrackColor).isEqualTo(Color.Yellow)
    assertThat(colors.labelContainerColor).isEqualTo(Color.Cyan)
    assertThat(colors.labelContentColor).isEqualTo(Color.Magenta)
    assertThat(colors.disabledThumbColor).isEqualTo(Color.Black)
    assertThat(colors.disabledActiveTrackColor).isEqualTo(Color.DarkGray)
    assertThat(colors.disabledInactiveTrackColor).isEqualTo(Color.Gray)
    assertThat(colors.disabledBufferedTrackColor).isEqualTo(Color.LightGray)
    assertThat(colors.adMarkerColor).isEqualTo(Color(0xFF111111))
    assertThat(colors.playedAdMarkerColor).isEqualTo(Color(0xFF222222))
    assertThat(colors.disabledAdMarkerColor).isEqualTo(Color(0xFF333333))
    assertThat(colors.disabledPlayedAdMarkerColor).isEqualTo(Color(0xFF444444))
  }

  @Test
  fun copy_unspecified_keepsAllColors() {
    val colors = createColors()

    val copy = colors.copy()

    assertThat(copy).isEqualTo(colors)
  }

  @Test
  fun copy_eachPropertySpecified_replacesOnlyThatProperty() {
    val colors = createColors()

    assertThat(colors.copy(thumbColor = Color.Magenta))
      .isEqualTo(createColors(thumbColor = Color.Magenta))
    assertThat(colors.copy(activeTrackColor = Color.Magenta))
      .isEqualTo(createColors(activeTrackColor = Color.Magenta))
    assertThat(colors.copy(inactiveTrackColor = Color.Magenta))
      .isEqualTo(createColors(inactiveTrackColor = Color.Magenta))
    assertThat(colors.copy(bufferedTrackColor = Color.Magenta))
      .isEqualTo(createColors(bufferedTrackColor = Color.Magenta))
    assertThat(colors.copy(labelContainerColor = Color.Magenta))
      .isEqualTo(createColors(labelContainerColor = Color.Magenta))
    assertThat(colors.copy(labelContentColor = Color.Magenta))
      .isEqualTo(createColors(labelContentColor = Color.Magenta))
    assertThat(colors.copy(disabledThumbColor = Color.Magenta))
      .isEqualTo(createColors(disabledThumbColor = Color.Magenta))
    assertThat(colors.copy(disabledActiveTrackColor = Color.Magenta))
      .isEqualTo(createColors(disabledActiveTrackColor = Color.Magenta))
    assertThat(colors.copy(disabledInactiveTrackColor = Color.Magenta))
      .isEqualTo(createColors(disabledInactiveTrackColor = Color.Magenta))
    assertThat(colors.copy(disabledBufferedTrackColor = Color.Magenta))
      .isEqualTo(createColors(disabledBufferedTrackColor = Color.Magenta))
    assertThat(colors.copy(adMarkerColor = Color.Magenta))
      .isEqualTo(createColors(adMarkerColor = Color.Magenta))
    assertThat(colors.copy(playedAdMarkerColor = Color.Magenta))
      .isEqualTo(createColors(playedAdMarkerColor = Color.Magenta))
    assertThat(colors.copy(disabledAdMarkerColor = Color.Magenta))
      .isEqualTo(createColors(disabledAdMarkerColor = Color.Magenta))
    assertThat(colors.copy(disabledPlayedAdMarkerColor = Color.Magenta))
      .isEqualTo(createColors(disabledPlayedAdMarkerColor = Color.Magenta))
  }

  @Test
  fun equals_sameColors_isEqualWithSameHashCode() {
    assertThat(createColors()).isEqualTo(createColors())
    assertThat(createColors().hashCode()).isEqualTo(createColors().hashCode())
  }

  @Test
  fun equals_eachPropertyDifferent_isNotEqual() {
    val colors = createColors()

    assertThat(colors).isNotEqualTo(createColors(thumbColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(activeTrackColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(inactiveTrackColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(bufferedTrackColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(labelContainerColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(labelContentColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(disabledThumbColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(disabledActiveTrackColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(disabledInactiveTrackColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(disabledBufferedTrackColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(adMarkerColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(playedAdMarkerColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(disabledAdMarkerColor = Color.Magenta))
    assertThat(colors).isNotEqualTo(createColors(disabledPlayedAdMarkerColor = Color.Magenta))
  }

  @Test
  fun bufferedTrackColor_enabled_returnsBufferedTrackColor() {
    val colors = createColors()

    assertThat(colors.bufferedTrackColor(enabled = true)).isEqualTo(Color.Green)
  }

  @Test
  fun bufferedTrackColor_disabled_returnsDisabledBufferedTrackColor() {
    val colors = createColors()

    assertThat(colors.bufferedTrackColor(enabled = false)).isEqualTo(Color.DarkGray)
  }

  @Test
  fun colors_unspecifiedAdMarkerColors_isTranslucentYellowAndHidesPlayedMarkers() {
    lateinit var colors: ProgressSliderColors
    composeTestRule.setContent { colors = ProgressSliderDefaults.colors() }

    assertThat(colors.adMarkerColor).isEqualTo(Color(0xB2FFFF00))
    assertThat(colors.playedAdMarkerColor).isEqualTo(Color.Transparent)
    assertThat(colors.disabledAdMarkerColor.copy(alpha = 1f)).isEqualTo(Color(0xFFFFFF00))
    assertThat(colors.disabledAdMarkerColor.alpha).isWithin(0.01f).of(0.7f * 0.38f)
    assertThat(colors.disabledPlayedAdMarkerColor.alpha).isEqualTo(0f)
  }

  @Test
  fun colors_unspecifiedDisabledAdMarkerColors_areAdMarkerColorsAt38PercentOpacity() {
    lateinit var colors: ProgressSliderColors
    composeTestRule.setContent {
      colors =
        ProgressSliderDefaults.colors(
          adMarkerColor = Color.Red.copy(alpha = 0.5f),
          playedAdMarkerColor = Color.Blue.copy(alpha = 0.8f),
        )
    }

    assertThat(colors.disabledAdMarkerColor.copy(alpha = 1f)).isEqualTo(Color.Red)
    assertThat(colors.disabledAdMarkerColor.alpha).isWithin(0.01f).of(0.19f)
    assertThat(colors.disabledPlayedAdMarkerColor.copy(alpha = 1f)).isEqualTo(Color.Blue)
    assertThat(colors.disabledPlayedAdMarkerColor.alpha).isWithin(0.01f).of(0.304f)
  }

  @Test
  fun adMarkerColor_returnsColorForEnabledAndPlayedState() {
    val colors = createColors()

    assertThat(colors.adMarkerColor(enabled = true, played = false)).isEqualTo(Color(0xFF111111))
    assertThat(colors.adMarkerColor(enabled = true, played = true)).isEqualTo(Color(0xFF222222))
    assertThat(colors.adMarkerColor(enabled = false, played = false)).isEqualTo(Color(0xFF333333))
    assertThat(colors.adMarkerColor(enabled = false, played = true)).isEqualTo(Color(0xFF444444))
  }

  @Test
  fun sliderColors_allColorsSet_mapsThumbAndTrackColors() {
    val sliderColors = createColors().sliderColors

    assertThat(sliderColors.thumbColor).isEqualTo(Color.Red)
    assertThat(sliderColors.activeTrackColor).isEqualTo(Color.Blue)
    assertThat(sliderColors.inactiveTrackColor).isEqualTo(Color.Gray)
    assertThat(sliderColors.disabledThumbColor).isEqualTo(Color.Black)
    assertThat(sliderColors.disabledActiveTrackColor).isEqualTo(Color.LightGray)
    assertThat(sliderColors.disabledInactiveTrackColor).isEqualTo(Color.White)
  }

  private fun createColors(
    thumbColor: Color = Color.Red,
    activeTrackColor: Color = Color.Blue,
    inactiveTrackColor: Color = Color.Gray,
    bufferedTrackColor: Color = Color.Green,
    labelContainerColor: Color = Color.Yellow,
    labelContentColor: Color = Color.Cyan,
    disabledThumbColor: Color = Color.Black,
    disabledActiveTrackColor: Color = Color.LightGray,
    disabledInactiveTrackColor: Color = Color.White,
    disabledBufferedTrackColor: Color = Color.DarkGray,
    adMarkerColor: Color = Color(0xFF111111),
    playedAdMarkerColor: Color = Color(0xFF222222),
    disabledAdMarkerColor: Color = Color(0xFF333333),
    disabledPlayedAdMarkerColor: Color = Color(0xFF444444),
  ) =
    ProgressSliderColors(
      thumbColor = thumbColor,
      activeTrackColor = activeTrackColor,
      inactiveTrackColor = inactiveTrackColor,
      bufferedTrackColor = bufferedTrackColor,
      labelContainerColor = labelContainerColor,
      labelContentColor = labelContentColor,
      disabledThumbColor = disabledThumbColor,
      disabledActiveTrackColor = disabledActiveTrackColor,
      disabledInactiveTrackColor = disabledInactiveTrackColor,
      disabledBufferedTrackColor = disabledBufferedTrackColor,
      adMarkerColor = adMarkerColor,
      playedAdMarkerColor = playedAdMarkerColor,
      disabledAdMarkerColor = disabledAdMarkerColor,
      disabledPlayedAdMarkerColor = disabledPlayedAdMarkerColor,
    )
}
