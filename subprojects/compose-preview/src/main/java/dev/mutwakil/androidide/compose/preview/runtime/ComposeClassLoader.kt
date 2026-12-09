package dev.mutwakil.androidide.compose.preview.runtime

import android.content.Context
import dalvik.system.DexClassLoader
import org.slf4j.LoggerFactory
import java.io.File

class ComposeClassLoader(private val context: Context) {

    private var currentLoader: DexClassLoader? = null
    private var currentCacheKey: String? = null
    private var runtimeDexFiles: List<File> = emptyList()
    private var projectDexFiles: List<File> = emptyList()

    private val optimizedDir: File by lazy {
        File(context.codeCacheDir, OPTIMIZED_DIR_NAME).apply { mkdirs() }
    }
    
    fun setRuntimeDexFiles(runtimeDexFiles: List<File>) {
      //TODO: return if the new runtimeDexFiles is the same files
        val existingFiles = runtimeDexFiles.filter { it.exists() }

        LOG.info(
            "setRuntimeDexFiles called: {} files ({} exist)",
            runtimeDexFiles.size,
            existingFiles.size,
        )

        this.runtimeDexFiles = existingFiles
        release()

        existingFiles.forEach {
            LOG.info("  Runtime DEX: {}", it.absolutePath)
        }
    }

    fun setProjectDexFiles(dexFiles: List<File>) {
        val existingFiles = dexFiles.filter { it.exists() }
        if (existingFiles.map { it.absolutePath } ==
            projectDexFiles.map { it.absolutePath }
        ) {
            return
        }
        LOG.info("setProjectDexFiles called: {} files ({} exist)",
            dexFiles.size, existingFiles.size)
        projectDexFiles = existingFiles
        release()
        existingFiles.forEach { LOG.info("  Project DEX: {}", it.absolutePath) }
    }

    fun loadClass(dexFile: File, className: String): Class<*>? {
        if (!dexFile.exists()) {
            LOG.error("DEX file not found: {}", dexFile.absolutePath)
            return null
        }

        return try {
            val loader = getOrCreateLoader(dexFile)
            loader.loadClass(className).also {
                LOG.debug("Loaded class: {}", className)
            }
        } catch (e: ClassNotFoundException) {
            LOG.error("Class not found: {}", className, e)
            null
        } catch (e: Exception) {
            LOG.error("Failed to load class: {}", className, e)
            null
        }
    }

    private fun getOrCreateLoader(dexFile: File): DexClassLoader {
        
        val dexFiles = mutableListOf<File>()
        dexFiles.add(dexFile)
        dexFiles.addAll(projectDexFiles)
        //TODO: filter the existing files
        dexFiles.addAll(runtimeDexFiles)

        val cacheKey = buildCacheKey(dexFiles)
        val dexPath = dexFiles.joinToString(File.pathSeparator) { it.absolutePath }
            
        LOG.info("getOrCreateLoader: runtimeDexFiles={}, " + "projectDexFiles={}, totalDexFiles={}",
            runtimeDexFiles.size,
            projectDexFiles.size,
            dexFiles.size,
        )    

        if (currentCacheKey == cacheKey && currentLoader != null) {
            LOG.debug("Reusing existing DexClassLoader")
            return currentLoader!!
        }

        currentLoader = null
        currentCacheKey = null

        optimizedDir.deleteRecursively()
        optimizedDir.mkdirs()

        // §4.4: parent to the PLUGIN's own classloader (not the host's) so the previewed
        // composable resolves androidx.compose.* from the plugin's bundled dex. The host
        // no longer ships Compose after extraction, so parenting to it would NoClassDefFound.
        val pluginParent = ComposeClassLoader::class.java.classLoader ?: context.classLoader
        val loader = DexClassLoader(
            dexPath,
            optimizedDir.absolutePath,
            null,
            pluginParent
        )

        currentLoader = loader
        currentCacheKey = cacheKey

        LOG.info("Created new DexClassLoader with {} DEX files: {}",
            dexFiles.size, dexPath)

        return loader
    }

    private fun buildCacheKey(dexFiles: List<File>): String {
        return dexFiles.joinToString("|") { file ->
            "${file.absolutePath}:${file.lastModified()}"
        }
    }

    fun release() {
        currentLoader = null
        currentCacheKey = null
        LOG.debug("Released ComposeClassLoader resources")
    }

    companion object {
        private val LOG = LoggerFactory.getLogger(ComposeClassLoader::class.java)
        private const val OPTIMIZED_DIR_NAME = "compose_preview_opt"
    }
}