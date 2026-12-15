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

package androidx.media3.buildlogic

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.android.build.api.variant.Variant
import java.io.File
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.file.FileTree
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.findByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.process.CommandLineArgumentProvider

/**
 * Configures standalone opt-in `nullnessCheck` verification tasks backed by EISOP Checker
 * Framework.
 *
 * Regular builds, CI `assemble`, `test`, `check`, and IDE sync are unaffected because these tasks
 * are not attached to any lifecycle task. Run with `./gradlew nullnessCheck` across all enabled
 * modules, or `./gradlew :<module>:nullnessCheck` (or `./gradlew :<module>:nullnessCheck<Flavor>`
 * for flavored modules).
 */
internal fun Project.configureNullnessCheck(android: CommonExtension, libs: VersionCatalog) {
  val processorConfig =
    configurations.create("nullnessCheckProcessor") {
      isCanBeConsumed = false
      isCanBeResolved = true
    }
  dependencies { processorConfig(libs.findLibrary("checkerframework-checker").get()) }

  val stubsFile = rootProject.layout.projectDirectory.file("gradle/nullness.astub").asFile
  val aidlFiles = fileTree("src/main/aidl") { include("**/*.aidl") }

  extensions
    .findByType<LibraryAndroidComponentsExtension>()
    ?.registerNullnessCheckTasks(this, android, processorConfig, stubsFile, aidlFiles)
  extensions
    .findByType<ApplicationAndroidComponentsExtension>()
    ?.registerNullnessCheckTasks(this, android, processorConfig, stubsFile, aidlFiles)
}

private fun <T : Variant> AndroidComponentsExtension<*, *, T>.registerNullnessCheckTasks(
  project: Project,
  android: CommonExtension,
  processorConfig: Configuration,
  stubsFile: File,
  aidlFiles: FileTree,
) {
  onVariants(selector().withBuildType("debug")) { variant ->
    val taskName =
      if (variant.name == "debug") {
        "nullnessCheck"
      } else {
        "nullnessCheck${variant.name.removeSuffix("Debug").replaceFirstChar { it.uppercase() }}"
      }
    project.tasks.register<JavaCompile>(taskName) {
      val compileTask =
        project.tasks.named<JavaCompile>(
          "compile${variant.name.replaceFirstChar { it.uppercase() }}JavaWithJavac"
        )
      group = "verification"
      description =
        "Runs EISOP Checker Framework nullness analysis on ${variant.name} Java sources."
      source(compileTask.map { it.source })
      classpath = project.files(compileTask.map { it.classpath })
      destinationDirectory.set(
        project.layout.buildDirectory.dir("intermediates/nullness_check/${variant.name}")
      )
      sourceCompatibility = android.compileOptions.sourceCompatibility.toString()
      targetCompatibility = android.compileOptions.targetCompatibility.toString()
      options.encoding = "UTF-8"
      options.annotationProcessorPath = processorConfig
      options.isIncremental = false
      options.isFork = true
      options.compilerArgs.addAll(
        listOf(
          "-proc:only",
          "-processor",
          "org.checkerframework.checker.nullness.NullnessChecker",
          "-AsuppressWarnings=keyfor,type.anno.before.decl.anno,type.anno.before.modifier",
          "-AstubWarnIfNotFoundIgnoresClasses",
          "-AnoJreVersionCheck",
          "-Xmaxerrs",
          "10000",
        )
      )
      options.compilerArgumentProviders.add(NullnessStubsArgumentProvider(stubsFile))
      options.compilerArgumentProviders.add(AidlSkipDefsArgumentProvider(aidlFiles))
      options.forkOptions.jvmArgs =
        options.forkOptions.jvmArgs.orEmpty() +
          listOf(
            "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
            "--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED",
          )
    }
  }
}

private class NullnessStubsArgumentProvider(
  @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val stubsFile: File
) : CommandLineArgumentProvider {
  override fun asArguments(): List<String> =
    listOf(
      "-Astubs=" +
        listOf(
            "/org/checkerframework/checker/nullness/collection-object-parameters-may-be-null.astub",
            stubsFile.absolutePath,
          )
          .joinToString(File.pathSeparator)
    )
}

private class AidlSkipDefsArgumentProvider(
  @get:InputFiles
  @get:IgnoreEmptyDirectories
  @get:PathSensitive(PathSensitivity.RELATIVE)
  val aidlFiles: FileTree
) : CommandLineArgumentProvider {
  override fun asArguments(): List<String> {
    val skipDefs = mutableListOf<String>()
    aidlFiles.visit {
      if (!isDirectory) {
        val fqn = relativePath.pathString.removeSuffix(".aidl").replace('/', '.')
        skipDefs.add("^${fqn.replace(".", "\\.")}(\\.|$)")
      }
    }
    return if (skipDefs.isEmpty()) {
      emptyList()
    } else {
      listOf("-AskipDefs=${skipDefs.sorted().joinToString("|")}")
    }
  }
}
