// Copyright (C) 2020 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.
plugins { id("media3.android-library") }

android {
  namespace = "androidx.media3.datasource"

  sourceSets {
    getByName("androidTest") { assets.directories.add("../test_data/src/test/assets") }
    getByName("test") { assets.directories.add("../test_data/src/test/assets") }
  }
}

dependencies {
  api(project(":lib-common"))
  api(project(":lib-database"))
  implementation(libs.androidx.annotation)
  implementation(libs.androidx.exifinterface)
  androidTestRuntimeOnly(libs.dexmaker.mockito)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.okhttp.mockwebserver)
  androidTestImplementation(project(":test-utils"))
  testImplementation(libs.mockito.core)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.test.ext.junit)
  testImplementation(libs.kotlin.test)
  testImplementation(libs.truth)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.robolectric)
  testImplementation(libs.test.parameter.injector)
  testImplementation(project(":test-utils"))
}
