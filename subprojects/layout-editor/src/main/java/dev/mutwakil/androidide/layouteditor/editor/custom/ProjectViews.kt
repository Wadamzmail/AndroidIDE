package dev.mutwakil.androidide.layouteditor.editor.custom

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import android.util.Xml
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.annotation.WorkerThread
import dalvik.system.DexClassLoader
import dev.mutwakil.androidide.layouteditor.R
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.lang.reflect.Modifier

/** The views of the user's project, loaded from the APK of its last build. */
object ProjectViews {
	private const val TAG = "ProjectViews"

	@Volatile
	private var loaded: LoadedApk? = null

	private class LoadedApk(
		val key: String,
		val classLoader: ClassLoader,
		val resources: Resources,
		val info: ApplicationInfo,
	)

	/** Where a view is in the layout it comes from, to find the attributes it was built with. */
	class Position(
		val layoutName: String?,
		val id: String?,
		/** How many views with the same tag come before it. */
		val index: Int,
	)

	/**
	 * Loads the APK of the project that has [layoutFile], if it was built. Until then, and if it cannot
	 * be loaded, [create] returns `null`.
	 */
	@WorkerThread
	@Synchronized
	fun prepare(
		context: Context,
		layoutFile: File,
	) {
		val apk = findApk(layoutFile)
		if (apk == null) {
			loaded = null
			return
		}
		val key = "${apk.path.hashCode().toUInt()}-${apk.lastModified()}-${apk.length()}"
		if (loaded?.key == key) return
		loaded =
			runCatching { load(context.applicationContext, apk, key) }
				.onFailure { Log.w(TAG, "Cannot load $apk", it) }
				.getOrNull()
	}

	fun clear() {
		loaded = null
	}

	private fun load(
		context: Context,
		apk: File,
		key: String,
	): LoadedApk? {
		// A copy, because the next build writes over the APK while its code and resources are mapped.
		val dir = File(context.cacheDir, "layout-editor").apply { mkdirs() }
		val copy = File(dir, "$key.apk")
		dir.listFiles()?.filter { it != copy }?.forEach { it.delete() }
		if (!copy.exists()) {
			val partial = File(dir, "$key.tmp")
			apk.copyTo(partial, overwrite = true)
			check(partial.renameTo(copy)) { "Cannot rename $partial" }
			copy.setReadOnly()
		}

		val packages = context.packageManager
		val info = packages.getPackageArchiveInfo(copy.path, 0)?.applicationInfo ?: return null
		info.sourceDir = copy.path
		info.publicSourceDir = copy.path

		// The parent has the framework only. AndroidX must come from the APK, not from the IDE, to match
		// the resource ids in it.
		val libraries = Build.SUPPORTED_ABIS.joinToString(File.pathSeparator) { "${copy.path}!/lib/$it" }
		val classLoader = DexClassLoader(copy.path, null, libraries, View::class.java.classLoader)
		return LoadedApk(key, classLoader, packages.getResourcesForApplication(info), info)
	}

	/** Creates the project's [className], or returns `null` if it is not built or its constructor throws. */
	fun create(
		context: Context,
		className: String,
		position: Position,
	): View? {
		val apk = loaded ?: return null
		return try {
			val type = apk.classLoader.loadClass(className)
			val attributes = attributesOf(apk, className, position)
			attributes.use { instantiate(type, ProjectContext(context, apk), it.set) }
		} catch (e: Throwable) {
			// Throwable: this runs the user's code, and a missing class or resource is an Error.
			Log.w(TAG, "Cannot create $className", e)
			null
		}
	}

	/** Calls the first of the usual view constructors that [type] has. */
	internal fun instantiate(
		type: Class<*>,
		context: Context,
		attributes: AttributeSet?,
	): View? {
		if (!View::class.java.isAssignableFrom(type) || Modifier.isAbstract(type.modifiers)) return null

		val set = attributes ?: noAttributes(context)
		val int = Int::class.javaPrimitiveType!!
		val signatures =
			listOf(
				arrayOf(Context::class.java, AttributeSet::class.java) to arrayOf(context, set),
				arrayOf(Context::class.java) to arrayOf<Any>(context),
				arrayOf(Context::class.java, AttributeSet::class.java, int) to arrayOf(context, set, 0),
				arrayOf(Context::class.java, AttributeSet::class.java, int, int) to arrayOf(context, set, 0, 0),
			)
		for ((parameters, arguments) in signatures) {
			val constructor =
				type.declaredConstructors.firstOrNull { it.parameterTypes.contentEquals(parameters) } ?: continue
			constructor.isAccessible = true
			return constructor.newInstance(*arguments) as View
		}
		return null
	}

