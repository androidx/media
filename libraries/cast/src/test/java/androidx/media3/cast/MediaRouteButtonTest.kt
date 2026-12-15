/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.cast

import android.app.Application
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.view.ContextThemeWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.cast.test.R as TestR
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import androidx.mediarouter.media.MediaRouterParams
import androidx.mediarouter.testing.MediaRouterTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.MockitoJUnit
import org.mockito.junit.MockitoRule
import org.mockito.quality.Strictness
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** Unit test for [MediaRouteButton]. */
@RunWith(AndroidJUnit4::class)
class MediaRouteButtonTest {

  @get:Rule val mocks: MockitoRule = MockitoJUnit.rule().strictness(Strictness.STRICT_STUBS)
  val composeTestRule = createComposeRule()
  private val mediaRouterResetRule =
    object : TestWatcher() {
      override fun finished(description: Description?) {
        MediaRouterTestHelper.resetMediaRouter()
      }
    }
  // Ensures the active composition is disposed of and its MediaRouter callbacks are removed before
  // MediaRouterTestHelper resets the static state between tests.
  @get:Rule val ruleChain = RuleChain.outerRule(mediaRouterResetRule).around(composeTestRule)

  @Mock private lateinit var mockCastContext: CastContext
  @Mock private lateinit var mockSessionManager: SessionManager
  @Mock private lateinit var mockCastContextInitializer: Cast.CastContextInitializer

