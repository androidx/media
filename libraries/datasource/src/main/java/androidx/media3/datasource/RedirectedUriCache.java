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
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.Flags;
import com.google.common.base.Ascii;
import com.google.common.base.Splitter;
import com.google.common.net.HttpHeaders;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Per-{@link HttpDataSource} cache for reusing resolved redirected {@link Uri} targets across
 * consecutive {@code GET} or {@code HEAD} requests to the same original {@link Uri}.
 */
@RestrictTo(LIBRARY_GROUP)
public final class RedirectedUriCache {

  private static final Splitter COMMA_SPLITTER = Splitter.on(',').trimResults().omitEmptyStrings();

  /**
   * Returns whether {@code requestHeaders} contains headers that should not be forwarded across
   * origins ({@code Authorization}, {@code Proxy-Authorization}, {@code Cookie}, or {@code Host}).
   */
  public static boolean hasSensitiveCrossOriginHeaders(Map<String, String> requestHeaders) {
    for (String headerName : requestHeaders.keySet()) {
      if (isSensitiveCrossOriginHeader(headerName)) {
        return true;
      }
    }
    return false;
  }

  private final boolean reuseRedirectedUri;

  private @Nullable Uri cachedOriginalUri;
  private @Nullable Uri cachedRedirectedUri;
  private boolean currentRequestHasSensitiveCrossOriginHeaders;
  private boolean usingReusedRedirectedUri;
  private boolean canClearOnZeroByteRead;

  /**
   * Creates an instance.
   *
   * @param reuseRedirectedUri Whether all redirected {@link Uri} targets (including temporary
   *     redirects) should be cached and reused. Even when {@code false}, cacheable permanent
   *     redirects ({@code 301} and {@code 308}) are cached and reused when {@link
   *     Flags#FLAG_REUSE_PERMANENT_REDIRECTED_URI} is enabled.
   */
  public RedirectedUriCache(boolean reuseRedirectedUri) {
    this.reuseRedirectedUri = reuseRedirectedUri;
  }

