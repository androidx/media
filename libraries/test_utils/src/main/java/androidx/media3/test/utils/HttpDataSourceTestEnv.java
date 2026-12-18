/*
 * Copyright (C) 2021 The Android Open Source Project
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

import static androidx.media3.datasource.DataSpec.HTTP_METHOD_POST;
import static androidx.media3.test.utils.WebServerDispatcher.getRequestPath;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.HttpDataSource;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.base.Joiner;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Maps;
import com.google.common.io.ByteStreams;
import com.google.common.net.HttpHeaders;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Rule;
import org.junit.rules.ExternalResource;

/** A JUnit {@link Rule} that creates test resources for {@link HttpDataSource} contract tests. */
@UnstableApi
public class HttpDataSourceTestEnv extends ExternalResource {

  public static final ImmutableListMultimap<String, String> EXTRA_HEADERS =
      ImmutableListMultimap.<String, String>builder()
          .putAll("X-Test-Header", "test value1", "test value2")
          .build();

  private static int seed = 0;
  public static final WebServerDispatcher.Resource RANGE_SUPPORTED =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/supports/range-requests")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .supportsRangeRequests(true)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();
  public static final WebServerDispatcher.Resource RANGE_SUPPORTED_NO_CONTENT_LENGTH =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/supports/range-requests-no-content-length")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .supportsRangeRequests(true)
          .includesContentLengthInRangeResponses(false)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource RANGE_SUPPORTED_LENGTH_UNKNOWN =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/supports/range-requests-length-unknown")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .supportsRangeRequests(true)
          .resolvesToUnknownLength(true)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource RANGE_NOT_SUPPORTED =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/doesnt/support/range-requests")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .supportsRangeRequests(false)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource RANGE_NOT_SUPPORTED_LENGTH_UNKNOWN =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/doesnt/support/range-requests-length-unknown")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .supportsRangeRequests(false)
          .resolvesToUnknownLength(true)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource RANGE_NOT_SUPPORTED_NON_AUTHORITATIVE =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/doesnt/support/range-requests-non-authoritative")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .supportsRangeRequests(false)
          .setNonRangeResponseCode(203)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource GZIP_ENABLED =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/gzip/enabled")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .setGzipSupport(WebServerDispatcher.Resource.GZIP_SUPPORT_ENABLED)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource GZIP_FORCED =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/gzip/forced")
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .setGzipSupport(WebServerDispatcher.Resource.GZIP_SUPPORT_FORCED)
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource POST_EMPTY_REQUEST_BODY =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/post/empty-request")
          .setHttpMethod(HTTP_METHOD_POST)
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();

  public static final WebServerDispatcher.Resource POST_WITH_REQUEST_BODY =
      new WebServerDispatcher.Resource.Builder()
          .setPath("/post/with-body")
          .setHttpMethod(HTTP_METHOD_POST)
          .setRequestHeaders(
              ImmutableListMultimap.of(HttpHeaders.CONTENT_TYPE, "application/octet-stream"))
          .setRequestBody(TestUtil.buildTestData(/* length= */ 10, seed++))
          .setData(TestUtil.buildTestData(/* length= */ 20, seed++))
          .setExtraResponseHeaders(EXTRA_HEADERS)
          .build();
  public static final WebServerDispatcher.Resource REDIRECTS_TO_RANGE_SUPPORTED =
      RANGE_SUPPORTED.buildUpon().setPath("/redirects/to/range/supported").build();

  private static final Supplier<SSLSocketFactory> LOCALHOST_SSL_SOCKET_FACTORY =
      Suppliers.memoize(HttpDataSourceTestEnv::createLocalhostSslSocketFactory);

  private final MockWebServer originServer = new MockWebServer();
  private final MockWebServer redirectionServer = new MockWebServer();
  private final boolean useHttps;

  /**
   * @deprecated Use {@link #createHttp()} instead.
   */
  @Deprecated
  public HttpDataSourceTestEnv() {
    this(/* useHttps= */ false);
  }

  private HttpDataSourceTestEnv(boolean useHttps) {
    this.useHttps = useHttps;
  }

  /** Creates a cleartext HTTP/1.1 instance. */
  public static HttpDataSourceTestEnv createHttp() {
    return new HttpDataSourceTestEnv(/* useHttps= */ false);
  }

  /**
   * Creates an HTTPS instance (with ALPN for HTTP/2 negotiation) using the bundled localhost
   * certificate.
   *
   * <p>The test manifest must trust the certificate via
   * {@code @xml/media3_test_network_security_config} or {@code @raw/media3_test_localhost_cert}.
   */
  public static HttpDataSourceTestEnv createHttps() {
    return new HttpDataSourceTestEnv(/* useHttps= */ true);
  }

  /**
   * Returns a cached server {@link SSLSocketFactory} backed by the bundled self-signed localhost
   * test certificate ({@code R.raw.media3_test_localhost_cert}).
   */
  public static SSLSocketFactory getLocalhostSslSocketFactory() {
    return LOCALHOST_SSL_SOCKET_FACTORY.get();
  }

  private static SSLSocketFactory createLocalhostSslSocketFactory() {
    Context context = ApplicationProvider.getApplicationContext();
    /*
    Regenerated with (valid 2025-01-01 to 2037-12-31, leaf-only without CA:TRUE/keyCertSign; keep
    this command out of the .pem file for older Conscrypt compatibility):

    openssl req -x509 -newkey rsa:2048 -nodes -keyout localhost_key.pem \
      -subj "/CN=localhost" -not_before 20250101000000Z -not_after 20371231235959Z \
      -addext "basicConstraints=critical,CA:FALSE" \
      -addext "keyUsage=critical,digitalSignature,keyEncipherment" \
      -addext "extendedKeyUsage=serverAuth" \
      -addext "subjectAltName=DNS:localhost,IP:127.0.0.1,IP:::1" \
      -out media3_test_localhost_cert.pem
    openssl pkcs8 -topk8 -inform PEM -outform DER -nocrypt \
      -in localhost_key.pem -out media3_test_localhost_key.key
    */
    try {
      Certificate certificate;
      try (InputStream certStream =
          context.getResources().openRawResource(R.raw.media3_test_localhost_cert)) {
        certificate = CertificateFactory.getInstance("X.509").generateCertificate(certStream);
      }
      PrivateKey privateKey;
      try (InputStream keyStream =
          context.getResources().openRawResource(R.raw.media3_test_localhost_key)) {
        PKCS8EncodedKeySpec keySpec = new PKCS8EncodedKeySpec(ByteStreams.toByteArray(keyStream));
        privateKey = KeyFactory.getInstance("RSA").generatePrivate(keySpec);
      }
      char[] emptyPassword = new char[0];
      KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
      keyStore.load(/* stream= */ null, emptyPassword);
      keyStore.setKeyEntry("localhost", privateKey, emptyPassword, new Certificate[] {certificate});
      KeyManagerFactory keyManagerFactory =
          KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      keyManagerFactory.init(keyStore, emptyPassword);
      SSLContext sslContext = SSLContext.getInstance("TLS");
      sslContext.init(keyManagerFactory.getKeyManagers(), /* tm= */ null, /* random= */ null);
      return sslContext.getSocketFactory();
    } catch (GeneralSecurityException | IOException e) {
      throw new IllegalStateException("Failed to initialize localhost SSLSocketFactory", e);
    }
  }

  public ImmutableList<DataSourceContractTest.TestResource> getServedResources() {
    return ImmutableList.of(
        createTestResource("range supported", RANGE_SUPPORTED),
        createTestResource("range supported, no Content-Length", RANGE_SUPPORTED_NO_CONTENT_LENGTH),
        createTestResource("range supported, length unknown", RANGE_SUPPORTED_LENGTH_UNKNOWN),
        createTestResource("range not supported", RANGE_NOT_SUPPORTED),
        createTestResource(
            "range not supported, length unknown", RANGE_NOT_SUPPORTED_LENGTH_UNKNOWN),
        createTestResource("range not supported (203)", RANGE_NOT_SUPPORTED_NON_AUTHORITATIVE),
        // TODO: crbug.com/41313195 - Set these back to false when CronetDataSource and
        //  HttpEngineDataSource are able to set Accept-Encoding: identity.
        createTestResource("gzip enabled", GZIP_ENABLED, /* mayResolveToUnknownLength= */ true),
        createTestResource("gzip forced", GZIP_FORCED, /* mayResolveToUnknownLength= */ true),
        createTestResource("post empty request", POST_EMPTY_REQUEST_BODY),
        createTestResource("post with body", POST_WITH_REQUEST_BODY),
        new DataSourceContractTest.TestResource.Builder()
            .setName(formatResourceName("302 redirect"))
            .setUri(
                Uri.parse(redirectionServer.url(REDIRECTS_TO_RANGE_SUPPORTED.getPath()).toString()))
            .setResolvedUri(originServer.url(RANGE_SUPPORTED.getPath()).toString())
            .setExpectedBytes(REDIRECTS_TO_RANGE_SUPPORTED.getData())
            .build());
  }

  public ImmutableList<DataSourceContractTest.TestResource> getNotFoundResources() {
    return ImmutableList.of(
        new DataSourceContractTest.TestResource.Builder()
            .setName(formatResourceName("404"))
            .setUri(Uri.parse(originServer.url("/not/a/real/path").toString()))
            .setResponseHeaders(
                ImmutableMap.of(
                    HttpHeaders.CONTENT_LENGTH,
                    ImmutableList.of(String.valueOf(WebServerDispatcher.NOT_FOUND_BODY.length()))))
            .setExpectedBytes(Util.getUtf8Bytes(WebServerDispatcher.NOT_FOUND_BODY))
            .build(),
        new DataSourceContractTest.TestResource.Builder()
            .setName(formatResourceName("no-connection"))
            // We use an IP address in order to bypass slow DNS timeouts in some test environments
            // (b/413664259#comment2). This is an IPv4 address that shouldn't resolve to an HTTP
            // server because
            //   a) It is in a block reserved for documentation by RFC 5737.
            //   b) It is using the SSH port (HTTP would conventionally be on 80).
            .setUri(Uri.parse((useHttps ? "https" : "http") + "://192.0.2.1:22/path"))
            .setUnexpectedResponseHeaderKeys(ImmutableSet.of(HttpHeaders.CONTENT_LENGTH))
            .build());
  }

  @Override
  protected void before() throws Throwable {
    if (useHttps) {
      SSLSocketFactory sslSocketFactory = getLocalhostSslSocketFactory();
      originServer.useHttps(sslSocketFactory, /* tunnelProxy= */ false);
      redirectionServer.useHttps(sslSocketFactory, /* tunnelProxy= */ false);
    }
    originServer.start();
    originServer.setDispatcher(
        WebServerDispatcher.forResources(
            ImmutableList.of(
                RANGE_SUPPORTED,
                RANGE_SUPPORTED_NO_CONTENT_LENGTH,
                RANGE_SUPPORTED_LENGTH_UNKNOWN,
                RANGE_NOT_SUPPORTED,
                RANGE_NOT_SUPPORTED_LENGTH_UNKNOWN,
                RANGE_NOT_SUPPORTED_NON_AUTHORITATIVE,
                GZIP_ENABLED,
                GZIP_FORCED,
                POST_EMPTY_REQUEST_BODY,
                POST_WITH_REQUEST_BODY)));

    redirectionServer.start();
    redirectionServer.setDispatcher(
        new Dispatcher() {
          @Override
          public MockResponse dispatch(RecordedRequest request) {
            if (getRequestPath(request).equals(REDIRECTS_TO_RANGE_SUPPORTED.getPath())) {
              return new MockResponse()
                  .setResponseCode(302)
                  .setHeader(
                      HttpHeaders.LOCATION, originServer.url(RANGE_SUPPORTED.getPath()).toString());
            } else {
              return new MockResponse().setResponseCode(404);
            }
          }
        });
  }

  @Override
  protected void after() {
    try {
      originServer.shutdown();
      redirectionServer.shutdown();
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private DataSourceContractTest.TestResource createTestResource(
      String name, WebServerDispatcher.Resource resource) {
    return createTestResource(name, resource, /* mayResolveToUnknownLength= */ false);
  }

  private DataSourceContractTest.TestResource createTestResource(
      String name, WebServerDispatcher.Resource resource, boolean mayResolveToUnknownLength) {
    DataSourceContractTest.TestResource.Builder testResource =
        new DataSourceContractTest.TestResource.Builder()
            .setName(formatResourceName(name))
            .setUri(Uri.parse(originServer.url(resource.getPath()).toString()))
            .setHttpMethod(resource.getHttpMethod())
            .setRequestHeaders(
                Maps.transformValues(resource.getRequestHeaders().asMap(), Joiner.on(", ")::join))
            .setRequestBody(resource.getRequestBody())
            .setResponseHeaders(Maps.transformValues(EXTRA_HEADERS.asMap(), v -> (List<String>) v))
            .setExpectedBytes(resource.getData())
            .setMayResolveToUnknownLength(
                resource.resolvesToUnknownLength() || mayResolveToUnknownLength);
    if (resource.resolvesToUnknownLength()) {
      testResource.setUnexpectedResponseHeaderKeys(ImmutableSet.of(HttpHeaders.CONTENT_LENGTH));
    }
    return testResource.build();
  }

  private String formatResourceName(String name) {
    return useHttps ? name + " (HTTPS)" : name;
  }
}
