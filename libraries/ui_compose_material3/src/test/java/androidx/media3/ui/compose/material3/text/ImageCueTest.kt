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

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.media3.common.text.Cue
import androidx.media3.ui.compose.material3.R
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [ImageCue]. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ImageCueTest {

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun imageCue_rendersBitmap() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue = Cue.Builder().setBitmap(bitmap).build()

    setContent { ImageCue(cue = cue, viewportSize = IntSize(200, 150)) }

    onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue)).assertExists()
  }

  @Test
  fun textCue_doesNotRender() = runComposeUiTest {
    val cue = Cue.Builder().setText("Hello").build()

    setContent { ImageCue(cue = cue, viewportSize = IntSize(200, 150)) }

    onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
      .assertDoesNotExist()
  }

  @Test
  fun intrinsicSize_unsetBounds() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue = Cue.Builder().setBitmap(bitmap).build()

    setContent { ImageCue(cue = cue, viewportSize = IntSize(200, 150)) }

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    assertThat(node.size.width).isEqualTo(50)
    assertThat(node.size.height).isEqualTo(20)
  }

  @Test
  fun relativeWidthOnly_maintainsAspectRatio() = runComposeUiTest {
    val bitmap = createBitmap(50, 20) // 5:2 aspect ratio
    val cue = Cue.Builder().setBitmap(bitmap).setSize(0.5f).build()

    setContent { ImageCue(cue = cue, viewportSize = IntSize(200, 150)) }

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    assertThat(node.size.width).isEqualTo(100) // 200 * 0.5
    assertThat(node.size.height).isEqualTo(40) // Proportional to 5:2
  }

  @Test
  fun explicitWidthAndHeight_disregardsAspectRatio() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue = Cue.Builder().setBitmap(bitmap).setSize(0.5f).setBitmapHeight(0.2f).build()

    setContent { ImageCue(cue = cue, viewportSize = IntSize(200, 150)) }

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    assertThat(node.size.width).isEqualTo(100) // 200 * 0.5
    assertThat(node.size.height).isEqualTo(30) // 150 * 0.2
  }

  @Test
  fun relativeHeightOnly_fallsBackToIntrinsicWidth_disregardsAspectRatio() = runComposeUiTest {
    val bitmap = createBitmap(50, 20)
    val cue = Cue.Builder().setBitmap(bitmap).setBitmapHeight(0.5f).build()

    setContent { ImageCue(cue = cue, viewportSize = IntSize(200, 150)) }

    val node =
      onNodeWithContentDescription(context.getString(R.string.subtitle_bitmap_cue))
        .fetchSemanticsNode()
    assertThat(node.size.width).isEqualTo(50) // Intrinsic width
    assertThat(node.size.height).isEqualTo(75) // 150 * 0.5
  }
}
