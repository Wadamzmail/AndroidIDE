package dev.mutwakil.androidide.completion.kotlin

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.projects.models.ArtifactScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch

class KotlinStubStoreTest {
	@get:Rule
	val folder = TemporaryFolder()

	private lateinit var module: File
	private lateinit var store: KotlinStubStore
	private var changes = 0

	@Before
	fun setup() {
		module = folder.newFolder("app")
		store = open()
	}

	private fun open(version: Int = 1) = KotlinStubStore(module, ::stubDir, version) { changes++ }

	/** Whether [block] changed any stub file. */
	private suspend fun changes(block: suspend () -> Unit): Boolean {
		val before = changes
		block()
		return changes > before
	}

	private suspend fun KotlinStubStore.reconcile(vararg sources: File) = reconcile { sources.associateWith { ArtifactScope.Main } }

	private fun stubDir(scope: ArtifactScope): File {
		val suffix = if (scope.moduleSuffix.isEmpty()) "" else "-${scope.moduleSuffix}"
		return File(module, ".idea/completion/kotlin-stubs$suffix")
	}

	private fun stub(
		path: String,
		scope: ArtifactScope = ArtifactScope.Main,
	) = File(stubDir(scope), path)

	private fun source(
		name: String,
		text: String = name,
	) = File(module, "src/main/kotlin/$name").apply {
		parentFile!!.mkdirs()
		writeText(text)
	}

	private fun generated(
		source: File,
		vararg stubs: Pair<String, String>,
		unresolved: Boolean = false,
	): GeneratedStubs {
		val hash = MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString("") { "%02x".format(it) }
		return GeneratedStubs(hash, stubs.toMap(), unresolved)
	}

	private suspend fun KotlinStubStore.put(
		source: File,
		vararg stubs: Pair<String, String>,
	) = update(source, ArtifactScope.Main, generated(source, *stubs))

