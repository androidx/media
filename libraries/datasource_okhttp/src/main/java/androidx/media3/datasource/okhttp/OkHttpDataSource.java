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
package androidx.media3.datasource.okhttp;

import static androidx.media3.common.util.Util.castNonNull;
import static androidx.media3.datasource.HttpUtil.MAX_ERROR_RESPONSE_BODY_BYTES;
import static androidx.media3.datasource.HttpUtil.buildRangeRequestHeader;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.Math.min;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.MediaLibraryInfo;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceException;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.HttpUtil;
import androidx.media3.datasource.RedirectedUriCache;
import androidx.media3.datasource.RedirectedUriCache.PermanentRedirectTracker;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.UnexpectedEndOfInputTracker;
import com.google.common.base.Predicate;
import com.google.common.io.ByteStreams;
import com.google.common.net.HttpHeaders;
import com.google.common.util.concurrent.SettableFuture;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.jspecify.annotations.Nullable;

/**
 * An {@link HttpDataSource} that delegates to Square's {@link Call.Factory}.
 *
 * <p>Note: HTTP request headers will be set using all parameters passed via (in order of decreasing
 * priority) the {@code dataSpec}, {@link #setRequestProperty} and the default parameters used to
 * construct the instance.
 */
public class OkHttpDataSource extends BaseDataSource implements HttpDataSource {

  static {
    MediaLibraryInfo.registerModule("media3.datasource.okhttp");
  }

  /** {@link DataSource.Factory} for {@link OkHttpDataSource} instances. */
  public static final class Factory implements HttpDataSource.Factory {

    private final RequestProperties defaultRequestProperties;
    private final Call.Factory callFactory;

    private @Nullable String userAgent;
    private @Nullable TransferListener transferListener;
    private @Nullable CacheControl cacheControl;
    private @Nullable Predicate<String> contentTypePredicate;
    private boolean reuseRedirectedUri;

    /**
     * Creates an instance.
     *
     * @param callFactory A {@link Call.Factory} (typically an {@link OkHttpClient}) for use by the
     *     sources created by the factory.
     */
    public Factory(Call.Factory callFactory) {
      this.callFactory = callFactory;
      defaultRequestProperties = new RequestProperties();
    }

    @CanIgnoreReturnValue
    @UnstableApi
    @Override
    public final Factory setDefaultRequestProperties(Map<String, String> defaultRequestProperties) {
      this.defaultRequestProperties.clearAndSet(defaultRequestProperties);
      return this;
    }

    /**
     * Sets the user agent that will be used.
     *
     * <p>The default is {@code null}, which causes the default user agent of the underlying {@link
     * OkHttpClient} to be used.
     *
     * @param userAgent The user agent that will be used, or {@code null} to use the default user
     *     agent of the underlying {@link OkHttpClient}.
     * @return This factory.
     */
    @CanIgnoreReturnValue
    public Factory setUserAgent(@Nullable String userAgent) {
      this.userAgent = userAgent;
      return this;
    }

    /**
     * Sets the {@link CacheControl} that will be used.
     *
     * <p>The default is {@code null}.
     *
     * @param cacheControl The cache control that will be used.
     * @return This factory.
     */
    @CanIgnoreReturnValue
    @UnstableApi
    public Factory setCacheControl(@Nullable CacheControl cacheControl) {
      this.cacheControl = cacheControl;
      return this;
    }

    /**
     * Sets a content type {@link Predicate}. If a content type is rejected by the predicate then a
     * {@link HttpDataSource.InvalidContentTypeException} is thrown from {@link
     * OkHttpDataSource#open(DataSpec)}.
     *
     * <p>The default is {@code null}.
     *
     * @param contentTypePredicate The content type {@link Predicate}, or {@code null} to clear a
     *     predicate that was previously set.
     * @return This factory.
     */
    @CanIgnoreReturnValue
    @UnstableApi
    public Factory setContentTypePredicate(@Nullable Predicate<String> contentTypePredicate) {
      this.contentTypePredicate = contentTypePredicate;
      return this;
    }

    /**
     * Sets the {@link TransferListener} that will be used.
     *
     * <p>The default is {@code null}.
     *
     * <p>See {@link DataSource#addTransferListener(TransferListener)}.
     *
     * @param transferListener The listener that will be used.
     * @return This factory.
     */
    @CanIgnoreReturnValue
    @UnstableApi
    public Factory setTransferListener(@Nullable TransferListener transferListener) {
      this.transferListener = transferListener;
      return this;
    }

