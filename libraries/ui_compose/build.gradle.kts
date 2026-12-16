// Copyright (C) 2024 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      https://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

plugins {
  id("media3.android-library")
  alias(libs.plugins.kotlin.compose.compiler)
}

android {
  namespace = "androidx.media3.ui.compose"

  buildFeatures { compose = true }

  sourceSets {
    getByName("androidTest").assets.directories.add("../test_data/src/test/assets/")
    getByName("test").assets.directories.add("../test_data/src/test/assets/")
  }
}

dependencies {
  api(project(":lib-common"))
  api(project(":lib-common-ktx"))

  api(libs.androidx.collection.compose)
  api(platform(libs.androidx.compose.bom))
  api(libs.androidx.compose.foundation)

  implementation(libs.androidx.exifinterface)
  implementation(libs.kotlinx.coroutines.guava)

  testImplementation(libs.androidx.compose.ui.test)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(project(":test-utils"))
  testImplementation(project(":test-utils-robolectric"))
  testImplementation(libs.robolectric)
  testImplementation(libs.test.parameter.injector)
  testImplementation(libs.coil.compose)

  androidTestImplementation(libs.androidx.activity.compose)
  androidTestImplementation(libs.androidx.compose.material3)
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.kotlinx.coroutines.android)
  androidTestImplementation(libs.truth)
  androidTestImplementation(project(":lib-exoplayer"))
  androidTestImplementation(project(":test-utils"))
}