  private lateinit var context: Context
  private lateinit var selector: MediaRouteSelector
  private lateinit var cast: Cast
  private lateinit var castContextTaskCompletionSource: TaskCompletionSource<CastContext>

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    selector = MediaRouteSelector.Builder().addControlCategory("category").build()
    castContextTaskCompletionSource = TaskCompletionSource<CastContext>()
    // Shared defaults are stubbed leniently so STRICT_STUBS won't fail tests that don't use them,
    // while still catching unused stubbings in individual tests.
    lenient()
      .`when`(mockCastContextInitializer.init())
      .thenReturn(castContextTaskCompletionSource.task)
    lenient().`when`(mockCastContext.sessionManager).thenReturn(mockSessionManager)
    lenient().`when`(mockCastContext.mergedSelector).thenReturn(selector)
    cast = Cast.getSingletonInstance(context)
  }

  @After
  fun tearDown() {
    Cast.reset()
  }

  @Test
  fun initializeMediaRouteButton_buttonIsDisplayed() {
    cast = Cast.getSingletonInstance(mockCastContext)
    val buttonContentDescription = context.getString(R.string.media_route_button_disconnected)

    composeTestRule.setContent { MediaRouteButton() }

    composeTestRule.onNodeWithContentDescription(buttonContentDescription).assertIsDisplayed()
  }

  @Test
  fun initializeMediaRouteButton_leavesCompositionBeforeCastInitialization_unregistersMediaRouteSelectorListener() =
    runTest {
      cast.initialize(mockCastContextInitializer)
      var isComposed by mutableStateOf(true)

      composeTestRule.setContent {
        if (isComposed) {
          MediaRouteButtonContainer {}
        }
      }
      composeTestRule.waitForIdle()

      assertThat(cast.hasPendingMediaRouteSelectorListeners()).isTrue()

      isComposed = false
      composeTestRule.waitForIdle()

      assertThat(cast.hasPendingMediaRouteSelectorListeners()).isFalse()
    }

  @Test
  fun initializeMediaRouteButton_asyncInitializationPending_contentIsNotComposed() = runTest {
    cast.initialize(mockCastContextInitializer)
    val isContentComposed = AtomicBoolean(false)
    val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }

    composeTestRule.setContent { MediaRouteButtonContainer(content) }
    composeTestRule.waitForIdle()

    assertThat(isContentComposed.get()).isFalse()
  }

  @Test
  fun initializeMediaRouteButton_alreadyInitialized_contentIsComposed() = runTest {
    cast = Cast.getSingletonInstance(mockCastContext)
    val isContentComposed = AtomicBoolean(false)
    val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }

    composeTestRule.setContent { MediaRouteButtonContainer(content) }
    composeTestRule.waitForIdle()

    assertThat(isContentComposed.get()).isTrue()
  }

  @Test
  fun initializeMediaRouteButton_withSuccessfulInit_contentIsComposed() = runTest {
    cast.initialize(mockCastContextInitializer)
    castContextTaskCompletionSource.setResult(mockCastContext)
    val isContentComposed = AtomicBoolean(false)
    val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }

    composeTestRule.setContent { MediaRouteButtonContainer(content) }
    composeTestRule.waitForIdle()

    assertThat(isContentComposed.get()).isTrue()
  }

  @Test
  fun initializeMediaRouteButton_withFailedInit_onPhone_contentIsComposed() = runTest {
    cast.initialize(mockCastContextInitializer)
    val exception = RuntimeException("Failed to load")
    castContextTaskCompletionSource.setException(exception)
    val isContentComposed = AtomicBoolean(false)
    val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }

    composeTestRule.setContent { MediaRouteButtonContainer(content) }
    composeTestRule.waitForIdle()

    assertThat(cast.castContextLoadFailure).isEqualTo(exception)
    assertThat(isContentComposed.get()).isTrue()
  }

  @Test
  fun initializeMediaRouteButton_asyncInitFailsAfterComposition_recomposesToErrorState() {
    cast.initialize(mockCastContextInitializer)
    val buttonContentDescription = context.getString(R.string.media_route_button_error)
    composeTestRule.setContent { MediaRouteButton() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithContentDescription(buttonContentDescription).assertDoesNotExist()
    val exception = RuntimeException("Failed to load")

    castContextTaskCompletionSource.setException(exception)
    ShadowLooper.idleMainLooper()
    composeTestRule.waitForIdle()

    assertThat(cast.castContextLoadFailure).isEqualTo(exception)
    composeTestRule.onNodeWithContentDescription(buttonContentDescription).assertIsDisplayed()
  }

  @Test
  fun initializeMediaRouteButton_withFailedInit_onTv_contentIsNotComposed() = runTest {
    val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
    shadowOf(uiModeManager).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
    try {
      cast.initialize(mockCastContextInitializer)
      val exception = RuntimeException("Failed to load")
      castContextTaskCompletionSource.setException(exception)
      val isContentComposed = AtomicBoolean(false)
      val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }

      composeTestRule.setContent { MediaRouteButtonContainer(content) }
      composeTestRule.waitForIdle()

      assertThat(cast.castContextLoadFailure).isEqualTo(exception)
      assertThat(isContentComposed.get()).isFalse()
    } finally {
      shadowOf(uiModeManager).setCurrentModeType(Configuration.UI_MODE_TYPE_NORMAL)
    }
  }

  @Test
  fun initializeMediaRouteButton_withFailedInit_onAutomotive_contentIsNotComposed() = runTest {
    val pm = context.packageManager
    shadowOf(pm).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, true)
    try {
      cast.initialize(mockCastContextInitializer)
      val exception = RuntimeException("Failed to load")
      castContextTaskCompletionSource.setException(exception)
      val isContentComposed = AtomicBoolean(false)
      val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }

      composeTestRule.setContent { MediaRouteButtonContainer(content) }
      composeTestRule.waitForIdle()

      assertThat(cast.castContextLoadFailure).isEqualTo(exception)
      assertThat(isContentComposed.get()).isFalse()
    } finally {
      shadowOf(pm).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, false)
    }
  }

  @Test
  fun initializeMediaRouteButton_withFailedInit_onWear_contentIsNotComposed() = runTest {
    val pm = context.packageManager
    shadowOf(pm).setSystemFeature(PackageManager.FEATURE_WATCH, true)
    try {
      cast.initialize(mockCastContextInitializer)
      val exception = RuntimeException("Failed to load")
      castContextTaskCompletionSource.setException(exception)
      val isContentComposed = AtomicBoolean(false)
      val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }

      composeTestRule.setContent { MediaRouteButtonContainer(content) }
      composeTestRule.waitForIdle()

      assertThat(cast.castContextLoadFailure).isEqualTo(exception)
      assertThat(isContentComposed.get()).isFalse()
    } finally {
      shadowOf(pm).setSystemFeature(PackageManager.FEATURE_WATCH, false)
    }
  }

  @Test
  fun initializeMediaRouteButton_withFailedInit_onPhone_showsErrorButtonAndDialog() {
    cast.initialize(mockCastContextInitializer)
    castContextTaskCompletionSource.setException(RuntimeException("Failed to load"))
    val buttonContentDescription = context.getString(R.string.media_route_button_error)
    val state = MediaRouteButtonState()

    composeTestRule.setContent { MediaRouteButton(state = state) }

    composeTestRule.onNodeWithContentDescription(buttonContentDescription).assertIsDisplayed()
    assertThat(state.isPickerVisible).isFalse()

    // Clicking the button opens the CastErrorDialog
    composeTestRule.onNodeWithContentDescription(buttonContentDescription).performClick()
    composeTestRule.waitForIdle()

    assertThat(state.isPickerVisible).isTrue()
    composeTestRule
      .onNodeWithText(context.getString(R.string.media_route_button_error_dialog_title))
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithText(context.getString(R.string.media_route_button_error_dialog_message))
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithText(context.getString(R.string.media_route_button_error_dialog_learn_more))
      .assertIsDisplayed()
    val okButton =
      composeTestRule.onNodeWithText(context.getString(R.string.media_route_button_error_dialog_ok))
    okButton.assertIsDisplayed()

    // Clicking OK dismisses the dialog
    okButton.performClick()
    composeTestRule.waitForIdle()

    assertThat(state.isPickerVisible).isFalse()
    composeTestRule
      .onNodeWithText(context.getString(R.string.media_route_button_error_dialog_title))
      .assertDoesNotExist()
  }

  @Test
  fun initializeMediaRouteButton_withFailedInit_clickLearnMore_startsIntent() {
    cast.initialize(mockCastContextInitializer)
    castContextTaskCompletionSource.setException(RuntimeException("Failed to load"))
    val buttonContentDescription = context.getString(R.string.media_route_button_error)
    val state = MediaRouteButtonState()

    composeTestRule.setContent { MediaRouteButton(state = state) }

    composeTestRule.onNodeWithContentDescription(buttonContentDescription).performClick()
    composeTestRule.waitForIdle()
    assertThat(state.isPickerVisible).isTrue()

    composeTestRule
      .onNodeWithText(context.getString(R.string.media_route_button_error_dialog_learn_more))
      .performClick()
    composeTestRule.waitForIdle()

    assertThat(state.isPickerVisible).isFalse()
    composeTestRule
      .onNodeWithText(context.getString(R.string.media_route_button_error_dialog_title))
      .assertDoesNotExist()

    val shadowApplication = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    val startedIntent: Intent? = shadowApplication.nextStartedActivity
    assertThat(startedIntent).isNotNull()
    assertThat(startedIntent?.action).isEqualTo(Intent.ACTION_VIEW)
    assertThat(startedIntent?.data)
      .isEqualTo(Uri.parse("https://support.google.com/googleplay/answer/9037938"))
  }

  @Test
  fun initializeMediaRouteButton_uninitialized_throwsException() {
    var caughtException: Throwable? = null
    try {
      composeTestRule.setContent { MediaRouteButton() }
    } catch (e: Throwable) {
      caughtException = e
    }

    assertThat(caughtException).isNotNull()
    var isExpectedException = false
    var current: Throwable? = caughtException
    while (current != null) {
      if (
        current is IllegalStateException &&
          current.message?.contains("Must initialize Cast prior to using it") == true
      ) {
        isExpectedException = true
        break
      }
      current = current.cause
    }
    assertThat(isExpectedException).isTrue()
  }

  @Test
  fun initializeMediaRouteButton_onBackgroundThread_throwsException() = runTest {
    cast = Cast.getSingletonInstance(mockCastContext)
    val isContentComposed = AtomicBoolean(false)
    val content: @Composable MediaRouterState.() -> Unit = { isContentComposed.set(true) }
    var caughtException: Throwable? = null

    val job =
      launch(Dispatchers.Default) {
        try {
          composeTestRule.setContent { MediaRouteButtonContainer(content) }
        } catch (t: Throwable) {
          caughtException = t
        }
      }
    job.join()

    assertThat(caughtException).isNotNull()
    assertThat(isContentComposed.get()).isFalse()
  }

  @Test
  fun resolveDialogTheme_withOpaqueAttributes_returnsZero() {
    val themedContext = ContextThemeWrapper(context, TestR.style.Theme_Test_Opaque)

    val theme = resolveDialogTheme(themedContext)

    assertThat(theme).isEqualTo(0)
  }

  @Test
  fun resolveDialogTheme_withTranslucentPrimary_returnsFallbackTheme() {
    val themedContext = ContextThemeWrapper(context, TestR.style.Theme_Test_TranslucentPrimary)

    val theme = resolveDialogTheme(themedContext)

    assertThat(theme).isEqualTo(R.style.AppThemeDialog)
  }

  @Test
  fun resolveDialogTheme_withDefaultAppCompatTheme_returnsZero() {
    val themedContext = ContextThemeWrapper(context, TestR.style.Theme_Default_AppCompat)

    val theme = resolveDialogTheme(themedContext)

    assertThat(theme).isEqualTo(0)
  }

  @Test
  fun resolveDialogTheme_withDefaultMaterial3Theme_returnsZero() {
    val themedContext = ContextThemeWrapper(context, TestR.style.Theme_Default_material3)

    val theme = resolveDialogTheme(themedContext)

    assertThat(theme).isEqualTo(0)
  }

  @Test
  fun resolveDialogTheme_withDefaultMaterialComponentsTheme_returnsZero() {
    val themedContext = ContextThemeWrapper(context, TestR.style.Theme_Default_material_components)

    val theme = resolveDialogTheme(themedContext)

    assertThat(theme).isEqualTo(0)
  }

  @Test
  fun resolveDialogTheme_withNoPrimaryColorAttributes_returnsFallbackTheme() {
    val themedContext =
      ContextThemeWrapper(context, TestR.style.Theme_Test_NoPrimaryColorAttributes)

    val theme = resolveDialogTheme(themedContext)

    assertThat(theme).isEqualTo(R.style.AppThemeDialog)
  }

  @Test
  fun rememberMediaRouteButtonState_returnsInitialState() {
    lateinit var state: MediaRouteButtonState

    composeTestRule.setContent { state = rememberMediaRouteButtonState() }

    assertThat(state.isPickerVisible).isFalse()
  }

  @Test
  fun mediaRouteButton_click_updatesDialogStateToTrue() {
    cast = Cast.getSingletonInstance(mockCastContext)
    val buttonContentDescription = context.getString(R.string.media_route_button_disconnected)
    val state = MediaRouteButtonState()
    composeTestRule.setContent { MediaRouteButton(state = state) }
    assertThat(state.isPickerVisible).isFalse()

    composeTestRule.onNodeWithContentDescription(buttonContentDescription).performClick()
    composeTestRule.waitForIdle()

    assertThat(state.isPickerVisible).isTrue()
    val dialog = ShadowDialog.getLatestDialog()
    dialog?.dismiss()
    composeTestRule.waitForIdle()
  }

  @Test
  fun mediaRouteButton_clickAndDismiss_updatesDialogState() {
    cast = Cast.getSingletonInstance(mockCastContext)
    val buttonContentDescription = context.getString(R.string.media_route_button_disconnected)
    val state = MediaRouteButtonState()
    composeTestRule.setContent { MediaRouteButton(state = state) }

    composeTestRule.onNodeWithContentDescription(buttonContentDescription).performClick()
    composeTestRule.waitForIdle()
    val dialog = ShadowDialog.getLatestDialog()
    assertThat(dialog).isNotNull()
    dialog.dismiss()
    composeTestRule.waitForIdle()

    assertThat(state.isPickerVisible).isFalse()
  }

  @Test
  @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
  fun mediaRouteButton_clickWithOutputSwitcherAndMediaTransferEnabled_launchesOutputSwitcher() {
    cast = Cast.getSingletonInstance(mockCastContext)
    registerSystemOutputSwitcherReceiver()
    MediaRouter.getInstance(context).routerParams =
      MediaRouterParams.Builder()
        .setOutputSwitcherEnabled(true)
        .setMediaTransferReceiverEnabled(true)
        .build()
    val buttonContentDescription = context.getString(R.string.media_route_button_disconnected)
    val state = MediaRouteButtonState()
    composeTestRule.setContent { MediaRouteButton(state = state) }

    composeTestRule.onNodeWithContentDescription(buttonContentDescription).performClick()
    composeTestRule.waitForIdle()

    assertThat(state.isPickerVisible).isFalse()
    assertThat(ShadowDialog.getLatestDialog()).isNull()
    val broadcastIntents = shadowOf(context as Application).broadcastIntents
    assertThat(broadcastIntents.map { it.action })
      .contains("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
  }

  @Test
  @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
  fun mediaRouteButton_clickWithOutputSwitcherEnabledAndMediaTransferDisabled_showsInAppDialog() {
    cast = Cast.getSingletonInstance(mockCastContext)
    registerSystemOutputSwitcherReceiver()
    MediaRouter.getInstance(context).routerParams =
      MediaRouterParams.Builder()
        .setOutputSwitcherEnabled(true)
        .setMediaTransferReceiverEnabled(false)
        .build()
    val buttonContentDescription = context.getString(R.string.media_route_button_disconnected)
    val state = MediaRouteButtonState()
    composeTestRule.setContent { MediaRouteButton(state = state) }

    composeTestRule.onNodeWithContentDescription(buttonContentDescription).performClick()
    composeTestRule.waitForIdle()

    assertThat(state.isPickerVisible).isTrue()
    val dialog = ShadowDialog.getLatestDialog()
    assertThat(dialog).isNotNull()
    assertThat(shadowOf(context as Application).broadcastIntents).isEmpty()
    dialog.dismiss()
    composeTestRule.waitForIdle()
  }

  private fun registerSystemOutputSwitcherReceiver() {
    val shadowPackageManager = shadowOf(context.packageManager)
    val componentName =
      ComponentName("com.android.systemui", "com.android.systemui.MediaOutputDialogReceiver")
    val applicationInfo =
      ApplicationInfo().apply {
        packageName = "com.android.systemui"
        flags = ApplicationInfo.FLAG_SYSTEM
      }
    val activityInfo =
      ActivityInfo().apply {
        packageName = componentName.packageName
        name = componentName.className
        this.applicationInfo = applicationInfo
      }
    shadowPackageManager.addOrUpdateReceiver(activityInfo)
    shadowPackageManager.addIntentFilterForReceiver(
      componentName,
      IntentFilter("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG"),
    )
  }
}
