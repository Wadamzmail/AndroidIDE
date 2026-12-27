package dev.mutwakil.androidide.layouteditor.editor.custom

import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BuildOutputTest {
	@get:Rule
	val project = TemporaryFolder()

	private fun file(
		path: String,
		modified: Long = 1_000,
	) = File(project.root, path).apply {
		parentFile!!.mkdirs()
		writeText("")
		setLastModified(modified)
	}

	private val layout by lazy { file("app/src/main/res/layout/main.xml") }

	@Before
	fun createProject() {
		file("settings.gradle.kts")
	}

	@Test
	fun `nothing is found before the first build`() {
		assertThat(BuildOutput.find(layout)).isEmpty()
	}

	@Test
	fun `the module's newest debug APK is used`() {
		file("app/build/outputs/apk/debug/old.apk", 1_000)
		val expected = file("app/build/outputs/apk/debug/app-debug.apk", 5_000)
		file("app/build/outputs/apk/release/app-release.apk", 9_000)
		file("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk", 9_000)

		assertThat(BuildOutput.find(layout).first().code).containsExactly(expected)
	}

	@Test
	fun `a layout in a library uses the app's build`() {
		val expected = file("app/build/outputs/apk/free/debug/app-free-debug.apk")
		val resources = file("app/build/intermediates/linked_resources_binary_format/freeDebug/processFreeDebugResources/linked.ap_")

		val build = BuildOutput.find(file("libs/ui/src/main/res/layout/row.xml")).first()
		assertThat(build.code).containsExactly(expected)
		assertThat(build.linkedResources).isEqualTo(resources)
	}

	@Test
	fun `all dex files of a variant are used if they are newer than its APK`() {
		file("app/build/outputs/apk/debug/app-debug.apk", 5_000)
		val libraries = file("app/build/intermediates/dex/debug/mergeExtDexDebug/classes.dex", 1_000)
		val sources = file("app/build/intermediates/dex/debug/mergeProjectDexDebug/3/classes.dex", 9_000)
		val native = file("app/build/intermediates/merged_native_libs/debug/mergeDebugNativeLibs/out/lib/arm64-v8a/liba.so").parentFile
		file("app/build/intermediates/dex/debugAndroidTest/mergeProjectDexDebugAndroidTest/0/classes.dex", 9_500)

		val build = BuildOutput.find(layout).first()
		assertThat(build.code).containsExactly(libraries, sources)
		assertThat(build.isApk).isFalse()
		assertThat(build.nativeLibraries).containsExactly(native)
	}

	@Test
	fun `the APK is left as a second choice, and libraries alone are none`() {
		val apk = file("app/build/outputs/apk/debug/app-debug.apk", 5_000)
		file("app/build/intermediates/dex/debug/mergeExtDexDebug/classes.dex", 9_000)
		assertThat(BuildOutput.find(layout).map { it.code }).containsExactly(listOf(apk))

		file("app/build/intermediates/dex/debug/mergeProjectDexDebug/0/classes.dex", 9_000)
		assertThat(BuildOutput.find(layout).map { it.isApk }).containsExactly(false, true).inOrder()
	}

	@Test
	fun `an APK that is newer than the dex files is used`() {
		val apk = file("app/build/outputs/apk/debug/app-debug.apk", 5_000)
		file("app/build/intermediates/dex/debug/mergeProjectDexDebug/0/classes.dex", 4_000)

		assertThat(BuildOutput.find(layout).first().code).containsExactly(apk)
	}

	@Test
	fun `the selected variant of the app is used before a newer debug build`() {
		val expected = file("app/build/intermediates/dex/release/mergeDexRelease/classes.dex", 2_000)
		file("app/build/outputs/apk/debug/app-debug.apk", 9_000)
		file("other/build/outputs/apk/debug/other-debug.apk", 9_500)
		val library = file("ui/src/main/res/layout/row.xml")
		val buildDir = File(project.root, "app/build")

		assertThat(BuildOutput.find(library, BuildTarget(buildDir, "release")).first().code).containsExactly(expected)
		assertThat(BuildOutput.find(library, BuildTarget(buildDir, "staging")).first().isApk).isTrue()
	}

	@Test
	fun `ids match until a resource moves them`() {
		fun ids(vararg names: String): (Int) -> String? = { id -> if (id ushr 16 == 0x7f01) names.getOrNull(id and 0xffff) else null }

		val built = ids("app:attr/a", "app:attr/c")
		assertThat(ProjectViews.hasSameIds(built, ids("app:attr/a", "app:attr/c", "app:attr/d"))).isTrue()
		assertThat(ProjectViews.hasSameIds(built, ids("app:attr/a", "app:attr/b", "app:attr/c"))).isFalse()
	}

	@Test
	fun `only the tasks that merge the variant's dex files are run`() {
		val tasks = listOf("mergeExtDexDebug", "mergeLibDexDebug", "mergeProjectDexDebug", "mergeExtDexDebugAndroidTest", "mergeDebugAssets", "mergeDebugNativeLibs", "mergeDexRelease")

		assertThat(PreviewBuild.dexTasks(tasks, "Debug", "assembleDebug"))
			.containsExactly("mergeExtDexDebug", "mergeLibDexDebug", "mergeProjectDexDebug", "mergeDebugNativeLibs")
		assertThat(PreviewBuild.dexTasks(tasks, "Minified", "assembleMinified")).containsExactly("assembleMinified")
	}
}
