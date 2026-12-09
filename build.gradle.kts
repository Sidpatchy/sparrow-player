import java.security.MessageDigest

plugins {
    kotlin("multiplatform") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

tasks
    .matching { it.name == "wasmJsBrowserDistribution" }
    .configureEach {
        doLast {
            val root = layout.buildDirectory.dir("dist/wasmJs/productionExecutable").get().asFile
            val worker = root.resolve("offline-worker.js")
            val template = file("src/wasmJsMain/resources/offline-worker.js").readText()
            val indexTemplate = file("src/wasmJsMain/resources/index.html").readText()
            val assets =
                root
                    .walkTopDown()
                    .filter { it.isFile && it != worker && it.extension !in setOf("map", "txt") }
                    .map { it.relativeTo(root).invariantSeparatorsPath }
                    .sorted()
                    .toList()
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(template.toByteArray())
            for (asset in assets) {
                hash.update(asset.toByteArray())
                hash.update(if (asset == "index.html") indexTemplate.toByteArray() else root.resolve(asset).readBytes())
            }
            val buildId = hash.digest().joinToString("") { "%02x".format(it) }.take(20)
            val index = root.resolve("index.html")
            index.writeText(indexTemplate.replace("BUILD_ID", buildId))
            worker.writeText(
                template
                    .replace(
                        "/* ASSETS */ []",
                        assets.joinToString(prefix = "[", postfix = "]") { "\"$it\"" },
                    )
                    .replace(
                        "BUILD_ID",
                        buildId,
                    )
            )
        }
    }

group = "com.sidpatchy.sparrow"

version = "0.1.0-SNAPSHOT"

kotlin {
    jvm("desktop")
    wasmJs {
        browser()
        binaries.executable()
    }
    jvmToolchain(25)
    sourceSets {
        commonMain.dependencies {
            implementation("com.sidpatchy.sparrow:sparrow-extensions:0.1.0-SNAPSHOT")
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.animation)
            implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
            implementation(compose.components.resources)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        getByName("desktopTest").dependencies { implementation(kotlin("test")) }
        getByName("desktopMain").dependencies {
            implementation(compose.desktop.currentOs)
            implementation("org.bytedeco:javacv:1.5.14") { isTransitive = false }
            implementation("org.bytedeco:ffmpeg:8.1.2-1.5.14")
            implementation("com.github.hypfvieh:dbus-java-core:5.2.2")
            implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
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
