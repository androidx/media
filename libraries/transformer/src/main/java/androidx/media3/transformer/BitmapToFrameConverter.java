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
package androidx.media3.transformer;

import static android.os.Build.VERSION.SDK_INT;
import static com.google.common.base.Preconditions.checkState;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.DataSpace;
import androidx.annotation.RequiresApi;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.Frame;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.Executor;
import org.jspecify.annotations.Nullable;

/**
 * Converter from {@link Bitmap} to {@link Frame}.
 *
 * <p>Caches a reusable pixel representation across repeated frames while creating a new {@link
 * Frame} with per-frame metadata and release callbacks on each {@link #convert} call. The cached
 * value is reused until the {@link Bitmap} instance or its {@link Bitmap#getGenerationId()
 * generation ID} changes, or the converter is {@linkplain #flush() flushed} or {@linkplain #close()
 * closed}.
 *
 * @param <T> The reusable representation cached for the current {@link Bitmap} (for example, a
 *     {@link ByteBuffer} or reference-counted {@link DefaultHardwareBufferFrame}).
 */
/* package */ abstract class BitmapToFrameConverter<T> implements AutoCloseable {

  private @Nullable Bitmap currentBitmap;
  private int currentBitmapGenerationId;
  private @Nullable T cachedValue;
  private boolean isClosed;

  /* package */ BitmapToFrameConverter() {
    currentBitmapGenerationId = C.INDEX_UNSET;
  }

  /** Creates a {@link Format} for {@code bitmap}, including converter-specific fields. */
  public final Format createFormat(Bitmap bitmap) {
    Format baseFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.IMAGE_RAW)
            .setWidth(bitmap.getWidth())
            .setHeight(bitmap.getHeight())
            .setColorInfo(resolveColorInfoFromBitmap(bitmap))
            .build();
    return amendFormatFromBitmap(bitmap, baseFormat);
  }

  /** Converts {@code bitmap} into a {@link Frame}, reusing the cached value when unchanged. */
  public final Frame convert(
      Bitmap bitmap,
      long contentTimeUs,
      Format format,
      Map<String, Object> metadata,
      Executor releaseExecutor,
      Runnable onFrameReleased) {
    checkState(!isClosed);
    @Nullable T value = cachedValue;
    if (value != null
        && (currentBitmap != bitmap || currentBitmapGenerationId != bitmap.getGenerationId())) {
      releaseCachedValue(value);
      value = null;
      cachedValue = null;
      currentBitmap = null;
      currentBitmapGenerationId = C.INDEX_UNSET;
    }
    if (value == null) {
      value = createCachedValue(bitmap);
      cachedValue = value;
      currentBitmap = bitmap;
      // Save the generationId after creating the cached value, as AndroidBitmap_unlockPixels can
      // cause the generationId to increment.
      currentBitmapGenerationId = bitmap.getGenerationId();
    }
    return createFrame(
        value, bitmap, contentTimeUs, format, metadata, releaseExecutor, onFrameReleased);
  }

  /** Releases any cached value and resets state. */
  public final void flush() {
    if (cachedValue != null) {
      releaseCachedValue(cachedValue);
      cachedValue = null;
      currentBitmap = null;
      currentBitmapGenerationId = C.INDEX_UNSET;
    }
  }

  @Override
  public final void close() {
    if (isClosed) {
      return;
    }
    isClosed = true;
    flush();
  }

  /** Creates the cached representation for {@code bitmap}. */
  protected abstract T createCachedValue(Bitmap bitmap);

  /**
   * Creates an output {@link Frame} from {@code cachedValue} that calls {@code onFrameReleased} on
   * {@code releaseExecutor} when released.
   */
  protected abstract Frame createFrame(
      T cachedValue,
      Bitmap bitmap,
      long contentTimeUs,
      Format format,
      Map<String, Object> metadata,
      Executor releaseExecutor,
      Runnable onFrameReleased);

  /**
   * Releases the converter's cached reference to {@code cachedValue}; previously created frames may
   * still be in use.
   */
  protected void releaseCachedValue(T cachedValue) {}

  /** Amends the base frame {@link Format} using properties of {@code bitmap}. */
  protected Format amendFormatFromBitmap(Bitmap bitmap, Format format) {
    return format;
  }

  private static ColorInfo resolveColorInfoFromBitmap(Bitmap bitmap) {
    if (SDK_INT >= 33) {
      return Api33.resolveColorInfoFromBitmap(bitmap);
    }
    return ColorInfo.SRGB_BT709_FULL;
  }

  @RequiresApi(33)
  private static final class Api33 {
    private static final ColorInfo BT2020_HLG_FULL =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_FULL)
            .setColorTransfer(C.COLOR_TRANSFER_HLG)
            .build();

    private static final ColorInfo BT2020_PQ_FULL =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_FULL)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .build();

    private static ColorInfo resolveColorInfoFromBitmap(Bitmap bitmap) {
      ColorSpace colorSpace = bitmap.getColorSpace();
      if (colorSpace != null) {
        return dataSpaceToColorInfo(colorSpace.getDataSpace());
      }
      return ColorInfo.SRGB_BT709_FULL;
    }

    private static ColorInfo dataSpaceToColorInfo(int dataSpace) {
      switch (dataSpace) {
        case DataSpace.STANDARD_BT2020 | DataSpace.TRANSFER_HLG | DataSpace.RANGE_FULL:
          return BT2020_HLG_FULL;
        case DataSpace.STANDARD_BT2020 | DataSpace.TRANSFER_ST2084 | DataSpace.RANGE_FULL:
          return BT2020_PQ_FULL;
        default:
          return ColorInfo.SRGB_BT709_FULL;
      }
    }
  }
}
