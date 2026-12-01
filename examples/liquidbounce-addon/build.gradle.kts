plugins {
    id("net.fabricmc.fabric-loom") version "1.17-SNAPSHOT"
    kotlin("jvm") version "2.4.20"
}

version = providers.gradleProperty("addon_version").get()

repositories {
    mavenCentral()
}

/**
 * The MeteorBounce jar to compile against: `-PmeteorbounceJar=/path/to/meteorbounce-x.y.z.jar`,
 * or the newest jar built in ../../LiquidBounce/build/libs.
 */
val meteorbounceJar: File = providers.gradleProperty("meteorbounceJar").map(::file).orNull
    ?: file("../../LiquidBounce/build/libs").listFiles { f ->
        f.name.startsWith("meteorbounce-") && f.name.endsWith(".jar") && !f.name.endsWith("-sources.jar")
    }?.maxByOrNull { it.lastModified() }
    ?: error("No MeteorBounce jar found. Build the client first or pass -PmeteorbounceJar=<path>.")

dependencies {
    minecraft("com.mojang:minecraft:${providers.gradleProperty("minecraft_version").get()}")
    implementation("net.fabricmc:fabric-loader:${providers.gradleProperty("loader_version").get()}")
    implementation("net.fabricmc:fabric-language-kotlin:${providers.gradleProperty("fabric_kotlin_version").get()}")

    // Provided at runtime by MeteorBounce itself; never bundle it
    compileOnly(files(meteorbounceJar))
}

kotlin {
    jvmToolchain(25)
    compilerOptions {
        // The client is compiled with these experimental Kotlin features, which marks its classes
        // as pre-release; add-ons must opt in to read them.
        freeCompilerArgs.addAll("-Xskip-prerelease-check", "-Xcollection-literals", "-Xcompanion-blocks-and-extensions")
    }
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("fabric.mod.json") {
        expand("version" to project.version)
    }
}
