/*
 * Copyright (C) 2020 The Android Open Source Project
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

package androidx.media3.buildlogic

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.CacheableRule
import org.gradle.api.artifacts.ComponentMetadataContext
import org.gradle.api.artifacts.ComponentMetadataRule
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.kotlin.dsl.all
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

fun Project.configureCommonConfig(android: CommonExtension, libs: VersionCatalog) {
  group = "androidx.media3"

  android.apply {
    compileSdk = libs.findVersion("compileSdkVersion").get().requiredVersion.toInt()
    compileSdkMinor = libs.findVersion("compileSdkMinorVersion").get().requiredVersion.toInt()

    defaultConfig.apply {
      minSdk = libs.findVersion("minSdkVersion").get().requiredVersion.toInt()

      testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
      // This requires the ANDROIDX_TEST_ORCHESTRATOR and
      // androidx.test:orchestrator config below.
      // See
      // https://developer.android.com/training/testing/instrumented-tests/androidx-test-libraries/runner
      testInstrumentationRunnerArguments["clearPackageData"] = "true"
    }

    lint.checkTestSources = true

    compileOptions.apply {
      sourceCompatibility = JavaVersion.VERSION_11
      targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions.apply {
      unitTests.all {
        it.jvmArgs("-Xmx4g")
        // Required by Robolectric 4.17+ on JDK 17+. See
        // https://robolectric.org/getting-started/#running-with-java-17-and-higher
        it.jvmArgs("--add-opens=java.base/jdk.internal.access=ALL-UNNAMED")
        // TODO: b/515290151 - Remove this after upgrading to OpenJDK 26.
        it.jvmArgs("-XX:CompileCommand=exclude,android/content/pm/PackageParser.\$\$robo\$\$*")
        it.systemProperty("robolectric.graphicsMode", "NATIVE")
      }
      unitTests.isIncludeAndroidResources = true
      // See
      // https://developer.android.com/training/testing/instrumented-tests/androidx-test-libraries/runner
      execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
  }

  dependencies {
    // Add compile-only dependencies to all compile classpaths without bundling them in releases.
    val compileOnlyLibs =
      listOf(
        // Unexcluded Guava supplies Guava's excluded annotation deps (error_prone_annotations
        // and j2objc-annotations) at Guava's own versions, plus Media3's Error Prone annotations.
        "guava",
        // Media3's Checker Framework annotations (used by nullnessCheck).
        "checkerframework-qual",
      )

    for (libName in compileOnlyLibs) {
      val lib = libs.findLibrary(libName).get()
      add("compileOnly", lib)
      add("testCompileOnly", lib)
      add("androidTestCompileOnly", lib)
    }

    if (project.name != "test-robolectric-config") {
      add("testRuntimeOnly", project(":test-robolectric-config"))
    }

    add("androidTestUtil", libs.findLibrary("androidx-test-orchestrator").get())

    // TODO: https://github.com/square/okhttp/issues/9084 - Remove once OkHttp publishes Gradle
    // dependency alignment metadata.
    components.all<OkHttpVersionAlignmentRule>()

    modules {
      module("org.checkerframework:checker-qual") {
        replacedBy(
          "io.github.eisop:checker-qual",
          "EISOP checker-qual provides the same org.checkerframework.* classes plus EISOP qualifiers.",
        )
      }
    }
  }

  extensions.configure<KotlinAndroidProjectExtension>("kotlin") {
    compilerOptions {
      freeCompilerArgs.add("-Xannotation-default-target=param-property")
      freeCompilerArgs.add("-Xwarning-level=OPT_IN_USAGE:error")
    }
  }

  val media3Module = Media3Modules.EXTERNAL_MODULES[project.name]
  if (media3Module?.allowKt == false) {
    // Using afterEvaluate is required to ensure we run after the Kotlin Gradle plugin
    // has attached its default kotlin-stdlib dependencies to the configurations.
    project.afterEvaluate {
      configurations.configureEach {
        val configName = name
        dependencies.removeIf {
          !configName.contains("test", ignoreCase = true) &&
            !configName.contains("androidTest", ignoreCase = true) &&
            it.group == "org.jetbrains.kotlin" &&
            it.name.startsWith("kotlin-stdlib")
        }
      }
    }
  }

  if (media3Module?.checkNullness == true) {
    configureNullnessCheck(android, libs)
  }
}

/**
 * Aligns all `com.squareup.okhttp3` artifacts (e.g. `okhttp` and `mockwebserver`) onto a single
 * version via a synthetic virtual platform, working around the lack of published alignment metadata
 * in OkHttp's Gradle module metadata (https://github.com/square/okhttp/issues/9084).
 */
@CacheableRule
abstract class OkHttpVersionAlignmentRule : ComponentMetadataRule {
  override fun execute(context: ComponentMetadataContext) {
    context.details.run {
      if (id.group == "com.squareup.okhttp3") {
        belongsTo("com.squareup.okhttp3:okhttp-virtual-platform:${id.version}", true)
      }
    }
  }
}
