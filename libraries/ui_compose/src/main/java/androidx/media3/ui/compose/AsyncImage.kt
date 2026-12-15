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

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.annotation.RestrictTo
import androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope.Companion.DefaultFilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.Log
import androidx.media3.common.util.Util
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** An encoded image for [AsyncImage] to load. */
@RestrictTo(LIBRARY_GROUP)
sealed interface ImageSource {

  /** Compressed image data. Two instances are equal if their [bytes] have the same content. */
  class Bytes(val bytes: ByteArray) : ImageSource {
    override fun equals(other: Any?): Boolean = other is Bytes && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()
  }

  /** A [Uri][android.net.Uri] that points to an image. */
  data class Uri(val uri: android.net.Uri) : ImageSource
}

private const val TAG = "AsyncImage"

/**
 * Displays a bitmap loaded from [source].
 *
 * If [bitmapLoader] is not provided, it falls back to a default implementation that supports
 * reading local URIs (`content`, `android.resource`, `file`, and `asset` schemes, or file paths
 * without a scheme) and image bytes. The default implementation waits for the composable to be
 * measured, and decodes the image with a power-of-2 sample size so that it's no larger than needed
 * to fill the layout constraints with [contentScale]. It also rotates and flips JPEG and WebP
 * images as specified by their Exif orientation. The image isn't decoded again if the layout
 * constraints or [contentScale] change after it started loading.
 *
 * @param source The image to load, or `null` if there is no image.
 * @param modifier The [Modifier] to be applied to this composable.
 * @param contentDescription Text used by accessibility services to describe what this image
 *   represents.
 * @param alignment Optional alignment parameter used to place the [Painter] in the given bounds
 *   defined by the width and height.
 * @param contentScale Optional scale parameter used to determine the aspect ratio scaling to be
 *   used if the bounds are a different size from the intrinsic size of the [Painter].
 * @param alpha Optional opacity to be applied to the [Painter] when it is rendered onscreen.
 * @param colorFilter Optional [ColorFilter] to apply for the [Painter] when it is rendered
 *   onscreen.
 * @param filterQuality Sampling algorithm applied to the [bitmap][Bitmap] when it is scaled and
 *   drawn into the destination.
 * @param bitmapLoader Optional custom [BitmapLoader] to load the image. If `null`, a default loader
 *   that only supports local URIs and image bytes is used.
 * @param placeholder Optional [Painter] to display while the image is loading.
 * @param error Optional [Painter] to display if the image fails to load.
 * @param fallback Optional [Painter] to display if [source] is `null`. Defaults to [error].
 * @param keepPreviousWhileLoading Whether to keep displaying the result of the previous load (its
 *   image, [error] or [fallback]) instead of [placeholder] while a new load is in progress.
 * @param loadingContext Optional [CoroutineContext] in which the default loader reads and decodes
 *   the image, for example to run it on an application-provided
 *   [kotlinx.coroutines.CoroutineDispatcher]. Only used if [bitmapLoader] is `null`. If it doesn't
 *   contain a [kotlinx.coroutines.CoroutineDispatcher], the image is loaded on [Dispatchers.IO].
 *   Changing it doesn't restart a load in progress.
 */
@RestrictTo(LIBRARY_GROUP)
@Composable
fun AsyncImage(
  source: ImageSource?,
  modifier: Modifier = Modifier,
  contentDescription: String? = null,
  alignment: Alignment = Alignment.Center,
  contentScale: ContentScale = ContentScale.Fit,
  alpha: Float = DefaultAlpha,
  colorFilter: ColorFilter? = null,
  filterQuality: FilterQuality = DefaultFilterQuality,
  bitmapLoader: BitmapLoader? = null,
  placeholder: Painter? = null,
  error: Painter? = null,
  fallback: Painter? = error,
  keepPreviousWhileLoading: Boolean = false,
  loadingContext: CoroutineContext = EmptyCoroutineContext,
) {
  val appContext = LocalContext.current.applicationContext
  // Not a key of produceState, so that a new instance doesn't restart a load in progress.
  val currentLoadingContext by rememberUpdatedState(loadingContext)
  // The constraints that the composable was last measured with, which the default loader
  // downsamples the image to.
  val layoutConstraints = remember { LayoutConstraints() }
  // The last load that completed, or null if no load has completed yet.
  val load by
    produceState<CompletedLoad?>(initialValue = null, source, bitmapLoader) {
      val bitmap = source?.let {
        runCatching {
            loadBitmap(
              appContext,
              it,
              bitmapLoader,
              layoutConstraints,
              contentScale,
              currentLoadingContext,
            )
          }
          .onFailure { e ->
            ensureActive()
            Log.w(TAG, "Failed to load image", e)
          }
          .getOrNull()
      }
      value = CompletedLoad(source, bitmapLoader, bitmap)
    }

  val bitmapPainter =
    remember(load?.bitmap, filterQuality) {
      load?.bitmap?.asImageBitmap()?.let {
        BitmapPainter(image = it, filterQuality = filterQuality)
      }
    }

  val displayLoad =
    when {
      source == null -> EMPTY_LOAD
      load?.source == source && load?.bitmapLoader == bitmapLoader -> load
      keepPreviousWhileLoading -> load
      else -> null
    }
  val painter =
    when {
      displayLoad == null -> placeholder
      displayLoad.source == null -> fallback
      displayLoad.bitmap == null -> error
      else -> bitmapPainter
    }

  val sizedModifier = modifier.layout { measurable, constraints ->
    layoutConstraints.setConstraints(constraints)
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
  }

  painter?.let {
    Image(
      painter = it,
      contentDescription = contentDescription,
      modifier = sizedModifier,
      alignment = alignment,
      contentScale = contentScale,
      alpha = alpha,
      colorFilter = colorFilter,
    )
  } ?: Box(sizedModifier)
}

