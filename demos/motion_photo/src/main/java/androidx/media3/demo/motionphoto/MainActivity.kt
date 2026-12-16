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
import androidx.activity.viewModels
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.demo.motionphoto.layout.MotionPhotoGridScreen
import androidx.media3.demo.motionphoto.layout.MotionPhotoScreen
import androidx.media3.demo.motionphoto.viewmodel.MotionPhotoPlayerViewModel
import androidx.media3.demo.motionphoto.viewmodel.MotionPhotoViewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

class MainActivity : ComponentActivity() {
  private val viewModel: MotionPhotoViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent { MotionPhotoDemo(viewModel = viewModel, modifier = Modifier.fillMaxSize()) }
  }
}

@Composable
private fun MotionPhotoDemo(viewModel: MotionPhotoViewModel, modifier: Modifier = Modifier) {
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

  MaterialTheme(colorScheme = colorScheme) {
    val navController = rememberNavController()
    NavHost(
      navController = navController,
      startDestination = ROUTE_MOTION_PHOTO_GRID,
      modifier = modifier,
      enterTransition = { EnterTransition.None },
      exitTransition = { ExitTransition.None },
    ) {
      composable(ROUTE_MOTION_PHOTO_GRID) {
        MotionPhotoGridScreen(
          viewModel = viewModel,
          onMotionPhotoClick = { selectedItem ->
            viewModel.selectMediaItem(selectedItem)
            navController.navigate(ROUTE_MOTION_PHOTO_PLAYER) { launchSingleTop = true }
          },
        )
      }
      composable(ROUTE_MOTION_PHOTO_PLAYER) { backStackEntry ->
        val selectedItem = viewModel.selectedMediaItem.collectAsStateWithLifecycle().value
        if (selectedItem != null) {
          val playerViewModel =
            remember(backStackEntry) {
              ViewModelProvider(backStackEntry)[MotionPhotoPlayerViewModel::class.java]
            }
          MotionPhotoScreen(
            mediaItem = selectedItem,
            playerViewModel = playerViewModel,
            onBackClick = {
              navController.popBackStack(ROUTE_MOTION_PHOTO_PLAYER, inclusive = true)
            },
          )
        } else {
          LaunchedEffect(Unit) {
            navController.popBackStack(ROUTE_MOTION_PHOTO_PLAYER, inclusive = true)
          }
        }
      }
    }
  }
}

private const val ROUTE_MOTION_PHOTO_GRID = "motion_photo_grid"
private const val ROUTE_MOTION_PHOTO_PLAYER = "motion_photo_player"
