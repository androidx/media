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

package androidx.media3.datasource;

import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;

import android.net.Uri;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException;
import androidx.media3.test.utils.TestUtil;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableMap;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import okhttp3.Headers;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link DefaultHttpDataSource}. */
@RunWith(AndroidJUnit4.class)
public class DefaultHttpDataSourceTest {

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
   * This test will set HTTP default request parameters (1) in the DefaultHttpDataSource, (2) via
   * DefaultHttpDataSource.setRequestProperty() and (3) in the DataSpec instance according to the
   * table below. Values wrapped in '*' are the ones that should be set in the connection request.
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
  public void open_withSpecifiedRequestParameters_usesCorrectParameters() throws Exception {
    mockWebServer.enqueue(new MockResponse());

    String propertyFromFactory = "fromFactory";
    Map<String, String> defaultRequestProperties = new HashMap<>();
    defaultRequestProperties.put("0", propertyFromFactory);
    defaultRequestProperties.put("1", propertyFromFactory);
    defaultRequestProperties.put("2", propertyFromFactory);
    defaultRequestProperties.put("4", propertyFromFactory);
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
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
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .createDataSource();

    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(404)
            .setBody(new Buffer().write(TestUtil.createByteArray(1, 2, 3))));

    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class,
            () -> defaultHttpDataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(404);
    assertThat(exception.responseBody).isEqualTo(TestUtil.createByteArray(1, 2, 3));
  }

  @Test
  public void open_invalidResponseCodeWithBodyAtLimit_preservesFullBody() {
    byte[] body = TestUtil.buildTestData(/* length= */ 64 * 1024);
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(500).setBody(new Buffer().write(body)));
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory().createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class,
            () -> defaultHttpDataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(500);
    assertThat(exception.responseBody).isEqualTo(body);
  }

  @Test
  public void open_invalidResponseCodeWithBodyOverLimit_truncatesToLimit() {
    byte[] body = TestUtil.buildTestData(/* length= */ 65 * 1024);
    mockWebServer.enqueue(
        new MockResponse().setResponseCode(500).setBody(new Buffer().write(body)));
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory().createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class,
            () -> defaultHttpDataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(500);
    assertThat(exception.responseBody).isEqualTo(Arrays.copyOf(body, 64 * 1024));
  }

  @Test
  public void open_redirectCrossProtocol_shouldNotAllowCrossProtocol() throws Exception {
    byte[] postBody = new byte[] {1, 2, 3};
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .setAllowCrossProtocolRedirects(false)
            .createDataSource();

    String newLocationUrl = mockWebServer.url("/redirect-path").toString();
    String httpsUrl = newLocationUrl.replaceFirst("http", "https");
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", httpsUrl));
    mockWebServer.enqueue(new MockResponse().setResponseCode(HttpURLConnection.HTTP_OK));

    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(mockWebServer.url("/test-path").toString())
            .setHttpMethod(DataSpec.HTTP_METHOD_POST)
            .setHttpBody(postBody)
            .build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class,
            () -> defaultHttpDataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(302);
  }

  @Test
  public void open_redirectCrossProtocol_shouldForceOriginalProtocol()
      throws HttpDataSourceException, InterruptedException {
    byte[] postBody = new byte[] {1, 2, 3};
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .setAllowCrossProtocolRedirects(false)
            .setCrossProtocolRedirectsForceOriginal(true)
            .createDataSource();

    String newLocationUrl = mockWebServer.url("/redirect-path").toString();
    String httpsUrl = newLocationUrl.replaceFirst("http", "https");
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", httpsUrl));
    mockWebServer.enqueue(new MockResponse().setResponseCode(HttpURLConnection.HTTP_OK));

    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(mockWebServer.url("/test-path").toString())
            .setHttpMethod(DataSpec.HTTP_METHOD_POST)
            .setHttpBody(postBody)
            .build();

    defaultHttpDataSource.open(dataSpec);

    RecordedRequest request1 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request1).isNotNull();
    assertThat(request1.getPath()).isEqualTo("/test-path");
    assertThat(request1.getMethod()).isEqualTo("POST");
    assertThat(request1.getBodySize()).isEqualTo(postBody.length);
    RecordedRequest request2 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request2).isNotNull();
    assertThat(request2.getPath()).isEqualTo("/redirect-path");
    assertThat(request2.getMethod()).isEqualTo("GET");
    assertThat(request2.getBodySize()).isEqualTo(0);
  }

  @Test
  public void open_redirectSameProtocolWithRelativeReference_shouldFollowRedirect()
      throws HttpDataSourceException, InterruptedException {
    byte[] postBody = new byte[] {1, 2, 3};
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .setAllowCrossProtocolRedirects(false)
            .setCrossProtocolRedirectsForceOriginal(true)
            .createDataSource();

    String newLocationUrl = "https/redirect-path";
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", newLocationUrl));
    mockWebServer.enqueue(new MockResponse().setResponseCode(HttpURLConnection.HTTP_OK));

    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(mockWebServer.url("/test-path").toString())
            .setHttpMethod(DataSpec.HTTP_METHOD_POST)
            .setHttpBody(postBody)
            .build();

    defaultHttpDataSource.open(dataSpec);

    RecordedRequest request1 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request1).isNotNull();
    assertThat(request1.getPath()).isEqualTo("/test-path");
    assertThat(request1.getMethod()).isEqualTo("POST");
    assertThat(request1.getBodySize()).isEqualTo(postBody.length);
    RecordedRequest request2 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request2).isNotNull();
    assertThat(request2.getPath()).isEqualTo("/https/redirect-path");
    assertThat(request2.getMethod()).isEqualTo("GET");
    assertThat(request2.getBodySize()).isEqualTo(0);
  }

  @Test
  public void open_redirectChanges302PostToGet()
      throws HttpDataSourceException, InterruptedException {
    byte[] postBody = new byte[] {1, 2, 3};
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .setKeepPostFor302Redirects(false)
            .setAllowCrossProtocolRedirects(true)
            .createDataSource();

    String newLocationUrl = mockWebServer.url("/redirect-path").toString();
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", newLocationUrl));
    mockWebServer.enqueue(new MockResponse().setResponseCode(HttpURLConnection.HTTP_OK));

    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(mockWebServer.url("/test-path").toString())
            .setHttpMethod(DataSpec.HTTP_METHOD_POST)
            .setHttpBody(postBody)
            .build();

    defaultHttpDataSource.open(dataSpec);

    RecordedRequest request1 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request1).isNotNull();
    assertThat(request1.getPath()).isEqualTo("/test-path");
    assertThat(request1.getMethod()).isEqualTo("POST");
    assertThat(request1.getBodySize()).isEqualTo(postBody.length);
    RecordedRequest request2 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request2).isNotNull();
    assertThat(request2.getPath()).isEqualTo("/redirect-path");
    assertThat(request2.getMethod()).isEqualTo("GET");
    assertThat(request2.getBodySize()).isEqualTo(0);
  }

  @Test
  public void open_redirectKeeps302Post() throws HttpDataSourceException, InterruptedException {
    byte[] postBody = new byte[] {1, 2, 3};
    DefaultHttpDataSource defaultHttpDataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .setKeepPostFor302Redirects(true)
            .createDataSource();

    String newLocationUrl = mockWebServer.url("/redirect-path").toString();
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", newLocationUrl));
    mockWebServer.enqueue(new MockResponse().setResponseCode(HttpURLConnection.HTTP_OK));

    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(mockWebServer.url("/test-path").toString())
            .setHttpMethod(DataSpec.HTTP_METHOD_POST)
            .setHttpBody(postBody)
            .build();

    defaultHttpDataSource.open(dataSpec);

    RecordedRequest request1 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request1).isNotNull();
    assertThat(request1.getPath()).isEqualTo("/test-path");
    assertThat(request1.getMethod()).isEqualTo("POST");
    assertThat(request1.getBodySize()).isEqualTo(postBody.length);
    RecordedRequest request2 = mockWebServer.takeRequest(10, SECONDS);
    assertThat(request2).isNotNull();
    assertThat(request2.getPath()).isEqualTo("/redirect-path");
    assertThat(request2.getMethod()).isEqualTo("POST");
    assertThat(request2.getBodySize()).isEqualTo(postBody.length);
  }

  @Test
  public void factory_setRequestPropertyAfterCreation_setsCorrectHeaders() throws Exception {
    mockWebServer.enqueue(new MockResponse());
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/test-path").toString()).build();
    DefaultHttpDataSource.Factory factory = new DefaultHttpDataSource.Factory();
    HttpDataSource dataSource = factory.createDataSource();

    Map<String, String> defaultRequestProperties = new HashMap<>();
    defaultRequestProperties.put("0", "afterCreation");
    factory.setDefaultRequestProperties(defaultRequestProperties);
    dataSource.open(dataSpec);

    Headers headers = mockWebServer.takeRequest(10, SECONDS).getHeaders();
    assertThat(headers.get("0")).isEqualTo("afterCreation");
  }

  @Test
  public void open_reuseRedirectManualRedirectLoop_reusesFinalUri() throws Exception {
    String hop1Url = mockWebServer.url("/hop1").toString();
    String finalUrl = mockWebServer.url("/final").toString();
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", hop1Url));
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", finalUrl));
    mockWebServer.enqueue(new MockResponse().setBody("first"));
    mockWebServer.enqueue(new MockResponse().setBody("second"));
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setReuseRedirectedUri(true)
            .createDataSource();
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    dataSource.open(dataSpec);
    Uri firstUri = dataSource.getUri();
    dataSource.close();
    dataSource.open(dataSpec);
    Uri secondUri = dataSource.getUri();
    byte[] secondBytes = DataSourceUtil.readToEnd(dataSource);
    dataSource.close();

    assertThat(firstUri).isEqualTo(Uri.parse(finalUrl));
    assertThat(secondUri).isEqualTo(Uri.parse(finalUrl));
    assertThat(secondBytes).isEqualTo(Util.getUtf8Bytes("second"));
    assertThat(mockWebServer.getRequestCount()).isEqualTo(4);
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/original");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/hop1");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/final");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/final");
  }

  @Test
  public void open_reuseRedirectFailsContentType_clearsCacheAndThrows() throws Exception {
    String staleUrl = mockWebServer.url("/stale").toString();
    String freshUrl = mockWebServer.url("/fresh").toString();
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", staleUrl));
    mockWebServer.enqueue(
        new MockResponse().addHeader("Content-Type", "audio/mpeg").setBody("init"));
    mockWebServer.enqueue(
        new MockResponse().addHeader("Content-Type", "text/html").setBody("expired"));
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", freshUrl));
    mockWebServer.enqueue(
        new MockResponse().addHeader("Content-Type", "audio/mpeg").setBody("audio"));
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setContentTypePredicate(type -> type != null && type.startsWith("audio/"))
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
  public void open_reusedTimeout_clearsCacheAndThrows() throws Exception {
    String staleUrl = mockWebServer.url("/stale").toString();
    String freshUrl = mockWebServer.url("/fresh").toString();
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", staleUrl));
    mockWebServer.enqueue(new MockResponse().setBody("init"));
    mockWebServer.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_TEMP)
            .addHeader("Location", freshUrl));
    mockWebServer.enqueue(new MockResponse().setBody("fresh"));
    mockWebServer.enqueue(new MockResponse().setBody("reused-fresh"));
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setReadTimeoutMs(500)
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

  @Test
  public void open_getRedirectCrossProtocol_throwsInvalidResponseCode() {
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .createDataSource();
    String httpsUrl = mockWebServer.url("/redirect").toString().replaceFirst("http", "https");
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_PERM)
            .addHeader("Location", httpsUrl));
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(HttpURLConnection.HTTP_MOVED_PERM);
  }

  @Test
  public void open_getRedirectMalformedLocation_throwsInvalidResponseCode() {
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .createDataSource();
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_PERM)
            .addHeader("Location", "http://host:invalidport/redirect"));
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_PERM)
            .addHeader("Location", "http://"));
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    HttpDataSource.InvalidResponseCodeException malformedException =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));
    HttpDataSource.InvalidResponseCodeException emptyHostException =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));

    assertThat(malformedException.responseCode).isEqualTo(HttpURLConnection.HTTP_MOVED_PERM);
    assertThat(emptyHostException.responseCode).isEqualTo(HttpURLConnection.HTTP_MOVED_PERM);
  }

  @Test
  public void open_getRedirectMissingLocation_throwsInvalidResponseCode() {
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .createDataSource();
    mockWebServer.enqueue(new MockResponse().setResponseCode(HttpURLConnection.HTTP_MOVED_PERM));
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    HttpDataSource.InvalidResponseCodeException exception =
        assertThrows(
            HttpDataSource.InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));

    assertThat(exception.responseCode).isEqualTo(HttpURLConnection.HTTP_MOVED_PERM);
  }

  @Test
  public void open_getRedirectCrossOrigin_stripsAuthorizationHeader() throws Exception {
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .createDataSource();
    try (MockWebServer targetServer = new MockWebServer()) {
      targetServer.start();
      String targetUrl = targetServer.url("/target").toString();
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(HttpURLConnection.HTTP_MOVED_PERM)
              .addHeader("Location", targetUrl));
      targetServer.enqueue(new MockResponse().setBody("ok"));
      DataSpec dataSpec =
          new DataSpec.Builder()
              .setUri(mockWebServer.url("/original").toString())
              .setHttpRequestHeaders(
                  ImmutableMap.of(
                      "Authorization", "Bearer secret",
                      "X-Custom", "keep"))
              .build();

      dataSource.open(dataSpec);
      dataSource.close();

      RecordedRequest originRequest = mockWebServer.takeRequest(10, SECONDS);
      RecordedRequest targetRequest = targetServer.takeRequest(10, SECONDS);
      assertThat(originRequest.getHeader("Authorization")).isEqualTo("Bearer secret");
      assertThat(targetRequest.getHeader("Authorization")).isNull();
      assertThat(targetRequest.getHeader("X-Custom")).isEqualTo("keep");
    }
  }

  @Test
  public void open_allowCrossProtocolPermanentRedirect_reusesUri() throws Exception {
    DefaultHttpDataSource dataSource =
        new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(1000)
            .setReadTimeoutMs(1000)
            .setAllowCrossProtocolRedirects(true)
            .createDataSource();
    String permanentUrl = mockWebServer.url("/permanent").toString();
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(HttpURLConnection.HTTP_MOVED_PERM)
            .addHeader("Location", permanentUrl));
    mockWebServer.enqueue(new MockResponse().setBody("first"));
    mockWebServer.enqueue(new MockResponse().setBody("second"));
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    dataSource.open(dataSpec);
    dataSource.close();
    dataSource.open(dataSpec);
    Uri secondUri = dataSource.getUri();
    dataSource.close();

    assertThat(secondUri).isEqualTo(Uri.parse(permanentUrl));
    assertThat(mockWebServer.getRequestCount()).isEqualTo(3);
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/original");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/permanent");
    assertThat(mockWebServer.takeRequest(10, SECONDS).getPath()).isEqualTo("/permanent");
  }
}
