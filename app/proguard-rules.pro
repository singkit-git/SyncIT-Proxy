-keep class com.syncit.proxy.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
