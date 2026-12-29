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

package androidx.media3.ui.compose.material3.text

import androidx.media3.common.text.SubtitleStyle
import androidx.media3.ui.compose.state.CaptioningState

/** Contains the default values used by [Subtitles]. */
internal object SubtitlesDefaults {

  /** Returns the user's system caption style from [captioningState]. */
  fun style(captioningState: CaptioningState): SubtitleStyle = captioningState.subtitleStyle

  /** Returns the user's system caption font scale from [captioningState]. */
  fun fontScale(captioningState: CaptioningState): Float = captioningState.fontScale
}
