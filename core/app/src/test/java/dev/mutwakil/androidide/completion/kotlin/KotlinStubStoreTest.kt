package dev.mutwakil.androidide.completion.kotlin

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.projects.models.ArtifactScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class KotlinStubStoreTest {
	@get:Rule
	val folder = TemporaryFolder()

	private lateinit var module: File
	private lateinit var store: KotlinStubStore

	@Before
	fun setup() {
		module = folder.newFolder("app")
		store = open()
	}

	private fun open(version: Int = 1) = KotlinStubStore(module, ::stubDir, version)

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

			val change = store.put(main, "a/One.java" to "1")

			assertThat(change).isEqualTo(StubChange(changed = true))
			assertThat(stub("a/One.java").readText()).isEqualTo("1")
			assertThat(stub("a/Two.java").exists()).isFalse()
		}

	@Test
	fun `writing the same stubs again reports no change`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			assertThat(store.put(main, "One.java" to "1")!!.changed).isTrue()
			main.writeText("only a body changed")
			assertThat(store.put(main, "One.java" to "1")!!.changed).isFalse()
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

			assertThat(store.remove(a)).isEqualTo(StubChange(changed = false, regenerate = listOf(b)))
			assertThat(stub("Facade.java").exists()).isTrue()
			assertThat(store.remove(b).changed).isTrue()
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

			assertThat(open().reconcile(mapOf(b to ArtifactScope.Main)).outdated).containsExactly(b)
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

			val result = open().reconcile(mapOf(kept to ArtifactScope.Main, changed to ArtifactScope.Main))

			assertThat(result).isEqualTo(StubReconciliation(changed = true, outdated = listOf(changed)))
			assertThat(stubDir(ArtifactScope.Main).list()).asList().containsExactly("Kept.java")
		}

	@Test
	fun `reconcile finds sources that never had stubs and leaves current ones alone`() =
		runBlocking<Unit> {
			val known = source("Known.kt")
			val new = source("New.kt")
			store.put(known, "Known.java" to "")

			val result = open().reconcile(mapOf(known to ArtifactScope.Main, new to ArtifactScope.Main))

			assertThat(result).isEqualTo(StubReconciliation(changed = false, outdated = listOf(new)))
		}

	@Test
	fun `an interrupted update is cleaned up and generated again`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			// What a crash between writing the stubs and the record leaves.
			records().single().delete()
			stub(".stub1.tmp").writeText("half")

			val result = open().reconcile(mapOf(main to ArtifactScope.Main))

			assertThat(result).isEqualTo(StubReconciliation(changed = true, outdated = listOf(main)))
			assertThat(stubDir(ArtifactScope.Main).list()).isEmpty()
		}

	@Test
	fun `records of another generator version are outdated`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			assertThat(open(version = 2).isCurrent(main, ArtifactScope.Main)).isFalse()
			assertThat(open(version = 2).reconcile(mapOf(main to ArtifactScope.Main)).outdated).containsExactly(main)
		}

	@Test
	fun `a source with unresolved types keeps its stubs but stays outdated`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.update(main, ArtifactScope.Main, generated(main, "One.java" to "1", unresolved = true))

			assertThat(store.isCurrent(main, ArtifactScope.Main)).isFalse()
			val result = store.reconcile(mapOf(main to ArtifactScope.Main))
			assertThat(result).isEqualTo(StubReconciliation(changed = false, outdated = listOf(main)))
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
			open().reconcile(emptyMap())

			assertThat(victim.readText()).isEqualTo("keep")
		}

	@Test
	fun `unreadable records are discarded`() =
		runBlocking<Unit> {
			val main = source("Main.kt")
			store.put(main, "One.java" to "1")
			for (text in listOf("{", "{}", "null", "[]")) {
				records().firstOrNull()?.writeText(text) ?: File(recordsDir(), "x.json").writeText(text)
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

	private fun recordsDir() = File(module, ".idea/completion/metadata/kotlin")

	private fun records() = recordsDir().listFiles().orEmpty().toList()
}
