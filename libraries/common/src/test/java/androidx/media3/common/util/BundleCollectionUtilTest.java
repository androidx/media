/*
 * Copyright 2023 The Android Open Source Project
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
package androidx.media3.common.util;

import static com.google.common.truth.Truth.assertThat;

import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.text.Layout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link BundleCollectionUtil}. */
@RunWith(AndroidJUnit4.class)
public class BundleCollectionUtilTest {

  @Test
  public void testStringMapToBundle() {
    Map<String, String> originalMap = new HashMap<>();
    originalMap.put("firstKey", "firstValue");
    originalMap.put("secondKey", "repeatedValue");
    originalMap.put("thirdKey", "repeatedValue");
    originalMap.put("", "valueOfEmptyKey");

    Bundle mapAsBundle = BundleCollectionUtil.stringMapToBundle(originalMap);
    Map<String, String> restoredMap = BundleCollectionUtil.bundleToStringHashMap(mapAsBundle);

    assertThat(restoredMap).isEqualTo(originalMap);
  }

  @Test
  public void testGetBundleWithDefault() {
    Bundle fullInnerBundle = new Bundle();
    fullInnerBundle.putString("0", "123");
    fullInnerBundle.putBoolean("1", false);
    fullInnerBundle.putInt("2", 123);
    Bundle defaultBundle = new Bundle();
    defaultBundle.putString("0", "I am default");
    Bundle outerBundle = new Bundle();
    outerBundle.putBundle("0", fullInnerBundle);
    outerBundle.putBundle("1", Bundle.EMPTY);
    outerBundle.putBundle("2", null);

    Bundle restoredInnerBundle =
        BundleCollectionUtil.getBundleWithDefault(outerBundle, "0", defaultBundle);
    Bundle restoredEmptyBundle =
        BundleCollectionUtil.getBundleWithDefault(outerBundle, "1", defaultBundle);
    Bundle restoredNullBundle =
        BundleCollectionUtil.getBundleWithDefault(outerBundle, "2", defaultBundle);

    assertThat(restoredInnerBundle).isEqualTo(fullInnerBundle);
    assertThat(restoredEmptyBundle).isEqualTo(Bundle.EMPTY);
    assertThat(restoredNullBundle).isEqualTo(defaultBundle);
  }

  @Test
  public void testGetIntegerArrayListWithDefault() {
    ArrayList<Integer> normalArray = new ArrayList<>();
    normalArray.add(4);
    normalArray.add(8);
    normalArray.add(16);
    ArrayList<Integer> emptyArray = new ArrayList<>();
    ArrayList<Integer> defaultIntegerArray = new ArrayList<>();
    defaultIntegerArray.add(0);
    Bundle bundle = new Bundle();
    bundle.putIntegerArrayList("0", normalArray);
    bundle.putIntegerArrayList("1", emptyArray);
    bundle.putIntegerArrayList("2", null);

    ArrayList<Integer> restoredIntegerArray =
        BundleCollectionUtil.getIntegerArrayListWithDefault(bundle, "0", defaultIntegerArray);
    ArrayList<Integer> restoredEmptyIntegerArray =
        BundleCollectionUtil.getIntegerArrayListWithDefault(bundle, "1", defaultIntegerArray);
    ArrayList<Integer> restoredNullIntegerArray =
        BundleCollectionUtil.getIntegerArrayListWithDefault(bundle, "2", defaultIntegerArray);

    assertThat(restoredIntegerArray).isEqualTo(normalArray);
    assertThat(restoredEmptyIntegerArray).isEqualTo(emptyArray);
    assertThat(restoredNullIntegerArray).isEqualTo(defaultIntegerArray);
  }

  @Test
  @Config(sdk = {33, 34})
  public void getParcelable_returnsValueOnlyIfTypeMatches() {
    Uri uri = Uri.parse("https://example.com");
    Bundle bundle = new Bundle();
    bundle.putParcelable("uri", uri);
    bundle.putParcelable("bundle", new Bundle());

    Uri value = BundleCollectionUtil.getParcelable(bundle, "uri", Uri.class);
    Uri wrongTypeValue = BundleCollectionUtil.getParcelable(bundle, "bundle", Uri.class);
    Uri missingValue = BundleCollectionUtil.getParcelable(bundle, "missing", Uri.class);

    assertThat(value).isEqualTo(uri);
    assertThat(wrongTypeValue).isNull();
    assertThat(missingValue).isNull();
  }

