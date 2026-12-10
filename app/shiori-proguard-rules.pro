# Shiori-only R8 rules, wired from app/shiori.gradle next to upstream's proguard-rules.pro.
# Upstream's file already covers JNI, JNA, UniFFI and @JavascriptInterface. Hilt, ML Kit and
# kotlinx.serialization bring their own consumer rules; Shiori's @Serializable models
# (features/comic, features/translation) use compile-time serializers, so they need nothing extra.

# Readable crash reports from minified builds: keep line numbers, hide the source file name.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Stored JSON (comics_index.json, translation cache and settings) is decoded by field name.
# The serialization plugin bakes those names into the generated serializers, so renaming the
# Kotlin properties is safe; keep the enums' names stable anyway, since they are persisted.
-keepclassmembers enum moe.antimony.hoshi.features.comic.** { *; }
-keepclassmembers enum moe.antimony.hoshi.features.translation.** { *; }


# ML Kit (translate, Japanese text recognition) starts through Firebase-style component
# discovery: MlKitInitProvider reads registrar class names from the manifest and calls their
# no-argument constructors by reflection. R8 removed those constructors, ML Kit then failed
# to start and offline OCR found no text (caught by the smoke test on shioriMinified).
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
