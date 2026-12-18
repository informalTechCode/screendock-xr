# Third-party notices

ScreenDock XR's original source is licensed under the root MIT License. All three viewer packages include reviewed Apache-2.0 JVM code from the following upstream projects.

| Project | Copyright attribution |
| --- | --- |
| AndroidX, including the Jetpack XR Java/Kotlin client | The Android Open Source Project and AndroidX contributors |
| Error Prone annotations | The Error Prone Authors |
| Guava ListenableFuture | The Guava Authors |
| Kotlin standard library | JetBrains s.r.o. and Kotlin contributors |
| Kotlin coroutines | JetBrains s.r.o. and kotlinx.coroutines contributors |
| JetBrains annotations | JetBrains s.r.o. and contributors |
| JSpecify annotations | The JSpecify Authors |

The Apache License 2.0 text is in `LICENSES/Apache-2.0.txt`. The released Maven coordinates, artifact and source archive SHA-256 values, and canonical locations are recorded in `docs/dependencies.json`. The source and compliance bundle includes the exact published source archives and their retained per-file notices. Maven modules containing only dependency constraints include their official POM.

The native OpenXR loader 1.1.49 and its API headers are copyright The Khronos Group Inc., Valve Corporation, LunarG, Inc. and contributors. The distribution uses Apache-2.0. The loader includes Collabora's Android JNI wrappers (Boost Software License 1.0), Mitchell Dowd's jnipp (MIT) and JsonCpp by Baptiste Lepilleur and The JsonCpp Authors (public domain or MIT). The loader was compiled with the Android NDK r23c LLVM C++ libraries. Their preserved license texts are in `LICENSES/OpenXR-*.txt`. [Loader source at 1.1.49](https://github.com/KhronosGroup/OpenXR-SDK-Source/tree/47c4761d05b27f884247480ac3fb8a6657907325) · [NDK r23c LLVM sources](https://android.googlesource.com/toolchain/llvm-project/+/refs/tags/ndk-r23c/)

The Android system, SDK build tools, device graphics stacks, Android XR extension services, drivers, and firmware have their own license terms. ScreenDock XR uses installed platform APIs for graphics, device I/O, decoding, sound output, and native XR services.

The Aura input-mode and Rokid brightness and stereo readback controls use protocol facts documented by the one-xr project, Alex Badics and the pinned DroidDeck capability research. ScreenDock XR implements these controls in its own MIT source. The provenance record identifies the original publications, revisions and licenses. [Glasses display protocol sources](docs/reference-provenance.md#glasses-display-controls)
