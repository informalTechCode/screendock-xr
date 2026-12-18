# Working on ScreenDock XR

- Use JDK 21, Gradle wrapper 8.13, Android SDK/build tools 36/36.0.0 and the NDK/CMake in [development](docs/development.md). Run the commands in that guide for all three viewer flavors.
- Keep shared behavior in one source set. Primary, Companion and Companion 2 use separate IDs and sandbox state. Keep the test source sets out of production APKs.
- Keep original work MIT. Verify original permissive sources and exact versions for any new dependency. Use the pinned upstream DroidDeck capability documentation as research. Keep its GPL implementation, proprietary SDKs, and binary-only drivers outside the project.
- Keep viewer manifest access limited to selected USB capture, optional installed XR platform access and the local USB‑Ethernet connection for explicitly selected XREAL tracking. Use the Android network permissions only for the glasses connection. Run final-APK, native-alignment, dependency, and privacy checks after changing runtime code.
- Update the dependency inventory, preserved notices, and [reference provenance](docs/reference-provenance.md) when changing packages or protocol evidence. Distinguish physical, emulator, and logic test observations.
- Keep signing keys and credentials in the configured private recovery path and the trusted signing environment.
