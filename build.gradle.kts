plugins {
    id("java")
    application
}

group = "com.samabcde"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("info.picocli:picocli:4.7.7")
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

application {
    applicationName = "youtube-studio"
    mainClass.set("com.samabcde.youtubestudiocli.Main")
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<Exec>("jpackage") {
    group = "distribution"
    description = "Build a self-contained app image with a bundled Java runtime."
    dependsOn(tasks.named("installDist"))

    val launcher = javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
    val imageDirectory = layout.buildDirectory.dir("jpackage")

    doFirst {
        val javaBin = launcher.get().metadata.installationPath.dir("bin")
        val jpackageName = if (System.getProperty("os.name").startsWith("Windows")) {
            "jpackage.exe"
        } else {
            "jpackage"
        }
        val inputDirectory = layout.buildDirectory.dir("install/youtube-studio/lib").get().asFile
        val mainJar = tasks.jar.get().archiveFile.get().asFile.name

        commandLine(
            javaBin.file(jpackageName).asFile.absolutePath,
            "--name", "youtube-studio",
            "--input", inputDirectory.absolutePath,
            "--main-jar", mainJar,
            "--main-class", application.mainClass.get(),
            "--dest", imageDirectory.get().asFile.absolutePath,
            "--type", "app-image"
        )
    }
}