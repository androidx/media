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

import static android.app.Service.STOP_FOREGROUND_DETACH;
import static android.app.Service.STOP_FOREGROUND_REMOVE;
import static android.content.Context.UI_MODE_SERVICE;
import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_DEPTH_INVERSE;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_DEPTH_METADATA;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_ORIGINAL;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_UNDEFINED;
import static androidx.media3.common.Player.COMMAND_PLAY_PAUSE;
import static androidx.media3.common.Player.COMMAND_PREPARE;
import static androidx.media3.common.Player.COMMAND_SEEK_BACK;
import static androidx.media3.common.Player.COMMAND_SEEK_FORWARD;
import static androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_DEFAULT_POSITION;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.abs;
import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;

import android.Manifest.permission;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.app.UiModeManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaDrm;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.security.NetworkSecurityPolicy;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.Base64;
import android.util.SparseArray;
import android.util.SparseBooleanArray;
import android.util.SparseIntArray;
import android.util.SparseLongArray;
import android.view.Display;
import android.view.SurfaceView;
import android.view.WindowManager;
import androidx.annotation.DrawableRes;
import androidx.annotation.FloatRange;
import androidx.annotation.IntRange;
import androidx.annotation.RequiresApi;
import androidx.annotation.RestrictTo;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.C.ContentType;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaLibraryInfo;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Player.Commands;
import androidx.media3.common.audio.AudioManagerCompat;
import androidx.media3.common.audio.AudioProcessor;
import com.google.common.base.Ascii;
import com.google.common.base.Preconditions;
import com.google.common.io.BaseEncoding;
import com.google.common.io.ByteStreams;
import com.google.common.math.DoubleMath;
import com.google.common.math.IntMath;
import com.google.common.math.LongMath;
import com.google.common.primitives.Ints;
import com.google.common.primitives.UnsignedBytes;
import com.google.common.util.concurrent.AsyncFunction;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.SettableFuture;
import com.google.errorprone.annotations.CheckReturnValue;
import com.google.errorprone.annotations.InlineMe;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Formatter;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;
import org.checkerframework.checker.initialization.qual.UnknownInitialization;
import org.checkerframework.checker.nullness.qual.EnsuresNonNull;
import org.checkerframework.checker.nullness.qual.EnsuresNonNullIf;
import org.checkerframework.checker.nullness.qual.PolyNull;
import org.checkerframework.dataflow.qual.Pure;
import org.jspecify.annotations.Nullable;

/** Miscellaneous utility methods. */
public final class Util {

  /**
   * @deprecated Use {@link Build.VERSION#SDK_INT} instead.
   */
  @UnstableApi @Deprecated public static final int SDK_INT = Build.VERSION.SDK_INT;

  /**
   * @deprecated Use {@link Build#DEVICE} instead.
   */
  @UnstableApi @Deprecated public static final String DEVICE = Build.DEVICE;

  /**
   * @deprecated Use {@link Build#MANUFACTURER} instead.
   */
  @UnstableApi @Deprecated public static final String MANUFACTURER = Build.MANUFACTURER;

  /**
   * @deprecated Use {@link Build#MODEL} instead.
   */
  @UnstableApi @Deprecated public static final String MODEL = Build.MODEL;

  /** A concise description of the device that it can be useful to log for debugging purposes. */
  @UnstableApi
  public static final String DEVICE_DEBUG_INFO =
      Build.DEVICE + ", " + Build.MODEL + ", " + Build.MANUFACTURER + ", " + Build.VERSION.SDK_INT;

  /** An empty byte array. */
  @UnstableApi public static final byte[] EMPTY_BYTE_ARRAY = new byte[0];

  /** An empty long array. */
  @UnstableApi public static final long[] EMPTY_LONG_ARRAY = new long[0];

  private static final String TAG = "Util";
  private static final Pattern XS_DATE_TIME_PATTERN =
      Pattern.compile(
          "(\\d\\d\\d\\d)\\-(\\d\\d)\\-(\\d\\d)[Tt ]"
              + "(\\d\\d):(\\d\\d):(\\d\\d)([\\.,](\\d+))?"
              + "([Zz]|((\\+|\\-)(\\d?\\d):?(\\d\\d)?))?");
  private static final Pattern XS_DURATION_PATTERN =
      Pattern.compile(
          "^(-)?P(?:([0-9]*)Y)?(?:([0-9]*)M)?(?:([0-9]*)D)?"
              + "(?:T(?:([0-9]*)H)?(?:([0-9]*)M)?(?:([0-9.]*)S)?)?$");
  private static final Pattern ESCAPED_CHARACTER_PATTERN = Pattern.compile("%([A-Fa-f0-9]{2})");

  // https://docs.microsoft.com/en-us/azure/media-services/previous/media-services-deliver-content-overview#URLs
  private static final Pattern ISM_PATH_PATTERN =
      Pattern.compile("(?:.*\\.)?isml?(?:/(manifest(.*))?)?", Pattern.CASE_INSENSITIVE);
  private static final String ISM_HLS_FORMAT_EXTENSION = "format=m3u8-aapl";
  private static final String ISM_DASH_FORMAT_EXTENSION = "format=mpd-time-csf";

  private static final int ZLIB_INFLATE_HEADER = 0x78;

  @VisibleForTesting /* package */
  static final int MAX_INFLATE_OUTPUT_SIZE_BYTES = 10 * 1024 * 1024;

  private static final String ANDROID_ASSET_PATH_PREFIX = "/android_asset/";

  // Replacement map of ISO language codes used for normalization.
  private static @Nullable HashMap<String, String> languageTagReplacementMap;

  private Util() {}

  /**
   * @deprecated Use Guava's {@link ByteStreams#toByteArray(InputStream)} instead.
   */
  @UnstableApi
  @Deprecated
  public static byte[] toByteArray(InputStream inputStream) throws IOException {
    return ByteStreams.toByteArray(inputStream);
  }

  /** Converts a single integer into an equivalent 4-byte array in big-endian order. */
  @UnstableApi
  public static byte[] toByteArray(int value) {
    return Ints.toByteArray(value);
  }

  /**
   * Converts an array of integers into an equivalent byte array.
   *
   * <p>Each integer is converted into 4 sequential bytes.
   *
   * <p>For a single integer, prefer Guava's {@link Ints#toByteArray(int)} implementation.
   */
  @UnstableApi
  public static byte[] toByteArray(int... values) {
    byte[] array = new byte[values.length * 4];
    int index = 0;
    for (int value : values) {
      array[index++] = (byte) (value >> 24);
      array[index++] = (byte) (value >> 16);
      array[index++] = (byte) (value >> 8);
      array[index++] = (byte) (value);
    }
    return array;
  }

  /** Converts a float into an equivalent byte array. */
  @UnstableApi
  public static byte[] toByteArray(float value) {
    return Ints.toByteArray(Float.floatToIntBits(value));
  }

  /**
   * Registers a {@link BroadcastReceiver} that's not intended to receive broadcasts from other
   * apps. This will be enforced by specifying {@link Context#RECEIVER_NOT_EXPORTED} if {@link
   * Build.VERSION#SDK_INT} is 33 or above.
   *
   * <p>Do not use this method if registering a receiver for a <a
   * href="https://android.googlesource.com/platform/frameworks/base/+/master/core/res/AndroidManifest.xml">protected
   * system broadcast</a>.
   *
   * @param context The context on which {@link Context#registerReceiver} will be called.
   * @param receiver The {@link BroadcastReceiver} to register. This value may be null.
   * @param filter Selects the Intent broadcasts to be received.
   * @return The first sticky intent found that matches {@code filter}, or null if there are none.
   */
  @UnstableApi
  public static @Nullable Intent registerReceiverNotExported(
      Context context, @Nullable BroadcastReceiver receiver, IntentFilter filter) {
    if (Build.VERSION.SDK_INT < 33) {
      return context.registerReceiver(receiver, filter);
    } else {
      return context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
    }
  }

  /**
   * Calls {@link Context#startForegroundService(Intent)} if {@link Build.VERSION#SDK_INT} is 26 or
   * higher, or {@link Context#startService(Intent)} otherwise.
   *
   * @param context The context to call.
   * @param intent The intent to pass to the called method.
   * @return The result of the called method.
   */
  @UnstableApi
  public static @Nullable ComponentName startForegroundService(Context context, Intent intent) {
    if (Build.VERSION.SDK_INT >= 26) {
      return context.startForegroundService(intent);
    } else {
      return context.startService(intent);
    }
  }

  /**
   * Sets the notification required for a foreground service.
   *
   * @param service The foreground {@link Service}.
   * @param notificationId The notification id.
   * @param notification The {@link Notification}.
   * @param foregroundServiceType The foreground service type defined in {@link
   *     android.content.pm.ServiceInfo}.
   * @param foregroundServiceManifestType The required foreground service type string for the {@code
   *     <service>} element in the manifest.
   */
  @UnstableApi
  public static void setForegroundServiceNotification(
      Service service,
      int notificationId,
      Notification notification,
      int foregroundServiceType,
      String foregroundServiceManifestType) {
    if (Build.VERSION.SDK_INT >= 29) {
      Api29.startForeground(
          service,
          notificationId,
          notification,
          foregroundServiceType,
          foregroundServiceManifestType);
    } else {
      service.startForeground(notificationId, notification);
    }
  }

