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
package androidx.media3.decoder.opus;

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;

import androidx.annotation.RestrictTo;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.MediaLibraryInfo;
import androidx.media3.common.util.LibraryLoader;
import androidx.media3.common.util.UnstableApi;
import org.jspecify.annotations.Nullable;

/** Configures and queries the underlying native library. */
@UnstableApi
public final class OpusLibrary {

  static {
    MediaLibraryInfo.registerModule("media3.decoder.opus");
  }

  private static final LibraryLoader LOADER =
      new LibraryLoader("opusV2JNI") {
        @Override
        protected void loadLibrary(String name) {
          System.loadLibrary(name);
        }
      };

  private static volatile @C.CryptoType int cryptoType = C.CRYPTO_TYPE_UNSUPPORTED;

  private OpusLibrary() {}

  /**
   * Override the names of the Opus native libraries. If an application wishes to call this method,
   * it must do so before calling any other method defined by this class, and before instantiating a
   * {@link LibopusAudioRenderer} instance.
   *
   * @param cryptoType The {@link C.CryptoType} for which the decoder library supports decrypting
   *     protected content, or {@link C#CRYPTO_TYPE_UNSUPPORTED} if the library does not support
   *     decryption.
   * @param libraries The names of the Opus native libraries.
   */
  public static void setLibraries(@C.CryptoType int cryptoType, String... libraries) {
    LOADER.setLibraries(libraries);
    OpusLibrary.cryptoType = cryptoType;
  }

  /** Returns whether the underlying library is available, loading it if necessary. */
  public static boolean isAvailable() {
    return LOADER.isAvailable();
  }

  /**
   * Overrides whether the underlying library is available for testing, or {@code null} to reset to
   * default behavior.
   *
   * <p>Passing {@code true} skips loading the native library, so it must only be used in Java-layer
   * unit tests (such as Robolectric tests) where code paths relying on native methods are not
   * invoked.
   *
   * @param isAvailable Whether the underlying library is available, or {@code null} to reset to
   *     default behavior.
   */
  @RestrictTo(LIBRARY_GROUP)
  @VisibleForTesting
  public static void setAvailableForTesting(@Nullable Boolean isAvailable) {
    LOADER.setAvailableForTesting(isAvailable);
  }

  /** Returns the version of the underlying library if available, or null otherwise. */
  public static @Nullable String getVersion() {
    return isAvailable() ? opusGetVersion() : null;
  }

  /** Returns whether the library supports the given {@link C.CryptoType}. */
  public static boolean supportsCryptoType(@C.CryptoType int cryptoType) {
    return cryptoType == C.CRYPTO_TYPE_NONE
        || (cryptoType != C.CRYPTO_TYPE_UNSUPPORTED && cryptoType == OpusLibrary.cryptoType);
  }

  public static native String opusGetVersion();

  public static native boolean opusIsSecureDecodeSupported();
}
