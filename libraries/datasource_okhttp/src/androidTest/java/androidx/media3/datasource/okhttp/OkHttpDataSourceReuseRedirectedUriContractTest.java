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
package androidx.media3.datasource.okhttp;

import androidx.media3.datasource.HttpDataSource;
import androidx.media3.test.utils.HttpDataSourceReuseRedirectedUriContractTest;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.util.List;
import okhttp3.OkHttpClient;
import org.junit.runner.RunWith;

/** {@code reuseRedirectedUri} contract tests for {@link OkHttpDataSource}. */
@RunWith(AndroidJUnit4.class)
public class OkHttpDataSourceReuseRedirectedUriContractTest
    extends HttpDataSourceReuseRedirectedUriContractTest {

  private final OkHttpClient okHttpClient = new OkHttpClient();

  @Override
  protected List<HttpDataSource.Factory> createHttpDataSourceFactories(boolean reuseRedirectedUri) {
    return ImmutableList.of(
        new OkHttpDataSource.Factory(okHttpClient).setReuseRedirectedUri(reuseRedirectedUri));
  }
}
