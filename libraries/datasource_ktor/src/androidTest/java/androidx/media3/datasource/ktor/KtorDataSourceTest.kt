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
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ConditionVariable
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.test.utils.TestUtil
import com.google.common.net.HttpHeaders
import com.google.common.truth.Truth.assertThat
import com.google.testing.junit.testparameterinjector.TestParameter
import com.google.testing.junit.testparameterinjector.TestParameterInjector
import com.google.testing.junit.testparameterinjector.TestParameterValuesProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.android.Android
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.statement.HttpResponse
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(TestParameterInjector::class)
class KtorDataSourceTest(
  @TestParameter(valuesProvider = ClientEngineFactoryProvider::class)
  private val httpClientEngineFactory: HttpClientEngineFactory<*>
) {

  private class ClientEngineFactoryProvider : TestParameterValuesProvider() {
    override fun provideValues(context: Context?): List<*>? {
      return listOf(value(Android).withName("Android"), value(OkHttp).withName("OkHttp"))
    }
  }

  private val mockWebServer = MockWebServer()

  private lateinit var httpClient: HttpClient
  private lateinit var dataSource: KtorDataSource

  @Before
  fun setUp() {
    mockWebServer.start()
  }

  @After
  fun tearDown() {
    if (::dataSource.isInitialized) dataSource.close()
    if (::httpClient.isInitialized) httpClient.close()
    mockWebServer.close()
  }

  @Test
  fun open_setsCorrectHeaders() {
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse())

    val propertyFromFactory = "fromFactory"
    val defaultRequestProperties = HashMap<String, String>()
    defaultRequestProperties["0"] = propertyFromFactory
    defaultRequestProperties["1"] = propertyFromFactory
    defaultRequestProperties["2"] = propertyFromFactory
    defaultRequestProperties["4"] = propertyFromFactory

    dataSource =
      KtorDataSource.Factory(httpClient)
        .setDefaultRequestProperties(defaultRequestProperties)
        .createDataSource()

    val propertyFromSetter = "fromSetter"
    dataSource.setRequestProperty("1", propertyFromSetter)
    dataSource.setRequestProperty("2", propertyFromSetter)
    dataSource.setRequestProperty("3", propertyFromSetter)
    dataSource.setRequestProperty("5", propertyFromSetter)

    val propertyFromDataSpec = "fromDataSpec"
    val dataSpecRequestProperties = HashMap<String, String>()
    dataSpecRequestProperties["2"] = propertyFromDataSpec
    dataSpecRequestProperties["3"] = propertyFromDataSpec
    dataSpecRequestProperties["4"] = propertyFromDataSpec
    dataSpecRequestProperties["6"] = propertyFromDataSpec

    val dataSpec =
      DataSpec.Builder()
        .setUri(mockWebServer.url("/test-path").toString())
        .setHttpRequestHeaders(dataSpecRequestProperties)
        .build()

    assertThat(dataSource.open(dataSpec)).isEqualTo(0)

    val headers =
      checkNotNull(mockWebServer.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }
        .headers
    assertThat(headers["0"]).isEqualTo(propertyFromFactory)
    assertThat(headers["1"]).isEqualTo(propertyFromSetter)
    assertThat(headers["2"]).isEqualTo(propertyFromDataSpec)
    assertThat(headers["3"]).isEqualTo(propertyFromDataSpec)
    assertThat(headers["4"]).isEqualTo(propertyFromDataSpec)
    assertThat(headers["5"]).isEqualTo(propertyFromSetter)
    assertThat(headers["6"]).isEqualTo(propertyFromDataSpec)
  }

  @Test
  fun open_invalidResponseCode() {
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse(code = 404, body = "failure msg"))

    dataSource = KtorDataSource.Factory(httpClient).createDataSource()

    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    val exception =
      assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
        dataSource.open(dataSpec)
      }

    assertThat(exception.responseCode).isEqualTo(404)
    assertThat(exception.responseBody).isEqualTo("failure msg".toByteArray(StandardCharsets.UTF_8))
  }

  @Test
  fun open_invalidResponseCodeWithBodyAtLimit_preservesFullBody() {
    val body = TestUtil.buildTestData(/* length= */ 64 * 1024)
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse.Builder().code(500).body(Buffer().write(body)).build())
    dataSource = KtorDataSource.Factory(httpClient).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    val exception =
      assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
        dataSource.open(dataSpec)
      }

    assertThat(exception.responseCode).isEqualTo(500)
    assertThat(exception.responseBody).isEqualTo(body)
  }

  @Test
  fun open_invalidResponseCodeWithBodyOverLimit_truncatesToLimit() {
    val body = TestUtil.buildTestData(/* length= */ 65 * 1024)
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse.Builder().code(500).body(Buffer().write(body)).build())
    dataSource = KtorDataSource.Factory(httpClient).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    val exception =
      assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
        dataSource.open(dataSpec)
      }

    assertThat(exception.responseCode).isEqualTo(500)
    assertThat(exception.responseBody).isEqualTo(body.copyOf(64 * 1024))
  }

  @Test
  fun factory_setRequestPropertyAfterCreation_setsCorrectHeaders() {
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse())
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    val factory = KtorDataSource.Factory(httpClient)
    dataSource = factory.createDataSource()

    val defaultRequestProperties = HashMap<String, String>()
    defaultRequestProperties["0"] = "afterCreation"
    factory.setDefaultRequestProperties(defaultRequestProperties)
    assertThat(dataSource.open(dataSpec)).isEqualTo(0)

    val headers =
      checkNotNull(mockWebServer.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }
        .headers
    assertThat(headers["0"]).isEqualTo("afterCreation")
  }

  @Test
  fun open_malformedUrl_throwsException() {
    httpClient = HttpClient(httpClientEngineFactory)
    dataSource = KtorDataSource.Factory(httpClient).createDataSource()

    val dataSpec = DataSpec.Builder().setUri("not-a-valid-url").build()

    val exception =
      assertThrows(HttpDataSource.HttpDataSourceException::class.java) { dataSource.open(dataSpec) }

    assertThat(exception.message).contains("Malformed URL")
  }

  @Test
  fun open_httpPost_sendsPostRequest() {
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse())

    dataSource = KtorDataSource.Factory(httpClient).createDataSource()

    val dataSpec =
      DataSpec.Builder()
        .setUri(mockWebServer.url("/test-path").toString())
        .setHttpMethod(DataSpec.HTTP_METHOD_POST)
        .setHttpBody("test body".toByteArray(StandardCharsets.UTF_8))
        .build()

    assertThat(dataSource.open(dataSpec)).isEqualTo(0)

    val request =
      checkNotNull(mockWebServer.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }
    assertThat(request.method).isEqualTo("POST")
    assertThat(request.body?.utf8()).isEqualTo("test body")
  }

  @Test
  fun cookiesConfigured_cookiesPersistedBetweenRequests() {
    httpClient = HttpClient(httpClientEngineFactory) { install(HttpCookies) }
    mockWebServer.enqueue(
      MockResponse.Builder().setHeader(HttpHeaders.SET_COOKIE, "cookie-name=cookie-val").build()
    )
    mockWebServer.enqueue(MockResponse())

    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("foo").toString()).build()
    dataSource = KtorDataSource.Factory(httpClient).createDataSource()
    assertThat(dataSource.open(dataSpec)).isEqualTo(0)
    dataSource.close()
    assertThat(dataSource.open(dataSpec)).isEqualTo(0)

    val firstRequest =
      checkNotNull(mockWebServer.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }
    assertThat(firstRequest.target).isEqualTo("/foo")
    assertThat(firstRequest.headers[HttpHeaders.COOKIE]).isNull()

    val secondRequest =
      checkNotNull(mockWebServer.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }
    assertThat(secondRequest.target).isEqualTo("/foo")
    assertThat(secondRequest.headers[HttpHeaders.COOKIE]).isEqualTo("cookie-name=cookie-val")
  }

  @Test
  fun cookiesConfigured_cookiesForwardedOnRedirect() {
    httpClient = HttpClient(httpClientEngineFactory) { install(HttpCookies) }
    MockWebServer().use { redirectWebServer ->
      redirectWebServer.start()
      val originUrl = mockWebServer.url("bar").toString()
      redirectWebServer.enqueue(
        MockResponse.Builder()
          .code(302)
          .setHeader(HttpHeaders.SET_COOKIE, "cookie-name=cookie-val; Path=/")
          .setHeader(HttpHeaders.LOCATION, originUrl)
          .build()
      )
      mockWebServer.enqueue(MockResponse())

      val redirectUrl = redirectWebServer.url("foo").toString()
      val dataSpec = DataSpec.Builder().setUri(redirectUrl).build()
      dataSource = KtorDataSource.Factory(httpClient).createDataSource()
      assertThat(dataSource.open(dataSpec)).isEqualTo(0)

      val originRequest =
        checkNotNull(mockWebServer.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }
      assertThat(originRequest.target).isEqualTo("/bar")
      assertThat(originRequest.headers[HttpHeaders.COOKIE]).isEqualTo("cookie-name=cookie-val")
    }
  }

  @Test
  fun factory_setUserAgent_setsCorrectHeader() {
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse())

    val userAgent = "testUserAgent"
    dataSource = KtorDataSource.Factory(httpClient, userAgent = userAgent).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    assertThat(dataSource.open(dataSpec)).isEqualTo(0)

    val request =
      checkNotNull(mockWebServer.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }
    assertThat(request.headers["User-Agent"]).isEqualTo(userAgent)
  }

  @Test
  fun factory_setContentTypePredicate_filtersContentType() {
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(
      MockResponse.Builder().code(200).setHeader("Content-Type", "text/html").build()
    )

    dataSource =
      KtorDataSource.Factory(
          httpClient,
          contentTypePredicate = { contentType -> contentType == "audio/mpeg" },
        )
        .createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    val exception =
      assertThrows(HttpDataSource.InvalidContentTypeException::class.java) {
        dataSource.open(dataSpec)
      }

    assertThat(exception.contentType).isEqualTo("text/html")
  }

  @Test
  fun factory_setTransferListener_setsListener() {
    httpClient = HttpClient(httpClientEngineFactory)
    mockWebServer.enqueue(MockResponse())

    var transferInitializingCalled = false
    var transferStartCalled = false
    var transferEndCalled = false

    val transferListener =
      object : TransferListener {
        override fun onTransferInitializing(
          source: DataSource,
          dataSpec: DataSpec,
          isNetwork: Boolean,
        ) {
          assertThat(source).isNotNull()
          assertThat(dataSpec).isNotNull()
          assertThat(isNetwork).isNotNull()
          transferInitializingCalled = true
        }

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
          assertThat(source).isNotNull()
          assertThat(dataSpec).isNotNull()
          assertThat(isNetwork).isNotNull()
          transferStartCalled = true
        }

        override fun onBytesTransferred(
          source: DataSource,
          dataSpec: DataSpec,
          isNetwork: Boolean,
          bytesTransferred: Int,
        ) {

          assertThat(source).isNotNull()
          assertThat(dataSpec).isNotNull()
          assertThat(isNetwork).isNotNull()
          assertThat(bytesTransferred).isAtLeast(0)
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
          transferEndCalled = true
        }
      }

    dataSource =
      KtorDataSource.Factory(httpClient, transferListener = transferListener).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    assertThat(dataSource.open(dataSpec)).isEqualTo(0)
    assertThat(transferInitializingCalled).isTrue()
    assertThat(transferStartCalled).isTrue()

    dataSource.close()
    assertThat(transferEndCalled).isTrue()
  }

  @Test
  fun open_doesNotWaitForResponseBody() {
    val testData = "a".repeat(100)
    val responseBody = CompletableDeferred<String>()
    mockWebServer.enqueue(
      MockResponse.Builder()
        .code(200)
        .body(createDeferredResponseBody(testData.length.toLong(), responseBody))
        .build()
    )
    httpClient = HttpClient(httpClientEngineFactory)
    dataSource = KtorDataSource.Factory(httpClient).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()

    try {
      // open() must return while the server is still blocked from writing the body.
      assertThat(dataSource.open(dataSpec)).isEqualTo(testData.length.toLong())

      responseBody.complete(testData)
      assertThat(DataSourceUtil.readToEnd(dataSource))
        .isEqualTo(testData.toByteArray(StandardCharsets.UTF_8))
    } finally {
      responseBody.cancel()
    }
  }

  @Test
  fun read_connectionClosedBeforeContentLengthReached_throwsHttpDataSourceException() {
    mockWebServer.enqueue(
      MockResponse.Builder()
        .body("a".repeat(100))
        .setHeader(HttpHeaders.CONTENT_LENGTH, 200)
        .onResponseEnd(SocketEffect.ShutdownConnection)
        .build()
    )
    var response: HttpResponse? = null
    httpClient =
      HttpClient(httpClientEngineFactory) {
        install(createClientPlugin("CaptureResponse") { onResponse { response = it } })
      }
    dataSource = KtorDataSource.Factory(httpClient).createDataSource()

    assertThat(
        dataSource.open(
          DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()
        )
      )
      .isEqualTo(200)
    // Wait until Ktor has finished receiving the response body, so that the connection failure has
    // already been recorded by the time the body is read.
    runBlocking { withTimeout(5_000) { checkNotNull(response).coroutineContext.job.join() } }

    val exception =
      assertThrows(HttpDataSource.HttpDataSourceException::class.java) {
        DataSourceUtil.readToEnd(dataSource)
      }

    assertThat(exception.reason)
      .isEqualTo(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
  }

  @Test
  fun read_responseBodyTimeout_throwsNetworkConnectionTimeoutException() {
    val responseBody = CompletableDeferred<String>()
    mockWebServer.enqueue(
      MockResponse.Builder()
        .code(200)
        .body(createDeferredResponseBody(contentLength = 100, responseBody))
        .build()
    )
    httpClient =
      HttpClient(httpClientEngineFactory) { install(HttpTimeout) { socketTimeoutMillis = 1_000 } }
    dataSource = KtorDataSource.Factory(httpClient).createDataSource()

    try {
      assertThat(
          dataSource.open(
            DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build()
          )
        )
        .isEqualTo(100)

      val exception =
        assertThrows(HttpDataSource.HttpDataSourceException::class.java) {
          DataSourceUtil.readToEnd(dataSource)
        }

      assertThat(exception.reason)
        .isEqualTo(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
      assertThat(exception).hasCauseThat().isInstanceOf(SocketTimeoutException::class.java)
    } finally {
      responseBody.cancel()
    }
  }

  @Test
  fun open_connectionClosedDuringSkip_throwsNetworkConnectionFailedException() {
    mockWebServer.enqueue(
      MockResponse.Builder()
        .body("a".repeat(100))
        .setHeader(HttpHeaders.CONTENT_LENGTH, 200)
        .onResponseEnd(SocketEffect.ShutdownConnection)
        .build()
    )
    var response: HttpResponse? = null
    httpClient =
      HttpClient(httpClientEngineFactory) {
        install(createClientPlugin("CaptureResponse") { onResponse { response = it } })
      }
    dataSource =
      KtorDataSource.Factory(
          httpClient,
          contentTypePredicate = {
            // Wait until Ktor has finished receiving the response body, so that the connection
            // failure has already been recorded by the time skipFully() reads from the channel.
            runBlocking {
              withTimeout(5_000) { checkNotNull(response).coroutineContext.job.join() }
            }
            true
          },
        )
        .createDataSource()
    val dataSpec =
      DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).setPosition(150).build()

    val exception =
      assertThrows(HttpDataSource.HttpDataSourceException::class.java) { dataSource.open(dataSpec) }

    assertThat(exception.reason)
      .isEqualTo(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
  }

  @Test
  fun open_reuseRedirectFailsContentType_clearsCacheAndThrows() {
    val staleUrl = mockWebServer.url("/stale").toString()
    val freshUrl = mockWebServer.url("/fresh").toString()
    enqueueRedirect(targetUrl = staleUrl)
    mockWebServer.enqueue(
      MockResponse.Builder().setHeader(HttpHeaders.CONTENT_TYPE, "audio/mpeg").body("init").build()
    )
    mockWebServer.enqueue(
      MockResponse.Builder()
        .setHeader(HttpHeaders.CONTENT_TYPE, "text/html")
        .body("expired")
        .build()
    )
    enqueueRedirect(targetUrl = freshUrl)
    mockWebServer.enqueue(
      MockResponse.Builder().setHeader(HttpHeaders.CONTENT_TYPE, "audio/mpeg").body("fresh").build()
    )
    mockWebServer.enqueue(
      MockResponse.Builder()
        .setHeader(HttpHeaders.CONTENT_TYPE, "audio/mpeg")
        .body("cached")
        .build()
    )
    httpClient = HttpClient(httpClientEngineFactory)
    dataSource =
      KtorDataSource.Factory(
          httpClient,
          contentTypePredicate = { type -> type.startsWith("audio/") },
          reuseRedirectedUri = true,
        )
        .createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build()

    openIgnoringLength(dataSpec)
    dataSource.close()
    val exceptionContentType =
      assertThrows(HttpDataSource.InvalidContentTypeException::class.java) {
        dataSource.open(dataSpec)
      }
    dataSource.close()
    openIgnoringLength(dataSpec)
    val afterContentTypeUri = dataSource.uri
    val afterContentTypeBytes = DataSourceUtil.readToEnd(dataSource)
    dataSource.close()
    openIgnoringLength(dataSpec)
    val cachedUri = dataSource.uri
    val cachedBytes = DataSourceUtil.readToEnd(dataSource)
    dataSource.close()

    assertThat(exceptionContentType.contentType).isEqualTo("text/html")
    assertThat(afterContentTypeUri).isEqualTo(Uri.parse(freshUrl))
    assertThat(afterContentTypeBytes).isEqualTo(Util.getUtf8Bytes("fresh"))
    assertThat(cachedUri).isEqualTo(Uri.parse(freshUrl))
    assertThat(cachedBytes).isEqualTo(Util.getUtf8Bytes("cached"))
    assertThat(mockWebServer.requestCount).isEqualTo(6)
    assertThat(takeRequest().target).isEqualTo("/original")
    assertThat(takeRequest().target).isEqualTo("/stale")
    assertThat(takeRequest().target).isEqualTo("/stale")
    assertThat(takeRequest().target).isEqualTo("/original")
    assertThat(takeRequest().target).isEqualTo("/fresh")
    assertThat(takeRequest().target).isEqualTo("/fresh")
  }

  @Test
  fun open_reusedInterrupted_preservesCacheAndInterruptFlag() {
    val redirectedUrl = mockWebServer.url("/redirected").toString()
    val requestReceived = ConditionVariable()
    val requestCount = AtomicInteger(0)
    val requestedPaths = Collections.synchronizedList(mutableListOf<String>())
    mockWebServer.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          requestedPaths.add(request.target)
          val index = requestCount.getAndIncrement()
          if (index == 0) {
            return MockResponse.Builder()
              .code(302)
              .setHeader(HttpHeaders.LOCATION, redirectedUrl)
              .build()
          } else if (index == 2) {
            requestReceived.open()
            return MockResponse.Builder().onResponseStart(SocketEffect.Stall).build()
          }
          // Close and drain the initial response so API 24 HttpURLConnection does not pool and
          // retry a closing socket.
          return MockResponse.Builder()
            .setHeader(HttpHeaders.CONNECTION, "close")
            .body("ok")
            .build()
        }
      }
    httpClient = HttpClient(httpClientEngineFactory)
    dataSource = KtorDataSource.Factory(httpClient, reuseRedirectedUri = true).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build()
    val thrownException = AtomicReference<HttpDataSource.HttpDataSourceException>()
    val threadWasInterrupted = AtomicBoolean()
    val openThread = Thread {
      try {
        openIgnoringLength(dataSpec)
      } catch (e: HttpDataSource.HttpDataSourceException) {
        thrownException.set(e)
        threadWasInterrupted.set(Thread.currentThread().isInterrupted)
      }
    }

    openIgnoringLength(dataSpec)
    DataSourceUtil.readToEnd(dataSource)
    dataSource.close()
    openThread.start()
    val received = requestReceived.block(5_000)
    openThread.interrupt()
    openThread.join(5_000)
    assertThat(received).isTrue()
    assertThat(openThread.isAlive).isFalse()
    assertThat(threadWasInterrupted.get()).isTrue()
    dataSource.close()
    openIgnoringLength(dataSpec)
    dataSource.close()

    assertThat(thrownException.get().reason)
      .isEqualTo(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
    assertThat(thrownException.get())
      .hasCauseThat()
      .isInstanceOf(InterruptedIOException::class.java)
    assertThat(requestedPaths)
      .containsExactly("/original", "/redirected", "/redirected", "/redirected")
      .inOrder()
  }

  @Test
  fun read_reusedInterruptedAtZeroBytes_preservesCacheAndInterruptFlag() {
    val redirectedUrl = mockWebServer.url("/redirected").toString()
    val responseBody = CompletableDeferred<String>()
    enqueueRedirect(targetUrl = redirectedUrl)
    mockWebServer.enqueue(
      MockResponse.Builder().setHeader(HttpHeaders.CONNECTION, "close").body("initial").build()
    )
    mockWebServer.enqueue(
      MockResponse.Builder()
        .code(200)
        .body(createDeferredResponseBody(contentLength = 100, responseBody))
        .build()
    )
    mockWebServer.enqueue(MockResponse(body = "ok"))
    httpClient = HttpClient(httpClientEngineFactory)
    dataSource = KtorDataSource.Factory(httpClient, reuseRedirectedUri = true).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build()
    val readingStarted = ConditionVariable()
    val thrownException = AtomicReference<HttpDataSource.HttpDataSourceException>()
    val threadWasInterrupted = AtomicBoolean()
    val readThread = Thread {
      readingStarted.open()
      try {
        val unused = dataSource.read(ByteArray(8), offset = 0, length = 8)
      } catch (e: HttpDataSource.HttpDataSourceException) {
        thrownException.set(e)
        threadWasInterrupted.set(Thread.currentThread().isInterrupted)
      }
    }

    try {
      openIgnoringLength(dataSpec)
      DataSourceUtil.readToEnd(dataSource)
      dataSource.close()
      openIgnoringLength(dataSpec)
      readThread.start()
      val started = readingStarted.block(5_000)
      readThread.interrupt()
      readThread.join(5_000)
      assertThat(started).isTrue()
      assertThat(readThread.isAlive).isFalse()
      assertThat(threadWasInterrupted.get()).isTrue()
      dataSource.close()
      responseBody.cancel()
      openIgnoringLength(dataSpec)
      dataSource.close()
    } finally {
      responseBody.cancel()
    }

    assertThat(thrownException.get().type)
      .isEqualTo(HttpDataSource.HttpDataSourceException.TYPE_READ)
    assertThat(thrownException.get().reason)
      .isEqualTo(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
    assertThat(thrownException.get())
      .hasCauseThat()
      .isInstanceOf(InterruptedIOException::class.java)
    assertThat(mockWebServer.requestCount).isEqualTo(4)
    assertThat(takeRequest().target).isEqualTo("/original")
    assertThat(takeRequest().target).isEqualTo("/redirected")
    assertThat(takeRequest().target).isEqualTo("/redirected")
    assertThat(takeRequest().target).isEqualTo("/redirected")
  }

  @Test
  fun open_reusedTimeout_clearsCacheAndThrows() {
    val staleUrl = mockWebServer.url("/stale").toString()
    val freshUrl = mockWebServer.url("/fresh").toString()
    enqueueRedirect(targetUrl = staleUrl)
    mockWebServer.enqueue(MockResponse(body = "initial"))
    mockWebServer.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
    enqueueRedirect(targetUrl = freshUrl)
    mockWebServer.enqueue(MockResponse(body = "fresh"))
    httpClient =
      HttpClient(httpClientEngineFactory) { install(HttpTimeout) { socketTimeoutMillis = 500 } }
    dataSource = KtorDataSource.Factory(httpClient, reuseRedirectedUri = true).createDataSource()
    val dataSpec = DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build()

    openIgnoringLength(dataSpec)
    dataSource.close()
    val exception =
      assertThrows(HttpDataSource.HttpDataSourceException::class.java) { dataSource.open(dataSpec) }
    dataSource.close()
    openIgnoringLength(dataSpec)
    val recoveredUri = dataSource.uri
    val recoveredBytes = DataSourceUtil.readToEnd(dataSource)
    dataSource.close()

    assertThat(exception.type).isEqualTo(HttpDataSource.HttpDataSourceException.TYPE_OPEN)
    assertThat(exception.reason)
      .isAnyOf(
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
      )
    assertThat(recoveredUri).isEqualTo(Uri.parse(freshUrl))
    assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("fresh"))
    assertThat(mockWebServer.requestCount).isEqualTo(5)
    assertThat(takeRequest().target).isEqualTo("/original")
    assertThat(takeRequest().target).isEqualTo("/stale")
    assertThat(takeRequest().target).isEqualTo("/stale")
    assertThat(takeRequest().target).isEqualTo("/original")
    assertThat(takeRequest().target).isEqualTo("/fresh")
  }

  @Test
  fun open_concurrentPermanentAndTempRedirects_isolatesCaches() {
    val permAUrl = mockWebServer.url("/permA").toString()
    val tempBUrl = mockWebServer.url("/tempB").toString()
    val sourceAPausedAtTarget = ConditionVariable()
    val allowSourceAFinish = ConditionVariable()
    val firstPermARequest = AtomicBoolean(true)
    val requestedPaths = Collections.synchronizedList(mutableListOf<String>())
    mockWebServer.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          requestedPaths.add(request.target)
          return when (request.target) {
            "/origA" ->
              MockResponse.Builder()
                .code(301)
                .setHeader(HttpHeaders.LOCATION, permAUrl)
                .setHeader(HttpHeaders.CONNECTION, "close")
                .build()
            "/permA" -> {
              if (firstPermARequest.compareAndSet(true, false)) {
                sourceAPausedAtTarget.open()
                allowSourceAFinish.block()
              }
              MockResponse.Builder().setHeader(HttpHeaders.CONNECTION, "close").body("a").build()
            }
            "/origB" ->
              MockResponse.Builder()
                .code(302)
                .setHeader(HttpHeaders.LOCATION, tempBUrl)
                .setHeader(HttpHeaders.CONNECTION, "close")
                .build()
            else ->
              MockResponse.Builder().setHeader(HttpHeaders.CONNECTION, "close").body("b").build()
          }
        }
      }
    httpClient = HttpClient(httpClientEngineFactory)
    val factory = KtorDataSource.Factory(httpClient)
    val sourceA = factory.createDataSource()
    val sourceB = factory.createDataSource()
    val specA = DataSpec.Builder().setUri(mockWebServer.url("/origA").toString()).build()
    val specB = DataSpec.Builder().setUri(mockWebServer.url("/origB").toString()).build()
    val threadAError = AtomicReference<Throwable>()
    val threadA = Thread {
      try {
        openIgnoringLength(specA, sourceA)
      } catch (t: Throwable) {
        threadAError.set(t)
      }
    }

    val paused: Boolean
    val secondUriA: Uri?
    val secondUriB: Uri?
    try {
      threadA.start()
      paused = sourceAPausedAtTarget.block(5_000)
      openIgnoringLength(specB, sourceB)
      sourceB.close()
      allowSourceAFinish.open()
      threadA.join(5_000)
      sourceA.close()
      openIgnoringLength(specA, sourceA)
      secondUriA = sourceA.uri
      sourceA.close()
      openIgnoringLength(specB, sourceB)
      secondUriB = sourceB.uri
      sourceB.close()
    } finally {
      allowSourceAFinish.open()
      threadA.join(5_000)
      sourceA.close()
      sourceB.close()
    }

    assertThat(paused).isTrue()
    assertThat(threadA.isAlive).isFalse()
    assertThat(threadAError.get()).isNull()
    assertThat(secondUriA).isEqualTo(Uri.parse(permAUrl))
    assertThat(secondUriB).isEqualTo(Uri.parse(tempBUrl))
    assertThat(requestedPaths)
      .containsExactly("/origA", "/permA", "/permA", "/origB", "/origB", "/tempB", "/tempB")
  }

  private fun openIgnoringLength(dataSpec: DataSpec, source: KtorDataSource = dataSource) {
    val unused = source.open(dataSpec)
  }

  private fun enqueueRedirect(server: MockWebServer = mockWebServer, targetUrl: String) {
    server.enqueue(
      MockResponse.Builder().code(302).setHeader(HttpHeaders.LOCATION, targetUrl).build()
    )
  }

  private fun takeRequest(server: MockWebServer = mockWebServer): RecordedRequest =
    checkNotNull(server.takeRequest(10, TimeUnit.SECONDS)) { "No request received." }

  private fun createDeferredResponseBody(
    contentLength: Long,
    body: Deferred<String>,
  ): MockResponseBody =
    object : MockResponseBody {
      override val contentLength: Long = contentLength

      override fun writeTo(sink: BufferedSink) {
        try {
          sink.writeUtf8(runBlocking { body.await() })
          // Flush explicitly because mockwebserver3 < 5.5.0 calls emit() rather than flush().
          sink.flush()
        } catch (_: CancellationException) {
          // The test ended before supplying a response body.
        }
      }
    }
}
