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

import android.content.ContentResolver
import android.content.Context
import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.RawResourceDataSource.RawResourceDataSourceException
import androidx.media3.test.utils.TestUtil
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.testing.junit.testparameterinjector.KotlinTestParameters.namedTestValues
import com.google.testing.junit.testparameterinjector.TestParameter
import java.io.File
import kotlin.test.assertFailsWith
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestParameterInjector
import org.robolectric.annotation.Config
import org.robolectric.annotation.ResourcesMode

/** Unit tests for [RawResourceDataSource]. */
@RunWith(RobolectricTestParameterInjector::class)
class RawResourceDataSourceTest {

  @get:Rule val tempFolder = TemporaryFolder()

  // ResourcesLoader requires API 30+, and Robolectric's native resource loader requires API 36+.
  @Test
  @Config(minSdk = 36)
  @ResourcesMode(ResourcesMode.Mode.NATIVE)
  fun open_negativeId_readsResource(
    @TestParameter
    buildUri: (String, Int) -> Uri =
      namedTestValues(
        "builderPath" to
          { _, id ->
            Uri.Builder()
              .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
              .path(id.toString())
              .build()
          },
        "leadingSlash" to { _, id -> Uri.parse("android.resource:///$id") },
        "packageAndId" to
          { pkg, id ->
            Uri.Builder()
              .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
              .authority(pkg)
              .path(id.toString())
              .build()
          },
      )
  ) {
    val resourceData = "dynamic feature resource\n".toByteArray()
    val context = ApplicationProvider.getApplicationContext<Context>()
    val splitDir = createRawResourceSplitDir(context, resourceData)
    val provider =
      ResourcesProvider.loadFromDirectory(splitDir.absolutePath, /* assetsProvider= */ null)
    val loader = ResourcesLoader().apply { addProvider(provider) }
    context.resources.addLoaders(loader)
    val dataSource = RawResourceDataSource(context)
    val uri = buildUri(context.packageName, DYNAMIC_FEATURE_RESOURCE_ID)

    try {
      TestUtil.assertDataSourceContent(
        dataSource,
        DataSpec(uri),
        resourceData,
        /* expectKnownLength= */ true,
      )
    } finally {
      context.resources.removeLoaders(loader)
      loader.clearProviders()
      provider.close()
    }
  }

  @Test
  fun open_intOverflowId_throwsRuntimeCheck(
    @TestParameter
    rawResourceId: String =
      namedTestValues(
        "unsignedDynamicFeature" to 0x80010000L.toString(),
        "maxIntPlusOne" to (Int.MAX_VALUE.toLong() + 1).toString(),
        "minIntMinusOne" to (Int.MIN_VALUE.toLong() - 1).toString(),
      )
  ) {
    val dataSource = RawResourceDataSource(ApplicationProvider.getApplicationContext())
    val uri = Uri.parse("android.resource:///$rawResourceId")

    val exception =
      assertFailsWith<RawResourceDataSourceException> { dataSource.open(DataSpec(uri)) }

    assertThat(exception.reason).isEqualTo(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
  }

  private fun createRawResourceSplitDir(context: Context, data: ByteArray): File {
    val splitDir = tempFolder.newFolder("feature_split")
    File(splitDir, "resources.arsc")
      .writeBytes(TestUtil.getByteArray(context, DYNAMIC_FEATURE_ARSC_ASSET))
    val rawDir = File(splitDir, "res/raw").apply { mkdirs() }
    File(rawDir, "test").writeBytes(data)
    return splitDir
  }

  companion object {
    // Compiled with `aapt2 link --package-id 0x80` (package 0x80, type 0x01 "raw", entry 0x0000).
    private const val DYNAMIC_FEATURE_ARSC_ASSET =
      "media/rawresources/dynamic_feature_resources.arsc"
    private const val DYNAMIC_FEATURE_RESOURCE_ID = 0x80010000.toInt()
  }
}
