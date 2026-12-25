// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.android) apply false
  alias(libs.plugins.compose.compiler) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.ksp) apply false
}

tasks.register<buildlogic.FetchKrkrWgpu3Runtime>("fetchKrkrWgpu3Runtime") {
    group = "build setup"
    jniDirectory.set(layout.buildDirectory.dir("krkrwgpu3-runtime"))
    generatedSourceDirectory.set(layout.buildDirectory.dir("generated/krkrwgpu3-runtime"))
    offline.set(gradle.startParameter.isOffline)
    outputs.upToDateWhen { false }
}

tasks.register<buildlogic.FetchSystemNnnRuntime>("fetchSystemNnnRuntime") {
    group = "build setup"
    lockFile.set(layout.projectDirectory.file("gradle/systemnnn.properties"))
    jniDirectory.set(layout.buildDirectory.dir("systemnnn-runtime"))
    offline.set(gradle.startParameter.isOffline)
    outputs.upToDateWhen { false }
}
