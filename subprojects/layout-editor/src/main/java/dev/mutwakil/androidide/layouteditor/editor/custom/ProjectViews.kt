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
import dev.mutwakil.androidide.projects.IProjectManager
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.lang.reflect.Modifier

/** The views of the user's project, loaded from its last build. */
object ProjectViews {
	private const val TAG = "ProjectViews"

	private const val APP_PACKAGE = 0x7f000000
	private const val ORIGINAL_RESOURCES = "resources.apk"
	private const val KEPT_BUILDS = 3

	@Volatile
	private var loaded: LoadedBuild? = null

	/** What the project's views extend, for those that [loaded] does not have. */
	@Volatile
	private var sources = SourceViews(emptyList())

	private class LoadedBuild(
		val key: String,
		val classLoader: ClassLoader,
		val resources: Resources,
		val info: ApplicationInfo,
		val codeModified: Long,
		val resourcesModified: Long,
		/** Whether the ids in the code are not those of the latest resources. */
		val isOutdated: Boolean,
	)

	/** Where a view is in the layout it comes from, to find the attributes it was built with. */
	class Position(
		val layoutName: String?,
		val id: String?,
		/** How many views of the same class come before it. */
		val index: Int,
		/** How many views of the class the layout has. */
		val count: Int,
	)

	/**
	 * Loads the last build of the project that has [layoutFile], if there is one. Until then, and if it
	 * cannot be loaded, [create] returns `null`.
	 *
	 * @param built The build that has just finished, if there was one.
	 */
	@WorkerThread
	@Synchronized
	internal fun prepare(
		context: Context,
		layoutFile: File,
		built: PreviewBuild.Result.Success? = null,
	) {
		sources = SourceViews(sourceRoots(layoutFile))
		val outputs = BuildOutput.find(layoutFile, built?.target ?: PreviewBuild.targetOf(layoutFile))
		// If the newest one cannot be loaded, such as after a build that failed, an older one may be.
		for ((i, output) in outputs.withIndex()) {
			val finished = built.takeIf { i == 0 }
			val key = "${keyOf(output.code)}-${output.linkedResources?.lastModified()}"
			if (finished == null && loaded?.key == key) return
			val build =
				runCatching { load(context.applicationContext, output, key, finished) }
					.onFailure { Log.w(TAG, "Cannot load ${output.code}", it) }
					.getOrNull() ?: continue
			loaded = build
			return
		}
		loaded = null
	}

	fun clear() {
		loaded = null
	}

	private fun sourceRoots(layoutFile: File): Collection<File> {
		val module = runCatching { IProjectManager.getInstance().findModuleForFile(layoutFile) }.getOrNull()
		module?.getCompileSourceDirectories()?.takeIf { it.isNotEmpty() }?.let { return it }
		val src = generateSequence(layoutFile.absoluteFile.parentFile) { it.parentFile }.firstOrNull { it.name == "src" }
		return src?.listFiles().orEmpty().flatMap { listOf(File(it, "java"), File(it, "kotlin")) }
	}

	private fun keyOf(files: List<File>): String =
		files.joinToString { "${it.path}:${it.lastModified()}:${it.length()}" }.hashCode().toUInt().toString()

