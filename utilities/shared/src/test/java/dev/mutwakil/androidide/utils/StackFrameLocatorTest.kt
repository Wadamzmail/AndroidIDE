package dev.mutwakil.androidide.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StackFrameLocatorTest {
	@get:Rule
	val temporaryFolder = TemporaryFolder()

	@Test
	fun `parses Kotlin stack frames inside prefixed logs and highlights the source token`() {
		val line = "12-07 E/App:   at demo.Outer\$Inner.resume(Worker-Impl.kt:23) [main]"
		assertEquals(StackFrame("demo.Outer\$Inner", "Worker-Impl.kt", 23), StackFrameLocator.parse(line))
		assertEquals("Worker-Impl.kt:23", line.substring(requireNotNull(StackFrameLocator.sourceLocationRange(line))))
	}

	@Test
	fun `accepts a Java constructor at the first line`() {
		assertEquals(StackFrame("Main", "Main.java", 1), StackFrameLocator.parse("at Main.<init>(Main.java:1)"))
	}

	@Test
	fun `rejects frames without a usable source line`() {
		listOf(
			"ordinary log message (Main.java:10)",
			"at Main.run(Unknown Source)",
			"at Main.run(Native Method)",
			"at Main.run(Main.java:0)",
			"at Main.run(Main.java:-1)",
			"at Main.run(Main.java:2147483648)",
		).forEach { line -> assertNull(line, StackFrameLocator.parse(line)) }
		assertNull(StackFrameLocator.sourceLocationRange("at Main.run(Unknown Source)"))
	}

	@Test
	fun `resolves the recorded filename in package order and skips directories`() {
		val first = temporaryFolder.newFolder("first")
		val second = temporaryFolder.newFolder("second")
		val third = temporaryFolder.newFolder("third")
		first.resolve("demo/work/Worker.kt").mkdirs()
		val expected = second.resolve("demo/work/Worker.kt").apply {
			parentFile.mkdirs()
			writeText("package demo.work")
		}
		third.resolve("demo/work/Worker.kt").apply {
			parentFile.mkdirs()
			writeText("package demo.work")
		}

		val frame = StackFrame("demo.work.WorkerKt\$generated", "Worker.kt", 7)
		assertEquals(expected, StackFrameLocator.locate(frame, listOf(first, second, third)))
		assertNull(StackFrameLocator.locate(frame, listOf(first)))
	}

	@Test
	fun `looks directly in source roots for the default package`() {
		val root = temporaryFolder.newFolder("src")
		val source = root.resolve("Main.java").apply { writeText("class Main {}") }
		val frame = StackFrame("Main", "Main.java", 1)

		assertEquals(source, StackFrameLocator.locate(frame, listOf(root)))
		assertNull(StackFrameLocator.locate(frame, emptyList()))
	}
}
