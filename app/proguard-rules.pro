# Phase 1 needs no custom rules. Later phases add rules for native libraries.
-keep class com.haris.clipai.ai.WhisperLib { *; }
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**
