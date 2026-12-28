package dev.mutwakil.androidide.lsp.kotlin.stubs

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.eventbus.events.editor.ChangeType
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.projects.FileManager
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Checks stubs the way javac uses them: Java code that calls the Kotlin declarations must compile
 * against the stubs, and code Kotlin's own compiler would reject must not.
 */
internal class KotlinJavaStubGeneratorTest : KtLspTest() {
	override val enableParserEventSystem = true

	@get:Rule
	val folder = TemporaryFolder()

	private fun path(name: String): Path = env.sourceRoots.first().resolve(name)

	private fun result(name: String) = runBlocking { KotlinJavaStubGenerator.generate(env, path(name)) }

	private fun generate(
		kotlin: String,
		name: String = "Source.kt",
	): KotlinJavaStubResult.Generated {
		createSourceFile(name, kotlin.trimIndent())
		return result(name) as KotlinJavaStubResult.Generated
	}

	/** The errors javac reports for [stubs] and a class `Use` in their package holding [java]. */
	private fun compile(
		stubs: Map<String, String>,
		java: String = "",
	): List<String> {
		val dir = folder.newFolder()
		val sources = stubs + ("sample/Use.java" to "package sample;\nclass Use {\n${java.trimIndent()}\n}")
		val files = sources.map { (path, text) -> File(dir, path).apply { parentFile!!.mkdirs() }.also { it.writeText(text) } }
		val stdlib =
			File(
				Unit::class.java.protectionDomain.codeSource.location
					.toURI(),
			)
		val javac = File(System.getProperty("java.home"), "bin/javac").path
		val options = listOf("-proc:none", "-Xmaxerrs", "1000", "-classpath", stdlib.path, "-d", folder.newFolder().path)
		// android.jar has no javax.tools, so javac runs as a process.
		val process = ProcessBuilder(listOf(javac) + options + files.map(File::getPath)).redirectErrorStream(true).start()
		val output = process.inputStream.bufferedReader().readLines()
		process.waitFor()
		return output.filter { ": error: " in it || it.startsWith("error: ") }.map { it.substringAfterLast('/') }
	}

	private fun assertJavaCompiles(
		kotlin: String,
		java: String,
	) {
		val stubs = generate("package sample\n" + kotlin.trimIndent()).stubs
		assertWithMessage(stubs.values.joinToString("\n")).that(compile(stubs, java)).isEmpty()
	}

	private fun assertJavaRejects(
		kotlin: String,
		java: String,
	) {
		val stubs = generate("package sample\n" + kotlin.trimIndent()).stubs
		val errors = compile(stubs, java)
		assertWithMessage(stubs.values.joinToString("\n")).that(errors).isNotEmpty()
		assertThat(errors.filterNot { it.startsWith("Use.java") }).isEmpty()
	}

	@Test
	fun `top level declarations are static members of the file facade`() =
		assertJavaCompiles(
			"""
			const val MAX = 42
			var isReady = true
			val names: List<String> = emptyList()
			fun greet(name: String, times: Int?) = name
			fun String.shout(times: Int) = this
			""",
			"""
			static final int CASE = SourceKt.MAX;
			void use(int i) {
				switch (i) { case SourceKt.MAX: }
				SourceKt.setReady(!SourceKt.isReady());
				String first = SourceKt.getNames().get(0);
				Integer none = null;
				first = SourceKt.shout(SourceKt.greet("a", none), 2);
			}
			""",
		)

	@Test
	fun `jvm annotations shape the stub`() =
		assertJavaCompiles(
			"""
			object Tools {
				@JvmStatic fun run() {}
				@JvmField val LIMIT = 3
				@JvmName("renamed") fun original() {}
				@JvmOverloads fun open(path: String, mode: Int = 0, flag: Boolean = false) {}
				@Throws(java.io.IOException::class) fun read() {}
			}
			""",
			"""
			void use() {
				Tools.run();
				int limit = Tools.LIMIT;
				Tools.INSTANCE.renamed();
				Tools.INSTANCE.open("a");
				Tools.INSTANCE.open("a", 1);
				Tools.INSTANCE.open("a", 1, true);
				try { Tools.INSTANCE.read(); } catch (java.io.IOException e) { }
			}
			""",
		)

