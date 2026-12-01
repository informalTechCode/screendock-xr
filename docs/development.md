# Development

## Toolchain

Use JDK 21 to run Gradle. CI pins Temurin 21.0.10+7. The Java and Kotlin target is 17. Other tool versions are Gradle 8.13, Android Gradle Plugin 8.13.2, Kotlin 2.2.21, compile/target 36, build tools 36.0.0, CMake 3.22.1 and NDK 29.0.14206865. The release uses Android 10/API 29 or later on `arm64-v8a` and `x86_64`.

Point `JAVA_HOME` to JDK 21 and `ANDROID_HOME` to the SDK, or use Android Studio’s untracked `local.properties` for the SDK path. In Android Studio select JDK 21 as the Gradle JVM. Install the SDK command-line tools, then install these SDK packages through SDK Manager or `sdkmanager`.

```sh
sdkmanager platform-tools 'platforms;android-36' 'build-tools;36.0.0' 'ndk;29.0.14206865' 'cmake;3.22.1'
```

## Build and run

On Windows substitute `.\gradlew.bat` for `./gradlew`. Use Python 3.12 for the repository policy and packaging scripts if you want to match CI.

```sh
./gradlew --dependency-verification strict :app:assemblePrimaryDebug :app:assembleCompanionDebug :app:assembleCompanion2Debug
./gradlew --dependency-verification strict :app:test :app:lintPrimaryRelease :app:lintCompanionRelease :app:lintCompanion2Release
./gradlew --dependency-verification strict :app:assemblePrimaryRelease :app:assembleCompanionRelease :app:assembleCompanion2Release :app:releaseRuntimeInventory
./gradlew --dependency-verification strict :app:connectedPrimaryDebugAndroidTest :app:connectedCompanionDebugAndroidTest :app:connectedCompanion2DebugAndroidTest
python scripts/verify_repository.py --static
python -m unittest discover -s scripts
```

Debug APKs use `.debug` package IDs and are placed under `app/build/outputs/apk/<variant>/debug/`. To try the primary viewer from source, connect an unlocked test device with USB debugging enabled and run `./gradlew :app:installPrimaryDebug`. Use `:app:installCompanionDebug` for the second viewer and `:app:installCompanion2Debug` for the third. They can run alongside signed production builds.

Local release APKs are unsigned. After the release build, run the following commands from the repository root with Python 3.12. Replace `SDK_PATH` with the Android SDK directory. The example uses the default local version code. If you passed `-PscreenDockXrVersionCode=<code>`, use that code below. CI adds 31 to its Android workflow run number to continue the version codes from the previous repository. The release verifier checks all three final manifests, DEX privacy restrictions, native libraries and 16 KiB alignment. [Production signing and release](ci-signing.md)

```sh
python scripts/verify_repository.py --runtime app/build/reports/runtime-dependencies.txt --report out/software-bill-of-materials.json
python scripts/verify_delivery.py --sdk "SDK_PATH" --version-code 1 --version-name 0.3.0 --primary app/build/outputs/apk/primary/release/app-primary-release-unsigned.apk --companion app/build/outputs/apk/companion/release/app-companion-release-unsigned.apk --companion2 app/build/outputs/apk/companion2/release/app-companion2-release-unsigned.apk --report out/unsigned-manifests.json
```

## Choose a test device

- **Ordinary Android.** Use a physical device or a regular emulator. Use API 34 x86-64 to match CI, or API 29 with OpenGL ES 3 to verify the minimum Android version. A real USB host and UVC card are needed for the physical input selection tests.
- **Android XR.** Use the Android XR emulator or an Aura puck with a working XR runtime. The same APK works on ordinary Android. The spatial test only runs where Android exposes its XR spatial feature. A second physical card and a suitable hub are needed for simultaneous USB-device testing.
- **Aura with USB capture and ADB.** If the card needs the puck’s USB data port, use Android’s Wireless debugging. Use `adb pair <ip>:<pairing-port>` with the on-device pairing code, then `adb connect <ip>:<debugging-port>`. The Android pairing and connection ports can differ. Confirm the target with `adb devices -l` and use `adb -s <device-id>` to direct test commands to it.

The `xr-abi` build module gives R8 the signatures of two device-side callback interfaces. It is a compile-only module. Android XR supplies the actual interfaces on the device.

For the Android 10 emulator check, run `adb shell getprop ro.opengles.version`. A value of at least `196608` indicates OpenGL ES 3.0 or later. On the API 29 x86-64 Google APIs image used for this review, starting the AVD with `-gpu host -feature GLESDynamicVersion` enabled GLES 3.1.

See [testing](testing.md) for what each test proves and [licensing](licensing.md) for the approved dependency and source inventory. Use the [hardware matrix](hardware-test-matrix.md) when adding a physical test result.