private suspend fun loadBitmap(
  context: Context,
  source: ImageSource,
  bitmapLoader: BitmapLoader?,
  layoutConstraints: LayoutConstraints,
  contentScale: ContentScale,
  loadingContext: CoroutineContext,
): Bitmap =
  if (bitmapLoader != null) {
    when (source) {
      is ImageSource.Bytes -> bitmapLoader.decodeBitmap(source.bytes).await()
      is ImageSource.Uri -> bitmapLoader.loadBitmap(source.uri).await()
    }
  } else {
    // Wait until the composable is measured with a non-zero size to downsample the image to.
    val constraints = layoutConstraints.awaitNonZero()
    when (source) {
      is ImageSource.Bytes ->
        defaultDecodeByteArray(source.bytes, constraints, contentScale, loadingContext)
      is ImageSource.Uri ->
        defaultLoadUri(context, source.uri, constraints, contentScale, loadingContext)
    }
  }

private suspend fun defaultDecodeByteArray(
  data: ByteArray,
  constraints: Constraints,
  contentScale: ContentScale,
  loadingContext: CoroutineContext,
): Bitmap =
  withContext(Dispatchers.IO + loadingContext) {
    decodeSampledBitmap(
      constraints,
      contentScale,
      openExifStream = { ByteArrayInputStream(data) },
    ) { options ->
      BitmapFactory.decodeByteArray(data, /* offset= */ 0, data.size, options)
    }
  }

private suspend fun defaultLoadUri(
  context: Context,
  uri: Uri,
  constraints: Constraints,
  contentScale: ContentScale,
  loadingContext: CoroutineContext,
): Bitmap =
  withContext(Dispatchers.IO + loadingContext) {
    decodeSampledBitmap(
      constraints,
      contentScale,
      openExifStream = { openUriInputStream(context, uri) },
    ) { options ->
      // Open a fresh stream per pass so that the encoded image is streamed rather than buffered.
      openUriInputStream(context, uri).use {
        BitmapFactory.decodeStream(it, /* outPadding= */ null, options)
      }
    }
  }

/**
 * Decodes a bitmap, downsampling it when [canDownsample] is true and applying its Exif orientation.
 *
 * When downsampling can apply, [decode] is called twice: first with `inJustDecodeBounds = true` to
 * read the image's dimensions, and then with `inSampleSize` set. Otherwise [decode] is called once.
 * [openExifStream] is called once if the image format may contain Exif orientation data.
 */
private fun decodeSampledBitmap(
  constraints: Constraints,
  contentScale: ContentScale,
  openExifStream: () -> InputStream,
  decode: (BitmapFactory.Options) -> Bitmap?,
): Bitmap {
  val options = BitmapFactory.Options()
  var orientation: ExifOrientation? = null
  if (canDownsample(constraints, contentScale)) {
    options.inJustDecodeBounds = true
    decode(options)
    // Don't decode again if it isn't an image that BitmapFactory can decode.
    if (options.outWidth <= 0 || options.outHeight <= 0) {
      throw ParserException.createForMalformedContainer(
        "Could not decode image dimensions",
        /* cause= */ null,
      )
    }
    orientation = readExifOrientation(options.outMimeType, openExifStream)
    options.inJustDecodeBounds = false
    options.inSampleSize = calculateInSampleSize(options, orientation, constraints, contentScale)
  }
  val bitmap = checkDecoded(decode(options))
  return (orientation ?: readExifOrientation(options.outMimeType, openExifStream)).applyTo(bitmap)
}

