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

import androidx.annotation.IntDef

/**
 * Which styling embedded within cues [Subtitles] applies. One of [EMBEDDED_STYLING_ALL],
 * [EMBEDDED_STYLING_NO_FONT_SIZES] or [EMBEDDED_STYLING_NONE].
 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.TYPE)
@MustBeDocumented
@IntDef(EMBEDDED_STYLING_ALL, EMBEDDED_STYLING_NO_FONT_SIZES, EMBEDDED_STYLING_NONE)
internal annotation class EmbeddedStyling

/** Applies all styling embedded within cues. */
internal const val EMBEDDED_STYLING_ALL = 0

/**
 * Applies styling embedded within cues, except font sizes:
 * [Cue.textSize][androidx.media3.common.text.Cue.textSize] and
 * [AbsoluteSizeSpan][android.text.style.AbsoluteSizeSpan] and
 * [RelativeSizeSpan][android.text.style.RelativeSizeSpan] spans are ignored.
 */
internal const val EMBEDDED_STYLING_NO_FONT_SIZES = 1

/**
 * Ignores styling embedded within cues:
 * [Cue.windowColor][androidx.media3.common.text.Cue.windowColor],
 * [Cue.textSize][androidx.media3.common.text.Cue.textSize] and all text spans except
 * [LanguageFeatureSpan][androidx.media3.common.text.LanguageFeatureSpan] instances (such as ruby
 * text), which aren't styling.
 */
internal const val EMBEDDED_STYLING_NONE = 2