  /**
   * Creates a {@link PermanentRedirectTracker} for the current open call if permanent redirect
   * reuse is active for {@code dataSpec}, or returns {@code null} otherwise. Must be called after
   * {@link #prepareOpen}.
   */
  public @Nullable PermanentRedirectTracker createPermanentRedirectTracker(DataSpec dataSpec) {
    if (reuseRedirectedUri
        || !Flags.isEnabled(Flags.FLAG_REUSE_PERMANENT_REDIRECTED_URI)
        || !isGetOrHead(dataSpec)) {
      return null;
    }
    return new PermanentRedirectTracker(usingReusedRedirectedUri ? cachedRedirectedUri : null);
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
    if (!isGetOrHead(dataSpec)
        || (!reuseRedirectedUri && !Flags.isEnabled(Flags.FLAG_REUSE_PERMANENT_REDIRECTED_URI))) {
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
   * Records the resolved URL or tracked permanent-redirect target after a request opens
   * successfully.
   *
   * @param originalDataSpec The original {@link DataSpec} passed to {@code open()}.
   * @param resolvedUrl The final resolved URL, or {@code null} if unknown.
   * @param permanentRedirectTracker The {@link PermanentRedirectTracker} for the open call, or
   *     {@code null} if permanent redirect tracking was not active.
   */
  public void onOpenSuccess(
      DataSpec originalDataSpec,
      @Nullable String resolvedUrl,
      @Nullable PermanentRedirectTracker permanentRedirectTracker) {
    if ((!reuseRedirectedUri && !Flags.isEnabled(Flags.FLAG_REUSE_PERMANENT_REDIRECTED_URI))
        || !isGetOrHead(originalDataSpec)) {
      currentRequestHasSensitiveCrossOriginHeaders = false;
      return;
    }
    @Nullable Uri targetToCache;
    if (reuseRedirectedUri) {
      if (TextUtils.isEmpty(resolvedUrl)) {
        clear();
        return;
      }
      targetToCache = Uri.parse(resolvedUrl);
    } else {
      targetToCache = permanentRedirectTracker != null ? permanentRedirectTracker.targetUri : null;
    }
    if (targetToCache == null
        || isSameHttpTarget(originalDataSpec.uri, targetToCache)
        || (currentRequestHasSensitiveCrossOriginHeaders
            && !isSameOrigin(originalDataSpec.uri, targetToCache))) {
      clear();
      return;
    }
    cachedOriginalUri = originalDataSpec.uri;
    cachedRedirectedUri = targetToCache;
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

  /**
   * Returns whether an HTTP response with {@code responseCode} and {@code cacheControlHeaders} is a
   * cacheable permanent redirect ({@code 301} or {@code 308}) per RFC 9110 and RFC 9111.
   *
   * <p>Positive {@code max-age} lifetimes and {@code Expires} headers are intentionally not tracked
   * because redirect caching is scoped to a single {@code DataSource} instance.
   *
   * @param responseCode The HTTP response status code.
   * @param cacheControlHeaders The {@link HttpHeaders#CACHE_CONTROL} header values, or {@code null}
   *     if absent.
   * @return {@code true} if {@code responseCode} is {@code 301} or {@code 308} and {@code
   *     Cache-Control} does not prohibit caching ({@code no-store}, {@code no-cache}, or {@code
   *     max-age<=0}).
   */
  @VisibleForTesting
  /* package */ static boolean isCacheablePermanentRedirect(
      int responseCode, @Nullable List<String> cacheControlHeaders) {
    return (responseCode == 301 || responseCode == 308)
        && isCacheableCacheControl(cacheControlHeaders);
  }

  private static boolean isCacheablePermanentRedirect(
      int responseCode, Map<? extends @Nullable String, List<String>> responseHeaders) {
    if (responseCode != 301 && responseCode != 308) {
      return false;
    }
    for (Map.Entry<? extends @Nullable String, List<String>> entry : responseHeaders.entrySet()) {
      @Nullable String key = entry.getKey();
      if (key != null
          && Ascii.equalsIgnoreCase(HttpHeaders.CACHE_CONTROL, key)
          && !isCacheableCacheControl(entry.getValue())) {
        return false;
      }
    }
    return true;
  }

  private static boolean isCacheableCacheControl(@Nullable List<String> cacheControlHeaders) {
    if (cacheControlHeaders == null || cacheControlHeaders.isEmpty()) {
      return true;
    }
    for (@Nullable String headerValue : cacheControlHeaders) {
      if (TextUtils.isEmpty(headerValue)) {
        continue;
      }
      for (String rawDirective : COMMA_SPLITTER.split(headerValue)) {
        String directive = Ascii.toLowerCase(rawDirective);
        int equalsIndex = directive.indexOf('=');
        String name = equalsIndex == -1 ? directive : directive.substring(0, equalsIndex).trim();
        if (name.equals("no-store") || name.equals("no-cache")) {
          return false;
        }
        if (equalsIndex != -1 && name.equals("max-age")) {
          String value = directive.substring(equalsIndex + 1).trim();
          if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1).trim();
          }
          try {
            if (Long.parseLong(value) <= 0) {
              return false;
            }
          } catch (NumberFormatException ignored) {
            // Ignore malformed directive values.
          }
        }
      }
    }
    return true;
  }

  /** Tracks the longest contiguous prefix of cacheable permanent redirects for an open call. */
  public static final class PermanentRedirectTracker {

    private volatile @Nullable Uri targetUri;
    private volatile boolean stopped;

    private PermanentRedirectTracker(@Nullable Uri initialTargetUri) {
      this.targetUri = initialTargetUri;
    }

    /**
     * Records a redirect hop from its response headers.
     *
     * @param responseCode The HTTP redirect status code.
     * @param responseHeaders The response headers map.
     * @param nextUrl The resolved next URL.
     */
    public void onRedirect(
        int responseCode,
        Map<? extends @Nullable String, List<String>> responseHeaders,
        String nextUrl) {
      if (stopped) {
        return;
      }
      recordRedirect(isCacheablePermanentRedirect(responseCode, responseHeaders), nextUrl);
    }

    /**
     * Records a redirect hop from its {@link HttpHeaders#CACHE_CONTROL} header values.
     *
     * @param responseCode The HTTP redirect status code.
     * @param cacheControlHeaders The {@link HttpHeaders#CACHE_CONTROL} header values, or {@code
     *     null}.
     * @param nextUrl The resolved next URL.
     */
    public void onRedirect(
        int responseCode, @Nullable List<String> cacheControlHeaders, String nextUrl) {
      if (stopped) {
        return;
      }
      recordRedirect(isCacheablePermanentRedirect(responseCode, cacheControlHeaders), nextUrl);
    }

    @VisibleForTesting
    /* package */ @Nullable Uri getTargetUri() {
      return targetUri;
    }

    private void recordRedirect(boolean isCacheablePermanent, String nextUrl) {
      if (isCacheablePermanent && !TextUtils.isEmpty(nextUrl)) {
        targetUri = Uri.parse(nextUrl);
      } else {
        stopped = true;
      }
    }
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
