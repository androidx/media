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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.FixedScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.test.utils.FakeBitmapLoader
import androidx.media3.test.utils.TestUtil
import androidx.media3.test.utils.UriOnlyBitmapLoader
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import com.google.testing.junit.testparameterinjector.KotlinTestParameters.namedTestValues
import com.google.testing.junit.testparameterinjector.TestParameter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestParameterInjector
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowBitmapFactory

/** Unit tests for [AsyncImage]. */
@RunWith(RobolectricTestParameterInjector::class)
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class AsyncImageTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  // The painters and bitmaps have distinct sizes, so the size of the displayed image identifies
  // which one is shown.
  private val placeholder = BitmapPainter(ImageBitmap(PLACEHOLDER_SIZE_PX, PLACEHOLDER_SIZE_PX))
  private val error = BitmapPainter(ImageBitmap(ERROR_SIZE_PX, ERROR_SIZE_PX))
  private val fallback = BitmapPainter(ImageBitmap(FALLBACK_SIZE_PX, FALLBACK_SIZE_PX))

  @Test
  fun asyncImage_withBytes_displaysDecodedImage() = runComposeUiTest {
    val imageBytes = createTestImageBytes()

    setContent {
      AsyncImage(
        source = ImageSource.Bytes(imageBytes),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_withFileUri_displaysDecodedImage() = runComposeUiTest {
    val imageBytes = createTestImageBytes()
    val file = temporaryFolder.newFile("image.png").apply { writeBytes(imageBytes) }

    setContent {
      AsyncImage(
        source = ImageSource.Uri(Uri.fromFile(file)),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_withFilePathWithoutScheme_displaysDecodedImage() = runComposeUiTest {
    val imageBytes = createTestImageBytes()
    val file = temporaryFolder.newFile("image.png").apply { writeBytes(imageBytes) }

    setContent {
      AsyncImage(
        source = ImageSource.Uri(file.absolutePath.toUri()),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_withContentUri_displaysDecodedImage() = runComposeUiTest {
    val imageBytes = createTestImageBytes()
    val uri = "content://androidx.media3.ui.compose.test/image.png".toUri()
    registerImage(uri, imageBytes)

    setContent {
      AsyncImage(
        source = ImageSource.Uri(uri),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_withAndroidResourceUri_displaysDecodedImage() = runComposeUiTest {
    val imageBytes = createTestImageBytes()
    val uri = "android.resource://androidx.media3.ui.compose.test/drawable/image".toUri()
    registerImage(uri, imageBytes)

    setContent {
      AsyncImage(
        source = ImageSource.Uri(uri),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_withAssetUri_displaysDecodedImage() = runComposeUiTest {
    setContent {
      AsyncImage(
        source = ImageSource.Uri("asset:///media/png/media3test.png".toUri()),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(widthPx = 304, heightPx = 84)
  }

  @Test
  fun asyncImage_withFileAndroidAssetUri_displaysDecodedImage() = runComposeUiTest {
    setContent {
      AsyncImage(
        source = ImageSource.Uri("file:///android_asset/media/png/media3test.png".toUri()),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(widthPx = 304, heightPx = 84)
  }

  @Test
  fun asyncImage_withMissingAssetUriAndDefaultLoader_showsErrorPainter() = runComposeUiTest {
    setContent {
      AsyncImage(
        source = ImageSource.Uri("asset:///media/png/missing.png".toUri()),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_withOpaqueAssetUriAndDefaultLoader_showsErrorPainter() = runComposeUiTest {
    setContent {
      AsyncImage(
        source = ImageSource.Uri("asset:media/png/media3test.png".toUri()),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_withBoundedSize_downsamplesImage(
    @TestParameter
    createSource: () -> ImageSource =
      namedTestValues(
        "bytes" to
          {
            ImageSource.Bytes(
              TestUtil.getByteArray(
                ApplicationProvider.getApplicationContext(),
                "media/jpeg/non-motion-photo-shortened-no-exif.jpg",
              )
            )
          },
        "uri" to
          {
            ImageSource.Uri("asset:///media/jpeg/non-motion-photo-shortened-no-exif.jpg".toUri())
          },
      )
  ) = runComposeUiTest {
    val source = createSource()
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source = source,
        // Constrain max dimension to 240px; 4032x3024 is downsampled by 16x to 252x189 (keeping
        // the larger dimension >= 240px), and ContentScale.Fit scales it to 240x180.
        modifier =
          Modifier.sizeIn(maxWidth = 240.dp, maxHeight = 240.dp)
            .wrapContentSize()
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(widthPx = 240, heightPx = 180)
    assertThat(intrinsicSize).isEqualTo(IntSize(252, 189))
  }

  @Test
  fun asyncImage_boundedSizeAndWidthLimitingScale_downsamplesToWidth(
    @TestParameter
    contentScale: ContentScale =
      namedTestValues(
        "Crop" to ContentScale.Crop,
        "FillWidth" to ContentScale.FillWidth,
        "FillBounds" to ContentScale.FillBounds,
      )
  ) = runComposeUiTest {
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source =
          ImageSource.Uri("asset:///media/jpeg/non-motion-photo-shortened-no-exif.jpg".toUri()),
        // For 4032x3024 in 300x120, Crop, FillWidth and FillBounds all need the width to stay >=
        // 300px, so they downsample by 8x to 504x378 and fill the 300x120 bounds.
        modifier =
          Modifier.sizeIn(maxWidth = 300.dp, maxHeight = 120.dp)
            .wrapContentSize()
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        contentScale = contentScale,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(widthPx = 300, heightPx = 120)
    assertThat(intrinsicSize).isEqualTo(IntSize(504, 378))
  }

  @Test
  fun asyncImage_boundedSizeAndHeightLimitingScale_downsamplesToHeight(
    @TestParameter
    contentScale: ContentScale =
      namedTestValues(
        "Fit" to ContentScale.Fit,
        "FillHeight" to ContentScale.FillHeight,
        "Inside" to ContentScale.Inside,
      )
  ) = runComposeUiTest {
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source =
          ImageSource.Uri("asset:///media/jpeg/non-motion-photo-shortened-no-exif.jpg".toUri()),
        // For 4032x3024 in 300x120, Fit, FillHeight and Inside are all limited by the height, so
        // they downsample by 16x to 252x189 and scale to 160x120.
        modifier =
          Modifier.sizeIn(maxWidth = 300.dp, maxHeight = 120.dp)
            .wrapContentSize()
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        contentScale = contentScale,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(widthPx = 160, heightPx = 120)
    assertThat(intrinsicSize).isEqualTo(IntSize(252, 189))
  }

  @Test
  fun asyncImage_withBoundedWidthOnly_downsamplesBasedOnBoundedWidth() = runComposeUiTest {
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source =
          ImageSource.Uri("asset:///media/jpeg/non-motion-photo-shortened-no-exif.jpg".toUri()),
        // Only width is bounded (max 200px) while height is unbounded. inSampleSize is calculated
        // against the bounded width (4032 -> 16x -> 252 >= 200) rather than the unbounded height,
        // producing a 252x189 bitmap that ContentScale.Fit scales to 200x150.
        modifier =
          Modifier.wrapContentSize(unbounded = true)
            .widthIn(max = 200.dp)
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(widthPx = 200, heightPx = 150)
    assertThat(intrinsicSize).isEqualTo(IntSize(252, 189))
  }

  data class ScalingCase(
    val contentScale: ContentScale,
    val maxWidth: Dp = Dp.Unspecified,
    val maxHeight: Dp = Dp.Unspecified,
    val expectedDisplayedSize: IntSize,
  )

  @Test
  fun asyncImage_nonDownsamplingCase_opensUriOnceAndDoesNotDownsample(
    @TestParameter
    testCase: ScalingCase =
      namedTestValues(
        "contentScaleNone" to
          ScalingCase(
            contentScale = ContentScale.None,
            maxWidth = 240.dp,
            maxHeight = 240.dp,
            expectedDisplayedSize = IntSize(240, 240),
          ),
        "unboundedConstraints" to
          ScalingCase(contentScale = ContentScale.Fit, expectedDisplayedSize = IntSize(4032, 3024)),
        "cropUnboundedHeight" to
          ScalingCase(
            contentScale = ContentScale.Crop,
            maxWidth = 200.dp,
            expectedDisplayedSize = IntSize(200, 3024),
          ),
        "fillBoundsUnboundedHeight" to
          ScalingCase(
            contentScale = ContentScale.FillBounds,
            maxWidth = 200.dp,
            expectedDisplayedSize = IntSize(200, 3024),
          ),
        "fillWidthUnboundedWidth" to
          ScalingCase(
            contentScale = ContentScale.FillWidth,
            maxHeight = 120.dp,
            expectedDisplayedSize = IntSize(4032, 120),
          ),
        "fillHeightUnboundedHeight" to
          ScalingCase(
            contentScale = ContentScale.FillHeight,
            maxWidth = 300.dp,
            expectedDisplayedSize = IntSize(300, 3024),
          ),
      )
  ) = runComposeUiTest {
    val imageBytes =
      TestUtil.getByteArray(
        ApplicationProvider.getApplicationContext(),
        "media/jpeg/non-motion-photo-shortened-no-exif.jpg",
      )
    val uri = "content://androidx.media3.ui.compose.test/non_downsampling.jpg".toUri()
    var openCount = 0
    registerImage(uri, imageBytes) { openCount++ }
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source = ImageSource.Uri(uri),
        modifier =
          Modifier.wrapContentSize(unbounded = true)
            .sizeIn(maxWidth = testCase.maxWidth, maxHeight = testCase.maxHeight)
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        contentScale = testCase.contentScale,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(
      widthPx = testCase.expectedDisplayedSize.width,
      heightPx = testCase.expectedDisplayedSize.height,
    )
    assertThat(intrinsicSize).isEqualTo(IntSize(4032, 3024))
    assertThat(openCount).isEqualTo(1)
  }

  @Test
  fun asyncImage_withBoundedSizeAndFixedScale_opensUriOnceAndDoesNotDownsample() =
    runComposeUiTest {
      val imageBytes =
        TestUtil.getByteArray(
          ApplicationProvider.getApplicationContext(),
          "media/jpeg/non-motion-photo-shortened-no-exif.jpg",
        )
      val uri = "content://androidx.media3.ui.compose.test/fixed_scale.jpg".toUri()
      var openCount = 0
      registerImage(uri, imageBytes) { openCount++ }
      var intrinsicSize = IntSize.Zero

      setContent {
        AsyncImage(
          source = ImageSource.Uri(uri),
          // FixedScale(0.5f) draws the image at half its decoded size (2016x1512 for the full-size
          // image, clipped to 240x240), so downsampling it would shrink it on screen.
          modifier =
            Modifier.sizeIn(maxWidth = 240.dp, maxHeight = 240.dp)
              .wrapContentSize()
              .recordIntrinsicSize { intrinsicSize = it }
              .testTag(TAG),
          contentScale = FixedScale(0.5f),
          loadingContext = UnconfinedTestDispatcher(),
        )
      }

      assertDisplayedSizePx(widthPx = 240, heightPx = 240)
      // The intrinsic size includes the content scale.
      assertThat(intrinsicSize).isEqualTo(IntSize(2016, 1512))
      assertThat(openCount).isEqualTo(1)
    }

  @Test
  fun asyncImage_withZeroMaxConstraintThenExpanded_waitsForNonZeroSizeBeforeDecoding() =
    runComposeUiTest {
      val imageBytes =
        TestUtil.getByteArray(
          ApplicationProvider.getApplicationContext(),
          "media/jpeg/non-motion-photo-shortened-no-exif.jpg",
        )
      val uri = "content://androidx.media3.ui.compose.test/zero_then_expanded.jpg".toUri()
      var openCount = 0
      registerImage(uri, imageBytes) { openCount++ }
      var maxSize by mutableStateOf(0.dp)
      var intrinsicSize = IntSize.Zero

      setContent {
        AsyncImage(
          source = ImageSource.Uri(uri),
          modifier =
            Modifier.sizeIn(maxWidth = maxSize, maxHeight = maxSize)
              .wrapContentSize()
              .recordIntrinsicSize { intrinsicSize = it }
              .testTag(TAG),
          loadingContext = UnconfinedTestDispatcher(),
        )
      }
      waitForIdle()
      val openCountWhileZero = openCount

      maxSize = 240.dp
      waitForIdle()

      assertThat(openCountWhileZero).isEqualTo(0)
      // Once to read the image's dimensions and once to decode it.
      assertThat(openCount).isEqualTo(2)
      assertThat(intrinsicSize).isEqualTo(IntSize(252, 189))
    }

  @Test
  fun asyncImage_sourceChangesWhileWaitingForNonZeroSize_onlyLoadsNewSource() = runComposeUiTest {
    val imageBytes =
      TestUtil.getByteArray(
        ApplicationProvider.getApplicationContext(),
        "media/jpeg/non-motion-photo-shortened-no-exif.jpg",
      )
    val firstUri = "content://androidx.media3.ui.compose.test/first.jpg".toUri()
    val secondUri = "content://androidx.media3.ui.compose.test/second.jpg".toUri()
    var firstOpenCount = 0
    var secondOpenCount = 0
    registerImage(firstUri, imageBytes) { firstOpenCount++ }
    registerImage(secondUri, imageBytes) { secondOpenCount++ }
    var source by mutableStateOf(ImageSource.Uri(firstUri))
    var maxSize by mutableStateOf(0.dp)
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source = source,
        modifier =
          Modifier.sizeIn(maxWidth = maxSize, maxHeight = maxSize)
            .wrapContentSize()
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        loadingContext = UnconfinedTestDispatcher(),
      )
    }
    waitForIdle()
    source = ImageSource.Uri(secondUri)
    waitForIdle()
    maxSize = 240.dp
    waitForIdle()

    // The first load was cancelled while it waited for a non-zero size, so it never opened its URI.
    assertThat(firstOpenCount).isEqualTo(0)
    assertThat(secondOpenCount).isGreaterThan(0)
    assertThat(intrinsicSize).isEqualTo(IntSize(252, 189))
  }

  @Test
  fun asyncImage_whenConstraintsShrinkOrExpand_doesNotReloadImage() = runComposeUiTest {
    val imageBytes =
      TestUtil.getByteArray(
        ApplicationProvider.getApplicationContext(),
        "media/jpeg/non-motion-photo-shortened-no-exif.jpg",
      )
    val uri = "content://androidx.media3.ui.compose.test/resizable.jpg".toUri()
    var openCount = 0
    registerImage(uri, imageBytes) { openCount++ }
    var maxSize by mutableStateOf(200.dp)
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source = ImageSource.Uri(uri),
        modifier =
          Modifier.sizeIn(maxWidth = maxSize, maxHeight = maxSize)
            .wrapContentSize()
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        loadingContext = UnconfinedTestDispatcher(),
      )
    }
    waitForIdle()
    val openCountAt200 = openCount
    val sizeAt200 = intrinsicSize

    maxSize = 100.dp
    waitForIdle()
    val sizeAfterShrinkTo100 = intrinsicSize

    maxSize = 300.dp
    waitForIdle()

    assertThat(openCount).isEqualTo(openCountAt200)
    assertThat(sizeAt200).isEqualTo(IntSize(252, 189))
    assertThat(sizeAfterShrinkTo100).isEqualTo(IntSize(252, 189))
    assertThat(intrinsicSize).isEqualTo(IntSize(252, 189))
  }

  @Test
  fun asyncImage_whenContentScaleChanges_doesNotReloadImage() = runComposeUiTest {
    val imageBytes =
      TestUtil.getByteArray(
        ApplicationProvider.getApplicationContext(),
        "media/jpeg/non-motion-photo-shortened-no-exif.jpg",
      )
    val uri = "content://androidx.media3.ui.compose.test/content_scale.jpg".toUri()
    var openCount = 0
    registerImage(uri, imageBytes) { openCount++ }
    var contentScale by mutableStateOf(ContentScale.Fit)
    var intrinsicSize = IntSize.Zero

    setContent {
      AsyncImage(
        source = ImageSource.Uri(uri),
        modifier =
          Modifier.sizeIn(maxWidth = 300.dp, maxHeight = 120.dp)
            .wrapContentSize()
            .recordIntrinsicSize { intrinsicSize = it }
            .testTag(TAG),
        contentScale = contentScale,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }
    waitForIdle()
    val openCountAtFit = openCount
    val sizeAtFit = intrinsicSize

    contentScale = ContentScale.Crop
    waitForIdle()
    val sizeAfterCrop = intrinsicSize

    contentScale = ContentScale.None
    waitForIdle()

    assertThat(openCount).isEqualTo(openCountAtFit)
    assertThat(sizeAtFit).isEqualTo(IntSize(252, 189))
    assertThat(sizeAfterCrop).isEqualTo(IntSize(252, 189))
    assertThat(intrinsicSize).isEqualTo(IntSize(252, 189))
  }

  @Test
  fun asyncImage_withNullSource_showsFallbackPainterOnFirstFrame() = runComposeUiTest {
    mainClock.autoAdvance = false

    setContent {
      AsyncImage(
        source = null,
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
      )
    }

    assertDisplayedSizePx(FALLBACK_SIZE_PX)
  }

  @Test
  fun asyncImage_withUnsupportedUriSchemeAndDefaultLoader_showsErrorPainter() = runComposeUiTest {
    setContent {
      AsyncImage(
        source = ImageSource.Uri("custom://example.com/image.png".toUri()),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_withMissingFileAndDefaultLoader_showsErrorPainter() = runComposeUiTest {
    val file = File(temporaryFolder.root, "missing.png")

    setContent {
      AsyncImage(
        source = ImageSource.Uri(Uri.fromFile(file)),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_withUndecodableBytesAndDefaultLoader_showsErrorPainter() = runComposeUiTest {
    // By default on API < 26, Robolectric's BitmapFactory returns a placeholder bitmap for invalid
    // data. Make it return null like on a device.
    if (Build.VERSION.SDK_INT < 26) {
      ShadowBitmapFactory.setAllowInvalidImageData(false)
    }

    setContent {
      AsyncImage(
        source = ImageSource.Bytes(byteArrayOf(1, 2, 3)),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_withUndecodableUri_showsErrorPainterAndOpensUriOnce() = runComposeUiTest {
    // By default on API < 26, Robolectric's BitmapFactory returns a placeholder bitmap for invalid
    // data. Make it return null like on a device.
    if (Build.VERSION.SDK_INT < 26) {
      ShadowBitmapFactory.setAllowInvalidImageData(false)
    }
    val uri = "content://androidx.media3.ui.compose.test/undecodable.jpg".toUri()
    var openCount = 0
    registerImage(uri, byteArrayOf(1, 2, 3)) { openCount++ }

    setContent {
      AsyncImage(
        source = ImageSource.Uri(uri),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }

    assertDisplayedSizePx(ERROR_SIZE_PX)
    assertThat(openCount).isEqualTo(1)
  }

  @Test
  fun asyncImage_whileLoading_showsPlaceholderThenLoadedImage() = runComposeUiTest {
    val imageFuture = SettableFuture.create<Bitmap>()
    val loader = FakeBitmapLoader(imageFuture)

    setContent {
      AsyncImage(
        source = ImageSource.Uri(FIRST_URI),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        bitmapLoader = loader,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
      )
    }
    waitForIdle()
    val sizeWhileLoading = displayedSizePx()
    imageFuture.set(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))

    assertThat(sizeWhileLoading).isEqualTo(PLACEHOLDER_SIZE_PX)
    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_customBitmapLoaderForUri_usesCustomLoaderAndNotLoadingContext() =
    runComposeUiTest {
      val dispatcher = RecordingDispatcher()
      val loader = FakeBitmapLoader(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))

      setContent {
        AsyncImage(
          source = ImageSource.Uri(FIRST_URI),
          modifier = Modifier.wrapContentSize().testTag(TAG),
          bitmapLoader = loader,
          placeholder = placeholder,
          error = error,
          fallback = fallback,
          loadingContext = dispatcher,
        )
      }

      assertDisplayedSizePx(IMAGE_SIZE_PX)
      assertThat(dispatcher.dispatched).isFalse()
    }

  @Test
  fun asyncImage_customBitmapLoaderForBytes_usesCustomLoader() = runComposeUiTest {
    val loader = FakeBitmapLoader(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))

    setContent {
      AsyncImage(
        source = ImageSource.Bytes(byteArrayOf(1, 2, 3)),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        bitmapLoader = loader,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
      )
    }

    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_customBitmapLoaderFails_showsErrorPainter() = runComposeUiTest {
    val loader = FakeBitmapLoader(RuntimeException("Failed to load"))

    setContent {
      AsyncImage(
        source = ImageSource.Uri(FIRST_URI),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        bitmapLoader = loader,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
      )
    }

    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_customBitmapLoaderReturnsCancelledFuture_showsErrorPainter() = runComposeUiTest {
    val imageFuture = SettableFuture.create<Bitmap>()
    val loader = FakeBitmapLoader(imageFuture)

    setContent {
      AsyncImage(
        source = ImageSource.Uri(FIRST_URI),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        bitmapLoader = loader,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
      )
    }
    waitForIdle()
    val sizeWhileLoading = displayedSizePx()
    imageFuture.cancel(/* mayInterruptIfRunning= */ false)

    assertThat(sizeWhileLoading).isEqualTo(PLACEHOLDER_SIZE_PX)
    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_sourceChangesToEqualBytes_doesNotReload() = runComposeUiTest {
    val loader = FakeBitmapLoader(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))
    var bytes by mutableStateOf(byteArrayOf(1, 2, 3))
    setContent {
      AsyncImage(
        source = ImageSource.Bytes(bytes),
        bitmapLoader = loader,
        modifier = Modifier.testTag(TAG),
      )
    }
    waitForIdle()

    bytes = byteArrayOf(1, 2, 3)
    waitForIdle()
    val decodeCountAfterEqualBytes = loader.decodeBitmapCallCount
    bytes = byteArrayOf(4, 5, 6)
    waitForIdle()

    assertThat(decodeCountAfterEqualBytes).isEqualTo(1)
    assertThat(loader.decodeBitmapCallCount).isEqualTo(2)
  }

  @Test
  fun asyncImage_sourceChanges_showsPlaceholderWhileLoading() = runComposeUiTest {
    val loader = UriOnlyBitmapLoader { uri ->
      when (uri) {
        FIRST_URI -> Futures.immediateFuture(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))
        SECOND_URI -> SettableFuture.create()
        else -> Futures.immediateFailedFuture(IOException("Not found"))
      }
    }
    var source by mutableStateOf(ImageSource.Uri(FIRST_URI))
    setContent {
      AsyncImage(
        source = source,
        modifier = Modifier.wrapContentSize().testTag(TAG),
        bitmapLoader = loader,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
      )
    }
    assertDisplayedSizePx(IMAGE_SIZE_PX)

    source = ImageSource.Uri(SECOND_URI)

    assertDisplayedSizePx(PLACEHOLDER_SIZE_PX)
  }

  @Test
  fun asyncImage_sourceChangesWithKeepPreviousWhileLoading_showsPreviousImageUntilLoaded() =
    runComposeUiTest {
      val secondImage = SettableFuture.create<Bitmap>()
      val loader = UriOnlyBitmapLoader { uri ->
        when (uri) {
          FIRST_URI -> Futures.immediateFuture(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))
          SECOND_URI -> secondImage
          else -> Futures.immediateFailedFuture(IOException("Not found"))
        }
      }
      var source by mutableStateOf(ImageSource.Uri(FIRST_URI))
      setContent {
        AsyncImage(
          source = source,
          modifier = Modifier.wrapContentSize().testTag(TAG),
          bitmapLoader = loader,
          placeholder = placeholder,
          error = error,
          fallback = fallback,
          keepPreviousWhileLoading = true,
        )
      }
      assertDisplayedSizePx(IMAGE_SIZE_PX)

      source = ImageSource.Uri(SECOND_URI)
      waitForIdle()
      val sizeWhileLoading = displayedSizePx()
      secondImage.set(createBitmap(OTHER_IMAGE_SIZE_PX, OTHER_IMAGE_SIZE_PX))

      assertThat(sizeWhileLoading).isEqualTo(IMAGE_SIZE_PX)
      assertDisplayedSizePx(OTHER_IMAGE_SIZE_PX)
    }

  @Test
  fun asyncImage_keepPreviousWhileLoadingChangesToFalseWhileLoading_showsPlaceholderUntilLoaded() =
    runComposeUiTest {
      val secondImage = SettableFuture.create<Bitmap>()
      val loader = UriOnlyBitmapLoader { uri ->
        when (uri) {
          FIRST_URI -> Futures.immediateFuture(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))
          SECOND_URI -> secondImage
          else -> Futures.immediateFailedFuture(IOException("Not found"))
        }
      }
      var source by mutableStateOf(ImageSource.Uri(FIRST_URI))
      var keepPreviousWhileLoading by mutableStateOf(true)
      setContent {
        AsyncImage(
          source = source,
          modifier = Modifier.wrapContentSize().testTag(TAG),
          bitmapLoader = loader,
          placeholder = placeholder,
          error = error,
          fallback = fallback,
          keepPreviousWhileLoading = keepPreviousWhileLoading,
        )
      }
      assertDisplayedSizePx(IMAGE_SIZE_PX)
      source = ImageSource.Uri(SECOND_URI)
      waitForIdle()
      val sizeWhileLoadingWithKeepPrevious = displayedSizePx()

      keepPreviousWhileLoading = false
      waitForIdle()
      val sizeWhileLoadingWithoutKeepPrevious = displayedSizePx()
      secondImage.set(createBitmap(OTHER_IMAGE_SIZE_PX, OTHER_IMAGE_SIZE_PX))

      assertThat(sizeWhileLoadingWithKeepPrevious).isEqualTo(IMAGE_SIZE_PX)
      assertThat(sizeWhileLoadingWithoutKeepPrevious).isEqualTo(PLACEHOLDER_SIZE_PX)
      assertDisplayedSizePx(OTHER_IMAGE_SIZE_PX)
    }

  @Test
  fun asyncImage_sourceChangesWithKeepPreviousWhileLoadingAfterError_keepsErrorUntilLoaded() =
    runComposeUiTest {
      val secondImage = SettableFuture.create<Bitmap>()
      val loader = UriOnlyBitmapLoader { uri ->
        when (uri) {
          FIRST_URI -> Futures.immediateFailedFuture(RuntimeException("Failed to load"))
          SECOND_URI -> secondImage
          else -> Futures.immediateFailedFuture(IOException("Not found"))
        }
      }
      var source by mutableStateOf(ImageSource.Uri(FIRST_URI))
      setContent {
        AsyncImage(
          source = source,
          modifier = Modifier.wrapContentSize().testTag(TAG),
          bitmapLoader = loader,
          placeholder = placeholder,
          error = error,
          fallback = fallback,
          keepPreviousWhileLoading = true,
        )
      }
      assertDisplayedSizePx(ERROR_SIZE_PX)

      source = ImageSource.Uri(SECOND_URI)
      waitForIdle()
      val sizeWhileLoading = displayedSizePx()
      secondImage.set(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))

      assertThat(sizeWhileLoading).isEqualTo(ERROR_SIZE_PX)
      assertDisplayedSizePx(IMAGE_SIZE_PX)
    }

  @Test
  fun asyncImage_sourceChangesWithKeepPreviousWhileLoadingAfterFallback_keepsFallbackUntilLoaded() =
    runComposeUiTest {
      val imageFuture = SettableFuture.create<Bitmap>()
      val loader = FakeBitmapLoader(imageFuture)
      var source by mutableStateOf<ImageSource?>(null)
      setContent {
        AsyncImage(
          source = source,
          modifier = Modifier.wrapContentSize().testTag(TAG),
          bitmapLoader = loader,
          placeholder = placeholder,
          error = error,
          fallback = fallback,
          keepPreviousWhileLoading = true,
        )
      }
      assertDisplayedSizePx(FALLBACK_SIZE_PX)

      source = ImageSource.Uri(FIRST_URI)
      waitForIdle()
      val sizeWhileLoading = displayedSizePx()
      imageFuture.set(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))

      assertThat(sizeWhileLoading).isEqualTo(FALLBACK_SIZE_PX)
      assertDisplayedSizePx(IMAGE_SIZE_PX)
    }

  @Test
  fun asyncImage_bitmapLoaderChangesToNonNull_showsPlaceholderThenLoadedImage() = runComposeUiTest {
    val imageFuture = SettableFuture.create<Bitmap>()
    val customLoader = FakeBitmapLoader(imageFuture)
    var bitmapLoader by mutableStateOf<BitmapLoader?>(null)
    setContent {
      AsyncImage(
        source = ImageSource.Uri(FIRST_URI),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        bitmapLoader = bitmapLoader,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }
    assertDisplayedSizePx(ERROR_SIZE_PX)

    bitmapLoader = customLoader
    waitForIdle()
    val sizeWhileLoading = displayedSizePx()
    imageFuture.set(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))

    assertThat(sizeWhileLoading).isEqualTo(PLACEHOLDER_SIZE_PX)
    assertDisplayedSizePx(IMAGE_SIZE_PX)
  }

  @Test
  fun asyncImage_bitmapLoaderChangesToNonNullWithKeepPrevious_keepsErrorUntilLoaded() =
    runComposeUiTest {
      val imageFuture = SettableFuture.create<Bitmap>()
      val customLoader = FakeBitmapLoader(imageFuture)
      var bitmapLoader by mutableStateOf<BitmapLoader?>(null)
      setContent {
        AsyncImage(
          source = ImageSource.Uri(FIRST_URI),
          modifier = Modifier.wrapContentSize().testTag(TAG),
          bitmapLoader = bitmapLoader,
          placeholder = placeholder,
          error = error,
          fallback = fallback,
          keepPreviousWhileLoading = true,
          loadingContext = UnconfinedTestDispatcher(),
        )
      }
      assertDisplayedSizePx(ERROR_SIZE_PX)

      bitmapLoader = customLoader
      waitForIdle()
      val sizeWhileLoading = displayedSizePx()
      imageFuture.set(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))

      assertThat(sizeWhileLoading).isEqualTo(ERROR_SIZE_PX)
      assertDisplayedSizePx(IMAGE_SIZE_PX)
    }

  @Test
  fun asyncImage_bitmapLoaderChangesToNull_reloadsWithDefaultLoader() = runComposeUiTest {
    val customLoader = FakeBitmapLoader(createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX))
    var bitmapLoader by mutableStateOf<BitmapLoader?>(customLoader)
    setContent {
      AsyncImage(
        source = ImageSource.Uri(FIRST_URI),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        bitmapLoader = bitmapLoader,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = UnconfinedTestDispatcher(),
      )
    }
    assertDisplayedSizePx(IMAGE_SIZE_PX)

    bitmapLoader = null

    assertDisplayedSizePx(ERROR_SIZE_PX)
  }

  @Test
  fun asyncImage_loadingContextChanges_doesNotReload() = runComposeUiTest {
    val imageBytes = createTestImageBytes()
    val firstDispatcher = RecordingDispatcher()
    val secondDispatcher = RecordingDispatcher()
    var loadingContext: CoroutineContext by mutableStateOf(firstDispatcher)
    setContent {
      AsyncImage(
        source = ImageSource.Bytes(imageBytes),
        modifier = Modifier.wrapContentSize().testTag(TAG),
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        loadingContext = loadingContext,
      )
    }
    assertDisplayedSizePx(IMAGE_SIZE_PX)

    loadingContext = secondDispatcher
    waitForIdle()

    assertThat(firstDispatcher.dispatched).isTrue()
    assertThat(secondDispatcher.dispatched).isFalse()
  }

  private fun ComposeUiTest.displayedSizePx(): Int =
    onNodeWithTag(TAG).fetchSemanticsNode().size.width

  private fun ComposeUiTest.assertDisplayedSizePx(sizePx: Int) {
    assertDisplayedSizePx(widthPx = sizePx, heightPx = sizePx)
  }

  private fun ComposeUiTest.assertDisplayedSizePx(widthPx: Int, heightPx: Int) {
    with(density) {
      onNodeWithTag(TAG).assertWidthIsEqualTo(widthPx.toDp()).assertHeightIsEqualTo(heightPx.toDp())
    }
  }

  private fun Modifier.recordIntrinsicSize(onSize: (IntSize) -> Unit): Modifier =
    layout { measurable, constraints ->
      onSize(
        IntSize(
          measurable.maxIntrinsicWidth(Constraints.Infinity),
          measurable.maxIntrinsicHeight(Constraints.Infinity),
        )
      )
      val placeable = measurable.measure(constraints)
      layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }

  private fun registerImage(uri: Uri, imageBytes: ByteArray, onOpen: () -> Unit = {}) {
    shadowOf(ApplicationProvider.getApplicationContext<Context>().contentResolver)
      .registerInputStreamSupplier(uri) {
        onOpen()
        ByteArrayInputStream(imageBytes)
      }
  }

  private fun createTestImageBytes(): ByteArray {
    val bitmap = createBitmap(IMAGE_SIZE_PX, IMAGE_SIZE_PX)
    Canvas(bitmap).drawColor(Color.RED)
    val stream = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
    return stream.toByteArray()
  }

  private class RecordingDispatcher : CoroutineDispatcher() {
    var dispatched = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
      dispatched = true
      block.run()
    }
  }

  private companion object {
    const val TAG = "AsyncImageTag"
    const val IMAGE_SIZE_PX = 44
    const val OTHER_IMAGE_SIZE_PX = 55
    const val PLACEHOLDER_SIZE_PX = 11
    const val ERROR_SIZE_PX = 22
    const val FALLBACK_SIZE_PX = 33
    val FIRST_URI: Uri = "https://example.com/first.png".toUri()
    val SECOND_URI: Uri = "https://example.com/second.png".toUri()
  }
}
