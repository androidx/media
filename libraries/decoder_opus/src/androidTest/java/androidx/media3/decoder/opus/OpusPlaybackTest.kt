/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.decoder.opus

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Flags
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.test.utils.CapturingAudioSink
import androidx.media3.test.utils.DumpFileAsserts
import androidx.media3.test.utils.Media3FlagsRule
import androidx.media3.test.utils.awaitPlaybackState
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.testing.junit.testparameterinjector.KotlinTestParameters.namedTestValues
import com.google.testing.junit.testparameterinjector.TestParameter
import com.google.testing.junit.testparameterinjector.TestParameterInjector
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import org.junit.Ignore

/** Playback tests using [LibopusAudioRenderer] and unified [LibopusCodecAdapter]. */
@Ignore("Fails on gradle: b/396659095")
@RunWith(TestParameterInjector::class)
class OpusPlaybackTest {

  @get:Rule val flagsRule = Media3FlagsRule(this)

  @Before
  fun setUp() {
    assertWithMessage("Opus library not available").that(OpusLibrary.isAvailable()).isTrue()
  }

  @Test
  fun play_withOpusUri_completesSuccessfully(
    @TestParameter isUnifiedMode: Boolean,
    @TestParameter
    file: String =
      namedTestValues(
        "BEAR_OPUS" to "mka/bear-opus.mka",
        "BEAR_OPUS_NEGATIVE_GAIN" to "mka/bear-opus-negative-gain.mka",
        "OPUS_5POINT1" to "mka/opus-5.1.mka",
      ),
  ) {
    assumeTrue("Dump files were generated for x86_64", System.getProperty("os.arch") == "x86_64")
    if (isUnifiedMode) {
      Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
    } else {
      Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
    }
    runBlocking(Dispatchers.Main) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val capturingAudioSink = CapturingAudioSink.create()
      val renderersFactory =
        object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
              context: Context,
              enableFloatOutput: Boolean,
              enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = capturingAudioSink
          }
          .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
      var initializedDecoderName: String? = null
      val player = ExoPlayer.Builder(context).setRenderersFactory(renderersFactory).build()

      try {
        player.addAnalyticsListener(
          object : AnalyticsListener {
            override fun onAudioDecoderInitialized(
              eventTime: AnalyticsListener.EventTime,
              decoderName: String,
              initializedTimestampMs: Long,
              initializationDurationMs: Long,
            ) {
              initializedDecoderName = decoderName
            }
          }
        )
        player.setMediaItem(MediaItem.fromUri("asset:///media/$file"))
        player.prepare()
        player.play()
        player.awaitPlaybackState(Player.STATE_ENDED)
      } finally {
        player.release()
      }