    /**
     * Sets whether each {@link OkHttpDataSource} instance created by this factory should remember
     * the resolved redirected {@link Uri} from a successful {@code GET} or {@code HEAD} request and
     * reuse it on immediately following {@link OkHttpDataSource#open(DataSpec)} calls for the same
     * original {@link Uri}.
     *
     * <p>This avoids repeating redirect hops on consecutive requests for the same resource (for
     * example, range requests or seeks within a media item), which can otherwise add latency or
     * resolve to a different target resource mid-playback (such as with dynamic ad insertion or
     * session-based redirects).
     *
     * <ul>
     *   <li>State is scoped strictly to each {@link OkHttpDataSource} instance (not shared across
     *       instances created by this factory), and is cleared when opening a different original
     *       {@link Uri} with {@code GET} or {@code HEAD}.
     *   <li>Only applies to {@link DataSpec#HTTP_METHOD_GET} and {@link DataSpec#HTTP_METHOD_HEAD}
     *       requests; requests using other HTTP methods neither reuse, clear, nor update the cached
     *       redirected {@link Uri}.
     *   <li>Cross-origin redirects are not cached or reused when the request includes sensitive
     *       headers ({@code Authorization}, {@code Proxy-Authorization}, {@code Cookie}, or {@code
     *       Host}), so requests use normal redirect handling on the original {@link Uri}.
     *   <li>If opening the reused redirected {@link Uri} fails (unless interrupted), the cached
     *       redirect is cleared and the failure is thrown so subsequent retries use the original
     *       {@link Uri}.
     *   <li>If a non-interruption failure occurs while reading, the cached redirect is cleared if
     *       no bytes have been read yet, whereas read failures after bytes have been read preserve
     *       it.
     *   <li>Reusing the final {@link Uri} directly bypasses intermediate redirect servers, so
     *       per-request CDN steering, redirect-time token refreshes, or {@code Set-Cookie} headers
     *       on intermediate redirects will not run until the cached redirect is cleared (for
     *       example, on failure or when opening a different original {@link Uri}).
     *   <li>Do not share a factory with this enabled across adaptive HLS/DASH manifest requests
     *       (for example, via {@code DefaultMediaSourceFactory}), because those components reuse a
     *       {@link DataSource} for periodic playlist reloads and may rely on temporary redirects
     *       for CDN steering or failover.
     * </ul>
     *
     * <p>The default is {@code false}. Even when {@code false}, cacheable permanent redirects
     * ({@code 301} and {@code 308}) are reused when {@link
     * Flags#FLAG_REUSE_PERMANENT_REDIRECTED_URI} is enabled.
     *
     * @param reuseRedirectedUri Whether to reuse the resolved redirected {@link Uri} on consecutive
     *     {@code GET}/{@code HEAD} requests for the same {@link Uri}.
     * @return This factory.
     */
    @CanIgnoreReturnValue
    @UnstableApi
    public Factory setReuseRedirectedUri(boolean reuseRedirectedUri) {
      this.reuseRedirectedUri = reuseRedirectedUri;
      return this;
    }

    @UnstableApi
    @Override
    public OkHttpDataSource createDataSource() {
      OkHttpDataSource dataSource =
          new OkHttpDataSource(
              callFactory,
              userAgent,
              cacheControl,
              defaultRequestProperties,
              contentTypePredicate,
              reuseRedirectedUri);
      if (transferListener != null) {
        dataSource.addTransferListener(transferListener);
      }
      return dataSource;
    }
  }

  private static final String TAG = "OkHttpDataSource";

  private final Call.Factory callFactory;
  private final RequestProperties requestProperties;

  private final @Nullable String userAgent;
  private final @Nullable CacheControl cacheControl;
  private final @Nullable RequestProperties defaultRequestProperties;
  private final @Nullable Predicate<String> contentTypePredicate;
  private final RedirectedUriCache redirectedUriCache;
  private final UnexpectedEndOfInputTracker unexpectedEndOfInputTracker;

  private @Nullable DataSpec dataSpec;
  private @Nullable Response response;
  private @Nullable InputStream responseByteStream;

  private boolean connectionEstablished;
  private long bytesToRead;
  private long bytesRead;

