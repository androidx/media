/*
 * Copyright 2021 The Android Open Source Project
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

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.util.Util.castNonNull;
import static com.google.common.base.Preconditions.checkNotNull;

import android.os.Bundle;
import android.os.Parcelable;
import android.util.SparseArray;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** Utilities for converting collections to and from {@link Bundle} instances. */
@UnstableApi
public final class BundleCollectionUtil {

  /**
   * Bundles a list of objects to a list of {@link Bundle} instances.
   *
   * @param list List of items to be bundled.
   * @param toBundleFunc Function that specifies how to bundle each item.
   * @return The {@link ImmutableList} of bundled items.
   */
  public static <T> ImmutableList<Bundle> toBundleList(
      List<T> list, Function<T, Bundle> toBundleFunc) {
    ImmutableList.Builder<Bundle> builder = ImmutableList.builder();
    for (int i = 0; i < list.size(); i++) {
      T item = list.get(i);
      builder.add(toBundleFunc.apply(item));
    }
    return builder.build();
  }

  /**
   * Unbundles a list of {@link Bundle} instances to a list of objects.
   *
   * @param fromBundleFunc Function that specified how to unbundle each item.
   * @param bundleList List of {@link Bundle} instances to be unbundled.
   * @return The {@link ImmutableList} of unbundled items.
   */
  public static <T> ImmutableList<T> fromBundleList(
      Function<Bundle, T> fromBundleFunc, List<Bundle> bundleList) {
    ImmutableList.Builder<T> builder = ImmutableList.builder();
    for (int i = 0; i < bundleList.size(); i++) {
      Bundle bundle = checkNotNull(bundleList.get(i)); // Fail fast during parsing.
      T item = fromBundleFunc.apply(bundle);
      builder.add(item);
    }
    return builder.build();
  }

  /**
   * Bundles a collection of objects to an {@link ArrayList} of {@link Bundle} instances so that the
   * returned list can be put to {@link Bundle} using {@link Bundle#putParcelableArrayList}
   * conveniently.
   *
   * @param items Collection of items to be bundled.
   * @param toBundleFunc Function that specifies how to bundle each item.
   * @return The {@link ArrayList} of bundled items.
   */
  @SuppressWarnings("NonApiType") // Intentionally using ArrayList for putParcelableArrayList.
  public static <T> ArrayList<Bundle> toBundleArrayList(
      Collection<T> items, Function<T, Bundle> toBundleFunc) {
    ArrayList<Bundle> arrayList = new ArrayList<>(items.size());
    for (T item : items) {
      arrayList.add(toBundleFunc.apply(item));
    }
    return arrayList;
  }

  /**
   * Unbundles a {@link SparseArray} of {@link Bundle} instances to a {@link SparseArray} of
   * objects.
   *
   * @param fromBundleFunc Function that specified how to unbundle each item.
   * @param bundleSparseArray {@link SparseArray} of {@link Bundle} instances to be unbundled.
   * @return The {@link SparseArray} of unbundled items.
   */
  public static <T> SparseArray<T> fromBundleSparseArray(
      Function<Bundle, T> fromBundleFunc, SparseArray<Bundle> bundleSparseArray) {
    SparseArray<T> result = new SparseArray<>(bundleSparseArray.size());
    for (int i = 0; i < bundleSparseArray.size(); i++) {
      result.put(bundleSparseArray.keyAt(i), fromBundleFunc.apply(bundleSparseArray.valueAt(i)));
    }
    return result;
  }

  /**
   * Bundles a {@link SparseArray} of objects to a {@link SparseArray} of {@link Bundle} instances
   * so that the returned {@link SparseArray} can be put to {@link Bundle} using {@link
   * Bundle#putSparseParcelableArray} conveniently.
   *
   * @param items Collection of items to be bundled.
   * @param toBundleFunc Function that specifies how to bundle each item.
   * @return The {@link SparseArray} of bundled items.
   */
  public static <T> SparseArray<Bundle> toBundleSparseArray(
      SparseArray<T> items, Function<T, Bundle> toBundleFunc) {
    SparseArray<Bundle> sparseArray = new SparseArray<>(items.size());
    for (int i = 0; i < items.size(); i++) {
      sparseArray.put(items.keyAt(i), toBundleFunc.apply(items.valueAt(i)));
    }
    return sparseArray;
  }

  public static Bundle stringMapToBundle(Map<String, String> map) {
    Bundle bundle = new Bundle();
    for (Map.Entry<String, String> entry : map.entrySet()) {
      bundle.putString(entry.getKey(), entry.getValue());
    }
    return bundle;
  }

  public static HashMap<String, String> bundleToStringHashMap(Bundle bundle) {
    HashMap<String, String> map = new HashMap<>();
    if (bundle == Bundle.EMPTY) {
      return map;
    }
    for (String key : bundle.keySet()) {
      @Nullable String value = bundle.getString(key);
      if (value != null) {
        map.put(key, value);
      }
    }
    return map;
  }