      if (isUnifiedMode) {
        assertThat(initializedDecoderName).isEqualTo(LibopusCodecInfo.NAME)
      } else {
        assertThat(initializedDecoderName).startsWith("libopus")
      }
      DumpFileAsserts.assertOutput(
        context,
        capturingAudioSink,
        "audiosinkdumps/$file.audiosink.dump",
      )
    }
  }

  @Test
  fun play_withOggAndMp4OpusContainers_decodesExpectedPcmAt48kHz(
    @TestParameter
    file: String =
      namedTestValues(
        "OGG_OPUS" to "ogg/bear.opus",
        "MP4_OPUS_EDIT_LIST" to "mp4/sample_opus.mp4",
        "MP4_OPUS_16KHZ_CONTAINER_RATE" to "mp4/sample_opus_fragmented.mp4",
      )
  ) {
    runBlocking(Dispatchers.Main) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val mediaUri = "asset:///media/$file"

      Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val legacyRun = playAndCapture(context, mediaUri)
      Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val unifiedRun = playAndCapture(context, mediaUri)

      assertThat(legacyRun.decoderName).startsWith("libopus")
      assertThat(unifiedRun.decoderName).isEqualTo(LibopusCodecInfo.NAME)
      assertThat(legacyRun.configuredFormat?.sampleRate).isEqualTo(48_000)
      assertThat(unifiedRun.configuredFormat?.sampleRate).isEqualTo(48_000)
      assertThat(unifiedRun.pcmBytes.size).isGreaterThan(0)
      if (file == "mp4/sample_opus.mp4") {
        // Sample 0 at -6500 us decodes to 480 frames (312 pre-skip + 168 audible stereo 16-bit
        // frames = 672 bytes); unified mode preserves those 168 audible frames.
        val sampleZeroAudibleBytes = (480 - 312) * 2 * 2
        assertThat(unifiedRun.pcmBytes.size)
          .isEqualTo(legacyRun.pcmBytes.size + sampleZeroAudibleBytes)
        assertThat(
            unifiedRun.pcmBytes.copyOfRange(sampleZeroAudibleBytes, unifiedRun.pcmBytes.size)
          )
          .isEqualTo(legacyRun.pcmBytes)
      } else {
        assertThat(unifiedRun.pcmBytes).isEqualTo(legacyRun.pcmBytes)
      }
    }
  }

  @Test
  fun play_withFloatOutputEnabled_configuresSinkWithFloatPcmAt48kHz() =
    runBlocking(Dispatchers.Main) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val uri = "asset:///media/mka/bear-opus.mka"

      Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val legacyResult =
        recordPlayback(context, enableFloatOutput = true) { player ->
          player.setMediaItem(MediaItem.fromUri(uri))
          player.prepare()
          player.play()
          player.awaitPlaybackState(Player.STATE_ENDED)
        }
      Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val unifiedResult =
        recordPlayback(context, enableFloatOutput = true) { player ->
          player.setMediaItem(MediaItem.fromUri(uri))
          player.prepare()
          player.play()
          player.awaitPlaybackState(Player.STATE_ENDED)
        }

      assertThat(legacyResult.decoderName).startsWith("libopus")
      assertThat(unifiedResult.decoderName).isEqualTo(LibopusCodecInfo.NAME)
      assertThat(legacyResult.configuredFormat?.pcmEncoding).isEqualTo(C.ENCODING_PCM_FLOAT)
      assertThat(unifiedResult.configuredFormat?.pcmEncoding).isEqualTo(C.ENCODING_PCM_FLOAT)
      assertThat(legacyResult.configuredFormat?.sampleRate).isEqualTo(48_000)
      assertThat(unifiedResult.configuredFormat?.sampleRate).isEqualTo(48_000)
      assertThat(unifiedResult.pcmBytes).isNotEmpty()
      assertThat(unifiedResult.pcmBytes).isEqualTo(legacyResult.pcmBytes)
    }

  @Test
  fun play_afterStartMidStreamAndSeekToZeroInUnifiedMode_matchesLinearPlayFromZero(
    @TestParameter
    file: String =
      namedTestValues(
        "MKA_OPUS" to "mka/bear-opus.mka",
        "MP4_OPUS_EDIT_LIST" to "mp4/sample_opus.mp4",
      )
  ) {
    // Legacy LibopusAudioRenderer checks inputBuffer.timeUs == 0 on reset without accounting for
    // ExoPlayer's non-zero renderer stream offset on seekTo(0).
    Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
    runBlocking(Dispatchers.Main) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val mediaUri = "asset:///media/$file"
      val linearRun = playAndCapture(context, mediaUri)

      val seekRun =
        playAfterSeekAndCapture(context, mediaUri, startPositionMs = 500, seekPositionMs = 0)

      assertThat(seekRun.decoderName).isEqualTo(LibopusCodecInfo.NAME)
      assertThat(seekRun.pcmBytes.size).isEqualTo(linearRun.pcmBytes.size)
      assertThat(seekRun.pcmBytes).isEqualTo(linearRun.pcmBytes)
    }
  }

  @Test
  fun play_afterMidStreamSeekInUnifiedMode_matchesLegacyPcm(
    @TestParameter
    file: String =
      namedTestValues(
        "MKA_OPUS" to "mka/bear-opus.mka",
        "OGG_OPUS" to "ogg/bear.opus",
        "MP4_OPUS_EDIT_LIST" to "mp4/sample_opus.mp4",
      )
  ) {
    runBlocking(Dispatchers.Main) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val mediaUri = "asset:///media/$file"

      Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val legacyRun = playAfterSeekAndCapture(context, mediaUri, seekPositionMs = 500)
      Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val unifiedRun = playAfterSeekAndCapture(context, mediaUri, seekPositionMs = 500)

      assertThat(legacyRun.decoderName).startsWith("libopus")
      assertThat(unifiedRun.decoderName).isEqualTo(LibopusCodecInfo.NAME)
      assertThat(unifiedRun.pcmBytes.size).isGreaterThan(0)
      assertThat(unifiedRun.pcmBytes).isEqualTo(legacyRun.pcmBytes)
    }
  }

  @Test
  fun play_smallOffsetOggStartInUnifiedMode_matchesLegacyPcm() =
    runBlocking(Dispatchers.Main) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val mediaUri = "asset:///media/ogg/bear.opus"

      // 5 ms is smaller than Ogg bear.opus's 6.5 ms (312-sample) pre-skip, so sample 0 at stream
      // offset must stay skipped rather than having its timestamp shifted past 5 ms.
      Flags.disableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val legacyRun = playAndCapture(context, mediaUri, startPositionMs = 5)
      Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val unifiedRun = playAndCapture(context, mediaUri, startPositionMs = 5)

      assertThat(legacyRun.decoderName).startsWith("libopus")
      assertThat(unifiedRun.decoderName).isEqualTo(LibopusCodecInfo.NAME)
      assertThat(unifiedRun.pcmBytes.size).isGreaterThan(0)
      assertThat(unifiedRun.pcmBytes).isEqualTo(legacyRun.pcmBytes)
    }

  @Test
  fun play_gaplessPlaylistTransitionToMp4EditListInUnifiedMode_advancesSecondItemStartTimestamp() =
    runBlocking(Dispatchers.Main) {
      Flags.enableFlag(Flags.FLAG_UNIFIED_DECODER_RENDERER)
      val context = ApplicationProvider.getApplicationContext<Context>()

      val result =
        recordPlayback(context) { player ->
          player.setMediaItems(
            listOf(
              MediaItem.fromUri("asset:///media/ogg/bear.opus"),
              MediaItem.fromUri("asset:///media/mp4/sample_opus.mp4"),
            )
          )
          player.prepare()
          player.play()
          player.awaitPlaybackState(Player.STATE_ENDED)
        }

      assertThat(result.decoderNames).containsExactly(LibopusCodecInfo.NAME, LibopusCodecInfo.NAME)
      assertThat(result.outputStreamOffsets).hasSize(2)
      assertThat(result.outputStreamOffsets[1]).isGreaterThan(result.outputStreamOffsets[0])
      // mp4/sample_opus.mp4 sample 0 starts at (streamOffset - 6500 us) with a 312-sample
      // (6500 us) pre-skip, so its first output buffer must advance to exactly
      // outputStreamOffsets[1].
      assertThat(result.firstBufferPresentationTimeUsByOffset[result.outputStreamOffsets[1]])
        .isEqualTo(result.outputStreamOffsets[1])
      assertThat(result.pcmBytes.size).isGreaterThan(0)
    }

  private class CapturedPlaybackResult(
    val decoderNames: List<String>,
    val configuredFormat: Format?,
    val pcmBytes: ByteArray,
    val outputStreamOffsets: List<Long>,
    val firstBufferPresentationTimeUsByOffset: Map<Long, Long>,
  ) {
    val decoderName: String?
      get() = decoderNames.lastOrNull()
  }

  private suspend fun playAndCapture(
    context: Context,
    uri: String,
    startPositionMs: Long = 0,
  ): CapturedPlaybackResult =
    recordPlayback(context) { player ->
      player.setMediaItem(MediaItem.fromUri(uri), startPositionMs)
      player.prepare()
      player.play()
      player.awaitPlaybackState(Player.STATE_ENDED)
    }

  private suspend fun playAfterSeekAndCapture(
    context: Context,
    uri: String,
    startPositionMs: Long = 0,
    seekPositionMs: Long,
  ): CapturedPlaybackResult =
    recordPlayback(context) { player ->
      player.setMediaItem(MediaItem.fromUri(uri), startPositionMs)
      player.prepare()
      player.awaitPlaybackState(Player.STATE_READY)
      player.seekTo(seekPositionMs)
      player.play()
      player.awaitPlaybackState(Player.STATE_ENDED)
    }

  private suspend fun recordPlayback(
    context: Context,
    enableFloatOutput: Boolean = false,
    play: suspend (ExoPlayer) -> Unit,
  ): CapturedPlaybackResult {
    lateinit var recordingSink: PcmRecordingAudioSink
    val renderersFactory =
      object : DefaultRenderersFactory(context) {
          override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
          ): AudioSink {
            val delegate =
              checkNotNull(
                super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
              )
            return PcmRecordingAudioSink(delegate).also { recordingSink = it }
          }
        }
        .setEnableAudioFloatOutput(enableFloatOutput)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
    val initializedDecoderNames = mutableListOf<String>()
    val player = ExoPlayer.Builder(context).setRenderersFactory(renderersFactory).build()
    try {
      player.addAnalyticsListener(
        object : AnalyticsListener {
          override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
          ) {
            initializedDecoderNames.add(decoderName)
          }
        }
      )
      play(player)
      return CapturedPlaybackResult(
        initializedDecoderNames.toList(),
        recordingSink.configuredFormat,
        recordingSink.capturedBytes.toByteArray(),
        recordingSink.outputStreamOffsets.toList(),
        recordingSink.firstBufferPresentationTimeUsByOffset.toMap(),
      )
    } finally {
      player.release()
    }
  }

  private class PcmRecordingAudioSink(delegate: AudioSink) : ForwardingAudioSink(delegate) {
    var configuredFormat: Format? = null
    val capturedBytes = ByteArrayOutputStream()
    val outputStreamOffsets = mutableListOf<Long>()
    val firstBufferPresentationTimeUsByOffset = mutableMapOf<Long, Long>()
    private var currentStreamOffsetUs: Long = C.TIME_UNSET

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
      configuredFormat = audioSinkConfig.format
      super.configure(audioSinkConfig)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
      currentStreamOffsetUs = outputStreamOffsetUs
      if (outputStreamOffsetUs != C.TIME_UNSET) {
        outputStreamOffsets.add(outputStreamOffsetUs)
      }
      super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun flush() {
      capturedBytes.reset()
      firstBufferPresentationTimeUsByOffset.clear()
      super.flush()
    }

    override fun handleBuffer(
      buffer: ByteBuffer,
      presentationTimeUs: Long,
      encodedAccessUnitCount: Int,
    ): Boolean {
      if (currentStreamOffsetUs != C.TIME_UNSET) {
        firstBufferPresentationTimeUsByOffset.putIfAbsent(currentStreamOffsetUs, presentationTimeUs)
      }
      val initialPosition = buffer.position()
      val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
      val consumedBytes = buffer.position() - initialPosition
      if (consumedBytes > 0) {
        val duplicate = buffer.duplicate()
        duplicate.position(initialPosition)
        duplicate.limit(initialPosition + consumedBytes)
        val temp = ByteArray(consumedBytes)
        duplicate.get(temp)
        capturedBytes.write(temp)
      }
      return handled
    }
  }
}