	private fun noAttributes(context: Context): AttributeSet {
		val base = generateSequence(context) { (it as? ContextThemeWrapper)?.baseContext }.last()
		val parser = base.resources.getXml(R.xml.layout_editor_no_attributes)
		while (parser.next() != XmlPullParser.START_TAG) Unit
		return Xml.asAttributeSet(parser)
	}

	private class Attributes(
		val set: AttributeSet?,
		private val parser: AutoCloseable?,
	) {
		fun <T> use(block: (Attributes) -> T): T =
			try {
				block(this)
			} finally {
				parser?.close()
			}
	}

	/**
	 * The view's attributes as the last build compiled them. Only compiled ones can be read as styled
	 * attributes, so this is how the view gets the attributes it declares itself.
	 */
	private fun attributesOf(
		apk: LoadedApk,
		className: String,
		position: Position,
	): Attributes {
		val none = Attributes(null, null)
		val name = position.layoutName ?: return none
		val resources = apk.resources
		val layout = resources.getIdentifier(name, "layout", apk.info.packageName)
		if (layout == 0) return none

		val parser = resources.getLayout(layout)
		var index = 0
		while (parser.next() != XmlPullParser.END_DOCUMENT) {
			if (parser.eventType != XmlPullParser.START_TAG || parser.viewClassName != className) continue
			val id = parser.getIdAttributeResourceValue(0)
			val isMatch =
				if (position.id == null) {
					index == position.index
				} else {
					id != 0 && resources.getResourceEntryName(id) == position.id
				}
			if (isMatch) return Attributes(Xml.asAttributeSet(parser), parser)
			index++
		}
		parser.close()
		return none
	}

	/** The class of the element's view, which `<view class="...">` has in an attribute. */
	internal val XmlPullParser.viewClassName: String
		get() = if (name == "view") getAttributeValue(null, "class") ?: name else name

	/** The newest APK of the layout's module, or else of the project. A debug one goes first. */
	internal fun findApk(layoutFile: File): File? {
		val parents = generateSequence(layoutFile.absoluteFile.parentFile) { it.parentFile }.toList()
		val module = parents.firstOrNull { it.name == "src" }?.parentFile ?: return null
		apkIn(module)?.let { return it }

		val root =
			parents.lastOrNull { File(it, "settings.gradle").isFile || File(it, "settings.gradle.kts").isFile }
				?: return null
		return root
			.walkTopDown()
			.maxDepth(3)
			.onEnter { it == root || (it.name != "build" && it.name != "src" && !it.name.startsWith(".")) }
			.filter { File(it, "build").isDirectory }
			.mapNotNull(::apkIn)
			.maxWithOrNull(debugThenNewest)
	}

	private fun apkIn(module: File): File? =
		sequenceOf("build/outputs/apk", "build/intermediates/apk")
			.map { File(module, it) }
			.flatMap { it.walkTopDown().maxDepth(5) }
			.filter { it.isFile && it.extension == "apk" && "androidTest" !in it.path }
			.maxWithOrNull(debugThenNewest)

	private val debugThenNewest =
		compareBy<File> { it.parentFile?.name.equals("debug", ignoreCase = true) }.thenBy { it.lastModified() }

	/** The IDE's window and services with the project's classes, resources and theme. */
	private class ProjectContext(
		base: Context,
		private val apk: LoadedApk,
	) : ContextThemeWrapper(base, 0) {
		private val projectTheme =
			apk.resources.newTheme().apply {
				applyStyle(apk.info.theme.takeIf { it != 0 } ?: android.R.style.Theme_DeviceDefault, true)
			}

		// Not cloned from the activity's inflater, which creates the IDE's AppCompat views.
		private val inflater by lazy { LayoutInflater.from(base.applicationContext).cloneInContext(this) }

		override fun getResources(): Resources = apk.resources

		override fun getAssets(): AssetManager = apk.resources.assets

		override fun getTheme(): Resources.Theme = projectTheme

		override fun getClassLoader(): ClassLoader = apk.classLoader

		override fun getSystemService(name: String): Any? =
			if (name == LAYOUT_INFLATER_SERVICE) inflater else super.getSystemService(name)
	}
}