  public static ImmutableMap<String, String> bundleToStringImmutableMap(Bundle bundle) {
    if (bundle == Bundle.EMPTY) {
      return ImmutableMap.of();
    }
    HashMap<String, String> map = bundleToStringHashMap(bundle);
    return ImmutableMap.copyOf(map);
  }

  public static Bundle getBundleWithDefault(Bundle bundle, String field, Bundle defaultValue) {
    @Nullable Bundle result = bundle.getBundle(field);
    return result != null ? result : defaultValue;
  }

  public static ArrayList<Integer> getIntegerArrayListWithDefault(
      Bundle bundle, String field, ArrayList<Integer> defaultValue) {
    @Nullable ArrayList<Integer> result = bundle.getIntegerArrayList(field);
    return result != null ? result : defaultValue;
  }

  /**
   * Returns the {@link Parcelable} value associated with the given key, or null if there is no
   * value for the key or the value isn't an instance of {@code clazz}.
   *
   * <p>Uses the type-safe {@link Bundle#getParcelable(String, Class)} on API 34 and above.
   *
   * @param bundle The {@link Bundle} to read from.
   * @param key The key of the value.
   * @param clazz The expected type of the value.
   * @return The value, or null.
   */
  public static <T> @Nullable T getParcelable(Bundle bundle, @Nullable String key, Class<T> clazz) {
    if (SDK_INT >= 34) {
      return bundle.getParcelable(key, clazz);
    }
    @SuppressWarnings("deprecation") // Type-safe getter only reliable from API 34.
    @Nullable Parcelable value = bundle.getParcelable(key);
    return clazz.isInstance(value) ? clazz.cast(value) : null;
  }

  /**
   * Returns the {@link ArrayList} of {@link Parcelable} values associated with the given key, or
   * null if there is no such list for the key.
   *
   * <p>Uses the type-safe {@link Bundle#getParcelableArrayList(String, Class)} on API 34 and above,
   * which checks the type of the items when unparceling them. On lower API levels, the type of the
   * items isn't checked.
   *
   * @param bundle The {@link Bundle} to read from.
   * @param key The key of the list.
   * @param clazz The expected type of the items in the list.
   * @return The list, or null.
   */
  @SuppressWarnings("NonApiType") // Intentionally using ArrayList to match Bundle.
  public static <T> @Nullable ArrayList<T> getParcelableArrayList(
      Bundle bundle, @Nullable String key, Class<? extends T> clazz) {
    if (SDK_INT >= 34) {
      return bundle.getParcelableArrayList(key, clazz);
    }
    @SuppressWarnings({"deprecation", "unchecked"}) // Type-safe getter only reliable from API 34.
    @Nullable ArrayList<T> value = (ArrayList<T>) bundle.getParcelableArrayList(key);
    return value;
  }

  /**
   * Returns the array of {@link Parcelable} values associated with the given key, or null if there
   * is no such array for the key.
   *
   * <p>Uses the type-safe {@link Bundle#getParcelableArray(String, Class)} on API 34 and above,
   * which checks the type of the items when unparceling them. On lower API levels, the type of the
   * items isn't checked.
   *
   * @param bundle The {@link Bundle} to read from.
   * @param key The key of the array.
   * @param clazz The expected type of the items in the array.
   * @return The array, or null.
   */
  public static Parcelable @Nullable [] getParcelableArray(
      Bundle bundle, @Nullable String key, Class<? extends Parcelable> clazz) {
    if (SDK_INT >= 34) {
      return bundle.getParcelableArray(key, clazz);
    }
    @SuppressWarnings("deprecation") // Type-safe getter only reliable from API 34.
    Parcelable @Nullable [] value = bundle.getParcelableArray(key);
    return value;
  }

  /**
   * Returns the {@link Serializable} value associated with the given key, or null if there is no
   * value for the key or the value isn't an instance of {@code clazz}.
   *
   * <p>Uses the type-safe {@link Bundle#getSerializable(String, Class)} on API 34 and above.
   *
   * @param bundle The {@link Bundle} to read from.
   * @param key The key of the value.
   * @param clazz The expected type of the value.
   * @return The value, or null.
   */
  public static <T extends Serializable> @Nullable T getSerializable(
      Bundle bundle, @Nullable String key, Class<T> clazz) {
    if (SDK_INT >= 34) {
      return bundle.getSerializable(key, clazz);
    }
    @SuppressWarnings("deprecation") // Type-safe getter only reliable from API 34.
    @Nullable Serializable value = bundle.getSerializable(key);
    return clazz.isInstance(value) ? clazz.cast(value) : null;
  }

  /**
   * Sets the application class loader to the given {@link Bundle} if no class loader is present.
   *
   * <p>This assumes that all classes unparceled from {@code bundle} are sharing the class loader of
   * {@code BundleCollectionUtil}.
   */
  public static void ensureClassLoader(@Nullable Bundle bundle) {
    if (bundle != null) {
      bundle.setClassLoader(castNonNull(BundleCollectionUtil.class.getClassLoader()));
    }
  }

  private BundleCollectionUtil() {}
}
