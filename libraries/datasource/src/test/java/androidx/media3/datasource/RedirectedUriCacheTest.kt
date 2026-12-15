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
package androidx.media3.datasource

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.google.testing.junit.testparameterinjector.KotlinTestParameters.namedTestValues
import com.google.testing.junit.testparameterinjector.TestParameter
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestParameterInjector

/** Unit tests for [RedirectedUriCache]. */
@RunWith(RobolectricTestParameterInjector::class)
class RedirectedUriCacheTest {

  private val originalUri = Uri.parse("http://origin.example/media")
  private val sameOriginRedirectUri = Uri.parse("http://origin.example/redirected")
  private val crossOriginRedirectUri = Uri.parse("https://cdn.example/redirected")

  @Test
  fun prepareOpen_sameOriginVariantsWithSensitiveHeaders_cachesAndReuses(
    @TestParameter
    redirectCase: RedirectCase =
      namedTestValues(
        "sameSchemeHostPathChange" to RedirectCase("http://example.com/a", "http://example.com/b"),
        "caseInsensitiveAndHttpDefaultPort" to
          RedirectCase("HTTP://EXAMPLE.COM/a", "http://example.com:80/b"),
        "httpsDefaultPort" to RedirectCase("https://example.com/a", "https://example.com:443/b"),
        "customScheme" to RedirectCase("custom://example.com/a", "custom://example.com/b"),
      )
  ) {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val sensitiveHeaders = mapOf("Authorization" to "Bearer tok")
    val original = Uri.parse(redirectCase.originalUrl)
    val resolved = Uri.parse(redirectCase.resolvedUrl)
    val dataSpec = DataSpec.Builder().setUri(original).build()

    val firstPrepared = cache.prepareOpen(dataSpec, sensitiveHeaders)
    cache.onOpenSuccess(dataSpec, redirectCase.resolvedUrl)
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, sensitiveHeaders)

