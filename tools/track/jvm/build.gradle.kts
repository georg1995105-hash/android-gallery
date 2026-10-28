// Проверка слежения мозаики тем же Kotlin-кодом, что в приложении (core), на DAVIS 2017 со склейками.
// Запуск: ../../../gradlew -p tools/track/jvm run --args="<DAVIS> <vittrack.onnx> <выход>"
plugins {
    kotlin("jvm") version "2.2.10"
    application
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

sourceSets {
    main {
        kotlin.srcDir("../../../core/src/main/kotlin")
        kotlin.srcDir("src")
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime:1.22.0")
}

application {
    mainClass.set("FollowEvalKt")
    applicationDefaultJvmArgs = listOf("-Xmx6g")
}
