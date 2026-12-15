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
package androidx.media3.demo.motionphoto

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.demo.motionphoto.data.DataSourceFetcher
import coil.ImageLoader
import coil.ImageLoaderFactory
import java.io.File

/**
 * Owns the shared Media3 on-disk [SimpleCache] and configures Coil's singleton [ImageLoader] to
 * fetch HTTP/HTTPS Motion Photos through it, disabling Coil's own disk cache so bytes are not
 * stored twice.
 */
@OptIn(UnstableApi::class)
class MotionPhotoApplication : Application(), ImageLoaderFactory {

  /**
   * [CacheDataSource.Factory] backed by the shared [SimpleCache] for HTTP/HTTPS requests. Uses
   * [CacheDataSource.FLAG_BLOCK_ON_CACHE] so concurrent Coil and ExoPlayer reads for the same cold
   * URI share one upstream fetch instead of bypassing the cache.
   */
  internal val httpDataSourceFactory: DataSource.Factory by lazy {
    val cache =
      SimpleCache(
        File(cacheDir, CACHE_DIRECTORY),
        LeastRecentlyUsedCacheEvictor(MAX_CACHE_SIZE_BYTES),
        StandaloneDatabaseProvider(this),
      )
    CacheDataSource.Factory()
      .setCache(cache)
      .setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory())
      .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
  }

  /**
   * [DefaultDataSource.Factory] that routes HTTP/HTTPS requests through the shared [SimpleCache]
   * while reading local URIs (`content://`, `file://`, `asset://`) directly.
   */
  internal val playerDataSourceFactory: DataSource.Factory by lazy {
    DefaultDataSource.Factory(this, httpDataSourceFactory)
  }

  override fun newImageLoader(): ImageLoader =
    ImageLoader.Builder(this)
      .components { add(DataSourceFetcher.Factory(httpDataSourceFactory)) }
      .diskCache(null)
      .build()

  private companion object {
    const val CACHE_DIRECTORY = "motion_photo_cache"
    const val MAX_CACHE_SIZE_BYTES = 100L * 1024 * 1024
  }
}