/**
 * Returns whether an image can be downsampled for [constraints] and [contentScale] without
 * shrinking it below the size needed to fill [constraints].
 */
private fun canDownsample(constraints: Constraints, contentScale: ContentScale): Boolean {
  if (constraints.isZero) {
    return false
  }
  return when (contentScale) {
    ContentScale.FillWidth -> constraints.hasBoundedWidth
    ContentScale.FillHeight -> constraints.hasBoundedHeight
    ContentScale.Fit,
    ContentScale.Inside -> constraints.hasBoundedWidth || constraints.hasBoundedHeight
    ContentScale.Crop,
    ContentScale.FillBounds -> constraints.hasBoundedWidth && constraints.hasBoundedHeight
    // Downsampling would shrink images drawn with None, FixedScale or custom scales.
    else -> false
  }
}

/**
 * Returns the sample size to decode an image whose bounds were decoded into [options], so that it's
 * at least as large as needed to fill [constraints] with [contentScale] once it's in [orientation].
 */
private fun calculateInSampleSize(
  options: BitmapFactory.Options,
  orientation: ExifOrientation,
  constraints: Constraints,
  contentScale: ContentScale,
): Int =
  if (orientation.swapsDimensions) {
    calculateInSampleSize(options.outHeight, options.outWidth, constraints, contentScale)
  } else {
    calculateInSampleSize(options.outWidth, options.outHeight, constraints, contentScale)
  }

/**
 * Returns the largest power-of-2 sample size that decodes a [width] x [height] image at least as
 * large as needed to fill [constraints] with [contentScale], or 1 if the image shouldn't be
 * downsampled.
 */
private fun calculateInSampleSize(
  width: Int,
  height: Int,
  constraints: Constraints,
  contentScale: ContentScale,
): Int {
  if (width <= 0 || height <= 0 || !canDownsample(constraints, contentScale)) {
    return 1
  }
  // An unbounded axis doesn't limit the size of the image, so its sample size is 0.
  val widthSampleSize =
    if (constraints.hasBoundedWidth) (width / constraints.maxWidth).takeHighestOneBit() else 0
  val heightSampleSize =
    if (constraints.hasBoundedHeight) (height / constraints.maxHeight).takeHighestOneBit() else 0
  return when (contentScale) {
    ContentScale.FillWidth -> widthSampleSize
    ContentScale.FillHeight -> heightSampleSize
    ContentScale.Fit,
    ContentScale.Inside -> maxOf(widthSampleSize, heightSampleSize)
    ContentScale.Crop,
    ContentScale.FillBounds -> minOf(widthSampleSize, heightSampleSize)
    else -> 1
  }.coerceAtLeast(1)
}

/**
 * The image formats whose Exif orientation is applied.
 *
 * For these formats, [ExifInterface] reads the stream sequentially without keeping what it has read
 * (see `ExifInterface.shouldSupportSeek`), and for a JPEG it stops where the image data starts.
 *
 * Unlike Coil, HEIC and HEIF are excluded because [ExifInterface] currently reads the whole of
 * these files into memory while parsing them.
 *
 * Other formats rarely have an Exif orientation, and looking for it can mean reading the whole file
 * (e.g. a PNG).
 */
// TODO(b/578000767): Expand this set (e.g. HEIC/HEIF) and migrate off ExifInterface(InputStream)
// once ExifInterface supports seekable sources without buffering.
private val EXIF_MIME_TYPES = setOf(MimeTypes.IMAGE_JPEG, MimeTypes.IMAGE_WEBP)

/**
 * Returns the Exif orientation of an image of type [mimeType], read from the stream returned by
 * [openInputStream], or [ExifOrientation.NORMAL] if it doesn't have one or it can't be read.
 *
 * For a JPEG, [ExifInterface] stops reading where the image data starts, so it doesn't read the
 * rest of the file, such as the video in a motion photo.
 */
private fun readExifOrientation(
  mimeType: String?,
  openInputStream: () -> InputStream,
): ExifOrientation {
  if (mimeType !in EXIF_MIME_TYPES) {
    return ExifOrientation.NORMAL
  }
  val exifInterface =
    try {
      openInputStream().use { ExifInterface(it) }
    } catch (e: Exception) {
      // Carry on without the orientation, but don't catch errors such as OutOfMemoryError.
      Log.w(TAG, "Failed to read Exif orientation", e)
      return ExifOrientation.NORMAL
    }
  return ExifOrientation(exifInterface.rotationDegrees, exifInterface.isFlipped)
}

/**
 * The orientation of an image from its Exif data: a horizontal flip if [isFlipped], followed by a
 * clockwise rotation by [rotationDegrees] (see [ExifInterface.getRotationDegrees]).
 */
