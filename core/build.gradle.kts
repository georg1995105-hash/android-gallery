import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Чистая Kotlin-логика без Android: выделение, группировка, форматирование.
// Тестируется обычными JVM unit-тестами.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
}
