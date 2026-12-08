plugins {
    kotlin("multiplatform") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}
group = "com.sidpatchy.sparrow"
version = "0.1.0-SNAPSHOT"
kotlin {
    jvm("desktop")
    wasmJs { browser(); binaries.executable() }
    jvmToolchain(25)
    sourceSets {
        commonMain.dependencies {
            implementation("com.sidpatchy.sparrow:sparrow-extensions:0.1.0-SNAPSHOT")
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
            implementation(compose.components.resources)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        getByName("desktopTest").dependencies { implementation(kotlin("test")) }
        getByName("desktopMain").dependencies {
            implementation(compose.desktop.currentOs)
            implementation("org.bytedeco:javacv:1.5.14") { isTransitive = false }
            implementation("org.bytedeco:ffmpeg:8.1.2-1.5.14")
            runtimeOnly("org.bytedeco:ffmpeg:8.1.2-1.5.14:linux-x86_64")
            runtimeOnly("org.bytedeco:javacpp:1.5.14:linux-x86_64")
        }
        wasmJsMain.dependencies { implementation("org.jetbrains.kotlinx:kotlinx-browser:0.6.1") }
    }
}
compose.desktop {
    application {
        mainClass = "com.sidpatchy.sparrow.player.MainKt"
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        nativeDistributions {
            includeAllModules = true
            packageName = "Sparrow"
            packageVersion = "0.1.0"
        }
    }
}
