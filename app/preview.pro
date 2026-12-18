# JNA uses reflection to bind Rust exports and find fields by name.
-keep class com.sun.jna.** { *; }
-keep class uniffi.organizer.** { *; }

# Only the desktop window helpers in JNA reference AWT.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
