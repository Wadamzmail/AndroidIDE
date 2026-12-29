package dev.mutwakil.androidide.completion.kotlin

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSaveEvent
import dev.mutwakil.androidide.eventbus.events.file.FileDeletionEvent
import dev.mutwakil.androidide.eventbus.events.file.FileRenameEvent
import dev.mutwakil.androidide.lsp.kotlin.stubs.KotlinJavaStubResult
import dev.mutwakil.androidide.projects.api.ModuleProject
import dev.mutwakil.androidide.projects.api.Workspace
import dev.mutwakil.androidide.projects.models.ArtifactScope
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.Collections

class KotlinStubCoordinatorTest {
	@get:Rule
	val folder = TemporaryFolder()

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val projectUpdates = MutableSharedFlow<Unit>(replay = 1)
	private val indexed = MutableStateFlow(true)
	private val notifications = Channel<Set<ModuleProject>>(Channel.UNLIMITED)
	private val generated = Collections.synchronizedList(ArrayList<String>())

	private lateinit var app: ModuleProject
	private lateinit var lib: ModuleProject
	private lateinit var coordinator: KotlinStubCoordinator

	@Before
	fun setup() {
		app = module("app")
		lib = module("lib")
		val workspace = mockk<Workspace>()
		every { workspace.subProjects } returns listOf(app, lib)
		every { workspace.findModuleForFile(any<File>(), any()) } answers {
			listOf(app, lib).firstOrNull { firstArg<File>().startsWith(File(it.projectDirPath)) }
		}
		coordinator = KotlinStubCoordinator(scope, 1, { workspace }, projectUpdates, { indexed.first { it } }, ::generate) { notifications.trySend(it) }
	}

	@After
	fun tearDown() = scope.cancel()

	private fun module(name: String): ModuleProject {
		val dir = folder.newFolder(name)
		return mockk {
			every { projectDirPath } returns dir.path
			every { path } returns ":$name"
			every { getArtifactScopes() } returns listOf(ArtifactScope.Main, ArtifactScope.UNIT_TEST)
			every { getSourceDirectories(ArtifactScope.Main) } returns setOf(File(dir, "src/main"))
			every { getSourceDirectories(ArtifactScope.UNIT_TEST) } returns setOf(File(dir, "src/test"))
			every { getJavaStubsSourceDir(any()) } answers {
				File(dir, ".idea/completion/kotlin-stubs" + if (firstArg<ArtifactScope>() == ArtifactScope.Main) "" else "-unitTest")
			}
		}
	}

	/** One stub per file, named after it and holding its text. */
	private fun generate(file: File): KotlinJavaStubResult {
		generated += file.name
		val bytes = file.readBytes()
		val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
		return KotlinJavaStubResult.Generated(hash, mapOf("${file.nameWithoutExtension}.java" to String(bytes)), false)
	}

	private fun ModuleProject.source(
		path: String,
		text: String = path,
	) = File(projectDirPath, "src/$path").apply {
		parentFile!!.mkdirs()
		writeText(text)
	}

	private fun ModuleProject.stubs(scope: ArtifactScope = ArtifactScope.Main) = getJavaStubsSourceDir(scope).list().orEmpty().toSet()

	/** Null while the coordinator replaces the file, which can be between any check and the read. */
	private fun File.textOrNull(): String? =
		try {
			readText()
		} catch (e: FileNotFoundException) {
			null
		}

	private suspend fun awaitNotification() = withTimeout(10_000) { notifications.receive() }

	private fun saved(file: File) = coordinator.onDocumentSaved(DocumentSaveEvent(file.toPath()))