	@Test
	fun `a facade renamed with JvmName keeps only its new name`() {
		val stubs = generate("@file:JvmName(\"Tools\")\npackage sample\nfun run() {}").stubs
		assertThat(stubs.keys).containsExactly("sample/Tools.java")
	}

	@Test
	fun `data classes, companions and nested classes`() =
		assertJavaCompiles(
			"""
			data class User(val id: Int, var name: String?) {
				class Builder { fun build() = User(1, null) }
				inner class View { fun id() = id }
				companion object { const val TAG = "a\"\n\u0627"; @JvmStatic fun of() = User(1, null) }
			}
			""",
			"""
			void use() {
				User user = new User(1, "a");
				user.setName(User.TAG);
				int id = user.component1() + user.copy(2, "b").getId();
				User.Companion.of();
				User.of();
				new User.Builder().build();
				user.new View().id();
			}
			""",
		)

	@Test
	fun `enums can be switched on and have abstract members`() =
		assertJavaCompiles(
			"""
			enum class Color(val rgb: Int) : Runnable {
				RED(1) { override fun f() = 1 }, GREEN(2) { override fun f() = 2 };
				abstract fun f(): Int
				override fun run() {}
			}
			""",
			"""
			int use(Color c) {
				switch (c) { case RED: return Color.valueOf("GREEN").getRgb(); case GREEN: return Color.values().length; }
				return c.f();
			}
			""",
		)

	@Test
	fun `Java classes extend Kotlin ones and Kotlin classes extend Java ones`() =
		assertJavaCompiles(
			"""
			interface Shape<T : Comparable<T>> { val area: Double; fun draw(items: List<T>) {}; fun abs(x: T?): Int }
			abstract class Base(protected val p: Long, vararg names: String) { protected abstract fun hook() }
			open class Task(name: String) : Thread(name) { lateinit var late: String }
			class Impl(cause: Throwable) : RuntimeException("m", cause)
			sealed class Result<out T> { class Ok<T>(val value: T) : Result<T>(); object No : Result<Nothing>() }
			""",
			"""
			static class A extends Base implements Shape<String> {
				A() { super(1L, "a", "b"); }
				@Override protected void hook() { long l = getP(); }
				@Override public double getArea() { return 1; }
				@Override public int abs(String x) { return 0; }
			}
			void use() {
				new Task("t").start();
				String late = new Task("t").late;
				Result<String> ok = new Result.Ok<>("a");
				throw new Impl(null);
			}
			""",
		)

	@Test
	fun `functions, suspend functions, arrays and variance`() =
		assertJavaCompiles(
			"""
			fun interface Mapper { fun map(a: Int): String }
			fun each(block: (Int, String) -> Unit, mapper: Mapper) {}
			suspend fun load(ids: IntArray, all: Array<String>): List<Int> = emptyList()
			fun read(from: List<Number>, into: MutableList<in Int>) {}
			""",
			"""
			void use(kotlin.coroutines.Continuation<? super java.util.List<Integer>> k) {
				SourceKt.each((i, s) -> kotlin.Unit.INSTANCE, i -> "" + i);
				Object o = SourceKt.load(new int[0], new String[0], k);
				SourceKt.read(new java.util.ArrayList<Integer>(), new java.util.ArrayList<Number>());
			}
			""",
		)

	@Test
	fun `annotations keep which attributes are optional`() {
		val kotlin =
			"""
			enum class Level { LOW }
			annotation class Inner
			annotation class Info(
				val value: String, val n: Int = 3, val b: Byte = 1, val level: Level = Level.LOW,
				val type: kotlin.reflect.KClass<*> = Any::class, val all: IntArray = [1], val inner: Inner = Inner(),
			)
			"""
		assertJavaCompiles(kotlin, "@Info(\"a\") void ok() {}")
		assertThat(compile(generate("package sample\n" + kotlin.trimIndent()).stubs, "@Info void missing() {}")).hasSize(1)
	}

