buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        // AGP 9 bringt Kotlin eingebaut mit, aber mit einem älteren Compiler (2.2).
        // GeckoView/AndroidX liefern bereits die Kotlin-2.4-Standardbibliothek → neueren Compiler verwenden.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
}
