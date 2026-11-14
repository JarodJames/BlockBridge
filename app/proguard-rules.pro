# libwebrtc is driven from native code through JNI, so keep it intact.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
