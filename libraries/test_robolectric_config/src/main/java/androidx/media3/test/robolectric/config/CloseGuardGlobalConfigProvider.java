/*
 * Copyright 2026 The Android Open Source Project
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
package androidx.media3.test.robolectric.config;

import org.robolectric.annotation.Config;
import org.robolectric.pluginapi.config.GlobalConfigProvider;

/**
 * {@link GlobalConfigProvider} that sets {@link CloseGuardTestApplication} as the default
 * Robolectric {@link android.app.Application} for Media3 unit tests.
 */
public final class CloseGuardGlobalConfigProvider implements GlobalConfigProvider {

  @Override
  public Config get() {
    return new Config.Builder().setApplication(CloseGuardTestApplication.class).build();
  }
}
