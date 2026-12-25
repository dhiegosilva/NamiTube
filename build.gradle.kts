// Kotlin is built into the Android plugin; this only picks a newer compiler than the one it brings (2.2.10)
buildscript {
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0") }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
