# Preserve native method names and JNI-constructed classes in the USB boundary.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class io.github.informaltechcode.quietview.capture.Native* { *; }
-keepclassmembers class io.github.informaltechcode.quietview.capture.UvcSession {
    private void nativeFrame(java.nio.ByteBuffer,int,long,long,long,int,long);
}

# SceneCore's optional anchor and perception APIs are outside the view-panel path.
-dontwarn androidx.xr.arcore.**
