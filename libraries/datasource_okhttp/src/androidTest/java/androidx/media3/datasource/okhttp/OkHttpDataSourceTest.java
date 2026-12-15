/*
 * Copyright (C) 2019 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;

import android.net.Uri;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSourceUtil;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException;
import androidx.media3.test.utils.TestUtil;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.net.HttpHeaders;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.UnknownServiceException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link OkHttpDataSource}. */
@RunWith(AndroidJUnit4.class)
public class OkHttpDataSourceTest {

  private MockWebServer mockWebServer;

  @Before
  public void setUp() {
    mockWebServer = new MockWebServer();
  }

  @After
  public void tearDown() throws Exception {
    mockWebServer.shutdown();
  }

  /**
   * This test will set HTTP default request parameters (1) in the OkHttpDataSource, (2) via
   * OkHttpDataSource.setRequestProperty() and (3) in the DataSpec instance according to the table
   * below. Values wrapped in '*' are the ones that should be set in the connection request.
   *
   * <pre>{@code
   * +---------------+-----+-----+-----+-----+-----+-----+-----+
   * |               |               Header Key                |
   * +---------------+-----+-----+-----+-----+-----+-----+-----+
   * |   Location    |  0  |  1  |  2  |  3  |  4  |  5  |  6  |
   * +---------------+-----+-----+-----+-----+-----+-----+-----+
   * | Constructor   | *Y* |  Y  |  Y  |     |  Y  |     |     |
   * | Setter        |     | *Y* |  Y  |  Y  |     | *Y* |     |
   * | DataSpec      |     |     | *Y* | *Y* | *Y* |     | *Y* |
   * +---------------+-----+-----+-----+-----+-----+-----+-----+
   * }</pre>
   */
  @Test
  public void open_setsCorrectHeaders() throws Exception {
    mockWebServer.enqueue(new MockResponse());

    String propertyFromFactory = "fromFactory";
    Map<String, String> defaultRequestProperties = new HashMap<>();
    defaultRequestProperties.put("0", propertyFromFactory);
    defaultRequestProperties.put("1", propertyFromFactory);
    defaultRequestProperties.put("2", propertyFromFactory);
    defaultRequestProperties.put("4", propertyFromFactory);
    HttpDataSource dataSource =
        new OkHttpDataSource.Factory(new OkHttpClient())
            .setDefaultRequestProperties(defaultRequestProperties)
            .createDataSource();

    String propertyFromSetter = "fromSetter";
    dataSource.setRequestProperty("1", propertyFromSetter);
    dataSource.setRequestProperty("2", propertyFromSetter);
    dataSource.setRequestProperty("3", propertyFromSetter);
    dataSource.setRequestProperty("5", propertyFromSetter);

    String propertyFromDataSpec = "fromDataSpec";
    Map<String, String> dataSpecRequestProperties = new HashMap<>();
    dataSpecRequestProperties.put("2", propertyFromDataSpec);
    dataSpecRequestProperties.put("3", propertyFromDataSpec);
    dataSpecRequestProperties.put("4", propertyFromDataSpec);
    dataSpecRequestProperties.put("6", propertyFromDataSpec);

    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(mockWebServer.url("/test-path").toString())
            .setHttpRequestHeaders(dataSpecRequestProperties)
            .build();

    dataSource.open(dataSpec);

    Headers headers = mockWebServer.takeRequest(10, SECONDS).getHeaders();
    assertThat(headers.get("0")).isEqualTo(propertyFromFactory);
    assertThat(headers.get("1")).isEqualTo(propertyFromSetter);
    assertThat(headers.get("2")).isEqualTo(propertyFromDataSpec);
    assertThat(headers.get("3")).isEqualTo(propertyFromDataSpec);
    assertThat(headers.get("4")).isEqualTo(propertyFromDataSpec);
    assertThat(headers.get("5")).isEqualTo(propertyFromSetter);
    assertThat(headers.get("6")).isEqualTo(propertyFromDataSpec);
  }

