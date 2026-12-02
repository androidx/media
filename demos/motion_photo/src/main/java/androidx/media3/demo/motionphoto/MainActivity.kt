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
package androidx.media3.demo.motionphoto

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.media3.demo.motionphoto.data.MotionPhotoSamples
import androidx.media3.demo.motionphoto.layout.MotionPhotoScreen
import androidx.media3.demo.motionphoto.layout.SampleChooserScreen
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent { MotionPhotoDemo(modifier = Modifier.fillMaxSize()) }
  }
}

@Composable
private fun MotionPhotoDemo(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val isDarkTheme = isSystemInDarkTheme()
  val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

  val activity = context as? ComponentActivity
  LaunchedEffect(isDarkTheme) { activity?.enableEdgeToEdge() }

  val colorScheme =
    when {
      supportsDynamicColor && isDarkTheme -> dynamicDarkColorScheme(context)
      supportsDynamicColor && !isDarkTheme -> dynamicLightColorScheme(context)
      isDarkTheme -> darkColorScheme()
      else -> lightColorScheme()
    }

  val samples = MotionPhotoSamples.items
  var selectedMediaId by rememberSaveable { mutableStateOf(samples.first().mediaId) }

  MaterialTheme(colorScheme = colorScheme) {
    val navController = rememberNavController()
    NavHost(
      navController = navController,
      startDestination = ROUTE_SAMPLE_CHOOSER,
      modifier = modifier,
      enterTransition = { EnterTransition.None },
      exitTransition = { ExitTransition.None },
    ) {
      composable(ROUTE_SAMPLE_CHOOSER) {
        SampleChooserScreen(
          samples = samples,
          onSampleClick = { selectedItem ->
            selectedMediaId = selectedItem.mediaId
            navController.navigate(ROUTE_MOTION_PHOTO_PLAYER) { launchSingleTop = true }
          },
        )
      }
      composable(ROUTE_MOTION_PHOTO_PLAYER) {
        val selectedItem = samples.firstOrNull { it.mediaId == selectedMediaId }
        if (selectedItem != null) {
          MotionPhotoScreen(
            mediaItem = selectedItem,
            onBackClick = {
              navController.popBackStack(ROUTE_MOTION_PHOTO_PLAYER, inclusive = true)
            },
          )
        }
      }
    }
  }
}

private const val ROUTE_SAMPLE_CHOOSER = "sample_chooser"
private const val ROUTE_MOTION_PHOTO_PLAYER = "motion_photo_player"