// TODO(b/595370611): Share bitmap decoding and Exif handling with BitmapUtil.
private class ExifOrientation(val rotationDegrees: Int, val isFlipped: Boolean) {

  /** Whether the image's width and height are swapped once it's in this orientation. */
  val swapsDimensions: Boolean
    get() = rotationDegrees == 90 || rotationDegrees == 270

  /**
   * Returns [bitmap] in this orientation. If that needs a new bitmap, [bitmap] is recycled so that
   * the unrotated pixels don't stay in memory until it's garbage collected.
   */
  fun applyTo(bitmap: Bitmap): Bitmap {
    if (rotationDegrees == 0 && !isFlipped) {
      return bitmap
    }
    val matrix =
      Matrix().apply {
        if (isFlipped) {
          postScale(-1f, 1f)
        }
        if (rotationDegrees != 0) {
          postRotate(rotationDegrees.toFloat())
        }
      }
    val orientedBitmap =
      Bitmap.createBitmap(
        bitmap,
        /* x= */ 0,
        /* y= */ 0,
        bitmap.width,
        bitmap.height,
        matrix,
        /* filter= */ false,
      )
    if (orientedBitmap !== bitmap) {
      bitmap.recycle()
    }
    return orientedBitmap
  }

  companion object {
    val NORMAL = ExifOrientation(rotationDegrees = 0, isFlipped = false)
  }
}

// The URI may be untrusted (e.g. MediaMetadata.artworkUri set by another app's session), but its
// content is only decoded into a bitmap drawn by this composable, and is never returned to whoever
// provided the URI.
@Suppress("ContentResolverUri")
private fun openUriInputStream(context: Context, uri: Uri): InputStream {
  // TODO: b/575394983 - Compare schemes case-insensitively, together with DefaultDataSource.
  val scheme = uri.scheme
  val assetPath = Util.getAssetPath(uri)
  return when {
    assetPath != null -> context.assets.open(assetPath)
    // Like DefaultDataSource, treat a URI without a scheme as a file path.
    Util.isLocalFileUri(uri) ->
      FileInputStream(uri.path ?: throw IOException("Invalid file URI: $uri"))
    scheme == ContentResolver.SCHEME_CONTENT || scheme == ContentResolver.SCHEME_ANDROID_RESOURCE ->
      context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open $uri")
    else -> throw IOException("Unsupported or invalid URI: $uri")
  }
}

/** Returns [bitmap], or throws if it's `null` because [BitmapFactory] couldn't decode the image. */
private fun checkDecoded(bitmap: Bitmap?): Bitmap =
  bitmap
    ?: throw ParserException.createForMalformedContainer(
      "Could not decode image data",
      /* cause= */ null,
    )

/**
 * The constraints that [AsyncImage] was last measured with, which a load can wait for.
 *
 * Like Coil's `ConstraintsSizeResolver`, it keeps the latest constraints and the continuations of
 * the loads waiting for non-zero ones, rather than using a flow. It's only accessed on the main
 * thread: the layout modifier sets the constraints, and the load waits for them before switching to
 * its loading context.
 */
private class LayoutConstraints {

  private var latestConstraints = Constraints.fixed(width = 0, height = 0)
  private var continuations = mutableListOf<Continuation<Unit>>()

  /** Sets the constraints that the composable is measured with, resuming the waiting loads. */
  fun setConstraints(constraints: Constraints) {
    latestConstraints = constraints
    if (!constraints.isZero && continuations.isNotEmpty()) {
      val resumedContinuations = continuations
      continuations = mutableListOf()
      resumedContinuations.forEach { it.resume(Unit) }
    }
  }

  /**
   * Returns the latest constraints, waiting until the composable is measured with a non-zero size.
   */
  suspend fun awaitNonZero(): Constraints {
    // Loop in case the constraints became zero again before the resumed load ran.
    while (latestConstraints.isZero) {
      var continuation: Continuation<Unit>? = null
      try {
        suspendCancellableCoroutine {
          continuation = it
          continuations += it
        }
      } finally {
        // Only removes anything if the load was cancelled while waiting.
        continuations.remove(continuation)
      }
    }
    return latestConstraints
  }
}

/**
 * The result of loading [source] with [bitmapLoader]. [bitmap] is `null` if [source] is `null` or
 * the load failed.
 */
private class CompletedLoad(
  val source: ImageSource?,
  val bitmapLoader: BitmapLoader?,
  val bitmap: Bitmap?,
)

/** The [CompletedLoad] displayed when there is no source to load. */
private val EMPTY_LOAD = CompletedLoad(source = null, bitmapLoader = null, bitmap = null)
