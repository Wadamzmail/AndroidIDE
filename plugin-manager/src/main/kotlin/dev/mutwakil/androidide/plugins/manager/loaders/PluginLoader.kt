package dev.mutwakil.androidide.plugins.manager.loaders

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import dalvik.system.DexClassLoader
import dev.mutwakil.androidide.plugins.manager.core.deleteWithoutFollowingLinks
import org.slf4j.LoggerFactory
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Loader for APK-based plugins with full resource support
 */
class PluginLoader(
	private val context: Context,
	private val pluginApk: File,
) {
	companion object {
		private val log = LoggerFactory.getLogger(PluginLoader::class.java)
		private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
	}

	private var pluginResources: Resources? = null
	private var pluginPackageInfo: PackageInfo? = null
	private var pluginClassLoader: DexClassLoader? = null

	/**
	 * Load plugin resources from APK
	 */
	fun loadPluginResources(): Resources? {
		if (pluginResources != null) {
			return pluginResources
		}

		try {
			// Get package info from APK
			val packageManager = context.packageManager
			pluginPackageInfo =
				packageManager.getPackageArchiveInfo(
					pluginApk.absolutePath,
					PackageManager.GET_META_DATA,
				)

			if (pluginPackageInfo == null) {
				log.error("Failed to get package info from APK: {}", pluginApk.absolutePath)
				return null
			}

			// Set source directory for ApplicationInfo
			pluginPackageInfo?.applicationInfo?.sourceDir = pluginApk.absolutePath
			pluginPackageInfo?.applicationInfo?.publicSourceDir = pluginApk.absolutePath

			// Try to get resources using PackageManager
			try {
				val appInfo = pluginPackageInfo!!.applicationInfo
				if (appInfo != null) {
					pluginResources = packageManager.getResourcesForApplication(appInfo)
				}
				log.info("Successfully loaded resources using PackageManager")
			} catch (e: Exception) {
				log.warn("Failed to load resources via PackageManager, trying AssetManager: {}", e.message)

				// Fallback: Create AssetManager manually
				@Suppress("DEPRECATION")
				val assetManager = AssetManager::class.java.getDeclaredConstructor().newInstance()
				val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
				addAssetPath.invoke(assetManager, pluginApk.absolutePath)

				// Create Resources with the AssetManager
				@Suppress("DEPRECATION")
				pluginResources =
					Resources(
						assetManager,
						context.resources.displayMetrics,
						context.resources.configuration,
					)
				log.info("Successfully loaded resources using AssetManager")
			}

			return pluginResources
		} catch (e: Exception) {
			log.error("Failed to load plugin resources", e)
			return null
		}
	}

	/**
	 * Load plugin classes from APK
	 */
	fun loadPluginClasses(
		parentClassLoader: ClassLoader,
		nativeLibPath: String? = null,
	): DexClassLoader {
		if (pluginClassLoader != null) {
			return pluginClassLoader!!
		}

		try {
			val optimizedDir = File(context.codeCacheDir, "plugin_dex")
			if (!optimizedDir.exists()) {
				optimizedDir.mkdirs()
			}

			val loader =
				DexClassLoader(
					pluginApk.absolutePath,
					optimizedDir.absolutePath,
					nativeLibPath,
					parentClassLoader,
				)
			pluginClassLoader = loader

			log.info("Successfully created DexClassLoader for plugin APK (nativeLibPath={})", nativeLibPath)
			return loader
		} catch (e: Exception) {
			throw RuntimeException("Failed to load plugin classes: [${e.javaClass.simpleName}] ${e.message}", e)
		}
	}

	/**
	 * Create a Context with plugin resources
	 */
	fun createPluginContext(pluginId: String): Context? {
		// Ensure we have loaded resources first
		val resources = loadPluginResources()
		if (resources == null) {
			log.error("Failed to load plugin resources")
			return null
		}

		val packageInfo = pluginPackageInfo
		if (packageInfo == null) {
			log.error("Package info is null")
			return null
		}

		return PluginResourceContext(
			context,
			pluginId,
			resources,
			packageInfo,
			pluginClassLoader,
		)
	}

	fun isDebuggable(): Boolean {
		val packageInfo =
			pluginPackageInfo
				?: context.packageManager.getPackageArchiveInfo(
					pluginApk.absolutePath,
					PackageManager.GET_META_DATA,
				) ?: return false
		val appInfo = packageInfo.applicationInfo ?: return false
		return (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
	}

	fun hasEntry(entryPath: String): Boolean =
		try {
			ZipFile(pluginApk).use { it.getEntry(entryPath) != null }
		} catch (e: Exception) {
			log.warn("Failed to inspect plugin APK for entry '{}'", entryPath, e)
			false
		}

	fun extractPluginIcons(
		pluginId: String,
		manifest: PluginManifest,
	): Pair<String?, String?> {
		if (manifest.iconDay == null && manifest.iconNight == null) return null to null
		val iconDir = File(context.getDir("plugin_icons", Context.MODE_PRIVATE), pluginId)
		iconDir.deleteWithoutFollowingLinks()
		iconDir.mkdirs()
		val targetPath = iconDir.toPath().toAbsolutePath().normalize()
		return try {
			ZipFile(pluginApk).use { zip ->
				fun extractEntry(
					role: String,
					entryPath: String?,
				): String? {
					entryPath ?: return null
					val entry = zip.getEntry(entryPath) ?: return null
					val ext = entryPath.substringAfterLast('.', "").ifEmpty { "png" }
					val outPath = targetPath.resolve("$role.$ext").normalize()
					if (!outPath.startsWith(targetPath)) return null
					zip.getInputStream(entry).use { input ->
						outPath.toFile().outputStream().use { output -> input.copyTo(output) }
					}
					return outPath.toFile().absolutePath
				}
				extractEntry("icon_day", manifest.iconDay) to extractEntry("icon_night", manifest.iconNight)
			}
		} catch (e: Exception) {
			log.warn("Failed to extract plugin icons for {}", pluginId, e)
			null to null
		}
	}

	fun getPluginMetadata(): PluginManifest? {
		try {
			val packageInfo =
				pluginPackageInfo ?: context.packageManager.getPackageArchiveInfo(
					pluginApk.absolutePath,
					PackageManager.GET_META_DATA,
				) ?: return null

			val metaData = packageInfo.applicationInfo?.metaData ?: return null

			// Extract plugin metadata from AndroidManifest meta-data tags
			val pluginId = metaData.getString("plugin.id") ?: packageInfo.packageName
			val pluginName = metaData.getString("plugin.name") ?: packageInfo.applicationInfo?.name ?: "Unknown Plugin"
			val pluginVersion = metaData.getString("plugin.version") ?: "1.0.0"
			val pluginDescription = metaData.getString("plugin.description") ?: ""
			val pluginAuthor = metaData.getString("plugin.author") ?: ""
			val pluginMainClass = metaData.getString("plugin.main_class") ?: return null
			val pluginMinIdeVersion = metaData.ideVersion("plugin.min_ide_version") ?: "1.0.0"
			val pluginMaxIdeVersion = metaData.ideVersion("plugin.max_ide_version")

			// Parse permissions
			val permissions =
				metaData
					.getString("plugin.permissions")
					?.split(",")
					?.map { it.trim() }
					?.filter { it.isNotEmpty() } ?: emptyList()

			// Parse dependencies
			val dependencies =
				metaData
					.getString("plugin.dependencies")
					?.split(",")
					?.map { it.trim() }
					?.filter { it.isNotEmpty() } ?: emptyList()

			// Parse sidebar items count
			val sidebarItems = metaData.getInt("plugin.sidebar_items", 0)

			val iconDay = metaData.getString("plugin.icon_day")
			val iconNight = metaData.getString("plugin.icon_night")

			// Absent for a .aip built before ADFA-5394, so both stay nullable rather than
			// defaulting to a value that would read as a real, traceable answer.
			val vcsRevision = normalizeProvenanceValue(metaData.getString("plugin.vcs_revision"))
			val buildTimestamp = normalizeProvenanceValue(metaData.getString("plugin.build_timestamp"))

			return PluginManifest(
				id = pluginId,
				name = pluginName,
				version = pluginVersion,
				description = pluginDescription,
				author = pluginAuthor,
				mainClass = pluginMainClass,
				minIdeVersion = pluginMinIdeVersion,
				maxIdeVersion = pluginMaxIdeVersion,
				permissions = permissions,
				dependencies = dependencies,
				extensions = emptyList(),
				sidebarItems = sidebarItems,
				iconDay = iconDay,
				iconNight = iconNight,
				vcsRevision = vcsRevision,
				buildTimestamp = buildTimestamp,
			)
		} catch (e: Exception) {
			log.error("Failed to extract plugin metadata", e)

			// Fallback to JSON manifest if available
			return PluginManifestParser.parseFromJar(pluginApk)
		}
	}

	/** Why [getPluginMetadata] found nothing. */
	fun unreadableReason(): UnreadablePluginException {
		try {
			ZipFile(pluginApk).close()
		} catch (e: IOException) {
			log.warn("{} is not a complete archive", pluginApk, e)
			return UnreadablePluginException.Incomplete(pluginApk.name)
		}
		val requiredApi = minSdk()
		return if (requiredApi > Build.VERSION.SDK_INT) {
			UnreadablePluginException.NeedsNewerAndroid(requiredApi)
		} else {
			UnreadablePluginException.NotAPlugin(pluginApk.name)
		}
	}

	/** Read from the manifest itself, since the package manager gives nothing when it is too high. 0 if unknown. */
	private fun minSdk(): Int =
		try {
			@Suppress("DEPRECATION")
			val assets = AssetManager::class.java.getDeclaredConstructor().newInstance()
			assets.use {
				val cookie = AssetManager::class.java.getMethod("addAssetPath", String::class.java).invoke(it, pluginApk.path) as Int
				it.openXmlResourceParser(cookie, "AndroidManifest.xml").use { manifest ->
					while (manifest.next() != XmlPullParser.END_DOCUMENT) {
						if (manifest.eventType == XmlPullParser.START_TAG && manifest.name == "uses-sdk") {
							return manifest.getAttributeIntValue(ANDROID_NAMESPACE, "minSdkVersion", 0)
						}
					}
				}
			}
			0
		} catch (e: Exception) {
			log.warn("Could not read the manifest of {}", pluginApk, e)
			0
		}

	/**
	 * Validate APK signature
	 */
	fun validateSignature(): Boolean {
		try {
			@Suppress("DEPRECATION")
			val packageInfo =
				context.packageManager.getPackageArchiveInfo(
					pluginApk.absolutePath,
					PackageManager.GET_SIGNATURES,
				) ?: return false

			// Basic signature validation - check if APK is signed
			@Suppress("DEPRECATION")
			val signatures = packageInfo.signatures
			return signatures != null && signatures.isNotEmpty()
		} catch (e: Exception) {
			log.error("Failed to validate APK signature", e)
			return false
		}
	}

	fun getSignatureHash(): ByteArray? =
		try {
			val pm = context.packageManager

			@Suppress("DEPRECATION")
			val info =
				pm.getPackageArchiveInfo(
					pluginApk.absolutePath,
					PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES,
				)

			@Suppress("DEPRECATION")
			val legacySignatures = info?.signatures
			val signatures =
				info?.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() }
					?: legacySignatures
			signatures?.firstOrNull()?.toByteArray()
		} catch (e: Exception) {
			log.warn("Failed to extract signature hash from {}", pluginApk.absolutePath, e)
			null
		}

	/**
	 * Clean up resources
	 */
	fun dispose() {
		pluginResources = null
		pluginPackageInfo = null
		pluginClassLoader = null
	}
}

@Suppress("DEPRECATION")
internal fun Bundle.ideVersion(key: String): String? =
	when (val value = get(key)) {
		is Float -> String.format(Locale.ROOT, "%.2f", value)
		else -> value?.toString()
	}
