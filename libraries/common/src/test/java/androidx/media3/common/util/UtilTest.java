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
package androidx.media3.common.util;

import static androidx.media3.common.util.Util.binarySearchCeil;
import static androidx.media3.common.util.Util.binarySearchFloor;
import static androidx.media3.common.util.Util.contentEquals;
import static androidx.media3.common.util.Util.contentHashCode;
import static androidx.media3.common.util.Util.escapeFileName;
import static androidx.media3.common.util.Util.getCodecsOfType;
import static androidx.media3.common.util.Util.getInt24;
import static androidx.media3.common.util.Util.getStringForTime;
import static androidx.media3.common.util.Util.gzip;
import static androidx.media3.common.util.Util.maxValue;
import static androidx.media3.common.util.Util.minValue;
import static androidx.media3.common.util.Util.parseXsDateTime;
import static androidx.media3.common.util.Util.parseXsDuration;
import static androidx.media3.common.util.Util.percentFloat;
import static androidx.media3.common.util.Util.putInt24;
import static androidx.media3.common.util.Util.unescapeFileName;
import static androidx.media3.test.utils.TestUtil.buildTestData;
import static androidx.media3.test.utils.TestUtil.buildTestString;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.robolectric.annotation.Config.NEWEST_SDK;

import android.annotation.SuppressLint;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.media.AudioFormat;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.SparseArray;
import android.util.SparseLongArray;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.test.utils.ImmutableByteArray;
import androidx.media3.test.utils.TestUtil;
import com.google.common.io.ByteStreams;
import com.google.common.primitives.Bytes;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Formatter;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/** Unit tests for {@link Util}. */
@RunWith(RobolectricTestParameterInjector.class)
public class UtilTest {

  private static final int TIMEOUT_MS = 10000;

  @Test
  public void toByteArray_fromIntArray() {
    assertThat(Util.toByteArray(Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE))
        .isEqualTo(
            Bytes.concat(
                TestUtil.createByteArray(0x80, 0, 0, 0),
                TestUtil.createByteArray(0xFF, 0xFF, 0xFF, 0xFF),
                TestUtil.createByteArray(0, 0, 0, 0),
                TestUtil.createByteArray(0, 0, 0, 1),
                TestUtil.createByteArray(0x7F, 0xFF, 0xFF, 0xFF)));
  }

  @Test
  public void toByteArray_fromFloat() {
    assertThat(Util.toByteArray(Float.MAX_VALUE))
        .isEqualTo(TestUtil.createByteArray(0x7F, 0x7F, 0xFF, 0xFF));

    assertThat(Util.toByteArray(Float.MIN_VALUE))
        .isEqualTo(TestUtil.createByteArray(0x00, 0x00, 0x00, 0x01));

    assertThat(Util.toByteArray(0)).isEqualTo(TestUtil.createByteArray(0x00, 0x00, 0x00, 0x00));

    assertThat(Util.toByteArray(1.0f)).isEqualTo(TestUtil.createByteArray(0x3F, 0x80, 0x00, 0x00));

    assertThat(Util.toByteArray(-1.0f)).isEqualTo(TestUtil.createByteArray(0xBF, 0x80, 0x00, 0x00));
  }

  @Test
  public void addWithOverflowDefault_withoutOverFlow_returnsSum() {
    long res = Util.addWithOverflowDefault(5, 10, /* overflowResult= */ 0);
    assertThat(res).isEqualTo(15);

    res = Util.addWithOverflowDefault(Long.MAX_VALUE - 1, 1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(Long.MAX_VALUE);

    res = Util.addWithOverflowDefault(Long.MIN_VALUE + 1, -1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(Long.MIN_VALUE);
  }

  @Test
  public void addWithOverflowDefault_withOverFlow_returnsOverflowDefault() {
    long res = Util.addWithOverflowDefault(Long.MAX_VALUE, 1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(12345);

    res = Util.addWithOverflowDefault(Long.MIN_VALUE, -1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(12345);
  }

  @Test
  public void subtrackWithOverflowDefault_withoutUnderflow_returnsSubtract() {
    long res = Util.subtractWithOverflowDefault(5, 10, /* overflowResult= */ 0);
    assertThat(res).isEqualTo(-5);

    res = Util.subtractWithOverflowDefault(Long.MIN_VALUE + 1, 1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(Long.MIN_VALUE);

    res = Util.subtractWithOverflowDefault(Long.MAX_VALUE - 1, -1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(Long.MAX_VALUE);
  }

  @Test
  public void subtrackWithOverflowDefault_withUnderflow_returnsOverflowDefault() {
    long res = Util.subtractWithOverflowDefault(Long.MIN_VALUE, 1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(12345);

    res = Util.subtractWithOverflowDefault(Long.MAX_VALUE, -1, /* overflowResult= */ 12345);
    assertThat(res).isEqualTo(12345);
  }

  @Test
  public void percentInt_smallValues() {
    assertThat(Util.percentInt(3, 9)).isEqualTo(33);
    assertThat(Util.percentInt(3, 3)).isEqualTo(100);
  }

  @Test
  public void percentInt_smallNegativeValues() {
    assertThat(Util.percentInt(-3, -9)).isEqualTo(33);
    assertThat(Util.percentInt(-3, 9)).isEqualTo(-33);
    assertThat(Util.percentInt(3, -9)).isEqualTo(-33);
    assertThat(Util.percentInt(-3, -3)).isEqualTo(100);
  }

  @Test
  public void percentInt_largeValuesDontOverflow() {
    assertThat(Util.percentInt(Long.MAX_VALUE / 4, Long.MAX_VALUE / 2)).isEqualTo(50);
  }

  @Test
  public void percentInt_largeNegativeValuesDontOverflow() {
    assertThat(Util.percentInt(Long.MIN_VALUE / 4, Long.MIN_VALUE / 2)).isEqualTo(50);
  }

  @Test
  public void percentInt_resultLargerThan100() {
    assertThat(Util.percentInt(20, 5)).isEqualTo(400);
  }

  @Test
  public void percentInt_resultOverflowsInt_saturatedCast() {
    assertThat(Util.percentInt(Integer.MAX_VALUE * 3L, 2)).isEqualTo(Integer.MAX_VALUE);
  }

  @Test
  public void percentFloat_numeratorEqualToDenominator_returnsOneHundred() {
    // With numerator and denominator both being 812345L, the percentage calculated in another way
    // (numerator * 100f / denominator) will be 99.99999f. We then use this value to verify that
    // this doesn't happen for Util.percent() method.
    assertThat(percentFloat(812345L, 812345L)).isEqualTo(100f);
  }

  @Test
  public void percentFloat_numeratorNotEqualToDenominator_returnsCorrectValue() {
    assertThat(percentFloat(500L, 2000L)).isEqualTo(25f);
  }

  @Test
  public void percentFloat_positiveNumeratorAndZeroDenominator_returnsPositiveInfinity() {
    assertThat(percentFloat(1L, 0L)).isPositiveInfinity();
  }

  @Test
  public void percentFloat_negativeNumeratorAndZeroDenominator_returnsNegativeInfinity() {
    assertThat(percentFloat(-1L, 0L)).isNegativeInfinity();
  }

  @Test
  public void percentFloat_numeratorAndDenominatorAreBothZero_returnsNaN() {
    assertThat(percentFloat(0L, 0L)).isNaN();
  }

  @Test
  public void inferContentType_handlesHlsIsmUris() {
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.ism/manifest(format=m3u8-aapl)")))
        .isEqualTo(C.CONTENT_TYPE_HLS);
    assertThat(
            Util.inferContentType(
                Uri.parse("http://a.b/c.ism/manifest(format=m3u8-aapl,quality=hd)")))
        .isEqualTo(C.CONTENT_TYPE_HLS);
    assertThat(
            Util.inferContentType(
                Uri.parse("http://a.b/c.ism/manifest(quality=hd,format=m3u8-aapl)")))
        .isEqualTo(C.CONTENT_TYPE_HLS);
  }

  @Test
  public void inferContentType_handlesHlsIsmV3Uris() {
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.ism/manifest(format=m3u8-aapl-v3)")))
        .isEqualTo(C.CONTENT_TYPE_HLS);
    assertThat(
            Util.inferContentType(
                Uri.parse("http://a.b/c.ism/manifest(format=m3u8-aapl-v3,quality=hd)")))
        .isEqualTo(C.CONTENT_TYPE_HLS);
    assertThat(
            Util.inferContentType(
                Uri.parse("http://a.b/c.ism/manifest(quality=hd,format=m3u8-aapl-v3)")))
        .isEqualTo(C.CONTENT_TYPE_HLS);
  }

  @Test
  public void inferContentType_handlesDashIsmUris() {
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.isml/manifest(format=mpd-time-csf)")))
        .isEqualTo(C.CONTENT_TYPE_DASH);
    assertThat(
            Util.inferContentType(
                Uri.parse("http://a.b/c.isml/manifest(format=mpd-time-csf,quality=hd)")))
        .isEqualTo(C.CONTENT_TYPE_DASH);
    assertThat(
            Util.inferContentType(
                Uri.parse("http://a.b/c.isml/manifest(quality=hd,format=mpd-time-csf)")))
        .isEqualTo(C.CONTENT_TYPE_DASH);
  }

  @Test
  public void inferContentType_handlesSmoothStreamingIsmUris() {
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.ism"))).isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.isml"))).isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.ism/"))).isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.isml/"))).isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.ism/Manifest")))
        .isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.isml/manifest")))
        .isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.isml/manifest(filter=x)")))
        .isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.isml/manifest_hd")))
        .isEqualTo(C.CONTENT_TYPE_SS);
  }

  @Test
  public void inferContentType_handlesOtherIsmUris() {
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.ism/video.mp4")))
        .isEqualTo(C.CONTENT_TYPE_OTHER);
    assertThat(Util.inferContentType(Uri.parse("http://a.b/c.ism/prefix-manifest")))
        .isEqualTo(C.CONTENT_TYPE_OTHER);
  }

  /**
   * Test that the deprecated {@link Util#inferContentType(String)} works when passed only a file
   * extension and the leading dot.
   */
  @SuppressWarnings("deprecation")
  @Test
  public void inferContentType_extensionAsPath() {
    assertThat(Util.inferContentType(".m3u8")).isEqualTo(C.CONTENT_TYPE_HLS);
    assertThat(Util.inferContentType(".mpd")).isEqualTo(C.CONTENT_TYPE_DASH);
    assertThat(Util.inferContentType(".ism")).isEqualTo(C.TYPE_SS);
    assertThat(Util.inferContentType(".isml")).isEqualTo(C.TYPE_SS);
    assertThat(Util.inferContentType(".mp4")).isEqualTo(C.CONTENT_TYPE_OTHER);
  }

  // Testing deprecated method.
  @SuppressWarnings("deprecation")
  @Test
  public void inferContentType_extensionOverride() {
    assertThat(
            Util.inferContentType(
                Uri.parse("file:///path/to/something.mpd"), /* overrideExtension= */ null))
        .isEqualTo(C.CONTENT_TYPE_DASH);
    assertThat(
            Util.inferContentType(
                Uri.parse("file:///path/to/something.mpd"), /* overrideExtension= */ ""))
        .isEqualTo(C.CONTENT_TYPE_DASH);
    assertThat(
            Util.inferContentType(
                Uri.parse("file:///path/to/something.mpd"), /* overrideExtension= */ "m3u8"))
        .isEqualTo(C.CONTENT_TYPE_HLS);
  }

  @Test
  public void inferContentTypeForExtension() {
    assertThat(Util.inferContentTypeForExtension("m3u8")).isEqualTo(C.CONTENT_TYPE_HLS);
    assertThat(Util.inferContentTypeForExtension("mpd")).isEqualTo(C.CONTENT_TYPE_DASH);
    assertThat(Util.inferContentTypeForExtension("ism")).isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentTypeForExtension("isml")).isEqualTo(C.CONTENT_TYPE_SS);
    assertThat(Util.inferContentTypeForExtension("mp4")).isEqualTo(C.CONTENT_TYPE_OTHER);
  }

