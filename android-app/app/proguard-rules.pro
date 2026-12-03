# the Go core is a JNI library: no shrinking, no stripping it
-dontwarn ai.usemagpie.magpiecore.**
-keep class ai.usemagpie.magpiecore.** { *; }
-keep class ai.usemagpie.android.** { *; }
