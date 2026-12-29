/*
 * Copyright (C) 2026 The Android Open Source Project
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
package androidx.media3.test.utils;

import static android.os.Build.VERSION.SDK_INT;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.base.Strings.isNullOrEmpty;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceException;
import androidx.media3.datasource.DataSourceUtil;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException;
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException;
import androidx.media3.datasource.TransferListener;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.net.HttpHeaders;
import com.google.errorprone.annotations.ForOverride;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.jspecify.annotations.Nullable;
import org.junit.Ignore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.RuleChain;
import org.junit.rules.TestRule;

/**
 * A collection of contract tests for {@link HttpDataSource} implementations.
 *
 * <p>Subclasses should only include the logic necessary to construct the {@link
 * HttpDataSource.Factory} (overriding either {@link #createHttpDataSourceFactory()} or {@link
 * #createHttpDataSourceFactories()}). They shouldn't include any new {@link Test @Test} methods -
 * implementation-specific tests should be in a separate class.
 *
 * <p>By default, every test runs against both cleartext HTTP/1.1 and HTTPS (with ALPN for HTTP/2
 * negotiation) using a bundled localhost certificate. To trust this certificate, add {@code
 * android:networkSecurityConfig="@xml/media3_test_network_security_config"} to the test manifest's
 * {@code <application>} tag, or add {@code @raw/media3_test_localhost_cert} to a custom network
 * security config. Subclasses that do not want HTTPS testing can opt out via {@link
 * #HttpDataSourceContractTest(boolean)}.
 *
 * <p>Most implementations should pass all these tests. If necessary, subclasses can disable tests
 * by overriding the {@link Test @Test} method with a no-op implementation. It's recommended (but
 * not required) to also annotate this {@link Ignore @Ignore} so that JUnit correctly reports the
 * test as skipped/ignored instead of passing.
 */
@UnstableApi
public abstract class HttpDataSourceContractTest extends DataSourceContractTest {

  @Rule public final TestRule testEnvRule;

  private final HttpDataSourceTestEnv httpDataSourceTestEnv;
  private final @Nullable HttpDataSourceTestEnv httpsDataSourceTestEnv;

  /** Creates a contract test suite running against both cleartext HTTP/1.1 and HTTPS. */
  protected HttpDataSourceContractTest() {
    this(/* useHttps= */ true);
  }

  /**
   * Creates a contract test suite.
   *
   * @param useHttps Whether to also run tests against HTTPS servers in addition to cleartext
   *     HTTP/1.1. See the class Javadoc for the required network security config when {@code true}.
   */
  protected HttpDataSourceContractTest(boolean useHttps) {
    // On API 25-28, platform Conscrypt's ExtendedSSLSession.getRequestedServerNames() returns null
    // instead of an empty list when no SNI is sent for localhost
    // (https://github.com/google/conscrypt/issues/977), causing OkHttp 5 MockWebServer to throw
    // NullPointerException (fixed in https://github.com/lysine-dev/okhttp/issues/9523).
    boolean enableHttps = useHttps && (SDK_INT <= 24 || SDK_INT >= 29);
    this.httpDataSourceTestEnv = HttpDataSourceTestEnv.createHttp();
    this.httpsDataSourceTestEnv = enableHttps ? HttpDataSourceTestEnv.createHttps() : null;
    this.testEnvRule =
        httpsDataSourceTestEnv != null
            ? RuleChain.outerRule(httpDataSourceTestEnv).around(httpsDataSourceTestEnv)
            : httpDataSourceTestEnv;
  }

  // Passing 'this' during field initialization to Media3FlagsRule.
  @SuppressWarnings({
    "nullness:assignment.type.incompatible",
    "nullness:argument.type.incompatible"
  })
  @Rule
  public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  /**
   * Creates and returns an instance of {@link HttpDataSource.Factory}.
   *
   * <p>Only one of {@link #createHttpDataSourceFactory()} and {@link
   * #createHttpDataSourceFactories()} should be implemented.
   */
  @ForOverride
  protected HttpDataSource.Factory createHttpDataSourceFactory() throws Exception {
    throw new UnsupportedOperationException(
        "Either createHttpDataSourceFactory or createHttpDataSourceFactories must be implemented.");
  }

  /**
   * Creates and returns a list of instances of {@link HttpDataSource.Factory}.
   *
   * <p>Only one of {@link #createHttpDataSourceFactory()} and {@link
   * #createHttpDataSourceFactories()} should be implemented.
   */
  @ForOverride
  protected List<HttpDataSource.Factory> createHttpDataSourceFactories() throws Exception {
    throw new UnsupportedOperationException(
        "Either createHttpDataSourceFactory or createHttpDataSourceFactories must be implemented.");
  }

  @Override
  protected final DataSource createDataSource() throws Exception {
    return super.createDataSource();
  }

  @Override
  protected final ImmutableList<DataSource> createDataSources() throws Exception {
    List<HttpDataSource.Factory> factories = createHttpDataSourceFactoriesInternal();
    ImmutableList.Builder<DataSource> dataSources = ImmutableList.builder();
    for (int i = 0; i < factories.size(); i++) {
      dataSources.add(factories.get(i).createDataSource());
    }
    return dataSources.build();
  }

  @Override
  protected ImmutableList<TestResource> getTestResources() {
    if (httpsDataSourceTestEnv == null) {
      return httpDataSourceTestEnv.getServedResources();
    }
    return ImmutableList.<TestResource>builder()
        .addAll(httpDataSourceTestEnv.getServedResources())
        .addAll(httpsDataSourceTestEnv.getServedResources())
        .build();
  }

  @Override
  protected List<TestResource> getNotFoundResources() {
    if (httpsDataSourceTestEnv == null) {
      return httpDataSourceTestEnv.getNotFoundResources();
    }
    return ImmutableList.<TestResource>builder()
        .addAll(httpDataSourceTestEnv.getNotFoundResources())
        .addAll(httpsDataSourceTestEnv.getNotFoundResources())
        .build();
  }

