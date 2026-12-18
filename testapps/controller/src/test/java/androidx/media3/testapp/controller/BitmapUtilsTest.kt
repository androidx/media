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
package androidx.media3.testapp.controller

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Unit tests for [BitmapUtils]. */
@RunWith(AndroidJUnit4::class)
class BitmapUtilsTest {

  @Test
  fun convertDrawable_wideExtremeAspectRatio_clampsHeightToOne() {
    val resources = ApplicationProvider.getApplicationContext<Context>().resources
    val iconSize = resources.getDimensionPixelSize(R.dimen.app_icon_size)
    val source = Bitmap.createBitmap(/* width= */ 10000, /* height= */ 1, Bitmap.Config.ARGB_8888)
    val drawable = BitmapDrawable(resources, source)

    val scaled = BitmapUtils.convertDrawable(resources, drawable, downScale = true)

    assertThat(scaled.width).isEqualTo(iconSize)
    assertThat(scaled.height).isEqualTo(1)
  }

  @Test
  fun convertDrawable_tallExtremeAspectRatio_clampsWidthToOne() {
    val resources = ApplicationProvider.getApplicationContext<Context>().resources
    val iconSize = resources.getDimensionPixelSize(R.dimen.app_icon_size)
    val source = Bitmap.createBitmap(/* width= */ 1, /* height= */ 10000, Bitmap.Config.ARGB_8888)
    val drawable = BitmapDrawable(resources, source)

    val scaled = BitmapUtils.convertDrawable(resources, drawable, downScale = true)

    assertThat(scaled.width).isEqualTo(1)
    assertThat(scaled.height).isEqualTo(iconSize)
  }
}
