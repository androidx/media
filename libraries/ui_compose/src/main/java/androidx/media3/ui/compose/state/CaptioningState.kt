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
import android.view.accessibility.CaptioningManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.text.SubtitleStyle
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.awaitCancellation

/**
 * Remembers the value of [CaptioningState] created based on the current [Context] and launches a
 * coroutine to listen to changes of the user's system caption preferences. If the [Context] changes
 * between compositions, produces and remembers a new value.
 */
@UnstableApi
@Composable
fun rememberCaptioningState(): CaptioningState {
  val context = LocalContext.current
  val captioningState = remember(context) { CaptioningState(context) }
  LaunchedEffect(captioningState) { captioningState.observe() }
  return captioningState
}

/**
 * State holder that converts [CaptioningManager.CaptioningChangeListener] events into States of the
 * user's system caption preferences.
 *
 * @param context The [Context] used to get the [CaptioningManager].
 * @property subtitleStyle The [SubtitleStyle] from [CaptioningManager.getUserStyle], or
 *   [SubtitleStyle.DEFAULT] if [CaptioningManager] isn't available.
 * @property fontScale The font scale from [CaptioningManager.getFontScale], where 1 is the default
 *   size, or 1 if [CaptioningManager] isn't available. Unlike [CaptioningManager.getFontScale],
 *   which returns any value stored in the system settings unchecked, this is also 1 if that value
 *   isn't positive and finite.
 */
@Stable
@UnstableApi
class CaptioningState(context: Context) {
  private val captioningManager: CaptioningManager? =
    context.getSystemService(CaptioningManager::class.java)

  var subtitleStyle: SubtitleStyle by mutableStateOf(userSubtitleStyle())
    private set

  var fontScale: Float by mutableFloatStateOf(sanitizeFontScale(captioningManager?.fontScale))
    private set

  /**
   * Subscribes to updates from [CaptioningManager] to update the [subtitleStyle] and [fontScale]
   * states.
   *
   * @return Nothing This function never returns normally. It will either continue indefinitely or
   *   terminate due to an exception or cancellation, also when [CaptioningManager] isn't available.
   */
  suspend fun observe(): Nothing {
    val captioningManager = captioningManager ?: awaitCancellation()
    val listener =
      object : CaptioningManager.CaptioningChangeListener() {
        override fun onUserStyleChanged(userStyle: CaptioningManager.CaptionStyle) {
          subtitleStyle = SubtitleStyle.fromCaptionStyle(userStyle)
        }

        override fun onFontScaleChanged(fontScale: Float) {
          this@CaptioningState.fontScale = sanitizeFontScale(fontScale)
        }
      }
    captioningManager.addCaptioningChangeListener(listener)
    try {
      // Re-read the preferences in case they changed before the listener was added.
      subtitleStyle = userSubtitleStyle()
      fontScale = sanitizeFontScale(captioningManager.fontScale)
      // Keeps the listener registered until the coroutine is cancelled.
      awaitCancellation()
    } finally {
      captioningManager.removeCaptioningChangeListener(listener)
    }
  }

  private fun userSubtitleStyle(): SubtitleStyle =
    captioningManager?.let { SubtitleStyle.fromCaptionStyle(it.userStyle) } ?: SubtitleStyle.DEFAULT

  private fun sanitizeFontScale(fontScale: Float?): Float =
    fontScale?.takeIf { it > 0f && it.isFinite() } ?: 1f
}
