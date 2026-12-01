package net.ccbluex.liquidbounce.frankenstein.nativeopt

import net.ccbluex.liquidbounce.utils.client.logger
import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup

object NativeLibraryLoader {
    val arena: Arena = Arena.ofAuto()
    var symbolLookup: SymbolLookup? = null
        private set
    var isLoaded: Boolean = false
        private set

    private const val LIBRARY_NAME = "frankenstein_native"

    init {
        // libfrankenstein_native.dylib / libfrankenstein_native.so / frankenstein_native.dll
        val fileName = System.mapLibraryName(LIBRARY_NAME)

        val candidates = buildList {
            System.getProperty("frankenstein.native.path")?.let { add(File(it)) }
            add(File("native", fileName))
            add(File(fileName))
            add(File("../native", fileName))
            // Shipped builds: the library bundled in the jar
            extractBundledLibrary(fileName)?.let(::add)
        }

        for (file in candidates) {
            if (!file.exists()) continue
            try {
                symbolLookup = SymbolLookup.libraryLookup(file.absolutePath, arena)
                isLoaded = true
                logger.info("[Frankenstein] Native library loaded from {}", file.absolutePath)
                break
            } catch (t: Throwable) {
                logger.warn("[Frankenstein] Failed loading native library from {}: {}", file.absolutePath, t.message)
            }
        }

        if (!isLoaded) {
            logger.info(
                "[Frankenstein] Native library {} not found for {}/{}; using Kotlin fallbacks",
                fileName, System.getProperty("os.name"), System.getProperty("os.arch")
            )
        }
    }

    /**
     * Extracts a library bundled in the jar to a temp file, if present. Looks under
     * `natives/<os>-<arch>/` first, then `natives/<os>-universal/` (the macOS build is a universal
     * arm64 + x86_64 binary).
     */
    private fun extractBundledLibrary(fileName: String): File? {
        val osName = System.getProperty("os.name").lowercase()
        val os = when {
            "win" in osName -> "windows"
            "mac" in osName -> "macos"
            else -> "linux"
        }
        val resource = listOf(System.getProperty("os.arch"), "universal")
            .map { "/natives/$os-$it/$fileName" }
            .firstOrNull { NativeLibraryLoader::class.java.getResource(it) != null } ?: return null

        return runCatching {
            val stream = NativeLibraryLoader::class.java.getResourceAsStream(resource) ?: return null
            val target = File.createTempFile("frankenstein_native", fileName.substring(fileName.lastIndexOf('.')))
            target.deleteOnExit()
            stream.use { input -> target.outputStream().use { input.copyTo(it) } }
            target
        }.onFailure {
            logger.warn("[Frankenstein] Failed extracting bundled native library {}: {}", resource, it.message)
        }.getOrNull()
    }

    fun findSymbol(name: String): MemorySegment? {
        val opt = symbolLookup?.find(name) ?: return null
        return if (opt.isPresent) opt.get() else null
    }
}
