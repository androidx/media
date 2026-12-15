/*
 * Copyright 2026 The Android Open Source Project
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
package androidx.media3.datasource;

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;

import android.net.Uri;
import android.text.TextUtils;
import androidx.annotation.RestrictTo;
import com.google.common.base.Ascii;
import com.google.common.net.HttpHeaders;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Per-{@link HttpDataSource} cache for reusing resolved redirected {@link Uri} targets across
 * consecutive {@code GET} or {@code HEAD} requests to the same original {@link Uri}.
 */
@RestrictTo(LIBRARY_GROUP)
public final class RedirectedUriCache {

  private final boolean reuseRedirectedUri;

  private @Nullable Uri cachedOriginalUri;
  private @Nullable Uri cachedRedirectedUri;
  private boolean currentRequestHasSensitiveCrossOriginHeaders;
  private boolean usingReusedRedirectedUri;
  private boolean canClearOnZeroByteRead;

  /**
   * Creates an instance.
   *
   * @param reuseRedirectedUri Whether redirected {@link Uri} targets should be cached and reused.
   */
  public RedirectedUriCache(boolean reuseRedirectedUri) {
    this.reuseRedirectedUri = reuseRedirectedUri;
  }

  /**
   * Prepares an {@link HttpDataSource#open(DataSpec)} call and returns the {@link Uri} to request,
   * substituting the cached redirected {@link Uri} when eligible.
   *
   * @param dataSpec The original {@link DataSpec} passed to {@code open()}.
   * @param requestHeaders The merged request headers for the request.
   * @return The {@link Uri} to request.
   */
  public Uri prepareOpen(DataSpec dataSpec, Map<String, String> requestHeaders) {
    usingReusedRedirectedUri = false;
    canClearOnZeroByteRead = false;
    if (!reuseRedirectedUri || !isGetOrHead(dataSpec)) {
      currentRequestHasSensitiveCrossOriginHeaders = false;
      return dataSpec.uri;
    }
    boolean hasSensitiveHeaders = hasSensitiveCrossOriginHeaders(requestHeaders);
    if (cachedRedirectedUri != null
        && dataSpec.uri.equals(cachedOriginalUri)
        && (!hasSensitiveHeaders || isSameOrigin(dataSpec.uri, cachedRedirectedUri))) {
      currentRequestHasSensitiveCrossOriginHeaders = hasSensitiveHeaders;
      usingReusedRedirectedUri = true;
      return cachedRedirectedUri;
    }
    clear();
    currentRequestHasSensitiveCrossOriginHeaders = hasSensitiveHeaders;
    return dataSpec.uri;
  }

  /**
   * Records the resolved URL after a request opens successfully.
   *
   * @param originalDataSpec The original {@link DataSpec} passed to {@code open()}.
   * @param resolvedUrl The final resolved URL, or {@code null} if unknown.
   */
  public void onOpenSuccess(DataSpec originalDataSpec, @Nullable String resolvedUrl) {
    if (!reuseRedirectedUri || !isGetOrHead(originalDataSpec)) {
      currentRequestHasSensitiveCrossOriginHeaders = false;
      return;
    }
    if (TextUtils.isEmpty(resolvedUrl)) {
      clear();
      return;
    }
    Uri resolvedUri = Uri.parse(resolvedUrl);
    if (isSameHttpTarget(originalDataSpec.uri, resolvedUri)
        || (currentRequestHasSensitiveCrossOriginHeaders
            && !isSameOrigin(originalDataSpec.uri, resolvedUri))) {
      clear();
      return;
    }
    cachedOriginalUri = originalDataSpec.uri;
    cachedRedirectedUri = resolvedUri;
    currentRequestHasSensitiveCrossOriginHeaders = false;
    usingReusedRedirectedUri = false;
    canClearOnZeroByteRead = true;
  }

  /**
   * Updates cache state when opening fails.
   *
   * @param error The {@link Throwable} thrown while opening.
   */
  public void onOpenFailure(Throwable error) {
    if (usingReusedRedirectedUri && !isCausedByInterruption(error)) {
      clear();
    }
    currentRequestHasSensitiveCrossOriginHeaders = false;
    usingReusedRedirectedUri = false;
    canClearOnZeroByteRead = false;
  }

