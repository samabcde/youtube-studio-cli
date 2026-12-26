plugins {
    id("java")
    application
}

group = "com.samabcde"
version = providers.gradleProperty("appVersion").getOrElse("1.0.0")

repositories {
    mavenCentral()
}

dependencies {
    implementation("info.picocli:picocli:4.7.7")
    implementation("com.google.auth:google-auth-library-oauth2-http:1.46.0")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.20.1")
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
    applicationName = "yts"
    mainClass.set("com.samabcde.youtubestudiocli.Main")
}

tasks.jar {
    manifest {
        attributes("Implementation-Version" to project.version.toString())
    }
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
    val appImageDirectory = imageDirectory.map { it.dir("yts") }

    doFirst {
        delete(appImageDirectory)
        val javaBin = launcher.get().metadata.installationPath.dir("bin")
        val jpackageName = if (System.getProperty("os.name").startsWith("Windows")) {
            "jpackage.exe"
        } else {
            "jpackage"
        }
        val inputDirectory = layout.buildDirectory.dir("install/yts/lib").get().asFile
        val mainJar = tasks.jar.get().archiveFile.get().asFile.name

        val jpackageArgs = mutableListOf(
            javaBin.file(jpackageName).asFile.absolutePath,
            "--name", "yts",
            "--input", inputDirectory.absolutePath,
            "--main-jar", mainJar,
            "--main-class", application.mainClass.get(),
            "--dest", imageDirectory.get().asFile.absolutePath,
            "--type", "app-image"
        )
        if (System.getProperty("os.name").startsWith("Windows")) {
            jpackageArgs.add("--win-console")
        }
        commandLine(*jpackageArgs.toTypedArray())
    }
}