plugins {
    // AGP 9 has Kotlin built in.
    id("com.android.application") version "9.5.1" apply false
    // Compose compiler; also sets Kotlin 2.3 (LiteRT 2.3.0 has Kotlin 2.4 metadata, which Kotlin 2.2 can't read).
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
