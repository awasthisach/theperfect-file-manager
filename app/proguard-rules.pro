# Project R8/ProGuard keep rules for release builds.
# Keep rules are scoped narrowly by package/class; never use blanket keep-all rules.

# SQLCipher (net.zetetic:sqlcipher-android): preserve JNI bindings, native methods, and database callbacks invoked by libsqlcipher.so.
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.** {
  native <methods>;
}

# Google ML Kit Text Recognition (com.google.mlkit:text-recognition, text-recognition-devanagari): preserve bundled text recognizer options, client entry points, and component registrars loaded reflectively.
-keep class com.google.mlkit.vision.text.** { *; }
-keep class com.google.mlkit.vision.common.InputImage { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar

# AndroidX Room (androidx.room:room-runtime): preserve RoomDatabase subclasses, KSP-generated *_Impl class instantiated via reflection, and entity models.
-keep class * extends androidx.room.RoomDatabase
-keep class com.theperfect.core.data.db.ThePerfectDatabase_Impl { *; }
-keep @androidx.room.Entity class com.theperfect.core.data.entity.** { *; }

# Core search/OCR persisted enums (core-model + core-data): preserve enum class simple names and constants decoded by name from Room.
-keep enum com.theperfect.core.model.search.**
-keepclassmembers enum com.theperfect.core.model.search.** {
  public static **[] values();
  public static ** valueOf(java.lang.String);
}

# Jetpack Compose / AndroidX Activity & Lifecycle: preserve Compose host activity entry point and ViewModel constructors.
-keep class com.theperfectfilemanager.MainActivity { *; }
-keep class * extends androidx.lifecycle.ViewModel {
  public <init>(...);
}
