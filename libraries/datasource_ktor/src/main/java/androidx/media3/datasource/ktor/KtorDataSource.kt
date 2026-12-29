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
package androidx.media3.datasource.ktor

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.RedirectedUriCache
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.UnexpectedEndOfInputTracker
import com.google.common.base.Predicate
import com.google.common.collect.ImmutableSortedSet
import com.google.common.collect.Maps
import com.google.common.net.HttpHeaders
import com.google.errorprone.annotations.CanIgnoreReturnValue
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpResponseRedirectEvent
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.headers
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ClosedByteChannelException
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking

/**
 * An [HttpDataSource] that delegates to Ktor's [HttpClient].
 *
 * Note: HTTP request headers will be set using all parameters passed via (in order of decreasing
 * priority) the `dataSpec`, [setRequestProperty] and the default parameters used to construct the
 * instance.
 */
@UnstableApi
class KtorDataSource
private constructor(
  private val httpClient: HttpClient,
  private val userAgent: String?,
  private val defaultRequestProperties: HttpDataSource.RequestProperties?,
  private val contentTypePredicate: Predicate<String>?,
  private val requestProperties: HttpDataSource.RequestProperties,
  reuseRedirectedUri: Boolean,
) : BaseDataSource(/* isNetwork= */ true), HttpDataSource {

  private val unexpectedEndOfInputTracker = UnexpectedEndOfInputTracker(TAG)

  private var dataSpec: DataSpec? = null
  private var response: HttpResponse? = null
  private var responseChannel: ByteReadChannel? = null
  private var connectionEstablished = false
  private var bytesToRead: Long = 0
  private var bytesRead: Long = 0
  private val redirectedUriCache = RedirectedUriCache(reuseRedirectedUri)

  override fun getUri(): Uri? =
    this.response?.request?.url?.let { Uri.parse(it.toString()) } ?: this.dataSpec?.uri

  override fun getResponseCode(): Int = response?.status?.value ?: -1

  override fun getResponseHeaders(): Map<String, List<String>> {
    val headers = response?.headers ?: return emptyMap()
    return Maps.asMap<String, List<String>>(
      // TODO(https://youtrack.jetbrains.com/issue/KTOR-10004): Remove this copy when Ktor's
      // Headers.names() returns a case-insensitive set again.
      ImmutableSortedSet.copyOf(String.CASE_INSENSITIVE_ORDER, headers.names())
    ) { name ->
      headers.getAll(name) as List<String>
    }
  }

  override fun setRequestProperty(name: String, value: String) = requestProperties.set(name, value)

  override fun clearRequestProperty(name: String) = requestProperties.remove(name)

  override fun clearAllRequestProperties() = requestProperties.clear()

  @Throws(HttpDataSource.HttpDataSourceException::class)
  override fun open(dataSpec: DataSpec): Long {
    return try {
      openInternal(dataSpec)
    } catch (e: HttpDataSource.HttpDataSourceException) {
      redirectedUriCache.onOpenFailure(e)
      throw e
    }
  }

  @Throws(HttpDataSource.HttpDataSourceException::class)
  private fun openInternal(dataSpec: DataSpec): Long {
    this.dataSpec = dataSpec
    bytesRead = 0
    bytesToRead = 0
    unexpectedEndOfInputTracker.reset()
    transferInitializing(dataSpec)

    val requestHeaders = buildRequestHeaders(dataSpec)
    val requestUri = redirectedUriCache.prepareOpen(dataSpec, requestHeaders)
    val urlString = requestUri.toString()
    val scheme = requestUri.scheme
    if (scheme == null || !scheme.lowercase().startsWith("http")) {
      throw HttpDataSource.HttpDataSourceException(
        "Malformed URL",
        dataSpec,
        PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    }

    val permanentRedirectTracker = redirectedUriCache.createPermanentRedirectTracker(dataSpec)
    var redirectSubscription: DisposableHandle? = null
    val httpResponse: HttpResponse
    val channel: ByteReadChannel
    try {
      runBlocking {
        val requestBuilder =
          HttpRequestBuilder().apply {
            url(urlString)

            headers {
              for ((key, value) in requestHeaders) {
                set(key, value)
              }

              val rangeHeader = HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)
              rangeHeader?.let { set(HttpHeaders.RANGE, rangeHeader) }

              userAgent?.let { set(HttpHeaders.USER_AGENT, userAgent) }

              if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
                set(HttpHeaders.ACCEPT_ENCODING, "identity")
              }
            }

            method =
              when (dataSpec.httpMethod) {
                DataSpec.HTTP_METHOD_GET -> HttpMethod.Get
                DataSpec.HTTP_METHOD_POST -> HttpMethod.Post
                DataSpec.HTTP_METHOD_HEAD -> HttpMethod.Head
                else -> HttpMethod.Get
              }

            dataSpec.httpBody?.let { setBody(it) }
          }
        var pendingRedirectStatusCode = 0
        var pendingRedirectCacheControl: List<String> = emptyList()
        if (permanentRedirectTracker != null) {
          val executionJob = requestBuilder.executionContext
          // httpClient.monitor is shared across requests, so filter to this request's job tree.
          // Each redirect hop is buffered until the next redirect or final response because
          // HttpResponseRedirectEvent exposes the hop's source URL rather than its resolved target.
          redirectSubscription =
            httpClient.monitor.subscribe(HttpResponseRedirectEvent) { redirectResponse ->
              val responseJob = redirectResponse.coroutineContext[Job] ?: return@subscribe
              if (!isDescendantJob(executionJob, responseJob)) {
                return@subscribe
              }
              if (pendingRedirectStatusCode != 0) {
                permanentRedirectTracker.onRedirect(
                  pendingRedirectStatusCode,
                  pendingRedirectCacheControl,
                  redirectResponse.request.url.toString(),
                )
              }
              pendingRedirectStatusCode = redirectResponse.status.value
              pendingRedirectCacheControl =
                redirectResponse.headers.getAll(HttpHeaders.CACHE_CONTROL).orEmpty()
            }
        }
        httpResponse = httpClient.prepareRequest(requestBuilder).body<HttpResponse>()
        if (permanentRedirectTracker != null && pendingRedirectStatusCode != 0) {
          permanentRedirectTracker.onRedirect(
            pendingRedirectStatusCode,
            pendingRedirectCacheControl,
            httpResponse.request.url.toString(),
          )
        }
        channel = httpResponse.bodyAsChannel()
      }
      this.response = httpResponse
      this.responseChannel = channel
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw createHttpDataSourceException(
        e,
        dataSpec,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    } catch (e: CancellationException) {
      throw createHttpDataSourceException(
        e,
        dataSpec,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    } catch (e: IOException) {
      throw createHttpDataSourceException(
        e,
        dataSpec,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    } finally {
      redirectSubscription?.dispose()
    }

    val responseCode = httpResponse.status.value

    if (responseCode !in 200..299) {
      if (responseCode == 416) {
        val contentRange = httpResponse.headers[HttpHeaders.CONTENT_RANGE]
        val documentSize = HttpUtil.getDocumentSize(contentRange)
        if (dataSpec.position == documentSize) {
          redirectedUriCache.onOpenSuccess(
            dataSpec,
            httpResponse.request.url.toString(),
            permanentRedirectTracker,
          )
          connectionEstablished = true
          transferStarted(dataSpec)
          return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else 0
        }
      }

      val headers = getResponseHeaders()
      val errorResponseBody: ByteArray =
        try {
          runBlocking {
            val ch = responseChannel ?: return@runBlocking Util.EMPTY_BYTE_ARRAY
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!ch.isClosedForRead && output.size() < HttpUtil.MAX_ERROR_RESPONSE_BODY_BYTES) {
              val remaining = HttpUtil.MAX_ERROR_RESPONSE_BODY_BYTES - output.size()
              val read = ch.readAvailable(buffer, 0, min(buffer.size, remaining))
              if (read < 0) {
                break
              }
              if (read > 0) {
                output.write(buffer, 0, read)
              }
            }
            val bytes = output.toByteArray()
            if (bytes.isNotEmpty()) bytes else Util.EMPTY_BYTE_ARRAY
          }
        } catch (_: Exception) {
          Util.EMPTY_BYTE_ARRAY
        } finally {
          closeConnectionQuietly()
        }

      val cause: IOException? =
        if (responseCode == 416) {
          DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        } else {
          null
        }

      throw HttpDataSource.InvalidResponseCodeException(
        responseCode,
        httpResponse.status.description,
        cause,
        headers,
        dataSpec,
        errorResponseBody,
      )
    }

    val contentType = httpResponse.contentType()?.toString() ?: ""
    if (contentTypePredicate != null && !contentTypePredicate.apply(contentType)) {
      closeConnectionQuietly()
      throw HttpDataSource.InvalidContentTypeException(contentType, dataSpec)
    }

    val bytesToSkip = if (responseCode != 206 && dataSpec.position != 0L) dataSpec.position else 0L

    val contentLengthHeader = httpResponse.headers[HttpHeaders.CONTENT_LENGTH]
    val contentLength =
      HttpUtil.getContentLength(
        contentLengthHeader,
        httpResponse.headers[HttpHeaders.CONTENT_RANGE],
      )
    if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
      bytesToRead = dataSpec.length
    } else {
      bytesToRead =
        if (contentLength != C.LENGTH_UNSET.toLong()) contentLength - bytesToSkip
        else C.LENGTH_UNSET.toLong()
    }
    unexpectedEndOfInputTracker.onOpen(
      dataSpec,
      responseCode,
      contentLengthHeader,
      bytesToSkip,
      /* hasTransferEncoding= */ HttpHeaders.TRANSFER_ENCODING in httpResponse.headers,
    )

    connectionEstablished = true
    transferStarted(dataSpec)

    try {
      runBlocking { skipFully(bytesToSkip, dataSpec) }
    } catch (e: HttpDataSource.HttpDataSourceException) {
      closeConnectionQuietly()
      throw e
    } catch (e: InterruptedException) {
      closeConnectionQuietly()
      Thread.currentThread().interrupt()
      throw createHttpDataSourceException(
        e,
        dataSpec,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    } catch (e: CancellationException) {
      closeConnectionQuietly()
      throw createHttpDataSourceException(
        e,
        dataSpec,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    }

    redirectedUriCache.onOpenSuccess(
      dataSpec,
      httpResponse.request.url.toString(),
      permanentRedirectTracker,
    )

    return bytesToRead
  }

  @Throws(HttpDataSource.HttpDataSourceException::class)
  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    return try {
      runBlocking { readInternal(buffer, offset, length) }
    } catch (e: Exception) {
      if (e is InterruptedException) {
        Thread.currentThread().interrupt()
      }
      val exception =
        createHttpDataSourceException(
          e,
          dataSpec!!,
          HttpDataSource.HttpDataSourceException.TYPE_READ,
        )
      redirectedUriCache.onReadFailure(/* hasReadBytes= */ bytesRead > 0, exception)
      throw exception
    }
  }

  override fun close() {
    if (connectionEstablished) {
      connectionEstablished = false
      transferEnded()
      closeConnectionQuietly()
    }
    redirectedUriCache.onClose()
    response = null
    dataSpec = null
    unexpectedEndOfInputTracker.reset()
  }

  @Throws(HttpDataSource.HttpDataSourceException::class)
  private suspend fun skipFully(bytesToSkip: Long, dataSpec: DataSpec) {
    if (bytesToSkip == 0L) return

    val skipBuffer = ByteArray(4096)
    var remaining = bytesToSkip

    try {
      val channel = responseChannel ?: throw IOException("Channel closed")
      while (remaining > 0) {
        val readLength = min(remaining.toInt(), skipBuffer.size)
        val read = channel.readAvailable(skipBuffer, 0, readLength)

        if (read < 0) {
          // readAvailable also returns -1 if the channel was closed because of an error (e.g. the
          // connection was lost before the end of the response body), so rethrow the cause if
          // present.
          channel.closedCause?.let { throw it }
          unexpectedEndOfInputTracker.onEndOfInput()
          throw HttpDataSource.HttpDataSourceException(
            dataSpec,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
          )
        }

        remaining -= read
        unexpectedEndOfInputTracker.onBytesRead(read.toLong())
        bytesTransferred(read)
      }
    } catch (e: IOException) {
      throw createHttpDataSourceException(
        e,
        dataSpec,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    }
  }

  private fun createHttpDataSourceException(
    e: Throwable,
    dataSpec: DataSpec,
    type: @HttpDataSource.HttpDataSourceException.Type Int,
  ): HttpDataSource.HttpDataSourceException {
    var cause: Throwable? = e
    while (
      cause is CancellationException ||
        (cause is ClosedByteChannelException && cause.cause is IOException)
    ) {
      cause = cause.cause
    }
    return when (cause) {
      is HttpDataSource.HttpDataSourceException -> cause
      is IOException ->
        HttpDataSource.HttpDataSourceException.createForIOException(cause, dataSpec, type)
      else ->
        if (e is CancellationException || e is InterruptedException) {
          HttpDataSource.HttpDataSourceException.createForIOException(
            InterruptedIOException(e.message).apply { initCause(e) },
            dataSpec,
            type,
          )
        } else {
          HttpDataSource.HttpDataSourceException(
            e.message ?: "Unknown error",
            IOException(e),
            dataSpec,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            type,
          )
        }
    }
  }

  @Throws(IOException::class)
  private suspend fun readInternal(buffer: ByteArray, offset: Int, readLength: Int): Int {
    if (readLength == 0) return 0

    if (bytesToRead != C.LENGTH_UNSET.toLong()) {
      val bytesRemaining = bytesToRead - bytesRead
      if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

      val actualReadLength = min(readLength.toLong(), bytesRemaining).toInt()
      return readFromChannel(buffer, offset, actualReadLength)
    }

    return readFromChannel(buffer, offset, readLength)
  }

  @Throws(IOException::class)
  private suspend fun readFromChannel(buffer: ByteArray, offset: Int, readLength: Int): Int {
    val channel = responseChannel ?: return C.RESULT_END_OF_INPUT
    val read = channel.readAvailable(buffer, offset, readLength)

    if (read < 0) {
      // readAvailable also returns -1 if the channel was closed because of an error (e.g. the
      // connection was lost before the end of the response body), so rethrow the cause if present.
      channel.closedCause?.let { throw it }
      unexpectedEndOfInputTracker.onEndOfInput()
      return C.RESULT_END_OF_INPUT
    }

    bytesRead += read
    unexpectedEndOfInputTracker.onBytesRead(read.toLong())
    bytesTransferred(read)
    return read
  }

  private fun closeConnectionQuietly() {
    responseChannel?.cancel(null)
    responseChannel = null
  }

  private fun buildRequestHeaders(dataSpec: DataSpec): Map<String, String> {
    val requestHeaders = HashMap<String, String>()
    defaultRequestProperties?.snapshot?.let { properties -> requestHeaders.putAll(properties) }
    requestHeaders.putAll(requestProperties.snapshot)
    requestHeaders.putAll(dataSpec.httpRequestHeaders)
    return requestHeaders
  }

  /**
   * [androidx.media3.datasource.DataSource.Factory] for [KtorDataSource] instances.
   *
   * @param httpClient A [HttpClient] for use by the sources created by the factory.
   * @param userAgent The user agent that will be used for requests. The default is `null`, which
   *   causes the default user agent of the underlying [HttpClient] to be used.
   * @param contentTypePredicate An optional content type [Predicate]. If a content type is rejected
   *   by the predicate then a [HttpDataSource.InvalidContentTypeException] is thrown from
   *   [KtorDataSource.open].
   * @param transferListener An optional transfer listener. See
   *   [androidx.media3.datasource.DataSource.addTransferListener].
   * @param reuseRedirectedUri Whether each [KtorDataSource] instance created by this factory should
   *   remember the resolved redirected [Uri] from a successful `GET` or `HEAD` request and reuse it
   *   on immediately following [KtorDataSource.open] calls for the same original [Uri]. This avoids
   *   repeating redirect hops on consecutive requests for the same resource (for example, range
   *   requests or seeks within a media item), which can otherwise add latency or resolve to a
   *   different target resource mid-playback (such as with dynamic ad insertion or session-based
   *   redirects):
   *     - State is scoped strictly to each [KtorDataSource] instance (not shared across instances
   *       created by this factory), and is cleared when opening a different original [Uri] with
   *       `GET` or `HEAD`.
   *     - Only applies to [DataSpec.HTTP_METHOD_GET] and [DataSpec.HTTP_METHOD_HEAD] requests;
   *       requests using other HTTP methods neither reuse, clear, nor update the cached redirected
   *       [Uri].
   *     - Cross-origin redirects are not cached or reused when the request includes sensitive
   *       headers (`Authorization`, `Proxy-Authorization`, `Cookie`, or `Host`), so requests use
   *       normal redirect handling on the original [Uri].
   *     - If opening the reused redirected [Uri] fails (unless interrupted), the cached redirect is
   *       cleared and the failure is thrown so subsequent retries use the original [Uri].
   *     - If a non-interruption failure occurs while reading, the cached redirect is cleared if no
   *       bytes have been read yet, whereas read failures after bytes have been read preserve it.
   *     - Reusing the final [Uri] directly bypasses intermediate redirect servers, so per-request
   *       CDN steering, redirect-time token refreshes, or `Set-Cookie` headers on intermediate
   *       redirects will not run until the cached redirect is cleared (for example, on failure or
   *       when opening a different original [Uri]).
   *     - Do not share a factory with this enabled across adaptive HLS/DASH manifest requests (for
   *       example, via `DefaultMediaSourceFactory`), because those components reuse a
   *       [androidx.media3.datasource.DataSource] for periodic playlist reloads and may rely on
   *       temporary redirects for CDN steering or failover.
   *     - The default is `false`. Even when `false`, cacheable permanent redirects (`301` and
   *       `308`) are reused when [androidx.media3.common.Flags.FLAG_REUSE_PERMANENT_REDIRECTED_URI]
   *       is enabled.
   */
  class Factory
  @JvmOverloads
  constructor(
    private val httpClient: HttpClient,
    private val userAgent: String? = null,
    private val contentTypePredicate: Predicate<String>? = null,
    private val transferListener: TransferListener? = null,
    private val reuseRedirectedUri: Boolean = false,
  ) : HttpDataSource.Factory {

    private val defaultRequestProperties = HttpDataSource.RequestProperties()

    @CanIgnoreReturnValue
    override fun setDefaultRequestProperties(
      defaultRequestProperties: Map<String, String>
    ): Factory {
      this.defaultRequestProperties.clearAndSet(defaultRequestProperties)
      return this
    }

    override fun createDataSource(): KtorDataSource {
      val client = httpClient
      val dataSource =
        KtorDataSource(
          client,
          userAgent,
          defaultRequestProperties,
          contentTypePredicate,
          HttpDataSource.RequestProperties(),
          reuseRedirectedUri,
        )
      transferListener?.let { dataSource.addTransferListener(it) }
      return dataSource
    }
  }

  companion object {
    private const val TAG = "KtorDataSource"

    private fun isDescendantJob(root: Job, target: Job): Boolean =
      root === target || root.children.any { isDescendantJob(it, target) }

    init {
      MediaLibraryInfo.registerModule("media3.datasource.ktor")
    }
  }
}