  /**
   * Updates cache state when reading fails.
   *
   * @param hasReadBytes Whether any bytes have been successfully read since opening.
   * @param error The {@link Throwable} thrown while reading.
   */
  public void onReadFailure(boolean hasReadBytes, Throwable error) {
    if (canClearOnZeroByteRead && !hasReadBytes && !isCausedByInterruption(error)) {
      clear();
    }
  }

  /** Resets per-open tracking state when the data source closes. */
  public void onClose() {
    currentRequestHasSensitiveCrossOriginHeaders = false;
    usingReusedRedirectedUri = false;
    canClearOnZeroByteRead = false;
  }

  /** Clears all cached redirect and per-open tracking state. */
  private void clear() {
    cachedOriginalUri = null;
    cachedRedirectedUri = null;
    currentRequestHasSensitiveCrossOriginHeaders = false;
    usingReusedRedirectedUri = false;
    canClearOnZeroByteRead = false;
  }

  private static boolean isSameOrigin(Uri uri1, Uri uri2) {
    @Nullable String scheme1 = uri1.getScheme();
    @Nullable String scheme2 = uri2.getScheme();
    @Nullable String host1 = uri1.getHost();
    @Nullable String host2 = uri2.getHost();
    if (TextUtils.isEmpty(scheme1)
        || TextUtils.isEmpty(scheme2)
        || TextUtils.isEmpty(host1)
        || TextUtils.isEmpty(host2)) {
      return false;
    }
    return Ascii.equalsIgnoreCase(scheme1, scheme2)
        && Ascii.equalsIgnoreCase(host1, host2)
        && getEffectivePort(scheme1, uri1.getPort()) == getEffectivePort(scheme2, uri2.getPort());
  }

  private static boolean isSameHttpTarget(Uri uri1, Uri uri2) {
    return isSameOrigin(uri1, uri2)
        && Objects.equals(getNormalizedEncodedPath(uri1), getNormalizedEncodedPath(uri2))
        && Objects.equals(uri1.getEncodedQuery(), uri2.getEncodedQuery());
  }

  private static boolean hasSensitiveCrossOriginHeaders(Map<String, String> requestHeaders) {
    for (String headerName : requestHeaders.keySet()) {
      if (isSensitiveCrossOriginHeader(headerName)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isCausedByInterruption(Throwable throwable) {
    if (Thread.currentThread().isInterrupted()) {
      return true;
    }
    @Nullable Throwable cause = throwable;
    while (cause != null) {
      if (cause instanceof InterruptedException
          || (cause instanceof InterruptedIOException
              && !(cause instanceof SocketTimeoutException))) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }

  private static boolean isGetOrHead(DataSpec dataSpec) {
    return dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET
        || dataSpec.httpMethod == DataSpec.HTTP_METHOD_HEAD;
  }

  private static boolean isSensitiveCrossOriginHeader(String headerName) {
    return Ascii.equalsIgnoreCase(HttpHeaders.AUTHORIZATION, headerName)
        || Ascii.equalsIgnoreCase(HttpHeaders.PROXY_AUTHORIZATION, headerName)
        || Ascii.equalsIgnoreCase(HttpHeaders.COOKIE, headerName)
        || Ascii.equalsIgnoreCase(HttpHeaders.HOST, headerName);
  }

  private static String getNormalizedEncodedPath(Uri uri) {
    @Nullable String encodedPath = uri.getEncodedPath();
    return TextUtils.isEmpty(encodedPath) ? "/" : encodedPath;
  }

  private static int getEffectivePort(String scheme, int port) {
    if (port != -1) {
      return port;
    }
    if (Ascii.equalsIgnoreCase("http", scheme)) {
      return 80;
    }
    if (Ascii.equalsIgnoreCase("https", scheme)) {
      return 443;
    }
    return -1;
  }
}
