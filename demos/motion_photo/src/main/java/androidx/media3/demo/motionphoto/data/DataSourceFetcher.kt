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
package androidx.media3.demo.motionphoto.data

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import coil.ImageLoader
import coil.decode.DataSource as CoilDataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import okio.buffer
import okio.source

/**
 * A Coil [Fetcher] for HTTP/HTTPS [Uri]s that reads through a Media3 [DataSource], allowing Coil
 * and ExoPlayer to share a single Media3 [androidx.media3.datasource.cache.SimpleCache].
 */
@OptIn(UnstableApi::class)
internal class DataSourceFetcher(
  private val uri: Uri,
  private val options: Options,
  private val dataSource: DataSource,
) : Fetcher {

  override suspend fun fetch(): FetchResult {
    val inputStream = DataSourceInputStream(dataSource, DataSpec(uri))
    try {
      inputStream.open()
    } catch (t: Throwable) {
      DataSourceUtil.closeQuietly(dataSource)
      throw t
    }
    return SourceResult(
      source = ImageSource(source = inputStream.source().buffer(), context = options.context),
      mimeType = null,
      // TODO(b/577055079): Distinguish CoilDataSource.DISK vs. CoilDataSource.NETWORK once
      // CacheDataSource exposes cache locality information.
      dataSource = CoilDataSource.DISK,
    )
  }

  class Factory(private val dataSourceFactory: DataSource.Factory) : Fetcher.Factory<Uri> {

    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
      if (!isHttpUri(data)) {
        return null
      }
      return DataSourceFetcher(data, options, dataSourceFactory.createDataSource())
    }

    private fun isHttpUri(uri: Uri): Boolean =
      uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)
  }
}
