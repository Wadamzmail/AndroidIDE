package dev.mutwakil.androidide.filetree

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileTreeTest {
	@get:Rule
	val folder = TemporaryFolder()

	private lateinit var project: File

	@Before
	fun setUp() {
		project = folder.newFolder("Demo")
		write("settings.gradle.kts")
		write("build.gradle.kts")
		write("gradle.properties")
		write("gradle/libs.versions.toml")
		write("gradle/wrapper/gradle-wrapper.properties")
		write(".git/HEAD")
		write("app/build.gradle.kts", "plugins { alias(libs.plugins.android.application) }")
		write("app/proguard-rules.pro")
		write("app/src/main/AndroidManifest.xml")
		write("app/src/debug/AndroidManifest.xml")
		write("app/src/main/java/com/example/app/MainActivity.kt")
		write("app/src/main/java/com/example/app/ui/Theme.kt")
		write("app/src/main/kotlin/com/example/app/Extra.kt")
		write("app/src/test/java/com/example/app/ExampleTest.kt")
		write("app/src/main/res/values/strings.xml")
		write("app/src/main/res/values-night/colors.xml")
		write("app/src/main/res/values/colors.xml")
		write("app/src/main/res/drawable-v24/logo.xml")
		write("app/build/outputs/app.apk")
		write("core/data/build.gradle", "plugins { id 'com.android.library' }")
		write("core/data/src/main/java/com/example/data/Repo.java")
	}

	private fun write(
		path: String,
		text: String = "",
	) = File(project, path).apply {
		parentFile!!.mkdirs()
		writeText(text)
	}

	private fun TestScope.tree(view: FileTreeView) = FileTree(project, view, dispatcher = StandardTestDispatcher(testScheduler))

	private val FileTree.lines: List<String>
		get() = rows.value!!.map { row -> "  ".repeat(row.depth) + row.node.name + (row.node.note?.let { " ($it)" } ?: "") }

	private fun FileTree.node(
		name: String,
		note: String? = null,
	) = rows.value!!.map { it.node }.single { it.name == name && it.note == note }

	@Test
	fun `the project view shows directories first and hides git's own one`() =
		runTest {
			val tree = tree(FileTreeView.PROJECT)
			tree.refresh()

			assertThat(tree.lines)
				.containsExactly("Demo", "  app", "  core", "  gradle", "  build.gradle.kts", "  gradle.properties", "  settings.gradle.kts")
				.inOrder()
		}

	@Test
	fun `directories have icons for what they are`() =
		runTest {
			val tree = tree(FileTreeView.PROJECT)
			tree.reveal(File(project, "app/src/main/java/com/example/app/MainActivity.kt"))

			assertThat(tree.node("app").icon).isEqualTo(R.drawable.file_tree_android_module)
			assertThat(tree.node("core").icon).isEqualTo(R.drawable.file_tree_folder)
			assertThat(tree.node("build").icon).isEqualTo(R.drawable.file_tree_excluded_root)
			assertThat(tree.node("java").icon).isEqualTo(R.drawable.file_tree_source_root)
			assertThat(tree.node("res").icon).isEqualTo(R.drawable.file_tree_resources_root)
			assertThat(tree.node("com.example.app").icon).isEqualTo(R.drawable.file_tree_package)
		}

	@Test
	fun `the android view arranges the files by module and by what they are for`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()

			assertThat(tree.lines)
				.containsExactly("app", "  manifests", "  kotlin+java", "  res", "core:data", "Gradle Scripts")
				.inOrder()
			assertThat(tree.node("core:data").icon).isEqualTo(R.drawable.file_tree_library_module)

			tree.toggle(tree.node("manifests"))
			assertThat(tree.lines).containsAtLeast("    AndroidManifest.xml", "    AndroidManifest.xml (debug)").inOrder()
		}

	@Test
	fun `packages of java and kotlin directories are one, and compacted`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()
			tree.toggle(tree.node("kotlin+java"))
			tree.toggle(tree.node("com.example.app"))

			assertThat(tree.lines)
				.containsAtLeast(
					"    com.example.app",
					"      ui",
					"      Extra.kt",
					"      MainActivity.kt",
					"    com.example.app (test)",
				).inOrder()
			assertThat(tree.node("com.example.app").file).isEqualTo(File(project, "app/src/main/java/com/example/app"))
		}

	@Test
	fun `resources with the same name are one group`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()
			tree.toggle(tree.node("res"))
			tree.toggle(tree.node("values"))
			tree.toggle(tree.node("colors", "2"))
			tree.toggle(tree.node("drawable"))

			assertThat(tree.lines)
				.containsAtLeast(
					"    drawable",
					"      logo.xml (v24)",
					"    values",
					"      colors (2)",
					"        colors.xml",
					"        colors.xml (night)",
					"      strings.xml",
				).inOrder()
			// Actions on a group could not know which of its files they are for
			assertThat(tree.node("colors", "2").file).isNull()
		}

	@Test
	fun `gradle scripts tell what they are for`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()
			tree.toggle(tree.node("Gradle Scripts"))

			assertThat(tree.lines.takeLast(8))
				.containsExactly(
					"  build.gradle.kts (Project: Demo)",
					"  build.gradle.kts (Module: :app)",
					"  build.gradle (Module: :core:data)",
					"  proguard-rules.pro (ProGuard Rules for :app)",
					"  gradle.properties (Project Properties)",
					"  gradle-wrapper.properties (Gradle Version)",
					"  libs.versions.toml (Version Catalog)",
					"  settings.gradle.kts (Project Settings)",
				).inOrder()
		}

	@Test
	fun `opening a directory opens those that are alone in it`() =
		runTest {
			val tree = tree(FileTreeView.PROJECT)
			tree.refresh()
			tree.toggle(tree.node("core"))

			assertThat(tree.lines).containsAtLeast("  core", "    data", "      src", "      build.gradle").inOrder()
			assertThat(tree.lines).doesNotContain("        main")
		}

	@Test
	fun `a refresh shows new files and keeps what is open`() =
		runTest {
			val tree = tree(FileTreeView.PROJECT)
			tree.refresh()
			tree.toggle(tree.node("app"))
			write("app/a10.txt")
			write("app/a2.txt")
			tree.refresh()

			assertThat(tree.lines).containsAtLeast("    a2.txt", "    a10.txt").inOrder()
		}

	@Test
	fun `a file is revealed in each view that has it`() =
		runTest {
			val source = File(project, "app/src/main/java/com/example/app/ui/Theme.kt")
			val apk = File(project, "app/build/outputs/app.apk")
			for (view in FileTreeView.entries) {
				val tree = tree(view)
				val id = tree.reveal(source)

				assertWithMessage("$view").that(id).isNotNull()
				assertWithMessage("$view").that(tree.node("Theme.kt").id).isEqualTo(id)
			}
			assertThat(tree(FileTreeView.PROJECT).reveal(apk)).isNotNull()
			assertThat(tree(FileTreeView.ANDROID).reveal(apk)).isNull()
		}

	@Test
	fun `a package that got a neighbour can still be revealed`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.reveal(File(project, "app/src/main/java/com/example/app/ui/Theme.kt"))
			val added = File(project, "app/src/main/java/com/example/other").apply { mkdirs() }

			assertThat(tree.reveal(added)).isNotNull()
			assertThat(tree.lines).containsAtLeast("    com.example", "      app", "      other").inOrder()
		}

	@Test
	fun `views remember what is open in them`() =
		runTest {
			val tree = tree(FileTreeView.PROJECT)
			tree.refresh()
			tree.toggle(tree.node("gradle"))
			val before = tree.lines
			tree.show(FileTreeView.ANDROID)
			assertThat(tree.lines).contains("Gradle Scripts")
			tree.show(FileTreeView.PROJECT)

			assertThat(tree.lines).isEqualTo(before)
		}

	@Test
	fun `collapsing all leaves the roots`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()
			tree.collapseAll()

			assertThat(tree.lines).containsExactly("app", "core:data", "Gradle Scripts").inOrder()
		}

	@Test
	fun `a project without modules is shown as it is on the disk`() =
		runTest {
			project = folder.newFolder("Plain")
			write("notes.txt")
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()

			assertThat(tree.lines).containsExactly("Plain", "  notes.txt").inOrder()
		}

	@Test
	fun `packages in a link to a directory above them do not go on without end`() =
		runTest {
			val packages = File(project, "app/src/main/java").apply { deleteRecursively() }
			packages.mkdirs()
			java.nio.file.Files.createSymbolicLink(File(packages, "loop").toPath(), packages.toPath())
			File(project, "app/src/main/kotlin").deleteRecursively()
			val tree = tree(FileTreeView.PROJECT)

			tree.reveal(packages)
			tree.toggle(tree.node("java"))

			assertThat(tree.rows.value).isNotEmpty()
		}

	@Test
	fun `a directory is loading until its files are shown`() =
		runTest {
			val tree = tree(FileTreeView.PROJECT)
			tree.refresh()
			assertThat(tree.loading.value).isEmpty()

			val app = tree.node("app")
			val opening = launch(UnconfinedTestDispatcher(testScheduler)) { tree.toggle(app) }
			assertThat(tree.loading.value).containsExactly(app.id)
			opening.join()

			assertThat(tree.loading.value).isEmpty()
			assertThat(tree.lines).contains("    src")
		}

	@Test
	fun `a directory is read again when something in it changed, and only then`() {
		val directory = File(project, "app").apply { setLastModified(1_000_000_000_000) }
		val contents = DirectoryContents.of(directory)
		assertThat(DirectoryContents.of(directory)).isSameInstanceAs(contents)

		File(directory, "new.txt").writeText("")
		assertThat(DirectoryContents.of(directory).files.map { it.name }).contains("new.txt")
		// It was just changed, and the next change can have the same time
		assertThat(DirectoryContents.of(directory)).isNotSameInstanceAs(DirectoryContents.of(directory))
	}

	@Test
	fun `reading the same files again is no news`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()
			val rows = tree.rows.value
			tree.refresh()
			assertThat(tree.rows.value).isSameInstanceAs(rows)
		}

	@Test
	fun `no two rows are for the same node`() =
		runTest {
			write("src/main/assets/a")
			write("app/app/build.gradle")
			write("app/app/src/main/assets/b")
			write("app/src/main/kotlin/com/example/app/ui/Theme.kt")
			write("app/src/main/assets/images (debug)/1")
			write("app/src/debug/assets/images/2")
			write("app/src/main/res/drawable-night/icon.xml")
			write("app/src/night/res/drawable/icon.xml")
			project = project.let { old -> File(old.parentFile, "app").also { old.renameTo(it) } }
			for (view in FileTreeView.entries) {
				val tree = tree(view)
				tree.refresh()
				while (true) tree.toggle((tree.rows.value!!.firstOrNull { it.node.isExpandable && !it.isExpanded } ?: break).node)
				assertThat(tree.rows.value!!.map { it.node.id }).containsNoDuplicates()
				assertThat(tree.rows.value!!.map { it.node.name }).containsAtLeast("1", "2", "a", "b")
			}
		}

	@Test
	fun `a package stays open when another one comes beside it`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.reveal(File(project, "core/data/src/main/java/com/example/data/Repo.java"))
			write("core/data/src/main/java/com/example/other/Other.java")
			tree.refresh()
			assertThat(tree.lines).containsAtLeast("    com.example", "      data", "        Repo.java", "      other").inOrder()

			File(project, "core/data/src/main/java/com/example/other").deleteRecursively()
			tree.refresh()
			assertThat(tree.lines).containsAtLeast("    com.example.data", "      Repo.java").inOrder()
			tree.toggle(tree.node("com.example.data"))
			assertThat(tree.lines).doesNotContain("      Repo.java")
		}

	@Test
	fun `what is open in a closed directory is read again with it`() =
		runTest {
			val tree = tree(FileTreeView.PROJECT)
			tree.refresh()
			tree.reveal(File(project, "app/src/main/AndroidManifest.xml"))
			val app = tree.node("app")
			tree.toggle(app)
			write("app/src/main/new.txt")
			tree.toggle(app)
			assertThat(tree.lines).contains("        new.txt")
		}

	@Test
	fun `the tree is loading until the last call that reads it is over`() =
		runTest {
			val waiting = ArrayDeque<Runnable>()
			val steps =
				object : CoroutineDispatcher() {
					override fun dispatch(
						context: CoroutineContext,
						block: Runnable,
					) {
						waiting += block
					}
				}
			val tree = FileTree(project, FileTreeView.PROJECT, dispatcher = steps)
			val calls = listOf(FileTreeView.ANDROID, FileTreeView.PROJECT).map { launch(Dispatchers.Unconfined) { tree.show(it) } }
			while (calls.none { it.isCompleted }) waiting.removeFirst().run()
			val whenOneWasOver = tree.loading.value
			assertThat(calls.all { it.isCompleted }).isFalse()
			while (waiting.isNotEmpty()) waiting.removeFirst().run()
			assertThat(whenOneWasOver).containsExactly(FileTree.WHOLE)
			assertThat(tree.loading.value).isEmpty()
		}

	@Test
	fun `a directory that could not be read is not taken for an empty one`() {
		val directory = File(project, "later")
		assertThat(DirectoryContents.of(directory).files).isEmpty()
		val unreadable =
			object : File(File(project, "app").path) {
				override fun list(): Array<String>? = null
			}
		unreadable.setLastModified(1_000_000_000_000)
		assertThat(DirectoryContents.of(unreadable).files).isEmpty()
		assertThat(DirectoryContents.of(File(project, "app")).files).isNotEmpty()
	}

	@Test
	fun `a node tells whether its file is all of it`() =
		runTest {
			val tree = tree(FileTreeView.ANDROID)
			tree.refresh()
			assertThat(tree.node("app").isWhole).isTrue()
			assertThat(tree.node("kotlin+java").isWhole).isFalse()
			tree.reveal(File(project, "app/src/main/res/values/strings.xml"))
			assertThat(tree.node("values").isWhole).isFalse()
			tree.reveal(File(project, "core/data/src/main/java/com/example/data/Repo.java"))
			assertThat(tree.node("com.example.data").isWhole).isTrue()
		}
}
