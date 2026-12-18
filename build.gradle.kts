plugins {
    /* AGP 9 bringt Kotlin selbst mit (eingebautes Kotlin, KGP 2.2.10) — das frühere Plugin
       org.jetbrains.kotlin.android entfällt. Compose- und Serialisierungs-Plugin bleiben und
       müssen mindestens die gebündelte Kotlin-Version haben; Gradle gleicht KGP daran an. */
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.10" apply false
}