  @Test
  public void open_invalidResponseCode() {
    mockWebServer.enqueue(new MockResponse().setResponseCode(404).setBody("failure msg"));

    HttpDataSource okHttpDataSource =
        new OkHttpDataSource.Factory(new OkHttpClient()).createDataSource();

    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class,
            () -> okHttpDataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(404);
    assertThat(exception.responseBody).isEqualTo("failure msg".getBytes(StandardCharsets.UTF_8));
  }

  @Test
  public void open_invalidResponseCodeWithBodyAtLimit_preservesFullBody() {
    byte[] body = TestUtil.buildTestData(/* length= */ 64 * 1024);
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(500).setBody(new Buffer().write(body)));
    HttpDataSource okHttpDataSource =
        new OkHttpDataSource.Factory(new OkHttpClient()).createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class,
            () -> okHttpDataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(500);
    assertThat(exception.responseBody).isEqualTo(body);
  }

  @Test
  public void open_invalidResponseCodeWithBodyOverLimit_truncatesToLimit() {
    byte[] body = TestUtil.buildTestData(/* length= */ 65 * 1024);
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(500).setBody(new Buffer().write(body)));
    HttpDataSource okHttpDataSource =
        new OkHttpDataSource.Factory(new OkHttpClient()).createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class,
            () -> okHttpDataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(500);
    assertThat(exception.responseBody).isEqualTo(Arrays.copyOf(body, 64 * 1024));
  }

  @Test
  public void open_responseHeadersTimeout_throwsExceptionWithTimeoutErrorCode() {
    mockWebServer.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
    HttpDataSource okHttpDataSource =
        new OkHttpDataSource.Factory(
                new OkHttpClient.Builder().readTimeout(100, MILLISECONDS).build())
            .createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.HttpDataSourceException exception =
        assertThrows(
            HttpDataSource.HttpDataSourceException.class, () -> okHttpDataSource.open(dataSpec));

    assertThat(exception.reason)
        .isEqualTo(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT);
    assertThat(exception).hasCauseThat().isInstanceOf(SocketTimeoutException.class);
  }

  @Test
  public void open_cleartextNotPermitted_throwsCleartextNotPermittedException() {
    // The test APK permits cleartext traffic so that the tests can reach MockWebServer. Throw the
    // exception that OkHttp throws when the network security policy doesn't permit it.
    OkHttpClient okHttpClient =
        new OkHttpClient.Builder()
            .addInterceptor(chain -> {
              throw new UnknownServiceException(
                  "CLEARTEXT communication to "
                      + chain.request().url().host()
                      + " not permitted by network security policy");
            })
            .build();
    HttpDataSource okHttpDataSource = new OkHttpDataSource.Factory(okHttpClient).createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.CleartextNotPermittedException exception =
        assertThrows(
            HttpDataSource.CleartextNotPermittedException.class,
            () -> okHttpDataSource.open(dataSpec));

    assertThat(exception).hasCauseThat().isInstanceOf(UnknownServiceException.class);
  }

  @Test
  public void cookiejarConfigured_cookiesPersistedBetweenRequests() throws Exception {
    mockWebServer.enqueue(
        new MockResponse().setHeader(HttpHeaders.SET_COOKIE, "cookie-name=cookie-val"));
    mockWebServer.enqueue(new MockResponse());

    DataSpec dataSpec = new DataSpec.Builder().setUri(mockWebServer.url("foo").toString()).build();
    OkHttpDataSource dataSource =
        new OkHttpDataSource.Factory(
                new OkHttpClient.Builder().cookieJar(new InMemoryCookieJar()).build())
            .createDataSource();
    dataSource.open(dataSpec);
    dataSource.close();
    dataSource.open(dataSpec);

    RecordedRequest firstRequest = mockWebServer.takeRequest();
    assertThat(firstRequest.getPath()).isEqualTo("/foo");
    assertThat(firstRequest.getHeader(HttpHeaders.COOKIE)).isNull();

    RecordedRequest secondRequest = mockWebServer.takeRequest();
    assertThat(secondRequest.getPath()).isEqualTo("/foo");
    assertThat(secondRequest.getHeader(HttpHeaders.COOKIE)).isEqualTo("cookie-name=cookie-val");
  }

  @Test
  public void cookiejarConfigured_cookiesForwardedOnRedirect() throws Exception {
    try (MockWebServer redirectWebServer = new MockWebServer()) {
      redirectWebServer.enqueue(
          new MockResponse()
              .setResponseCode(302)
              .setHeader(HttpHeaders.SET_COOKIE, "cookie-name=cookie-val")
              .setHeader(HttpHeaders.LOCATION, mockWebServer.url("bar").toString()));
      mockWebServer.enqueue(new MockResponse());

      DataSpec dataSpec =
          new DataSpec.Builder().setUri(redirectWebServer.url("foo").toString()).build();
      OkHttpDataSource dataSource =
          new OkHttpDataSource.Factory(
                  new OkHttpClient.Builder().cookieJar(new InMemoryCookieJar()).build())
              .createDataSource();
      dataSource.open(dataSpec);

      RecordedRequest originRequest = mockWebServer.takeRequest();
      assertThat(originRequest.getPath()).isEqualTo("/bar");
      assertThat(originRequest.getHeader(HttpHeaders.COOKIE)).isEqualTo("cookie-name=cookie-val");
    }
  }

  @Test
  public void factory_setRequestPropertyAfterCreation_setsCorrectHeaders() throws Exception {
    mockWebServer.enqueue(new MockResponse());
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();
    OkHttpDataSource.Factory factory = new OkHttpDataSource.Factory(new OkHttpClient());
    OkHttpDataSource dataSource = factory.createDataSource();

    Map<String, String> defaultRequestProperties = new HashMap<>();
    defaultRequestProperties.put("0", "afterCreation");
    factory.setDefaultRequestProperties(defaultRequestProperties);
    dataSource.open(dataSpec);

    Headers headers = mockWebServer.takeRequest(10, SECONDS).getHeaders();
    assertThat(headers.get("0")).isEqualTo("afterCreation");
  }

  @Test
  public void open_reuseRedirectFailsContentType_clearsCacheAndThrows() throws Exception {
    String staleUrl = mockWebServer.url("/stale").toString();
    String freshUrl = mockWebServer.url("/fresh").toString();
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(302).addHeader(HttpHeaders.LOCATION, staleUrl));
    mockWebServer.enqueue(
        new MockResponse().addHeader(HttpHeaders.CONTENT_TYPE, "audio/mpeg").setBody("init"));
    mockWebServer.enqueue(
        new MockResponse().addHeader(HttpHeaders.CONTENT_TYPE, "text/html").setBody("expired"));
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(302).addHeader(HttpHeaders.LOCATION, freshUrl));
    mockWebServer.enqueue(
        new MockResponse().addHeader(HttpHeaders.CONTENT_TYPE, "audio/mpeg").setBody("audio"));
    OkHttpDataSource dataSource =
        new OkHttpDataSource.Factory(new OkHttpClient())
            .setContentTypePredicate(type -> type.startsWith("audio/"))
            .setReuseRedirectedUri(true)
            .createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    dataSource.open(dataSpec);
    dataSource.close();
    HttpDataSource.InvalidContentTypeException exception =
        assertThrows(
            HttpDataSource.InvalidContentTypeException.class, () -> dataSource.open(dataSpec));
    dataSource.close();
    dataSource.open(dataSpec);
    Uri recoveredUri = dataSource.getUri();
    byte[] bytes = DataSourceUtil.readToEnd(dataSource);
    dataSource.close();

    assertThat(exception.contentType).isEqualTo("text/html");
    assertThat(exception.dataSpec).isEqualTo(dataSpec);
    assertThat(recoveredUri).isEqualTo(Uri.parse(freshUrl));
    assertThat(bytes).isEqualTo(Util.getUtf8Bytes("audio"));
    assertThat(mockWebServer.getRequestCount()).isEqualTo(5);
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/original");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/stale");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/stale");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/original");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/fresh");
  }

  @Test
  public void open_reusedInterrupted_preservesCache() throws Exception {
    String redirectedUrl = mockWebServer.url("/redirected").toString();
    ConditionVariable requestReceived = new ConditionVariable();
    AtomicInteger requestCount = new AtomicInteger(0);
    List<String> requestedPaths = Collections.synchronizedList(new ArrayList<>());
    mockWebServer.setDispatcher(
        new Dispatcher() {
          @Override
          public MockResponse dispatch(RecordedRequest request) {
            requestedPaths.add(request.getPath());
            int index = requestCount.getAndIncrement();
            if (index == 0) {
              return new MockResponse()
                  .setResponseCode(302)
                  .addHeader(HttpHeaders.LOCATION, redirectedUrl);
            } else if (index == 2) {
              requestReceived.open();
              return new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE);
            }
            return new MockResponse().setBody("ok");
          }
        });
    OkHttpDataSource dataSource =
        new OkHttpDataSource.Factory(new OkHttpClient())
            .setReuseRedirectedUri(true)
            .createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();
    AtomicReference<HttpDataSourceException> thrownException = new AtomicReference<>();
    Thread openThread =
        new Thread(() -> {
          try {
            dataSource.open(dataSpec);
          } catch (HttpDataSourceException e) {
            thrownException.set(e);
          }
        });

    dataSource.open(dataSpec);
    dataSource.close();
    openThread.start();
    boolean received = requestReceived.block(5000);
    openThread.interrupt();
    openThread.join(5000);
    assertThat(received).isTrue();
    assertThat(openThread.isAlive()).isFalse();
    dataSource.close();
    dataSource.open(dataSpec);
    dataSource.close();

    assertThat(thrownException.get()).hasCauseThat().isInstanceOf(InterruptedIOException.class);
    assertThat(requestedPaths)
        .containsExactly("/original", "/redirected", "/redirected", "/redirected")
        .inOrder();
  }

  @Test
  public void open_reusedTimeout_clearsCacheAndThrows() throws Exception {
    String staleUrl = mockWebServer.url("/stale").toString();
    String freshUrl = mockWebServer.url("/fresh").toString();
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(302).addHeader(HttpHeaders.LOCATION, staleUrl));
    mockWebServer.enqueue(new MockResponse().setBody("init"));
    mockWebServer.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(302).addHeader(HttpHeaders.LOCATION, freshUrl));
    mockWebServer.enqueue(new MockResponse().setBody("fresh"));
    mockWebServer.enqueue(new MockResponse().setBody("reused-fresh"));
    OkHttpDataSource dataSource =
        new OkHttpDataSource.Factory(
                new OkHttpClient.Builder().readTimeout(500, MILLISECONDS).build())
            .setReuseRedirectedUri(true)
            .createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    dataSource.open(dataSpec);
    dataSource.close();
    HttpDataSourceException exception =
        assertThrows(HttpDataSourceException.class, () -> dataSource.open(dataSpec));
    dataSource.close();
    dataSource.open(dataSpec);
    String recoveredBody = Util.fromUtf8Bytes(DataSourceUtil.readToEnd(dataSource));
    Uri recoveredUri = dataSource.getUri();
    dataSource.close();
    dataSource.open(dataSpec);
    String reusedBody = Util.fromUtf8Bytes(DataSourceUtil.readToEnd(dataSource));
    dataSource.close();

    assertThat(exception).hasCauseThat().isInstanceOf(SocketTimeoutException.class);
    assertThat(recoveredBody).isEqualTo("fresh");
    assertThat(recoveredUri).isEqualTo(Uri.parse(freshUrl));
    assertThat(reusedBody).isEqualTo("reused-fresh");
    assertThat(mockWebServer.getRequestCount()).isEqualTo(6);
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/original");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/stale");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/stale");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/original");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/fresh");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/fresh");
  }

  /**
   * In-memory {@link CookieJar} used instead of {@code JavaNetCookieJar} because API 24's {@code
   * CookieManager} drops host-only cookies for dotless {@code localhost} under {@code
   * CookiePolicy.ACCEPT_ORIGINAL_SERVER}.
   */
  private static final class InMemoryCookieJar implements CookieJar {

    private final Map<String, Cookie> cookies = new HashMap<>();

    @Override
    public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
      for (Cookie cookie : cookies) {
        this.cookies.put(cookie.name(), cookie);
      }
    }

    @Override
    public List<Cookie> loadForRequest(HttpUrl url) {
      List<Cookie> matchingCookies = new ArrayList<>();
      for (Cookie cookie : cookies.values()) {
        if (cookie.matches(url)) {
          matchingCookies.add(cookie);
        }
      }
      return matchingCookies;
    }
  }
}