  @Test
  @Config(sdk = {33, 34})
  public void getParcelable_afterParceling_returnsValue() {
    Uri uri = Uri.parse("https://example.com");
    Bundle bundle = new Bundle();
    bundle.putParcelable("uri", uri);
    Bundle unparceledBundle = parcelAndUnparcel(bundle);

    Uri value = BundleCollectionUtil.getParcelable(unparceledBundle, "uri", Uri.class);

    assertThat(value).isEqualTo(uri);
  }

  @Test
  @Config(sdk = {33, 34})
  public void getParcelableArrayList_returnsList() {
    ArrayList<Uri> uris = new ArrayList<>();
    uris.add(Uri.parse("https://example.com/1"));
    uris.add(Uri.parse("https://example.com/2"));
    Bundle bundle = new Bundle();
    bundle.putParcelableArrayList("uris", uris);

    ArrayList<Uri> value = BundleCollectionUtil.getParcelableArrayList(bundle, "uris", Uri.class);
    ArrayList<Uri> missingValue =
        BundleCollectionUtil.getParcelableArrayList(bundle, "missing", Uri.class);

    assertThat(value).containsExactlyElementsIn(uris).inOrder();
    assertThat(missingValue).isNull();
  }

  @Test
  @Config(sdk = {33, 34})
  public void getParcelableArrayList_afterParceling_returnsList() {
    ArrayList<Uri> uris = new ArrayList<>();
    uris.add(Uri.parse("https://example.com/1"));
    uris.add(Uri.parse("https://example.com/2"));
    Bundle bundle = new Bundle();
    bundle.putParcelableArrayList("uris", uris);
    Bundle unparceledBundle = parcelAndUnparcel(bundle);

    ArrayList<Uri> value =
        BundleCollectionUtil.getParcelableArrayList(unparceledBundle, "uris", Uri.class);

    assertThat(value).containsExactlyElementsIn(uris).inOrder();
  }

  @Test
  @Config(sdk = {33, 34})
  public void getParcelableArray_returnsArray() {
    Uri[] uris = new Uri[] {Uri.parse("https://example.com/1"), Uri.parse("https://example.com/2")};
    Bundle bundle = new Bundle();
    bundle.putParcelableArray("uris", uris);

    Parcelable[] value = BundleCollectionUtil.getParcelableArray(bundle, "uris", Uri.class);
    Parcelable[] missingValue =
        BundleCollectionUtil.getParcelableArray(bundle, "missing", Uri.class);

    assertThat(value).asList().containsExactlyElementsIn(uris).inOrder();
    assertThat(missingValue).isNull();
  }

  @Test
  @Config(sdk = {33, 34})
  public void getSerializable_returnsValueOnlyIfTypeMatches() {
    Bundle bundle = new Bundle();
    bundle.putSerializable("alignment", Layout.Alignment.ALIGN_CENTER);
    bundle.putSerializable("string", "text");

    Layout.Alignment value =
        BundleCollectionUtil.getSerializable(bundle, "alignment", Layout.Alignment.class);
    Layout.Alignment wrongTypeValue =
        BundleCollectionUtil.getSerializable(bundle, "string", Layout.Alignment.class);
    Layout.Alignment missingValue =
        BundleCollectionUtil.getSerializable(bundle, "missing", Layout.Alignment.class);

    assertThat(value).isEqualTo(Layout.Alignment.ALIGN_CENTER);
    assertThat(wrongTypeValue).isNull();
    assertThat(missingValue).isNull();
  }

  private static Bundle parcelAndUnparcel(Bundle bundle) {
    Parcel parcel = Parcel.obtain();
    try {
      parcel.writeBundle(bundle);
      parcel.setDataPosition(0);
      return parcel.readBundle();
    } finally {
      parcel.recycle();
    }
  }
}
