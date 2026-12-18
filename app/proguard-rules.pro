-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.readiness.app.** { *; }

# Tink (verschlüsselte Einstellungen) liest die Felder seiner Protobuf-Nachrichten per
# Reflection. Ohne diese Regel benennt R8 sie um, das Öffnen der Einstellungen scheitert zur
# Laufzeit — und damit der Zugriff auf den API-Key.
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite { <fields>; }

# Nur zur Übersetzungszeit vorhandene Annotationen aus Tink und OkHttp
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
