import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val baseApplicationId = "io.github.informaltechcode.quietview"
val viewerSuffixes = mapOf("primary" to "", "companion" to ".companion", "companion2" to ".companion2")

android {
    namespace = "io.github.informaltechcode.quietview"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "29.0.14206865"
    buildFeatures { prefab = true }

    defaultConfig {
        applicationId = baseApplicationId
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
        for ((name, suffix) in viewerSuffixes) {
            create(name) {
                dimension = "viewer"
                if (suffix.isNotEmpty()) applicationIdSuffix = suffix
            }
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
    val viewer = variant.productFlavors.single { it.first == "viewer" }.second
    val peers = viewerSuffixes.filterKeys { it != viewer }.values.map { baseApplicationId + it + suffix }
    variant.manifestPlaceholders.put("peerPackage", peers[0])
    variant.manifestPlaceholders.put("secondPeerPackage", peers[1])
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
    implementation("org.khronos.openxr:openxr_loader_for_android:1.1.49")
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
        for (viewer in viewerSuffixes.keys - "primary") {
            check(modules == coordinates("${viewer}ReleaseRuntimeClasspath")) {
                "Primary and $viewer use different release runtime dependencies."
            }
        }
        val output = layout.buildDirectory.file("reports/runtime-dependencies.txt").get().asFile
        output.parentFile.mkdirs()
        output.writeText(modules.joinToString("\n", postfix = "\n"))
    }
}
