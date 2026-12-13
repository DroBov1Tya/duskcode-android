plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
}

val architectures = providers.gradleProperty("abis").orElse("arm64-v8a,x86_64").get().split(",")
android {
    namespace = "dev.duskcode.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "dev.duskcode.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "0.8.0"
        testInstrumentationRunner = "dev.duskcode.app.MockRunner"
        ndk { abiFilters.addAll(architectures) }
    }
    buildFeatures { compose = true }
    bundle { language { enableSplit = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("rust"))
    packaging { jniLibs.useLegacyPackaging = true }
}

val buildNative by tasks.registering(Exec::class) {
    val native = rootProject.file("native")
    workingDir(native)
    inputs.files(fileTree(native) { exclude("target/**") })
    inputs.property("architectures", architectures)
    outputs.dir(layout.buildDirectory.dir("rust"))
    environment("NDK", androidComponents.sdkComponents.ndkDirectory.get().asFile)
    commandLine("bash", "build.sh", layout.buildDirectory.dir("rust").get().asFile, *architectures.toTypedArray())
}
tasks.named("preBuild").configure { dependsOn(buildNative) }
dependencies {
    implementation(project(":bridge"))
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