	private fun load(
		context: Context,
		build: BuildOutput,
		key: String,
		built: PreviewBuild.Result.Success?,
	): LoadedBuild? {
		// Copies, because the next build writes over the files while they are mapped.
		val cache = File(context.cacheDir, "layout-editor")
		val dir = File(cache, keyOf(build.code))

		// The ids in the code are those of the resources it was built with. Of dex files, those are known
		// if they were linked before it, or in the same build.
		val linked = build.linkedResources
		val dexResources = File(dir, ORIGINAL_RESOURCES)
		if (!build.isApk && !dexResources.exists()) {
			if (linked == null || built?.hasCode != true && linked.lastModified() > build.modified) return null
			dir.mkdirs()
			copy(linked, dexResources)
		}
		dir.mkdirs()
		deleteOthers(cache, dir)
		val code = build.code.mapIndexed { i, file -> copy(file, File(dir, "$i.${file.extension}")) }
		val original = if (build.isApk) code.single() else dexResources
		val base = resourcesOf(context, original) ?: return null
		val latest =
			linked
				?.takeIf { it.lastModified() > original.lastModified() }
				?.let { resourcesOf(context, copy(it, File(dir, "resources-${it.lastModified()}.apk"))) }
		val fitsCode = latest == null || hasSameIds({ base.first.nameOf(it) }, { latest.first.nameOf(it) })
		val (resources, info) = latest?.takeIf { fitsCode } ?: base

		// The parent has the framework only. AndroidX must come from the build, not from the IDE, to match
		// the resource ids in it.
		val libraries =
			Build.SUPPORTED_ABIS.flatMap { abi ->
				if (build.isApk) listOf("${code.single().path}!/lib/$abi") else build.nativeLibraries.filter { it.name == abi }.map { it.path }
			}
		val classLoader =
			DexClassLoader(
				code.joinToString(File.pathSeparator) { it.path },
				null,
				libraries.joinToString(File.pathSeparator),
				View::class.java.classLoader,
			)
		val resourcesModified = if (latest == null) original.lastModified() else linked.lastModified()
		return LoadedBuild(
			key,
			classLoader,
			resources,
			info,
			codeModified = maxOf(build.modified, checkedAt(File(dir, "code.time"), built?.takeIf { it.hasCode })),
			resourcesModified = maxOf(resourcesModified, checkedAt(File(dir, "resources.time"), built)),
			isOutdated = !fitsCode,
		)
	}

	/** When Gradle last found the files up to date. It does not write them again after, say, a changed comment. */
	private fun checkedAt(
		marker: File,
		built: PreviewBuild.Result.Success?,
	): Long {
		if (built != null) {
			marker.createNewFile()
			marker.setLastModified(built.startedAt)
		}
		return marker.lastModified()
	}

	/** Frees the space of other builds, but keeps the resources that the last ones were compiled with, and when they were checked. */
	private fun deleteOthers(
		cache: File,
		dir: File,
	) {
		val others = cache.listFiles().orEmpty().filter { it != dir }.sortedByDescending { it.lastModified() }
		for ((i, other) in others.withIndex()) {
			val files = other.listFiles().orEmpty()
			if (i >= KEPT_BUILDS) {
				other.deleteRecursively()
			} else {
				files.filter { it.name != ORIGINAL_RESOURCES && it.extension != "time" }.forEach { it.delete() }
			}
		}
	}

	/** Copies [file] with its time to [target], unless that was done before. */
	private fun copy(
		file: File,
		target: File,
	): File {
		if (target.exists()) return target
		val partial = File(target.path + ".tmp")
		file.copyTo(partial, overwrite = true)
		partial.setLastModified(file.lastModified())
		check(partial.renameTo(target)) { "Cannot rename $partial" }
		target.setReadOnly()
		return target
	}

	private fun resourcesOf(
		context: Context,
		file: File,
	): Pair<Resources, ApplicationInfo>? {
		val packages = context.packageManager
		val info = packages.getPackageArchiveInfo(file.path, 0)?.applicationInfo ?: return null
		info.sourceDir = file.path
		info.publicSourceDir = file.path
		return packages.getResourcesForApplication(info) to info
	}

	private fun Resources.nameOf(id: Int): String? =
		try {
			getResourceName(id)
		} catch (e: Resources.NotFoundException) {
			null
		}

	/**
	 * Whether every id of [old] has the same name in [new]. Adding or removing a resource moves the ids
	 * after it, and then code that was compiled with the old ones would read other resources.
	 */
	internal fun hasSameIds(
		old: (Int) -> String?,
		new: (Int) -> String?,
	): Boolean {
		for (type in 1..0xff) {
			val first = APP_PACKAGE or (type shl 16)
			if (old(first) == null) return true
			for (id in first..(first or 0xffff)) {
				val name = old(id) ?: break
				if (new(id) != name) return false
			}
		}
		return true
	}

