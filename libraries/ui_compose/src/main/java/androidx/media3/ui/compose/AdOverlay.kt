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

package androidx.media3.ui.compose

import android.view.ViewGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AdViewProvider
import androidx.media3.common.util.UnstableApi

/**
 * Displays the ad UI container returned by [adViewProvider] so that an ads loader can render ad
 * overlays (such as countdown timers, skip buttons, and companion icons) on top of video playback.
 *
 * Place this composable over the video frame and below the playback controls, matching the full
 * bounds of the player rather than the aspect-ratio-scaled video area.
 *
 * The [ViewGroup] returned by [AdViewProvider.getAdViewGroup] must be a single stable instance
 * shared with the ads loader for the lifetime of the ad playback session (for example, a
 * `FrameLayout` created with the application `Context` in a `ViewModel`, rather than a new view
 * allocated per call or per composition). If [AdOverlay] moves to a new position in the composition
 * or across configuration changes with the same [ViewGroup], the container is re-parented
 * automatically without losing active ad UI state. If [AdViewProvider.getAdViewGroup] returns
 * `null` (for example, for audio-only ads), nothing is displayed.
 *
 * Ad SDKs that render a full-size `WebView` inside the container typically consume touch events, so
 * parent Compose tap handlers (such as toggling playback controls on empty space) will not receive
 * them. Callers using such an ads loader should listen to its ad tap callback (for example,
 * `AdEvent.AdEventType.TAPPED` via `ImaAdsLoader.Builder.setAdEventListener`) to toggle controls
 * when tapping outside ad buttons. Note that full-frame clickthrough or interactive creatives (such
 * as SIMID) may handle taps without emitting that event.
 *
 * @param adViewProvider The [AdViewProvider] passed to the player's ad insertion components.
 * @param modifier The [Modifier] to be applied to the ad overlay container. Defaults to filling the
 *   available size (for example, matching the player bounds inside `Player`'s `ads` slot);
 *   caller-supplied sizing or padding modifiers are applied first and take precedence.
 */
// TODO(b/384890980): Support View-free SIMID video resizing into ContentFrame.
// TODO(b/533387837): Support registering Compose overlays as friendly obstructions.
@UnstableApi
@Composable
fun AdOverlay(adViewProvider: AdViewProvider, modifier: Modifier = Modifier) {
  val adViewGroup = adViewProvider.adViewGroup ?: return
  key(adViewGroup) {
    AndroidView(
      factory = { adViewGroup.apply { (parent as? ViewGroup)?.removeView(this) } },
      modifier = modifier.fillMaxSize(),
    )
  }
}