	@Test
	fun `annotation defaults are valid values of their type`() =
		assertJavaCompiles(
			"""
			enum class Level { `class`, LOW }
			annotation class Deep(val number: Int, val text: String = "")
			annotation class Inner(val required: String, val deep: Deep, val all: Array<Deep>, val level: Level)
			annotation class Info(
				val number: kotlin.reflect.KClass<out Number> = Int::class,
				val exact: kotlin.reflect.KClass<String> = String::class,
				val level: Level = Level.LOW,
				val inner: Inner = Inner("x", Deep(1), [], Level.LOW),
			)
			""",
			"@Info void ok() {}",
		)

	@Test
	fun `an enum constant Java cannot write does not cost the others`() =
		assertJavaCompiles("enum class E { `class`, OK, `with space` }", "E use() { return E.OK; }")

	@Test
	fun `overloads that differ only in array dimensions or nesting are both kept`() =
		assertJavaCompiles(
			"""
			class Box<T> { inner class A; inner class B }
			class Picker {
				constructor(xs: Array<List<String>>)
				constructor(xs: Array<Array<List<String>>>)
				fun pick(xs: Array<List<String>>) {}
				fun pick(xs: Array<Array<List<String>>>) {}
				fun nested(a: Box<String>.A) {}
				fun nested(b: Box<String>.B) {}
			}
			""",
			"""
			void use(java.util.List<String>[] one, java.util.List<String>[][] two, Box<String>.A a, Box<String>.B b) {
				new Picker(one).pick(one);
				new Picker(two).pick(two);
				new Picker(one).nested(a);
				new Picker(one).nested(b);
			}
			""",
		)

	@Test
	fun `a super call picks one of several constructors`() =
		assertJavaCompiles(
			"""
			open class Base {
				constructor(a: List<String>)
				constructor(a: Set<String>)
			}
			class Child : Base(emptyList<String>())
			open class Generic<T, U : Number> {
				constructor(a: T, b: Int)
				constructor(a: U, b: String)
			}
			class Bound : Generic<String, Long>("", 1)
			class Open<X : CharSequence>(x: X) : Generic<X, Long>(x, 1)
			open class Arrays {
				constructor(a: Array<String>)
				constructor(a: Array<List<Int>>)
			}
			class ArrayChild : Arrays(arrayOf(""))
			""",
			"void use() { new Child(); new Bound(); new ArrayChild(); }",
		)

	@Test
	fun `private members and constructors stay hidden`() {
		assertJavaRejects("class A { private fun f() {} }", "void use() { new A().f(); }")
		assertJavaRejects("class A private constructor()", "void use() { new A(); }")
		assertJavaRejects("object A", "void use() { new A(); }")
		assertJavaRejects("class A(val x: Int)", "void use() { new A(1).setX(2); }")
		assertJavaRejects("class A", "class B extends A {}")
		assertThat(generate("package sample\nprivate class Hidden").stubs).isEmpty()
	}

	@Test
	fun `names Java cannot write are left out`() =
		assertJavaCompiles(
			"""
			@JvmInline value class Id(val raw: Int)
			class A {
				fun byId(id: Id) {}
				internal fun secret() {}
				fun `class`() {}
				fun `with space`() {}
				fun ok(`int`: Int, b: Int) {}
			}
			""",
			"void use() { new A().ok(1, 2); }",
		)

	@Test
	fun `a type from another file resolves`() {
		createSourceFile("Other.kt", "package other\nclass Other")
		val result = generate("package sample\nimport other.Other\nfun make() = Other()")
		assertThat(result.stubs.values.single()).contains("other.Other make()")
		assertThat(result.hasUnresolvedTypes).isFalse()
	}

	@Test
	fun `an unresolved type is reported without losing the other members`() {
		val result = generate("package sample\nclass A { fun a(): List<Missing>? = null\n fun b() {} }")
		assertThat(result.hasUnresolvedTypes).isTrue()
		assertThat(result.stubs.values.single()).contains("void b()")
		assertThat(generate("package sample\nclass A<T> { fun a(t: T): List<T>? = null }", "B.kt").hasUnresolvedTypes).isFalse()
	}