	/** Whether the last build has the view [className]. */
	fun has(className: String): Boolean = loaded?.let { classOf(it, className) } != null

	private fun classOf(
		build: LoadedBuild,
		className: String,
	): Class<*>? =
		try {
			build.classLoader.loadClass(className).takeIf(View::class.java::isAssignableFrom)
		} catch (e: ClassNotFoundException) {
			null
		} catch (e: LinkageError) {
			null
		}

	/** Whether [className] is not built, or its source was changed since. */
	@WorkerThread
	fun isOutdated(className: String): Boolean {
		val build = loaded ?: return true
		if (build.isOutdated || classOf(build, className) == null) return true
		return (sources.fileOf(className)?.lastModified() ?: 0) > build.codeModified
	}

	/** Whether [layoutFile] was saved after the resources that the views read their attributes from. */
	fun hasOldAttributes(layoutFile: File): Boolean = loaded?.let { layoutFile.lastModified() > it.resourcesModified } == true

	/**
	 * Creates what the IDE itself has for [className]: the same class of a library, or what the project's
	 * view extends. It has its default look, because the IDE does not have the project's resources.
	 */
	fun createDefault(
		context: Context,
		className: String,
	): View? =
		try {
			val type = ideClassOf(className) ?: sources.superclassOf(className)
			type?.let { instantiate(it, context, null) }
		} catch (e: Throwable) {
			Log.w(TAG, "Cannot create the default of $className", e)
			null
		}

	private fun ideClassOf(className: String): Class<*>? =
		try {
			Class.forName(className, false, javaClass.classLoader).takeIf(View::class.java::isAssignableFrom)
		} catch (e: ClassNotFoundException) {
			null
		}

	/** Creates the project's [className], or returns `null` if it is not built or its constructor throws. */
	fun create(
		context: Context,
		className: String,
		position: Position,
	): View? {
		val build = loaded ?: return null
		return try {
			val type = build.classLoader.loadClass(className)
			val attributes = attributesOf(build, className, position)
			attributes.use { instantiate(type, ProjectContext(context, build), it.set) }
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
		build: LoadedBuild,
		className: String,
		position: Position,
	): Attributes {
		val none = Attributes(null, null)
		val name = position.layoutName ?: return none
		val resources = build.resources
		val layout = resources.getIdentifier(name, "layout", build.info.packageName)
		if (layout == 0) return none

		// Without an id only the order tells which view it is, and that is lost when one is added or removed.
		if (position.id == null && resources.getLayout(layout).use { countViews(it)[className] } != position.count) return none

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

	/** How many elements of each class are left in [parser]. */
	internal fun countViews(parser: XmlPullParser): Map<String, Int> {
		val counts = HashMap<String, Int>()
		while (parser.next() != XmlPullParser.END_DOCUMENT) {
			if (parser.eventType == XmlPullParser.START_TAG) counts.merge(parser.viewClassName, 1, Int::plus)
		}
		return counts
	}

	/** The class of the element's view, which `<view class="...">` has in an attribute. */
	internal val XmlPullParser.viewClassName: String
		get() = if (name == "view") getAttributeValue(null, "class") ?: name else name

	/** The IDE's window and services with the project's classes, resources and theme. */
	private class ProjectContext(
		base: Context,
		private val build: LoadedBuild,
	) : ContextThemeWrapper(base, 0) {
		private val projectTheme =
			build.resources.newTheme().apply {
				applyStyle(build.info.theme.takeIf { it != 0 } ?: android.R.style.Theme_DeviceDefault, true)
			}

		// Not cloned from the activity's inflater, which creates the IDE's AppCompat views.
		private val inflater by lazy { LayoutInflater.from(base.applicationContext).cloneInContext(this) }

		override fun getResources(): Resources = build.resources

		override fun getAssets(): AssetManager = build.resources.assets

		override fun getTheme(): Resources.Theme = projectTheme

		override fun getClassLoader(): ClassLoader = build.classLoader

		override fun getSystemService(name: String): Any? =
			if (name == LAYOUT_INFLATER_SERVICE) inflater else super.getSystemService(name)
	}
}
