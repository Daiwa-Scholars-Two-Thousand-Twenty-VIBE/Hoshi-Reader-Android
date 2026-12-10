# R8 rules for the smoke-test APK that runs against the minified build (see app/shiori.gradle).
# The test APK is compiled against the app's mapping; these only cover what the test APK itself sees.

# JNA's desktop AWT helpers, unused on Android (same as upstream's proguard-rules.pro).
-dontwarn java.awt.**