  private OkHttpDataSource(
      Call.Factory callFactory,
      @Nullable String userAgent,
      @Nullable CacheControl cacheControl,
      @Nullable RequestProperties defaultRequestProperties,
      @Nullable Predicate<String> contentTypePredicate,
      boolean reuseRedirectedUri) {
    super(/* isNetwork= */ true);
    this.callFactory = checkNotNull(callFactory);
    this.userAgent = userAgent;
    this.cacheControl = cacheControl;
    this.defaultRequestProperties = defaultRequestProperties;
    this.contentTypePredicate = contentTypePredicate;
    this.redirectedUriCache = new RedirectedUriCache(reuseRedirectedUri);
    this.unexpectedEndOfInputTracker = new UnexpectedEndOfInputTracker(TAG);
    this.requestProperties = new RequestProperties();
  }

  @UnstableApi
  @Override
  public @Nullable Uri getUri() {
    if (response != null) {
      return Uri.parse(response.request().url().toString());
    } else if (dataSpec != null) {
      return dataSpec.uri;
    } else {
      return null;
    }
  }

  @UnstableApi
  @Override
  public int getResponseCode() {
    return response == null ? -1 : response.code();
  }

  @UnstableApi
  @Override
  public Map<String, List<String>> getResponseHeaders() {
    return response == null ? Collections.emptyMap() : response.headers().toMultimap();
  }

  @UnstableApi
  @Override
  public void setRequestProperty(String name, String value) {
    checkNotNull(name);
    checkNotNull(value);
    requestProperties.set(name, value);
  }

  @UnstableApi
  @Override
  public void clearRequestProperty(String name) {
    checkNotNull(name);
    requestProperties.remove(name);
  }

  @UnstableApi
  @Override
  public void clearAllRequestProperties() {
    requestProperties.clear();
  }

  @UnstableApi
  @Override
  public long open(DataSpec dataSpec) throws HttpDataSourceException {
    try {
      return openInternal(dataSpec);
    } catch (HttpDataSourceException e) {
      redirectedUriCache.onOpenFailure(e);
      throw e;
    }
  }

  private long openInternal(DataSpec dataSpec) throws HttpDataSourceException {
    this.dataSpec = dataSpec;
    bytesRead = 0;
    bytesToRead = 0;
    unexpectedEndOfInputTracker.reset();
    transferInitializing(dataSpec);

    Map<String, String> requestHeaders = buildRequestHeaders(dataSpec);
    Uri requestUri = redirectedUriCache.prepareOpen(dataSpec, requestHeaders);
    @Nullable PermanentRedirectTracker permanentRedirectTracker =
        redirectedUriCache.createPermanentRedirectTracker(dataSpec);
    Request request = makeRequest(dataSpec, requestUri, requestHeaders);
    Response response;
    ResponseBody responseBody;
    Call call = callFactory.newCall(request);
    try {
      this.response = executeCall(call);
      response = this.response;
      responseBody = checkNotNull(response.body());
      responseByteStream = responseBody.byteStream();
    } catch (IOException e) {
      throw HttpDataSourceException.createForIOException(
          e, dataSpec, HttpDataSourceException.TYPE_OPEN);
    }

    if (permanentRedirectTracker != null) {
      recordPermanentRedirects(response, permanentRedirectTracker);
    }

    int responseCode = response.code();

    // Check for a valid response code.
    if (!response.isSuccessful()) {
      if (responseCode == 416) {
        long documentSize =
            HttpUtil.getDocumentSize(response.headers().get(HttpHeaders.CONTENT_RANGE));
        if (dataSpec.position == documentSize) {
          redirectedUriCache.onOpenSuccess(
              dataSpec, response.request().url().toString(), permanentRedirectTracker);
          connectionEstablished = true;
          transferStarted(dataSpec);
          return dataSpec.length != C.LENGTH_UNSET ? dataSpec.length : 0;
        }
      }

      Map<String, List<String>> headers = response.headers().toMultimap();
      byte[] errorResponseBody;
      try {
        errorResponseBody =
            ByteStreams.toByteArray(
                ByteStreams.limit(checkNotNull(responseByteStream), MAX_ERROR_RESPONSE_BODY_BYTES));
      } catch (IOException e) {
        errorResponseBody = Util.EMPTY_BYTE_ARRAY;
      } finally {
        closeConnectionQuietly();
      }
      @Nullable IOException cause =
          responseCode == 416
              ? new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
              : null;
      throw new InvalidResponseCodeException(
          responseCode, response.message(), cause, headers, dataSpec, errorResponseBody);
    }

    // Check for a valid content type.
    @Nullable MediaType mediaType = responseBody.contentType();
    String contentType = mediaType != null ? mediaType.toString() : "";
    if (contentTypePredicate != null && !contentTypePredicate.apply(contentType)) {
      closeConnectionQuietly();
      throw new InvalidContentTypeException(contentType, dataSpec);
    }

    // If we requested a range starting from a non-zero position and did not receive a 206, then
    // the server does not support partial requests. We'll need to manually skip to the requested
    // position.
    long bytesToSkip = responseCode != 206 && dataSpec.position != 0 ? dataSpec.position : 0;

    // Determine the length of the data to be read, after skipping.
    @Nullable String contentLengthHeader = response.header(HttpHeaders.CONTENT_LENGTH);
    long contentLength =
        HttpUtil.getContentLength(contentLengthHeader, response.header(HttpHeaders.CONTENT_RANGE));
    if (dataSpec.length != C.LENGTH_UNSET) {
      bytesToRead = dataSpec.length;
    } else {
      bytesToRead = contentLength != -1 ? (contentLength - bytesToSkip) : C.LENGTH_UNSET;
    }
    unexpectedEndOfInputTracker.onOpen(
        dataSpec,
        responseCode,
        contentLengthHeader,
        bytesToSkip,
        /* hasTransferEncoding= */ response.header(HttpHeaders.TRANSFER_ENCODING) != null);

    connectionEstablished = true;
    transferStarted(dataSpec);

    try {
      skipFully(bytesToSkip, dataSpec);
    } catch (HttpDataSourceException e) {
      closeConnectionQuietly();
      throw e;
    }

    redirectedUriCache.onOpenSuccess(
        dataSpec, response.request().url().toString(), permanentRedirectTracker);

    return bytesToRead;
  }

