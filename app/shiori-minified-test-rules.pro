# Extra R8 keeps for the shioriMinified build type only (never for release).
#
# The smoke test runs inside the app's process. Its APK leaves out libraries the app already
# has and uses the app's copies, so the parts the test runner (androidx.test, UI Automator)
# calls must survive R8 in the app. These keeps only stop R8 from dropping or renaming those
# library classes; Shiori and Hoshi code is minified exactly as in release, which is what the
# smoke test is there to check.
-keep class kotlin.** { *; }
-keep class androidx.tracing.** { *; }