    assertThat(firstPrepared).isEqualTo(original)
    assertThat(secondPrepared).isEqualTo(resolved)
  }

  @Test
  fun onOpenSuccess_differentOrInvalidOriginWithSensitiveHeaders_doesNotCache(
    @TestParameter
    redirectCase: RedirectCase =
      namedTestValues(
        "schemeChange" to RedirectCase("http://example.com/a", "https://example.com/a"),
        "hostChange" to RedirectCase("http://a.example.com/a", "http://b.example.com/a"),
        "portChange" to RedirectCase("http://example.com:80/a", "http://example.com:8080/a"),
        "httpsNonDefaultPort80" to
          RedirectCase("https://example.com:80/a", "https://example.com/a"),
        "relativeOriginal" to RedirectCase("/relative/path", "http://example.com/a"),
        "fileToHttp" to RedirectCase("file:///a", "http://example.com/a"),
        "fileToFile" to RedirectCase("file:///a", "file:///b"),
        "missingHost" to RedirectCase("http:///a", "http:///b"),
      )
  ) {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val sensitiveHeaders = mapOf("Authorization" to "Bearer tok")
    val original = Uri.parse(redirectCase.originalUrl)
    val dataSpec = DataSpec.Builder().setUri(original).build()

    val firstPrepared = cache.prepareOpen(dataSpec, sensitiveHeaders)
    cache.onOpenSuccess(dataSpec, redirectCase.resolvedUrl)
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(original)
    assertThat(secondPrepared).isEqualTo(original)
  }

  @Test
  fun onOpenSuccess_equivalentHttpTarget_doesNotCache(
    @TestParameter
    redirectCase: RedirectCase =
      namedTestValues(
        "emptyVsRootPath" to RedirectCase("http://example.com", "http://example.com/"),
        "casePortAndFragment" to
          RedirectCase("HTTP://EXAMPLE.COM:80/path?a=1#one", "http://example.com/path?a=1#two"),
        "httpsPortAndQuery" to
          RedirectCase("https://example.com:443?k=v", "https://example.com/?k=v"),
      )
  ) {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val original = Uri.parse(redirectCase.originalUrl)
    val dataSpec = DataSpec.Builder().setUri(original).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, redirectCase.resolvedUrl)
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(original)
    assertThat(secondPrepared).isEqualTo(original)
  }

  @Test
  fun onOpenSuccess_differentHttpTarget_cachesAndReuses(
    @TestParameter
    redirectCase: RedirectCase =
      namedTestValues(
        "pathChange" to RedirectCase("http://example.com/a", "http://example.com/b"),
        "pathCaseChange" to RedirectCase("http://example.com/Path", "http://example.com/path"),
        "queryValueChange" to RedirectCase("http://example.com/a?x=1", "http://example.com/a?x=2"),
        "queryRemoved" to RedirectCase("http://example.com/a?x=1", "http://example.com/a"),
        "schemeChange" to RedirectCase("https://example.com/a", "http://example.com/a"),
      )
  ) {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val original = Uri.parse(redirectCase.originalUrl)
    val resolved = Uri.parse(redirectCase.resolvedUrl)
    val dataSpec = DataSpec.Builder().setUri(original).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, redirectCase.resolvedUrl)
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(original)
    assertThat(secondPrepared).isEqualTo(resolved)
  }

  @Test
  fun prepareOpen_disabled_returnsOriginalAndDoesNotCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ false)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(originalUri)
  }

  @Test
  fun prepareOpen_getAndHeadRedirect_reusesCachedUri() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val getSpec = DataSpec.Builder().setUri(originalUri).build()
    val headSpec =
      DataSpec.Builder().setUri(originalUri).setHttpMethod(DataSpec.HTTP_METHOD_HEAD).build()

    val initialPrepared = cache.prepareOpen(getSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(getSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val reusedGet = cache.prepareOpen(getSpec, /* requestHeaders= */ emptyMap())
    cache.onClose()
    val reusedHead = cache.prepareOpen(headSpec, /* requestHeaders= */ emptyMap())

    assertThat(initialPrepared).isEqualTo(originalUri)
    assertThat(reusedGet).isEqualTo(sameOriginRedirectUri)
    assertThat(reusedHead).isEqualTo(sameOriginRedirectUri)
  }

  @Test
  fun prepareOpen_postRequest_doesNotReuseOrModifyCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val getSpec = DataSpec.Builder().setUri(originalUri).build()
    val postSpec =
      DataSpec.Builder()
        .setUri(originalUri)
        .setHttpMethod(DataSpec.HTTP_METHOD_POST)
        .setHttpBody(byteArrayOf(1))
        .build()
    val postRedirectUrl = "http://origin.example/post-redirect"

    val initialPrepared = cache.prepareOpen(getSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(getSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val preparedPost = cache.prepareOpen(postSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(postSpec, postRedirectUrl)
    cache.onReadFailure(/* hasReadBytes= */ false, IOException())
    cache.onOpenFailure(IOException())
    cache.onClose()
    val preparedGetAfterPost = cache.prepareOpen(getSpec, /* requestHeaders= */ emptyMap())

    assertThat(initialPrepared).isEqualTo(originalUri)
    assertThat(preparedPost).isEqualTo(originalUri)
    assertThat(preparedGetAfterPost).isEqualTo(sameOriginRedirectUri)
  }

  @Test
  fun prepareOpen_differentOriginalUri_clearsCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val firstSpec = DataSpec.Builder().setUri(originalUri).build()
    val otherSpec = DataSpec.Builder().setUri(Uri.parse("http://origin.example/other")).build()

    val initialPrepared = cache.prepareOpen(firstSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(firstSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val preparedOther = cache.prepareOpen(otherSpec, /* requestHeaders= */ emptyMap())
    cache.onClose()
    val preparedFirstAgain = cache.prepareOpen(firstSpec, /* requestHeaders= */ emptyMap())

    assertThat(initialPrepared).isEqualTo(originalUri)
    assertThat(preparedOther).isEqualTo(otherSpec.uri)
    assertThat(preparedFirstAgain).isEqualTo(originalUri)
  }

  @Test
  fun onOpenSuccess_chainedRedirect_updatesCachedUri() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()
    val hop1Uri = Uri.parse("http://origin.example/hop1")
    val hop2Uri = Uri.parse("http://origin.example/hop2")

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, hop1Uri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, hop2Uri.toString())
    cache.onClose()
    val thirdPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(hop1Uri)
    assertThat(thirdPrepared).isEqualTo(hop2Uri)
  }

  @Test
  fun onOpenSuccess_nullOrEmptyOrSameHttpTarget_clearsCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri("HTTP://ORIGIN.EXAMPLE:80/media").build()
    val canonicalOriginalUrl = "http://origin.example/media#frag"

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, canonicalOriginalUrl)
    cache.onClose()
    val afterSameTarget = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val fourthPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, /* resolvedUrl= */ null)
    cache.onClose()
    val afterNull = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val fifthPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, /* resolvedUrl= */ "")
    cache.onClose()
    val afterEmpty = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(dataSpec.uri)
    assertThat(secondPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterSameTarget).isEqualTo(dataSpec.uri)
    assertThat(fourthPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterNull).isEqualTo(dataSpec.uri)
    assertThat(fifthPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterEmpty).isEqualTo(dataSpec.uri)
  }

  @Test
  fun onOpenFailure_reusedInterruption_keepsCache(
    @TestParameter
    createFailure: () -> Throwable =
      namedTestValues(
        "interruptedIo" to { InterruptedIOException() },
        "wrappedInterruptedIo" to { IOException(InterruptedIOException()) },
        "wrappedInterrupted" to { IOException(InterruptedException()) },
      )
  ) {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenFailure(createFailure())
    cache.onClose()
    val afterFailure = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterFailure).isEqualTo(sameOriginRedirectUri)
  }

  @Test
  fun onOpenFailure_reusedThreadInterrupted_keepsCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    Thread.currentThread().interrupt()
    try {
      cache.onOpenFailure(IOException())
    } finally {
      Thread.interrupted()
    }
    cache.onClose()
    val afterFailure = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterFailure).isEqualTo(sameOriginRedirectUri)
  }

  @Test
  fun onOpenFailure_reusedTimeoutOrIoError_clearsCache(
    @TestParameter
    createFailure: () -> Throwable =
      namedTestValues(
        "socketTimeout" to { SocketTimeoutException() },
        "wrappedSocketTimeout" to { IOException(SocketTimeoutException()) },
        "ioError" to { IOException("404") },
      )
  ) {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val reusedPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenFailure(createFailure())
    cache.onClose()
    val afterFailure = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(reusedPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterFailure).isEqualTo(originalUri)
  }

  @Test
  fun onReadFailure_zeroBytesAfterInitialRedirectedOpen_clearsCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onReadFailure(/* hasReadBytes= */ false, IOException())
    cache.onClose()
    val afterZeroByteFailure = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(afterZeroByteFailure).isEqualTo(originalUri)
  }

  @Test
  fun onReadFailure_zeroBytesReusedNonInterruption_clearsCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onReadFailure(/* hasReadBytes= */ false, IOException())
    cache.onClose()
    val afterZeroByteFailure = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterZeroByteFailure).isEqualTo(originalUri)
  }

  @Test
  fun onReadFailure_afterBytesOrInterrupted_keepsCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onReadFailure(/* hasReadBytes= */ false, InterruptedIOException())
    cache.onReadFailure(/* hasReadBytes= */ true, IOException())
    cache.onClose()
    val afterPreservedReadFailure = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterPreservedReadFailure).isEqualTo(sameOriginRedirectUri)
  }

  @Test
  fun onClose_clearsPerOpenFlagsAndRetainsCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onOpenSuccess(dataSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    cache.onReadFailure(/* hasReadBytes= */ false, IOException())
    val reusedPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())
    cache.onClose()
    cache.onOpenFailure(IOException())
    val afterClosedReusedPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(reusedPrepared).isEqualTo(sameOriginRedirectUri)
    assertThat(afterClosedReusedPrepared).isEqualTo(sameOriginRedirectUri)
  }

  @Test
  fun prepareOpen_crossOriginWithNonSensitiveHeaders_cachesAndReuses() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val requestHeaders =
      mapOf("User-Agent" to "agent", "Accept" to "*/*", "X-Custom" to "value", "Range" to "0-1")
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, requestHeaders)
    cache.onOpenSuccess(dataSpec, crossOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, requestHeaders)

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(crossOriginRedirectUri)
  }

  @Test
  fun onOpenSuccess_crossOriginWithSensitiveHeaders_skipsCaching(
    @TestParameter
    requestHeaders: Map<String, String> =
      namedTestValues(
        "authorization" to mapOf("authorization" to "Bearer secret"),
        "proxyAuthorization" to mapOf("proxy-authorization" to "Basic abc"),
        "cookie" to mapOf("cookie" to "a=1"),
        "host" to mapOf("Host" to "origin.example"),
      )
  ) {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val dataSpec = DataSpec.Builder().setUri(originalUri).build()

    val firstPrepared = cache.prepareOpen(dataSpec, requestHeaders)
    cache.onOpenSuccess(dataSpec, crossOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(dataSpec, /* requestHeaders= */ emptyMap())

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(originalUri)
  }

  @Test
  fun prepareOpen_sensitiveHeaderAddedBeforeSecondOpen_skipsCrossOriginCache() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val unauthenticatedSpec = DataSpec.Builder().setUri(originalUri).build()
    val authenticatedSpec =
      DataSpec.Builder()
        .setUri(originalUri)
        .setHttpRequestHeaders(mapOf("Cookie" to "session=1"))
        .build()

    val firstPrepared =
      cache.prepareOpen(unauthenticatedSpec, unauthenticatedSpec.httpRequestHeaders)
    cache.onOpenSuccess(unauthenticatedSpec, crossOriginRedirectUri.toString())
    cache.onClose()
    val reusedPrepared =
      cache.prepareOpen(unauthenticatedSpec, unauthenticatedSpec.httpRequestHeaders)
    cache.onClose()
    val secondPrepared = cache.prepareOpen(authenticatedSpec, authenticatedSpec.httpRequestHeaders)
    cache.onClose()
    val thirdPrepared =
      cache.prepareOpen(unauthenticatedSpec, unauthenticatedSpec.httpRequestHeaders)

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(reusedPrepared).isEqualTo(crossOriginRedirectUri)
    assertThat(secondPrepared).isEqualTo(originalUri)
    assertThat(thirdPrepared).isEqualTo(originalUri)
  }

  @Test
  fun prepareOpen_sameOriginWithSensitiveHeaders_cachesAndReuses() {
    val cache = RedirectedUriCache(/* reuseRedirectedUri= */ true)
    val authenticatedSpec =
      DataSpec.Builder()
        .setUri(originalUri)
        .setHttpRequestHeaders(
          mapOf(
            "Authorization" to "Bearer token",
            "Cookie" to "session=1",
            "Host" to "origin.example",
          )
        )
        .build()

    val firstPrepared = cache.prepareOpen(authenticatedSpec, authenticatedSpec.httpRequestHeaders)
    cache.onOpenSuccess(authenticatedSpec, sameOriginRedirectUri.toString())
    cache.onClose()
    val secondPrepared = cache.prepareOpen(authenticatedSpec, authenticatedSpec.httpRequestHeaders)

    assertThat(firstPrepared).isEqualTo(originalUri)
    assertThat(secondPrepared).isEqualTo(sameOriginRedirectUri)
  }

  data class RedirectCase(val originalUrl: String, val resolvedUrl: String)
}
