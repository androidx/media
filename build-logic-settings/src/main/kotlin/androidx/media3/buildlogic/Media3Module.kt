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

package androidx.media3.buildlogic

data class Media3Module(
  val directory: String,
  val artifactId: String? = null,
  val name: String? = null,
  val publishedToGmaven: Boolean = artifactId != null,
  val includeInCompositeBuild: Boolean = true,
  val allowKt: Boolean = true,
  val checkNullness: Boolean = true,
) {
  init {
    require(!publishedToGmaven || (artifactId != null && name != null)) {
      "Modules published to GMaven ($directory) must specify both artifactId and name."
    }
  }
}