  @Test
  public void fixSmoothStreamingIsmManifestUri_addsManifestSuffix() {
    assertThat(Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.ism")))
        .isEqualTo(Uri.parse("http://a.b/c.ism/Manifest"));
    assertThat(Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.isml")))
        .isEqualTo(Uri.parse("http://a.b/c.isml/Manifest"));

    assertThat(Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.ism/")))
        .isEqualTo(Uri.parse("http://a.b/c.ism/Manifest"));
    assertThat(Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.isml/")))
        .isEqualTo(Uri.parse("http://a.b/c.isml/Manifest"));
  }

  @Test
  public void fixSmoothStreamingIsmManifestUri_doesNotAlterManifestUri() {
    assertThat(Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.ism/Manifest")))
        .isEqualTo(Uri.parse("http://a.b/c.ism/Manifest"));
    assertThat(Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.isml/Manifest")))
        .isEqualTo(Uri.parse("http://a.b/c.isml/Manifest"));
    assertThat(
            Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.ism/Manifest(filter=x)")))
        .isEqualTo(Uri.parse("http://a.b/c.ism/Manifest(filter=x)"));
    assertThat(Util.fixSmoothStreamingIsmManifestUri(Uri.parse("http://a.b/c.ism/Manifest_hd")))
        .isEqualTo(Uri.parse("http://a.b/c.ism/Manifest_hd"));
  }

  @Test
  public void getAssetPath_assetUri_returnsAssetPath(
      @TestParameter({
            "asset:///path/to/asset",
            "asset:///android_asset/path/to/asset",
            "asset://android_asset/path/to/asset",
            "asset://authority/path/to/asset",
            "file:///android_asset/path/to/asset",
            "/android_asset/path/to/asset"
          })
          String uriString) {
    assertThat(Util.getAssetPath(Uri.parse(uriString))).isEqualTo("path/to/asset");
  }

  @Test
  public void getAssetPath_nonAssetUri_returnsNull(
      @TestParameter({
            "file:///path/to/file",
            "/path/to/file",
            "file://android_asset/path/to/asset",
            "file://authority/android_asset/path/to/asset",
            "content://authority/android_asset/path",
            "https://example.com/android_asset/path",
            "asset:path/to/asset"
          })
          String uriString) {
    assertThat(Util.getAssetPath(Uri.parse(uriString))).isNull();
  }

  @Test
  public void arrayBinarySearchFloor_emptyArrayAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                new int[0], /* value= */ 0, /* inclusive= */ false, /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void arrayBinarySearchFloor_emptyArrayAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                new int[0], /* value= */ 0, /* inclusive= */ false, /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void arrayBinarySearchFloor_targetSmallerThanValuesAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 3, 5},
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void arrayBinarySearchFloor_targetSmallerThanValuesAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 3, 5},
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void arrayBinarySearchFloor_targetBiggerThanValues_returnsLastIndex() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 3, 5},
                /* value= */ 6,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(2);
  }

  @Test
  public void
      arrayBinarySearchFloor_targetEqualToFirstValueAndInclusiveFalseAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 1, 1, 1, 1, 3, 5},
                /* value= */ 1,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void
      arrayBinarySearchFloor_targetEqualToFirstValueAndInclusiveFalseAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 1, 1, 1, 1, 3, 5},
                /* value= */ 1,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void
      arrayBinarySearchFloor_targetInArrayAndInclusiveTrue_returnsFirstIndexWithValueEqualToTarget() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 1, 1, 1, 1, 3, 5},
                /* value= */ 1,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(0);
  }

  @Test
  public void
      arrayBinarySearchFloor_targetBetweenValuesAndInclusiveFalse_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 1, 1, 1, 1, 3, 5},
                /* value= */ 2,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(4);
  }

  @Test
  public void
      arrayBinarySearchFloor_targetBetweenValuesAndInclusiveTrue_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchFloor(
                new int[] {1, 1, 1, 1, 1, 3, 5},
                /* value= */ 2,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(4);
  }

  @Test
  public void longArrayBinarySearchFloor_emptyArrayAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                new LongArray(), /* value= */ 0, /* inclusive= */ false, /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void longArrayBinarySearchFloor_emptyArrayAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                new LongArray(), /* value= */ 0, /* inclusive= */ false, /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void
      longArrayBinarySearchFloor_targetSmallerThanValuesAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 3, 5),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void longArrayBinarySearchFloor_targetSmallerThanValuesAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 3, 5),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void longArrayBinarySearchFloor_targetBiggerThanValues_returnsLastIndex() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 3, 5),
                /* value= */ 6,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(2);
  }

  @Test
  public void
      longArrayBinarySearchFloor_targetEqualToFirstValueAndInclusiveFalseAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 1,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void
      longArrayBinarySearchFloor_targetEqualToFirstValueAndInclusiveFalseAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 1,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void
      longArrayBinarySearchFloor_targetInArrayAndInclusiveTrue_returnsFirstIndexWithValueEqualToTarget() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 1,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(0);
  }

  @Test
  public void
      longArrayBinarySearchFloor_targetBetweenValuesAndInclusiveFalse_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 2,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(4);
  }

  @Test
  public void
      longArrayBinarySearchFloor_targetBetweenValuesAndInclusiveTrue_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchFloor(
                newLongArray(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 2,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(4);
  }

  @Test
  public void listBinarySearchFloor_emptyListAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                new ArrayList<>(),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void listBinarySearchFloor_emptyListAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                new ArrayList<>(),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void listBinarySearchFloor_targetSmallerThanValuesAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 3, 5),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void listBinarySearchFloor_targetSmallerThanValuesAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 3, 5),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void listBinarySearchFloor_targetBiggerThanValues_returnsLastIndex() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 3, 5),
                /* value= */ 6,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(2);
  }

  @Test
  public void
      listBinarySearchFloor_targetEqualToFirstValueAndInclusiveFalseAndStayInBoundsFalse_returnsMinus1() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 1,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(-1);
  }

  @Test
  public void
      listBinarySearchFloor_targetEqualToFirstValueAndInclusiveFalseAndStayInBoundsTrue_returns0() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 1,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(0);
  }

  @Test
  public void
      listBinarySearchFloor_targetInListAndInclusiveTrue_returnsFirstIndexWithValueEqualToTarget() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 1,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(0);
  }

  @Test
  public void
      listBinarySearchFloor_targetBetweenValuesAndInclusiveFalse_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 2,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(4);
  }

  @Test
  public void
      listBinarySearchFloor_targetBetweenValuesAndInclusiveTrue_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchFloor(
                Arrays.asList(1, 1, 1, 1, 1, 3, 5),
                /* value= */ 2,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(4);
  }

  @Test
  public void arrayBinarySearchCeil_emptyArrayAndStayInBoundsFalse_returns0() {
    assertThat(
            binarySearchCeil(
                new int[0], /* value= */ 0, /* inclusive= */ false, /* stayInBounds= */ false))
        .isEqualTo(0);
  }

  @Test
  public void arrayBinarySearchCeil_emptyArrayAndStayInBoundsTrue_returnsMinus1() {
    assertThat(
            binarySearchCeil(
                new int[0], /* value= */ 0, /* inclusive= */ false, /* stayInBounds= */ true))
        .isEqualTo(-1);
  }

  @Test
  public void arrayBinarySearchCeil_targetSmallerThanValues_returns0() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5},
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(0);
  }

  @Test
  public void arrayBinarySearchCeil_targetBiggerThanValuesAndStayInBoundsFalse_returnsLength() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5},
                /* value= */ 6,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(3);
  }

  @Test
  public void arrayBinarySearchCeil_targetBiggerThanValuesAndStayInBoundsTrue_returnsLastIndex() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5},
                /* value= */ 6,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(2);
  }

  @Test
  public void
      arrayBinarySearchCeil_targetEqualToLastValueAndInclusiveFalseAndStayInBoundsFalse_returnsLength() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5, 5, 5, 5, 5},
                /* value= */ 5,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(7);
  }

  @Test
  public void
      arrayBinarySearchCeil_targetEqualToLastValueAndInclusiveFalseAndStayInBoundsTrue_returnsLastIndex() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5, 5, 5, 5, 5},
                /* value= */ 5,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(6);
  }

  @Test
  public void
      arrayBinarySearchCeil_targetInArrayAndInclusiveTrue_returnsLastIndexWithValueEqualToTarget() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5, 5, 5, 5, 5},
                /* value= */ 5,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(6);
  }

  @Test
  public void
      arrayBinarySearchCeil_targetBetweenValuesAndInclusiveFalse_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5, 5, 5, 5, 5},
                /* value= */ 4,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(2);
  }

  @Test
  public void
      arrayBinarySearchCeil_targetBetweenValuesAndInclusiveTrue_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchCeil(
                new int[] {1, 3, 5, 5, 5, 5, 5},
                /* value= */ 4,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(2);
  }

  @Test
  public void listBinarySearchCeil_emptyListAndStayInBoundsFalse_returns0() {
    assertThat(
            binarySearchCeil(
                new ArrayList<>(),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(0);
  }

  @Test
  public void listBinarySearchCeil_emptyListAndStayInBoundsTrue_returnsMinus1() {
    assertThat(
            binarySearchCeil(
                new ArrayList<>(),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(-1);
  }

  @Test
  public void listBinarySearchCeil_targetSmallerThanValues_returns0() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5),
                /* value= */ 0,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(0);
  }

  @Test
  public void listBinarySearchCeil_targetBiggerThanValuesAndStayInBoundsFalse_returnsLength() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5),
                /* value= */ 6,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(3);
  }

  @Test
  public void listBinarySearchCeil_targetBiggerThanValuesAndStayInBoundsTrue_returnsLastIndex() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5),
                /* value= */ 6,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(2);
  }

  @Test
  public void
      listBinarySearchCeil_targetEqualToLastValueAndInclusiveFalseAndStayInBoundsFalse_returnsLength() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5, 5, 5, 5, 5),
                /* value= */ 5,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(7);
  }

  @Test
  public void
      listBinarySearchCeil_targetEqualToLastValueAndInclusiveFalseAndStayInBoundsTrue_returnsLastIndex() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5, 5, 5, 5, 5),
                /* value= */ 5,
                /* inclusive= */ false,
                /* stayInBounds= */ true))
        .isEqualTo(6);
  }

  @Test
  public void
      listBinarySearchCeil_targetInListAndInclusiveTrue_returnsLastIndexWithValueEqualToTarget() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5, 5, 5, 5, 5),
                /* value= */ 5,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(6);
  }

  @Test
  public void
      listBinarySearchCeil_targetBetweenValuesAndInclusiveFalse_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5, 5, 5, 5, 5),
                /* value= */ 4,
                /* inclusive= */ false,
                /* stayInBounds= */ false))
        .isEqualTo(2);
  }

  @Test
  public void
      listBinarySearchCeil_targetBetweenValuesAndInclusiveTrue_returnsIndexWhereTargetShouldBeInserted() {
    assertThat(
            binarySearchCeil(
                Arrays.asList(1, 3, 5, 5, 5, 5, 5),
                /* value= */ 4,
                /* inclusive= */ true,
                /* stayInBounds= */ false))
        .isEqualTo(2);
  }

  @Test
  public void sparseLongArrayMinValue_returnsMinValue() {
    SparseLongArray sparseLongArray = new SparseLongArray();
    sparseLongArray.put(0, 12);
    sparseLongArray.put(25, 10);
    sparseLongArray.put(42, 11);

    assertThat(minValue(sparseLongArray)).isEqualTo(10);
  }

  @Test
  public void sparseLongArrayMinValue_emptyArray_throws() {
    assertThrows(NoSuchElementException.class, () -> minValue(new SparseLongArray()));
  }

  @Test
  public void sparseLongArrayMaxValue_returnsMaxValue() {
    SparseLongArray sparseLongArray = new SparseLongArray();
    sparseLongArray.put(0, 2);
    sparseLongArray.put(25, 10);
    sparseLongArray.put(42, 1);

    assertThat(maxValue(sparseLongArray)).isEqualTo(10);
  }

  @Test
  public void sparseLongArrayMaxValue_emptyArray_throws() {
    assertThrows(NoSuchElementException.class, () -> maxValue(new SparseLongArray()));
  }

  @Test
  @Config(sdk = NEWEST_SDK) // Too slow to run on all SDKs.
  public void sampleCountToDuration_thenDurationToSampleCount_returnsOriginalValue() {
    // Use co-prime increments, to maximise 'discord' between sampleCount and sampleRate.
    for (long originalSampleCount = 0; originalSampleCount < 100_000; originalSampleCount += 97) {
      for (int sampleRate = 89; sampleRate < 1_000_000; sampleRate += 89) {
        long calculatedSampleCount =
            Util.durationUsToSampleCount(
                Util.sampleCountToDurationUs(originalSampleCount, sampleRate), sampleRate);
        assertWithMessage("sampleCount=%s, sampleRate=%s", originalSampleCount, sampleRate)
            .that(calculatedSampleCount)
            .isEqualTo(originalSampleCount);
      }
    }
  }

  @Test
  public void durationToSampleCount_doesntOverflowWithLargeDuration() {
    // Choose a durationUs & sampleRate that will overflow a signed 64-bit integer if they are
    // multiplied together, but not if the durationUs is converted to seconds first.
    long sampleCount =
        Util.durationUsToSampleCount(
            /* durationUs= */ Long.MAX_VALUE / 100_000, /* sampleRate= */ 192_000);
    assertThat(sampleCount).isEqualTo(17708874310762L);
  }

  @Test
  public void sampleCountToDuration_doesntOverflowWithLargeDuration() {
    // Choose a sampleCount that will overflow a signed 64-bit integer if it is multiplied directly
    // by C.MICROS_PER_SECOND, but not if it is divided by sampleRate first.
    long durationUs =
        Util.sampleCountToDurationUs(
            /* sampleCount= */ Long.MAX_VALUE / 100_000, /* sampleRate= */ 192_000);
    assertThat(durationUs).isEqualTo(480383960252848L);
  }

  @Test
  public void parseXsDuration_returnsParsedDurationInMillis() {
    assertThat(parseXsDuration("PT150.279S")).isEqualTo(150_279L);
    assertThat(parseXsDuration("PT1.500S")).isEqualTo(1_500L);
    assertThat(parseXsDuration("PT2S")).isEqualTo(2_000L);
    assertThat(parseXsDuration("PT1.5S")).isEqualTo(1_500L);
    assertThat(parseXsDuration("PT1.05S")).isEqualTo(1_050L);
    assertThat(parseXsDuration("PT.5S")).isEqualTo(500L);
    assertThat(parseXsDuration("PT1.S")).isEqualTo(1_000L);
    assertThat(parseXsDuration("PT1.001S")).isEqualTo(1_001L);
    assertThat(parseXsDuration("PT1.013S")).isEqualTo(1_013L);
    assertThat(parseXsDuration("-PT1.013S")).isEqualTo(-1_013L);
    assertThat(parseXsDuration("PT1H2M3.001S")).isEqualTo(3_723_001L);
    assertThat(parseXsDuration("P1Y2M3DT4H5M6.007S")).isEqualTo(37_090_292_007L);
    assertThat(parseXsDuration("-P1Y2M3DT4H5M6.007S")).isEqualTo(-37_090_292_007L);
    assertThat(parseXsDuration("PT")).isEqualTo(0L);
    assertThat(parseXsDuration("PT1.00100000000000000000S")).isEqualTo(1_001L);
    assertThat(parseXsDuration("P3425130501M")).isEqualTo(9_007_199_258_569_239_000L);
  }

  @Test
  public void parseXsDuration_subMillisecondPrecision_truncatesTowardZero() {
    assertThat(parseXsDuration("PT1.0006S")).isEqualTo(1_000L);
    assertThat(parseXsDuration("PT1.0004S")).isEqualTo(1_000L);
    assertThat(parseXsDuration("-PT1.0006S")).isEqualTo(-1_000L);
    assertThat(parseXsDuration("-PT0.0009S")).isEqualTo(0L);
    assertThat(parseXsDuration("0.000001")).isEqualTo(3L);
    assertThat(parseXsDuration("0.0000002")).isEqualTo(0L);
    assertThat(parseXsDuration("-0.0000002")).isEqualTo(0L);
    assertThat(parseXsDuration("0.0000003")).isEqualTo(1L);
    assertThat(parseXsDuration("-0.0000003")).isEqualTo(-1L);
    assertThat(parseXsDuration("0.0002777777777777777")).isEqualTo(999L);
    assertThat(parseXsDuration("0.0002777777777777778")).isEqualTo(1_000L);
  }

  @Test
  public void parseXsDuration_plainNumber_returnsHoursInMillis() {
    assertThat(parseXsDuration("2")).isEqualTo(7_200_000L);
    assertThat(parseXsDuration("1.5")).isEqualTo(5_400_000L);
    assertThat(parseXsDuration("+1.5")).isEqualTo(5_400_000L);
    assertThat(parseXsDuration("-1.5")).isEqualTo(-5_400_000L);
    assertThat(parseXsDuration("0.011")).isEqualTo(39_600L);
    assertThat(parseXsDuration("-0.011")).isEqualTo(-39_600L);
    assertThat(parseXsDuration("0.019")).isEqualTo(68_400L);
    assertThat(parseXsDuration(" 0.011 ")).isEqualTo(39_600L);
    assertThat(parseXsDuration(".5")).isEqualTo(1_800_000L);
    assertThat(parseXsDuration("1.")).isEqualTo(3_600_000L);
  }

  @Test
  public void parseXsDuration_overflow_saturatesToLongBounds() {
    assertThat(parseXsDuration("PT9223372036854775.807S")).isEqualTo(Long.MAX_VALUE);
    assertThat(parseXsDuration("PT9223372036854775.808S")).isEqualTo(Long.MAX_VALUE);
    assertThat(parseXsDuration("-PT9223372036854775.807S")).isEqualTo(-Long.MAX_VALUE);
    assertThat(parseXsDuration("-PT9223372036854775.808S")).isEqualTo(Long.MIN_VALUE);
    assertThat(parseXsDuration("-PT9223372036854775.809S")).isEqualTo(Long.MIN_VALUE);
    assertThat(parseXsDuration("PT2562047788015H12M55.808S")).isEqualTo(Long.MAX_VALUE);
    assertThat(parseXsDuration("-PT2562047788015H12M55.809S")).isEqualTo(Long.MIN_VALUE);
    assertThat(parseXsDuration("P999999999Y")).isEqualTo(Long.MAX_VALUE);
    assertThat(parseXsDuration("-P999999999Y")).isEqualTo(Long.MIN_VALUE);
    assertThat(parseXsDuration("PT18446744073709551615S")).isEqualTo(Long.MAX_VALUE);
    assertThat(parseXsDuration("-PT18446744073709551615S")).isEqualTo(Long.MIN_VALUE);
    assertThat(parseXsDuration("999999999999999")).isEqualTo(Long.MAX_VALUE);
    assertThat(parseXsDuration("-999999999999999")).isEqualTo(Long.MIN_VALUE);
  }

  @Test
  public void parseXsDuration_invalidInput_throwsNumberFormatException(
      @TestParameter({
            "",
            "   ",
            "invalid",
            "NaN",
            "Infinity",
            "-Infinity",
            "5.0E-4",
            "PY",
            "PTS",
            "PT.S",
            "PT1.2.3S",
            "P999999999YT1.2.3S",
            ".",
            "+.",
            "-.",
            "+",
            "-",
            "1.2.3",
            "1.5abc",
            "999999999999999999999999abc"
          })
          String invalidInput) {
    assertThrows(NumberFormatException.class, () -> parseXsDuration(invalidInput));
  }

  @Test
  public void parseXsDateTime_returnsParsedDateTimeInMillis(
      @TestParameter({"T", "t", " "}) String separator) throws Exception {
    assertThat(parseXsDateTime("2014-06-19" + separator + "23:07:42")).isEqualTo(1403219262000L);
    assertThat(parseXsDateTime("2014-08-06" + separator + "11:00:00Z")).isEqualTo(1407322800000L);
    assertThat(parseXsDateTime("2014-08-06" + separator + "11:00:00,000Z"))
        .isEqualTo(1407322800000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55-08:00"))
        .isEqualTo(1411161535000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55+0100"))
        .isEqualTo(1411129135000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55.000-0800"))
        .isEqualTo(1411161535000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55.000-800"))
        .isEqualTo(1411161535000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55-08")).isEqualTo(1411161535000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55.000-8"))
        .isEqualTo(1411161535000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55+01")).isEqualTo(1411129135000L);
    assertThat(parseXsDateTime("2014-09-19" + separator + "13:18:55+1")).isEqualTo(1411129135000L);
  }

  @Test
  public void toUnsignedLong_withPositiveValue_returnsValue() {
    int x = 0x05D67F23;

    long result = Util.toUnsignedLong(x);

    assertThat(result).isEqualTo(0x05D67F23L);
  }

  @Test
  public void toUnsignedLong_withNegativeValue_returnsValue() {
    int x = 0xF5D67F23;

    long result = Util.toUnsignedLong(x);

    assertThat(result).isEqualTo(0xF5D67F23L);
  }

  @Test
  public void toLong_withZeroValue_returnsZero() {
    assertThat(Util.toLong(0, 0)).isEqualTo(0);
  }

  @Test
  public void toLong_withLongValue_returnsValue() {
    assertThat(Util.toLong(1, -4)).isEqualTo(0x1FFFFFFFCL);
  }

  @Test
  public void toLong_withBigValue_returnsValue() {
    assertThat(Util.toLong(0x7ABCDEF, 0x12345678)).isEqualTo(0x7ABCDEF_12345678L);
  }

  @Test
  public void toLong_withMaxValue_returnsValue() {
    assertThat(Util.toLong(0x0FFFFFFF, 0xFFFFFFFF)).isEqualTo(0x0FFFFFFF_FFFFFFFFL);
  }

  @Test
  public void toLong_withBigNegativeValue_returnsValue() {
    assertThat(Util.toLong(0xFEDCBA, 0x87654321)).isEqualTo(0xFEDCBA_87654321L);
  }

  @Test
  public void getBytesFromHexString_caseInsensitive() {
    assertThat(Util.getBytesFromHexString("12fC06")).isEqualTo(createByteArray(0x12, 0xFC, 0x06));
  }

  @Test
  public void getBytesFromHexString_invalidCharacters_throws() {
    assertThrows(IllegalArgumentException.class, () -> Util.getBytesFromHexString("FOOBAR"));
  }

  @Test
  public void getBytesFromHexString_oddLength_throws() {
    assertThrows(IllegalArgumentException.class, () -> Util.getBytesFromHexString("12F"));
  }

  @Test
  public void toHexString_returnsHexString() {
    byte[] bytes = createByteArray(0x12, 0xFC, 0x06);

    assertThat(Util.toHexString(bytes)).isEqualTo("12fc06");
  }

  @Test
  public void toHexString_withOffsetAndLength_returnsHexString() {
    byte[] bytes = createByteArray(0x12, 0xFC, 0x06, 0x2B);

    assertThat(Util.toHexString(bytes, /* offset= */ 1, /* length= */ 2)).isEqualTo("fc06");
  }

  @Test
  public void getCodecsOfType_withNull_returnsNull() {
    assertThat(getCodecsOfType(null, C.TRACK_TYPE_VIDEO)).isNull();
  }

  @Test
  public void getCodecsOfType_withInvalidTrackType_returnsNull() {
    assertThat(getCodecsOfType("avc1.64001e,vp9.63.1", C.TRACK_TYPE_AUDIO)).isNull();
  }

  @Test
  public void getCodecsOfType_withAudioTrack_returnsCodec() {
    assertThat(getCodecsOfType(" vp9.63.1, ec-3 ", C.TRACK_TYPE_AUDIO)).isEqualTo("ec-3");
  }

  @Test
  public void getCodecsOfType_withVideoTrack_returnsCodec() {
    assertThat(getCodecsOfType("avc1.61e, vp9.63.1, ec-3 ", C.TRACK_TYPE_VIDEO))
        .isEqualTo("avc1.61e,vp9.63.1");
    assertThat(getCodecsOfType("avc1.61e, vp9.63.1, ec-3 ", C.TRACK_TYPE_VIDEO))
        .isEqualTo("avc1.61e,vp9.63.1");
  }

  @Test
  public void getCodecsOfType_withInvalidCodec_returnsNull() {
    assertThat(getCodecsOfType("invalidCodec1, invalidCodec2 ", C.TRACK_TYPE_AUDIO)).isNull();
  }

  @Test
  public void unescapeFileName_invalidFileName_returnsNull() {
    assertThat(Util.unescapeFileName("%a")).isNull();
    assertThat(Util.unescapeFileName("%xyz")).isNull();
  }

  @Test
  public void escapeUnescapeFileName_returnsEscapedString() {
    assertEscapeUnescapeFileName("just+a regular+fileName", "just+a regular+fileName");
    assertEscapeUnescapeFileName("key:value", "key%3avalue");
    assertEscapeUnescapeFileName("<>:\"/\\|?*%", "%3c%3e%3a%22%2f%5c%7c%3f%2a%25");

    Random random = new Random(0);
    for (int i = 0; i < 1000; i++) {
      String string = buildTestString(1000, random);
      assertEscapeUnescapeFileName(string);
    }
  }

  @Test
  public void getDataUriForString_returnsCorrectDataUri() {
    assertThat(
            Util.getDataUriForString(/* mimeType= */ "text/plain", "Some Data!<>:\"/\\|?*%")
                .toString())
        .isEqualTo("data:text/plain;base64,U29tZSBEYXRhITw+OiIvXHw/KiU=");
  }

  @Test
  public void crc32_returnsUpdatedCrc32() {
    byte[] bytes = {0x5F, 0x78, 0x04, 0x7B, 0x5F};
    int start = 1;
    int end = 4;
    int initialValue = 0xFFFFFFFF;

    int result = Util.crc32(bytes, start, end, initialValue);

    assertThat(result).isEqualTo(0x67CE9747);
  }

  @Test
  public void crc32_withByteBuffer_returnsUpdatedCrc32() {
    ByteBuffer buffer =
        ByteBuffer.wrap(new byte[] {0x00, 0x5F, 0x78, 0x04, 0x7B, 0x5F}, 1, 5).slice();
    int start = 1;
    int end = 4;
    int initialValue = 0xFFFFFFFF;

    int result = Util.crc32(buffer, start, end, initialValue);

    assertThat(result).isEqualTo(0x67CE9747);
  }

  @Test
  public void crc32_withDirectByteBuffer_returnsUpdatedCrc32() {
    byte[] data = new byte[] {0x5F, 0x78, 0x04, 0x7B, 0x5F};
    ByteBuffer buffer = ByteBuffer.allocateDirect(data.length);
    buffer.put(data).flip();
    int start = 1;
    int end = 4;
    int initialValue = 0xFFFFFFFF;

    int result = Util.crc32(buffer, start, end, initialValue);

    assertThat(result).isEqualTo(0x67CE9747);
  }

  @Test
  public void crc8_returnsUpdatedCrc8() {
    byte[] bytes = {0x5F, 0x78, 0x04, 0x7B, 0x5F};
    int start = 1;
    int end = 4;
    int initialValue = 0;

    int result = Util.crc8(bytes, start, end, initialValue);

    assertThat(result).isEqualTo(0x4);
  }

  @Test
  public void gzip_resultInflatesBackToOriginalValue() throws Exception {
    byte[] input = buildTestData(20);

    byte[] deflated = gzip(input);

    byte[] inflated =
        ByteStreams.toByteArray(new GZIPInputStream(new ByteArrayInputStream(deflated)));
    assertThat(inflated).isEqualTo(input);
  }

  @Test
  public void getBigEndianInt_fromBigEndian() {
    byte[] bytes = {0x1F, 0x2E, 0x3D, 0x4C};
    ByteBuffer byteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);

    assertThat(Util.getBigEndianInt(byteBuffer, 0)).isEqualTo(0x1F2E3D4C);
  }

  @Test
  public void getBigEndianInt_fromLittleEndian() {
    byte[] bytes = {(byte) 0xC2, (byte) 0xD3, (byte) 0xE4, (byte) 0xF5};
    ByteBuffer byteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);

    assertThat(Util.getBigEndianInt(byteBuffer, 0)).isEqualTo(0xC2D3E4F5);
  }

  @Test
  public void getBigEndianInt_unaligned() {
    byte[] bytes = {9, 8, 7, 6, 5};
    ByteBuffer byteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);

    assertThat(Util.getBigEndianInt(byteBuffer, 1)).isEqualTo(0x08070605);
  }

  @Test
  public void createReadOnlyByteBuffer_fromLittleEndian_preservesByteOrder() {
    byte[] bytes = {1, 2, 3, 4};
    ByteBuffer byteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    ByteBuffer readOnlyByteBuffer = Util.createReadOnlyByteBuffer(byteBuffer);

    assertThat(readOnlyByteBuffer.order()).isEqualTo(ByteOrder.LITTLE_ENDIAN);
    assertThat(byteBuffer.getInt()).isEqualTo(readOnlyByteBuffer.getInt());
  }

  @Test
  public void createReadOnlyByteBuffer_fromBigEndian_preservesByteOrder() {
    byte[] bytes = {1, 2, 3, 4};
    ByteBuffer byteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
    ByteBuffer readOnlyByteBuffer = Util.createReadOnlyByteBuffer(byteBuffer);

    assertThat(readOnlyByteBuffer.order()).isEqualTo(ByteOrder.BIG_ENDIAN);
    assertThat(byteBuffer.getInt()).isEqualTo(readOnlyByteBuffer.getInt());
  }

  @Test
  public void inflate_withDeflatedData_success() {
    byte[] testData = buildTestData(/*arbitrary test data size*/ 256 * 1024);
    byte[] compressedData = new byte[testData.length * 2];
    Deflater compresser = new Deflater(9);
    compresser.setInput(testData);
    compresser.finish();
    int compressedDataLength = compresser.deflate(compressedData);
    compresser.end();

    ParsableByteArray input = new ParsableByteArray(compressedData, compressedDataLength);
    ParsableByteArray output = new ParsableByteArray();
    assertThat(Util.inflate(input, output, /* inflater= */ null)).isTrue();
    assertThat(output.limit()).isEqualTo(testData.length);
    assertThat(Arrays.copyOf(output.getData(), output.limit())).isEqualTo(testData);
  }

  @Test
  public void inflate_withDataAtMaxOutputSize_succeeds() {
    int maxOutputSize = 4096;
    byte[] testData = new byte[maxOutputSize];
    testData[0] = 1;
    testData[maxOutputSize - 1] = 2;
    ParsableByteArray input = new ParsableByteArray(deflate(testData));
    ParsableByteArray output = new ParsableByteArray(16);
    output.setPosition(10);

    boolean inflated = Util.inflate(input, output, /* inflater= */ null, maxOutputSize);

    assertThat(inflated).isTrue();
    assertThat(output.getPosition()).isEqualTo(0);
    assertThat(output.limit()).isEqualTo(maxOutputSize);
    assertThat(Arrays.copyOf(output.getData(), output.limit())).isEqualTo(testData);
  }

  @Test
  public void inflate_withDataExceedingMaxOutputSize_returnsFalse(
      @TestParameter({"0", "16384"}) int initialOutputCapacity) {
    int maxOutputSize = 4096;
    byte[] testData = new byte[maxOutputSize + 1];
    ParsableByteArray input = new ParsableByteArray(deflate(testData));
    ParsableByteArray output = new ParsableByteArray(initialOutputCapacity);

    boolean inflated = Util.inflate(input, output, /* inflater= */ null, maxOutputSize);

    assertThat(inflated).isFalse();
    assertThat(output.capacity()).isEqualTo(0);
  }

  @Test
  public void inflate_withDefaultLimitExceeded_returnsFalse() {
    byte[] oversizedData = new byte[Util.MAX_INFLATE_OUTPUT_SIZE_BYTES + 1];
    ParsableByteArray input = new ParsableByteArray(deflate(oversizedData));
    ParsableByteArray output = new ParsableByteArray();

    boolean inflated = Util.inflate(input, output, /* inflater= */ null);

    assertThat(inflated).isFalse();
    assertThat(output.capacity()).isEqualTo(0);
  }

  @Test
  public void inflate_withTruncatedData_returnsFalseAndClearsOutput() {
    byte[] compressed = deflate(buildTestData(128));
    ParsableByteArray input = new ParsableByteArray(compressed, compressed.length - 2);
    ParsableByteArray output = new ParsableByteArray(16);

    boolean inflated =
        Util.inflate(input, output, /* inflater= */ null, /* maxOutputSizeBytes= */ 4096);

    assertThat(inflated).isFalse();
    assertThat(output.capacity()).isEqualTo(0);
  }

  @Test
  public void inflate_withCorruptData_returnsFalseAndClearsOutput() {
    ParsableByteArray input = new ParsableByteArray(createByteArray(0x78, 0x9C, 0x06));
    ParsableByteArray output = new ParsableByteArray(16);

    boolean inflated =
        Util.inflate(input, output, /* inflater= */ null, /* maxOutputSizeBytes= */ 4096);

    assertThat(inflated).isFalse();
    assertThat(output.capacity()).isEqualTo(0);
  }

  @Test
  public void inflate_withPresetDictionary_returnsFalseAndClearsOutput() {
    ParsableByteArray input =
        new ParsableByteArray(deflate(buildTestData(128), new byte[] {1, 2, 3, 4}));
    ParsableByteArray output = new ParsableByteArray(16);

    boolean inflated =
        Util.inflate(input, output, /* inflater= */ null, /* maxOutputSizeBytes= */ 4096);

    assertThat(inflated).isFalse();
    assertThat(output.capacity()).isEqualTo(0);
  }

  @Test
  public void inflate_withSmallerWindow_succeeds() {
    byte[] testData = buildTestData(128);
    byte[] compressed = deflate(testData);
    // Replace CINFO with a 512-byte zlib window (0x18) and recalculate FCHECK.
    int compressionMethodAndInfo = 0x18;
    int flags = compressed[1] & 0xE0;
    compressed[0] = (byte) compressionMethodAndInfo;
    compressed[1] = (byte) (flags + (31 - ((compressionMethodAndInfo << 8) | flags) % 31) % 31);
    ParsableByteArray input = new ParsableByteArray(compressed);
    ParsableByteArray output = new ParsableByteArray();

    boolean inflated =
        Util.inflate(input, output, /* inflater= */ null, /* maxOutputSizeBytes= */ 4096);

    assertThat(inflated).isTrue();
    assertThat(output.getPosition()).isEqualTo(0);
    assertThat(output.limit()).isEqualTo(testData.length);
    assertThat(Arrays.copyOf(output.getData(), output.limit())).isEqualTo(testData);
  }

  @Test
  public void inflate_withInvalidMaxOutputSize_throwsIllegalArgumentException(
      @TestParameter({"-1", "2147483647"}) int maxOutputSize) {
    ParsableByteArray input = new ParsableByteArray(deflate(new byte[16]));
    ParsableByteArray output = new ParsableByteArray();

    assertThrows(
        IllegalArgumentException.class,
        () -> Util.inflate(input, output, /* inflater= */ null, maxOutputSize));
  }

  @Test
  public void inflate_withProvidedInflaterAfterOversizedFailure_resetsAndReusesInflater() {
    int maxOutputSize = 4096;
    byte[] validData = buildTestData(128);
    ParsableByteArray oversizedInput = new ParsableByteArray(deflate(new byte[maxOutputSize + 1]));
    ParsableByteArray validInput = new ParsableByteArray(deflate(validData));
    ParsableByteArray output = new ParsableByteArray();
    Inflater inflater = new Inflater();

    boolean oversizedResult;
    boolean validResult;
    try {
      oversizedResult = Util.inflate(oversizedInput, output, inflater, maxOutputSize);
      validResult = Util.inflate(validInput, output, inflater, maxOutputSize);
    } finally {
      inflater.end();
    }

    assertThat(oversizedResult).isFalse();
    assertThat(validResult).isTrue();
    assertThat(output.limit()).isEqualTo(validData.length);
    assertThat(Arrays.copyOf(output.getData(), output.limit())).isEqualTo(validData);
  }

  @Test
  public void normalizeLanguageCode_keepsUndefinedTagsUnchanged() {
    assertThat(Util.normalizeLanguageCode(null)).isNull();
    assertThat(Util.normalizeLanguageCode("")).isEmpty();
    assertThat(Util.normalizeLanguageCode("und")).isEqualTo("und");
    assertThat(Util.normalizeLanguageCode("DoesNotExist")).isEqualTo("doesnotexist");
  }

  @Test
  public void normalizeLanguageCode_normalizesCodeToTwoLetterISOAndLowerCase_keepingAllSubtags() {
    assertThat(Util.normalizeLanguageCode("es")).isEqualTo("es");
    assertThat(Util.normalizeLanguageCode("spa")).isEqualTo("es");
    assertThat(Util.normalizeLanguageCode("es-AR")).isEqualTo("es-ar");
    assertThat(Util.normalizeLanguageCode("SpA-ar")).isEqualTo("es-ar");
    assertThat(Util.normalizeLanguageCode("es_AR")).isEqualTo("es-ar");
    assertThat(Util.normalizeLanguageCode("spa_ar")).isEqualTo("es-ar");
    assertThat(Util.normalizeLanguageCode("es-AR-dialect")).isEqualTo("es-ar-dialect");
    // Regional subtag (South America)
    assertThat(Util.normalizeLanguageCode("ES-419")).isEqualTo("es-419");
    // Script subtag (Simplified Taiwanese)
    assertThat(Util.normalizeLanguageCode("zh-hans-tw")).isEqualTo("zh-hans-tw");
    assertThat(Util.normalizeLanguageCode("zho-hans-tw")).isEqualTo("zh-hans-tw");
    // Non-spec compliant subtags.
    assertThat(Util.normalizeLanguageCode("sv-illegalSubtag")).isEqualTo("sv-illegalsubtag");
  }

  @Test
  public void normalizeLanguageCode_iso6392BibliographicalAndTextualCodes_areNormalizedToSameTag() {
    // See https://en.wikipedia.org/wiki/List_of_ISO_639-2_codes.
    assertThat(Util.normalizeLanguageCode("alb")).isEqualTo(Util.normalizeLanguageCode("sqi"));
    assertThat(Util.normalizeLanguageCode("arm")).isEqualTo(Util.normalizeLanguageCode("hye"));
    assertThat(Util.normalizeLanguageCode("baq")).isEqualTo(Util.normalizeLanguageCode("eus"));
    assertThat(Util.normalizeLanguageCode("bur")).isEqualTo(Util.normalizeLanguageCode("mya"));
    assertThat(Util.normalizeLanguageCode("chi")).isEqualTo(Util.normalizeLanguageCode("zho"));
    assertThat(Util.normalizeLanguageCode("cze")).isEqualTo(Util.normalizeLanguageCode("ces"));
    assertThat(Util.normalizeLanguageCode("dut")).isEqualTo(Util.normalizeLanguageCode("nld"));
    assertThat(Util.normalizeLanguageCode("fre")).isEqualTo(Util.normalizeLanguageCode("fra"));
    assertThat(Util.normalizeLanguageCode("geo")).isEqualTo(Util.normalizeLanguageCode("kat"));
    assertThat(Util.normalizeLanguageCode("ger")).isEqualTo(Util.normalizeLanguageCode("deu"));
    assertThat(Util.normalizeLanguageCode("gre")).isEqualTo(Util.normalizeLanguageCode("ell"));
    assertThat(Util.normalizeLanguageCode("ice")).isEqualTo(Util.normalizeLanguageCode("isl"));
    assertThat(Util.normalizeLanguageCode("mac")).isEqualTo(Util.normalizeLanguageCode("mkd"));
    assertThat(Util.normalizeLanguageCode("mao")).isEqualTo(Util.normalizeLanguageCode("mri"));
    assertThat(Util.normalizeLanguageCode("may")).isEqualTo(Util.normalizeLanguageCode("msa"));
    assertThat(Util.normalizeLanguageCode("per")).isEqualTo(Util.normalizeLanguageCode("fas"));
    assertThat(Util.normalizeLanguageCode("rum")).isEqualTo(Util.normalizeLanguageCode("ron"));
    assertThat(Util.normalizeLanguageCode("slo")).isEqualTo(Util.normalizeLanguageCode("slk"));
    assertThat(Util.normalizeLanguageCode("scc")).isEqualTo(Util.normalizeLanguageCode("srp"));
    assertThat(Util.normalizeLanguageCode("tib")).isEqualTo(Util.normalizeLanguageCode("bod"));
    assertThat(Util.normalizeLanguageCode("wel")).isEqualTo(Util.normalizeLanguageCode("cym"));
  }

  @Test
  public void
      normalizeLanguageCode_deprecatedLanguageTagsAndModernReplacement_areNormalizedToSameTag() {
    // See https://en.wikipedia.org/wiki/List_of_ISO_639-1_codes, "ISO 639:1988"
    assertThat(Util.normalizeLanguageCode("in")).isEqualTo(Util.normalizeLanguageCode("id"));
    assertThat(Util.normalizeLanguageCode("in")).isEqualTo(Util.normalizeLanguageCode("ind"));
    assertThat(Util.normalizeLanguageCode("iw")).isEqualTo(Util.normalizeLanguageCode("he"));
    assertThat(Util.normalizeLanguageCode("iw")).isEqualTo(Util.normalizeLanguageCode("heb"));
    assertThat(Util.normalizeLanguageCode("ji")).isEqualTo(Util.normalizeLanguageCode("yi"));
    assertThat(Util.normalizeLanguageCode("ji")).isEqualTo(Util.normalizeLanguageCode("yid"));

    // Legacy tags
    assertThat(Util.normalizeLanguageCode("i-lux")).isEqualTo(Util.normalizeLanguageCode("lb"));
    assertThat(Util.normalizeLanguageCode("i-lux")).isEqualTo(Util.normalizeLanguageCode("ltz"));
    assertThat(Util.normalizeLanguageCode("i-hak")).isEqualTo(Util.normalizeLanguageCode("hak"));
    assertThat(Util.normalizeLanguageCode("i-hak")).isEqualTo(Util.normalizeLanguageCode("zh-hak"));
    assertThat(Util.normalizeLanguageCode("i-navajo")).isEqualTo(Util.normalizeLanguageCode("nv"));
    assertThat(Util.normalizeLanguageCode("i-navajo")).isEqualTo(Util.normalizeLanguageCode("nav"));
    assertThat(Util.normalizeLanguageCode("no-bok")).isEqualTo(Util.normalizeLanguageCode("nb"));
    assertThat(Util.normalizeLanguageCode("no-bok")).isEqualTo(Util.normalizeLanguageCode("nob"));
    assertThat(Util.normalizeLanguageCode("no-nyn")).isEqualTo(Util.normalizeLanguageCode("nn"));
    assertThat(Util.normalizeLanguageCode("no-nyn")).isEqualTo(Util.normalizeLanguageCode("nno"));
    assertThat(Util.normalizeLanguageCode("zh-guoyu")).isEqualTo(Util.normalizeLanguageCode("cmn"));
    assertThat(Util.normalizeLanguageCode("zh-guoyu"))
        .isEqualTo(Util.normalizeLanguageCode("zh-cmn"));
    assertThat(Util.normalizeLanguageCode("zh-hakka")).isEqualTo(Util.normalizeLanguageCode("hak"));
    assertThat(Util.normalizeLanguageCode("zh-hakka"))
        .isEqualTo(Util.normalizeLanguageCode("zh-hak"));
    assertThat(Util.normalizeLanguageCode("zh-min-nan"))
        .isEqualTo(Util.normalizeLanguageCode("nan"));
    assertThat(Util.normalizeLanguageCode("zh-min-nan"))
        .isEqualTo(Util.normalizeLanguageCode("zh-nan"));
    assertThat(Util.normalizeLanguageCode("zh-xiang")).isEqualTo(Util.normalizeLanguageCode("hsn"));
    assertThat(Util.normalizeLanguageCode("zh-xiang"))
        .isEqualTo(Util.normalizeLanguageCode("zh-hsn"));
  }

  @Test
  public void normalizeLanguageCode_macrolanguageTags_areFullyMaintained() {
    // See https://en.wikipedia.org/wiki/ISO_639_macrolanguage
    assertThat(Util.normalizeLanguageCode("zh-cmn")).isEqualTo("zh-cmn");
    assertThat(Util.normalizeLanguageCode("zho-cmn")).isEqualTo("zh-cmn");
    assertThat(Util.normalizeLanguageCode("ar-ayl")).isEqualTo("ar-ayl");
    assertThat(Util.normalizeLanguageCode("ara-ayl")).isEqualTo("ar-ayl");

    // Special case of short codes that are actually part of a macrolanguage.
    assertThat(Util.normalizeLanguageCode("arb")).isEqualTo("ar-arb");
    assertThat(Util.normalizeLanguageCode("nb")).isEqualTo("no-nob");
    assertThat(Util.normalizeLanguageCode("nn")).isEqualTo("no-nno");
    assertThat(Util.normalizeLanguageCode("nob")).isEqualTo("no-nob");
    assertThat(Util.normalizeLanguageCode("nno")).isEqualTo("no-nno");
    assertThat(Util.normalizeLanguageCode("tw")).isEqualTo("ak-twi");
    assertThat(Util.normalizeLanguageCode("twi")).isEqualTo("ak-twi");
    assertThat(Util.normalizeLanguageCode("bs")).isEqualTo("hbs-bos");
    assertThat(Util.normalizeLanguageCode("bos")).isEqualTo("hbs-bos");
    assertThat(Util.normalizeLanguageCode("hr")).isEqualTo("hbs-hrv");
    assertThat(Util.normalizeLanguageCode("hrv")).isEqualTo("hbs-hrv");
    assertThat(Util.normalizeLanguageCode("sr")).isEqualTo("hbs-srp");
    assertThat(Util.normalizeLanguageCode("srp")).isEqualTo("hbs-srp");
    assertThat(Util.normalizeLanguageCode("id")).isEqualTo("ms-ind");
    assertThat(Util.normalizeLanguageCode("ind")).isEqualTo("ms-ind");
    assertThat(Util.normalizeLanguageCode("cmn")).isEqualTo("zh-cmn");
    assertThat(Util.normalizeLanguageCode("hak")).isEqualTo("zh-hak");
    assertThat(Util.normalizeLanguageCode("nan")).isEqualTo("zh-nan");
    assertThat(Util.normalizeLanguageCode("hsn")).isEqualTo("zh-hsn");
  }

  @Test
  public void bcp47LanguageTagToIso3_iso639Tags_returnsIso6392TCode() {
    assertThat(Util.bcp47LanguageTagToIso3("en")).isEqualTo("eng");
    assertThat(Util.bcp47LanguageTagToIso3("de")).isEqualTo("deu");
    assertThat(Util.bcp47LanguageTagToIso3("fr")).isEqualTo("fra");
    assertThat(Util.bcp47LanguageTagToIso3("he")).isEqualTo("heb");
    assertThat(Util.bcp47LanguageTagToIso3("iw")).isEqualTo("heb");
    assertThat(Util.bcp47LanguageTagToIso3("id")).isEqualTo("ind");
    assertThat(Util.bcp47LanguageTagToIso3("in")).isEqualTo("ind");
    assertThat(Util.bcp47LanguageTagToIso3("yi")).isEqualTo("yid");
    assertThat(Util.bcp47LanguageTagToIso3("ji")).isEqualTo("yid");
    assertThat(Util.bcp47LanguageTagToIso3("eng")).isEqualTo("eng");
    assertThat(Util.bcp47LanguageTagToIso3("en-US")).isEqualTo("eng");
    assertThat(Util.bcp47LanguageTagToIso3("es-419")).isEqualTo("spa");
    assertThat(Util.bcp47LanguageTagToIso3("zh-Hans-CN")).isEqualTo("zho");
  }

  @Test
  public void bcp47LanguageTagToIso3_macrolanguageTags_returnsIndividualIso3Code() {
    assertThat(Util.bcp47LanguageTagToIso3("ms-ind")).isEqualTo("ind");
    assertThat(Util.bcp47LanguageTagToIso3("ms-ind-id")).isEqualTo("ind");
    assertThat(Util.bcp47LanguageTagToIso3("ar-arb")).isEqualTo("arb");
    assertThat(Util.bcp47LanguageTagToIso3("no-nob")).isEqualTo("nob");
    assertThat(Util.bcp47LanguageTagToIso3("no-nno")).isEqualTo("nno");
    assertThat(Util.bcp47LanguageTagToIso3("ak-twi")).isEqualTo("twi");
    assertThat(Util.bcp47LanguageTagToIso3("hbs-bos")).isEqualTo("bos");
    assertThat(Util.bcp47LanguageTagToIso3("hbs-hrv")).isEqualTo("hrv");
    assertThat(Util.bcp47LanguageTagToIso3("hbs-srp")).isEqualTo("srp");
    assertThat(Util.bcp47LanguageTagToIso3("hbs-srp-latn")).isEqualTo("srp");
    assertThat(Util.bcp47LanguageTagToIso3("zh-cmn")).isEqualTo("cmn");
    assertThat(Util.bcp47LanguageTagToIso3("zh-hak")).isEqualTo("hak");
    assertThat(Util.bcp47LanguageTagToIso3("zh-nan")).isEqualTo("nan");
    assertThat(Util.bcp47LanguageTagToIso3("zh-hsn")).isEqualTo("hsn");
  }

  @Test
  public void bcp47LanguageTagToIso3_unknownOrNullTag_preservesOriginalValue() {
    assertThat(Util.bcp47LanguageTagToIso3(null)).isNull();
    assertThat(Util.bcp47LanguageTagToIso3("")).isEmpty();
    assertThat(Util.bcp47LanguageTagToIso3("und")).isEqualTo("und");
    assertThat(Util.bcp47LanguageTagToIso3("und-US")).isEqualTo("und-US");
    assertThat(Util.bcp47LanguageTagToIso3("qaa")).isEqualTo("qaa");
    assertThat(Util.bcp47LanguageTagToIso3("xx")).isEqualTo("xx");
    assertThat(Util.bcp47LanguageTagToIso3("unknown")).isEqualTo("unknown");
    assertThat(Util.bcp47LanguageTagToIso3("doesnotexist")).isEqualTo("doesnotexist");
  }

  @Test
  public void tableExists_withExistingTable() {
    try (SQLiteDatabase database = getInMemorySQLiteOpenHelper().getWritableDatabase()) {
      database.execSQL("CREATE TABLE TestTable (ID INTEGER NOT NULL)");

      assertThat(Util.tableExists(database, "TestTable")).isTrue();
    }
  }

  @Test
  public void tableExists_withNonExistingTable() {
    try (SQLiteDatabase database = getInMemorySQLiteOpenHelper().getReadableDatabase()) {
      assertThat(Util.tableExists(database, "table")).isFalse();
    }
  }

  @Test
  public void getStringForTime_withRangeOfValues() {
    assertThat(getStringForTime(C.TIME_UNSET)).isEqualTo("00:00");
    assertThat(getStringForTime(0)).isEqualTo("00:00");
    assertThat(getStringForTime(413)).isEqualTo("00:00");
    assertThat(getStringForTime(800)).isEqualTo("00:01");
    assertThat(getStringForTime(10_000)).isEqualTo("00:10");
    assertThat(getStringForTime(65_000)).isEqualTo("01:05");
    assertThat(getStringForTime(3_661_000)).isEqualTo("1:01:01");
    assertThat(getStringForTime(-4_000)).isEqualTo("-00:04");
  }

  @Test
  public void getStringForTime_withFormatter_withRangeOfValues() {
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ C.TIME_UNSET))
        .isEqualTo("00:00");
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ 0))
        .isEqualTo("00:00");
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ 413))
        .isEqualTo("00:00");
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ 800))
        .isEqualTo("00:01");
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ 10_000))
        .isEqualTo("00:10");
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ 65_000))
        .isEqualTo("01:05");
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ 3_661_000))
        .isEqualTo("1:01:01");
    assertThat(getStringForTime(new StringBuilder(), new Formatter(), /* timeMs= */ -4_000))
        .isEqualTo("-00:04");
  }

  @Test
  public void getErrorCodeFromPlatformDiagnosticsInfo_withValidInput_returnsExpectedValue() {
    assertThat(Util.getErrorCodeFromPlatformDiagnosticsInfo("android.media.MediaDrm.error_1"))
        .isEqualTo(1);
    assertThat(Util.getErrorCodeFromPlatformDiagnosticsInfo("android.media.MediaDrm.error_neg_1"))
        .isEqualTo(-1);
    assertThat(Util.getErrorCodeFromPlatformDiagnosticsInfo("android.media.MediaCodec2.error_3"))
        .isEqualTo(3);
    assertThat(
            Util.getErrorCodeFromPlatformDiagnosticsInfo(
                "android.media.MediaCodec.weird_error_neg_10000"))
        .isEqualTo(-10000);
    assertThat(
            Util.getErrorCodeFromPlatformDiagnosticsInfo(
                "android.media.MediaCodec.weird_error_negx_10000"))
        .isEqualTo(10000);
    assertThat(
            Util.getErrorCodeFromPlatformDiagnosticsInfo(
                "android.media.MediaCodec.weird_error_xneg_10000"))
        .isEqualTo(10000);
  }

  @Test
  public void getErrorCodeFromPlatformDiagnosticsInfo_withInvalidInput_returnsZero() {
    assertThat(Util.getErrorCodeFromPlatformDiagnosticsInfo("")).isEqualTo(0);
    assertThat(Util.getErrorCodeFromPlatformDiagnosticsInfo("android.media.MediaDrm.empty"))
        .isEqualTo(0);
    assertThat(Util.getErrorCodeFromPlatformDiagnosticsInfo("android.media.MediaDrm.error_neg_1a"))
        .isEqualTo(0);
    assertThat(Util.getErrorCodeFromPlatformDiagnosticsInfo("android.media.MediaDrm.error_a1"))
        .isEqualTo(0);
  }

  @Test
  public void postOrRun_withMatchingThread_runsInline() {
    Runnable mockRunnable = mock(Runnable.class);

    Util.postOrRun(new Handler(Looper.myLooper()), mockRunnable);

    verify(mockRunnable).run();
  }

  @Test
  public void postOrRun_fromDifferentThread_posts() throws Exception {
    Runnable mockRunnable = mock(Runnable.class);
    HandlerThread handlerThread = new HandlerThread("TestThread");
    handlerThread.start();
    Handler handler = new Handler(handlerThread.getLooper());

    ConditionVariable postedCondition = new ConditionVariable();
    handler.post(() -> {
      Util.postOrRun(new Handler(Looper.getMainLooper()), mockRunnable);
      postedCondition.open();
    });
    postedCondition.block(TIMEOUT_MS);
    handlerThread.quit();

    verify(mockRunnable, never()).run();

    ShadowLooper.idleMainLooper();
    verify(mockRunnable).run();
  }

  @Test
  public void postOrRunWithCompletion_withMatchingThread_runsInline() throws Exception {
    Runnable mockRunnable = mock(Runnable.class);
    Object expectedResult = new Object();

    ListenableFuture<Object> future =
        Util.postOrRunWithCompletion(new Handler(Looper.myLooper()), mockRunnable, expectedResult);

    assertThat(future.isDone()).isTrue();
    assertThat(future.get()).isEqualTo(expectedResult);
    verify(mockRunnable).run();
  }

  @Test
  public void postOrRunWithCompletion_withException_hasException() throws Exception {
    Object expectedResult = new Object();

    ListenableFuture<Object> future =
        Util.postOrRunWithCompletion(
            new Handler(Looper.myLooper()),
            () -> {
              throw new IllegalStateException();
            },
            expectedResult);

    assertThat(future.isDone()).isTrue();
    ExecutionException executionException = assertThrows(ExecutionException.class, future::get);
    assertThat(executionException).hasCauseThat().isInstanceOf(IllegalStateException.class);
  }

  @Test
  public void postOrRunWithCompletion_fromDifferentThread_posts() throws Exception {
    Runnable mockRunnable = mock(Runnable.class);
    Object expectedResult = new Object();
    HandlerThread handlerThread = new HandlerThread("TestThread");
    handlerThread.start();
    Handler handler = new Handler(handlerThread.getLooper());

    ConditionVariable postedCondition = new ConditionVariable();
    AtomicReference<ListenableFuture<Object>> futureReference = new AtomicReference<>();
    handler.post(() -> {
      futureReference.set(
          Util.postOrRunWithCompletion(
              new Handler(Looper.getMainLooper()), mockRunnable, expectedResult));
      postedCondition.open();
    });
    postedCondition.block(TIMEOUT_MS);
    handlerThread.quit();

    ListenableFuture<Object> future = futureReference.get();
    verify(mockRunnable, never()).run();
    assertThat(future.isDone()).isFalse();

    ShadowLooper.idleMainLooper();
    assertThat(future.isDone()).isTrue();
    assertThat(future.get()).isEqualTo(expectedResult);
    verify(mockRunnable).run();
  }

  @Test
  public void postOrRunWithCompletion_withCancel_isNeverRun() throws Exception {
    Runnable mockRunnable = mock(Runnable.class);
    Object expectedResult = new Object();
    HandlerThread handlerThread = new HandlerThread("TestThread");
    handlerThread.start();
    Handler handler = new Handler(handlerThread.getLooper());

    ConditionVariable postedCondition = new ConditionVariable();
    AtomicReference<ListenableFuture<Object>> futureReference = new AtomicReference<>();
    handler.post(() -> {
      futureReference.set(
          Util.postOrRunWithCompletion(
              new Handler(Looper.getMainLooper()), mockRunnable, expectedResult));
      postedCondition.open();
    });
    postedCondition.block(TIMEOUT_MS);
    handlerThread.quit();
    ListenableFuture<Object> future = futureReference.get();
    future.cancel(/* mayInterruptIfRunning= */ false);

    ShadowLooper.idleMainLooper();
    verify(mockRunnable, never()).run();
  }

  @Test
  public void transformFutureAsync_withCancelledInput_isCancelled() {
    SettableFuture<Object> inputFuture = SettableFuture.create();
    inputFuture.cancel(/* mayInterruptIfRunning= */ false);

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(inputFuture, input -> Futures.immediateFuture(new Object()));

    assertThat(outputFuture.isCancelled()).isTrue();
  }

  @Test
  public void transformFutureAsync_withExceptionInput_hasException() {
    SettableFuture<Object> inputFuture = SettableFuture.create();
    Exception expectedException = new Exception();
    inputFuture.setException(expectedException);

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(inputFuture, input -> Futures.immediateFuture(new Object()));

    assertThat(outputFuture.isDone()).isTrue();
    ExecutionException executionException =
        assertThrows(ExecutionException.class, outputFuture::get);
    assertThat(executionException).hasCauseThat().isEqualTo(expectedException);
  }

  @Test
  public void transformFutureAsync_withCancelledTransform_isCancelled() {
    SettableFuture<Object> inputFuture = SettableFuture.create();
    SettableFuture<Object> transformFuture = SettableFuture.create();

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(inputFuture, input -> transformFuture);
    assertThat(outputFuture.isDone()).isFalse();
    inputFuture.set(new Object());
    assertThat(outputFuture.isDone()).isFalse();
    transformFuture.cancel(/* mayInterruptIfRunning= */ false);

    assertThat(outputFuture.isCancelled()).isTrue();
  }

  @Test
  public void transformFutureAsync_withExceptionInTransformFunction_hasException() {
    SettableFuture<Object> inputFuture = SettableFuture.create();
    Exception expectedException = new Exception();

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(
            inputFuture,
            input -> {
              throw expectedException;
            });
    assertThat(outputFuture.isDone()).isFalse();
    inputFuture.set(new Object());

    assertThat(outputFuture.isDone()).isTrue();
    ExecutionException executionException =
        assertThrows(ExecutionException.class, outputFuture::get);
    assertThat(executionException).hasCauseThat().isEqualTo(expectedException);
  }

  @Test
  public void transformFutureAsync_withExceptionDuringTransform_hasException() {
    SettableFuture<Object> inputFuture = SettableFuture.create();
    Exception expectedException = new Exception();

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(
            inputFuture, input -> Futures.immediateFailedFuture(expectedException));
    assertThat(outputFuture.isDone()).isFalse();
    inputFuture.set(new Object());

    assertThat(outputFuture.isDone()).isTrue();
    ExecutionException executionException =
        assertThrows(ExecutionException.class, outputFuture::get);
    assertThat(executionException).hasCauseThat().isEqualTo(expectedException);
  }

  @Test
  public void transformFutureAsync_cancelDuringInput_inputIsCancelled() {
    SettableFuture<Object> inputFuture = SettableFuture.create();

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(inputFuture, input -> Futures.immediateFuture(new Object()));
    assertThat(outputFuture.isDone()).isFalse();
    outputFuture.cancel(/* mayInterruptIfRunning= */ true);

    assertThat(inputFuture.isCancelled()).isTrue();
  }

  @Test
  public void transformFutureAsync_cancelDuringTransform_transformIsCancelled() {
    SettableFuture<Object> inputFuture = SettableFuture.create();
    SettableFuture<Object> transformFuture = SettableFuture.create();

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(inputFuture, input -> transformFuture);
    assertThat(outputFuture.isDone()).isFalse();
    inputFuture.set(new Object());
    assertThat(outputFuture.isDone()).isFalse();
    outputFuture.cancel(/* mayInterruptIfRunning= */ true);

    assertThat(transformFuture.isCancelled()).isTrue();
  }

  @Test
  public void transformFutureAsync_withSuccessfulTransform_returnsTransformedResult()
      throws Exception {
    SettableFuture<Object> inputFuture = SettableFuture.create();
    SettableFuture<Object> transformFuture = SettableFuture.create();
    Object expectedOutput = new Object();

    ListenableFuture<Object> outputFuture =
        Util.transformFutureAsync(inputFuture, input -> transformFuture);
    assertThat(outputFuture.isDone()).isFalse();
    inputFuture.set(new Object());
    assertThat(outputFuture.isDone()).isFalse();
    transformFuture.set(expectedOutput);

    assertThat(outputFuture.isDone()).isTrue();
    assertThat(outputFuture.get()).isEqualTo(expectedOutput);
  }

  @Test
  public void getSelectionFlagStrings() {
    List<String> selectionFlags =
        Util.getSelectionFlagStrings(C.SELECTION_FLAG_AUTOSELECT | C.SELECTION_FLAG_FORCED);

    assertThat(selectionFlags).containsExactly("auto", "forced");
  }

  @Test
  public void getRoleFlagStrings() {
    List<String> roleFlags =
        Util.getRoleFlagStrings(C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND | C.ROLE_FLAG_EASY_TO_READ);

    assertThat(roleFlags).containsExactly("describes-music", "easy-read");
  }

  @Test
  public void contentEquals_twoNullSparseArrays_returnsTrue() {
    assertThat(contentEquals(null, null)).isTrue();
  }

  @Test
  public void contentEquals_oneNullSparseArrayAndOneNonNullSparseArray_returnsFalse() {
    SparseArray<Integer> sparseArray = new SparseArray<>();
    sparseArray.put(1, 2);

    assertThat(contentEquals(sparseArray, null)).isFalse();
    assertThat(contentEquals(null, sparseArray)).isFalse();
  }

  @Test
  public void contentEquals_sparseArraysWithEqualContent_returnsTrue() {
    SparseArray<Integer> sparseArray1 = new SparseArray<>();
    sparseArray1.put(1, 2);
    sparseArray1.put(3, 4);
    SparseArray<Integer> sparseArray2 = new SparseArray<>();
    sparseArray2.put(3, 4);
    sparseArray2.put(1, 2);

    assertThat(contentEquals(sparseArray1, sparseArray2)).isTrue();
  }

  @Test
  public void contentEquals_sparseArraysWithDifferentContents_returnsFalse() {
    SparseArray<Integer> sparseArray1 = new SparseArray<>();
    sparseArray1.put(1, 2);
    sparseArray1.put(3, 4);
    SparseArray<Integer> sparseArray2 = new SparseArray<>();
    sparseArray2.put(3, 4);
    SparseArray<Integer> sparseArray3 = new SparseArray<>();
    sparseArray3.put(1, 3);
    sparseArray3.put(3, 4);

    assertThat(contentEquals(sparseArray1, sparseArray2)).isFalse();
    assertThat(contentEquals(sparseArray1, sparseArray3)).isFalse();
  }

  @Test
  public void contentHashCode_sparseArraysWithEqualContent_returnsEqualContentHashCode() {
    SparseArray<Integer> sparseArray1 = new SparseArray<>();
    sparseArray1.put(1, 2);
    sparseArray1.put(3, 4);
    SparseArray<Integer> sparseArray2 = new SparseArray<>();
    sparseArray2.put(3, 4);
    sparseArray2.put(1, 2);

    assertThat(contentHashCode(sparseArray1)).isEqualTo(contentHashCode(sparseArray2));
  }

  @Test
  public void contentHashCode_sparseArraysWithDifferentContent_returnsDifferentContentHashCode() {
    // In theory this is not guaranteed though, adding this test to ensure a sensible
    // contentHashCode implementation.
    SparseArray<Integer> sparseArray1 = new SparseArray<>();
    sparseArray1.put(1, 2);
    sparseArray1.put(3, 4);
    SparseArray<Integer> sparseArray2 = new SparseArray<>();
    sparseArray2.put(3, 2);
    sparseArray2.put(1, 4);

    assertThat(contentHashCode(sparseArray1)).isNotEqualTo(contentHashCode(sparseArray2));
  }

  @Test
  public void putInt24_withOutOfRangeInts_throws() {
    ByteBuffer buffer = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN);
    assertThrows(IllegalArgumentException.class, () -> putInt24(buffer, 0xFF000000));
    assertThrows(IllegalArgumentException.class, () -> putInt24(buffer, 0x8FFFFFFF));
    assertThrows(IllegalArgumentException.class, () -> putInt24(buffer, 0x01FFFFFF));
  }

  @Test
  public void putInt24_littleEndianBuffer_respectsOrdering() {
    ByteBuffer buffer = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN);
    putInt24(buffer, -1);
    putInt24(buffer, 0x123456);
    buffer.rewind();
    assertThat(createByteArray(buffer))
        .isEqualTo(new byte[] {(byte) 0xff, (byte) 0xff, (byte) 0xff, 0x56, 0x34, 0x12});
  }

  @Test
  public void getInt24_littleEndianBuffer_returnsExpectedValues() {
    ByteBuffer buffer = ByteBuffer.allocateDirect(9).order(ByteOrder.LITTLE_ENDIAN);
    buffer.put(
        new byte[] {
          (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x56, 0x34, 0x12, 0x01, 0x00, (byte) 0xFF
        });
    assertThat(getInt24(buffer, 0)).isEqualTo(-1);
    assertThat(getInt24(buffer, 3)).isEqualTo(0x00123456);
    assertThat(getInt24(buffer, 6)).isEqualTo(0xFFFF0001);
  }

  @Test
  public void putInt24_bigEndianBuffer_respectsOrdering() {
    ByteBuffer buffer = ByteBuffer.allocateDirect(6).order(ByteOrder.BIG_ENDIAN);
    putInt24(buffer, -1);
    putInt24(buffer, 0x123456);
    buffer.rewind();
    assertThat(createByteArray(buffer))
        .isEqualTo(new byte[] {(byte) 0xff, (byte) 0xff, (byte) 0xff, 0x12, 0x34, 0x56});
  }

  @Test
  public void getInt24_bigEndianBuffer_returnsExpectedValues() {
    ByteBuffer buffer = ByteBuffer.allocateDirect(9).order(ByteOrder.BIG_ENDIAN);
    buffer.put(
        new byte[] {
          (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x12, 0x34, 0x56, (byte) 0xFF, 0x00, 0x01
        });
    assertThat(getInt24(buffer, 0)).isEqualTo(-1);
    assertThat(getInt24(buffer, 3)).isEqualTo(0x00123456);
    assertThat(getInt24(buffer, 6)).isEqualTo(0xFFFF0001);
  }

  @Test
  public void getAudioTrackChannelConfig_withChannelMask_returnsChannelMask() {
    Format format =
        new Format.Builder()
            .setChannelCount(6)
            .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
            .build();

    assertThat(Util.getAudioTrackChannelConfig(format)).isEqualTo(AudioFormat.CHANNEL_OUT_5POINT1);
  }

  @Test
  public void getAudioTrackChannelConfig_withoutChannelMask_infersFromChannelCount() {
    Format format = new Format.Builder().setChannelCount(6).build();

    assertThat(Util.getAudioTrackChannelConfig(format)).isEqualTo(AudioFormat.CHANNEL_OUT_5POINT1);
  }

  @Test
  public void getVideoCodecFlagForMime_returnsProperFlag() {
    assertThat(Util.getVideoCodecFlagForMime(MimeTypes.VIDEO_H264))
        .isEqualTo(C.VIDEO_CODEC_FLAG_H264);
    assertThat(Util.getVideoCodecFlagForMime(MimeTypes.VIDEO_H265))
        .isEqualTo(C.VIDEO_CODEC_FLAG_H265);
    assertThat(Util.getVideoCodecFlagForMime(MimeTypes.VIDEO_AV1))
        .isEqualTo(C.VIDEO_CODEC_FLAG_AV1);
    assertThrows(
        IllegalArgumentException.class, () -> Util.getVideoCodecFlagForMime("video/unsupported"));
  }

  @Test
  public void calculateDurationToProgressUs_atOrPastTargetPosition_returnsZero() {
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 500_000,
                /* targetPositionUs= */ 500_000,
                /* playbackSpeed= */ 1f))
        .isEqualTo(0L);
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 600_000,
                /* targetPositionUs= */ 500_000,
                /* playbackSpeed= */ 1f))
        .isEqualTo(0L);
  }

  @Test
  public void calculateDurationToProgressUs_withUnitSpeed_roundsUpToWholeMilliseconds() {
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 100_000,
                /* targetPositionUs= */ 500_000,
                /* playbackSpeed= */ 1f))
        .isEqualTo(400_000L);
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 500_000,
                /* targetPositionUs= */ 500_500,
                /* playbackSpeed= */ 1f))
        .isEqualTo(1_000L);
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 100_000,
                /* targetPositionUs= */ 500_001,
                /* playbackSpeed= */ 1f))
        .isEqualTo(401_000L);
  }

  @Test
  public void
      calculateDurationToProgressUs_withNonUnitPlaybackSpeed_scalesAndRoundsUpToAtLeastOneMs() {
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 100_000,
                /* targetPositionUs= */ 500_000,
                /* playbackSpeed= */ 2.0f))
        .isEqualTo(200_000L);
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 500_000,
                /* targetPositionUs= */ 501_000,
                /* playbackSpeed= */ 1.5f))
        .isEqualTo(1_000L);
    assertThat(
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 500_000,
                /* targetPositionUs= */ 500_001,
                /* playbackSpeed= */ 3.0f))
        .isEqualTo(1_000L);
  }

  @Test
  @SuppressLint("Range") // Deliberately testing invalid values
  public void calculateDurationToProgressUs_withNonPositiveSpeed_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 0, /* targetPositionUs= */ 1_000, /* playbackSpeed= */ 0f));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Util.calculateDurationToProgressUs(
                /* positionUs= */ 0, /* targetPositionUs= */ 1_000, /* playbackSpeed= */ -1f));
  }

  @Test
  public void ceilDivide_int_returnsCeiledQuotientWithoutOverflow() {
    assertThat(Util.ceilDivide(0, 3)).isEqualTo(0);
    assertThat(Util.ceilDivide(6, 3)).isEqualTo(2);
    assertThat(Util.ceilDivide(7, 3)).isEqualTo(3);
    assertThat(Util.ceilDivide(Integer.MAX_VALUE, 1000)).isEqualTo(2_147_484);
    assertThat(Util.ceilDivide(Integer.MAX_VALUE, Integer.MAX_VALUE)).isEqualTo(1);
  }

  @Test
  public void ceilDivide_long_returnsCeiledQuotientWithoutOverflow() {
    assertThat(Util.ceilDivide(0L, 3L)).isEqualTo(0L);
    assertThat(Util.ceilDivide(6L, 3L)).isEqualTo(2L);
    assertThat(Util.ceilDivide(7L, 3L)).isEqualTo(3L);
    assertThat(Util.ceilDivide(Long.MAX_VALUE, 1000L)).isEqualTo(9_223_372_036_854_776L);
    assertThat(Util.ceilDivide(Long.MAX_VALUE, Long.MAX_VALUE)).isEqualTo(1L);
  }

  @Test
  public void msToUs_convertsAndPreservesSpecialValuesAndSaturatesOnOverflow() {
    assertThat(Util.msToUs(0)).isEqualTo(0);
    assertThat(Util.msToUs(123)).isEqualTo(123_000);
    assertThat(Util.msToUs(-123)).isEqualTo(-123_000);
    assertThat(Util.msToUs(C.TIME_UNSET)).isEqualTo(C.TIME_UNSET);
    assertThat(Util.msToUs(C.TIME_END_OF_SOURCE)).isEqualTo(C.TIME_END_OF_SOURCE);
    assertThat(Util.msToUs(Long.MAX_VALUE)).isEqualTo(Long.MAX_VALUE);
    assertThat(Util.msToUs(Long.MAX_VALUE / 1000 + 1)).isEqualTo(Long.MAX_VALUE);
    assertThat(Util.msToUs(Long.MIN_VALUE / 1000 - 1)).isEqualTo(Long.MIN_VALUE);
  }

  private enum ValidLeb128TestCase {
    SINGLE_BYTE(
        ImmutableByteArray.ofUnsigned(0x7F, 0x42),
        /* maxBytes= */ 1,
        /* expectedValue= */ 127,
        /* expectedBytesRead= */ 1),
    MAX_UINT32(
        ImmutableByteArray.ofUnsigned(0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 0x42),
        /* maxBytes= */ 8,
        /* expectedValue= */ 0xFFFF_FFFFL,
        /* expectedBytesRead= */ 5),
    MAX_LONG(
        ImmutableByteArray.ofUnsigned(0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x7F),
        /* maxBytes= */ 9,
        /* expectedValue= */ Long.MAX_VALUE,
        /* expectedBytesRead= */ 9),
    PADDED_ZERO(
        ImmutableByteArray.ofUnsigned(0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x00, 0x42),
        /* maxBytes= */ 8,
        /* expectedValue= */ 0,
        /* expectedBytesRead= */ 8);

    private final ImmutableByteArray bytes;
    private final int maxBytes;
    private final long expectedValue;
    private final int expectedBytesRead;

    ValidLeb128TestCase(
        ImmutableByteArray bytes, int maxBytes, long expectedValue, int expectedBytesRead) {
      this.bytes = bytes;
      this.maxBytes = maxBytes;
      this.expectedValue = expectedValue;
      this.expectedBytesRead = expectedBytesRead;
    }
  }

  @Test
  public void readUnsignedLeb128_validSequences_decodesValueAndStopsAtTerminator(
      @TestParameter ValidLeb128TestCase testCase) {
    ByteBuffer buffer = ByteBuffer.wrap(testCase.bytes.toArray());

    long value = Util.readUnsignedLeb128(() -> buffer.get() & 0xFF, testCase.maxBytes);

    assertThat(value).isEqualTo(testCase.expectedValue);
    assertThat(buffer.position()).isEqualTo(testCase.expectedBytesRead);
  }

  @Test
  public void readUnsignedLeb128_unterminated_throwsIllegalStateException(
      @TestParameter({"1", "8", "9"}) int maxBytes) {
    byte[] bytes = new byte[maxBytes + 1];
    Arrays.fill(bytes, 0, maxBytes, (byte) 0x80);
    ByteBuffer buffer = ByteBuffer.wrap(bytes);

    assertThrows(
        IllegalStateException.class,
        () -> Util.readUnsignedLeb128(() -> buffer.get() & 0xFF, maxBytes));
  }

  @Test
  public void readUnsignedLeb128_invalidMaxBytes_throwsIllegalArgumentException(
      @TestParameter({"-1", "0", "10"}) int maxBytes) {
    ByteBuffer buffer = ByteBuffer.wrap(createByteArray(0x01));

    assertThrows(
        IllegalArgumentException.class,
        () -> Util.readUnsignedLeb128(() -> buffer.get() & 0xFF, maxBytes));
  }

  @Test
  public void readUnsignedLeb128_truncatedBuffer_propagatesUnderflowException() {
    ByteBuffer buffer = ByteBuffer.wrap(createByteArray(0x80, 0x80));

    assertThrows(
        BufferUnderflowException.class,
        () -> Util.readUnsignedLeb128(() -> buffer.get() & 0xFF, /* maxBytes= */ 8));
  }

  private static void assertEscapeUnescapeFileName(String fileName, String escapedFileName) {
    assertThat(escapeFileName(fileName)).isEqualTo(escapedFileName);
    assertThat(unescapeFileName(escapedFileName)).isEqualTo(fileName);
  }

  private static void assertEscapeUnescapeFileName(String fileName) {
    String escapedFileName = Util.escapeFileName(fileName);
    assertThat(unescapeFileName(escapedFileName)).isEqualTo(fileName);
  }

  private static LongArray newLongArray(long... values) {
    LongArray longArray = new LongArray();
    for (long value : values) {
      longArray.add(value);
    }
    return longArray;
  }

  /** Returns a {@link SQLiteOpenHelper} that provides an in-memory database. */
  private static SQLiteOpenHelper getInMemorySQLiteOpenHelper() {
    return new SQLiteOpenHelper(
        /* context= */ null, /* name= */ null, /* factory= */ null, /* version= */ 1) {
      @Override
      public void onCreate(SQLiteDatabase db) {}

      @Override
      public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {}
    };
  }

  private static byte[] deflate(byte[] data) {
    return deflate(data, /* dictionary= */ null);
  }

  private static byte[] deflate(byte[] data, byte @Nullable [] dictionary) {
    Deflater deflater = new Deflater();
    try {
      if (dictionary != null) {
        deflater.setDictionary(dictionary);
      }
      deflater.setInput(data);
      deflater.finish();
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      while (!deflater.finished()) {
        int bytes = deflater.deflate(buffer);
        output.write(buffer, 0, bytes);
      }
      return output.toByteArray();
    } finally {
      deflater.end();
    }
  }
}
