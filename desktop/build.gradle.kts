import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

val windowsNativeOnly: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.0")
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation("ws.schild:jave-nativebin-linux64:3.5.0")

    windowsNativeOnly("org.jetbrains.skiko:skiko-awt-runtime-windows-x64:0.8.4")
    windowsNativeOnly("ws.schild:jave-nativebin-win64:3.5.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.0")
    testImplementation("io.mockk:mockk:1.13.10")
}

sourceSets {
    named("main") {
        resources {
            // Expose the bundled yt-dlp fallback script alongside desktop assets
            srcDir("${rootProject.projectDir}/app/src/main/assets")
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.spoopify.music.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "Spoopify"
            packageVersion = "1.0.0"
            description = "Spoopify Cross-Platform Music Player"
            vendor = "Spoopify"
            modules("java.sql", "java.desktop", "java.naming", "jdk.unsupported")
            linux {
                iconFile.set(project.file("src/main/resources/icon.png"))
                menuGroup = "AudioVideo"
                appCategory = "Audio"
            }
            windows {
                iconFile.set(project.file("src/main/resources/icon.ico"))
                menuGroup = "Spoopify"
                shortcut = true
                dirChooser = true
                perUserInstall = true
            }
        }
    }
}

tasks.register<Sync>("stageWindowsClasspath") {
    group = "distribution"
    description = "Collects Spoopify Desktop JARs and Windows x64 native runtimes without modifying Linux outputs."
    into(layout.buildDirectory.dir("windows-staging/app"))
    from(tasks.named<Jar>("jar"))
    from(configurations.named("runtimeClasspath")) {
        exclude("skiko-awt-runtime-*.jar", "jave-nativebin-*.jar")
    }
    from(configurations.named("windowsNativeOnly"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