	@Test
	fun `opening a project generates what is missing and only that`() =
		runBlocking<Unit> {
			app.source("main/A.kt")
			app.source("test/ATest.kt")
			lib.source("main/B.kt")
			projectUpdates.emit(Unit)
			val notified = HashSet(awaitNotification())
			while (notified.size < 2) notified += awaitNotification()

			assertThat(app.stubs()).containsExactly("A.java")
			assertThat(app.stubs(ArtifactScope.UNIT_TEST)).containsExactly("ATest.java")
			assertThat(lib.stubs()).containsExactly("B.java")

			generated.clear()
			lib.source("main/B.kt", "changed")
			projectUpdates.emit(Unit)
			awaitNotification()
			while (File(lib.getJavaStubsSourceDir(ArtifactScope.Main), "B.java").textOrNull() != "changed") delay(5)
			assertThat(generated).containsExactly("B.kt")
		}

	@Test
	fun `nothing is generated or deleted before the project is indexed`() =
		runBlocking<Unit> {
			val a = app.source("main/A.kt")
			saved(a)
			awaitNotification()
			generated.clear()

			indexed.value = false
			app.source("main/A.kt", "changed")
			projectUpdates.emit(Unit)
			saved(app.source("main/B.kt"))
			delay(200)
			assertThat(generated).isEmpty()
			assertThat(app.stubs()).containsExactly("A.java")

			indexed.value = true
			val stub = File(app.getJavaStubsSourceDir(ArtifactScope.Main), "A.java")
			withTimeout(10_000) {
				while ("B.java" !in app.stubs() || stub.textOrNull() != "changed") delay(5)
			}
			// A set: the save and the reconcile both ask for B.kt, which is generated twice if they overlap.
			assertThat(generated.toSet()).containsExactly("A.kt", "B.kt")
		}

	@Test
	fun `a save-all across modules is one batch with one notification`() =
		runBlocking<Unit> {
			val a = app.source("main/A.kt")
			val b = lib.source("main/B.kt")
			coordinator.saveBatch { onSaved ->
				onSaved(a)
				saved(a)
				delay(100)
				assertThat(generated).isEmpty()
				onSaved(b)
			}
			assertThat(awaitNotification()).containsExactly(app, lib)
			assertThat(generated).containsExactly("A.kt", "B.kt")
			assertThat(notifications.tryReceive().isSuccess).isFalse()
		}

	@Test
	fun `a failed save-all still queues what was saved`() =
		runBlocking<Unit> {
			val a = app.source("main/A.kt")
			runCatching {
				coordinator.saveBatch<Unit> { onSaved ->
					onSaved(a)
					error("disk full")
				}
			}
			awaitNotification()
			assertThat(app.stubs()).containsExactly("A.java")
		}

	@Test
	fun `saving without a visible change does not disturb Java`() =
		runBlocking<Unit> {
			val a = app.source("main/A.kt")
			saved(a)
			awaitNotification()
			saved(a)
			delay(200)
			assertThat(generated).containsExactly("A.kt")
			assertThat(notifications.tryReceive().isSuccess).isFalse()
		}

	@Test
	fun `deleting a directory deletes the stubs of its sources`() =
		runBlocking<Unit> {
			val a = app.source("main/pkg/A.kt")
			val b = app.source("main/B.kt")
			coordinator.saveBatch { onSaved -> listOf(a, b).forEach(onSaved) }
			awaitNotification()

			a.parentFile!!.deleteRecursively()
			coordinator.onFileDeleted(FileDeletionEvent(a.parentFile!!))
			awaitNotification()
			assertThat(app.stubs()).containsExactly("B.java")
		}

	@Test
	fun `renaming a file moves its stub`() =
		runBlocking<Unit> {
			val old = app.source("main/Old.kt")
			saved(old)
			awaitNotification()
			val new = File(old.parentFile, "New.kt")
			old.renameTo(new)
			coordinator.onFileRenamed(FileRenameEvent(old, new))
			awaitNotification()
			assertThat(app.stubs()).containsExactly("New.java")
		}

	@Test
	fun `a file outside every source directory gets no stub`() =
		runBlocking<Unit> {
			saved(app.source("release/Other.kt"))
			saved(app.source("main/A.java"))
			delay(200)
			assertThat(generated).isEmpty()
		}
}
