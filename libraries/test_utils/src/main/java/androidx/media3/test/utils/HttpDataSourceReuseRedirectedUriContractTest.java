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

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.base.Strings.isNullOrEmpty;
import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;

import android.net.Uri;
import androidx.annotation.RestrictTo;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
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
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import okio.Buffer;
import org.jspecify.annotations.Nullable;
import org.junit.Ignore;
import org.junit.Rule;
import org.junit.Test;

/**
 * A collection of contract tests verifying {@code reuseRedirectedUri} behavior across {@link
 * HttpDataSource} implementations.
 *
 * <p>Subclasses should only include the logic necessary to construct the {@link
 * HttpDataSource.Factory} instances (implementing {@link #createHttpDataSourceFactories(boolean)}).
 * They shouldn't include any new {@link Test @Test} methods - implementation-specific tests should
 * be in a separate class.
 *
 * <p>Most implementations should pass all these tests. If necessary, subclasses can disable tests
 * by overriding the {@link Test @Test} method with a no-op implementation. It's recommended (but
 * not required) to also annotate this {@link Ignore @Ignore} so that JUnit correctly reports the
 * test as skipped/ignored instead of passing.
 */
@RestrictTo(LIBRARY_GROUP)
public abstract class HttpDataSourceReuseRedirectedUriContractTest {

  @Rule public final AdditionalFailureInfo additionalFailureInfo = new AdditionalFailureInfo();

  /**
   * Creates and returns a list of {@link HttpDataSource.Factory} instances with {@code
   * reuseRedirectedUri} configured as requested.
   */
  @ForOverride
  protected abstract List<HttpDataSource.Factory> createHttpDataSourceFactories(
      boolean reuseRedirectedUri) throws Exception;

