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
package androidx.media3.decoder.av1

import android.content.Context
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.media3.common.Flags
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.test.utils.BindFlag
import androidx.media3.test.utils.HostActivity
import androidx.media3.test.utils.Media3FlagsRule
import androidx.media3.test.utils.R
import androidx.media3.test.utils.awaitPlaybackState
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider.getApplicationContext
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameter
import org.junit.runners.Parameterized.Parameters

/**
 * 10-bit HDR AV1 playback tests using [Libdav1dVideoRenderer] and unified [Dav1dCodecAdapter].
 *
 * Dav1dDecoder rejects 10-bit output in VIDEO_OUTPUT_MODE_YUV (VideoDecoderGLSurfaceView), so
 * output buffer renderer tests are omitted here.
 */
@RunWith(Parameterized::class)
class Av1Hdr10PlaybackTest {

  @get:Rule val flagsRule = Media3FlagsRule(this)

  @Parameter(0)
  @JvmField
  @BindFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
  var isUnifiedMode: Boolean = false

  @Before
  fun setUp() {
    assertWithMessage("Dav1d library not available").that(Dav1dLibrary.isAvailable()).isTrue()
  }

  @Test
  fun play_withoutOutput_completesSuccessfully() {
    runPlayback(surface = null)
  }

  // P010 (10-bit surface rendering) requires API 31+, but pre-API-33 emulator EGL_emulation
  // does not support HAL_PIXEL_FORMAT_YCBCR_P010 (0x36) and aborts surfaceflinger.
  @Test
  @SdkSuppress(minSdkVersion = 33)
  fun play_withSurface_completesSuccessfully() {
    runPlaybackOnHostSurface()
  }

  private fun runPlaybackOnHostSurface() {
    ActivityScenario.launch(HostActivity::class.java).use { scenario ->
      val surfaceDeferred = CompletableDeferred<Surface>()
      scenario.onActivity { activity ->
        val hostSurfaceView = activity.findViewById<SurfaceView>(R.id.surface_view)
        val currentSurface = hostSurfaceView.holder.surface
        if (currentSurface != null && currentSurface.isValid) {
          surfaceDeferred.complete(currentSurface)
        } else {
          hostSurfaceView.holder.addCallback(
            object : SurfaceHolder.Callback {
              override fun surfaceCreated(holder: SurfaceHolder) {
                holder.removeCallback(this)
                surfaceDeferred.complete(holder.surface)
              }

              override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int,
              ) {}

              override fun surfaceDestroyed(holder: SurfaceHolder) {}
            }
          )
        }
      }
      val validSurface = runBlocking { withTimeout(10_000) { surfaceDeferred.await() } }
      runPlayback(validSurface)
    }
  }

  private fun runPlayback(surface: Surface?) {
    runBlocking(Dispatchers.Main) {
      val context = getApplicationContext<Context>()
      val renderersFactory =
        DefaultRenderersFactory(context)
          .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
      var initializedDecoderName: String? = null
      val player = ExoPlayer.Builder(context).setRenderersFactory(renderersFactory).build()
      val processedOutputBufferCount =
        try {
          player.addAnalyticsListener(
            object : AnalyticsListener {
              override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
              ) {
                initializedDecoderName = decoderName
              }
            }
          )
          if (surface != null) {
            player.setVideoSurface(surface)
          }
          // Clip 10-bit HDR to 200ms to keep software AV1 decode fast on emulators.
          val mediaItem =
            MediaItem.Builder()
              .setUri(HDR10_AV1_URI)
              .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                  .setEndPositionMs(CLIP_END_POSITION_MS)
                  .build()
              )
              .build()
          player.setMediaItem(mediaItem)
          player.prepare()
          player.play()
          player.awaitPlaybackState(Player.STATE_ENDED)
          val counters = player.videoDecoderCounters
          if (surface != null) {
            counters?.renderedOutputBufferCount ?: 0
          } else {
            (counters?.renderedOutputBufferCount ?: 0) + (counters?.skippedOutputBufferCount ?: 0)
          }
        } finally {
          player.release()
        }

      assertThat(processedOutputBufferCount).isAtLeast(1)
      assertThat(initializedDecoderName)
        .isEqualTo(if (isUnifiedMode) Dav1dCodecInfo.NAME else "libdav1d")
    }
  }

  companion object {
    private const val HDR10_AV1_URI = "asset:///media/mp4/hdr10-av1.mp4"
    private const val CLIP_END_POSITION_MS = 200L

    @JvmStatic
    @Parameters(name = "unified={0}")
    fun params(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
  }
}
