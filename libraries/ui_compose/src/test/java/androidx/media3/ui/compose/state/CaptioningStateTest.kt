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

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.view.accessibility.CaptioningManager
import android.view.accessibility.CaptioningManager.CaptionStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.text.SubtitleStyle
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.testing.junit.testparameterinjector.KotlinTestParameters.testValues
import com.google.testing.junit.testparameterinjector.TestParameter
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestParameterInjector
import org.robolectric.Shadows.shadowOf

/** Unit test for [CaptioningState]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestParameterInjector::class)
class CaptioningStateTest {

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val shadowCaptioningManager =
    shadowOf(context.getSystemService(CaptioningManager::class.java))

  @Test
  fun initialState_withDefaultPreferences_hasDefaultValues() = runComposeUiTest {
    lateinit var state: CaptioningState
    setContent { state = rememberCaptioningState() }

    assertThat(state.subtitleStyle.foregroundColor).isEqualTo(Color.WHITE)
    assertThat(state.fontScale).isEqualTo(1f)
  }

  @Test
  fun rememberCaptioningState_userPreferencesChange_updatesState() = runComposeUiTest {
    setYellowOnBlackUserStyle()
    shadowCaptioningManager.setFontScale(2f)
    lateinit var state: CaptioningState
    setContent { state = rememberCaptioningState() }

    assertThat(state.subtitleStyle).isEqualTo(YELLOW_ON_BLACK_SUBTITLE_STYLE)
    assertThat(state.fontScale).isEqualTo(2f)

    setGreenOnBlueUserStyle()
    shadowCaptioningManager.setFontScale(1.5f)
    waitForIdle()

    assertThat(state.subtitleStyle).isEqualTo(GREEN_ON_BLUE_SUBTITLE_STYLE)
    assertThat(state.fontScale).isEqualTo(1.5f)
  }

  @Test
  fun preferencesChangedAfterLeavingComposition_doesNotUpdateState() = runComposeUiTest {
    lateinit var state: CaptioningState
    var showContent by mutableStateOf(true)
    setContent {
      if (showContent) {
        state = rememberCaptioningState()
      }
    }
    showContent = false
    waitForIdle()

    shadowCaptioningManager.setFontScale(2f)
    waitForIdle()

    assertThat(state.fontScale).isEqualTo(1f)
  }

  @Test
  fun observe_preferencesChangedBeforeObserving_updatesState() = runTest {
    val state = CaptioningState(context)
    setYellowOnBlackUserStyle()
    shadowCaptioningManager.setFontScale(2f)

    val job = backgroundScope.launch { state.observe() }
    testScheduler.runCurrent()

    assertThat(state.subtitleStyle.foregroundColor).isEqualTo(Color.YELLOW)
    assertThat(state.fontScale).isEqualTo(2f)
    job.cancel()
  }

  @Test
  fun initialState_withUserPreferences_hasUserValues() {
    setYellowOnBlackUserStyle()
    shadowCaptioningManager.setFontScale(2f)

    val state = CaptioningState(context)

    assertThat(state.subtitleStyle).isEqualTo(YELLOW_ON_BLACK_SUBTITLE_STYLE)
    assertThat(state.fontScale).isEqualTo(2f)
  }

  @Test
  fun initialState_withInvalidFontScale_hasDefaultFontScale(
    @TestParameter fontScale: Float = testValues(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)
  ) {
    shadowCaptioningManager.setFontScale(fontScale)

    val state = CaptioningState(context)

    assertThat(state.fontScale).isEqualTo(1f)
  }

  @Test
  fun rememberCaptioningState_fontScaleChangesToInvalidValue_hasDefaultFontScale(
    @TestParameter fontScale: Float = testValues(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)
  ) = runComposeUiTest {
    shadowCaptioningManager.setFontScale(2f)
    lateinit var state: CaptioningState
    setContent { state = rememberCaptioningState() }

    shadowCaptioningManager.setFontScale(fontScale)
    waitForIdle()

    assertThat(state.fontScale).isEqualTo(1f)
  }

  @Test
  fun initialState_withoutCaptioningManager_hasDefaultValues() {
    val state = CaptioningState(contextWithoutCaptioningManager())

    assertThat(state.subtitleStyle).isEqualTo(SubtitleStyle.DEFAULT)
    assertThat(state.fontScale).isEqualTo(1f)
  }

  @Test
  fun observe_withoutCaptioningManager_suspendsUntilCancelled() = runTest {
    val state = CaptioningState(contextWithoutCaptioningManager())

    val job = backgroundScope.launch { state.observe() }
    testScheduler.runCurrent()

    assertThat(job.isActive).isTrue()

    job.cancel()
    testScheduler.runCurrent()

    assertThat(job.isCompleted).isTrue()
  }

  private fun contextWithoutCaptioningManager(): Context =
    object : ContextWrapper(context) {
      override fun getSystemService(name: String): Any? =
        if (name == Context.CAPTIONING_SERVICE) null else super.getSystemService(name)
    }

  private fun setYellowOnBlackUserStyle() {
    shadowCaptioningManager.setUserStyle(
      /* foregroundColor= */ Color.YELLOW,
      /* backgroundColor= */ Color.BLACK,
      CaptionStyle.EDGE_TYPE_NONE,
      /* edgeColor= */ Color.BLACK,
      /* windowColor= */ Color.TRANSPARENT,
      /* typeface= */ null,
    )
  }

  private fun setGreenOnBlueUserStyle() {
    shadowCaptioningManager.setUserStyle(
      /* foregroundColor= */ Color.GREEN,
      /* backgroundColor= */ Color.BLUE,
      CaptionStyle.EDGE_TYPE_OUTLINE,
      /* edgeColor= */ Color.RED,
      /* windowColor= */ Color.MAGENTA,
      /* typeface= */ null,
    )
  }

  private companion object {
    /** The [SubtitleStyle] for the user style set by [setYellowOnBlackUserStyle]. */
    val YELLOW_ON_BLACK_SUBTITLE_STYLE: SubtitleStyle =
      SubtitleStyle.Builder()
        .setForegroundColor(Color.YELLOW)
        .setBackgroundColor(Color.BLACK)
        .setEdgeType(SubtitleStyle.EDGE_TYPE_NONE)
        .setEdgeColor(Color.BLACK)
        .setWindowColor(Color.TRANSPARENT)
        .build()

    /** The [SubtitleStyle] for the user style set by [setGreenOnBlueUserStyle]. */
    val GREEN_ON_BLUE_SUBTITLE_STYLE: SubtitleStyle =
      SubtitleStyle.Builder()
        .setForegroundColor(Color.GREEN)
        .setBackgroundColor(Color.BLUE)
        .setEdgeType(SubtitleStyle.EDGE_TYPE_OUTLINE)
        .setEdgeColor(Color.RED)
        .setWindowColor(Color.MAGENTA)
        .build()
  }
}