  /**
   * Verifies that at least one {@link HttpDataSource.Factory} under test negotiates HTTP/2 over
   * HTTPS ALPN. Subclasses testing HTTP/1.1-only implementations should override and {@link
   * Ignore @Ignore} this test.
   */
  @Test
  public void open_https_negotiatesHttp2() throws Exception {
    assumeTrue(httpsDataSourceTestEnv != null);
    // Multi-factory suites may mix HTTP/2-capable and HTTP/1.1-only implementations (for example,
    // Ktor's Android engine alongside OkHttp, or Cronet's fallback provider alongside native
    // Cronet), so assert that at least one factory negotiates HTTP/2.
    AtomicBoolean negotiatedHttp2 = new AtomicBoolean();

    forAllHttpDataSourceFactories(
        /* useHttps= */ true,
        /* extraFailureInfo= */ null,
        (mockWebServer, factory) -> {
          mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("hello"));
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/test").toString()).build();
          HttpDataSource dataSource = factory.createDataSource();
          try {
            dataSource.open(dataSpec);
            DataSourceUtil.readToEnd(dataSource);
          } finally {
            dataSource.close();
          }
          RecordedRequest request = checkNotNull(mockWebServer.takeRequest(10, SECONDS));
          if (WebServerDispatcher.isHttp2Request(request)) {
            negotiatedHttp2.set(true);
          }
        });

