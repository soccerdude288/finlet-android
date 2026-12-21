# Release build rules. The libraries (kotlinx.serialization, OkHttp, Media3,
# Coil, Compose) ship their own consumer rules; these cover our code.

# Serializable models are read by name from persisted JSON and the server.
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep,includedescriptorclasses class app.finlet.**$$serializer { *; }
-keepclassmembers class app.finlet.** {
    *** Companion;
}
-keepclasseswithmembers class app.finlet.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Readable stack traces in the playback log.
-keepattributes SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
