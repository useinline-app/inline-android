# The waiting room page calls this by name.
-keepclassmembers class app.useinline.InlineActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