    assertWithMessage("None of the HttpDataSource factories negotiated HTTP/2 over HTTPS.")
        .that(negotiatedHttp2.get())
        .isTrue();
  }

  @Test
  public void getResponseCode_open200_returns200OnlyWhileOpen() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("hello"));
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/test").toString()).build();

      int beforeOpen = dataSource.getResponseCode();
      dataSource.open(dataSpec);
      int whileOpen = dataSource.getResponseCode();
      dataSource.close();
      int afterClose = dataSource.getResponseCode();

      assertThat(beforeOpen).isLessThan(0);
      assertThat(whileOpen).isEqualTo(200);
      assertThat(afterClose).isLessThan(0);
    });
  }

  @Test
  public void getResponseCode_open206_returns206OnlyWhileOpen() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(206)
              .setHeader(HttpHeaders.CONTENT_RANGE, "bytes 5-9/10")
              .setBody("56789"));
      DataSpec dataSpec =
          new DataSpec.Builder()
              .setUri(mockWebServer.url("/test").toString())
              .setPosition(5)
              .build();

      int beforeOpen = dataSource.getResponseCode();
      dataSource.open(dataSpec);
      int whileOpen = dataSource.getResponseCode();
      dataSource.close();
      int afterClose = dataSource.getResponseCode();

      assertThat(beforeOpen).isLessThan(0);
      assertThat(whileOpen).isEqualTo(206);
      assertThat(afterClose).isLessThan(0);
    });
  }

  @Test
  public void open_invalidResponseCode_throwsInvalidResponseCodeException() throws Exception {
    for (int statusCode : new int[] {404, 500}) {
      forAllHttpDataSources(
          "statusCode=" + statusCode,
          (mockWebServer, dataSource) -> {
            mockWebServer.enqueue(
                new MockResponse()
                    .setResponseCode(statusCode)
                    .addHeader("X-Error-Header", "error-value")
                    .setBody("error body"));
            DataSpec dataSpec =
                new DataSpec.Builder().setUri(mockWebServer.url("/error").toString()).build();

            InvalidResponseCodeException exception =
                assertThrows(InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));
            int responseCodeBeforeClose = dataSource.getResponseCode();
            dataSource.close();
            int responseCodeAfterClose = dataSource.getResponseCode();

            assertThat(exception.responseCode).isEqualTo(statusCode);
            assertThat(exception.reason).isEqualTo(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS);
            assertThat(exception.type).isEqualTo(HttpDataSourceException.TYPE_OPEN);
            assertThat(exception.dataSpec).isEqualTo(dataSpec);
            assertThat(exception.responseBody).isEqualTo(Util.getUtf8Bytes("error body"));
            assertThat(exception.headerFields.get("X-Error-Header")).containsExactly("error-value");
            assertThat(exception.headerFields.get("x-error-header")).containsExactly("error-value");
            assertThat(responseCodeBeforeClose).isEqualTo(statusCode);
            assertThat(responseCodeAfterClose).isLessThan(0);
          });
    }
  }

  @Test
  public void open_positionOutOfRange416_throwsInvalidResponseCodeException() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(416)
              .setHeader(HttpHeaders.CONTENT_RANGE, "bytes */20"));
      DataSpec dataSpec =
          new DataSpec.Builder()
              .setUri(mockWebServer.url("/range").toString())
              .setPosition(25)
              .build();

      InvalidResponseCodeException exception =
          assertThrows(InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));
      int responseCodeBeforeClose = dataSource.getResponseCode();
      dataSource.close();
      int responseCodeAfterClose = dataSource.getResponseCode();

      assertThat(exception.responseCode).isEqualTo(416);
      assertThat(exception.reason).isEqualTo(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS);
      assertThat(exception.type).isEqualTo(HttpDataSourceException.TYPE_OPEN);
      assertThat(DataSourceException.isCausedByPositionOutOfRange(exception)).isTrue();
      assertThat(responseCodeBeforeClose).isEqualTo(416);
      assertThat(responseCodeAfterClose).isLessThan(0);
    });
  }

  @Test
  public void open_connectionFailed_throwsHttpDataSourceException() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      String unreachableUrl = mockWebServer.url("/unreachable").toString();
      mockWebServer.shutdown();
      DataSpec dataSpec = new DataSpec.Builder().setUri(unreachableUrl).build();

      int responseCodeBeforeOpen = dataSource.getResponseCode();
      HttpDataSourceException exception =
          assertThrows(HttpDataSourceException.class, () -> dataSource.open(dataSpec));
      int responseCodeAfterFailure = dataSource.getResponseCode();
      dataSource.close();
      int responseCodeAfterClose = dataSource.getResponseCode();

      assertThat(responseCodeBeforeOpen).isLessThan(0);
      assertThat(exception).isNotInstanceOf(InvalidResponseCodeException.class);
      assertThat(exception.type).isEqualTo(HttpDataSourceException.TYPE_OPEN);
      assertThat(exception.reason)
          .isEqualTo(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED);
      assertThat(exception.dataSpec).isEqualTo(dataSpec);
      assertThat(responseCodeAfterFailure).isLessThan(0);
      assertThat(responseCodeAfterClose).isLessThan(0);
    });
  }

  @Test
  public void read_responseShorterThanContentLength_throwsHttpDataSourceException()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      mockWebServer.setDispatcher(
          new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
              return createTruncatedContentLengthResponse(request);
            }
          });
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/test").toString()).build();

      long openedLength = dataSource.open(dataSpec);
      HttpDataSourceException exception =
          assertThrows(HttpDataSourceException.class, () -> DataSourceUtil.readToEnd(dataSource));

      assertThat(openedLength).isEqualTo(100);
      assertThat(exception).isNotInstanceOf(InvalidResponseCodeException.class);
      assertThat(exception.reason)
          .isEqualTo(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED);
      assertThat(exception.type).isEqualTo(HttpDataSourceException.TYPE_READ);
      assertThat(exception.dataSpec).isEqualTo(dataSpec);
    });
  }

  @Test
  public void open_responseTruncatedDuringSkip_throwsHttpDataSourceException() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      mockWebServer.setDispatcher(
          new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
              return createTruncatedContentLengthResponse(request);
            }
          });
      DataSpec dataSpec =
          new DataSpec.Builder()
              .setUri(mockWebServer.url("/test").toString())
              .setPosition(10)
              .build();

      HttpDataSourceException exception =
          assertThrows(HttpDataSourceException.class, () -> dataSource.open(dataSpec));

      assertThat(exception).isNotInstanceOf(InvalidResponseCodeException.class);
      assertThat(exception.reason)
          .isEqualTo(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED);
      assertThat(exception.type).isEqualTo(HttpDataSourceException.TYPE_OPEN);
      assertThat(exception.dataSpec).isEqualTo(dataSpec);
    });
  }

  @Test
  public void setDefaultRequestProperties_appliesToExistingAndNewSources() throws Exception {
    forAllHttpDataSourceFactories((mockWebServer, factory) -> {
      mockWebServer.enqueue(new MockResponse().setResponseCode(200));
      mockWebServer.enqueue(new MockResponse().setResponseCode(200));
      mockWebServer.enqueue(new MockResponse().setResponseCode(200));
      HttpDataSource dataSourceBefore = factory.createDataSource();
      Map<String, String> defaultProperties = new HashMap<>();
      defaultProperties.put("X-Default-1", "value1");
      defaultProperties.put("X-Default-2", "value2");
      factory.setDefaultRequestProperties(defaultProperties);
      defaultProperties.put("X-Default-1", "mutated");
      defaultProperties.put("X-Mutated", "extra");
      HttpDataSource dataSourceAfter = factory.createDataSource();
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/test").toString()).build();

      try {
        dataSourceBefore.open(dataSpec);
      } finally {
        dataSourceBefore.close();
      }
      try {
        dataSourceAfter.open(dataSpec);
      } finally {
        dataSourceAfter.close();
      }
      factory.setDefaultRequestProperties(ImmutableMap.of("X-Default-2", "updated"));
      try {
        dataSourceBefore.open(dataSpec);
      } finally {
        dataSourceBefore.close();
      }
      RecordedRequest request1 = checkNotNull(mockWebServer.takeRequest(10, SECONDS));
      RecordedRequest request2 = checkNotNull(mockWebServer.takeRequest(10, SECONDS));
      RecordedRequest request3 = checkNotNull(mockWebServer.takeRequest(10, SECONDS));

      assertThat(request1.getHeaders().values("X-Default-1")).containsExactly("value1");
      assertThat(request1.getHeaders().values("X-Default-2")).containsExactly("value2");
      assertThat(request1.getHeaders().values("X-Mutated")).isEmpty();
      assertThat(request2.getHeaders().values("X-Default-1")).containsExactly("value1");
      assertThat(request2.getHeaders().values("X-Default-2")).containsExactly("value2");
      assertThat(request2.getHeaders().values("X-Mutated")).isEmpty();
      assertThat(request3.getHeaders().values("X-Default-2")).containsExactly("updated");
      assertThat(request3.getHeaders().values("X-Default-1")).isEmpty();
    });
  }

  @Test
  public void open_requestHeaderPrecedence_dataSpecOverridesInstanceAndFactory() throws Exception {
    forAllHttpDataSourceFactories((mockWebServer, factory) -> {
      mockWebServer.enqueue(new MockResponse().setResponseCode(200));
      factory.setDefaultRequestProperties(
          ImmutableMap.of(
              "X-Factory",
              "factory",
              "X-Instance",
              "factory",
              "X-DataSpec",
              "factory",
              "X-DataSpec-Over-Factory",
              "factory"));
      HttpDataSource dataSource = factory.createDataSource();
      dataSource.setRequestProperty("X-Instance", "instance");
      dataSource.setRequestProperty("X-DataSpec", "instance");
      dataSource.setRequestProperty("X-Instance-Only", "instance");
      DataSpec dataSpec =
          new DataSpec.Builder()
              .setUri(mockWebServer.url("/test").toString())
              .setHttpRequestHeaders(
                  ImmutableMap.of(
                      "X-DataSpec",
                      "dataspec",
                      "X-DataSpec-Over-Factory",
                      "dataspec",
                      "X-DataSpec-Only",
                      "dataspec"))
              .build();

      try {
        dataSource.open(dataSpec);
      } finally {
        dataSource.close();
      }
      RecordedRequest request = checkNotNull(mockWebServer.takeRequest(10, SECONDS));

      assertThat(request.getHeaders().values("X-Factory")).containsExactly("factory");
      assertThat(request.getHeaders().values("X-Instance")).containsExactly("instance");
      assertThat(request.getHeaders().values("X-DataSpec")).containsExactly("dataspec");
      assertThat(request.getHeaders().values("X-DataSpec-Over-Factory"))
          .containsExactly("dataspec");
      assertThat(request.getHeaders().values("X-Instance-Only")).containsExactly("instance");
      assertThat(request.getHeaders().values("X-DataSpec-Only")).containsExactly("dataspec");
    });
  }

  @Test
  public void clearRequestProperty_removesOnlySpecifiedInstanceProperty() throws Exception {
    forAllHttpDataSourceFactories((mockWebServer, factory) -> {
      mockWebServer.enqueue(new MockResponse().setResponseCode(200));
      factory.setDefaultRequestProperties(ImmutableMap.of("X-Shadowed", "factory"));
      HttpDataSource dataSource = factory.createDataSource();
      dataSource.setRequestProperty("X-Shadowed", "instance");
      dataSource.setRequestProperty("X-First", "first");
      dataSource.setRequestProperty("X-Second", "second");
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/test").toString()).build();

      dataSource.clearRequestProperty("X-Shadowed");
      dataSource.clearRequestProperty("X-First");
      try {
        dataSource.open(dataSpec);
      } finally {
        dataSource.close();
      }
      RecordedRequest request = checkNotNull(mockWebServer.takeRequest(10, SECONDS));

      assertThat(request.getHeaders().values("X-Shadowed")).containsExactly("factory");
      assertThat(request.getHeaders().values("X-First")).isEmpty();
      assertThat(request.getHeaders().values("X-Second")).containsExactly("second");
    });
  }

  @Test
  public void clearAllRequestProperties_removesInstancePropertiesOnly() throws Exception {
    forAllHttpDataSourceFactories((mockWebServer, factory) -> {
      mockWebServer.enqueue(new MockResponse().setResponseCode(200));
      factory.setDefaultRequestProperties(
          ImmutableMap.of("X-Factory", "factory", "X-Shadowed", "factory"));
      HttpDataSource dataSource = factory.createDataSource();
      dataSource.setRequestProperty("X-Shadowed", "instance");
      dataSource.setRequestProperty("X-Instance", "instance");
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/test").toString()).build();

      dataSource.clearAllRequestProperties();
      try {
        dataSource.open(dataSpec);
      } finally {
        dataSource.close();
      }
      RecordedRequest request = checkNotNull(mockWebServer.takeRequest(10, SECONDS));

      assertThat(request.getHeaders().values("X-Factory")).containsExactly("factory");
      assertThat(request.getHeaders().values("X-Shadowed")).containsExactly("factory");
      assertThat(request.getHeaders().values("X-Instance")).isEmpty();
    });
  }

  @Test
  public void open_rangeDataSpec_sendsExpectedRangeHeader() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("0123456789abcdef"));
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(206)
              .setHeader(HttpHeaders.CONTENT_RANGE, "bytes 5-15/16")
              .setBody("56789abcdef"));
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(206)
              .setHeader(HttpHeaders.CONTENT_RANGE, "bytes 0-9/16")
              .setBody("0123456789"));
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(206)
              .setHeader(HttpHeaders.CONTENT_RANGE, "bytes 5-14/16")
              .setBody("56789abcde"));
      String url = mockWebServer.url("/range").toString();

      long length1;
      byte[] bytes1;
      try {
        length1 =
            dataSource.open(
                new DataSpec.Builder()
                    .setUri(url)
                    .setPosition(0)
                    .setLength(C.LENGTH_UNSET)
                    .build());
        bytes1 = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }
      long length2;
      byte[] bytes2;
      try {
        length2 =
            dataSource.open(
                new DataSpec.Builder()
                    .setUri(url)
                    .setPosition(5)
                    .setLength(C.LENGTH_UNSET)
                    .build());
        bytes2 = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }
      long length3;
      byte[] bytes3;
      try {
        length3 =
            dataSource.open(
                new DataSpec.Builder().setUri(url).setPosition(0).setLength(10).build());
        bytes3 = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }
      long length4;
      byte[] bytes4;
      try {
        length4 =
            dataSource.open(
                new DataSpec.Builder().setUri(url).setPosition(5).setLength(10).build());
        bytes4 = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }
      RecordedRequest request1 = checkNotNull(mockWebServer.takeRequest(10, SECONDS));
      RecordedRequest request2 = checkNotNull(mockWebServer.takeRequest(10, SECONDS));
      RecordedRequest request3 = checkNotNull(mockWebServer.takeRequest(10, SECONDS));
      RecordedRequest request4 = checkNotNull(mockWebServer.takeRequest(10, SECONDS));

      assertThat(request1.getHeaders().values(HttpHeaders.RANGE)).isEmpty();
      assertThat(length1).isEqualTo(16);
      assertThat(bytes1).isEqualTo(Util.getUtf8Bytes("0123456789abcdef"));
      assertThat(request2.getHeaders().values(HttpHeaders.RANGE)).containsExactly("bytes=5-");
      assertThat(length2).isEqualTo(11);
      assertThat(bytes2).isEqualTo(Util.getUtf8Bytes("56789abcdef"));
      assertThat(request3.getHeaders().values(HttpHeaders.RANGE)).containsExactly("bytes=0-9");
      assertThat(length3).isEqualTo(10);
      assertThat(bytes3).isEqualTo(Util.getUtf8Bytes("0123456789"));
      assertThat(request4.getHeaders().values(HttpHeaders.RANGE)).containsExactly("bytes=5-14");
      assertThat(length4).isEqualTo(10);
      assertThat(bytes4).isEqualTo(Util.getUtf8Bytes("56789abcde"));
    });
  }

  @Test
  public void open_headRequest_returnsContentLengthAndReadsNoBytes() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(200)
              .setHeader(HttpHeaders.CONTENT_LENGTH, "20")
              .addHeader("X-Head-Header", "head-value"));
      DataSpec dataSpec =
          new DataSpec.Builder()
              .setUri(mockWebServer.url("/head").toString())
              .setHttpMethod(DataSpec.HTTP_METHOD_HEAD)
              .build();

      long length;
      int responseCode;
      @Nullable List<String> headHeaderValues;
      int readResult;
      try {
        length = dataSource.open(dataSpec);
        responseCode = dataSource.getResponseCode();
        @Nullable List<String> values = dataSource.getResponseHeaders().get("X-Head-Header");
        headHeaderValues = values != null ? ImmutableList.copyOf(values) : null;
        readResult = dataSource.read(new byte[16], /* offset= */ 0, /* length= */ 16);
      } finally {
        dataSource.close();
      }
      RecordedRequest request = checkNotNull(mockWebServer.takeRequest(10, SECONDS));

      assertThat(request.getMethod()).isEqualTo("HEAD");
      assertThat(length).isEqualTo(20);
      assertThat(responseCode).isEqualTo(200);
      assertThat(headHeaderValues).containsExactly("head-value");
      assertThat(readResult).isEqualTo(C.RESULT_END_OF_INPUT);
    });
  }

  @Test
  public void open_sameProtocolGetRedirects_followsRedirectAndUpdatesUri() throws Exception {
    for (int statusCode : new int[] {301, 302, 303, 307, 308}) {
      forAllHttpDataSources(
          "statusCode=" + statusCode,
          (mockWebServer, dataSource) -> {
            String targetUrl = mockWebServer.url("/target").toString();
            mockWebServer.enqueue(
                redirectResponse(statusCode, targetUrl)
                    .addHeader("X-Redirect-Header", "redirect-only"));
            mockWebServer.enqueue(
                new MockResponse()
                    .setResponseCode(200)
                    .addHeader("X-Target-Header", "target-value")
                    .setBody("redirected body"));
            DataSpec dataSpec =
                new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

            @Nullable Uri resolvedUri;
            int responseCode;
            @Nullable List<String> redirectHeaderValues;
            @Nullable List<String> targetHeaderValues;
            byte[] body;
            try {
              dataSource.open(dataSpec);
              resolvedUri = dataSource.getUri();
              responseCode = dataSource.getResponseCode();
              Map<String, List<String>> responseHeaders = dataSource.getResponseHeaders();
              @Nullable List<String> rawRedirectValues = responseHeaders.get("X-Redirect-Header");
              redirectHeaderValues =
                  rawRedirectValues != null ? ImmutableList.copyOf(rawRedirectValues) : null;
              @Nullable List<String> values = responseHeaders.get("X-Target-Header");
              targetHeaderValues = values != null ? ImmutableList.copyOf(values) : null;
              body = DataSourceUtil.readToEnd(dataSource);
            } finally {
              dataSource.close();
            }

            assertThat(resolvedUri).isEqualTo(Uri.parse(targetUrl));
            assertThat(responseCode).isEqualTo(200);
            assertThat(redirectHeaderValues).isNull();
            assertThat(targetHeaderValues).containsExactly("target-value");
            assertThat(body).isEqualTo(Util.getUtf8Bytes("redirected body"));
            assertThat(takeAllRequestPaths(mockWebServer))
                .containsExactly("/original", "/target")
                .inOrder();
          });
    }
  }

  @Test
  public void open_chainedRelativeRedirect_followsToFinalUri() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      String finalUrl = mockWebServer.url("/final").toString();
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 302, "/step1"));
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 307, finalUrl));
      mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("final"));
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/start").toString()).build();

      @Nullable Uri resolvedUri;
      byte[] body;
      try {
        dataSource.open(dataSpec);
        resolvedUri = dataSource.getUri();
        body = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }

      assertThat(resolvedUri).isEqualTo(Uri.parse(finalUrl));
      assertThat(body).isEqualTo(Util.getUtf8Bytes("final"));
      assertThat(takeAllRequestPaths(mockWebServer))
          .containsExactly("/start", "/step1", "/final")
          .inOrder();
    });
  }

  @Test
  public void open_reusedInstance_readsSubsequentResourceAndClearsOldHeaders() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      String secondUrl = mockWebServer.url("/second").toString();
      mockWebServer.enqueue(
          new MockResponse().setResponseCode(200).addHeader("X-First", "1").setBody("first"));
      mockWebServer.enqueue(
          new MockResponse().setResponseCode(200).addHeader("X-Second", "2").setBody("second"));
      DataSpec firstSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/first").toString()).build();
      DataSpec secondSpec = new DataSpec.Builder().setUri(secondUrl).build();

      try {
        dataSource.open(firstSpec);
        DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }
      @Nullable Uri secondUri;
      int secondResponseCode;
      @Nullable List<String> firstHeaderValues;
      @Nullable List<String> secondHeaderValues;
      byte[] secondBytes;
      try {
        dataSource.open(secondSpec);
        secondUri = dataSource.getUri();
        secondResponseCode = dataSource.getResponseCode();
        Map<String, List<String>> responseHeaders = dataSource.getResponseHeaders();
        @Nullable List<String> rawFirstValues = responseHeaders.get("X-First");
        firstHeaderValues = rawFirstValues != null ? ImmutableList.copyOf(rawFirstValues) : null;
        @Nullable List<String> values = responseHeaders.get("X-Second");
        secondHeaderValues = values != null ? ImmutableList.copyOf(values) : null;
        secondBytes = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }

      assertThat(secondUri).isEqualTo(Uri.parse(secondUrl));
      assertThat(secondResponseCode).isEqualTo(200);
      assertThat(firstHeaderValues).isNull();
      assertThat(secondHeaderValues).containsExactly("2");
      assertThat(secondBytes).isEqualTo(Util.getUtf8Bytes("second"));
    });
  }

  @Test
  public void open_afterFailedOpenAndClose_succeedsOnSameInstance() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      String okUrl = mockWebServer.url("/ok").toString();
      mockWebServer.enqueue(new MockResponse().setResponseCode(404).setBody("not found"));
      mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("recovered"));
      DataSpec errorSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/error").toString()).build();
      DataSpec okSpec = new DataSpec.Builder().setUri(okUrl).build();

      try {
        assertThrows(InvalidResponseCodeException.class, () -> dataSource.open(errorSpec));
      } finally {
        dataSource.close();
      }
      @Nullable Uri recoveredUri;
      int recoveredResponseCode;
      byte[] recoveredBytes;
      try {
        dataSource.open(okSpec);
        recoveredUri = dataSource.getUri();
        recoveredResponseCode = dataSource.getResponseCode();
        recoveredBytes = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }

      assertThat(recoveredUri).isEqualTo(Uri.parse(okUrl));
      assertThat(recoveredResponseCode).isEqualTo(200);
      assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("recovered"));
    });
  }

  @Test
  public void transferListener_reportsIsNetworkTrue() throws Exception {
    forAllHttpDataSourceFactories((mockWebServer, factory) -> {
      mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("hello"));
      mockWebServer.enqueue(new MockResponse().setResponseCode(404).setBody("error"));
      HttpDataSource okSource = factory.createDataSource();
      HttpDataSource errorSource = factory.createDataSource();
      RecordingTransferListener okListener = new RecordingTransferListener();
      RecordingTransferListener errorListener = new RecordingTransferListener();
      okSource.addTransferListener(okListener);
      errorSource.addTransferListener(errorListener);
      DataSpec okSpec = new DataSpec.Builder().setUri(mockWebServer.url("/ok").toString()).build();
      DataSpec errorSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/error").toString()).build();

      try {
        okSource.open(okSpec);
        DataSourceUtil.readToEnd(okSource);
      } finally {
        okSource.close();
      }
      try {
        assertThrows(InvalidResponseCodeException.class, () -> errorSource.open(errorSpec));
      } finally {
        errorSource.close();
      }

      assertThat(okListener.initializingIsNetwork).containsExactly(true);
      assertThat(okListener.startIsNetwork).containsExactly(true);
      assertThat(okListener.bytesTransferredIsNetwork).isNotEmpty();
      assertThat(okListener.bytesTransferredIsNetwork).doesNotContain(false);
      assertThat(okListener.endIsNetwork).containsExactly(true);
      assertThat(errorListener.initializingIsNetwork).containsExactly(true);
      assertThat(errorListener.startIsNetwork).isEmpty();
      assertThat(errorListener.bytesTransferredIsNetwork).isEmpty();
      assertThat(errorListener.endIsNetwork).isEmpty();
    });
  }

  @Test
  public void open_permanentRedirect301And308_reusesRedirectedUri() throws Exception {
    for (int statusCode : new int[] {301, 308}) {
      forAllHttpDataSources(
          "statusCode=" + statusCode,
          (mockWebServer, dataSource) -> {
            String redirectedUrl = mockWebServer.url("/redirected").toString();
            mockWebServer.enqueue(redirectResponse(statusCode, redirectedUrl));
            mockWebServer.enqueue(new MockResponse().setBody("first"));
            mockWebServer.enqueue(new MockResponse().setBody("second"));
            DataSpec dataSpec =
                new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

            dataSource.open(dataSpec);
            @Nullable Uri firstUri = dataSource.getUri();
            dataSource.close();
            dataSource.open(dataSpec);
            @Nullable Uri secondUri = dataSource.getUri();
            byte[] secondBytes = DataSourceUtil.readToEnd(dataSource);
            dataSource.close();

            assertThat(firstUri).isEqualTo(Uri.parse(redirectedUrl));
            assertThat(secondUri).isEqualTo(Uri.parse(redirectedUrl));
            assertThat(secondBytes).isEqualTo(Util.getUtf8Bytes("second"));
            assertThat(takeAllRequestPaths(mockWebServer))
                .containsExactly("/original", "/redirected", "/redirected")
                .inOrder();
          });
    }
  }

  @Test
  public void open_permanentRedirect301FlagDisabled_doesNotReuseUri() throws Exception {
    Flags.disableFlag(Flags.FLAG_REUSE_PERMANENT_REDIRECTED_URI);
    forAllHttpDataSources((mockWebServer, dataSource) ->
        assertRedirectNotReused(
            mockWebServer, dataSource, /* statusCode= */ 301, /* cacheControl= */ null));
  }

  @Test
  public void open_temporaryRedirect302And307_doesNotReuseUri() throws Exception {
    for (int statusCode : new int[] {302, 307}) {
      forAllHttpDataSources(
          "statusCode=" + statusCode,
          (mockWebServer, dataSource) ->
              assertRedirectNotReused(
                  mockWebServer, dataSource, statusCode, /* cacheControl= */ null));
    }
  }

  @Test
  public void open_permanentThenTemporaryRedirect_reusesPermanentPrefix() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      String permanentUrl = mockWebServer.url("/permanent").toString();
      String temp1Url = mockWebServer.url("/temp1").toString();
      String temp2Url = mockWebServer.url("/temp2").toString();
      String temp3Url = mockWebServer.url("/temp3").toString();
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 301, permanentUrl));
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 302, temp1Url));
      mockWebServer.enqueue(new MockResponse().setBody("one"));
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 302, temp2Url));
      mockWebServer.enqueue(new MockResponse().setBody("two"));
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 302, temp3Url));
      mockWebServer.enqueue(new MockResponse().setBody("three"));
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

      dataSource.open(dataSpec);
      @Nullable Uri firstResolvedUri = dataSource.getUri();
      dataSource.close();
      dataSource.open(dataSpec);
      @Nullable Uri secondResolvedUri = dataSource.getUri();
      dataSource.close();
      dataSource.open(dataSpec);
      @Nullable Uri thirdResolvedUri = dataSource.getUri();
      dataSource.close();

      assertThat(firstResolvedUri).isEqualTo(Uri.parse(temp1Url));
      assertThat(secondResolvedUri).isEqualTo(Uri.parse(temp2Url));
      assertThat(thirdResolvedUri).isEqualTo(Uri.parse(temp3Url));
      assertThat(takeAllRequestPaths(mockWebServer))
          .containsExactly(
              "/original", "/permanent", "/temp1", "/permanent", "/temp2", "/permanent", "/temp3")
          .inOrder();
    });
  }

  @Test
  public void open_permanentRedirectNoStore_doesNotReuseUri() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) ->
        assertRedirectNotReused(
            mockWebServer, dataSource, /* statusCode= */ 301, /* cacheControl= */ "no-store"));
  }

  @Test
  public void open_reusedPermanentRedirectFails_clearsCacheAndThrows() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      String staleUrl = mockWebServer.url("/stale").toString();
      String freshUrl = mockWebServer.url("/fresh").toString();
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 301, staleUrl));
      mockWebServer.enqueue(new MockResponse().setBody("initial"));
      mockWebServer.enqueue(new MockResponse().setResponseCode(404));
      mockWebServer.enqueue(redirectResponse(/* responseCode= */ 301, freshUrl));
      mockWebServer.enqueue(new MockResponse().setBody("fresh"));
      mockWebServer.enqueue(new MockResponse().setBody("cached"));
      DataSpec dataSpec =
          new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

      dataSource.open(dataSpec);
      dataSource.close();
      InvalidResponseCodeException exception =
          assertThrows(InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));
      dataSource.close();
      dataSource.open(dataSpec);
      @Nullable Uri recoveredUri = dataSource.getUri();
      byte[] recoveredBytes = DataSourceUtil.readToEnd(dataSource);
      dataSource.close();
      dataSource.open(dataSpec);
      byte[] reusedBytes = DataSourceUtil.readToEnd(dataSource);
      dataSource.close();

      assertThat(exception.responseCode).isEqualTo(404);
      assertThat(exception.dataSpec).isEqualTo(dataSpec);
      assertThat(recoveredUri).isEqualTo(Uri.parse(freshUrl));
      assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("fresh"));
      assertThat(reusedBytes).isEqualTo(Util.getUtf8Bytes("cached"));
      assertThat(takeAllRequestPaths(mockWebServer))
          .containsExactly("/original", "/stale", "/stale", "/original", "/fresh", "/fresh")
          .inOrder();
    });
  }

  @Test
  public void open_crossOriginPermanentRedirectWithSensitiveHeader_doesNotReuse() throws Exception {
    forAllHttpDataSources((mockWebServer, dataSource) -> {
      try (MockWebServer targetServer = new MockWebServer()) {
        if (mockWebServer.url("/").isHttps()) {
          targetServer.useHttps(
              HttpDataSourceTestEnv.getLocalhostSslSocketFactory(), /* tunnelProxy= */ false);
        }
        targetServer.start();
        String targetUrl = targetServer.url("/redirected").toString();
        mockWebServer.enqueue(redirectResponse(/* responseCode= */ 301, targetUrl));
        targetServer.enqueue(new MockResponse().setBody("first"));
        mockWebServer.enqueue(redirectResponse(/* responseCode= */ 301, targetUrl));
        targetServer.enqueue(new MockResponse().setBody("second"));
        DataSpec dataSpec =
            new DataSpec.Builder()
                .setUri(mockWebServer.url("/original").toString())
                .setHttpRequestHeaders(ImmutableMap.of(HttpHeaders.AUTHORIZATION, "Bearer secret"))
                .build();

        dataSource.open(dataSpec);
        @Nullable Uri firstUri = dataSource.getUri();
        dataSource.close();
        dataSource.open(dataSpec);
        @Nullable Uri secondUri = dataSource.getUri();
        dataSource.close();

        assertThat(firstUri).isEqualTo(Uri.parse(targetUrl));
        assertThat(secondUri).isEqualTo(Uri.parse(targetUrl));
        assertThat(takeAllRequestPaths(mockWebServer))
            .containsExactly("/original", "/original")
            .inOrder();
        assertThat(takeAllRequestPaths(targetServer))
            .containsExactly("/redirected", "/redirected")
            .inOrder();
      }
    });
  }

  private List<HttpDataSource.Factory> createHttpDataSourceFactoriesInternal() throws Exception {
    try {
      List<HttpDataSource.Factory> factories = createHttpDataSourceFactories();
      checkState(!factories.isEmpty(), "Must provide at least one HttpDataSource.Factory");
      assertThrows(UnsupportedOperationException.class, this::createHttpDataSourceFactory);
      return factories;
    } catch (UnsupportedOperationException e) {
      // Expected if createHttpDataSourceFactories is not implemented.
      try {
        return ImmutableList.of(createHttpDataSourceFactory());
      } catch (UnsupportedOperationException factoryNotImplemented) {
        throw new IllegalStateException(
            "Either createHttpDataSourceFactory or createHttpDataSourceFactories must be"
                + " implemented.",
            factoryNotImplemented);
      }
    }
  }

  private void forAllHttpDataSourceFactories(HttpDataSourceFactoryTest test) throws Exception {
    forAllHttpDataSourceFactories(/* extraFailureInfo= */ null, test);
  }

  private void forAllHttpDataSourceFactories(
      @Nullable String extraFailureInfo, HttpDataSourceFactoryTest test) throws Exception {
    forAllHttpDataSourceFactories(/* useHttps= */ false, extraFailureInfo, test);
    if (httpsDataSourceTestEnv != null) {
      forAllHttpDataSourceFactories(/* useHttps= */ true, extraFailureInfo, test);
    }
  }

  private void forAllHttpDataSourceFactories(
      boolean useHttps, @Nullable String extraFailureInfo, HttpDataSourceFactoryTest test)
      throws Exception {
    List<HttpDataSource.Factory> factories = createHttpDataSourceFactoriesInternal();
    String schemeLabel = useHttps ? "https" : "http";
    String failureInfo =
        isNullOrEmpty(extraFailureInfo) ? schemeLabel : schemeLabel + ", " + extraFailureInfo;
    for (int i = 0; i < factories.size(); i++) {
      additionalFailureInfo.setInfo(getFailureLabel(factories, i, failureInfo));
      try (MockWebServer mockWebServer = new MockWebServer()) {
        if (useHttps) {
          mockWebServer.useHttps(
              HttpDataSourceTestEnv.getLocalhostSslSocketFactory(), /* tunnelProxy= */ false);
        }
        mockWebServer.start();
        test.run(mockWebServer, factories.get(i));
      }
      additionalFailureInfo.setInfo(null);
    }
  }

  private void forAllHttpDataSources(HttpDataSourceTest test) throws Exception {
    forAllHttpDataSources(/* extraFailureInfo= */ null, test);
  }

  private void forAllHttpDataSources(@Nullable String extraFailureInfo, HttpDataSourceTest test)
      throws Exception {
    forAllHttpDataSourceFactories(
        extraFailureInfo,
        (mockWebServer, factory) -> {
          HttpDataSource dataSource = factory.createDataSource();
          try {
            test.run(mockWebServer, dataSource);
          } finally {
            dataSource.close();
          }
        });
  }

  private static @Nullable String getFailureLabel(
      List<HttpDataSource.Factory> factories, int factoryIndex, @Nullable String extraFailureInfo) {
    String factoryLabel = getFactoryLabel(factories, factoryIndex);
    if (isNullOrEmpty(extraFailureInfo)) {
      return factoryLabel.isEmpty() ? null : factoryLabel;
    } else if (factoryLabel.isEmpty()) {
      return extraFailureInfo;
    } else {
      return factoryLabel + ", " + extraFailureInfo;
    }
  }

  private static String getFactoryLabel(List<HttpDataSource.Factory> factories, int factoryIndex) {
    if (factories.size() == 1) {
      return "";
    }
    return String.format("httpDataSourceFactory[%s]", factoryIndex);
  }

  private static void assertRedirectNotReused(
      MockWebServer mockWebServer,
      HttpDataSource dataSource,
      int statusCode,
      @Nullable String cacheControl)
      throws Exception {
    String redirectedUrl = mockWebServer.url("/redirected").toString();
    for (String body : new String[] {"first", "second"}) {
      MockResponse redirect = redirectResponse(statusCode, redirectedUrl);
      if (cacheControl != null) {
        redirect.addHeader(HttpHeaders.CACHE_CONTROL, cacheControl);
      }
      mockWebServer.enqueue(redirect);
      mockWebServer.enqueue(new MockResponse().setBody(body));
    }
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

    dataSource.open(dataSpec);
    dataSource.close();
    dataSource.open(dataSpec);
    dataSource.close();

    assertThat(takeAllRequestPaths(mockWebServer))
        .containsExactly("/original", "/redirected", "/original", "/redirected")
        .inOrder();
  }

  private static MockResponse createTruncatedContentLengthResponse(RecordedRequest request) {
    MockResponse response =
        new MockResponse().setBody("hello").setHeader(HttpHeaders.CONTENT_LENGTH, "100");
    if (!WebServerDispatcher.isHttp2Request(request)) {
      // HTTP/1.1 clients wait for remaining Content-Length bytes unless the server closes the
      // connection; HTTP/2 terminates cleanly with END_STREAM.
      response.setSocketPolicy(SocketPolicy.DISCONNECT_AT_END);
    }
    return response;
  }

  private static MockResponse redirectResponse(int responseCode, String location) {
    return new MockResponse()
        .setResponseCode(responseCode)
        .addHeader(HttpHeaders.LOCATION, location);
  }

  private static List<String> takeAllRequestPaths(MockWebServer mockWebServer)
      throws InterruptedException {
    int count = mockWebServer.getRequestCount();
    List<String> paths = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      RecordedRequest request = checkNotNull(mockWebServer.takeRequest(10, SECONDS));
      paths.add(checkNotNull(request.getPath()));
    }
    return paths;
  }

  private interface HttpDataSourceFactoryTest {
    void run(MockWebServer mockWebServer, HttpDataSource.Factory factory) throws Exception;
  }

  private interface HttpDataSourceTest {
    void run(MockWebServer mockWebServer, HttpDataSource dataSource) throws Exception;
  }

  private static final class RecordingTransferListener implements TransferListener {
    private final List<Boolean> initializingIsNetwork = new ArrayList<>();
    private final List<Boolean> startIsNetwork = new ArrayList<>();
    private final List<Boolean> bytesTransferredIsNetwork = new ArrayList<>();
    private final List<Boolean> endIsNetwork = new ArrayList<>();

    @Override
    public void onTransferInitializing(DataSource source, DataSpec dataSpec, boolean isNetwork) {
      initializingIsNetwork.add(isNetwork);
    }

    @Override
    public void onTransferStart(DataSource source, DataSpec dataSpec, boolean isNetwork) {
      startIsNetwork.add(isNetwork);
    }

    @Override
    public void onBytesTransferred(
        DataSource source, DataSpec dataSpec, boolean isNetwork, int bytesTransferred) {
      bytesTransferredIsNetwork.add(isNetwork);
    }

    @Override
    public void onTransferEnd(DataSource source, DataSpec dataSpec, boolean isNetwork) {
      endIsNetwork.add(isNetwork);
    }
  }
}