  private static void recordPermanentRedirects(
      Response response, PermanentRedirectTracker permanentRedirectTracker) {
    if (response.priorResponse() == null) {
      return;
    }
    List<Response> chain = new ArrayList<>();
    for (@Nullable Response current = response;
        current != null;
        current = current.priorResponse()) {
      chain.add(current);
    }
    for (int i = chain.size() - 1; i > 0; i--) {
      Response redirectResponse = chain.get(i);
      permanentRedirectTracker.onRedirect(
          redirectResponse.code(),
          redirectResponse.headers(HttpHeaders.CACHE_CONTROL),
          chain.get(i - 1).request().url().toString());
    }
  }

  @UnstableApi
  @Override
  public int read(byte[] buffer, int offset, int length) throws HttpDataSourceException {
    try {
      return readInternal(buffer, offset, length);
    } catch (IOException e) {
      redirectedUriCache.onReadFailure(/* hasReadBytes= */ bytesRead > 0, e);
      throw HttpDataSourceException.createForIOException(
          e, castNonNull(dataSpec), HttpDataSourceException.TYPE_READ);
    }
  }

  @UnstableApi
  @Override
  public void close() {
    if (connectionEstablished) {
      connectionEstablished = false;
      transferEnded();
      closeConnectionQuietly();
    }
    redirectedUriCache.onClose();
    response = null;
    dataSpec = null;
    unexpectedEndOfInputTracker.reset();
  }

  private Map<String, String> buildRequestHeaders(DataSpec dataSpec) {
    Map<String, String> headers = new HashMap<>();
    if (defaultRequestProperties != null) {
      headers.putAll(defaultRequestProperties.getSnapshot());
    }
    headers.putAll(requestProperties.getSnapshot());
    headers.putAll(dataSpec.httpRequestHeaders);
    return headers;
  }

  /** Establishes a connection. */
  private Request makeRequest(DataSpec dataSpec, Uri requestUri, Map<String, String> headers)
      throws HttpDataSourceException {
    long position = dataSpec.position;
    long length = dataSpec.length;

    @Nullable HttpUrl url = HttpUrl.parse(requestUri.toString());
    if (url == null) {
      throw new HttpDataSourceException(
          "Malformed URL",
          dataSpec,
          PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
          HttpDataSourceException.TYPE_OPEN);
    }

    Request.Builder builder = new Request.Builder().url(url);
    if (cacheControl != null) {
      builder.cacheControl(cacheControl);
    }

    for (Map.Entry<String, String> header : headers.entrySet()) {
      builder.header(header.getKey(), header.getValue());
    }

    @Nullable String rangeHeader = buildRangeRequestHeader(position, length);
    if (rangeHeader != null) {
      builder.addHeader(HttpHeaders.RANGE, rangeHeader);
    }
    if (userAgent != null) {
      builder.addHeader(HttpHeaders.USER_AGENT, userAgent);
    }
    if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
      builder.addHeader(HttpHeaders.ACCEPT_ENCODING, "identity");
    }

