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

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.media3.common.AdViewProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Unit test for [AdOverlay]. */
@RunWith(AndroidJUnit4::class)
class AdOverlayTest {

  @get:Rule val composeTestRule = createComposeRule()

  private val appContext: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun adOverlay_mounted_attachesAdViewGroupToViewHierarchy() {
    val adViewGroup = FrameLayout(appContext)
    val adViewProvider = AdViewProvider { adViewGroup }

    composeTestRule.setContent { AdOverlay(adViewProvider, Modifier.size(200.dp)) }

    assertThat(adViewGroup.parent).isNotNull()
    assertThat(adViewGroup.isAttachedToWindow).isTrue()
  }

  @Test
  fun adOverlay_nullAdViewGroup_rendersWithoutAttaching() {
    val adViewProvider = AdViewProvider { null }

    composeTestRule.setContent {
      AdOverlay(adViewProvider, Modifier.size(200.dp).testTag("adOverlay"))
    }

    composeTestRule.onNodeWithTag("adOverlay").assertDoesNotExist()
  }

  @Test
  fun adOverlay_adViewGroupBecomesNull_detachesPreviousAdViewGroup() {
    val adViewGroup = FrameLayout(appContext)
    var activeProvider by mutableStateOf(AdViewProvider { adViewGroup })
    composeTestRule.setContent {
      AdOverlay(activeProvider, Modifier.size(200.dp).testTag("adOverlay"))
    }
    assertThat(adViewGroup.parent).isNotNull()

    activeProvider = AdViewProvider { null }
    composeTestRule.waitForIdle()

    assertThat(adViewGroup.parent).isNull()
    assertThat(adViewGroup.isAttachedToWindow).isFalse()
    composeTestRule.onNodeWithTag("adOverlay").assertDoesNotExist()
  }

  @Test
  fun adOverlay_removedFromComposition_detachesAdViewGroup() {
    val adViewGroup = FrameLayout(appContext)
    val adViewProvider = AdViewProvider { adViewGroup }
    var showOverlay by mutableStateOf(true)
    composeTestRule.setContent {
      if (showOverlay) {
        AdOverlay(adViewProvider, Modifier.size(200.dp))
      }
    }
    assertThat(adViewGroup.parent).isNotNull()

    showOverlay = false
    composeTestRule.waitForIdle()

    assertThat(adViewGroup.parent).isNull()
    assertThat(adViewGroup.isAttachedToWindow).isFalse()
  }

  @Test
  fun adOverlay_movedToEarlierSlot_reparentsAdViewGroupWithChildren() {
    val adViewGroup = FrameLayout(appContext)
    val adViewProvider = AdViewProvider { adViewGroup }
    val childView = View(appContext)
    adViewGroup.addView(childView)
    var inFirstSlot by mutableStateOf(false)
    composeTestRule.setContent {
      Box {
        if (inFirstSlot) {
          AdOverlay(adViewProvider, Modifier.size(200.dp))
        }
        if (!inFirstSlot) {
          AdOverlay(adViewProvider, Modifier.size(100.dp))
        }
      }
    }
    val initialParent = adViewGroup.parent

    inFirstSlot = true
    composeTestRule.waitForIdle()

    assertThat(adViewGroup.parent).isNotNull()
    assertThat(adViewGroup.parent).isNotSameInstanceAs(initialParent)
    assertThat(adViewGroup.isAttachedToWindow).isTrue()
    assertThat(childView.parent).isSameInstanceAs(adViewGroup)
  }

  @Test
  fun adOverlay_adViewProviderReplaced_detachesOldAndAttachesNewAdViewGroup() {
    val adViewGroup1 = FrameLayout(appContext)
    val adViewGroup2 = FrameLayout(appContext)
    val provider1 = AdViewProvider { adViewGroup1 }
    val provider2 = AdViewProvider { adViewGroup2 }
    var activeProvider by mutableStateOf(provider1)
    composeTestRule.setContent { AdOverlay(activeProvider, Modifier.size(200.dp)) }

    activeProvider = provider2
    composeTestRule.waitForIdle()

    assertThat(adViewGroup1.parent).isNull()
    assertThat(adViewGroup2.parent).isNotNull()
    assertThat(adViewGroup2.isAttachedToWindow).isTrue()
  }

  @Test
  fun adOverlay_providerReplacedWithSameViewGroup_keepsParent() {
    val adViewGroup = FrameLayout(appContext)
    var activeProvider by mutableStateOf(AdViewProvider { adViewGroup })
    composeTestRule.setContent { AdOverlay(activeProvider, Modifier.size(200.dp)) }
    val initialParent = adViewGroup.parent

    activeProvider = AdViewProvider { adViewGroup }
    composeTestRule.waitForIdle()

    assertThat(adViewGroup.parent).isNotNull()
    assertThat(adViewGroup.parent).isSameInstanceAs(initialParent)
    assertThat(adViewGroup.isAttachedToWindow).isTrue()
  }
}