	@Test
	fun `a class removed from a source loses its stub`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "a/One.java" to "1", "a/Two.java" to "2")
			main.writeText("changed")

			assertThat(changes { store.put(main, "a/One.java" to "1") }).isTrue()

			assertThat(stub("a/One.java").readText()).isEqualTo("1")
			assertThat(stub("a/Two.java").exists()).isFalse()
		}

	@Test
	fun `writing the same stubs again reports no change`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			assertThat(changes { store.put(main, "One.java" to "1") }).isTrue()
			main.writeText("only a body changed")
			assertThat(changes { store.put(main, "One.java" to "1") }).isFalse()
			assertThat(store.isCurrent(main, ArtifactScope.Main)).isTrue()
		}

	@Test
	fun `stubs of text that is no longer saved are rejected`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			val stale = generated(main, "One.java" to "stale")
			main.writeText("newer")

			assertThat(store.update(main, ArtifactScope.Main, stale)).isNull()
			assertThat(stub("One.java").readText()).isEqualTo("1")
		}

	@Test
	fun `a stub shared by two sources outlives one of them, and the other is generated again`() =
		runBlocking<Unit> {
			val a = source("A.kt")
			val b = source("B.kt")
			store.put(a, "Facade.java" to "ab")
			store.put(b, "Facade.java" to "ab")

			assertThat(changes { assertThat(store.remove(a)).containsExactly(b) }).isFalse()
			assertThat(stub("Facade.java").exists()).isTrue()
			assertThat(store.isCurrent(b, ArtifactScope.Main)).isFalse()
			assertThat(changes { store.remove(b) }).isTrue()
			assertThat(stub("Facade.java").exists()).isFalse()
		}

	@Test
	fun `a shared stub is regenerated when its other source went away while the project was closed`() =
		runBlocking<Unit> {
			val a = source("A.kt")
			val b = source("B.kt")
			store.put(a, "Facade.java" to "ab")
			store.put(b, "Facade.java" to "ab")
			a.delete()

			val reopened = open()
			assertThat(reopened.reconcile(b)).containsExactly(b)
			assertThat(reopened.isCurrent(b, ArtifactScope.Main)).isFalse()
		}

	@Test
	fun `reconcile deletes the stubs of deleted and changed sources`() =
		runBlocking<Unit> {
			val kept = source("Kept.kt")
			val changed = source("Changed.kt")
			val deleted = source("Deleted.kt")
			store.put(kept, "Kept.java" to "")
			store.put(changed, "Changed.java" to "")
			store.put(deleted, "Deleted.java" to "")
			changed.writeText("pulled from git")
			deleted.delete()

			assertThat(changes { assertThat(open().reconcile(kept, changed)).containsExactly(changed) }).isTrue()

			assertThat(stubDir(ArtifactScope.Main).list()).asList().containsExactly("Kept.java")
		}

	@Test
	fun `reconcile finds sources that never had stubs and leaves current ones alone`() =
		runBlocking<Unit> {
			val known = source("Known.kt")
			val new = source("New.kt")
			store.put(known, "Known.java" to "")

			assertThat(changes { assertThat(open().reconcile(known, new)).containsExactly(new) }).isFalse()
		}

	@Test
	fun `an interrupted update is cleaned up and generated again`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			// What a crash between writing the stubs and the record leaves.
			records().single().delete()
			stub(".stub1.tmp").writeText("half")

			assertThat(changes { assertThat(open().reconcile(main)).containsExactly(main) }).isTrue()
			assertThat(stubDir(ArtifactScope.Main).list()).isEmpty()
		}

	@Test
	fun `records of another generator version are outdated`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			assertThat(open(version = 2).isCurrent(main, ArtifactScope.Main)).isFalse()
			assertThat(open(version = 2).reconcile(main)).containsExactly(main)
		}

	@Test
	fun `a source with unresolved types keeps its stubs but stays outdated`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.update(main, ArtifactScope.Main, generated(main, "One.java" to "1", unresolved = true))

			assertThat(store.isCurrent(main, ArtifactScope.Main)).isFalse()
			assertThat(changes { assertThat(store.reconcile(main)).containsExactly(main) }).isFalse()
			assertThat(stub("One.java").exists()).isTrue()
		}

	@Test
	fun `test stubs stay out of the main directory`() =
		runBlocking<Unit> {
			val test = source("Test.kt")
			store.update(test, ArtifactScope.UNIT_TEST, generated(test, "Test.java" to ""))
			assertThat(stub("Test.java", ArtifactScope.UNIT_TEST).exists()).isTrue()
			assertThat(stub("Test.java").exists()).isFalse()
		}

	@Test
	fun `no path can escape the stub directory`() {
		val main = source("Main.kt")
		for (path in listOf("../Out.java", "a/../../Out.java", "/tmp/Out.java", "One.txt", "")) {
			assertThrows(IllegalArgumentException::class.java) { runBlocking { store.put(main, path to "") } }
		}
	}

	@Test
	fun `an edited record cannot delete files outside the stub directory`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			val victim = File(module, "Victim.java").apply { writeText("keep") }
			store.put(main, "One.java" to "1")
			val record = records().single()
			record.writeText(record.readText().replace("One.java", "../../../Victim.java"))

			open().remove(main)
			open().reconcile()

			assertThat(victim.readText()).isEqualTo("keep")
		}

	@Test
	fun `a recorded scope cannot move the stub directory`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			for (scope in listOf("host:x/../../../..", "host:x/y")) {
				store.put(main, "Victim.java" to "1")
				val record = records().single()
				val text = record.readText()
				record.writeText(text.replace("\"main\"", "\"$scope\""))
				assertThat(record.readText()).isNotEqualTo(text)
				val outside = File(module, ".idea/completion/kotlin-stubs-$scope/Victim.java".replace("host:", "")).canonicalFile
				outside.parentFile!!.mkdirs()
				outside.writeText("keep")

				open().remove(main)

				assertThat(outside.readText()).isEqualTo("keep")
				store = open()
			}
		}

	@Test
	fun `no link leads a cleanup out of the completion directory`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			for (link in listOf("kotlin-stubs/linked", "kotlin-stubs-linked", "metadata/kotlin", "metadata", "")) {
				val outside = folder.newFolder()
				val victims = listOf("Victim.java", "kotlin/Victim.java", "kotlin-stubs/Victim.java").map { File(outside, it) }
				victims.forEach { it.apply { parentFile!!.mkdirs() }.writeText("keep") }
				val completion = File(module, ".idea/completion").apply { deleteRecursively() }
				val path = if (link.isEmpty()) completion else File(completion, link)
				path.parentFile!!.mkdirs()
				Files.createSymbolicLink(path.toPath(), outside.toPath())

				assertThat(open().reconcile(main)).containsExactly(main)

				assertThat(Files.isSymbolicLink(path.toPath())).isFalse()
				victims.forEach { assertThat(it.exists()).isTrue() }
			}
		}

	@Test
	fun `a source whose stub file is gone is outdated`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			val nothing = source("Nothing.kt")
			store.put(main, "One.java" to "1")
			store.put(nothing)
			stubDir(ArtifactScope.Main).deleteRecursively()

			assertThat(store.isCurrent(main, ArtifactScope.Main)).isFalse()
			assertThat(store.isCurrent(nothing, ArtifactScope.Main)).isTrue()
			assertThat(open().reconcile(main, nothing)).containsExactly(main)
		}

	@Test
	fun `a shared stub is regenerated after a crash that followed the removal of its other source`() =
		runBlocking<Unit> {
			val a = source("A.kt")
			val b = source("B.kt")
			store.put(a, "Facade.java" to "ab")
			store.put(b, "Facade.java" to "ab")
			store.remove(a)
			assertThat(open().reconcile(b)).containsExactly(b)

			store = open()
			store.put(a, "Facade.java" to "ab")
			store.put(b, "Facade.java" to "ab")
			a.writeText("left the facade")
			store.put(a, "A.java" to "a")
			assertThat(open().reconcile(a, b)).containsExactly(b)
		}

	@Test
	fun `files changed before a failure are reported`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			// A file where a directory is needed fails the second stub.
			stub("a").apply { parentFile!!.mkdirs() }.writeText("")
			assertThat(
				changes {
					assertThrows(IOException::class.java) { runBlocking { store.put(main, "One.java" to "1", "a/Two.java" to "2") } }
				},
			).isTrue()
		}

	@Test
	fun `a source created during a reconciliation keeps its stubs`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			lateinit var update: Job
			store.reconcile {
				update = launch(Dispatchers.IO) { store.put(main, "One.java" to "1") }
				Thread.sleep(200)
				assertThat(stub("One.java").exists()).isFalse()
				emptyMap()
			}
			update.join()
			assertThat(stub("One.java").exists()).isTrue()
			assertThat(store.isCurrent(main, ArtifactScope.Main)).isTrue()
		}

	@Test
	fun `a reopened project waits for the old store, which then writes nothing more`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			val old = CoroutineScope(Dispatchers.IO)
			val isWriting = CompletableDeferred<Unit>()
			val mayFinish = CountDownLatch(1)
			val writer =
				KotlinStubStore(module, ::stubDir, 1) {
					isWriting.complete(Unit)
					mayFinish.await()
				}
			val running = old.launch { writer.put(main, "One.java" to "1") }
			isWriting.await()
			val waiting = old.launch { writer.put(main, "Late.java" to "late") }
			old.cancel()

			val reopened = async(Dispatchers.IO) { open().isCurrent(main, ArtifactScope.Main) }
			delay(200)
			assertThat(reopened.isCompleted).isFalse()
			mayFinish.countDown()

			assertThat(reopened.await()).isTrue()
			joinAll(running, waiting)
			assertThat(stub("Late.java").exists()).isFalse()
		}

	@Test
	fun `unreadable records are discarded`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			File(recordsDir(), "directory").mkdir()
			for (text in listOf("{", "{}", "null", "[]")) {
				records().firstOrNull(File::isFile)?.writeText(text) ?: File(recordsDir(), "x.json").writeText(text)
				assertThat(open().isCurrent(main, ArtifactScope.Main)).isFalse()
			}
		}

	@Test
	fun `a deleted directory's sources are still known`() =
		runBlocking<Unit> {
			val inside = source("pkg/In.kt")
			val sibling = source("pkg2/Out.kt")
			store.put(inside, "In.java" to "")
			store.put(sibling, "Out.java" to "")
			inside.parentFile!!.deleteRecursively()

			assertThat(open().sourcesUnder(inside.parentFile!!)).containsExactly(inside)
		}

	@Test
	fun `the completion directory ignores itself`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			assertThat(File(module, ".idea/completion/.gitignore").readText()).isEqualTo("*\n")
		}

	@Test
	fun `a stub leads to every source it was made from`() =
		runBlocking<Unit> {
			val one = source("One.kt")
			val two = source("Two.kt")
			store.put(one, "p/One.java" to "1", "p/Facade.java" to "f")
			store.put(two, "p/Facade.java" to "f")

			assertThat(store.sourcesOf(stub("p/One.java"))).containsExactly(one)
			assertThat(store.sourcesOf(stub("p/Facade.java"))).containsExactly(one, two)
			assertThat(store.sourcesOf(stub("p/Unknown.java"))).isEmpty()
		}

	private fun recordsDir() = File(module, ".idea/completion/metadata/kotlin")

	private fun records() = recordsDir().listFiles().orEmpty().toList()
}
