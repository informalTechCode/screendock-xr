import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.informaltechcode.quietview"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "io.github.informaltechcode.quietview"
        minSdk = 29
        targetSdk = 36
        versionCode = providers.gradleProperty("screenDockXrVersionCode")
            .orElse(providers.gradleProperty("quietviewVersionCode"))
            .orElse(providers.environmentVariable("SCREENDOCK_XR_VERSION_CODE"))
            .orElse(providers.environmentVariable("QUIETVIEW_VERSION_CODE"))
            .map { it.toInt().also { code -> require(code in 1..2_100_000_000) } }
            .getOrElse(1)
        versionName = "0.3.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "io.github.informaltechcode.quietview.ViewerInstrumentation"
        externalNativeBuild {
            cmake { arguments += "-DANDROID_STL=none" }
        }
    }
    flavorDimensions += "viewer"
    productFlavors {
        create("primary") { dimension = "viewer" }
        create("companion") {
            dimension = "viewer"
            applicationIdSuffix = ".companion"
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
    testOptions { unitTests.isReturnDefaultValues = false }
}

androidComponents.onVariants { variant ->
    val suffix = if (variant.buildType == "debug") ".debug" else ""
    val isCompanion = variant.productFlavors.any { it.second == "companion" }
    val sibling = if (isCompanion) "io.github.informaltechcode.quietview" else "io.github.informaltechcode.quietview.companion"
    variant.manifestPlaceholders.put("peerPackage", sibling + suffix)
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

dependencyLocking { lockAllConfigurations() }

configurations.configureEach {
    // View panels use the platform scene service. No AR sessions, asset renderer, or media player.
    exclude(group = "androidx.xr.arcore")
    exclude(group = "androidx.xr.runtime", module = "runtime-openxr")
    exclude(group = "androidx.xr.scenecore", module = "scenecore-spatial-rendering")
    exclude(group = "androidx.media3")
    exclude(group = "androidx.profileinstaller", module = "profileinstaller")
}

dependencies {
    compileOnly(project(":xr-abi"))
    implementation("androidx.activity:activity:1.8.0")
    implementation("androidx.xr.scenecore:scenecore:1.0.0")
    testImplementation("junit:junit:4.13.2")
}

tasks.register("releaseRuntimeInventory") {
    doLast {
        fun coordinates(name: String) = configurations.getByName(name)
            .incoming.resolutionResult.allComponents
            .mapNotNull { it.moduleVersion }
            .filterNot { it.group == project.group.toString() && it.name == project.name }
            .map { "${it.group}:${it.name}:${it.version}" }
            .toSortedSet()
        val modules = coordinates("primaryReleaseRuntimeClasspath")
        check(modules == coordinates("companionReleaseRuntimeClasspath")) {
            "Primary and companion use different release runtime dependencies."
        }
        val output = layout.buildDirectory.file("reports/runtime-dependencies.txt").get().asFile
        output.parentFile.mkdirs()
        output.writeText(modules.joinToString("\n", postfix = "\n"))
    }
}