  @Test
  public void open_disabled_doesNotReuseUri() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ false,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("first"));
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("second"));
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          dataSource.open(dataSpec);
          dataSource.close();
          dataSource.open(dataSpec);
          dataSource.close();

          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/redirected", "/original", "/redirected")
              .inOrder();
        });
  }

  @Test
  public void open_enabled_reusesRedirectedUri() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("0123456789abcdef"));
          mockWebServer.enqueue(
              new MockResponse()
                  .setResponseCode(206)
                  .setHeader(HttpHeaders.CONTENT_RANGE, "bytes 4-7/16")
                  .setBody("4567"));
          RecordingTransferListener listener = new RecordingTransferListener();
          dataSource.addTransferListener(listener);
          DataSpec firstSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();
          DataSpec rangeSpec =
              new DataSpec.Builder()
                  .setUri(mockWebServer.url("/original").toString())
                  .setPosition(4)
                  .setLength(4)
                  .build();

          dataSource.open(firstSpec);
          @Nullable Uri firstUri = dataSource.getUri();
          dataSource.close();
          dataSource.open(rangeSpec);
          @Nullable Uri secondUri = dataSource.getUri();
          byte[] rangeBytes = DataSourceUtil.readToEnd(dataSource);
          dataSource.close();

          assertThat(firstUri).isEqualTo(Uri.parse(redirectedUrl));
          assertThat(secondUri).isEqualTo(Uri.parse(redirectedUrl));
          assertThat(rangeBytes).isEqualTo(Util.getUtf8Bytes("4567"));
          assertThat(listener.initializingSpecs).containsExactly(firstSpec, rangeSpec).inOrder();
          assertThat(listener.startedSpecs).containsExactly(firstSpec, rangeSpec).inOrder();
          assertThat(listener.endedSpecs).containsExactly(firstSpec, rangeSpec).inOrder();
          ImmutableList<RecordedRequest> requests = takeAllRequests(mockWebServer);
          assertThat(requests).hasSize(3);
          assertThat(requests.get(0).getPath()).isEqualTo("/original");
          assertThat(requests.get(1).getPath()).isEqualTo("/redirected");
          assertThat(requests.get(2).getPath()).isEqualTo("/redirected");
          assertThat(requests.get(2).getHeader(HttpHeaders.RANGE)).isEqualTo("bytes=4-7");
        });
  }

  @Test
  public void open_headRequest_reusesRedirectedUri() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(
              new MockResponse().setResponseCode(200).setHeader(HttpHeaders.CONTENT_LENGTH, "10"));
          mockWebServer.enqueue(
              new MockResponse().setResponseCode(200).setHeader(HttpHeaders.CONTENT_LENGTH, "10"));
          DataSpec headSpec =
              new DataSpec.Builder()
                  .setUri(mockWebServer.url("/original").toString())
                  .setHttpMethod(DataSpec.HTTP_METHOD_HEAD)
                  .build();

          dataSource.open(headSpec);
          dataSource.close();
          dataSource.open(headSpec);
          @Nullable Uri secondUri = dataSource.getUri();
          dataSource.close();

          assertThat(secondUri).isEqualTo(Uri.parse(redirectedUrl));
          ImmutableList<RecordedRequest> requests = takeAllRequests(mockWebServer);
          assertThat(requests).hasSize(3);
          assertThat(requests.get(0).getPath()).isEqualTo("/original");
          assertThat(requests.get(0).getMethod()).isEqualTo("HEAD");
          assertThat(requests.get(1).getPath()).isEqualTo("/redirected");
          assertThat(requests.get(1).getMethod()).isEqualTo("HEAD");
          assertThat(requests.get(2).getPath()).isEqualTo("/redirected");
          assertThat(requests.get(2).getMethod()).isEqualTo("HEAD");
        });
  }

  @Test
  public void open_differentOriginalUri_clearsCache() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("first"));
          mockWebServer.enqueue(new MockResponse().setBody("other"));
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("again"));
          DataSpec firstSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/first").toString()).build();
          DataSpec otherSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/other").toString()).build();

          dataSource.open(firstSpec);
          dataSource.close();
          dataSource.open(otherSpec);
          dataSource.close();
          dataSource.open(firstSpec);
          dataSource.close();

          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/first", "/redirected", "/other", "/first", "/redirected")
              .inOrder();
        });
  }

  @Test
  public void open_postRequest_doesNotReuseOrClearCache() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("get1"));
          mockWebServer.enqueue(new MockResponse().setBody("post"));
          mockWebServer.enqueue(new MockResponse().setBody("get2"));
          DataSpec getSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();
          DataSpec postSpec =
              new DataSpec.Builder()
                  .setUri(mockWebServer.url("/original").toString())
                  .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                  .setHttpBody(new byte[] {1, 2})
                  .setHttpRequestHeaders(ImmutableMap.of(HttpHeaders.CONTENT_TYPE, "text/plain"))
                  .build();

          dataSource.open(getSpec);
          dataSource.close();
          dataSource.open(postSpec);
          dataSource.close();
          dataSource.open(getSpec);
          dataSource.close();

          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/redirected", "/original", "/redirected")
              .inOrder();
        });
  }

  @Test
  public void open_chainedRedirects_cachesFinalUri() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String hop1Url = mockWebServer.url("/hop1").toString();
          String hop2Url = mockWebServer.url("/hop2").toString();
          mockWebServer.enqueue(redirectResponse(hop1Url));
          mockWebServer.enqueue(new MockResponse().setBody("one"));
          mockWebServer.enqueue(redirectResponse(hop2Url));
          mockWebServer.enqueue(new MockResponse().setBody("two"));
          mockWebServer.enqueue(new MockResponse().setBody("three"));
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          dataSource.open(dataSpec);
          dataSource.close();
          dataSource.open(dataSpec);
          @Nullable Uri secondUri = dataSource.getUri();
          dataSource.close();
          dataSource.open(dataSpec);
          @Nullable Uri thirdUri = dataSource.getUri();
          dataSource.close();

          assertThat(secondUri).isEqualTo(Uri.parse(hop2Url));
          assertThat(thirdUri).isEqualTo(Uri.parse(hop2Url));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/hop1", "/hop1", "/hop2", "/hop2")
              .inOrder();
        });
  }

  @Test
  public void open_reusedUriFails404_clearsCacheAndThrows() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String staleUrl = mockWebServer.url("/stale").toString();
          String freshUrl = mockWebServer.url("/fresh").toString();
          mockWebServer.enqueue(redirectResponse(staleUrl));
          mockWebServer.enqueue(new MockResponse().setBody("initial"));
          mockWebServer.enqueue(new MockResponse().setResponseCode(404));
          mockWebServer.enqueue(redirectResponse(freshUrl));
          mockWebServer.enqueue(new MockResponse().setBody("fresh"));
          mockWebServer.enqueue(new MockResponse().setBody("cached"));
          RecordingTransferListener listener = new RecordingTransferListener();
          dataSource.addTransferListener(listener);
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          dataSource.open(dataSpec);
          dataSource.close();
          listener.initializingSpecs.clear();
          listener.startedSpecs.clear();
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
          assertThat(listener.initializingSpecs).containsExactly(dataSpec, dataSpec, dataSpec);
          assertThat(listener.startedSpecs).containsExactly(dataSpec, dataSpec);
          assertThat(recoveredUri).isEqualTo(Uri.parse(freshUrl));
          assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("fresh"));
          assertThat(reusedBytes).isEqualTo(Util.getUtf8Bytes("cached"));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/stale", "/stale", "/original", "/fresh", "/fresh")
              .inOrder();
        });
  }

  @Test
  public void open_reusedUriFails416_clearsCacheAndThrows() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String staleUrl = mockWebServer.url("/stale").toString();
          String freshUrl = mockWebServer.url("/fresh").toString();
          mockWebServer.enqueue(redirectResponse(staleUrl));
          mockWebServer.enqueue(new MockResponse().setBody("initial"));
          mockWebServer.enqueue(
              new MockResponse()
                  .setResponseCode(416)
                  .addHeader(HttpHeaders.CONTENT_RANGE, "bytes */2"));
          mockWebServer.enqueue(redirectResponse(freshUrl));
          mockWebServer.enqueue(
              new MockResponse()
                  .setResponseCode(206)
                  .addHeader(HttpHeaders.CONTENT_RANGE, "bytes 5-9/10")
                  .setBody("56789"));
          DataSpec initialSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();
          DataSpec seekSpec =
              new DataSpec.Builder()
                  .setUri(mockWebServer.url("/original").toString())
                  .setPosition(5)
                  .build();

          dataSource.open(initialSpec);
          dataSource.close();
          InvalidResponseCodeException exception =
              assertThrows(InvalidResponseCodeException.class, () -> dataSource.open(seekSpec));
          dataSource.close();
          dataSource.open(seekSpec);
          byte[] recoveredBytes = DataSourceUtil.readToEnd(dataSource);
          dataSource.close();

          assertThat(exception.responseCode).isEqualTo(416);
          assertThat(exception.dataSpec).isEqualTo(seekSpec);
          assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("56789"));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/stale", "/stale", "/original", "/fresh")
              .inOrder();
        });
  }

  @Test
  public void open_atEof416_cachesRedirectAndKeepsCache() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(
              new MockResponse()
                  .setResponseCode(416)
                  .addHeader(HttpHeaders.CONTENT_RANGE, "bytes */10")
                  .setBody("Range Not Satisfiable"));
          mockWebServer.enqueue(new MockResponse().setBody("0123456789"));
          mockWebServer.enqueue(
              new MockResponse()
                  .setResponseCode(416)
                  .addHeader(HttpHeaders.CONTENT_RANGE, "bytes */10")
                  .setBody("Range Not Satisfiable"));
          mockWebServer.enqueue(new MockResponse().setBody("again"));
          DataSpec eofSpec =
              new DataSpec.Builder()
                  .setUri(mockWebServer.url("/original").toString())
                  .setPosition(10)
                  .build();
          DataSpec initialSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          long eofOpenResult = dataSource.open(eofSpec);
          @Nullable Uri eofUri = dataSource.getUri();
          int eofRead = dataSource.read(new byte[1], /* offset= */ 0, /* length= */ 1);
          dataSource.close();
          // Partially read the 10-byte response so bytesRemaining > 0 before the second 416-at-EOF
          // open.
          dataSource.open(initialSpec);
          @Nullable Uri secondUri = dataSource.getUri();
          byte[] partialBuffer = new byte[4];
          int partialRead =
              dataSource.read(partialBuffer, /* offset= */ 0, /* length= */ partialBuffer.length);
          dataSource.close();
          long secondEofOpenResult = dataSource.open(eofSpec);
          int secondEofRead = dataSource.read(new byte[1], /* offset= */ 0, /* length= */ 1);
          dataSource.close();
          dataSource.open(initialSpec);
          byte[] secondBody = DataSourceUtil.readToEnd(dataSource);
          dataSource.close();

          assertThat(eofOpenResult).isEqualTo(0);
          assertThat(eofUri).isEqualTo(Uri.parse(redirectedUrl));
          assertThat(eofRead).isEqualTo(C.RESULT_END_OF_INPUT);
          assertThat(secondUri).isEqualTo(Uri.parse(redirectedUrl));
          assertThat(partialRead).isGreaterThan(0);
          assertThat(secondEofOpenResult).isEqualTo(0);
          assertThat(secondEofRead).isEqualTo(C.RESULT_END_OF_INPUT);
          assertThat(secondBody).isEqualTo(Util.getUtf8Bytes("again"));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly(
                  "/original", "/redirected", "/redirected", "/redirected", "/redirected")
              .inOrder();
        });
  }

  @Test
  public void open_initialRedirectSkipFails_doesNotCacheRedirect() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String staleUrl = mockWebServer.url("/stale").toString();
          String freshUrl = mockWebServer.url("/fresh").toString();
          mockWebServer.enqueue(redirectResponse(staleUrl));
          mockWebServer.enqueue(new MockResponse().setBody("abcd"));
          mockWebServer.enqueue(redirectResponse(freshUrl));
          mockWebServer.enqueue(new MockResponse().setBody("fresh"));
          DataSpec skipSpec =
              new DataSpec.Builder()
                  .setUri(mockWebServer.url("/original").toString())
                  .setPosition(10)
                  .build();
          DataSpec retrySpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          HttpDataSourceException exception =
              assertThrows(HttpDataSourceException.class, () -> dataSource.open(skipSpec));
          dataSource.close();
          dataSource.open(retrySpec);
          byte[] recoveredBytes = DataSourceUtil.readToEnd(dataSource);
          dataSource.close();

          assertThat(exception.reason)
              .isEqualTo(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
          assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("fresh"));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/stale", "/original", "/fresh")
              .inOrder();
        });
  }

  @Test
  public void read_reusedUriFailureBeforeFirstByte_clearsCache() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("initial"));
          mockWebServer.enqueue(
              new MockResponse()
                  .setHeader(HttpHeaders.CONTENT_LENGTH, "16")
                  .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END));
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("recovered"));
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          dataSource.open(dataSpec);
          dataSource.close();
          dataSource.open(dataSpec);
          HttpDataSourceException exception =
              assertThrows(
                  HttpDataSourceException.class, () -> DataSourceUtil.readToEnd(dataSource));
          dataSource.close();
          dataSource.open(dataSpec);
          byte[] recoveredBytes = DataSourceUtil.readToEnd(dataSource);
          dataSource.close();

          assertThat(exception.type).isEqualTo(HttpDataSourceException.TYPE_READ);
          assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("recovered"));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly(
                  "/original", "/redirected", "/redirected", "/original", "/redirected")
              .inOrder();
        });
  }

  @Test
  public void read_reusedUriFailureAfterFirstByte_keepsCache() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("initial"));
          mockWebServer.enqueue(
              new MockResponse()
                  .setBody(new Buffer().write(new byte[128]))
                  .setHeader(HttpHeaders.CONTENT_LENGTH, "256")
                  // Throttle so eager-buffering stacks (such as Ktor OkHttp) read bytes before EOF.
                  .throttleBody(/* bytesPerPeriod= */ 64, /* period= */ 250, MILLISECONDS)
                  .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END));
          mockWebServer.enqueue(new MockResponse().setBody("recovered"));
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          dataSource.open(dataSpec);
          dataSource.close();
          dataSource.open(dataSpec);
          int firstRead = dataSource.read(new byte[8], /* offset= */ 0, /* length= */ 8);
          HttpDataSourceException exception =
              assertThrows(
                  HttpDataSourceException.class, () -> DataSourceUtil.readToEnd(dataSource));
          dataSource.close();
          dataSource.open(dataSpec);
          byte[] recoveredBytes = DataSourceUtil.readToEnd(dataSource);
          dataSource.close();

          assertThat(firstRead).isGreaterThan(0);
          assertThat(exception.type).isEqualTo(HttpDataSourceException.TYPE_READ);
          assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("recovered"));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/redirected", "/redirected", "/redirected")
              .inOrder();
        });
  }

  @Test
  public void open_crossOriginWithoutSensitiveHeaders_reusesRedirectedUri() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          try (MockWebServer targetServer = new MockWebServer()) {
            targetServer.start();
            String targetUrl = targetServer.url("/media").toString();
            mockWebServer.enqueue(redirectResponse(targetUrl));
            targetServer.enqueue(new MockResponse().setBody("one"));
            targetServer.enqueue(new MockResponse().setBody("two"));
            dataSource.setRequestProperty("X-Custom", "fromSetter");
            DataSpec dataSpec =
                new DataSpec.Builder()
                    .setUri(mockWebServer.url("/original").toString())
                    .setHttpRequestHeaders(ImmutableMap.of("X-Spec", "fromSpec"))
                    .build();

            dataSource.open(dataSpec);
            dataSource.close();
            dataSource.open(dataSpec);
            byte[] reusedBytes = DataSourceUtil.readToEnd(dataSource);
            dataSource.close();

            assertThat(reusedBytes).isEqualTo(Util.getUtf8Bytes("two"));
            assertThat(takeAllRequestPaths(mockWebServer)).containsExactly("/original");
            ImmutableList<RecordedRequest> targetRequests = takeAllRequests(targetServer);
            assertThat(targetRequests).hasSize(2);
            assertThat(targetRequests.get(0).getPath()).isEqualTo("/media");
            assertThat(targetRequests.get(1).getPath()).isEqualTo("/media");
            assertThat(targetRequests.get(1).getHeader("X-Custom")).isEqualTo("fromSetter");
            assertThat(targetRequests.get(1).getHeader("X-Spec")).isEqualTo("fromSpec");
          }
        });
  }

  @Test
  public void open_crossOriginWithSensitiveHeaders_doesNotCache() throws Exception {
    String[][] sensitiveHeaderCases =
        new String[][] {
          {HttpHeaders.AUTHORIZATION, "dataSpec"},
          {HttpHeaders.PROXY_AUTHORIZATION, "defaultRequestProperties"},
          {HttpHeaders.COOKIE, "requestProperties"},
          {HttpHeaders.HOST, "dataSpec"},
        };
    for (String[] headerCase : sensitiveHeaderCases) {
      String headerName = headerCase[0];
      String headerSource = headerCase[1];
      forAllHttpDataSourceFactories(
          /* reuseRedirectedUri= */ true,
          "header=" + headerName + ", source=" + headerSource,
          (mockWebServer, factory) -> {
            try (MockWebServer targetServer = new MockWebServer()) {
              targetServer.start();
              String targetUrl = targetServer.url("/media").toString();
              mockWebServer.enqueue(redirectResponse(targetUrl));
              targetServer.enqueue(new MockResponse().setBody("one"));
              mockWebServer.enqueue(redirectResponse(targetUrl));
              targetServer.enqueue(new MockResponse().setBody("two"));
              String headerValue =
                  headerName.equals(HttpHeaders.HOST)
                      ? mockWebServer.getHostName() + ":" + mockWebServer.getPort()
                      : "sensitive-value";
              if (headerSource.equals("defaultRequestProperties")) {
                factory.setDefaultRequestProperties(ImmutableMap.of(headerName, headerValue));
              }
              HttpDataSource dataSource = factory.createDataSource();
              if (headerSource.equals("requestProperties")) {
                dataSource.setRequestProperty(headerName, headerValue);
              }
              DataSpec.Builder specBuilder =
                  new DataSpec.Builder().setUri(mockWebServer.url("/original").toString());
              if (headerSource.equals("dataSpec")) {
                specBuilder.setHttpRequestHeaders(ImmutableMap.of(headerName, headerValue));
              }
              DataSpec dataSpec = specBuilder.build();

              try {
                dataSource.open(dataSpec);
                dataSource.close();
                dataSource.open(dataSpec);
              } finally {
                dataSource.close();
              }

              assertThat(takeAllRequestPaths(mockWebServer))
                  .containsExactly("/original", "/original")
                  .inOrder();
              assertThat(takeAllRequestPaths(targetServer))
                  .containsExactly("/media", "/media")
                  .inOrder();
            }
          });
    }
  }

  @Test
  public void open_sensitiveHeaderAddedOnSecondOpen_clearsCache() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          try (MockWebServer targetServer = new MockWebServer()) {
            targetServer.start();
            String targetUrl = targetServer.url("/media").toString();
            mockWebServer.enqueue(redirectResponse(targetUrl));
            targetServer.enqueue(new MockResponse().setBody("unauthenticated"));
            mockWebServer.enqueue(redirectResponse(targetUrl));
            targetServer.enqueue(new MockResponse().setBody("authenticated"));
            mockWebServer.enqueue(redirectResponse(targetUrl));
            targetServer.enqueue(new MockResponse().setBody("afterClear"));
            DataSpec unauthenticatedSpec =
                new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();
            DataSpec authenticatedSpec =
                new DataSpec.Builder()
                    .setUri(mockWebServer.url("/original").toString())
                    .setHttpRequestHeaders(ImmutableMap.of(HttpHeaders.AUTHORIZATION, "Bearer tok"))
                    .build();

            dataSource.open(unauthenticatedSpec);
            dataSource.close();
            dataSource.open(authenticatedSpec);
            dataSource.close();
            dataSource.open(unauthenticatedSpec);
            dataSource.close();

            assertThat(takeAllRequestPaths(mockWebServer))
                .containsExactly("/original", "/original", "/original")
                .inOrder();
            assertThat(takeAllRequestPaths(targetServer))
                .containsExactly("/media", "/media", "/media")
                .inOrder();
          }
        });
  }

  @Test
  public void open_sameOriginWithSensitiveHeaders_reusesRedirectedUri() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String targetUrl = mockWebServer.url("/media").toString();
          mockWebServer.enqueue(redirectResponse(targetUrl));
          mockWebServer.enqueue(new MockResponse().setBody("one"));
          mockWebServer.enqueue(new MockResponse().setBody("two"));
          DataSpec dataSpec =
              new DataSpec.Builder()
                  .setUri(mockWebServer.url("/original").toString())
                  .setHttpRequestHeaders(
                      ImmutableMap.of(
                          HttpHeaders.AUTHORIZATION,
                          "Bearer spec",
                          HttpHeaders.COOKIE,
                          "fromSpec=2",
                          "X-Custom",
                          "keep"))
                  .build();

          dataSource.open(dataSpec);
          dataSource.close();
          dataSource.open(dataSpec);
          dataSource.close();

          ImmutableList<RecordedRequest> requests = takeAllRequests(mockWebServer);
          assertThat(requests).hasSize(3);
          assertThat(requests.get(0).getPath()).isEqualTo("/original");
          assertThat(requests.get(1).getPath()).isEqualTo("/media");
          assertThat(requests.get(2).getPath()).isEqualTo("/media");
          assertThat(requests.get(2).getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer spec");
          assertThat(requests.get(2).getHeader(HttpHeaders.COOKIE)).isEqualTo("fromSpec=2");
          assertThat(requests.get(2).getHeader("X-Custom")).isEqualTo("keep");
        });
  }

  @Test
  public void open_separateInstances_doNotShareCache() throws Exception {
    forAllHttpDataSourceFactories(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, factory) -> {
          String redirectedUrl = mockWebServer.url("/redirected").toString();
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("first"));
          mockWebServer.enqueue(redirectResponse(redirectedUrl));
          mockWebServer.enqueue(new MockResponse().setBody("second"));
          HttpDataSource firstDataSource = factory.createDataSource();
          HttpDataSource secondDataSource = factory.createDataSource();
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          try {
            firstDataSource.open(dataSpec);
          } finally {
            firstDataSource.close();
          }
          try {
            secondDataSource.open(dataSpec);
          } finally {
            secondDataSource.close();
          }

          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/redirected", "/original", "/redirected")
              .inOrder();
        });
  }

  @Test
  public void open_initialRedirectFailure_doesNotCache() throws Exception {
    forAllHttpDataSources(
        /* reuseRedirectedUri= */ true,
        (mockWebServer, dataSource) -> {
          String brokenUrl = mockWebServer.url("/broken").toString();
          String freshUrl = mockWebServer.url("/fresh").toString();
          mockWebServer.enqueue(redirectResponse(brokenUrl));
          mockWebServer.enqueue(new MockResponse().setResponseCode(404));
          mockWebServer.enqueue(redirectResponse(freshUrl));
          mockWebServer.enqueue(new MockResponse().setBody("fresh"));
          DataSpec dataSpec =
              new DataSpec.Builder().setUri(mockWebServer.url("/original").toString()).build();

          InvalidResponseCodeException exception =
              assertThrows(InvalidResponseCodeException.class, () -> dataSource.open(dataSpec));
          dataSource.close();
          dataSource.open(dataSpec);
          byte[] recoveredBytes = DataSourceUtil.readToEnd(dataSource);
          dataSource.close();

          assertThat(exception.responseCode).isEqualTo(404);
          assertThat(recoveredBytes).isEqualTo(Util.getUtf8Bytes("fresh"));
          assertThat(takeAllRequestPaths(mockWebServer))
              .containsExactly("/original", "/broken", "/original", "/fresh")
              .inOrder();
        });
  }

  private void forAllHttpDataSourceFactories(
      boolean reuseRedirectedUri, HttpDataSourceFactoryTest test) throws Exception {
    forAllHttpDataSourceFactories(reuseRedirectedUri, /* extraFailureInfo= */ null, test);
  }

  private void forAllHttpDataSourceFactories(
      boolean reuseRedirectedUri, @Nullable String extraFailureInfo, HttpDataSourceFactoryTest test)
      throws Exception {
    List<HttpDataSource.Factory> factories = createHttpDataSourceFactories(reuseRedirectedUri);
    checkState(!factories.isEmpty(), "Must provide at least one HttpDataSource.Factory");
    for (int i = 0; i < factories.size(); i++) {
      additionalFailureInfo.setInfo(getFailureLabel(factories, i, extraFailureInfo));
      try (MockWebServer mockWebServer = new MockWebServer()) {
        mockWebServer.start();
        test.run(mockWebServer, factories.get(i));
      }
      additionalFailureInfo.setInfo(/* info= */ null);
    }
  }

  private void forAllHttpDataSources(boolean reuseRedirectedUri, HttpDataSourceTest test)
      throws Exception {
    forAllHttpDataSourceFactories(
        reuseRedirectedUri,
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

  private static MockResponse redirectResponse(String location) {
    return new MockResponse().setResponseCode(302).addHeader(HttpHeaders.LOCATION, location);
  }

  private static ImmutableList<RecordedRequest> takeAllRequests(MockWebServer mockWebServer)
      throws InterruptedException {
    int count = mockWebServer.getRequestCount();
    ImmutableList.Builder<RecordedRequest> requests = ImmutableList.builderWithExpectedSize(count);
    for (int i = 0; i < count; i++) {
      requests.add(checkNotNull(mockWebServer.takeRequest(10, SECONDS)));
    }
    return requests.build();
  }

  private static ImmutableList<String> takeAllRequestPaths(MockWebServer mockWebServer)
      throws InterruptedException {
    ImmutableList<RecordedRequest> requests = takeAllRequests(mockWebServer);
    ImmutableList.Builder<String> paths = ImmutableList.builderWithExpectedSize(requests.size());
    for (int i = 0; i < requests.size(); i++) {
      paths.add(checkNotNull(requests.get(i).getPath()));
    }
    return paths.build();
  }

  private interface HttpDataSourceFactoryTest {
    void run(MockWebServer mockWebServer, HttpDataSource.Factory factory) throws Exception;
  }

  private interface HttpDataSourceTest {
    void run(MockWebServer mockWebServer, HttpDataSource dataSource) throws Exception;
  }

  private static final class RecordingTransferListener implements TransferListener {
    private final List<DataSpec> initializingSpecs = new ArrayList<>();
    private final List<DataSpec> startedSpecs = new ArrayList<>();
    private final List<DataSpec> endedSpecs = new ArrayList<>();

    @Override
    public void onTransferInitializing(DataSource source, DataSpec dataSpec, boolean isNetwork) {
      initializingSpecs.add(dataSpec);
    }

    @Override
    public void onTransferStart(DataSource source, DataSpec dataSpec, boolean isNetwork) {
      startedSpecs.add(dataSpec);
    }

    @Override
    public void onBytesTransferred(
        DataSource source, DataSpec dataSpec, boolean isNetwork, int bytesTransferred) {}

    @Override
    public void onTransferEnd(DataSource source, DataSpec dataSpec, boolean isNetwork) {
      endedSpecs.add(dataSpec);
    }
  }
}