  /**
   * @deprecated Use {@link Service#stopForeground(int)} instead.
   */
  @UnstableApi
  @Deprecated
  @InlineMe(
      replacement =
          "service.stopForeground(removeNotification ? STOP_FOREGROUND_REMOVE :"
              + " STOP_FOREGROUND_DETACH)",
      staticImports = {
        "android.app.Service.STOP_FOREGROUND_DETACH",
        "android.app.Service.STOP_FOREGROUND_REMOVE"
      })
  public static void stopForeground(Service service, boolean removeNotification) {
    service.stopForeground(removeNotification ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
  }

  /**
   * Ensure that the {@link NotificationChannel} with the given channel ID exists. If not existing,
   * the channel is created.
   *
   * @param notificationManager The {@link NotificationManager} to create the channel with.
   * @param channelId The channel ID.
   * @param channelName The channel name.
   */
  @UnstableApi
  public static void ensureNotificationChannel(
      NotificationManager notificationManager, String channelId, String channelName) {
    if (Build.VERSION.SDK_INT < 26
        || notificationManager.getNotificationChannel(channelId) != null) {
      return;
    }
    Api26.createNotificationChannel(notificationManager, channelId, channelName);
  }

  /**
   * @deprecated Use {@link #maybeRequestReadStoragePermission(Activity, MediaItem...)} instead.
   */
  @Deprecated
  public static boolean maybeRequestReadExternalStoragePermission(Activity activity, Uri... uris) {
    for (Uri uri : uris) {
      if (maybeRequestReadStoragePermission(activity, uri)) {
        return true;
      }
    }
    return false;
  }

  /**
   * @deprecated Use {@link #maybeRequestReadStoragePermission(Activity, MediaItem...)} instead.
   */
  @Deprecated
  public static boolean maybeRequestReadExternalStoragePermission(
      Activity activity, MediaItem... mediaItems) {
    return maybeRequestReadStoragePermission(activity, mediaItems);
  }

  /**
   * Checks whether it's necessary to request storage reading permissions for the specified {@link
   * MediaItem media items}, requesting the permissions if necessary.
   *
   * @param activity The host activity for checking and requesting the permission.
   * @param mediaItems {@link MediaItem Media items}s that may require storage reading permissions
   *     to read.
   * @return Whether a permission request was made.
   */
  public static boolean maybeRequestReadStoragePermission(
      Activity activity, MediaItem... mediaItems) {
    for (MediaItem mediaItem : mediaItems) {
      if (mediaItem.localConfiguration == null) {
        continue;
      }
      if (maybeRequestReadStoragePermission(activity, mediaItem.localConfiguration.uri)) {
        return true;
      }
      List<MediaItem.SubtitleConfiguration> subtitleConfigs =
          mediaItem.localConfiguration.subtitleConfigurations;
      for (int i = 0; i < subtitleConfigs.size(); i++) {
        if (maybeRequestReadStoragePermission(activity, subtitleConfigs.get(i).uri)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean maybeRequestReadStoragePermission(Activity activity, Uri uri) {
    if (!isReadStoragePermissionRequestNeeded(activity, uri)) {
      return false;
    }
    if (Build.VERSION.SDK_INT < 33) {
      return requestExternalStoragePermission(activity);
    } else {
      return requestReadMediaPermissions(activity);
    }
  }

  private static boolean isReadStoragePermissionRequestNeeded(Activity activity, Uri uri) {
    if (isLocalFileUri(uri)) {
      return !isAppSpecificStorageFileUri(activity, uri);
    }
    if (isMediaStoreExternalContentUri(uri)) {
      return true;
    }
    return false;
  }

  private static boolean isAppSpecificStorageFileUri(Activity activity, Uri uri) {
    try {
      @Nullable String uriPath = uri.getPath();
      if (uriPath == null) {
        return false;
      }
      String filePath = new File(uriPath).getCanonicalPath();
      String internalAppDirectoryPath = activity.getFilesDir().getCanonicalPath();
      @Nullable File externalAppDirectory = activity.getExternalFilesDir(/* type= */ null);
      @Nullable String externalAppDirectoryPath =
          externalAppDirectory == null ? null : externalAppDirectory.getCanonicalPath();
      return filePath.startsWith(internalAppDirectoryPath)
          || (externalAppDirectoryPath != null && filePath.startsWith(externalAppDirectoryPath));
    } catch (IOException e) {
      // Error while querying canonical paths.
      return false;
    }
  }

  @SuppressLint("InlinedApi")
  private static boolean isMediaStoreExternalContentUri(Uri uri) {
    if (!Objects.equals(uri.getScheme(), ContentResolver.SCHEME_CONTENT)
        || !Objects.equals(uri.getAuthority(), MediaStore.AUTHORITY)) {
      return false;
    }
    List<String> pathSegments = uri.getPathSegments();
    if (pathSegments.isEmpty()) {
      return false;
    }
    String firstPathSegment = pathSegments.get(0);
    return MediaStore.VOLUME_EXTERNAL.equals(firstPathSegment)
        || MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(firstPathSegment);
  }

  /**
   * Returns whether it may be possible to load the URIs of the given media items based on the
   * network security policy's cleartext traffic permissions.
   *
   * @param mediaItems A list of {@link MediaItem media items}.
   * @return Whether it may be possible to load the URIs of the given media items.
   */
  public static boolean checkCleartextTrafficPermitted(MediaItem... mediaItems) {
    for (MediaItem mediaItem : mediaItems) {
      if (mediaItem.localConfiguration == null) {
        continue;
      }
      if (isTrafficRestricted(mediaItem.localConfiguration.uri)) {
        return false;
      }
      for (int i = 0; i < mediaItem.localConfiguration.subtitleConfigurations.size(); i++) {
        if (isTrafficRestricted(mediaItem.localConfiguration.subtitleConfigurations.get(i).uri)) {
          return false;
        }
      }
    }
    return true;
  }

  /**
   * Returns true if the URI is a path to a local file or a reference to a local file.
   *
   * @param uri The uri to test.
   */
  @UnstableApi
  public static boolean isLocalFileUri(Uri uri) {
    String scheme = uri.getScheme();
    return TextUtils.isEmpty(scheme) || Objects.equals(scheme, ContentResolver.SCHEME_FILE);
  }

  /**
   * Returns the path of the asset that {@code uri} refers to, or {@code null} if {@code uri} isn't
   * an asset URI.
   *
   * <p>An asset URI is a hierarchical URI that either has the {@code asset} scheme (for example
   * {@code asset:///path/to/asset}), or is a {@linkplain #isLocalFileUri(Uri) local file URI} with
   * no authority whose path starts with {@code /android_asset/} (for example {@code
   * file:///android_asset/path/to/asset}).
   *
   * @param uri The URI.
   * @return The path relative to the assets directory, without the leading {@code /android_asset/}
   *     or {@code /} (for example {@code path/to/asset}), or {@code null} if {@code uri} isn't an
   *     asset URI.
   */
  @UnstableApi
  public static @Nullable String getAssetPath(Uri uri) {
    @Nullable String path = uri.getPath();
    if (path == null) {
      return null;
    }
    boolean isAssetScheme = Objects.equals(uri.getScheme(), C.ASSET_SCHEME);
    if (path.startsWith(ANDROID_ASSET_PATH_PREFIX)
        && (isAssetScheme || (isLocalFileUri(uri) && TextUtils.isEmpty(uri.getAuthority())))) {
      return path.substring(ANDROID_ASSET_PATH_PREFIX.length());
    } else if (isAssetScheme) {
      return path.startsWith("/") ? path.substring(1) : path;
    } else {
      return null;
    }
  }

  /** Returns true if the code path is currently running on an emulator. */
  @UnstableApi
  public static boolean isRunningOnEmulator() {
    String deviceName = Ascii.toLowerCase(Build.DEVICE);
    return deviceName.contains("emulator")
        || deviceName.contains("emu64a")
        || deviceName.contains("emu64x")
        || deviceName.contains("generic")
        || deviceName.contains("vsoc");
  }

  /**
   * @deprecated Use {@link Objects#equals(Object, Object)} instead.
   */
  @UnstableApi
  @Deprecated
  @InlineMe(
      replacement = "Objects.equals(o1, o2)",
      imports = {"java.util.Objects"})
  public static boolean areEqual(@Nullable Object o1, @Nullable Object o2) {
    return Objects.equals(o1, o2);
  }

  /**
   * Tests two {@link SparseArray} instances for content equality, handling the case where one or
   * both may be {@code null}.
   *
   * @see SparseArray#contentEquals(SparseArray)
   * @param sparseArray1 The first {@link SparseArray} instance.
   * @param sparseArray2 The second {@link SparseArray} instance.
   * @return True if the two {@link SparseArray} instances are equal in contents.
   */
  @UnstableApi
  public static <T> boolean contentEquals(
      @Nullable SparseArray<T> sparseArray1, @Nullable SparseArray<T> sparseArray2) {
    if (sparseArray1 == null) {
      return sparseArray2 == null;
    } else if (sparseArray2 == null) {
      return false;
    }

    if (Build.VERSION.SDK_INT >= 31) {
      return sparseArray1.contentEquals(sparseArray2);
    }

    int size = sparseArray1.size();
    if (size != sparseArray2.size()) {
      return false;
    }

    for (int index = 0; index < size; index++) {
      int key = sparseArray1.keyAt(index);
      if (!Objects.equals(sparseArray1.valueAt(index), sparseArray2.get(key))) {
        return false;
      }
    }

    return true;
  }

  /**
   * Returns a hash code value for the contents of this {@link SparseArray}, combining the {@link
   * Objects#hashCode(Object)} result of all its keys and values.
   *
   * @see SparseArray#contentHashCode()
   * @param sparseArray The {@link SparseArray} instance.
   * @return The hash code.
   */
  @UnstableApi
  public static <T> int contentHashCode(SparseArray<T> sparseArray) {
    if (Build.VERSION.SDK_INT >= 31) {
      return sparseArray.contentHashCode();
    }
    int hash = 17;
    for (int index = 0; index < sparseArray.size(); index++) {
      hash = 31 * hash + sparseArray.keyAt(index);
      hash = 31 * hash + Objects.hashCode(sparseArray.valueAt(index));
    }
    return hash;
  }

  /**
   * Tests whether an {@code items} array contains an object equal to {@code item}, according to
   * {@link Object#equals(Object)}.
   *
   * <p>If {@code item} is null then true is returned if and only if {@code items} contains null.
   *
   * @param items The array of items to search.
   * @param item The item to search for.
   * @return True if the array contains an object equal to the item being searched for.
   */
  @UnstableApi
  public static boolean contains(@Nullable Object[] items, @Nullable Object item) {
    for (Object arrayItem : items) {
      if (Objects.equals(arrayItem, item)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Tests whether a {@link SparseArray} contains a given {@code key}.
   *
   * <p>This implements {@code SparseArray#contains} for lower API versions.
   */
  @UnstableApi
  public static <T> boolean contains(SparseArray<T> sparseArray, int key) {
    return sparseArray.indexOfKey(key) >= 0;
  }

  /**
   * Returns whether the given {@link SparseIntArray} contains the given key.
   *
   * @param sparseArray The {@link SparseIntArray}.
   * @param key The key.
   * @return Whether the {@link SparseIntArray} contains the key.
   */
  @UnstableApi
  public static boolean contains(SparseIntArray sparseArray, int key) {
    return sparseArray.indexOfKey(key) >= 0;
  }

  /**
   * Returns whether the given {@link SparseBooleanArray} contains the given key.
   *
   * @param sparseArray The {@link SparseBooleanArray}.
   * @param key The key.
   * @return Whether the {@link SparseBooleanArray} contains the key.
   */
  @UnstableApi
  public static boolean contains(SparseBooleanArray sparseArray, int key) {
    return sparseArray.indexOfKey(key) >= 0;
  }

  /**
   * Removes an indexed range from a List.
   *
   * <p>Does nothing if the provided range is valid and {@code fromIndex == toIndex}.
   *
   * @param list The List to remove the range from.
   * @param fromIndex The first index to be removed (inclusive).
   * @param toIndex The last index to be removed (exclusive).
   * @throws IllegalArgumentException If {@code fromIndex} &lt; 0, {@code toIndex} &gt; {@code
   *     list.size()}, or {@code fromIndex} &gt; {@code toIndex}.
   */
  @UnstableApi
  public static <T> void removeRange(List<T> list, int fromIndex, int toIndex) {
    if (fromIndex < 0 || toIndex > list.size() || fromIndex > toIndex) {
      throw new IllegalArgumentException();
    } else if (fromIndex != toIndex) {
      // Checking index inequality prevents an unnecessary allocation.
      list.subList(fromIndex, toIndex).clear();
    }
  }

  /**
   * Casts a nullable variable to a non-null variable without runtime null check.
   *
   * <p>Use {@link Preconditions#checkNotNull(Object)} to throw if the value is null.
   */
  @UnstableApi
  @SuppressWarnings({"nullness:contracts.postcondition", "nullness:return"})
  @EnsuresNonNull("#1")
  public static <T> T castNonNull(@Nullable T value) {
    return value;
  }

  /** Casts a nullable type array to a non-null type array without runtime null check. */
  @UnstableApi
  @SuppressWarnings({"nullness:contracts.postcondition", "nullness:return"})
  @EnsuresNonNull("#1")
  public static <T> T[] castNonNullTypeArray(@Nullable T[] value) {
    return value;
  }

  /**
   * Copies and optionally truncates an array. Prevents null array elements created by {@link
   * Arrays#copyOf(Object[], int)} by ensuring the new length does not exceed the current length.
   *
   * @param input The input array.
   * @param length The output array length. Must be less or equal to the length of the input array.
   * @return The copied array.
   */
  @UnstableApi
  @SuppressWarnings({"nullness:argument", "nullness:return"})
  public static <T> T[] nullSafeArrayCopy(T[] input, int length) {
    checkArgument(length <= input.length);
    return Arrays.copyOf(input, length);
  }

  /**
   * Copies a subset of an array.
   *
   * @param input The input array.
   * @param from The start the range to be copied, inclusive
   * @param to The end of the range to be copied, exclusive.
   * @return The copied array.
   */
  @UnstableApi
  @SuppressWarnings({"nullness:argument", "nullness:return"})
  public static <T> T[] nullSafeArrayCopyOfRange(T[] input, int from, int to) {
    checkArgument(0 <= from);
    checkArgument(to <= input.length);
    return Arrays.copyOfRange(input, from, to);
  }

  /**
   * Creates a new array containing {@code original} with {@code newElement} appended.
   *
   * @param original The input array.
   * @param newElement The element to append.
   * @return The new array.
   */
  @UnstableApi
  public static <T> T[] nullSafeArrayAppend(T[] original, T newElement) {
    @Nullable T[] result = Arrays.copyOf(original, original.length + 1);
    result[original.length] = newElement;
    return castNonNullTypeArray(result);
  }

  /**
   * Creates a new array containing the concatenation of two non-null type arrays.
   *
   * @param first The first array.
   * @param second The second array.
   * @return The concatenated result.
   */
  @UnstableApi
  @SuppressWarnings("nullness:assignment")
  public static <T> T[] nullSafeArrayConcatenation(T[] first, T[] second) {
    T[] concatenation = Arrays.copyOf(first, first.length + second.length);
    System.arraycopy(
        /* src= */ second,
        /* srcPos= */ 0,
        /* dest= */ concatenation,
        /* destPos= */ first.length,
        /* length= */ second.length);
    return concatenation;
  }

  /**
   * Copies the contents of {@code list} into {@code array}.
   *
   * <p>{@code list.size()} must be the same as {@code array.length} to ensure the contents can be
   * copied into {@code array} without leaving any nulls at the end.
   *
   * @param list The list to copy items from.
   * @param array The array to copy items to.
   */
  @UnstableApi
  @SuppressWarnings("nullness:toArray.nullable.elements.not.newarray")
  public static <T> void nullSafeListToArray(List<T> list, T[] array) {
    checkState(list.size() == array.length);
    list.toArray(array);
  }

  /**
   * Creates a {@link Handler} on the current {@link Looper} thread.
   *
   * @throws IllegalStateException If the current thread doesn't have a {@link Looper}.
   */
  @UnstableApi
  public static Handler createHandlerForCurrentLooper() {
    return createHandlerForCurrentLooper(/* callback= */ null);
  }

  /**
   * Creates a {@link Handler} with the specified {@link Handler.Callback} on the current {@link
   * Looper} thread.
   *
   * <p>The method accepts partially initialized objects as callback under the assumption that the
   * Handler won't be used to send messages until the callback is fully initialized.
   *
   * @param callback A {@link Handler.Callback}. May be a partially initialized class, or null if no
   *     callback is required.
   * @return A {@link Handler} with the specified callback on the current {@link Looper} thread.
   * @throws IllegalStateException If the current thread doesn't have a {@link Looper}.
   */
  @UnstableApi
  public static Handler createHandlerForCurrentLooper(
      Handler.@Nullable @UnknownInitialization Callback callback) {
    return createHandler(checkNotNull(Looper.myLooper()), callback);
  }

  /**
   * Creates a {@link Handler} on the current {@link Looper} thread.
   *
   * <p>If the current thread doesn't have a {@link Looper}, the application's main thread {@link
   * Looper} is used.
   */
  @UnstableApi
  public static Handler createHandlerForCurrentOrMainLooper() {
    return createHandlerForCurrentOrMainLooper(/* callback= */ null);
  }

  /**
   * Creates a {@link Handler} with the specified {@link Handler.Callback} on the current {@link
   * Looper} thread.
   *
   * <p>The method accepts partially initialized objects as callback under the assumption that the
   * Handler won't be used to send messages until the callback is fully initialized.
   *
   * <p>If the current thread doesn't have a {@link Looper}, the application's main thread {@link
   * Looper} is used.
   *
   * @param callback A {@link Handler.Callback}. May be a partially initialized class, or null if no
   *     callback is required.
   * @return A {@link Handler} with the specified callback on the current {@link Looper} thread.
   */
  @UnstableApi
  public static Handler createHandlerForCurrentOrMainLooper(
      Handler.@Nullable @UnknownInitialization Callback callback) {
    return createHandler(getCurrentOrMainLooper(), callback);
  }

  /**
   * Creates a {@link Handler} with the specified {@link Handler.Callback} on the specified {@link
   * Looper} thread.
   *
   * <p>The method accepts partially initialized objects as callback under the assumption that the
   * Handler won't be used to send messages until the callback is fully initialized.
   *
   * @param looper A {@link Looper} to run the callback on.
   * @param callback A {@link Handler.Callback}. May be a partially initialized class, or null if no
   *     callback is required.
   * @return A {@link Handler} with the specified callback on the current {@link Looper} thread.
   */
  @UnstableApi
  @SuppressWarnings({"nullness:argument", "nullness:return"})
  public static Handler createHandler(
      Looper looper, Handler.@Nullable @UnknownInitialization Callback callback) {
    return new Handler(looper, callback);
  }

  /**
   * Posts the {@link Runnable} if the calling thread differs with the {@link Looper} of the {@link
   * Handler}. Otherwise, runs the {@link Runnable} directly.
   *
   * @param handler The handler to which the {@link Runnable} will be posted.
   * @param runnable The runnable to either post or run.
   * @return {@code true} if the {@link Runnable} was successfully posted to the {@link Handler} or
   *     run. {@code false} otherwise.
   */
  @UnstableApi
  public static boolean postOrRun(Handler handler, Runnable runnable) {
    Looper looper = handler.getLooper();
    if (!looper.getThread().isAlive()) {
      return false;
    }
    if (looper == Looper.myLooper()) {
      runnable.run();
      return true;
    } else {
      return handler.post(runnable);
    }
  }

  /**
   * Posts the {@link Runnable} if the calling thread differs with the {@link Looper} of the {@link
   * HandlerWrapper}. Otherwise, runs the {@link Runnable} directly.
   *
   * @param handler The {@link HandlerWrapper} to which the {@link Runnable} will be posted.
   * @param runnable The runnable to either post or run.
   * @return {@code true} if the {@link Runnable} was successfully posted to the {@link
   *     HandlerWrapper} or run. {@code false} otherwise.
   */
  @UnstableApi
  public static boolean postOrRun(HandlerWrapper handler, Runnable runnable) {
    Looper looper = handler.getLooper();
    if (!looper.getThread().isAlive()) {
      return false;
    }
    if (looper == Looper.myLooper()) {
      runnable.run();
      return true;
    } else {
      return handler.post(runnable);
    }
  }

  /**
   * Posts the {@link Runnable} if the calling thread differs with the {@link Looper} of the {@link
   * Handler}. Otherwise, runs the {@link Runnable} directly. Also returns a {@link
   * ListenableFuture} for when the {@link Runnable} has run.
   *
   * @param handler The handler to which the {@link Runnable} will be posted.
   * @param runnable The runnable to either post or run.
   * @param successValue The value to set in the {@link ListenableFuture} once the runnable
   *     completes.
   * @param <T> The type of {@code successValue}.
   * @return A {@link ListenableFuture} for when the {@link Runnable} has run.
   */
  @UnstableApi
  public static <T> ListenableFuture<T> postOrRunWithCompletion(
      Handler handler, Runnable runnable, T successValue) {
    SettableFuture<T> outputFuture = SettableFuture.create();
    postOrRun(
        handler,
        () -> {
          try {
            if (outputFuture.isCancelled()) {
              return;
            }
            runnable.run();
            outputFuture.set(successValue);
          } catch (Throwable e) {
            outputFuture.setException(e);
          }
        });
    return outputFuture;
  }

  /**
   * Asynchronously transforms the result of a {@link ListenableFuture}.
   *
   * <p>The transformation function is called using a {@linkplain MoreExecutors#directExecutor()
   * direct executor}.
   *
   * <p>The returned Future attempts to keep its cancellation state in sync with that of the input
   * future and that of the future returned by the transform function. That is, if the returned
   * Future is cancelled, it will attempt to cancel the other two, and if either of the other two is
   * cancelled, the returned Future will also be cancelled. All forwarded cancellations will not
   * attempt to interrupt.
   *
   * @param future The input {@link ListenableFuture}.
   * @param transformFunction The function transforming the result of the input future.
   * @param <T> The result type of the input future.
   * @param <U> The result type of the transformation function.
   * @return A {@link ListenableFuture} for the transformed result.
   */
  @UnstableApi
  public static <T extends @Nullable Object, U extends @Nullable Object>
      ListenableFuture<T> transformFutureAsync(
          ListenableFuture<U> future, AsyncFunction<U, T> transformFunction) {
    // This is a simplified copy of Guava's Futures.transformAsync.
    SettableFuture<T> outputFuture = SettableFuture.create();
    outputFuture.addListener(
        () -> {
          if (outputFuture.isCancelled()) {
            future.cancel(/* mayInterruptIfRunning= */ false);
          }
        },
        MoreExecutors.directExecutor());
    future.addListener(
        () -> {
          U inputFutureResult;
          try {
            inputFutureResult = Futures.getDone(future);
          } catch (CancellationException cancellationException) {
            outputFuture.cancel(/* mayInterruptIfRunning= */ false);
            return;
          } catch (ExecutionException exception) {
            @Nullable Throwable cause = exception.getCause();
            outputFuture.setException(cause == null ? exception : cause);
            return;
          } catch (RuntimeException | Error error) {
            outputFuture.setException(error);
            return;
          }
          try {
            outputFuture.setFuture(transformFunction.apply(inputFutureResult));
          } catch (Throwable exception) {
            outputFuture.setException(exception);
          }
        },
        MoreExecutors.directExecutor());
    return outputFuture;
  }

  /**
   * Returns the {@link Looper} associated with the current thread, or the {@link Looper} of the
   * application's main thread if the current thread doesn't have a {@link Looper}.
   */
  @UnstableApi
  public static Looper getCurrentOrMainLooper() {
    @Nullable Looper myLooper = Looper.myLooper();
    return myLooper != null ? myLooper : Looper.getMainLooper();
  }

  /**
   * Instantiates a new single threaded executor whose thread has the specified name.
   *
   * @param threadName The name of the thread.
   * @return The executor.
   */
  @UnstableApi
  public static ExecutorService newSingleThreadExecutor(String threadName) {
    return Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, threadName));
  }

  /**
   * Instantiates a new single threaded scheduled executor whose thread has the specified name.
   *
   * @param threadName The name of the thread.
   * @return The executor.
   */
  @UnstableApi
  public static ScheduledExecutorService newSingleThreadScheduledExecutor(String threadName) {
    return Executors.newSingleThreadScheduledExecutor(runnable -> new Thread(runnable, threadName));
  }

  /**
   * Closes a {@link Closeable}, suppressing any {@link IOException} that may occur. Both {@link
   * java.io.OutputStream} and {@link InputStream} are {@code Closeable}.
   *
   * @param closeable The {@link Closeable} to close.
   */
  @UnstableApi
  public static void closeQuietly(@Nullable Closeable closeable) {
    try {
      if (closeable != null) {
        closeable.close();
      }
    } catch (IOException e) {
      // Ignore.
    }
  }

  /**
   * Reads an integer from a {@link Parcel} and interprets it as a boolean, with 0 mapping to false
   * and all other values mapping to true.
   *
   * @param parcel The {@link Parcel} to read from.
   * @return The read value.
   */
  @UnstableApi
  public static boolean readBoolean(Parcel parcel) {
    return parcel.readInt() != 0;
  }

  /**
   * Writes a boolean to a {@link Parcel}. The boolean is written as an integer with value 1 (true)
   * or 0 (false).
   *
   * @param parcel The {@link Parcel} to write to.
   * @param value The value to write.
   */
  @UnstableApi
  public static void writeBoolean(Parcel parcel, boolean value) {
    parcel.writeInt(value ? 1 : 0);
  }

  /**
   * @deprecated Use {@link Locale#toLanguageTag()} instead.
   */
  @UnstableApi
  @Deprecated
  @InlineMe(replacement = "locale.toLanguageTag()")
  public static String getLocaleLanguageTag(Locale locale) {
    return locale.toLanguageTag();
  }

  /**
   * Returns a normalized IETF BCP 47 language tag for {@code language}.
   *
   * @param language A case-insensitive language code supported by {@link
   *     Locale#forLanguageTag(String)}.
   * @return The all-lowercase normalized code, or null if the input was null, or {@code
   *     language.toLowerCase()} if the language could not be normalized.
   */
  @UnstableApi
  public static @PolyNull String normalizeLanguageCode(@PolyNull String language) {
    if (language == null) {
      return null;
    }
    // Locale data (especially for API < 21) may produce tags with '_' instead of the
    // standard-conformant '-'.
    String normalizedTag = language.replace('_', '-');
    if (normalizedTag.isEmpty() || normalizedTag.equals(C.LANGUAGE_UNDETERMINED)) {
      // Tag isn't valid, keep using the original.
      normalizedTag = language;
    }
    normalizedTag = Ascii.toLowerCase(normalizedTag);
    String mainLanguage = splitAtFirst(normalizedTag, "-")[0];
    if (languageTagReplacementMap == null) {
      languageTagReplacementMap = createIsoLanguageReplacementMap();
    }
    @Nullable String replacedLanguage = languageTagReplacementMap.get(mainLanguage);
    if (replacedLanguage != null) {
      normalizedTag =
          replacedLanguage + normalizedTag.substring(/* beginIndex= */ mainLanguage.length());
      mainLanguage = replacedLanguage;
    }
    if ("no".equals(mainLanguage) || "i".equals(mainLanguage) || "zh".equals(mainLanguage)) {
      normalizedTag = maybeReplaceLegacyLanguageTags(normalizedTag);
    }
    return normalizedTag;
  }

  /**
   * Returns a 3-letter ISO 639-2/T language code for the given normalized IETF BCP 47 {@code
   * languageTag}, or {@code languageTag} unchanged if no 3-letter code is available (for example,
   * {@code "und"} or an unrecognized tag).
   *
   * <p>Callers should pass a tag already normalized with {@link #normalizeLanguageCode(String)}
   * (such as {@link Format#language}); 3-letter primary language subtags are returned lowercased
   * unchanged without ISO 639-2/B remapping. When a 3-letter code is available, subtags such as
   * script or region (for example, {@code "zh-Hans-CN"}) are dropped, while extended language
   * subtags (for example, {@code "ms-ind"}) resolve to their 3-letter individual language code.
   *
   * @param languageTag A normalized BCP 47 language tag, or {@code null}.
   * @return The 3-letter ISO 639-2/T (or ISO 639-3 extlang) code, {@code languageTag} if no
   *     3-letter code is available, or {@code null} if {@code languageTag} is {@code null}.
   */
  @RestrictTo(LIBRARY_GROUP)
  public static @PolyNull String bcp47LanguageTagToIso3(@PolyNull String languageTag) {
    if (languageTag == null) {
      return null;
    }
    try {
      String iso3Language = Locale.forLanguageTag(languageTag).getISO3Language();
      if (!iso3Language.isEmpty()) {
        return iso3Language;
      }
    } catch (MissingResourceException e) {
      // Ignore and fall back to the original language tag.
    }
    return languageTag;
  }

  /**
   * Loads a file from the assets folder.
   *
   * <p>This should only be used for known-small files. Generally, loading assets should be done
   * with {@code AssetDataSource}.
   *
   * <p>The file is assumed to be encoded in UTF-8.
   *
   * @param context The {@link Context}.
   * @param assetPath The path to the file to load, from the assets folder.
   * @return The content of the file to load.
   * @throws IOException If the file couldn't be read.
   */
  @UnstableApi
  public static String loadAsset(Context context, String assetPath) throws IOException {
    @Nullable InputStream inputStream = null;
    try {
      inputStream = context.getAssets().open(assetPath);
      return Util.fromUtf8Bytes(ByteStreams.toByteArray(inputStream));
    } finally {
      Util.closeQuietly(inputStream);
    }
  }

  /**
   * Loads a file from a raw resource.
   *
   * <p>This should only be used for known-small files.
   *
   * <p>The file is assumed to be encoded in UTF-8.
   *
   * @param context The {@link Context}.
   * @param resId The resource ID of the file to load.
   * @return The content of the file to load.
   * @throws IOException If the file couldn't be read.
   */
  @UnstableApi
  public static String loadRawResource(Context context, int resId) throws IOException {
    @Nullable InputStream inputStream = null;
    try {
      inputStream = context.getResources().openRawResource(resId);
      return Util.fromUtf8Bytes(ByteStreams.toByteArray(inputStream));
    } finally {
      Util.closeQuietly(inputStream);
    }
  }

  /**
   * Returns a new {@link String} constructed by decoding UTF-8 encoded bytes.
   *
   * @param bytes The UTF-8 encoded bytes to decode.
   * @return The string.
   */
  @UnstableApi
  public static String fromUtf8Bytes(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  /**
   * Returns a new {@link String} constructed by decoding UTF-8 encoded bytes in a subarray.
   *
   * @param bytes The UTF-8 encoded bytes to decode.
   * @param offset The index of the first byte to decode.
   * @param length The number of bytes to decode.
   * @return The string.
   */
  @UnstableApi
  public static String fromUtf8Bytes(byte[] bytes, int offset, int length) {
    return new String(bytes, offset, length, StandardCharsets.UTF_8);
  }

  /**
   * Returns a new byte array containing the code points of a {@link String} encoded using UTF-8.
   *
   * @param value The {@link String} whose bytes should be obtained.
   * @return The code points encoding using UTF-8.
   */
  @UnstableApi
  public static byte[] getUtf8Bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  /**
   * Splits a string using {@code value.split(regex, -1}). Note: this is similar to {@link
   * String#split(String)} but empty matches at the end of the string will not be omitted from the
   * returned array.
   *
   * @param value The string to split.
   * @param regex A delimiting regular expression.
   * @return The array of strings resulting from splitting the string.
   */
  @UnstableApi
  public static String[] split(String value, String regex) {
    return value.split(regex, /* limit= */ -1);
  }

  /**
   * Splits the string at the first occurrence of the delimiter {@code regex}. If the delimiter does
   * not match, returns an array with one element which is the input string. If the delimiter does
   * match, returns an array with the portion of the string before the delimiter and the rest of the
   * string.
   *
   * @param value The string.
   * @param regex A delimiting regular expression.
   * @return The string split by the first occurrence of the delimiter.
   */
  @UnstableApi
  public static String[] splitAtFirst(String value, String regex) {
    return value.split(regex, /* limit= */ 2);
  }

  /**
   * Returns whether the given character is a carriage return ('\r') or a line feed ('\n').
   *
   * @param c The character.
   * @return Whether the given character is a linebreak.
   */
  @UnstableApi
  public static boolean isLinebreak(int c) {
    return c == '\n' || c == '\r';
  }

  /**
   * Formats a string using {@link Locale#US}.
   *
   * @see String#format(String, Object...)
   */
  @UnstableApi
  public static String formatInvariant(String format, Object... args) {
    return String.format(Locale.US, format, args);
  }

  /**
   * Divides a {@code numerator} by a {@code denominator}, returning the ceiled result.
   *
   * @param numerator The numerator to divide.
   * @param denominator The denominator to divide by.
   * @return The ceiled result of the division.
   */
  @UnstableApi
  public static int ceilDivide(int numerator, int denominator) {
    return IntMath.divide(numerator, denominator, RoundingMode.CEILING);
  }

  /**
   * Divides a {@code numerator} by a {@code denominator}, returning the ceiled result.
   *
   * @param numerator The numerator to divide.
   * @param denominator The denominator to divide by.
   * @return The ceiled result of the division.
   */
  @UnstableApi
  public static long ceilDivide(long numerator, long denominator) {
    return LongMath.divide(numerator, denominator, RoundingMode.CEILING);
  }

  /**
   * Constrains a value to the specified bounds.
   *
   * @param value The value to constrain.
   * @param min The lower bound.
   * @param max The upper bound.
   * @return The constrained value {@code Math.max(min, Math.min(value, max))}.
   */
  @UnstableApi
  public static int constrainValue(int value, int min, int max) {
    return max(min, min(value, max));
  }

  /**
   * Constrains a value to the specified bounds.
   *
   * @param value The value to constrain.
   * @param min The lower bound.
   * @param max The upper bound.
   * @return The constrained value {@code Math.max(min, Math.min(value, max))}.
   */
  @UnstableApi
  public static long constrainValue(long value, long min, long max) {
    return max(min, min(value, max));
  }

  /**
   * Constrains a value to the specified bounds.
   *
   * @param value The value to constrain.
   * @param min The lower bound.
   * @param max The upper bound.
   * @return The constrained value {@code Math.max(min, Math.min(value, max))}.
   */
  @UnstableApi
  public static float constrainValue(float value, float min, float max) {
    return max(min, min(value, max));
  }

  /**
   * Constrains a value to the specified bounds.
   *
   * @param value The value to constrain.
   * @param min The lower bound.
   * @param max The upper bound.
   * @return The constrained value {@code Math.max(min, Math.min(value, max))}.
   */
  @UnstableApi
  public static double constrainValue(double value, double min, double max) {
    return max(min, min(value, max));
  }

  /**
   * Returns the sum of two arguments, or a third argument if the result overflows.
   *
   * @param x The first value.
   * @param y The second value.
   * @param overflowResult The return value if {@code x + y} overflows.
   * @return {@code x + y}, or {@code overflowResult} if the result overflows.
   */
  @UnstableApi
  public static long addWithOverflowDefault(long x, long y, long overflowResult) {
    long result = LongMath.saturatedAdd(x, y);
    return (result == Long.MIN_VALUE && x + y != Long.MIN_VALUE)
            || (result == Long.MAX_VALUE && x + y != Long.MAX_VALUE)
        ? overflowResult
        : result;
  }

  /**
   * Returns the difference between two arguments, or a third argument if the result overflows.
   *
   * @param x The first value.
   * @param y The second value.
   * @param overflowResult The return value if {@code x - y} overflows.
   * @return {@code x - y}, or {@code overflowResult} if the result overflows.
   */
  @UnstableApi
  public static long subtractWithOverflowDefault(long x, long y, long overflowResult) {
    long result = LongMath.saturatedSubtract(x, y);
    return (result == Long.MIN_VALUE && x - y != Long.MIN_VALUE)
            || (result == Long.MAX_VALUE && x - y != Long.MAX_VALUE)
        ? overflowResult
        : result;
  }

  /**
   * Returns the integer percentage of {@code numerator} divided by {@code denominator}. This uses
   * integer arithmetic (round down).
   *
   * <p>The result is cast from {@code long} to {@code int} following the rules of {@link
   * Ints#saturatedCast(long)}.
   */
  @UnstableApi
  public static int percentInt(long numerator, long denominator) {
    long numeratorTimes100 = LongMath.saturatedMultiply(numerator, 100);
    long result =
        numeratorTimes100 != Long.MAX_VALUE && numeratorTimes100 != Long.MIN_VALUE
            ? numeratorTimes100 / denominator
            : (numerator / (denominator / 100));
    return Ints.saturatedCast(result);
  }

  /**
   * Returns the floating point percentage of {@code numerator} divided by {@code denominator}. Note
   * that this may return {@link Float#POSITIVE_INFINITY}, {@link Float#NEGATIVE_INFINITY} or {@link
   * Float#NaN} if the denominator is zero.
   */
  @UnstableApi
  public static float percentFloat(long numerator, long denominator) {
    if (denominator != 0 && numerator == denominator) {
      return 100f;
    }
    return ((float) numerator / denominator) * 100;
  }

  /**
   * Returns the index of the first occurrence of {@code value} in {@code array}, or {@link
   * C#INDEX_UNSET} if {@code value} is not contained in {@code array}.
   *
   * @param array The array to search.
   * @param value The value to search for.
   * @return The index of the first occurrence of value in {@code array}, or {@link C#INDEX_UNSET}
   *     if {@code value} is not contained in {@code array}.
   */
  @UnstableApi
  public static int linearSearch(int[] array, int value) {
    for (int i = 0; i < array.length; i++) {
      if (array[i] == value) {
        return i;
      }
    }
    return C.INDEX_UNSET;
  }

  /**
   * Returns the index of the first occurrence of {@code value} in {@code array}, or {@link
   * C#INDEX_UNSET} if {@code value} is not contained in {@code array}.
   *
   * @param array The array to search.
   * @param value The value to search for.
   * @return The index of the first occurrence of value in {@code array}, or {@link C#INDEX_UNSET}
   *     if {@code value} is not contained in {@code array}.
   */
  @UnstableApi
  public static int linearSearch(long[] array, long value) {
    for (int i = 0; i < array.length; i++) {
      if (array[i] == value) {
        return i;
      }
    }
    return C.INDEX_UNSET;
  }

  /**
   * Returns the index of the largest element in {@code array} that is less than (or optionally
   * equal to) a specified {@code value}.
   *
   * <p>The search is performed using a binary search algorithm, so the array must be sorted. If the
   * array contains multiple elements equal to {@code value} and {@code inclusive} is true, the
   * index of the first one will be returned.
   *
   * @param array The array to search.
   * @param value The value being searched for.
   * @param inclusive If the value is present in the array, whether to return the corresponding
   *     index. If false then the returned index corresponds to the largest element strictly less
   *     than the value.
   * @param stayInBounds If true, then 0 will be returned in the case that the value is smaller than
   *     the smallest element in the array. If false then -1 will be returned.
   * @return The index of the largest element in {@code array} that is less than (or optionally
   *     equal to) {@code value}.
   */
  @UnstableApi
  public static int binarySearchFloor(
      int[] array, int value, boolean inclusive, boolean stayInBounds) {
    int index = Arrays.binarySearch(array, value);
    if (index < 0) {
      index = -(index + 2);
    } else {
      while (--index >= 0 && array[index] == value) {}
      if (inclusive) {
        index++;
      }
    }
    return stayInBounds ? max(0, index) : index;
  }

  /**
   * Returns the index of the largest element in {@code array} that is less than (or optionally
   * equal to) a specified {@code value}.
   *
   * <p>The search is performed using a binary search algorithm, so the array must be sorted. If the
   * array contains multiple elements equal to {@code value} and {@code inclusive} is true, the
   * index of the first one will be returned.
   *
   * @param array The array to search.
   * @param value The value being searched for.
   * @param inclusive If the value is present in the array, whether to return the corresponding
   *     index. If false then the returned index corresponds to the largest element strictly less
   *     than the value.
   * @param stayInBounds If true, then 0 will be returned in the case that the value is smaller than
   *     the smallest element in the array. If false then -1 will be returned.
   * @return The index of the largest element in {@code array} that is less than (or optionally
   *     equal to) {@code value}.
   */
  @UnstableApi
  public static int binarySearchFloor(
      long[] array, long value, boolean inclusive, boolean stayInBounds) {
    int index = Arrays.binarySearch(array, value);
    if (index < 0) {
      index = -(index + 2);
    } else {
      while (--index >= 0 && array[index] == value) {}
      if (inclusive) {
        index++;
      }
    }
    return stayInBounds ? max(0, index) : index;
  }

  /**
   * Returns the index of the largest element in {@code list} that is less than (or optionally equal
   * to) a specified {@code value}.
   *
   * <p>The search is performed using a binary search algorithm, so the list must be sorted. If the
   * list contains multiple elements equal to {@code value} and {@code inclusive} is true, the index
   * of the first one will be returned.
   *
   * @param <T> The type of values being searched.
   * @param list The list to search.
   * @param value The value being searched for.
   * @param inclusive If the value is present in the list, whether to return the corresponding
   *     index. If false then the returned index corresponds to the largest element strictly less
   *     than the value.
   * @param stayInBounds If true, then 0 will be returned in the case that the value is smaller than
   *     the smallest element in the list. If false then -1 will be returned.
   * @return The index of the largest element in {@code list} that is less than (or optionally equal
   *     to) {@code value}.
   */
  @UnstableApi
  public static <T extends Comparable<? super T>> int binarySearchFloor(
      List<? extends Comparable<? super T>> list,
      T value,
      boolean inclusive,
      boolean stayInBounds) {
    int index = Collections.binarySearch(list, value);
    if (index < 0) {
      index = -(index + 2);
    } else {
      while (--index >= 0 && list.get(index).compareTo(value) == 0) {}
      if (inclusive) {
        index++;
      }
    }
    return stayInBounds ? max(0, index) : index;
  }

  /**
   * Returns the index of the largest element in {@code longArray} that is less than (or optionally
   * equal to) a specified {@code value}.
   *
   * <p>The search is performed using a binary search algorithm, so the array must be sorted. If the
   * array contains multiple elements equal to {@code value} and {@code inclusive} is true, the
   * index of the first one will be returned.
   *
   * @param longArray The array to search.
   * @param value The value being searched for.
   * @param inclusive If the value is present in the array, whether to return the corresponding
   *     index. If false then the returned index corresponds to the largest element strictly less
   *     than the value.
   * @param stayInBounds If true, then 0 will be returned in the case that the value is smaller than
   *     the smallest element in the array. If false then -1 will be returned.
   * @return The index of the largest element in {@code array} that is less than (or optionally
   *     equal to) {@code value}.
   */
  @UnstableApi
  public static int binarySearchFloor(
      LongArray longArray, long value, boolean inclusive, boolean stayInBounds) {
    int lowIndex = 0;
    int highIndex = longArray.size() - 1;

    while (lowIndex <= highIndex) {
      int midIndex = (lowIndex + highIndex) >>> 1;
      if (longArray.get(midIndex) < value) {
        lowIndex = midIndex + 1;
      } else {
        highIndex = midIndex - 1;
      }
    }

    if (inclusive && highIndex + 1 < longArray.size() && longArray.get(highIndex + 1) == value) {
      highIndex++;
    } else if (stayInBounds && highIndex == -1) {
      highIndex = 0;
    }

    return highIndex;
  }

  /**
   * Returns the index of the smallest element in {@code array} that is greater than (or optionally
   * equal to) a specified {@code value}.
   *
   * <p>The search is performed using a binary search algorithm, so the array must be sorted. If the
   * array contains multiple elements equal to {@code value} and {@code inclusive} is true, the
   * index of the last one will be returned.
   *
   * @param array The array to search.
   * @param value The value being searched for.
   * @param inclusive If the value is present in the array, whether to return the corresponding
   *     index. If false then the returned index corresponds to the smallest element strictly
   *     greater than the value.
   * @param stayInBounds If true, then {@code (a.length - 1)} will be returned in the case that the
   *     value is greater than the largest element in the array. If false then {@code a.length} will
   *     be returned.
   * @return The index of the smallest element in {@code array} that is greater than (or optionally
   *     equal to) {@code value}.
   */
  @UnstableApi
  public static int binarySearchCeil(
      int[] array, int value, boolean inclusive, boolean stayInBounds) {
    int index = Arrays.binarySearch(array, value);
    if (index < 0) {
      index = ~index;
    } else {
      while (++index < array.length && array[index] == value) {}
      if (inclusive) {
        index--;
      }
    }
    return stayInBounds ? min(array.length - 1, index) : index;
  }

  /**
   * Returns the index of the smallest element in {@code array} that is greater than (or optionally
   * equal to) a specified {@code value}.
   *
   * <p>The search is performed using a binary search algorithm, so the array must be sorted. If the
   * array contains multiple elements equal to {@code value} and {@code inclusive} is true, the
   * index of the last one will be returned.
   *
   * @param array The array to search.
   * @param value The value being searched for.
   * @param inclusive If the value is present in the array, whether to return the corresponding
   *     index. If false then the returned index corresponds to the smallest element strictly
   *     greater than the value.
   * @param stayInBounds If true, then {@code (a.length - 1)} will be returned in the case that the
   *     value is greater than the largest element in the array. If false then {@code a.length} will
   *     be returned.
   * @return The index of the smallest element in {@code array} that is greater than (or optionally
   *     equal to) {@code value}.
   */
  @UnstableApi
  public static int binarySearchCeil(
      long[] array, long value, boolean inclusive, boolean stayInBounds) {
    int index = Arrays.binarySearch(array, value);
    if (index < 0) {
      index = ~index;
    } else {
      while (++index < array.length && array[index] == value) {}
      if (inclusive) {
        index--;
      }
    }
    return stayInBounds ? min(array.length - 1, index) : index;
  }

  /**
   * Returns the index of the smallest element in {@code list} that is greater than (or optionally
   * equal to) a specified value.
   *
   * <p>The search is performed using a binary search algorithm, so the list must be sorted. If the
   * list contains multiple elements equal to {@code value} and {@code inclusive} is true, the index
   * of the last one will be returned.
   *
   * @param <T> The type of values being searched.
   * @param list The list to search.
   * @param value The value being searched for.
   * @param inclusive If the value is present in the list, whether to return the corresponding
   *     index. If false then the returned index corresponds to the smallest element strictly
   *     greater than the value.
   * @param stayInBounds If true, then {@code (list.size() - 1)} will be returned in the case that
   *     the value is greater than the largest element in the list. If false then {@code
   *     list.size()} will be returned.
   * @return The index of the smallest element in {@code list} that is greater than (or optionally
   *     equal to) {@code value}.
   */
  @UnstableApi
  public static <T extends Comparable<? super T>> int binarySearchCeil(
      List<? extends Comparable<? super T>> list,
      T value,
      boolean inclusive,
      boolean stayInBounds) {
    int index = Collections.binarySearch(list, value);
    if (index < 0) {
      index = ~index;
    } else {
      int listSize = list.size();
      while (++index < listSize && list.get(index).compareTo(value) == 0) {}
      if (inclusive) {
        index--;
      }
    }
    return stayInBounds ? min(list.size() - 1, index) : index;
  }

  /** Returns whether {@code values} is sorted in ascending order. */
  @UnstableApi
  public static boolean isSorted(long[] values) {
    for (int i = 0; i < values.length - 1; i++) {
      if (values[i] > values[i + 1]) {
        return false;
      }
    }
    return true;
  }

  /**
   * @deprecated Use {@link Long#compare(long, long)}.
   */
  @UnstableApi
  @Deprecated
  @InlineMe(replacement = "Long.compare(left, right)")
  public static int compareLong(long left, long right) {
    return Long.compare(left, right);
  }

  /**
   * Returns the minimum value in the given {@link SparseLongArray}.
   *
   * @param sparseLongArray The {@link SparseLongArray}.
   * @return The minimum value.
   * @throws NoSuchElementException If the array is empty.
   */
  @UnstableApi
  public static long minValue(SparseLongArray sparseLongArray) {
    if (sparseLongArray.size() == 0) {
      throw new NoSuchElementException();
    }
    long min = Long.MAX_VALUE;
    for (int i = 0; i < sparseLongArray.size(); i++) {
      min = min(min, sparseLongArray.valueAt(i));
    }
    return min;
  }

  /**
   * Returns the maximum value in the given {@link SparseLongArray}.
   *
   * @param sparseLongArray The {@link SparseLongArray}.
   * @return The maximum value.
   * @throws NoSuchElementException If the array is empty.
   */
  @UnstableApi
  public static long maxValue(SparseLongArray sparseLongArray) {
    if (sparseLongArray.size() == 0) {
      throw new NoSuchElementException();
    }
    long max = Long.MIN_VALUE;
    for (int i = 0; i < sparseLongArray.size(); i++) {
      max = max(max, sparseLongArray.valueAt(i));
    }
    return max;
  }

  /**
   * Converts a time in nanoseconds to the corresponding time in milliseconds, preserving {@link
   * C#TIME_UNSET} and {@link C#TIME_END_OF_SOURCE} values.
   *
   * @param timeNs The time in nanoseconds.
   * @return The corresponding time in milliseconds.
   */
  @UnstableApi
  public static long nsToMs(long timeNs) {
    return (timeNs == C.TIME_UNSET || timeNs == C.TIME_END_OF_SOURCE)
        ? timeNs
        : (timeNs / 1_000_000);
  }

  /**
   * Converts a time in microseconds to the corresponding time in milliseconds, preserving {@link
   * C#TIME_UNSET} and {@link C#TIME_END_OF_SOURCE} values.
   *
   * @param timeUs The time in microseconds.
   * @return The corresponding time in milliseconds.
   */
  @UnstableApi
  public static long usToMs(long timeUs) {
    return (timeUs == C.TIME_UNSET || timeUs == C.TIME_END_OF_SOURCE) ? timeUs : (timeUs / 1000);
  }

  /**
   * Converts a time in milliseconds to the corresponding time in microseconds, preserving {@link
   * C#TIME_UNSET} values and {@link C#TIME_END_OF_SOURCE} values, and saturating at {@link
   * Long#MIN_VALUE} or {@link Long#MAX_VALUE} if the conversion would overflow.
   *
   * @param timeMs The time in milliseconds.
   * @return The corresponding time in microseconds.
   */
  @UnstableApi
  public static long msToUs(long timeMs) {
    return (timeMs == C.TIME_UNSET || timeMs == C.TIME_END_OF_SOURCE)
        ? timeMs
        : LongMath.saturatedMultiply(timeMs, 1000);
  }

  /**
   * Returns the total duration (in microseconds) of {@code sampleCount} samples of equal duration
   * at {@code sampleRate}.
   *
   * <p>If {@code sampleRate} is less than {@link C#MICROS_PER_SECOND}, the duration produced by
   * this method can be reversed to the original sample count using {@link
   * #durationUsToSampleCount(long, int)}.
   *
   * @param sampleCount The number of samples.
   * @param sampleRate The sample rate, in samples per second.
   * @return The total duration, in microseconds, of {@code sampleCount} samples.
   */
  @UnstableApi
  @Pure
  public static long sampleCountToDurationUs(long sampleCount, int sampleRate) {
    return scaleLargeValue(sampleCount, C.MICROS_PER_SECOND, sampleRate, RoundingMode.DOWN);
  }

  /**
   * Returns the number of samples required to represent {@code durationUs} of media at {@code
   * sampleRate}, assuming all samples are equal duration except the last one which may be shorter.
   *
   * <p>The result of this method <b>cannot</b> be generally reversed to the original duration with
   * {@link #sampleCountToDurationUs(long, int)}, due to information lost when rounding to a whole
   * number of samples.
   *
   * @param durationUs The duration in microseconds.
   * @param sampleRate The sample rate in samples per second.
   * @return The number of samples required to represent {@code durationUs}.
   */
  @UnstableApi
  public static long durationUsToSampleCount(long durationUs, int sampleRate) {
    return scaleLargeValue(durationUs, sampleRate, C.MICROS_PER_SECOND, RoundingMode.UP);
  }

  /**
   * Parses an xs:duration attribute value, returning the parsed duration in milliseconds.
   *
   * <p>Plain decimal numbers without a {@code P} prefix are interpreted as hours. Sub-millisecond
   * precision is truncated toward zero, and values overflowing a signed 64-bit {@code long}
   * saturate at {@link Long#MAX_VALUE} or {@link Long#MIN_VALUE}.
   *
   * @param value The attribute value to decode.
   * @return The parsed duration in milliseconds.
   * @throws NumberFormatException If {@code value} cannot be parsed.
   */
  @UnstableApi
  public static long parseXsDuration(String value) {
    Matcher matcher = XS_DURATION_PATTERN.matcher(value);
    if (matcher.matches()) {
      long sign = matcher.start(1) != -1 ? -1 : 1;
      // Durations containing years and months aren't completely defined. We assume there are
      // 30.4368 days in a month, and 365.242 days in a year.
      long durationMs =
          parseDurationGroupMs(value, matcher, /* group= */ 2, sign * 31_556_908_000L);
      durationMs =
          LongMath.saturatedAdd(
              durationMs,
              parseDurationGroupMs(value, matcher, /* group= */ 3, sign * 2_629_739_000L));
      durationMs =
          LongMath.saturatedAdd(
              durationMs, parseDurationGroupMs(value, matcher, /* group= */ 4, sign * 86_400_000L));
      durationMs =
          LongMath.saturatedAdd(
              durationMs, parseDurationGroupMs(value, matcher, /* group= */ 5, sign * 3_600_000L));
      durationMs =
          LongMath.saturatedAdd(
              durationMs, parseDurationGroupMs(value, matcher, /* group= */ 6, sign * 60_000L));
      durationMs =
          LongMath.saturatedAdd(
              durationMs, parseDurationGroupMs(value, matcher, /* group= */ 7, sign * 1_000L));
      return durationMs;
    }
    int start = 0;
    int end = value.length();
    while (start < end && value.charAt(start) <= ' ') {
      start++;
    }
    while (end > start && value.charAt(end - 1) <= ' ') {
      end--;
    }
    if (start == end) {
      throw new NumberFormatException(value);
    }
    long signedHourMs = 3_600_000L;
    char firstChar = value.charAt(start);
    if (firstChar == '-') {
      signedHourMs = -3_600_000L;
      start++;
    } else if (firstChar == '+') {
      start++;
    }
    return parseDecimalDurationMs(value, start, end, signedHourMs);
  }

  private static long parseDurationGroupMs(
      String value, Matcher matcher, int group, long signedUnitMs) {
    int start = matcher.start(group);
    return start == -1 ? 0 : parseDecimalDurationMs(value, start, matcher.end(group), signedUnitMs);
  }

  private static long parseDecimalDurationMs(String value, int start, int end, long signedUnitMs) {
    long wholeUnits = 0;
    int dotIndex = -1;
    boolean hasDigits = false;
    for (int i = start; i < end; i++) {
      char c = value.charAt(i);
      if (c == '.') {
        if (dotIndex != -1) {
          throw new NumberFormatException(value);
        }
        dotIndex = i;
      } else if (c >= '0' && c <= '9') {
        hasDigits = true;
        if (dotIndex == -1) {
          wholeUnits = LongMath.saturatedAdd(LongMath.saturatedMultiply(wholeUnits, 10), c - '0');
        }
      } else {
        throw new NumberFormatException(value);
      }
    }
    if (!hasDigits) {
      throw new NumberFormatException(value);
    }
    long fractionalMs = 0;
    if (dotIndex != -1) {
      // Evaluate right-to-left: repeated / 10 preserves exact truncation toward zero because
      // (digit * signedUnitMs) is an integer with the same sign as fractionalMs, and cannot
      // overflow since |signedUnitMs| <= 31_556_908_000L.
      for (int i = end - 1; i > dotIndex; i--) {
        fractionalMs = ((value.charAt(i) - '0') * signedUnitMs + fractionalMs) / 10;
      }
    }
    return LongMath.saturatedAdd(
        LongMath.saturatedMultiply(wholeUnits, signedUnitMs), fractionalMs);
  }

  /**
   * Parses an xs:dateTime attribute value, returning the parsed timestamp in milliseconds since the
   * epoch.
   *
   * <p>The parsing implemented here is deliberately more tolerant than the <a
   * href="https://www.w3.org/TR/xmlschema-2/#dateTime">XML spec</a> allows, as this method is also
   * used to parse ISO 8601 and RFC 3339 date-time strings.
   *
   * @param value The attribute value to decode.
   * @return The parsed timestamp in milliseconds since the epoch.
   * @throws ParserException if an error occurs parsing the dateTime attribute value.
   */
  // incompatible types in argument.
  // dereference of possibly-null reference matcher.group(9)
  @SuppressWarnings({"nullness:argument", "nullness:dereference.of.nullable"})
  @UnstableApi
  public static long parseXsDateTime(String value) throws ParserException {
    Matcher matcher = XS_DATE_TIME_PATTERN.matcher(value);
    if (!matcher.matches()) {
      throw ParserException.createForMalformedContainer(
          "Invalid date/time format: " + value, /* cause= */ null);
    }

    int timezoneShift;
    if (matcher.group(9) == null) {
      // No time zone specified.
      timezoneShift = 0;
    } else if (matcher.group(9).equalsIgnoreCase("Z")) {
      timezoneShift = 0;
    } else {
      timezoneShift = Integer.parseInt(matcher.group(12)) * 60;
      String timezoneOffsetMinutes = matcher.group(13);
      if (timezoneOffsetMinutes != null) {
        timezoneShift += Integer.parseInt(timezoneOffsetMinutes);
      }
      if ("-".equals(matcher.group(11))) {
        timezoneShift *= -1;
      }
    }

    Calendar dateTime = new GregorianCalendar(TimeZone.getTimeZone("GMT"));

    dateTime.clear();
    // Note: The month value is 0-based, hence the -1 on group(2)
    dateTime.set(
        Integer.parseInt(matcher.group(1)),
        Integer.parseInt(matcher.group(2)) - 1,
        Integer.parseInt(matcher.group(3)),
        Integer.parseInt(matcher.group(4)),
        Integer.parseInt(matcher.group(5)),
        Integer.parseInt(matcher.group(6)));
    if (!TextUtils.isEmpty(matcher.group(8))) {
      final BigDecimal bd = new BigDecimal("0." + matcher.group(8));
      // we care only for milliseconds, so movePointRight(3)
      dateTime.set(Calendar.MILLISECOND, bd.movePointRight(3).intValue());
    }

    long time = dateTime.getTimeInMillis();
    if (timezoneShift != 0) {
      time -= timezoneShift * 60000L;
    }

    return time;
  }

  /**
   * Scales a large value by a multiplier and a divisor.
   *
   * <p>The order of operations in this implementation is designed to minimize the probability of
   * overflow. The implementation tries to stay in integer arithmetic as long as possible, but falls
   * through to floating-point arithmetic if the values can't be combined without overflowing signed
   * 64-bit longs.
   *
   * <p>If the mathematical result would overflow or underflow a 64-bit long, the result will be
   * either {@link Long#MAX_VALUE} or {@link Long#MIN_VALUE}, respectively.
   *
   * @param value The value to scale.
   * @param multiplier The multiplier.
   * @param divisor The divisor.
   * @param roundingMode The rounding mode to use if the result of the division is not an integer.
   * @return The scaled value.
   */
  @UnstableApi
  public static long scaleLargeValue(
      long value, long multiplier, long divisor, RoundingMode roundingMode) {
    if (value == 0 || multiplier == 0) {
      return 0;
    }
    if (divisor >= multiplier && (divisor % multiplier) == 0) {
      long divisionFactor = LongMath.divide(divisor, multiplier, RoundingMode.UNNECESSARY);
      return LongMath.divide(value, divisionFactor, roundingMode);
    } else if (divisor < multiplier && (multiplier % divisor) == 0) {
      long multiplicationFactor = LongMath.divide(multiplier, divisor, RoundingMode.UNNECESSARY);
      return LongMath.saturatedMultiply(value, multiplicationFactor);
    } else if (divisor >= value && (divisor % value) == 0) {
      long divisionFactor = LongMath.divide(divisor, value, RoundingMode.UNNECESSARY);
      return LongMath.divide(multiplier, divisionFactor, roundingMode);
    } else if (divisor < value && (value % divisor) == 0) {
      long multiplicationFactor = LongMath.divide(value, divisor, RoundingMode.UNNECESSARY);
      return LongMath.saturatedMultiply(multiplier, multiplicationFactor);
    } else {
      return scaleLargeValueFallback(value, multiplier, divisor, roundingMode);
    }
  }

  /**
   * Applies {@link #scaleLargeValue(long, long, long, RoundingMode)} to a list of unscaled values.
   *
   * @param values The values to scale.
   * @param multiplier The multiplier.
   * @param divisor The divisor.
   * @param roundingMode The rounding mode to use if the result of the division is not an integer.
   * @return The scaled values.
   */
  @UnstableApi
  public static long[] scaleLargeValues(
      List<Long> values, long multiplier, long divisor, RoundingMode roundingMode) {
    long[] result = new long[values.size()];
    if (multiplier == 0) {
      // Array is initialized with all zeroes by default.
      return result;
    }
    if (divisor >= multiplier && (divisor % multiplier) == 0) {
      long divisionFactor = LongMath.divide(divisor, multiplier, RoundingMode.UNNECESSARY);
      for (int i = 0; i < result.length; i++) {
        result[i] = LongMath.divide(values.get(i), divisionFactor, roundingMode);
      }
      return result;
    } else if (divisor < multiplier && (multiplier % divisor) == 0) {
      long multiplicationFactor = LongMath.divide(multiplier, divisor, RoundingMode.UNNECESSARY);
      for (int i = 0; i < result.length; i++) {
        result[i] = LongMath.saturatedMultiply(values.get(i), multiplicationFactor);
      }
      return result;
    } else {
      for (int i = 0; i < result.length; i++) {
        long value = values.get(i);
        if (value == 0) {
          // Array is initialized with all zeroes by default.
          continue;
        }
        if (divisor >= value && (divisor % value) == 0) {
          long divisionFactor = LongMath.divide(divisor, value, RoundingMode.UNNECESSARY);
          result[i] = LongMath.divide(multiplier, divisionFactor, roundingMode);
        } else if (divisor < value && (value % divisor) == 0) {
          long multiplicationFactor = LongMath.divide(value, divisor, RoundingMode.UNNECESSARY);
          result[i] = LongMath.saturatedMultiply(multiplier, multiplicationFactor);
        } else {
          result[i] = scaleLargeValueFallback(value, multiplier, divisor, roundingMode);
        }
      }
      return result;
    }
  }

  /**
   * Applies {@link #scaleLargeValue(long, long, long, RoundingMode)} to an array of unscaled
   * values.
   *
   * @param values The values to scale.
   * @param multiplier The multiplier.
   * @param divisor The divisor.
   * @param roundingMode The rounding mode to use if the result of the division is not an integer.
   */
  @UnstableApi
  public static void scaleLargeValuesInPlace(
      long[] values, long multiplier, long divisor, RoundingMode roundingMode) {
    if (multiplier == 0) {
      Arrays.fill(values, 0);
      return;
    }
    if (divisor >= multiplier && (divisor % multiplier) == 0) {
      long divisionFactor = LongMath.divide(divisor, multiplier, RoundingMode.UNNECESSARY);
      for (int i = 0; i < values.length; i++) {
        values[i] = LongMath.divide(values[i], divisionFactor, roundingMode);
      }
    } else if (divisor < multiplier && (multiplier % divisor) == 0) {
      long multiplicationFactor = LongMath.divide(multiplier, divisor, RoundingMode.UNNECESSARY);
      for (int i = 0; i < values.length; i++) {
        values[i] = LongMath.saturatedMultiply(values[i], multiplicationFactor);
      }
    } else {
      for (int i = 0; i < values.length; i++) {
        if (values[i] == 0) {
          continue;
        }
        if (divisor >= values[i] && (divisor % values[i]) == 0) {
          long divisionFactor = LongMath.divide(divisor, values[i], RoundingMode.UNNECESSARY);
          values[i] = LongMath.divide(multiplier, divisionFactor, roundingMode);
        } else if (divisor < values[i] && (values[i] % divisor) == 0) {
          long multiplicationFactor = LongMath.divide(values[i], divisor, RoundingMode.UNNECESSARY);
          values[i] = LongMath.saturatedMultiply(multiplier, multiplicationFactor);
        } else {
          values[i] = scaleLargeValueFallback(values[i], multiplier, divisor, roundingMode);
        }
      }
    }
  }

  /**
   * Scales a large value by a multiplier and a divisor.
   *
   * <p>If naively multiplying {@code value} and {@code multiplier} will overflow a 64-bit long,
   * this implementation uses {@link LongMath#gcd(long, long)} to try and simplify the fraction
   * before computing the result. If simplifying is not possible (or the simplified result will
   * still result in an overflow) then the implementation falls back to floating-point arithmetic.
   *
   * <p>If the mathematical result would overflow or underflow a 64-bit long, the result will be
   * either {@link Long#MAX_VALUE} or {@link Long#MIN_VALUE}, respectively.
   *
   * <p>This implementation should be used after simpler simplifying efforts have failed (such as
   * checking if {@code value} or {@code multiplier} are exact multiples of {@code divisor}).
   */
  private static long scaleLargeValueFallback(
      long value, long multiplier, long divisor, RoundingMode roundingMode) {
    long numerator = LongMath.saturatedMultiply(value, multiplier);
    if (numerator != Long.MAX_VALUE && numerator != Long.MIN_VALUE) {
      return LongMath.divide(numerator, divisor, roundingMode);
    } else {
      // Directly multiplying value and multiplier will overflow a long, so we try and cancel
      // with GCD and try directly multiplying again below. If that still overflows we fall
      // through to floating point arithmetic.
      long gcdOfMultiplierAndDivisor = LongMath.gcd(Math.abs(multiplier), Math.abs(divisor));
      long simplifiedMultiplier =
          LongMath.divide(multiplier, gcdOfMultiplierAndDivisor, RoundingMode.UNNECESSARY);
      long simplifiedDivisor =
          LongMath.divide(divisor, gcdOfMultiplierAndDivisor, RoundingMode.UNNECESSARY);
      long gcdOfValueAndSimplifiedDivisor =
          LongMath.gcd(Math.abs(value), Math.abs(simplifiedDivisor));
      long simplifiedValue =
          LongMath.divide(value, gcdOfValueAndSimplifiedDivisor, RoundingMode.UNNECESSARY);
      simplifiedDivisor =
          LongMath.divide(
              simplifiedDivisor, gcdOfValueAndSimplifiedDivisor, RoundingMode.UNNECESSARY);
      long simplifiedNumerator = LongMath.saturatedMultiply(simplifiedValue, simplifiedMultiplier);
      if (simplifiedNumerator != Long.MAX_VALUE && simplifiedNumerator != Long.MIN_VALUE) {
        return LongMath.divide(simplifiedNumerator, simplifiedDivisor, roundingMode);
      } else {
        double multiplicationFactor = (double) simplifiedMultiplier / simplifiedDivisor;
        double result = simplifiedValue * multiplicationFactor;
        // Clamp values that are too large to be represented by 64-bit signed long. If we don't
        // explicitly clamp then DoubleMath.roundToLong will throw ArithmeticException. Note that
        // (double) Long.MAX_VALUE rounds up to 2^63, which is itself out of range for long.
        if (result >= Long.MAX_VALUE) {
          return Long.MAX_VALUE;
        } else if (result < Long.MIN_VALUE) {
          return Long.MIN_VALUE;
        } else {
          return DoubleMath.roundToLong(result, roundingMode);
        }
      }
    }
  }

  /**
   * Scales a large timestamp.
   *
   * <p>Equivalent to {@link #scaleLargeValue(long, long, long, RoundingMode)} with {@link
   * RoundingMode#DOWN}.
   *
   * @param timestamp The timestamp to scale.
   * @param multiplier The multiplier.
   * @param divisor The divisor.
   * @return The scaled timestamp.
   */
  // TODO: b/372204124 - Consider switching this (and impls below) to HALF_UP rounding to reduce
  //   round-trip errors when switching between time bases with different resolutions.
  @UnstableApi
  public static long scaleLargeTimestamp(long timestamp, long multiplier, long divisor) {
    return scaleLargeValue(timestamp, multiplier, divisor, RoundingMode.DOWN);
  }

  /**
   * Applies {@link #scaleLargeTimestamp(long, long, long)} to a list of unscaled timestamps.
   *
   * @param timestamps The timestamps to scale.
   * @param multiplier The multiplier.
   * @param divisor The divisor.
   * @return The scaled timestamps.
   */
  @UnstableApi
  public static long[] scaleLargeTimestamps(List<Long> timestamps, long multiplier, long divisor) {
    return scaleLargeValues(timestamps, multiplier, divisor, RoundingMode.DOWN);
  }

  /**
   * Applies {@link #scaleLargeTimestamp(long, long, long)} to an array of unscaled timestamps.
   *
   * @param timestamps The timestamps to scale.
   * @param multiplier The multiplier.
   * @param divisor The divisor.
   */
  @UnstableApi
  public static void scaleLargeTimestampsInPlace(long[] timestamps, long multiplier, long divisor) {
    scaleLargeValuesInPlace(timestamps, multiplier, divisor, RoundingMode.DOWN);
  }

  /**
   * Returns the duration of media that will elapse in {@code playoutDuration}.
   *
   * @param playoutDuration The duration to scale.
   * @param speed The factor by which playback is sped up.
   * @return The scaled duration, in the same units as {@code playoutDuration}.
   */
  @UnstableApi
  public static long getMediaDurationForPlayoutDuration(long playoutDuration, float speed) {
    if (speed == 1f) {
      return playoutDuration;
    }
    return Math.round((double) playoutDuration * speed);
  }

  /**
   * Returns the playout duration of {@code mediaDuration} of media.
   *
   * @param mediaDuration The duration to scale.
   * @param speed The factor by which playback is sped up.
   * @return The scaled duration, in the same units as {@code mediaDuration}.
   */
  @UnstableApi
  public static long getPlayoutDurationForMediaDuration(long mediaDuration, float speed) {
    if (speed == 1f) {
      return mediaDuration;
    }
    return Math.round((double) mediaDuration / speed);
  }

  /**
   * Calculates the playout duration in microseconds until {@code positionUs} reaches {@code
   * targetPositionUs} at {@code playbackSpeed}, rounded up to the nearest millisecond.
   *
   * <p>Rounding up to whole milliseconds avoids {@code ExoPlayerImplInternal} truncating
   * sub-millisecond durations to {@code 0 ms} (or waking up slightly before {@code
   * targetPositionUs}) when converting microseconds to {@link Handler} message delays via {@link
   * #usToMs(long)}.
   *
   * @param positionUs The current position, in microseconds.
   * @param targetPositionUs The target position to reach, in microseconds.
   * @param playbackSpeed The playback speed factor (must be greater than zero).
   * @return The playout duration in microseconds, or {@code 0} if {@code positionUs >=
   *     targetPositionUs}.
   */
  @UnstableApi
  public static long calculateDurationToProgressUs(
      long positionUs,
      long targetPositionUs,
      @FloatRange(from = 0, fromInclusive = false) float playbackSpeed) {
    checkArgument(playbackSpeed > 0);
    if (positionUs >= targetPositionUs) {
      return 0;
    }
    long playoutDurationUs =
        getPlayoutDurationForMediaDuration(targetPositionUs - positionUs, playbackSpeed);
    long playoutDurationMs = max(1L, ceilDivide(playoutDurationUs, 1_000L));
    return msToUs(playoutDurationMs);
  }

  /**
   * Returns the integer equal to the big-endian concatenation of the characters in {@code string}
   * as bytes. The string must be no more than four characters long.
   *
   * @param string A string no more than four characters long.
   */
  @UnstableApi
  public static int getIntegerCodeForString(String string) {
    int length = string.length();
    checkArgument(length <= 4);
    int result = 0;
    for (int i = 0; i < length; i++) {
      result <<= 8;
      result |= string.charAt(i);
    }
    return result;
  }

  /**
   * Converts an integer to a long by unsigned conversion.
   *
   * <p>This method is equivalent to {@link Integer#toUnsignedLong(int)} for API 26+.
   */
  @UnstableApi
  public static long toUnsignedLong(int x) {
    // x is implicitly casted to a long before the bit operation is executed but this does not
    // impact the method correctness.
    return x & 0xFFFFFFFFL;
  }

  /**
   * Converts a long to an int, checking that the long value fits within the range of an unsigned
   * 32-bit integer.
   *
   * @param x The long value to convert.
   * @return The integer result.
   * @throws IllegalStateException if {@code x} is greater than the maximum value of an unsigned
   *     32-bit integer (2^32 - 1).
   */
  @UnstableApi
  public static int toUnsignedInt(long x) {
    long unsignedIntMaxValue = 4_294_967_295L;
    checkState(x <= unsignedIntMaxValue);
    return (int) x;
  }

  /**
   * Returns the long that is composed of the bits of the 2 specified integers.
   *
   * @param mostSignificantBits The 32 most significant bits of the long to return.
   * @param leastSignificantBits The 32 least significant bits of the long to return.
   * @return a long where its 32 most significant bits are {@code mostSignificantBits} bits and its
   *     32 least significant bits are {@code leastSignificantBits}.
   */
  @UnstableApi
  public static long toLong(int mostSignificantBits, int leastSignificantBits) {
    return (toUnsignedLong(mostSignificantBits) << 32) | toUnsignedLong(leastSignificantBits);
  }

  /**
   * Reads an unsigned variable-length <a href="https://en.wikipedia.org/wiki/LEB128">LEB128</a>
   * value of at most {@code maxBytes} bytes into a {@code long}.
   *
   * @param readUnsignedByte A supplier returning the next unsigned byte value (in {@code [0, 255]}
   *     or with the relevant low 8 bits), throwing if the underlying source has no more bytes.
   * @param maxBytes The maximum number of encoded bytes to read, between 1 and 9 inclusive (at most
   *     63 bits of unsigned data fit in a non-negative {@code long}).
   * @return The decoded non-negative {@code long} value.
   * @throws IllegalArgumentException If {@code maxBytes} is outside {@code [1, 9]}.
   * @throws IllegalStateException If the LEB128 sequence has not terminated after {@code maxBytes}
   *     bytes.
   */
  @RestrictTo(LIBRARY_GROUP)
  public static long readUnsignedLeb128(
      IntSupplier readUnsignedByte, @IntRange(from = 1, to = 9) int maxBytes) {
    checkArgument(maxBytes >= 1 && maxBytes <= 9);
    long value = 0;
    for (int i = 0; i < maxBytes; i++) {
      int currentByte = readUnsignedByte.getAsInt();
      value |= (currentByte & 0x7FL) << (i * 7);
      if ((currentByte & 0x80) == 0) {
        return value;
      }
    }
    throw new IllegalStateException(
        "Unterminated LEB128 sequence exceeding " + maxBytes + " bytes.");
  }

  /**
   * Returns a byte array containing values parsed from the hex string provided.
   *
   * @param hexString The hex string to convert to bytes.
   * @return A byte array containing values parsed from the hex string provided.
   */
  @UnstableApi
  public static byte[] getBytesFromHexString(String hexString) {
    return BaseEncoding.base16().ignoreCase().decode(hexString);
  }

  /**
   * Returns a string containing a lower-case hex representation of the bytes provided.
   *
   * @param bytes The byte data to convert to hex.
   * @return A String containing the hex representation of {@code bytes}.
   */
  @UnstableApi
  public static String toHexString(byte[] bytes) {
    return toHexString(bytes, 0, bytes.length);
  }

  /**
   * Returns a string containing a lower-case hex representation of the bytes provided.
   *
   * @param bytes The byte data to convert to hex.
   * @param offset The offset into data to read from.
   * @param length The number of bytes to read from data.
   * @return A String containing the hex representation of {@code bytes} (considering {@code offset}
   *     and {@code length}).
   */
  @UnstableApi
  public static String toHexString(byte[] bytes, int offset, int length) {
    return BaseEncoding.base16().lowerCase().encode(bytes, offset, length);
  }

  @UnstableApi
  public static String toFourccString(int fourcc) {
    return new String(Ints.toByteArray(fourcc), US_ASCII);
  }

  /**
   * Returns a user agent string based on the given application name and the library version.
   *
   * @param context A valid context of the calling application.
   * @param applicationName String that will be prefix'ed to the generated user agent.
   * @return A user agent string generated using the applicationName and the library version.
   */
  public static String getUserAgent(Context context, String applicationName) {
    String versionName;
    try {
      String packageName = context.getPackageName();
      PackageInfo info = context.getPackageManager().getPackageInfo(packageName, 0);
      versionName = info.versionName;
    } catch (NameNotFoundException e) {
      versionName = "?";
    }
    return applicationName
        + "/"
        + versionName
        + " (Linux;Android "
        + Build.VERSION.RELEASE
        + ") "
        + MediaLibraryInfo.VERSION_SLASHY;
  }

  /** Returns the number of codec strings in {@code codecs} whose type matches {@code trackType}. */
  @UnstableApi
  public static int getCodecCountOfType(@Nullable String codecs, @C.TrackType int trackType) {
    String[] codecArray = splitCodecs(codecs);
    int count = 0;
    for (String codec : codecArray) {
      if (trackType == MimeTypes.getTrackTypeOfCodec(codec)) {
        count++;
      }
    }
    return count;
  }

  /**
   * Returns a copy of {@code codecs} without the codecs whose track type doesn't match {@code
   * trackType}.
   *
   * @param codecs A codec sequence string, as defined in RFC 6381.
   * @param trackType The {@link C.TrackType track type}.
   * @return A copy of {@code codecs} without the codecs whose track type doesn't match {@code
   *     trackType}. If this ends up empty, or {@code codecs} is null, returns null.
   */
  @UnstableApi
  public static @Nullable String getCodecsOfType(
      @Nullable String codecs, @C.TrackType int trackType) {
    String[] codecArray = splitCodecs(codecs);
    if (codecArray.length == 0) {
      return null;
    }
    StringBuilder builder = new StringBuilder();
    for (String codec : codecArray) {
      if (trackType == MimeTypes.getTrackTypeOfCodec(codec)) {
        if (builder.length() > 0) {
          builder.append(",");
        }
        builder.append(codec);
      }
    }
    return builder.length() > 0 ? builder.toString() : null;
  }

  /**
   * Returns the {@link ColorInfo} for specific Dolby Vision codecs and profiles.
   *
   * <p>This method only supports providing {@link ColorInfo} for the following Dolby Vision codecs
   * and profiles:
   *
   * <ul>
   *   <li>Dolby Vision profiles 5, 10.0, and 20.0
   *   <li>Dolby Vision profiles 8.1 and 8.4 when providing supplemental profile values
   * </ul>
   *
   * @param codecs A codec sequence string, as defined in RFC 6381.
   * @param supplementalCodecs An optional RFC 6381 codecs string for supplemental codecs.
   * @param supplementalProfiles Optional supplemental profile info.
   * @return The {@link ColorInfo} for specific Dolby Vision codecs and profiles and otherwise null.
   */
  @UnstableApi
  public static @Nullable ColorInfo getColorInfoForDolbyVision(
      @Nullable String codecs,
      @Nullable String supplementalCodecs,
      @Nullable String supplementalProfiles) {
    if (codecs == null) {
      return null;
    }

    @C.ColorSpace int colorSpace = Format.NO_VALUE;
    @C.ColorRange int colorRange = Format.NO_VALUE;
    @C.ColorTransfer int colorTransfer = Format.NO_VALUE;

    if (!MimeTypes.isDolbyVisionCodec(codecs, supplementalCodecs)) {
      return null;
    }

    if (codecs.startsWith("dvhe") || codecs.startsWith("dvh1") || codecs.startsWith("dav1")) {
      // profiles 5, 10.0 and 20.0
      colorSpace = C.COLOR_SPACE_BT2020;
      colorTransfer = C.COLOR_TRANSFER_ST2084;
      colorRange = C.COLOR_RANGE_FULL;
    } else if (supplementalProfiles != null) {
      if (supplementalProfiles.equals("db1p")) {
        // BL signal cross-compatibility ID = 1 (e.g profile 8.1)
        colorSpace = C.COLOR_SPACE_BT2020;
        colorTransfer = C.COLOR_TRANSFER_ST2084;
        colorRange = C.COLOR_RANGE_LIMITED;
      } else if (supplementalProfiles.startsWith("db4")) { // db4g or db4h
        // BL signal cross-compatibility ID = 4 (e.g profile 8.4)
        colorSpace = C.COLOR_SPACE_BT2020;
        colorTransfer = C.COLOR_TRANSFER_HLG;
        colorRange = C.COLOR_RANGE_LIMITED;
      }
    }

    if (colorSpace == Format.NO_VALUE) {
      return null;
    }

    return new ColorInfo.Builder()
        .setColorSpace(colorSpace)
        .setColorRange(colorRange)
        .setColorTransfer(colorTransfer)
        .build();
  }

  /**
   * Returns a copy of {@code codecs} without the codecs whose track type matches {@code trackType}.
   *
   * @param codecs A codec sequence string, as defined in RFC 6381.
   * @param trackType The {@link C.TrackType track type}.
   * @return A copy of {@code codecs} without the codecs whose track type matches {@code trackType}.
   *     If this ends up empty, or {@code codecs} is null, returns null.
   */
  @UnstableApi
  public static @Nullable String getCodecsWithoutType(
      @Nullable String codecs, @C.TrackType int trackType) {
    String[] codecArray = splitCodecs(codecs);
    if (codecArray.length == 0) {
      return null;
    }
    StringBuilder builder = new StringBuilder();
    for (String codec : codecArray) {
      if (trackType != MimeTypes.getTrackTypeOfCodec(codec)) {
        if (builder.length() > 0) {
          builder.append(",");
        }
        builder.append(codec);
      }
    }
    return builder.length() > 0 ? builder.toString() : null;
  }

  /**
   * Returns the {@link C.VideoCodecFlags} corresponding to the provided MIME type.
   *
   * @throws IllegalArgumentException If {@code mimeType} is not a recognized video codec.
   */
  @UnstableApi
  public static @C.VideoCodecFlags int getVideoCodecFlagForMime(String mimeType) {
    switch (Ascii.toLowerCase(mimeType)) {
      case MimeTypes.VIDEO_H264:
        return C.VIDEO_CODEC_FLAG_H264;
      case MimeTypes.VIDEO_H265:
        return C.VIDEO_CODEC_FLAG_H265;
      case MimeTypes.VIDEO_AV1:
        return C.VIDEO_CODEC_FLAG_AV1;
      default:
        throw new IllegalArgumentException("Unsupported video codec MIME type: " + mimeType);
    }
  }

  /**
   * Splits a codecs sequence string, as defined in RFC 6381, into individual codec strings.
   *
   * @param codecs A codec sequence string, as defined in RFC 6381.
   * @return The split codecs, or an array of length zero if the input was empty or null.
   */
  @UnstableApi
  public static String[] splitCodecs(@Nullable String codecs) {
    if (TextUtils.isEmpty(codecs)) {
      return new String[0];
    }
    return split(codecs.trim(), "(\\s*,\\s*)");
  }

  /**
   * Gets a PCM {@link Format} with the specified parameters.
   *
   * @param pcmEncoding The {@link C.PcmEncoding}.
   * @param channels The number of channels, or {@link Format#NO_VALUE} if unknown.
   * @param sampleRate The sample rate in Hz, or {@link Format#NO_VALUE} if unknown.
   * @return The PCM format.
   */
  @UnstableApi
  public static Format getPcmFormat(@C.PcmEncoding int pcmEncoding, int channels, int sampleRate) {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(channels)
        .setSampleRate(sampleRate)
        .setPcmEncoding(pcmEncoding)
        .build();
  }

  /** Gets a PCM {@link Format} based on the {@link AudioProcessor.AudioFormat}. */
  @UnstableApi
  public static Format getPcmFormat(AudioProcessor.AudioFormat audioFormat) {
    return getPcmFormat(audioFormat.encoding, audioFormat.channelCount, audioFormat.sampleRate);
  }

  /**
   * Converts a sample bit depth to a corresponding little-endian integer PCM encoding constant.
   *
   * @param bitDepth The bit depth. Supported values are 8, 16, 24 and 32.
   * @return The corresponding encoding. One of {@link C#ENCODING_PCM_8BIT}, {@link
   *     C#ENCODING_PCM_16BIT}, {@link C#ENCODING_PCM_24BIT} and {@link C#ENCODING_PCM_32BIT}. If
   *     the bit depth is unsupported then {@link C#ENCODING_INVALID} is returned.
   */
  @UnstableApi
  public static @C.PcmEncoding int getPcmEncoding(int bitDepth) {
    return getPcmEncoding(bitDepth, LITTLE_ENDIAN);
  }

  /**
   * Converts a sample bit depth and byte order to a corresponding integer PCM encoding constant.
   *
   * @param bitDepth The bit depth. Supported values are 8, 16, 24 and 32.
   * @param byteOrder The byte order.
   * @return The corresponding integer PCM encoding. If the bit depth is unsupported then {@link
   *     C#ENCODING_INVALID} is returned.
   */
  @UnstableApi
  public static @C.PcmEncoding int getPcmEncoding(int bitDepth, ByteOrder byteOrder) {
    switch (bitDepth) {
      case 8:
        // Byte order has no effect for single-byte encodings.
        return C.ENCODING_PCM_8BIT;
      case 16:
        return byteOrder.equals(LITTLE_ENDIAN)
            ? C.ENCODING_PCM_16BIT
            : C.ENCODING_PCM_16BIT_BIG_ENDIAN;
      case 24:
        return byteOrder.equals(LITTLE_ENDIAN)
            ? C.ENCODING_PCM_24BIT
            : C.ENCODING_PCM_24BIT_BIG_ENDIAN;
      case 32:
        return byteOrder.equals(LITTLE_ENDIAN)
            ? C.ENCODING_PCM_32BIT
            : C.ENCODING_PCM_32BIT_BIG_ENDIAN;
      default:
        return C.ENCODING_INVALID;
    }
  }

  /**
   * Converts a sample bit depth to a corresponding little-endian float PCM encoding constant.
   *
   * @param bitDepth The bit depth. Supported values are 32 and 64.
   * @return The corresponding float PCM encoding. If the bit depth is unsupported then {@link
   *     C#ENCODING_INVALID} is returned.
   */
  @UnstableApi
  public static @C.PcmEncoding int getFloatPcmEncoding(int bitDepth) {
    return getFloatPcmEncoding(bitDepth, LITTLE_ENDIAN);
  }

  /**
   * Converts a sample bit depth and byte order to a corresponding float PCM encoding constant.
   *
   * @param bitDepth The bit depth. Supported values are 32 and 64.
   * @param byteOrder The byte order.
   * @return The corresponding float PCM encoding. If the bit depth is unsupported then {@link
   *     C#ENCODING_INVALID} is returned.
   */
  @UnstableApi
  public static @C.PcmEncoding int getFloatPcmEncoding(int bitDepth, ByteOrder byteOrder) {
    switch (bitDepth) {
      case 32:
        return byteOrder.equals(LITTLE_ENDIAN)
            ? C.ENCODING_PCM_FLOAT
            : C.ENCODING_PCM_FLOAT_BIG_ENDIAN;
      case 64:
        return byteOrder.equals(LITTLE_ENDIAN)
            ? C.ENCODING_PCM_DOUBLE
            : C.ENCODING_PCM_DOUBLE_BIG_ENDIAN;
      default:
        return C.ENCODING_INVALID;
    }
  }

  /**
   * Returns a user-readable string representation of the given {@link C.Encoding}.
   *
   * <p>This method is intended for testing and debugging purposes only. The returned string format
   * is not guaranteed to be stable.
   *
   * @param encoding The {@link C.Encoding} value.
   * @return A string representation of the encoding.
   */
  @UnstableApi
  public static String getEncodingString(@C.Encoding int encoding) {
    switch (encoding) {
      case C.ENCODING_AAC_ELD:
        return "aac-eld";
      case C.ENCODING_AAC_ER_BSAC:
        return "aac-er-bsac";
      case C.ENCODING_AAC_HE_V1:
        return "aac-he-v1";
      case C.ENCODING_AAC_HE_V2:
        return "aac-he-v2";
      case C.ENCODING_AAC_LC:
        return "aac-lc";
      case C.ENCODING_AAC_XHE:
        return "aac-xhe";
      case C.ENCODING_AC3:
        return "ac3";
      case C.ENCODING_AC4:
        return "ac4";
      case C.ENCODING_DOLBY_TRUEHD:
        return "truehd";
      case C.ENCODING_DTS:
        return "dts";
      case C.ENCODING_DTS_HD:
        return "dts-hd";
      case C.ENCODING_DTS_UHD_P2:
        return "dts-uhd-p2";
      case C.ENCODING_DSD:
        return "dsd";
      case C.ENCODING_E_AC3:
        return "eac3";
      case C.ENCODING_E_AC3_JOC:
        return "eac3-joc";
      case C.ENCODING_MP3:
        return "mp3";
      case C.ENCODING_OPUS:
        return "opus";
      case C.ENCODING_PCM_8BIT:
        return "pcm-8";
      case C.ENCODING_PCM_16BIT:
        return "pcm-16";
      case C.ENCODING_PCM_16BIT_BIG_ENDIAN:
        return "pcm-16be";
      case C.ENCODING_PCM_24BIT:
        return "pcm-24";
      case C.ENCODING_PCM_24BIT_BIG_ENDIAN:
        return "pcm-24be";
      case C.ENCODING_PCM_32BIT:
        return "pcm-32";
      case C.ENCODING_PCM_32BIT_BIG_ENDIAN:
        return "pcm-32be";
      case C.ENCODING_PCM_DOUBLE:
        return "pcm-double";
      case C.ENCODING_PCM_DOUBLE_BIG_ENDIAN:
        return "pcm-double-be";
      case C.ENCODING_PCM_FLOAT:
        return "pcm-float";
      case C.ENCODING_PCM_FLOAT_BIG_ENDIAN:
        return "pcm-float-be";
      case C.ENCODING_INVALID:
        return "invalid";
      case Format.NO_VALUE:
        return "unset";
      default:
        return "unknown(" + encoding + ")";
    }
  }

  /**
   * Returns whether {@code encoding} is one of the linear PCM encodings.
   *
   * @param encoding The encoding of the audio data.
   * @return Whether the encoding is one of the PCM encodings.
   */
  @UnstableApi
  public static boolean isEncodingLinearPcm(@C.Encoding int encoding) {
    return encoding == C.ENCODING_PCM_8BIT
        || encoding == C.ENCODING_PCM_16BIT
        || encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_24BIT
        || encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_32BIT
        || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_FLOAT
        || encoding == C.ENCODING_PCM_FLOAT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_DOUBLE
        || encoding == C.ENCODING_PCM_DOUBLE_BIG_ENDIAN;
  }

  /**
   * Returns whether {@code encoding} is high resolution (&gt; 16-bit) PCM.
   *
   * @param encoding The encoding of the audio data.
   * @return Whether the encoding is high resolution PCM.
   */
  @UnstableApi
  public static boolean isEncodingHighResolutionPcm(@C.PcmEncoding int encoding) {
    return encoding == C.ENCODING_PCM_24BIT
        || encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_32BIT
        || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_FLOAT
        || encoding == C.ENCODING_PCM_FLOAT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_DOUBLE
        || encoding == C.ENCODING_PCM_DOUBLE_BIG_ENDIAN;
  }

  /** Returns whether {@code encoding} is a floating-point PCM encoding. */
  @UnstableApi
  public static boolean isFloatPcmEncoding(@C.PcmEncoding int encoding) {
    return encoding == C.ENCODING_PCM_FLOAT
        || encoding == C.ENCODING_PCM_FLOAT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_DOUBLE
        || encoding == C.ENCODING_PCM_DOUBLE_BIG_ENDIAN;
  }

  /** Returns whether {@code encoding} is a big-endian PCM encoding. */
  @UnstableApi
  public static boolean isPcmEncodingBigEndian(@C.PcmEncoding int encoding) {
    return encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_FLOAT_BIG_ENDIAN
        || encoding == C.ENCODING_PCM_DOUBLE_BIG_ENDIAN;
  }

  /**
   * Returns the audio track channel configuration for the given {@link Format}, or {@link
   * AudioFormat#CHANNEL_INVALID} if output is not possible.
   *
   * @param format The {@link Format} of the input audio.
   * @return The channel configuration or {@link AudioFormat#CHANNEL_INVALID} if output is not
   *     possible.
   */
  @UnstableApi
  public static int getAudioTrackChannelConfig(Format format) {
    if (format.channelMask != Format.NO_VALUE) {
      return format.channelMask;
    }
    return getAudioTrackChannelConfig(format.channelCount);
  }

  /**
   * Returns the audio track channel configuration for the given channel count, or {@link
   * AudioFormat#CHANNEL_INVALID} if output is not possible.
   *
   * @param channelCount The number of channels in the input audio.
   * @return The channel configuration or {@link AudioFormat#CHANNEL_INVALID} if output is not
   *     possible.
   */
  @SuppressLint("InlinedApi") // Inlined AudioFormat constants.
  @UnstableApi
  public static int getAudioTrackChannelConfig(int channelCount) {
    switch (channelCount) {
      case 1:
        return AudioFormat.CHANNEL_OUT_MONO;
      case 2:
        return AudioFormat.CHANNEL_OUT_STEREO;
      case 3:
        return AudioFormat.CHANNEL_OUT_STEREO | AudioFormat.CHANNEL_OUT_FRONT_CENTER;
      case 4:
        return AudioFormat.CHANNEL_OUT_QUAD;
      case 5:
        return AudioFormat.CHANNEL_OUT_QUAD | AudioFormat.CHANNEL_OUT_FRONT_CENTER;
      case 6:
        return AudioFormat.CHANNEL_OUT_5POINT1;
      case 7:
        return AudioFormat.CHANNEL_OUT_5POINT1 | AudioFormat.CHANNEL_OUT_BACK_CENTER;
      case 8:
        return AudioFormat.CHANNEL_OUT_7POINT1_SURROUND;
      case 10:
        if (Build.VERSION.SDK_INT >= 32) {
          return AudioFormat.CHANNEL_OUT_5POINT1POINT4;
        } else {
          // Before API 32, height channel masks are not available. For those 10-channel streams
          // supported on the audio output devices (e.g. DTS:X P2), we use 7.1-surround instead.
          return AudioFormat.CHANNEL_OUT_7POINT1_SURROUND;
        }
      case 12:
        return AudioFormat.CHANNEL_OUT_7POINT1POINT4;
      case 13:
        if (Build.VERSION.SDK_INT >= 32) {
          // TODO(b/238402306): Replace with the public AudioFormat.CHANNEL_OUT_13POINT0 constant
          // once it is released.
          return AudioFormat.CHANNEL_OUT_FRONT_LEFT
              | AudioFormat.CHANNEL_OUT_FRONT_CENTER
              | AudioFormat.CHANNEL_OUT_FRONT_RIGHT
              | AudioFormat.CHANNEL_OUT_SIDE_LEFT
              | AudioFormat.CHANNEL_OUT_SIDE_RIGHT
              | AudioFormat.CHANNEL_OUT_TOP_FRONT_LEFT
              | AudioFormat.CHANNEL_OUT_TOP_FRONT_CENTER
              | AudioFormat.CHANNEL_OUT_TOP_FRONT_RIGHT
              | AudioFormat.CHANNEL_OUT_TOP_BACK_LEFT
              | AudioFormat.CHANNEL_OUT_TOP_BACK_RIGHT
              | AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_LEFT
              | AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_CENTER
              | AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_RIGHT;
        } else {
          return AudioFormat.CHANNEL_INVALID;
        }
      case 14:
        if (Build.VERSION.SDK_INT >= 32) {
          return AudioFormat.CHANNEL_OUT_9POINT1POINT4;
        } else {
          return AudioFormat.CHANNEL_INVALID;
        }
      case 16:
        if (Build.VERSION.SDK_INT >= 32) {
          return AudioFormat.CHANNEL_OUT_9POINT1POINT6;
        } else {
          return AudioFormat.CHANNEL_INVALID;
        }
      case 24:
        if (Build.VERSION.SDK_INT >= 32) {
          return AudioFormat.CHANNEL_OUT_7POINT1POINT4
              | AudioFormat.CHANNEL_OUT_FRONT_LEFT_OF_CENTER
              | AudioFormat.CHANNEL_OUT_FRONT_RIGHT_OF_CENTER
              | AudioFormat.CHANNEL_OUT_BACK_CENTER
              | AudioFormat.CHANNEL_OUT_TOP_CENTER
              | AudioFormat.CHANNEL_OUT_TOP_FRONT_CENTER
              | AudioFormat.CHANNEL_OUT_TOP_BACK_CENTER
              | AudioFormat.CHANNEL_OUT_TOP_SIDE_LEFT
              | AudioFormat.CHANNEL_OUT_TOP_SIDE_RIGHT
              | AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_LEFT
              | AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_RIGHT
              | AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_CENTER
              | AudioFormat.CHANNEL_OUT_LOW_FREQUENCY_2;
        } else {
          return AudioFormat.CHANNEL_INVALID;
        }
      default:
        return AudioFormat.CHANNEL_INVALID;
    }
  }

  /** Creates {@link AudioFormat} with given sampleRate, channelConfig, and encoding. */
  @UnstableApi
  public static AudioFormat getAudioFormat(int sampleRate, int channelConfig, int encoding) {
    return new AudioFormat.Builder()
        .setSampleRate(sampleRate)
        .setChannelMask(channelConfig)
        .setEncoding(encoding)
        .build();
  }

  /**
   * Retrieves the API Level that {@link AudioFormat} introduced an encoding.
   *
   * <p>Method returns {@link Integer#MAX_VALUE} if the encoding is unknown.
   *
   * @param encoding for which to get the API level.
   */
  @UnstableApi
  public static int getApiLevelThatAudioFormatIntroducedAudioEncoding(int encoding) {
    switch (encoding) {
      case C.ENCODING_PCM_16BIT:
      case C.ENCODING_PCM_8BIT:
        return 3;
      case C.ENCODING_PCM_FLOAT:
      case C.ENCODING_AC3:
      case C.ENCODING_E_AC3:
        return 21;
      case C.ENCODING_DTS:
      case C.ENCODING_DTS_HD:
        return 23;
      case C.ENCODING_DOLBY_TRUEHD:
        return 25;
      case C.ENCODING_MP3:
      case C.ENCODING_AAC_LC:
      case C.ENCODING_AAC_HE_V1:
      case C.ENCODING_AAC_HE_V2:
      case C.ENCODING_AAC_ELD:
      case C.ENCODING_AAC_XHE:
      case C.ENCODING_AC4:
      case C.ENCODING_E_AC3_JOC:
        return 28;
      case C.ENCODING_OPUS:
        return 30;
      case C.ENCODING_PCM_24BIT:
      case C.ENCODING_PCM_32BIT:
        return 31;
      case C.ENCODING_DTS_UHD_P2:
      case C.ENCODING_DSD:
        return 34;
      default:
        return Integer.MAX_VALUE;
    }
  }

  /**
   * Returns the frame size for audio with {@code channelCount} channels in the specified encoding.
   *
   * @param pcmEncoding The encoding of the audio data.
   * @param channelCount The channel count.
   * @return The size of one audio frame in bytes.
   */
  @UnstableApi
  @Pure
  public static int getPcmFrameSize(@C.PcmEncoding int pcmEncoding, int channelCount) {
    return getByteDepth(pcmEncoding) * channelCount;
  }

  /**
   * Returns the byte depth for audio with the specified encoding.
   *
   * @param pcmEncoding The encoding of the audio data.
   * @return The byte depth of the audio.
   */
  @UnstableApi
  public static int getByteDepth(@C.PcmEncoding int pcmEncoding) {
    switch (pcmEncoding) {
      case C.ENCODING_PCM_8BIT:
        return 1;
      case C.ENCODING_PCM_16BIT:
      case C.ENCODING_PCM_16BIT_BIG_ENDIAN:
        return 2;
      case C.ENCODING_PCM_24BIT:
      case C.ENCODING_PCM_24BIT_BIG_ENDIAN:
        return 3;
      case C.ENCODING_PCM_32BIT:
      case C.ENCODING_PCM_32BIT_BIG_ENDIAN:
      case C.ENCODING_PCM_FLOAT:
      case C.ENCODING_PCM_FLOAT_BIG_ENDIAN:
        return 4;
      case C.ENCODING_PCM_DOUBLE:
      case C.ENCODING_PCM_DOUBLE_BIG_ENDIAN:
        return 8;
      case C.ENCODING_INVALID:
      case Format.NO_VALUE:
      default:
        throw new IllegalArgumentException();
    }
  }

  /** Returns the {@link C.AudioUsage} corresponding to the specified {@link C.StreamType}. */
  @UnstableApi
  public static @C.AudioUsage int getAudioUsageForStreamType(@C.StreamType int streamType) {
    switch (streamType) {
      case C.STREAM_TYPE_ALARM:
        return C.USAGE_ALARM;
      case C.STREAM_TYPE_DTMF:
        return C.USAGE_VOICE_COMMUNICATION_SIGNALLING;
      case C.STREAM_TYPE_NOTIFICATION:
        return C.USAGE_NOTIFICATION;
      case C.STREAM_TYPE_RING:
        return C.USAGE_NOTIFICATION_RINGTONE;
      case C.STREAM_TYPE_SYSTEM:
        return C.USAGE_ASSISTANCE_SONIFICATION;
      case C.STREAM_TYPE_VOICE_CALL:
        return C.USAGE_VOICE_COMMUNICATION;
      case C.STREAM_TYPE_ACCESSIBILITY:
        return C.USAGE_ASSISTANCE_ACCESSIBILITY;
      case C.STREAM_TYPE_MUSIC:
      default:
        return C.USAGE_MEDIA;
    }
  }

  /**
   * @deprecated This method is no longer used by the media3 library, it does not work well and
   *     should be avoided. There is no direct replacement.
   */
  @UnstableApi
  @Deprecated
  public static @C.AudioContentType int getAudioContentTypeForStreamType(
      @C.StreamType int streamType) {
    switch (streamType) {
      case C.STREAM_TYPE_ALARM:
      case C.STREAM_TYPE_DTMF:
      case C.STREAM_TYPE_NOTIFICATION:
      case C.STREAM_TYPE_RING:
      case C.STREAM_TYPE_SYSTEM:
        return C.AUDIO_CONTENT_TYPE_SONIFICATION;
      case C.STREAM_TYPE_VOICE_CALL:
      case C.STREAM_TYPE_ACCESSIBILITY:
        return C.AUDIO_CONTENT_TYPE_SPEECH;
      case C.STREAM_TYPE_MUSIC:
      default:
        return C.AUDIO_CONTENT_TYPE_MUSIC;
    }
  }

  /**
   * @deprecated Use {@link AudioAttributes#getStreamType()} instead.
   */
  @Deprecated
  @UnstableApi
  public static @C.StreamType int getStreamTypeForAudioUsage(@C.AudioUsage int usage) {
    switch (usage) {
      case C.USAGE_MEDIA:
      case C.USAGE_GAME:
      case C.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE:
        return C.STREAM_TYPE_MUSIC;
      case C.USAGE_ASSISTANCE_SONIFICATION:
        return C.STREAM_TYPE_SYSTEM;
      case C.USAGE_VOICE_COMMUNICATION:
        return C.STREAM_TYPE_VOICE_CALL;
      case C.USAGE_VOICE_COMMUNICATION_SIGNALLING:
        return C.STREAM_TYPE_DTMF;
      case C.USAGE_ALARM:
        return C.STREAM_TYPE_ALARM;
      case C.USAGE_NOTIFICATION_RINGTONE:
        return C.STREAM_TYPE_RING;
      case C.USAGE_NOTIFICATION:
      case C.USAGE_NOTIFICATION_COMMUNICATION_REQUEST:
      case C.USAGE_NOTIFICATION_COMMUNICATION_INSTANT:
      case C.USAGE_NOTIFICATION_COMMUNICATION_DELAYED:
      case C.USAGE_NOTIFICATION_EVENT:
        return C.STREAM_TYPE_NOTIFICATION;
      case C.USAGE_ASSISTANCE_ACCESSIBILITY:
        return C.STREAM_TYPE_ACCESSIBILITY;
      case C.USAGE_ASSISTANT:
      case C.USAGE_UNKNOWN:
      default:
        return C.STREAM_TYPE_DEFAULT;
    }
  }

  /**
   * Returns a newly generated audio session identifier, or {@link C#AUDIO_SESSION_ID_UNSET} if
   * failed to generate an identifier and in which case audio playback may fail.
   *
   * @see AudioManager#generateAudioSessionId()
   */
  @UnstableApi
  public static int generateAudioSessionId(Context context) {
    int audioSessionId = AudioManagerCompat.getAudioManager(context).generateAudioSessionId();
    return audioSessionId != AudioManager.ERROR ? audioSessionId : C.AUDIO_SESSION_ID_UNSET;
  }

  /**
   * @deprecated Use {@link #generateAudioSessionId(Context)} instead.
   */
  @UnstableApi
  @Deprecated
  @InlineMe(
      replacement = "Util.generateAudioSessionId(context)",
      imports = "androidx.media3.common.util.Util")
  public static int generateAudioSessionIdV21(Context context) {
    return generateAudioSessionId(context);
  }

  /**
   * Derives a DRM {@link UUID} from {@code drmScheme}.
   *
   * @param drmScheme A UUID string, or {@code "widevine"}, {@code "playready"} or {@code
   *     "clearkey"}.
   * @return The derived {@link UUID}, or {@code null} if one could not be derived.
   */
  public static @Nullable UUID getDrmUuid(String drmScheme) {
    switch (Ascii.toLowerCase(drmScheme)) {
      case "widevine":
        return C.WIDEVINE_UUID;
      case "playready":
        return C.PLAYREADY_UUID;
      case "clearkey":
        return C.CLEARKEY_UUID;
      default:
        try {
          return UUID.fromString(drmScheme);
        } catch (RuntimeException e) {
          return null;
        }
    }
  }

  /**
   * Returns a {@link PlaybackException.ErrorCode} value that corresponds to the provided {@link
   * MediaDrm.ErrorCodes} value. Returns {@link PlaybackException#ERROR_CODE_DRM_SYSTEM_ERROR} if
   * the provided error code isn't recognised.
   */
  @UnstableApi
  public static @PlaybackException.ErrorCode int getErrorCodeForMediaDrmErrorCode(
      int mediaDrmErrorCode) {
    switch (mediaDrmErrorCode) {
      case MediaDrm.ErrorCodes.ERROR_PROVISIONING_CONFIG:
      case MediaDrm.ErrorCodes.ERROR_PROVISIONING_PARSE:
      case MediaDrm.ErrorCodes.ERROR_PROVISIONING_REQUEST_REJECTED:
      case MediaDrm.ErrorCodes.ERROR_PROVISIONING_CERTIFICATE:
      case MediaDrm.ErrorCodes.ERROR_PROVISIONING_RETRY:
        return PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED;
      case MediaDrm.ErrorCodes.ERROR_LICENSE_PARSE:
      case MediaDrm.ErrorCodes.ERROR_LICENSE_RELEASE:
      case MediaDrm.ErrorCodes.ERROR_LICENSE_REQUEST_REJECTED:
      case MediaDrm.ErrorCodes.ERROR_LICENSE_RESTORE:
      case MediaDrm.ErrorCodes.ERROR_LICENSE_STATE:
      case MediaDrm.ErrorCodes.ERROR_CERTIFICATE_MALFORMED:
        return PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED;
      case MediaDrm.ErrorCodes.ERROR_LICENSE_POLICY:
      case MediaDrm.ErrorCodes.ERROR_INSUFFICIENT_OUTPUT_PROTECTION:
      case MediaDrm.ErrorCodes.ERROR_INSUFFICIENT_SECURITY:
      case MediaDrm.ErrorCodes.ERROR_KEY_EXPIRED:
      case MediaDrm.ErrorCodes.ERROR_KEY_NOT_LOADED:
        return PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION;
      case MediaDrm.ErrorCodes.ERROR_INIT_DATA:
      case MediaDrm.ErrorCodes.ERROR_FRAME_TOO_LARGE:
        return PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR;
      default:
        return PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR;
    }
  }

  /**
   * @deprecated Use {@link #inferContentTypeForExtension(String)} when {@code overrideExtension} is
   *     non-empty, and {@link #inferContentType(Uri)} otherwise.
   */
  @UnstableApi
  @Deprecated
  public static @ContentType int inferContentType(Uri uri, @Nullable String overrideExtension) {
    return TextUtils.isEmpty(overrideExtension)
        ? inferContentType(uri)
        : inferContentTypeForExtension(overrideExtension);
  }

  /**
   * Makes a best guess to infer the {@link ContentType} from a {@link Uri}.
   *
   * @param uri The {@link Uri}.
   * @return The content type.
   */
  public static @ContentType int inferContentType(Uri uri) {
    @Nullable String scheme = uri.getScheme();
    if (scheme != null
        && (Ascii.equalsIgnoreCase("rtsp", scheme) || Ascii.equalsIgnoreCase("rtspt", scheme))) {
      return C.CONTENT_TYPE_RTSP;
    }

    @Nullable String lastPathSegment = uri.getLastPathSegment();
    if (lastPathSegment == null) {
      return C.CONTENT_TYPE_OTHER;
    }
    int lastDotIndex = lastPathSegment.lastIndexOf('.');
    if (lastDotIndex >= 0) {
      @C.ContentType
      int contentType = inferContentTypeForExtension(lastPathSegment.substring(lastDotIndex + 1));
      if (contentType != C.CONTENT_TYPE_OTHER) {
        // If contentType is TYPE_SS that indicates the extension is .ism or .isml and shows the ISM
        // URI is missing the "/manifest" suffix, which contains the information used to
        // disambiguate between Smooth Streaming, HLS and DASH below - so we can just return TYPE_SS
        // here without further checks.
        return contentType;
      }
    }

    Matcher ismMatcher = ISM_PATH_PATTERN.matcher(checkNotNull(uri.getPath()));
    if (ismMatcher.matches()) {
      @Nullable String extensions = ismMatcher.group(2);
      if (extensions != null) {
        if (extensions.contains(ISM_DASH_FORMAT_EXTENSION)) {
          return C.CONTENT_TYPE_DASH;
        } else if (extensions.contains(ISM_HLS_FORMAT_EXTENSION)) {
          return C.CONTENT_TYPE_HLS;
        }
      }
      return C.CONTENT_TYPE_SS;
    }

    return C.CONTENT_TYPE_OTHER;
  }

  /**
   * @deprecated Use {@link Uri#parse(String)} and {@link #inferContentType(Uri)} for full file
   *     paths or {@link #inferContentTypeForExtension(String)} for extensions.
   */
  @UnstableApi
  @Deprecated
  public static @ContentType int inferContentType(String fileName) {
    return inferContentType(Uri.parse("file:///" + fileName));
  }

  /**
   * Makes a best guess to infer the {@link ContentType} from a file extension.
   *
   * @param fileExtension The extension of the file (excluding the '.').
   * @return The content type.
   */
  public static @ContentType int inferContentTypeForExtension(String fileExtension) {
    fileExtension = Ascii.toLowerCase(fileExtension);
    switch (fileExtension) {
      case "mpd":
        return C.CONTENT_TYPE_DASH;
      case "m3u8":
        return C.CONTENT_TYPE_HLS;
      case "ism":
      case "isml":
        return C.CONTENT_TYPE_SS;
      default:
        return C.CONTENT_TYPE_OTHER;
    }
  }

  /**
   * Makes a best guess to infer the {@link ContentType} from a {@link Uri} and optional MIME type.
   *
   * @param uri The {@link Uri}.
   * @param mimeType If MIME type, or {@code null}.
   * @return The content type.
   */
  public static @ContentType int inferContentTypeForUriAndMimeType(
      Uri uri, @Nullable String mimeType) {
    if (mimeType == null) {
      return inferContentType(uri);
    }
    switch (mimeType) {
      case MimeTypes.APPLICATION_MPD:
        return C.CONTENT_TYPE_DASH;
      case MimeTypes.APPLICATION_M3U8:
        return C.CONTENT_TYPE_HLS;
      case MimeTypes.APPLICATION_SS:
        return C.CONTENT_TYPE_SS;
      case MimeTypes.APPLICATION_RTSP:
        return C.CONTENT_TYPE_RTSP;
      default:
        return C.CONTENT_TYPE_OTHER;
    }
  }

  /**
   * Returns the MIME type corresponding to the given adaptive {@link ContentType}, or {@code null}
   * if the content type is not adaptive.
   */
  public static @Nullable String getAdaptiveMimeTypeForContentType(@ContentType int contentType) {
    switch (contentType) {
      case C.CONTENT_TYPE_DASH:
        return MimeTypes.APPLICATION_MPD;
      case C.CONTENT_TYPE_HLS:
        return MimeTypes.APPLICATION_M3U8;
      case C.CONTENT_TYPE_SS:
        return MimeTypes.APPLICATION_SS;
      case C.CONTENT_TYPE_RTSP:
      case C.CONTENT_TYPE_OTHER:
      default:
        return null;
    }
  }

  /**
   * If the provided URI is an ISM Presentation URI, returns the URI with "Manifest" appended to its
   * path (i.e., the corresponding default manifest URI). Else returns the provided URI without
   * modification. See [MS-SSTR] v20180912, section 2.2.1.
   *
   * @param uri The original URI.
   * @return The fixed URI.
   */
  @UnstableApi
  public static Uri fixSmoothStreamingIsmManifestUri(Uri uri) {
    @Nullable String path = uri.getPath();
    if (path == null) {
      return uri;
    }
    Matcher ismMatcher = ISM_PATH_PATTERN.matcher(path);
    if (ismMatcher.matches() && ismMatcher.group(1) == null) {
      // Add missing "Manifest" suffix.
      return Uri.withAppendedPath(uri, "Manifest");
    }
    return uri;
  }

  /**
   * Returns the specified millisecond time formatted as a string.
   *
   * @param builder The builder that {@code formatter} will write to.
   * @param formatter The formatter.
   * @param timeMs The time to format as a string, in milliseconds.
   * @return The time formatted as a string.
   */
  @UnstableApi
  public static String getStringForTime(StringBuilder builder, Formatter formatter, long timeMs) {
    if (timeMs == C.TIME_UNSET) {
      timeMs = 0;
    }
    String prefix = timeMs < 0 ? "-" : "";
    timeMs = abs(timeMs);
    long totalSeconds = (timeMs + 500) / 1000;
    long seconds = totalSeconds % 60;
    long minutes = (totalSeconds / 60) % 60;
    long hours = totalSeconds / 3600;
    builder.setLength(0);
    return hours > 0
        ? formatter.format("%s%d:%02d:%02d", prefix, hours, minutes, seconds).toString()
        : formatter.format("%s%02d:%02d", prefix, minutes, seconds).toString();
  }

  /**
   * Returns the specified millisecond time formatted as a string.
   *
   * @param timeMs The time to format as a string, in milliseconds.
   * @return The time formatted as a string.
   */
  @UnstableApi
  public static String getStringForTime(long timeMs) {
    StringBuilder builder = new StringBuilder();
    Formatter formatter = new Formatter(builder, Locale.getDefault());
    return getStringForTime(builder, formatter, timeMs);
  }

  /**
   * Escapes a string so that it's safe for use as a file or directory name on at least FAT32
   * filesystems. FAT32 is the most restrictive of all filesystems still commonly used today.
   *
   * <p>For simplicity, this only handles common characters known to be illegal on FAT32: &lt;,
   * &gt;, :, ", /, \, |, ?, and *. % is also escaped since it is used as the escape character.
   * Escaping is performed in a consistent way so that no collisions occur and {@link
   * #unescapeFileName(String)} can be used to retrieve the original file name.
   *
   * @param fileName File name to be escaped.
   * @return An escaped file name which will be safe for use on at least FAT32 filesystems.
   */
  @UnstableApi
  public static String escapeFileName(String fileName) {
    int length = fileName.length();
    int charactersToEscapeCount = 0;
    for (int i = 0; i < length; i++) {
      if (shouldEscapeCharacter(fileName.charAt(i))) {
        charactersToEscapeCount++;
      }
    }
    if (charactersToEscapeCount == 0) {
      return fileName;
    }

    int i = 0;
    StringBuilder builder = new StringBuilder(length + charactersToEscapeCount * 2);
    while (charactersToEscapeCount > 0) {
      char c = fileName.charAt(i++);
      if (shouldEscapeCharacter(c)) {
        builder.append('%').append(Integer.toHexString(c));
        charactersToEscapeCount--;
      } else {
        builder.append(c);
      }
    }
    if (i < length) {
      builder.append(fileName, i, length);
    }
    return builder.toString();
  }

  private static boolean shouldEscapeCharacter(char c) {
    switch (c) {
      case '<':
      case '>':
      case ':':
      case '"':
      case '/':
      case '\\':
      case '|':
      case '?':
      case '*':
      case '%':
        return true;
      default:
        return false;
    }
  }

  /**
   * Unescapes an escaped file or directory name back to its original value.
   *
   * <p>See {@link #escapeFileName(String)} for more information.
   *
   * @param fileName File name to be unescaped.
   * @return The original value of the file name before it was escaped, or null if the escaped
   *     fileName seems invalid.
   */
  @UnstableApi
  public static @Nullable String unescapeFileName(String fileName) {
    int length = fileName.length();
    int percentCharacterCount = 0;
    for (int i = 0; i < length; i++) {
      if (fileName.charAt(i) == '%') {
        percentCharacterCount++;
      }
    }
    if (percentCharacterCount == 0) {
      return fileName;
    }

    int expectedLength = length - percentCharacterCount * 2;
    StringBuilder builder = new StringBuilder(expectedLength);
    Matcher matcher = ESCAPED_CHARACTER_PATTERN.matcher(fileName);
    int startOfNotEscaped = 0;
    while (percentCharacterCount > 0 && matcher.find()) {
      char unescapedCharacter = (char) Integer.parseInt(checkNotNull(matcher.group(1)), 16);
      builder.append(fileName, startOfNotEscaped, matcher.start()).append(unescapedCharacter);
      startOfNotEscaped = matcher.end();
      percentCharacterCount--;
    }
    if (startOfNotEscaped < length) {
      builder.append(fileName, startOfNotEscaped, length);
    }
    if (builder.length() != expectedLength) {
      return null;
    }
    return builder.toString();
  }

  /** Returns a data URI with the specified MIME type and data. */
  @UnstableApi
  public static Uri getDataUriForString(String mimeType, String data) {
    return Uri.parse(
        "data:" + mimeType + ";base64," + Base64.encodeToString(data.getBytes(), Base64.NO_WRAP));
  }

  /**
   * A hacky method that always throws {@code t} even if {@code t} is a checked exception, and is
   * not declared to be thrown.
   */
  @UnstableApi
  public static void sneakyThrow(Throwable t) {
    sneakyThrowInternal(t);
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> void sneakyThrowInternal(Throwable t) throws T {
    throw (T) t;
  }

  /** Recursively deletes a directory and its content. */
  @UnstableApi
  public static void recursiveDelete(File fileOrDirectory) {
    File[] directoryFiles = fileOrDirectory.listFiles();
    if (directoryFiles != null) {
      for (File child : directoryFiles) {
        recursiveDelete(child);
      }
    }
    fileOrDirectory.delete();
  }

  /** Creates an empty directory in the directory returned by {@link Context#getCacheDir()}. */
  @UnstableApi
  public static File createTempDirectory(Context context, String prefix) throws IOException {
    File tempFile = createTempFile(context, prefix);
    tempFile.delete(); // Delete the temp file.
    tempFile.mkdir(); // Create a directory with the same name.
    return tempFile;
  }

  /** Creates a new empty file in the directory returned by {@link Context#getCacheDir()}. */
  @UnstableApi
  public static File createTempFile(Context context, String prefix) throws IOException {
    return File.createTempFile(prefix, null, checkNotNull(context.getCacheDir()));
  }

  /**
   * Returns the result of updating a CRC-32 with the specified bytes in a "most significant bit
   * first" order.
   *
   * @param bytes Array containing the bytes to update the crc value with.
   * @param start The index to the first byte in the byte range to update the crc with.
   * @param end The index after the last byte in the byte range to update the crc with.
   * @param initialValue The initial value for the crc calculation.
   * @return The result of updating the initial value with the specified bytes.
   */
  @UnstableApi
  public static int crc32(byte[] bytes, int start, int end, int initialValue) {
    for (int i = start; i < end; i++) {
      initialValue =
          (initialValue << 8)
              ^ CRC32_BYTES_MSBF[((initialValue >>> 24) ^ (bytes[i] & 0xFF)) & 0xFF];
    }
    return initialValue;
  }

  /**
   * Returns the result of updating a CRC-32 with the specified bytes in a "most significant bit
   * first" order.
   *
   * <p>The buffer's position and limit are not modified.
   *
   * @param buffer Buffer containing the bytes to update the crc value with.
   * @param start The index of the first byte in the byte range to update the crc with.
   * @param end The index after the last byte in the byte range to update the crc with.
   * @param initialValue The initial value for the crc calculation.
   * @return The result of updating the initial value with the specified bytes.
   */
  @UnstableApi
  public static int crc32(ByteBuffer buffer, int start, int end, int initialValue) {
    if (buffer.hasArray() && start >= 0 && end <= buffer.limit()) {
      int arrayOffset = buffer.arrayOffset();
      return crc32(buffer.array(), arrayOffset + start, arrayOffset + end, initialValue);
    }
    for (int i = start; i < end; i++) {
      initialValue =
          (initialValue << 8)
              ^ CRC32_BYTES_MSBF[((initialValue >>> 24) ^ (buffer.get(i) & 0xFF)) & 0xFF];
    }
    return initialValue;
  }

  /**
   * Returns the result of updating a CRC-16 with the specified bytes in a "most significant bit
   * first" order.
   *
   * @param bytes Array containing the bytes to update the crc value with.
   * @param start The start index (inclusive) of the byte range to update the crc with.
   * @param end The end index (exclusive) of the byte range to update the crc with.
   * @param initialValue The initial value for the crc calculation. The lower 16 bits of this 32-bit
   *     integer are used for the CRC computation.
   * @return The result of updating the initial value with the specified bytes.
   */
  @UnstableApi
  public static int crc16(byte[] bytes, int start, int end, int initialValue) {
    for (int i = start; i < end; i++) {
      int value = UnsignedBytes.toInt(bytes[i]);
      // Process one message byte to update the current CRC-16 value.
      initialValue = crc16UpdateFourBits(value >> 4, initialValue); // High nibble first.
      initialValue = crc16UpdateFourBits(value & 0x0F, initialValue); // Low nibble.
    }
    return initialValue;
  }

  /**
   * Process 4 bits of the message to update the CRC Value. Note that the data will be in the low
   * nibble of value.
   *
   * @param value The 4-bit message data to be processed.
   * @param crc16Register The current CRC-16 register to be updated. Only the lower 16 bits of this
   *     32-bit integer are used for the CRC computation.
   * @return The result of updating the CRC-16 register with the specified 4-bit message data.
   */
  private static int crc16UpdateFourBits(int value, int crc16Register) {
    // Step one, extract the most significant 4 bits of the CRC register.
    int mostSignificant4Bits = (crc16Register >> 12) & 0xFF;
    // XOR in the Message Data into the extracted bits.
    mostSignificant4Bits = (mostSignificant4Bits ^ value) & 0xFF;
    // Shift the CRC register left 4 bits.
    crc16Register = (crc16Register << 4) & 0xFFFF; // Handle as 16 bit, discard any sign extension.
    // Do the table look-ups and XOR the result into the CRC tables.
    crc16Register = (crc16Register ^ CRC16_BYTES_MSBF[mostSignificant4Bits]) & 0xFFFF;

    return crc16Register;
  }

  /**
   * Returns the result of updating a CRC-8 with the specified bytes in a "most significant bit
   * first" order.
   *
   * @param bytes Array containing the bytes to update the crc value with.
   * @param start The index to the first byte in the byte range to update the crc with.
   * @param end The index after the last byte in the byte range to update the crc with.
   * @param initialValue The initial value for the crc calculation.
   * @return The result of updating the initial value with the specified bytes.
   */
  @UnstableApi
  public static int crc8(byte[] bytes, int start, int end, int initialValue) {
    for (int i = start; i < end; i++) {
      initialValue = CRC8_BYTES_MSBF[initialValue ^ (bytes[i] & 0xFF)];
    }
    return initialValue;
  }

  /** Compresses {@code input} using gzip and returns the result in a newly allocated byte array. */
  @UnstableApi
  public static byte[] gzip(byte[] input) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    try (GZIPOutputStream os = new GZIPOutputStream(output)) {
      os.write(input);
    } catch (IOException e) {
      // A ByteArrayOutputStream wrapped in a GZipOutputStream should never throw IOException since
      // no I/O is happening.
      throw new IllegalStateException(e);
    }
    return output.toByteArray();
  }

  /**
   * Absolute <i>get</i> method for reading an int value in {@link ByteOrder#BIG_ENDIAN} in a {@link
   * ByteBuffer}. Same as {@link ByteBuffer#getInt(int)} except the buffer's order as returned by
   * {@link ByteBuffer#order()} is ignored and {@link ByteOrder#BIG_ENDIAN} is used instead.
   *
   * @param buffer The buffer from which to read an int in big endian.
   * @param index The index from which the bytes will be read.
   * @return The int value at the given index with the buffer bytes ordered most significant to
   *     least significant.
   */
  @UnstableApi
  public static int getBigEndianInt(ByteBuffer buffer, int index) {
    int value = buffer.getInt(index);
    return buffer.order() == ByteOrder.BIG_ENDIAN ? value : Integer.reverseBytes(value);
  }

  /**
   * Returns a read-only view of the given {@link ByteBuffer}.
   *
   * <p>This behaves the same as {@link ByteBuffer#asReadOnlyBuffer} whilst preserving the {@link
   * ByteOrder} of the original buffer.
   */
  @UnstableApi
  public static ByteBuffer createReadOnlyByteBuffer(ByteBuffer byteBuffer) {
    return byteBuffer.asReadOnlyBuffer().order(byteBuffer.order());
  }

  /**
   * Returns the upper-case ISO 3166-1 alpha-2 country code of the current registered operator's MCC
   * (Mobile Country Code), or the country code of the default Locale if not available.
   *
   * @param context A context to access the telephony service. If null, only the Locale can be used.
   * @return The upper-case ISO 3166-1 alpha-2 country code, or an empty String if unavailable.
   */
  @UnstableApi
  public static String getCountryCode(@Nullable Context context) {
    if (context != null) {
      @Nullable TelephonyManager telephonyManager =
          (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
      if (telephonyManager != null) {
        String countryCode = telephonyManager.getNetworkCountryIso();
        if (!TextUtils.isEmpty(countryCode)) {
          return Ascii.toUpperCase(countryCode);
        }
      }
    }
    return Ascii.toUpperCase(Locale.getDefault().getCountry());
  }

  /**
   * Returns a non-empty array of normalized IETF BCP 47 language tags for the system languages
   * ordered by preference.
   */
  @UnstableApi
  public static String[] getSystemLanguageCodes() {
    Configuration config = Resources.getSystem().getConfiguration();
    String[] systemLocales = split(config.getLocales().toLanguageTags(), ",");
    for (int i = 0; i < systemLocales.length; i++) {
      systemLocales[i] = normalizeLanguageCode(systemLocales[i]);
    }
    return systemLocales;
  }

  /**
   * @deprecated Use {@link Locale#getDefault(Locale.Category)} with {@link Locale.Category#DISPLAY}
   *     instead.
   */
  @UnstableApi
  @Deprecated
  @InlineMe(
      replacement = "Locale.getDefault(Locale.Category.DISPLAY)",
      imports = {"java.util.Locale"})
  public static Locale getDefaultDisplayLocale() {
    return Locale.getDefault(Locale.Category.DISPLAY);
  }

  /**
   * Uncompresses the data in {@code input}, capped at a default maximum output size of 10 MiB.
   *
   * @param input Wraps the compressed input data.
   * @param output Wraps an output buffer to be used to store the uncompressed data. If {@code
   *     output.getData()} isn't big enough to hold the uncompressed data, a new array is created.
   *     If {@code true} is returned then the output's position will be set to 0 and its limit will
   *     be set to the length of the uncompressed data. If {@code false} is returned then the output
   *     buffer may be reset to empty.
   * @param inflater If not null, used to uncompress the input. Otherwise a new {@link Inflater} is
   *     created.
   * @return Whether the input is uncompressed successfully within the maximum supported output
   *     size.
   */
  @UnstableApi
  public static boolean inflate(
      ParsableByteArray input, ParsableByteArray output, @Nullable Inflater inflater) {
    return inflate(input, output, inflater, MAX_INFLATE_OUTPUT_SIZE_BYTES);
  }

  /**
   * Uncompresses the data in {@code input}, capped at {@code maxOutputSizeBytes}.
   *
   * @param input Wraps the compressed input data.
   * @param output Wraps an output buffer to be used to store the uncompressed data. If {@code
   *     output.getData()} isn't big enough to hold the uncompressed data, a new array is created.
   *     If {@code true} is returned then the output's position will be set to 0 and its limit will
   *     be set to the length of the uncompressed data. If {@code false} is returned then the output
   *     buffer may be reset to empty.
   * @param inflater If not null, used to uncompress the input. Otherwise a new {@link Inflater} is
   *     created.
   * @param maxOutputSizeBytes The maximum allowed uncompressed output size, in bytes. Must be at
   *     least 0 and less than {@link Integer#MAX_VALUE}.
   * @return Whether the input is uncompressed successfully within {@code maxOutputSizeBytes}.
   * @throws IllegalArgumentException If {@code maxOutputSizeBytes} is negative or {@link
   *     Integer#MAX_VALUE}.
   */
  @UnstableApi
  public static boolean inflate(
      ParsableByteArray input,
      ParsableByteArray output,
      @Nullable Inflater inflater,
      @IntRange(from = 0, to = Integer.MAX_VALUE - 1) int maxOutputSizeBytes) {
    checkArgument(maxOutputSizeBytes >= 0 && maxOutputSizeBytes < Integer.MAX_VALUE);
    if (input.bytesLeft() == 0) {
      return false;
    }
    int maxBufferCapacity = maxOutputSizeBytes + 1;
    if (output.capacity() < input.bytesLeft()) {
      output.ensureCapacity((int) min(input.bytesLeft() * 2L, maxBufferCapacity));
    }
    boolean createdInflater = inflater == null;
    if (inflater == null) {
      inflater = new Inflater();
    }
    boolean inflated = false;
    try {
      inflater.setInput(input.getData(), input.getPosition(), input.bytesLeft());
      int outputSize = 0;
      while (true) {
        int availableSpace = min(output.capacity(), maxBufferCapacity) - outputSize;
        int inflatedBytes = inflater.inflate(output.getData(), outputSize, availableSpace);
        outputSize += inflatedBytes;
        if (outputSize > maxOutputSizeBytes) {
          return false;
        }
        if (inflater.finished()) {
          output.setPosition(0);
          output.setLimit(outputSize);
          inflated = true;
          return true;
        }
        if (inflater.needsDictionary() || inflater.needsInput() || inflatedBytes == 0) {
          return false;
        }
        if (outputSize == output.capacity()) {
          output.ensureCapacity((int) min(output.capacity() * 2L, maxBufferCapacity));
        }
      }
    } catch (DataFormatException e) {
      return false;
    } finally {
      if (!inflated) {
        output.reset(EMPTY_BYTE_ARRAY);
      }
      if (createdInflater) {
        inflater.end();
      } else {
        inflater.reset();
      }
    }
  }

  /**
   * Uncompresses the data in {@code input} if it starts with the zlib marker {@code 0x78}, capped
   * at a default maximum output size of 10 MiB.
   *
   * @param input Wraps the compressed input data.
   * @param output Wraps an output buffer to be used to store the uncompressed data. If {@code
   *     output.getData()} isn't big enough to hold the uncompressed data, a new array is created.
   *     If {@code true} is returned then the output's position will be set to 0 and its limit will
   *     be set to the length of the uncompressed data. If {@code false} is returned then the output
   *     buffer may be reset to empty.
   * @param inflater If not null, used to uncompress the input. Otherwise a new {@link Inflater} is
   *     created.
   * @return Whether the input is uncompressed successfully within the maximum supported output
   *     size.
   */
  @UnstableApi
  public static boolean maybeInflate(
      ParsableByteArray input, ParsableByteArray output, @Nullable Inflater inflater) {
    return input.bytesLeft() > 0
        && input.peekUnsignedByte() == ZLIB_INFLATE_HEADER
        && inflate(input, output, inflater);
  }

  /**
   * Returns whether the app is running on a TV device.
   *
   * @param context Any context.
   * @return Whether the app is running on a TV device.
   */
  @UnstableApi
  public static boolean isTv(Context context) {
    // See https://developer.android.com/training/tv/start/hardware.html#runtime-check.
    @Nullable UiModeManager uiModeManager =
        (UiModeManager) context.getApplicationContext().getSystemService(UI_MODE_SERVICE);
    return uiModeManager != null
        && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
  }

  /**
   * Returns whether the app is running on an automotive device.
   *
   * @param context Any context.
   * @return Whether the app is running on an automotive device.
   */
  @UnstableApi
  public static boolean isAutomotive(Context context) {
    return context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE);
  }

  /**
   * Returns whether the app is running on a Wear OS device.
   *
   * @param context Any context.
   * @return Whether the app is running on a Wear OS device.
   */
  @UnstableApi
  public static boolean isWear(Context context) {
    return context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
  }

  /**
   * Gets the size of the current mode of the default display, in pixels.
   *
   * <p>Note that due to application UI scaling, the number of pixels made available to applications
   * (as reported by {@link Display#getSize(Point)} may differ from the mode's actual resolution (as
   * reported by this function). For example, applications running on a display configured with a 4K
   * mode may have their UI laid out and rendered in 1080p and then scaled up. Applications can take
   * advantage of the full mode resolution through a {@link SurfaceView} using full size buffers.
   *
   * @param context Any context.
   * @return The size of the current mode, in pixels.
   */
  @UnstableApi
  @SuppressWarnings("deprecation") // Using WindowManager.getDefaultDisplay() only as a fallback.
  public static Point getCurrentDisplayModeSize(Context context) {
    @Nullable Display defaultDisplay = null;
    @Nullable DisplayManager displayManager =
        (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
    // We don't expect displayManager to ever be null, so this check is just precautionary.
    if (displayManager != null) {
      defaultDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
    }
    if (defaultDisplay == null) {
      WindowManager windowManager =
          checkNotNull((WindowManager) context.getSystemService(Context.WINDOW_SERVICE));
      defaultDisplay = windowManager.getDefaultDisplay();
    }
    return getCurrentDisplayModeSize(context, defaultDisplay);
  }

  /**
   * Gets the size of the current mode of the specified display, in pixels.
   *
   * <p>Note that due to application UI scaling, the number of pixels made available to applications
   * (as reported by {@link Display#getSize(Point)} may differ from the mode's actual resolution (as
   * reported by this function). For example, applications running on a display configured with a 4K
   * mode may have their UI laid out and rendered in 1080p and then scaled up. Applications can take
   * advantage of the full mode resolution through a {@link SurfaceView} using full size buffers.
   *
   * @param context Any context.
   * @param display The display whose size is to be returned.
   * @return The size of the current mode, in pixels.
   */
  @UnstableApi
  public static Point getCurrentDisplayModeSize(Context context, Display display) {
    if (display.getDisplayId() == Display.DEFAULT_DISPLAY && isTv(context)) {
      // On Android TVs it's common for the UI to be driven at a lower resolution than the physical
      // resolution of the display (e.g., driving the UI at 1080p when the display is 4K).
      // SurfaceView outputs are still able to use the full physical resolution on such devices.
      //
      // Prior to API level 26, the Display object did not provide a way to obtain the true physical
      // resolution of the display. From API level 26, Display.getMode().getPhysical[Width|Height]
      // is expected to return the display's true physical resolution, but we still see devices
      // setting their hardware compositor output size incorrectly, which makes this unreliable.
      // Hence for TV devices, we try and read the display's true physical resolution from system
      // properties.
      //
      // From API level 28, Treble may prevent the system from writing sys.display-size, so we check
      // vendor.display-size instead.
      @Nullable String displaySize =
          Build.VERSION.SDK_INT < 28
              ? getSystemProperty("sys.display-size")
              : getSystemProperty("vendor.display-size");
      // If we managed to read the display size, attempt to parse it.
      if (!TextUtils.isEmpty(displaySize)) {
        try {
          String[] displaySizeParts = split(displaySize.trim(), "x");
          if (displaySizeParts.length == 2) {
            int width = Integer.parseInt(displaySizeParts[0]);
            int height = Integer.parseInt(displaySizeParts[1]);
            if (width > 0 && height > 0) {
              return new Point(width, height);
            }
          }
        } catch (NumberFormatException e) {
          // Do nothing.
        }
        Log.e(TAG, "Invalid display size: " + displaySize);
      }

      // Sony Android TVs advertise support for 4k output via a system feature.
      if ("Sony".equals(Build.MANUFACTURER)
          && Build.MODEL.startsWith("BRAVIA")
          && context.getPackageManager().hasSystemFeature("com.sony.dtv.hardware.panel.qfhd")) {
        return new Point(3840, 2160);
      }
    }

    Point displaySize = new Point();
    getDisplaySize(display, displaySize);
    return displaySize;
  }

  /**
   * Returns a string representation of a {@link C.TrackType}.
   *
   * @param trackType A {@link C.TrackType} constant,
   * @return A string representation of this constant.
   */
  @UnstableApi
  public static String getTrackTypeString(@C.TrackType int trackType) {
    switch (trackType) {
      case C.TRACK_TYPE_DEFAULT:
        return "default";
      case C.TRACK_TYPE_AUDIO:
        return "audio";
      case C.TRACK_TYPE_VIDEO:
        return "video";
      case C.TRACK_TYPE_TEXT:
        return "text";
      case C.TRACK_TYPE_IMAGE:
        return "image";
      case C.TRACK_TYPE_METADATA:
        return "metadata";
      case C.TRACK_TYPE_CAMERA_MOTION:
        return "camera motion";
      case C.TRACK_TYPE_NONE:
        return "none";
      case C.TRACK_TYPE_UNKNOWN:
        return "unknown";
      default:
        return trackType >= C.TRACK_TYPE_CUSTOM_BASE ? "custom (" + trackType + ")" : "?";
    }
  }

  /**
   * Returns the image MIME types that can be decoded and loaded by {@link
   * android.graphics.BitmapFactory} that Media3 aims to support.
   */
  @UnstableApi
  public static boolean isBitmapFactorySupportedMimeType(String mimeType) {
    switch (mimeType) {
      case MimeTypes.IMAGE_PNG:
      case MimeTypes.IMAGE_JPEG:
      case MimeTypes.IMAGE_BMP:
      case MimeTypes.IMAGE_WEBP:
        return true;
      case MimeTypes.IMAGE_HEIF:
      case MimeTypes.IMAGE_HEIC:
        return Build.VERSION.SDK_INT >= 26;
      case MimeTypes.IMAGE_AVIF:
        return Build.VERSION.SDK_INT >= 34;
      default:
        return false;
    }
  }

  /**
   * Returns a list of strings representing the {@link C.SelectionFlags} values present in {@code
   * selectionFlags}.
   */
  @UnstableApi
  public static List<String> getSelectionFlagStrings(@C.SelectionFlags int selectionFlags) {
    List<String> result = new ArrayList<>();
    // LINT.IfChange(selection_flags)
    if ((selectionFlags & C.SELECTION_FLAG_AUTOSELECT) != 0) {
      result.add("auto");
    }
    if ((selectionFlags & C.SELECTION_FLAG_DEFAULT) != 0) {
      result.add("default");
    }
    if ((selectionFlags & C.SELECTION_FLAG_FORCED) != 0) {
      result.add("forced");
    }
    // LINT.ThenChange()
    return result;
  }

  /**
   * Returns a list of strings representing the {@link C.RoleFlags} values present in {@code
   * roleFlags}.
   */
  @UnstableApi
  public static List<String> getRoleFlagStrings(@C.RoleFlags int roleFlags) {
    List<String> result = new ArrayList<>();
    // LINT.IfChange(role_flags)
    if ((roleFlags & C.ROLE_FLAG_MAIN) != 0) {
      result.add("main");
    }
    if ((roleFlags & C.ROLE_FLAG_ALTERNATE) != 0) {
      result.add("alt");
    }
    if ((roleFlags & C.ROLE_FLAG_SUPPLEMENTARY) != 0) {
      result.add("supplementary");
    }
    if ((roleFlags & C.ROLE_FLAG_COMMENTARY) != 0) {
      result.add("commentary");
    }
    if ((roleFlags & C.ROLE_FLAG_DUB) != 0) {
      result.add("dub");
    }
    if ((roleFlags & C.ROLE_FLAG_EMERGENCY) != 0) {
      result.add("emergency");
    }
    if ((roleFlags & C.ROLE_FLAG_CAPTION) != 0) {
      result.add("caption");
    }
    if ((roleFlags & C.ROLE_FLAG_SUBTITLE) != 0) {
      result.add("subtitle");
    }
    if ((roleFlags & C.ROLE_FLAG_SIGN) != 0) {
      result.add("sign");
    }
    if ((roleFlags & C.ROLE_FLAG_DESCRIBES_VIDEO) != 0) {
      result.add("describes-video");
    }
    if ((roleFlags & C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) != 0) {
      result.add("describes-music");
    }
    if ((roleFlags & C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY) != 0) {
      result.add("enhanced-intelligibility");
    }
    if ((roleFlags & C.ROLE_FLAG_TRANSCRIBES_DIALOG) != 0) {
      result.add("transcribes-dialog");
    }
    if ((roleFlags & C.ROLE_FLAG_EASY_TO_READ) != 0) {
      result.add("easy-read");
    }
    if ((roleFlags & C.ROLE_FLAG_TRICK_PLAY) != 0) {
      result.add("trick-play");
    }
    if ((roleFlags & C.ROLE_FLAG_AUXILIARY) != 0) {
      result.add("auxiliary");
    }
    // LINT.ThenChange()
    return result;
  }

  /** Returns a string representation of the {@link C.AuxiliaryTrackType}. */
  @UnstableApi
  public static String getAuxiliaryTrackTypeString(@C.AuxiliaryTrackType int auxiliaryTrackType) {
    // LINT.IfChange(auxiliary_track_type)
    switch (auxiliaryTrackType) {
      case AUXILIARY_TRACK_TYPE_UNDEFINED:
        return "undefined";
      case AUXILIARY_TRACK_TYPE_ORIGINAL:
        return "original";
      case AUXILIARY_TRACK_TYPE_DEPTH_LINEAR:
        return "depth-linear";
      case AUXILIARY_TRACK_TYPE_DEPTH_INVERSE:
        return "depth-inverse";
      case AUXILIARY_TRACK_TYPE_DEPTH_METADATA:
        return "depth metadata";
      default:
        throw new IllegalStateException("Unsupported auxiliary track type");
        // LINT.ThenChange()
    }
  }

  /**
   * Returns the current time in milliseconds since the epoch.
   *
   * @param elapsedRealtimeEpochOffsetMs The offset between {@link SystemClock#elapsedRealtime()}
   *     and the time since the Unix epoch, or {@link C#TIME_UNSET} if unknown.
   * @return The Unix time in milliseconds since the epoch.
   */
  @UnstableApi
  public static long getNowUnixTimeMs(long elapsedRealtimeEpochOffsetMs) {
    return elapsedRealtimeEpochOffsetMs == C.TIME_UNSET
        ? System.currentTimeMillis()
        : SystemClock.elapsedRealtime() + elapsedRealtimeEpochOffsetMs;
  }

  /**
   * Returns the sign-extended 24-bit integer value at {@code index}.
   *
   * @param buffer The buffer from which to read the 24-bit integer.
   * @param index The index of the 24-bit integer.
   */
  @UnstableApi
  public static int getInt24(ByteBuffer buffer, int index) {
    byte component1 = buffer.get(buffer.order() == ByteOrder.BIG_ENDIAN ? index : index + 2);
    byte component2 = buffer.get(index + 1);
    byte component3 = buffer.get(buffer.order() == ByteOrder.BIG_ENDIAN ? index + 2 : index);
    return (((component1 << 24) & 0xff000000)
            | ((component2 << 16) & 0xff0000)
            | ((component3 << 8) & 0xff00))
        >> 8;
  }

  /**
   * Writes a 24-bit integer value to a buffer at its current {@link ByteBuffer#position()}.
   *
   * <p>This is a relative operation that affects the buffer's position.
   *
   * @param buffer The buffer on which to write the integer.
   * @param value The integer value to write.
   * @throws IllegalArgumentException If {@code value} is out of range for a 24-bit integer.
   */
  @UnstableApi
  public static void putInt24(ByteBuffer buffer, int value) {
    checkArgument(
        (value & ~0xffffff) == 0 || (value & ~0x7fffff) == 0xff800000,
        "Value out of range of 24-bit integer: %s",
        Integer.toHexString(value));
    checkArgument(buffer.remaining() >= 3);
    byte component1 =
        buffer.order() == ByteOrder.BIG_ENDIAN
            ? (byte) ((value & 0xFF0000) >> 16)
            : (byte) (value & 0xFF);
    byte component2 = (byte) ((value & 0xFF00) >> 8);
    byte component3 =
        buffer.order() == ByteOrder.BIG_ENDIAN
            ? (byte) (value & 0xFF)
            : (byte) ((value & 0xFF0000) >> 16);
    buffer.put(component1).put(component2).put(component3);
  }

  /**
   * Moves the elements starting at {@code fromIndex} to {@code newFromIndex}.
   *
   * @param items The list of which to move elements.
   * @param fromIndex The index at which the items to move start.
   * @param toIndex The index up to which elements should be moved (exclusive).
   * @param newFromIndex The new from index.
   */
  @UnstableApi
  public static <T> void moveItems(List<T> items, int fromIndex, int toIndex, int newFromIndex) {
    ArrayDeque<T> removedItems = new ArrayDeque<>();
    int removedItemsLength = toIndex - fromIndex;
    for (int i = removedItemsLength - 1; i >= 0; i--) {
      removedItems.addFirst(items.remove(fromIndex + i));
    }
    items.addAll(min(newFromIndex, items.size()), removedItems);
  }

  /** Returns whether the table exists in the database. */
  @UnstableApi
  public static boolean tableExists(SQLiteDatabase database, String tableName) {
    long count =
        DatabaseUtils.queryNumEntries(
            database, "sqlite_master", "tbl_name = ?", new String[] {tableName});
    return count > 0;
  }

  /**
   * Attempts to parse an error code from a diagnostic string found in framework media exceptions.
   *
   * <p>For example: android.media.MediaCodec.error_1 or android.media.MediaDrm.error_neg_2.
   *
   * @param diagnosticsInfo A string from which to parse the error code.
   * @return The parsed error code, or 0 if an error code could not be parsed.
   */
  @UnstableApi
  public static int getErrorCodeFromPlatformDiagnosticsInfo(@Nullable String diagnosticsInfo) {
    if (diagnosticsInfo == null) {
      return 0;
    }
    String[] strings = split(diagnosticsInfo, "_");
    int length = strings.length;
    if (length < 2) {
      return 0;
    }
    String digitsSection = strings[length - 1];
    boolean isNegative = length >= 3 && "neg".equals(strings[length - 2]);
    try {
      int errorCode = Integer.parseInt(checkNotNull(digitsSection));
      return isNegative ? -errorCode : errorCode;
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  /** Returns {@link C.BufferFlags} corresponding to {@link MediaCodec} flags. */
  @UnstableApi
  public static @C.BufferFlags int getBufferFlagsFromMediaCodecFlags(int mediaCodecFlags) {
    @C.BufferFlags int flags = 0;
    if ((mediaCodecFlags & MediaCodec.BUFFER_FLAG_KEY_FRAME) == MediaCodec.BUFFER_FLAG_KEY_FRAME) {
      flags |= C.BUFFER_FLAG_KEY_FRAME;
    }
    if ((mediaCodecFlags & MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        == MediaCodec.BUFFER_FLAG_END_OF_STREAM) {
      flags |= C.BUFFER_FLAG_END_OF_STREAM;
    }
    return flags;
  }

  @UnstableApi
  public static boolean isFrameDropAllowedOnSurfaceInput(Context context) {
    // Prior to API 29, decoders may drop frames to keep their output surface from growing out of
    // bounds. From API 29, if the app targets API 29 or later, the {@link
    // MediaFormat#KEY_ALLOW_FRAME_DROP} key prevents frame dropping even when the surface is
    // full.
    // Some devices might drop frames despite setting {@link
    // MediaFormat#KEY_ALLOW_FRAME_DROP} to 0. See b/307518793, b/289983935 and b/353487886.
    return Build.VERSION.SDK_INT < 29
        || context.getApplicationInfo().targetSdkVersion < 29
        || ((Build.VERSION.SDK_INT == 30
                && (Ascii.equalsIgnoreCase(Build.MODEL, "moto g(20)")
                    || Ascii.equalsIgnoreCase(Build.MODEL, "moto e20")
                    || Ascii.equalsIgnoreCase(Build.MODEL, "rmx3231")))
            || (Ascii.equalsIgnoreCase(Build.MODEL, "sm-a032f"))
            || (Build.VERSION.SDK_INT == 34 && Ascii.equalsIgnoreCase(Build.MODEL, "sm-x200")));
  }

  /**
   * Returns the number of maximum pending output frames that are allowed on a {@link MediaCodec}
   * decoder.
   */
  @UnstableApi
  public static int getMaxPendingFramesCountForMediaCodecDecoders(Context context) {
    if (isFrameDropAllowedOnSurfaceInput(context)) {
      // Frame dropping is never desired, so a workaround is needed for older API levels.
      // Allow a maximum of one frame to be pending at a time to prevent frame dropping.
      // TODO(b/226330223): Investigate increasing this limit.
      return 1;
    }
    // Limit the maximum amount of frames for all decoders. This is a tentative value that should be
    // large enough to avoid significant performance degradation, but small enough to bypass decoder
    // issues.
    //
    // TODO: b/278234847 - Evaluate whether this reduces decoder timeouts, and consider restoring
    // prior higher limits as appropriate.
    //
    // Some OMX decoders don't correctly track their number of output buffers available, and get
    // stuck if too many frames are rendered without being processed. This value is experimentally
    // determined. See also
    // b/213455700, b/230097284, b/229978305, and b/245491744.
    //
    // OMX video codecs should no longer exist from android.os.Build.DEVICE_INITIAL_SDK_INT 31+.
    return 5;
  }

  /**
   * Returns string representation of a {@link C.FormatSupport} flag.
   *
   * @param formatSupport A {@link C.FormatSupport} flag.
   * @return A string representation of the flag.
   */
  @UnstableApi
  public static String getFormatSupportString(@C.FormatSupport int formatSupport) {
    switch (formatSupport) {
      case C.FORMAT_HANDLED:
        return "YES";
      case C.FORMAT_EXCEEDS_CAPABILITIES:
        return "NO_EXCEEDS_CAPABILITIES";
      case C.FORMAT_UNSUPPORTED_DRM:
        return "NO_UNSUPPORTED_DRM";
      case C.FORMAT_UNSUPPORTED_SUBTYPE:
        return "NO_UNSUPPORTED_SUBTYPE";
      case C.FORMAT_UNSUPPORTED_TYPE:
        return "NO";
      default:
        throw new IllegalStateException();
    }
  }

  /**
   * Returns the {@link Commands} available in the {@link Player}.
   *
   * @param player The {@link Player}.
   * @param permanentAvailableCommands The commands permanently available in the player.
   * @return The available {@link Commands}.
   */
  @UnstableApi
  public static Commands getAvailableCommands(Player player, Commands permanentAvailableCommands) {
    boolean isPlayingAd = player.isPlayingAd();
    boolean isCurrentMediaItemSeekable = player.isCurrentMediaItemSeekable();
    boolean hasPreviousMediaItem = player.hasPreviousMediaItem();
    boolean hasNextMediaItem = player.hasNextMediaItem();
    boolean isCurrentMediaItemLive = player.isCurrentMediaItemLive();
    boolean isCurrentMediaItemDynamic = player.isCurrentMediaItemDynamic();
    boolean isTimelineEmpty = player.getCurrentTimeline().isEmpty();
    return new Commands.Builder()
        .addAll(permanentAvailableCommands)
        .addIf(COMMAND_SEEK_TO_DEFAULT_POSITION, !isPlayingAd)
        .addIf(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, isCurrentMediaItemSeekable && !isPlayingAd)
        .addIf(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, hasPreviousMediaItem && !isPlayingAd)
        .addIf(
            COMMAND_SEEK_TO_PREVIOUS,
            !isTimelineEmpty
                && (hasPreviousMediaItem || !isCurrentMediaItemLive || isCurrentMediaItemSeekable)
                && !isPlayingAd)
        .addIf(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, hasNextMediaItem && !isPlayingAd)
        .addIf(
            COMMAND_SEEK_TO_NEXT,
            !isTimelineEmpty
                && (hasNextMediaItem || (isCurrentMediaItemLive && isCurrentMediaItemDynamic))
                && !isPlayingAd)
        .addIf(COMMAND_SEEK_TO_MEDIA_ITEM, !isPlayingAd)
        .addIf(COMMAND_SEEK_BACK, isCurrentMediaItemSeekable && !isPlayingAd)
        .addIf(COMMAND_SEEK_FORWARD, isCurrentMediaItemSeekable && !isPlayingAd)
        .build();
  }

  /**
   * Returns the sum of all summands of the given array.
   *
   * @param summands The summands to calculate the sum from.
   * @return The sum of all summands.
   */
  @UnstableApi
  public static long sum(long... summands) {
    long sum = 0;
    for (long summand : summands) {
      sum += summand;
    }
    return sum;
  }

  /**
   * Returns a {@link Drawable} for the given resource or throws a {@link
   * Resources.NotFoundException} if not found.
   *
   * @param context The context to get the theme from.
   * @param resources The resources to load the drawable from.
   * @param drawableRes The drawable resource int.
   * @return The loaded {@link Drawable}.
   */
  @UnstableApi
  public static Drawable getDrawable(
      Context context, Resources resources, @DrawableRes int drawableRes) {
    return resources.getDrawable(drawableRes, context.getTheme());
  }

  /**
   * Returns a string representation of the integer using radix value {@link Character#MAX_RADIX}.
   *
   * @param i An integer to be converted to String.
   */
  @UnstableApi
  public static String intToStringMaxRadix(int i) {
    return Integer.toString(i, Character.MAX_RADIX);
  }

  /**
   * Returns whether a play-pause button should be enabled or not.
   *
   * @param player The {@link Player}. May be {@code null}.
   */
  @EnsuresNonNullIf(result = true, expression = "#1")
  @UnstableApi
  public static boolean shouldEnablePlayPauseButton(@Nullable Player player) {
    if (player == null) {
      return false;
    }
    @Player.State int playbackState = player.getPlaybackState();
    boolean hasMediaItem =
        !(player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
            && player.getCurrentMediaItem() == null);
    boolean canPlayPause = player.isCommandAvailable(COMMAND_PLAY_PAUSE);
    boolean canPrepare =
        playbackState == Player.STATE_IDLE && player.isCommandAvailable(COMMAND_PREPARE);
    boolean canSeekToDefault =
        playbackState == Player.STATE_ENDED
            && player.isCommandAvailable(COMMAND_SEEK_TO_DEFAULT_POSITION);

    return hasMediaItem && (canPlayPause || canPrepare || canSeekToDefault);
  }

  /**
   * Returns whether a play button should be presented on a UI element for playback control. If
   * {@code false}, a pause button should be shown instead.
   *
   * <p>Use {@link #handlePlayPauseButtonAction}, {@link #handlePlayButtonAction} or {@link
   * #handlePauseButtonAction} to handle the interaction with the play or pause button UI element.
   *
   * @param player The {@link Player}. May be {@code null}.
   */
  @EnsuresNonNullIf(result = false, expression = "#1")
  public static boolean shouldShowPlayButton(@Nullable Player player) {
    return shouldShowPlayButton(player, /* shouldShowPlayIfSuppressed= */ true);
  }

  /**
   * Returns whether a play button should be presented on a UI element for playback control. If
   * {@code false}, a pause button should be shown instead.
   *
   * <p>Use {@link #handlePlayPauseButtonAction}, {@link #handlePlayButtonAction} or {@link
   * #handlePauseButtonAction} to handle the interaction with the play or pause button UI element.
   *
   * @param player The {@link Player}. May be {@code null}.
   * @param shouldShowPlayIfSuppressed Whether to show a play button if playback is {@linkplain
   *     Player#getPlaybackSuppressionReason() suppressed}.
   */
  @UnstableApi
  @EnsuresNonNullIf(result = false, expression = "#1")
  public static boolean shouldShowPlayButton(
      @Nullable Player player, boolean shouldShowPlayIfSuppressed) {
    return player == null
        || !player.getPlayWhenReady()
        || player.getPlaybackState() == Player.STATE_IDLE
        || player.getPlaybackState() == Player.STATE_ENDED
        || (shouldShowPlayIfSuppressed
            && player.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE
            && player.getPlaybackSuppressionReason()
                != Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING);
  }

  /**
   * Updates the player to handle an interaction with a play button.
   *
   * <p>This method assumes the play button is enabled if {@link #shouldShowPlayButton} returns
   * {@code true}.
   *
   * @param player The {@link Player}. May be {@code null}.
   * @return Whether a player method was triggered to handle this action.
   */
  public static boolean handlePlayButtonAction(@Nullable Player player) {
    if (player == null) {
      return false;
    }
    @Player.State int state = player.getPlaybackState();
    boolean methodTriggered = false;
    if (state == Player.STATE_IDLE && player.isCommandAvailable(COMMAND_PREPARE)) {
      player.prepare();
      methodTriggered = true;
    } else if (state == Player.STATE_ENDED
        && player.isCommandAvailable(COMMAND_SEEK_TO_DEFAULT_POSITION)) {
      player.seekToDefaultPosition();
      methodTriggered = true;
    }
    if (player.isCommandAvailable(COMMAND_PLAY_PAUSE)) {
      player.play();
      methodTriggered = true;
    }
    return methodTriggered;
  }

  /**
   * Updates the player to handle an interaction with a pause button.
   *
   * <p>This method assumes the pause button is enabled if {@link #shouldShowPlayButton} returns
   * {@code false}.
   *
   * @param player The {@link Player}. May be {@code null}.
   * @return Whether a player method was triggered to handle this action.
   */
  public static boolean handlePauseButtonAction(@Nullable Player player) {
    if (player != null && player.isCommandAvailable(COMMAND_PLAY_PAUSE)) {
      player.pause();
      return true;
    }
    return false;
  }

  /**
   * Updates the player to handle an interaction with a play or pause button.
   *
   * <p>This method assumes that the UI element enables a play button if {@link
   * #shouldShowPlayButton} returns {@code true} and a pause button otherwise.
   *
   * @param player The {@link Player}. May be {@code null}.
   * @return Whether a player method was triggered to handle this action.
   */
  public static boolean handlePlayPauseButtonAction(@Nullable Player player) {
    return handlePlayPauseButtonAction(player, /* playIfSuppressed= */ true);
  }

  /**
   * Updates the player to handle an interaction with a play or pause button.
   *
   * <p>This method assumes that the UI element enables a play button if {@link
   * #shouldShowPlayButton(Player, boolean)} returns {@code true} and a pause button otherwise.
   *
   * @param player The {@link Player}. May be {@code null}.
   * @param playIfSuppressed Whether to trigger a play action if playback is {@linkplain
   *     Player#getPlaybackSuppressionReason() suppressed}.
   * @return Whether a player method was triggered to handle this action.
   */
  @UnstableApi
  public static boolean handlePlayPauseButtonAction(
      @Nullable Player player, boolean playIfSuppressed) {
    if (shouldShowPlayButton(player, playIfSuppressed)) {
      return handlePlayButtonAction(player);
    } else {
      return handlePauseButtonAction(player);
    }
  }

  /**
   * Converts the provided {@link Bundle} to {@code null} if it is invalid.
   *
   * <p>Typical reasons for why the validation may fail are {@link android.os.Parcelable} classes in
   * this bundle that are not part of the app class loader or a corrupt internal state caused by
   * concurrent writes.
   *
   * @param bundle The {@link Bundle} to verify, or null.
   * @return The same {@link Bundle}, or null if the verification failed or the parameter is null.
   */
  @CheckReturnValue
  @UnstableApi
  public static @Nullable Bundle convertToNullIfInvalid(@Nullable Bundle bundle) {
    if (bundle == null) {
      return null;
    }
    // Handle cases where the Bundle doesn't have a valid class loader. See b/110768808.
    bundle.setClassLoader(checkNotNull(Util.class.getClassLoader()));
    try {
      // Force validation.
      bundle.isEmpty();
      return bundle;
    } catch (RuntimeException e) {
      Log.e(TAG, "Ignoring invalid bundle", e);
      return null;
    }
  }

  /**
   * Returns the value of the given system property, or {@code null} if the property cannot be read
   * or is not set.
   *
   * @param name The name of the system property.
   */
  @UnstableApi
  public static @Nullable String getSystemProperty(String name) {
    try {
      @SuppressLint("PrivateApi")
      Class<?> systemProperties = Class.forName("android.os.SystemProperties");
      Method getMethod = systemProperties.getMethod("get", String.class);
      return (String) getMethod.invoke(systemProperties, name);
    } catch (Exception e) {
      Log.e(TAG, "Failed to read system property " + name, e);
      return null;
    }
  }

  private static void getDisplaySize(Display display, Point outSize) {
    Display.Mode mode = display.getMode();
    outSize.x = mode.getPhysicalWidth();
    outSize.y = mode.getPhysicalHeight();
  }

  private static HashMap<String, String> createIsoLanguageReplacementMap() {
    String[] iso2Languages = Locale.getISOLanguages();
    HashMap<String, String> replacedLanguages =
        new HashMap<>(
            /* initialCapacity= */ iso2Languages.length + additionalIsoLanguageReplacements.length);
    for (String iso2 : iso2Languages) {
      try {
        // This returns the ISO 639-2/T code for the language.
        String iso3 = Locale.forLanguageTag(iso2).getISO3Language();
        if (!TextUtils.isEmpty(iso3)) {
          replacedLanguages.put(iso3, iso2);
        }
      } catch (MissingResourceException e) {
        // Shouldn't happen for list of known languages, but we don't want to throw either.
      }
    }
    // Add additional replacement mappings.
    for (int i = 0; i < additionalIsoLanguageReplacements.length; i += 2) {
      replacedLanguages.put(
          additionalIsoLanguageReplacements[i], additionalIsoLanguageReplacements[i + 1]);
    }
    return replacedLanguages;
  }

  private static boolean requestExternalStoragePermission(Activity activity) {
    if (activity.checkSelfPermission(permission.READ_EXTERNAL_STORAGE)
        != PackageManager.PERMISSION_GRANTED) {
      activity.requestPermissions(
          new String[] {permission.READ_EXTERNAL_STORAGE}, /* requestCode= */ 0);
      return true;
    }
    return false;
  }

  @RequiresApi(api = 33)
  private static boolean requestReadMediaPermissions(Activity activity) {
    if (activity.checkSelfPermission(permission.READ_MEDIA_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        || activity.checkSelfPermission(permission.READ_MEDIA_VIDEO)
            != PackageManager.PERMISSION_GRANTED
        || activity.checkSelfPermission(permission.READ_MEDIA_IMAGES)
            != PackageManager.PERMISSION_GRANTED) {
      activity.requestPermissions(
          new String[] {
            permission.READ_MEDIA_AUDIO, permission.READ_MEDIA_IMAGES, permission.READ_MEDIA_VIDEO
          },
          /* requestCode= */ 0);
      return true;
    }
    return false;
  }

  private static boolean isTrafficRestricted(Uri uri) {
    return "http".equals(uri.getScheme())
        && !NetworkSecurityPolicy.getInstance()
            .isCleartextTrafficPermitted(checkNotNull(uri.getHost()));
  }

  private static String maybeReplaceLegacyLanguageTags(String languageTag) {
    for (int i = 0; i < isoLegacyTagReplacements.length; i += 2) {
      if (languageTag.startsWith(isoLegacyTagReplacements[i])) {
        return isoLegacyTagReplacements[i + 1]
            + languageTag.substring(/* beginIndex= */ isoLegacyTagReplacements[i].length());
      }
    }
    return languageTag;
  }

  /** Ignores the future to avoid static code analysis tools to complain. */
  @UnstableApi
  public static <T> void ignoreFuture(Future<T> unused) {
    // Ignore return value of the future.
  }

  // Additional mapping from ISO3 to ISO2 language codes.
  private static final String[] additionalIsoLanguageReplacements =
      new String[] {
        // Bibliographical codes defined in ISO 639-2/B, replaced by terminological code defined in
        // ISO 639-2/T. See https://en.wikipedia.org/wiki/List_of_ISO_639-2_codes.
        "alb", "sq",
        "arm", "hy",
        "baq", "eu",
        "bur", "my",
        "tib", "bo",
        "chi", "zh",
        "cze", "cs",
        "dut", "nl",
        "ger", "de",
        "gre", "el",
        "fre", "fr",
        "geo", "ka",
        "ice", "is",
        "mac", "mk",
        "mao", "mi",
        "may", "ms",
        "per", "fa",
        "rum", "ro",
        "scc", "hbs-srp",
        "slo", "sk",
        "wel", "cy",
        // Deprecated 2-letter codes, replaced by modern equivalent (including macrolanguage)
        // See https://en.wikipedia.org/wiki/List_of_ISO_639-1_codes, "ISO 639:1988"
        "id", "ms-ind",
        "iw", "he",
        "heb", "he",
        "ji", "yi",
        // Individual macrolanguage codes mapped back to full macrolanguage code.
        // See https://en.wikipedia.org/wiki/ISO_639_macrolanguage
        "arb", "ar-arb",
        "in", "ms-ind",
        "ind", "ms-ind",
        "nb", "no-nob",
        "nob", "no-nob",
        "nn", "no-nno",
        "nno", "no-nno",
        "tw", "ak-twi",
        "twi", "ak-twi",
        "bs", "hbs-bos",
        "bos", "hbs-bos",
        "hr", "hbs-hrv",
        "hrv", "hbs-hrv",
        "sr", "hbs-srp",
        "srp", "hbs-srp",
        "cmn", "zh-cmn",
        "hak", "zh-hak",
        "nan", "zh-nan",
        "hsn", "zh-hsn"
      };

  // Legacy tags that have been replaced by modern equivalents (including macrolanguage)
  // See https://www.iana.org/assignments/language-subtag-registry/language-subtag-registry.
  private static final String[] isoLegacyTagReplacements =
      new String[] {
        "i-lux", "lb",
        "i-hak", "zh-hak",
        "i-navajo", "nv",
        "no-bok", "no-nob",
        "no-nyn", "no-nno",
        "zh-guoyu", "zh-cmn",
        "zh-hakka", "zh-hak",
        "zh-min-nan", "zh-nan",
        "zh-xiang", "zh-hsn"
      };

  /**
   * Allows the CRC-32 calculation to be done byte by byte instead of bit per bit in the order "most
   * significant bit first".
   */
  private static final int[] CRC32_BYTES_MSBF = {
    0X00000000, 0X04C11DB7, 0X09823B6E, 0X0D4326D9, 0X130476DC, 0X17C56B6B, 0X1A864DB2,
    0X1E475005, 0X2608EDB8, 0X22C9F00F, 0X2F8AD6D6, 0X2B4BCB61, 0X350C9B64, 0X31CD86D3,
    0X3C8EA00A, 0X384FBDBD, 0X4C11DB70, 0X48D0C6C7, 0X4593E01E, 0X4152FDA9, 0X5F15ADAC,
    0X5BD4B01B, 0X569796C2, 0X52568B75, 0X6A1936C8, 0X6ED82B7F, 0X639B0DA6, 0X675A1011,
    0X791D4014, 0X7DDC5DA3, 0X709F7B7A, 0X745E66CD, 0X9823B6E0, 0X9CE2AB57, 0X91A18D8E,
    0X95609039, 0X8B27C03C, 0X8FE6DD8B, 0X82A5FB52, 0X8664E6E5, 0XBE2B5B58, 0XBAEA46EF,
    0XB7A96036, 0XB3687D81, 0XAD2F2D84, 0XA9EE3033, 0XA4AD16EA, 0XA06C0B5D, 0XD4326D90,
    0XD0F37027, 0XDDB056FE, 0XD9714B49, 0XC7361B4C, 0XC3F706FB, 0XCEB42022, 0XCA753D95,
    0XF23A8028, 0XF6FB9D9F, 0XFBB8BB46, 0XFF79A6F1, 0XE13EF6F4, 0XE5FFEB43, 0XE8BCCD9A,
    0XEC7DD02D, 0X34867077, 0X30476DC0, 0X3D044B19, 0X39C556AE, 0X278206AB, 0X23431B1C,
    0X2E003DC5, 0X2AC12072, 0X128E9DCF, 0X164F8078, 0X1B0CA6A1, 0X1FCDBB16, 0X018AEB13,
    0X054BF6A4, 0X0808D07D, 0X0CC9CDCA, 0X7897AB07, 0X7C56B6B0, 0X71159069, 0X75D48DDE,
    0X6B93DDDB, 0X6F52C06C, 0X6211E6B5, 0X66D0FB02, 0X5E9F46BF, 0X5A5E5B08, 0X571D7DD1,
    0X53DC6066, 0X4D9B3063, 0X495A2DD4, 0X44190B0D, 0X40D816BA, 0XACA5C697, 0XA864DB20,
    0XA527FDF9, 0XA1E6E04E, 0XBFA1B04B, 0XBB60ADFC, 0XB6238B25, 0XB2E29692, 0X8AAD2B2F,
    0X8E6C3698, 0X832F1041, 0X87EE0DF6, 0X99A95DF3, 0X9D684044, 0X902B669D, 0X94EA7B2A,
    0XE0B41DE7, 0XE4750050, 0XE9362689, 0XEDF73B3E, 0XF3B06B3B, 0XF771768C, 0XFA325055,
    0XFEF34DE2, 0XC6BCF05F, 0XC27DEDE8, 0XCF3ECB31, 0XCBFFD686, 0XD5B88683, 0XD1799B34,
    0XDC3ABDED, 0XD8FBA05A, 0X690CE0EE, 0X6DCDFD59, 0X608EDB80, 0X644FC637, 0X7A089632,
    0X7EC98B85, 0X738AAD5C, 0X774BB0EB, 0X4F040D56, 0X4BC510E1, 0X46863638, 0X42472B8F,
    0X5C007B8A, 0X58C1663D, 0X558240E4, 0X51435D53, 0X251D3B9E, 0X21DC2629, 0X2C9F00F0,
    0X285E1D47, 0X36194D42, 0X32D850F5, 0X3F9B762C, 0X3B5A6B9B, 0X0315D626, 0X07D4CB91,
    0X0A97ED48, 0X0E56F0FF, 0X1011A0FA, 0X14D0BD4D, 0X19939B94, 0X1D528623, 0XF12F560E,
    0XF5EE4BB9, 0XF8AD6D60, 0XFC6C70D7, 0XE22B20D2, 0XE6EA3D65, 0XEBA91BBC, 0XEF68060B,
    0XD727BBB6, 0XD3E6A601, 0XDEA580D8, 0XDA649D6F, 0XC423CD6A, 0XC0E2D0DD, 0XCDA1F604,
    0XC960EBB3, 0XBD3E8D7E, 0XB9FF90C9, 0XB4BCB610, 0XB07DABA7, 0XAE3AFBA2, 0XAAFBE615,
    0XA7B8C0CC, 0XA379DD7B, 0X9B3660C6, 0X9FF77D71, 0X92B45BA8, 0X9675461F, 0X8832161A,
    0X8CF30BAD, 0X81B02D74, 0X857130C3, 0X5D8A9099, 0X594B8D2E, 0X5408ABF7, 0X50C9B640,
    0X4E8EE645, 0X4A4FFBF2, 0X470CDD2B, 0X43CDC09C, 0X7B827D21, 0X7F436096, 0X7200464F,
    0X76C15BF8, 0X68860BFD, 0X6C47164A, 0X61043093, 0X65C52D24, 0X119B4BE9, 0X155A565E,
    0X18197087, 0X1CD86D30, 0X029F3D35, 0X065E2082, 0X0B1D065B, 0X0FDC1BEC, 0X3793A651,
    0X3352BBE6, 0X3E119D3F, 0X3AD08088, 0X2497D08D, 0X2056CD3A, 0X2D15EBE3, 0X29D4F654,
    0XC5A92679, 0XC1683BCE, 0XCC2B1D17, 0XC8EA00A0, 0XD6AD50A5, 0XD26C4D12, 0XDF2F6BCB,
    0XDBEE767C, 0XE3A1CBC1, 0XE760D676, 0XEA23F0AF, 0XEEE2ED18, 0XF0A5BD1D, 0XF464A0AA,
    0XF9278673, 0XFDE69BC4, 0X89B8FD09, 0X8D79E0BE, 0X803AC667, 0X84FBDBD0, 0X9ABC8BD5,
    0X9E7D9662, 0X933EB0BB, 0X97FFAD0C, 0XAFB010B1, 0XAB710D06, 0XA6322BDF, 0XA2F33668,
    0XBCB4666D, 0XB8757BDA, 0XB5365D03, 0XB1F740B4
  };

  /**
   * Allows the CRC-16 calculation to be done byte by byte instead of bit per bit in the order "most
   * significant bit first".
   */
  private static final int[] CRC16_BYTES_MSBF =
      new int[] {
        0x0000, 0x01021, 0x2042, 0x3063, 0x4084, 0x50A5, 0x60C6, 0x70E7,
        0x8108, 0x9129, 0xA14A, 0xB16B, 0xC18C, 0xD1AD, 0xE1CE, 0xF1EF
      };

  /**
   * Allows the CRC-8 calculation to be done byte by byte instead of bit per bit in the order "most
   * significant bit first".
   */
  private static final int[] CRC8_BYTES_MSBF = {
    0x00, 0x07, 0x0E, 0x09, 0x1C, 0x1B, 0x12, 0x15, 0x38, 0x3F, 0x36, 0x31, 0x24, 0x23, 0x2A,
    0x2D, 0x70, 0x77, 0x7E, 0x79, 0x6C, 0x6B, 0x62, 0x65, 0x48, 0x4F, 0x46, 0x41, 0x54, 0x53,
    0x5A, 0x5D, 0xE0, 0xE7, 0xEE, 0xE9, 0xFC, 0xFB, 0xF2, 0xF5, 0xD8, 0xDF, 0xD6, 0xD1, 0xC4,
    0xC3, 0xCA, 0xCD, 0x90, 0x97, 0x9E, 0x99, 0x8C, 0x8B, 0x82, 0x85, 0xA8, 0xAF, 0xA6, 0xA1,
    0xB4, 0xB3, 0xBA, 0xBD, 0xC7, 0xC0, 0xC9, 0xCE, 0xDB, 0xDC, 0xD5, 0xD2, 0xFF, 0xF8, 0xF1,
    0xF6, 0xE3, 0xE4, 0xED, 0xEA, 0xB7, 0xB0, 0xB9, 0xBE, 0xAB, 0xAC, 0xA5, 0xA2, 0x8F, 0x88,
    0x81, 0x86, 0x93, 0x94, 0x9D, 0x9A, 0x27, 0x20, 0x29, 0x2E, 0x3B, 0x3C, 0x35, 0x32, 0x1F,
    0x18, 0x11, 0x16, 0x03, 0x04, 0x0D, 0x0A, 0x57, 0x50, 0x59, 0x5E, 0x4B, 0x4C, 0x45, 0x42,
    0x6F, 0x68, 0x61, 0x66, 0x73, 0x74, 0x7D, 0x7A, 0x89, 0x8E, 0x87, 0x80, 0x95, 0x92, 0x9B,
    0x9C, 0xB1, 0xB6, 0xBF, 0xB8, 0xAD, 0xAA, 0xA3, 0xA4, 0xF9, 0xFE, 0xF7, 0xF0, 0xE5, 0xE2,
    0xEB, 0xEC, 0xC1, 0xC6, 0xCF, 0xC8, 0xDD, 0xDA, 0xD3, 0xD4, 0x69, 0x6E, 0x67, 0x60, 0x75,
    0x72, 0x7B, 0x7C, 0x51, 0x56, 0x5F, 0x58, 0x4D, 0x4A, 0x43, 0x44, 0x19, 0x1E, 0x17, 0x10,
    0x05, 0x02, 0x0B, 0x0C, 0x21, 0x26, 0x2F, 0x28, 0x3D, 0x3A, 0x33, 0x34, 0x4E, 0x49, 0x40,
    0x47, 0x52, 0x55, 0x5C, 0x5B, 0x76, 0x71, 0x78, 0x7F, 0x6A, 0x6D, 0x64, 0x63, 0x3E, 0x39,
    0x30, 0x37, 0x22, 0x25, 0x2C, 0x2B, 0x06, 0x01, 0x08, 0x0F, 0x1A, 0x1D, 0x14, 0x13, 0xAE,
    0xA9, 0xA0, 0xA7, 0xB2, 0xB5, 0xBC, 0xBB, 0x96, 0x91, 0x98, 0x9F, 0x8A, 0x8D, 0x84, 0x83,
    0xDE, 0xD9, 0xD0, 0xD7, 0xC2, 0xC5, 0xCC, 0xCB, 0xE6, 0xE1, 0xE8, 0xEF, 0xFA, 0xFD, 0xF4,
    0xF3
  };

  @RequiresApi(26)
  private static class Api26 {
    private static void createNotificationChannel(
        NotificationManager notificationManager, String channelId, String channelName) {
      NotificationChannel channel =
          new NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW);
      if (Build.VERSION.SDK_INT <= 27) {
        // API 28+ will automatically hide the app icon 'badge' for notifications using
        // Notification.MediaStyle, but we have to manually hide it for APIs 26 (when badges were
        // added) and 27.
        channel.setShowBadge(false);
      }
      notificationManager.createNotificationChannel(channel);
    }
  }

  @RequiresApi(29)
  private static class Api29 {

    public static void startForeground(
        Service mediaSessionService,
        int notificationId,
        Notification notification,
        int foregroundServiceType,
        String foregroundServiceManifestType) {
      try {
        // startForeground() will throw if the service's foregroundServiceType is not defined.
        mediaSessionService.startForeground(notificationId, notification, foregroundServiceType);
      } catch (RuntimeException e) {
        Log.e(
            TAG,
            "The service must be declared with a foregroundServiceType that includes "
                + foregroundServiceManifestType);
        throw e;
      }
    }

    private Api29() {}
  }
}