	@Test
	fun `a multifile facade holds the members of every file`() {
		fun part(name: String) = "@file:JvmName(\"All\")\n@file:JvmMultifileClass\npackage sample\nfun $name() {}"
		createSourceFile("One.kt", part("one"))
		val stub = generate(part("two"), "Two.kt").stubs.getValue("sample/All.java")
		assertThat(stub).contains("one()")
		assertThat(stub).contains("two()")
	}

	@Test
	fun `a file in the default package and one with nothing for Java`() {
		assertThat(generate("class A").stubs.keys).containsExactly("A.java")
		val nothing = generate("package sample\ntypealias Name = String\nprivate fun f() {}", "Empty.kt")
		assertThat(nothing.stubs.keys.minus("sample/EmptyKt.java")).isEmpty()
	}

	@Test
	fun `an open file is generated from what was saved, not what is typed`() {
		createSourceFile("Open.kt", "package sample\nclass A { fun before() {} }")
		val path = path("Open.kt")
		FileManager.onDocumentOpen(DocumentOpenEvent(path, "package sample\nclass A { fun before() {} }", 1))
		try {
			assertThat((result("Open.kt") as KotlinJavaStubResult.Generated).stubs.values.single()).contains("before()")

			val edited = "package sample\nclass A { fun after(a: Int) {} }"
			FileManager.onDocumentContentChange(
				DocumentChangeEvent(path, edited, edited, 2, ChangeType.NEW_TEXT, 0, Range.NONE),
			)
			assertThat(result("Open.kt")).isInstanceOf(KotlinJavaStubResult.Unavailable::class.java)

			path.writeText(edited)
			val stub = (result("Open.kt") as KotlinJavaStubResult.Generated).stubs.values.single()
			assertThat(stub).contains("after(int a)")
			assertThat(stub).doesNotContain("before()")
		} finally {
			FileManager.onDocumentClose(DocumentCloseEvent(path))
		}
	}

	@Test
	fun `the facade of an open file is named after the file, not its path`() {
		val text = "package sample\nclass KotlinClass\nfun String.toFact() = \"\""
		createSourceFile("KotlinClass.kt", text)
		val path = path("KotlinClass.kt")
		FileManager.onDocumentOpen(DocumentOpenEvent(path, text, 1))
		try {
			val stubs = (result("KotlinClass.kt") as KotlinJavaStubResult.Generated).stubs
			assertThat(stubs.keys).containsExactly("sample/KotlinClass.java", "sample/KotlinClassKt.java")
			assertThat(compile(stubs, "String s = KotlinClassKt.toFact(\"\");")).isEmpty()
		} finally {
			FileManager.onDocumentClose(DocumentCloseEvent(path))
		}
	}

	@Test
	fun `a closed file changed outside the editor is reloaded`() {
		generate("package sample\nclass A { fun before() {} }", "Closed.kt")
		path("Closed.kt").writeText("package sample\nclass A { fun after() {} }\nclass B")
		val stubs = (result("Closed.kt") as KotlinJavaStubResult.Generated).stubs
		assertThat(stubs.keys).containsExactly("sample/A.java", "sample/B.java")
		assertThat(stubs.getValue("sample/A.java")).contains("after()")
		assertThat(stubs.getValue("sample/A.java")).doesNotContain("before()")
	}

	@Test
	fun `a closed file whose old PSI is in use is worth retrying`() {
		generate("package sample\nclass A { fun before() {} }", "Pinned.kt")
		val path = path("Pinned.kt")
		runBlocking {
			env.ktSymbolIndex.withLiveKtFileAsync(path) {
				path.writeText("package sample\nclass A { fun after() {} }")
				assertThat((result("Pinned.kt") as KotlinJavaStubResult.Unavailable).canRetry).isTrue()
			}
		}
		assertThat((result("Pinned.kt") as KotlinJavaStubResult.Generated).stubs.values.single()).contains("after()")
	}

	@Test
	fun `a deleted file is not worth retrying`() {
		assertThat((result("Gone.kt") as KotlinJavaStubResult.Unavailable).canRetry).isFalse()
	}
}
