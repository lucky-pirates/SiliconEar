plugins {
    // AGP 9 má Kotlin zabudovaný.
    id("com.android.application") version "9.5.1" apply false
    // Compose compiler; určuje aj verziu Kotlinu 2.3 (LiteRT 2.3.0 má metadáta Kotlinu 2.4, Kotlin 2.2 ich neprečíta).
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
