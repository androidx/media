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
package androidx.media3.effect.playservices.mh

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.playservices.StudioSoundAudioProcessor
import androidx.media3.effect.playservices.StudioSoundAudioProcessor.AUDIO_TYPE_MUSIC
import androidx.media3.effect.playservices.StudioSoundAudioProcessor.AUDIO_TYPE_NOISE
import androidx.media3.effect.playservices.StudioSoundAudioProcessor.AUDIO_TYPE_SPEECH
import androidx.media3.effect.playservices.StudioSoundAudioProcessor.SeparationResult
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import androidx.media3.inspector.MetadataRetriever
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.MuxerException
import androidx.media3.muxer.SeekableMuxerOutput
import androidx.media3.muxer.WavMuxer
import androidx.media3.test.utils.AssetInfo.WAV_TOS_MONO_16BIT
import androidx.media3.test.utils.AssetInfo.WAV_TOS_STEREO_16BIT
import androidx.media3.test.utils.TestUtil.getInputStream
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.core.app.ApplicationProvider.getApplicationContext
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.google.android.gms.media.effect.studiosound.StudioSound
import com.google.common.collect.ImmutableList
import com.google.common.io.ByteStreams
import com.google.common.truth.Expect
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/** Instrumentation tests for [StudioSoundAudioProcessor]. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 27)
class StudioSoundAudioProcessorAndroidTest {

  companion object {
    private const val GOLDEN_FOLDER = "test-generated-goldens/StudioSoundAudioProcessorTest/"
    // Standard RIFF/WAVE header size written by WavMuxer for integer PCM.
    private const val WAV_HEADER_SIZE_BYTES = 44L
    private const val BUFFER_FRAME_SIZE = 4096
    // Minimum per-channel SNR (dB) on non-silent channels to tolerate localized rounding
    // differences while catching audible regressions and rounding bugs across the stream. A higher
    // value makes the test more sensitive to rounding differences.
    private const val MIN_CHANNEL_SNR_DB = 75.0
    // Maximum allowed single-sample absolute error (16-bit PCM LSBs) on non-silent channels to
    // catch localized transient artifacts.
    private const val MAX_ACTIVE_CHANNEL_SAMPLE_DIFF = 2
  }

  @get:Rule val outputDir: TemporaryFolder = TemporaryFolder()
  @get:Rule val globalTimeout: Timeout = Timeout.seconds(25)
  @get:Rule val expect: Expect = Expect.create()
  private val context: Context = getApplicationContext()

  @Test
  fun process_with16BitPcmStereoInput_returns16ChannelOutputWithMatchingLabels() =
    runBlocking(Dispatchers.Main) {
      assumeDeviceSupported()
      val outputFile = outputDir.newFile()

      val (exportResult, separationResults) =
        runSourceSeparation(MediaItem.fromUri(WAV_TOS_STEREO_16BIT.uri), outputFile.path)

      assertThat(exportResult.channelCount).isEqualTo(16)
      assertThat(separationResults).hasSize(4)
      assertThat(separationResults[0].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[0].channelIndices).isEqualTo(intArrayOf(0, 1))
      assertThat(separationResults[1].label).isEqualTo(AUDIO_TYPE_NOISE)
      assertThat(separationResults[1].channelIndices).isEqualTo(intArrayOf(2, 3))
      assertThat(separationResults[2].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[2].channelIndices).isEqualTo(intArrayOf(4, 5))
      assertThat(separationResults[3].label).isEqualTo(AUDIO_TYPE_MUSIC)
      assertThat(separationResults[3].channelIndices).isEqualTo(intArrayOf(6, 7))

      MetadataRetriever.Builder(context, MediaItem.fromUri(outputFile.path)).build().use { retriever
        ->
        val trackGroups = retriever.retrieveTrackGroups().await()
        assertThat(trackGroups.length).isEqualTo(1)
        assertThat(retriever.retrieveDurationUs().await())
          .isEqualTo(WAV_TOS_STEREO_16BIT.audioDurationUs)
        val format = trackGroups[0].getFormat(0)
        assertThat(format.channelCount).isEqualTo(16)
        assertThat(format.sampleRate).isEqualTo(48_000)
        assertThat(format.pcmEncoding).isEqualTo(C.ENCODING_PCM_16BIT)
      }

      assertOutputMatchesGolden(outputFile, "tos-stereo-golden.wav", channels = 16)
    }

  @Test
  fun process_withFloatPcmStereoInput_returns16ChannelOutputWithMatchingLabels() =
    runBlocking(Dispatchers.Main) {
      assumeDeviceSupported()
      val outputFile = outputDir.newFile()

      val (exportResult, separationResults) =
        runSourceSeparation(
          MediaItem.fromUri(WAV_TOS_STEREO_16BIT.uri),
          outputFile.path,
          ToFloatPcmAudioProcessor(),
        )

      assertThat(exportResult.channelCount).isEqualTo(16)
      assertThat(separationResults).hasSize(4)
      assertThat(separationResults[0].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[0].channelIndices).isEqualTo(intArrayOf(0, 1))
      assertThat(separationResults[1].label).isEqualTo(AUDIO_TYPE_NOISE)
      assertThat(separationResults[1].channelIndices).isEqualTo(intArrayOf(2, 3))
      assertThat(separationResults[2].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[2].channelIndices).isEqualTo(intArrayOf(4, 5))
      assertThat(separationResults[3].label).isEqualTo(AUDIO_TYPE_MUSIC)
      assertThat(separationResults[3].channelIndices).isEqualTo(intArrayOf(6, 7))

      MetadataRetriever.Builder(context, MediaItem.fromUri(outputFile.path)).build().use { retriever
        ->
        val trackGroups = retriever.retrieveTrackGroups().await()
        assertThat(trackGroups.length).isEqualTo(1)
        assertThat(retriever.retrieveDurationUs().await())
          .isEqualTo(WAV_TOS_STEREO_16BIT.audioDurationUs)
        val format = trackGroups[0].getFormat(0)
        assertThat(format.channelCount).isEqualTo(16)
        assertThat(format.sampleRate).isEqualTo(48_000)
        assertThat(format.pcmEncoding).isEqualTo(C.ENCODING_PCM_16BIT)
      }

      assertOutputMatchesGolden(outputFile, "tos-stereo-golden.wav", channels = 16)
    }

  @Test
  fun process_with16BitPcmMonoInput_returns8ChannelOutputWithMatchingLabels() =
    runBlocking(Dispatchers.Main) {
      assumeDeviceSupported()
      val outputFile = outputDir.newFile()

      val (exportResult, separationResults) =
        runSourceSeparation(MediaItem.fromUri(WAV_TOS_MONO_16BIT.uri), outputFile.path)

      assertThat(exportResult.channelCount).isEqualTo(8)
      assertThat(separationResults).hasSize(4)
      assertThat(separationResults[0].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[0].channelIndices).isEqualTo(intArrayOf(0))
      assertThat(separationResults[1].label).isEqualTo(AUDIO_TYPE_NOISE)
      assertThat(separationResults[1].channelIndices).isEqualTo(intArrayOf(1))
      assertThat(separationResults[2].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[2].channelIndices).isEqualTo(intArrayOf(2))
      assertThat(separationResults[3].label).isEqualTo(AUDIO_TYPE_MUSIC)
      assertThat(separationResults[3].channelIndices).isEqualTo(intArrayOf(3))

      MetadataRetriever.Builder(context, MediaItem.fromUri(outputFile.path)).build().use { retriever
        ->
        val trackGroups = retriever.retrieveTrackGroups().await()
        assertThat(trackGroups.length).isEqualTo(1)
        assertThat(retriever.retrieveDurationUs().await())
          .isEqualTo(WAV_TOS_MONO_16BIT.audioDurationUs)
        val format = trackGroups[0].getFormat(0)
        assertThat(format.channelCount).isEqualTo(8)
        assertThat(format.sampleRate).isEqualTo(48_000)
        assertThat(format.pcmEncoding).isEqualTo(C.ENCODING_PCM_16BIT)
      }

      assertOutputMatchesGolden(outputFile, "tos-mono-golden.wav", channels = 8)
    }

  @Test
  fun process_withFloatPcmMonoInput_returns8ChannelOutputWithMatchingLabels() =
    runBlocking(Dispatchers.Main) {
      assumeDeviceSupported()
      val outputFile = outputDir.newFile()

      val (exportResult, separationResults) =
        runSourceSeparation(
          MediaItem.fromUri(WAV_TOS_MONO_16BIT.uri),
          outputFile.path,
          ToFloatPcmAudioProcessor(),
        )

      assertThat(exportResult.channelCount).isEqualTo(8)
      assertThat(separationResults).hasSize(4)
      assertThat(separationResults[0].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[0].channelIndices).isEqualTo(intArrayOf(0))
      assertThat(separationResults[1].label).isEqualTo(AUDIO_TYPE_NOISE)
      assertThat(separationResults[1].channelIndices).isEqualTo(intArrayOf(1))
      assertThat(separationResults[2].label).isEqualTo(AUDIO_TYPE_SPEECH)
      assertThat(separationResults[2].channelIndices).isEqualTo(intArrayOf(2))
      assertThat(separationResults[3].label).isEqualTo(AUDIO_TYPE_MUSIC)
      assertThat(separationResults[3].channelIndices).isEqualTo(intArrayOf(3))

      MetadataRetriever.Builder(context, MediaItem.fromUri(outputFile.path)).build().use { retriever
        ->
        val trackGroups = retriever.retrieveTrackGroups().await()
        assertThat(trackGroups.length).isEqualTo(1)
        assertThat(retriever.retrieveDurationUs().await())
          .isEqualTo(WAV_TOS_MONO_16BIT.audioDurationUs)
        val format = trackGroups[0].getFormat(0)
        assertThat(format.channelCount).isEqualTo(8)
        assertThat(format.sampleRate).isEqualTo(48_000)
        assertThat(format.pcmEncoding).isEqualTo(C.ENCODING_PCM_16BIT)
      }

      assertOutputMatchesGolden(outputFile, "tos-mono-golden.wav", channels = 8)
    }

  data class TransformationResult(
    val exportResult: ExportResult,
    val separationResults: ImmutableList<SeparationResult>,
  )

  suspend fun runSourceSeparation(
    mediaItem: MediaItem,
    outputPath: String,
    extraAudioProcessor: AudioProcessor? = null,
  ): TransformationResult = coroutineScope {
    val context = getApplicationContext<Context>()
    val transformationResult = CompletableDeferred<TransformationResult>()

    val processor = StudioSoundAudioProcessor.create(context).await()

    val item =
      EditedMediaItem.Builder(mediaItem)
        .setEffects(Effects(listOfNotNull(extraAudioProcessor, processor), emptyList()))
        .build()

    val transformer =
      Transformer.Builder(context)
        .setMaxDelayBetweenMuxerSamplesMs(C.TIME_UNSET)
        .setAudioMimeType(MimeTypes.AUDIO_RAW)
        .setMuxerFactory(WavMuxerFactory())
        .addListener(
          object : Transformer.Listener {
            override fun onCompleted(composition: Composition, result: ExportResult) {
              transformationResult.complete(TransformationResult(result, processor.results!!))
            }

            override fun onError(
              composition: Composition,
              result: ExportResult,
              error: ExportException,
            ) {
              transformationResult.completeExceptionally(error)
            }
          }
        )
        .build()

    withContext(Dispatchers.Main) { transformer.start(item, outputPath) }

    transformationResult.await()
  }

  suspend fun assumeDeviceSupported() {
    assumeTrue(
      "Device not supported by Google Play services StudioSound module",
      StudioSound.getClient(context).isDeviceSupported.await(),
    )
  }

  private fun assertOutputMatchesGolden(actualFile: File, goldenFileName: String, channels: Int) {
    val goldenAssetPath = GOLDEN_FOLDER + goldenFileName

    getInputStream(context, goldenAssetPath).use { expectedStream ->
      actualFile.inputStream().use { actualStream ->
        ByteStreams.skipFully(expectedStream, WAV_HEADER_SIZE_BYTES)
        ByteStreams.skipFully(actualStream, WAV_HEADER_SIZE_BYTES)
        assertAudioContentIsSimilar(
          expectedStream,
          actualStream,
          channels,
          MIN_CHANNEL_SNR_DB,
          MAX_ACTIVE_CHANNEL_SAMPLE_DIFF,
        )
      }
    }
  }

  /**
   * Asserts that two raw interleaved 16-bit little-endian PCM streams have the same length and
   * similar audio content on every channel.
   *
   * This method uses the per-channel signal-to-noise ratio (SNR) and peak per-sample error to
   * determine whether the streams are similar. SNR is used to compare the overall energy of the two
   * streams, while peak per-sample error checks against momentary glitches.
   *
   * If the expected stream contains a completely silent channel (all zeros), then the actual stream
   * must also contain a completely silent channel.
   *
   * @param expectedPcm The expected interleaved 16-bit little-endian PCM stream, with any container
   *   header already skipped.
   * @param actualPcm The actual interleaved 16-bit little-endian PCM stream, with any container
   *   header already skipped.
   * @param channelCount The number of interleaved channels per frame.
   * @param minChannelSnrDb The minimum allowed SNR, in dB.
   * @param maxActiveSampleDiff The maximum allowed absolute difference for a single sample in
   *   16-bit PCM LSBs.
   */
  private fun assertAudioContentIsSimilar(
    expectedPcm: InputStream,
    actualPcm: InputStream,
    channelCount: Int,
    minChannelSnrDb: Double,
    maxActiveSampleDiff: Int,
  ) {
    // Per-channel signal energy (sum of x^2), error energy (sum of (y - x)^2), and peak
    // absolute sample error (max of |y - x|).
    val signalPowerSum = DoubleArray(channelCount)
    val errorPowerSum = DoubleArray(channelCount)
    val maxAbsDiff = IntArray(channelCount)

    val frameSize = channelCount * Short.SIZE_BYTES
    val expectedBytes = ByteArray(BUFFER_FRAME_SIZE * frameSize)
    val actualBytes = ByteArray(BUFFER_FRAME_SIZE * frameSize)
    val expectedBuffer = ByteBuffer.wrap(expectedBytes).order(ByteOrder.LITTLE_ENDIAN)
    val actualBuffer = ByteBuffer.wrap(actualBytes).order(ByteOrder.LITTLE_ENDIAN)

    var bytesRead: Int
    while (
      ByteStreams.read(expectedPcm, expectedBytes, /* off= */ 0, expectedBytes.size).also {
        bytesRead = it
      } > 0
    ) {
      val actualRead = ByteStreams.read(actualPcm, actualBytes, /* off= */ 0, actualBytes.size)
      assertWithMessage("Streams have different lengths.").that(actualRead).isEqualTo(bytesRead)
      assertWithMessage("Stream has truncated frame.").that(bytesRead % frameSize).isEqualTo(0)

      expectedBuffer.limit(bytesRead)
      actualBuffer.limit(bytesRead)
      while (expectedBuffer.hasRemaining()) {
        for (i in 0 until channelCount) {
          val expectedSample = expectedBuffer.getShort()
          val diff = actualBuffer.getShort() - expectedSample

          signalPowerSum[i] += expectedSample.toDouble() * expectedSample.toDouble()
          errorPowerSum[i] += diff.toDouble() * diff
          maxAbsDiff[i] = maxOf(maxAbsDiff[i], abs(diff))
        }
      }
      expectedBuffer.clear()
      actualBuffer.clear()
    }

    assertWithMessage("Actual stream is unexpectedly longer than golden stream.")
      .that(actualPcm.read())
      .isEqualTo(-1)

    for (i in 0 until channelCount) {
      if (signalPowerSum[i] == 0.0) {
        // Zero power means a silent channel. Assert against silence instead of SNR.
        expect.withMessage("Expected silent channel in index $i.").that(maxAbsDiff[i]).isEqualTo(0)
      } else {
        // Check that momentary spikes or glitches are not present.
        expect
          .withMessage("Maximum per-sample absolute error in channel $i over threshold.")
          .that(maxAbsDiff[i])
          .isAtMost(maxActiveSampleDiff)
        // SNR (dB) = 10 * log10(signalPower / errorPower), using 10 because values are squared
        // (power, not amplitude).
        val snrDb =
          if (errorPowerSum[i] == 0.0) {
            Double.POSITIVE_INFINITY
          } else {
            10.0 * log10(signalPowerSum[i] / errorPowerSum[i])
          }
        expect
          .withMessage("Channel $i SNR (dB) is under threshold.")
          .that(snrDb)
          .isAtLeast(minChannelSnrDb)
      }
    }
  }

  private class WavMuxerFactory : Muxer.Factory {
    @Throws(MuxerException::class)
    override fun create(path: String): Muxer {
      try {
        return WavMuxer(SeekableMuxerOutput.of(path))
      } catch (ex: Exception) {
        throw MuxerException("Failed to create WavMuxer.", ex)
      }
    }

    override fun getSupportedSampleMimeTypes(trackType: @C.TrackType Int): ImmutableList<String> {
      return ImmutableList.of(MimeTypes.AUDIO_RAW)
    }
  }
}