    @Nullable RequestBody requestBody = null;
    if (dataSpec.httpBody != null) {
      requestBody = RequestBody.create(dataSpec.httpBody);
    } else if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_POST) {
      // OkHttp requires a non-null body for POST requests.
      requestBody = RequestBody.create(Util.EMPTY_BYTE_ARRAY);
    }
    builder.method(dataSpec.getHttpMethodString(), requestBody);
    return builder.build();
  }

  /**
   * This method is an interrupt safe replacement of OkHttp Call.execute() which can get in bad
   * states if interrupted while writing to the shared connection socket.
   */
  private Response executeCall(Call call) throws IOException {
    SettableFuture<Response> future = SettableFuture.create();
    call.enqueue(
        new Callback() {
          @Override
          public void onFailure(Call call, IOException e) {
            future.setException(e);
          }

          @Override
          public void onResponse(Call call, Response response) {
            future.set(response);
          }
        });

    try {
      return future.get();
    } catch (InterruptedException e) {
      call.cancel();
      throw new InterruptedIOException();
    } catch (ExecutionException ee) {
      // Rethrow the IOException passed to onFailure so that callers can classify it by its type,
      // for example as a timeout.
      @Nullable Throwable cause = ee.getCause();
      if (cause instanceof IOException) {
        throw (IOException) cause;
      }
      throw new IOException(ee);
    }
  }

  /**
   * Attempts to skip the specified number of bytes in full.
   *
   * @param bytesToSkip The number of bytes to skip.
   * @param dataSpec The {@link DataSpec}.
   * @throws HttpDataSourceException If the thread is interrupted during the operation, or an error
   *     occurs while reading from the source, or if the data ended before skipping the specified
   *     number of bytes.
   */
  private void skipFully(long bytesToSkip, DataSpec dataSpec) throws HttpDataSourceException {
    if (bytesToSkip == 0) {
      return;
    }
    byte[] skipBuffer = new byte[4096];
    try {
      while (bytesToSkip > 0) {
        int readLength = (int) min(bytesToSkip, skipBuffer.length);
        int read = castNonNull(responseByteStream).read(skipBuffer, 0, readLength);
        if (Thread.currentThread().isInterrupted()) {
          throw new InterruptedIOException();
        }
        if (read == -1) {
          unexpectedEndOfInputTracker.onEndOfInput();
          throw new HttpDataSourceException(
              dataSpec,
              PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
              HttpDataSourceException.TYPE_OPEN);
        }
        bytesToSkip -= read;
        unexpectedEndOfInputTracker.onBytesRead(read);
        bytesTransferred(read);
      }
      return;
    } catch (IOException e) {
      if (e instanceof HttpDataSourceException) {
        throw (HttpDataSourceException) e;
      } else {
        throw new HttpDataSourceException(
            e,
            dataSpec,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            HttpDataSourceException.TYPE_OPEN);
      }
    }
  }

  /**
   * Reads up to {@code length} bytes of data and stores them into {@code buffer}, starting at index
   * {@code offset}.
   *
   * <p>This method blocks until at least one byte of data can be read, the end of the opened range
   * is detected, or an exception is thrown.
   *
   * @param buffer The buffer into which the read data should be stored.
   * @param offset The start offset into {@code buffer} at which data should be written.
   * @param readLength The maximum number of bytes to read.
   * @return The number of bytes read, or {@link C#RESULT_END_OF_INPUT} if the end of the opened
   *     range is reached.
   * @throws IOException If an error occurs reading from the source.
   */
  private int readInternal(byte[] buffer, int offset, int readLength) throws IOException {
    if (readLength == 0) {
      return 0;
    }
    if (bytesToRead != C.LENGTH_UNSET) {
      long bytesRemaining = bytesToRead - bytesRead;
      if (bytesRemaining == 0) {
        return C.RESULT_END_OF_INPUT;
      }
      readLength = (int) min(readLength, bytesRemaining);
    }

    int read = castNonNull(responseByteStream).read(buffer, offset, readLength);
    if (read == -1) {
      unexpectedEndOfInputTracker.onEndOfInput();
      return C.RESULT_END_OF_INPUT;
    }

    bytesRead += read;
    unexpectedEndOfInputTracker.onBytesRead(read);
    bytesTransferred(read);
    return read;
  }

  /** Closes the current connection quietly, if there is one. */
  private void closeConnectionQuietly() {
    if (response != null) {
      checkNotNull(response.body()).close();
    }
    responseByteStream = null;
  }
}
