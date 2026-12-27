package dev.mutwakil.androidide.templates.impl.zip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AitTemplateTest {
	@get:Rule
	val temp = TemporaryFolder()

	private val meta =
		"""{"name":"Demo","parameters":{"optional":{"language":{"identifier":"LANGUAGE"}},
		"user":{"checkbox":[{"label":"Docs","identifier":"DOCS"}]}}}"""

	private fun archive(vararg entries: Pair<String, String>): File {
		val file = temp.newFile("demo.ait")
		ZipOutputStream(file.outputStream()).use { zip ->
			val all =
				listOf(
					"templates.json" to """{"templates":[{"path":"demo"}]}""",
					"demo/template/template.json" to meta,
				) + entries
			for ((name, content) in all) {
				zip.putNextEntry(ZipEntry(name))
				zip.write(content.toByteArray())
				zip.closeEntry()
			}
		}
		return file
	}

	private fun config(docs: Boolean) =
		AitProjectConfig("My App", File(temp.root, "out"), "com.example.app", "kotlin", 26, mapOf("DOCS" to docs))

	@Test
	fun rendersPathsVariablesLanguageAndFlags() {
		val file =
			archive(
				"demo/src/PACKAGE_NAME/CLASS_NAME.kt.peb" to "package \${{ PACKAGE_NAME }} // \${{ MIN_SDK }}",
				"demo/src/PACKAGE_NAME/CLASS_NAME.java.peb" to "java",
				"demo/DOCS/readme.txt" to "raw \${{ APP_NAME }}",
			)
		val template = AitTemplateReader.read(file).single()

		AitTemplateRenderer().render(template, config(docs = true))

		val out = File(temp.root, "out")
		assertEquals("Demo", template.name)
		assertEquals("package com.example.app // 26", File(out, "src/com/example/app/MyApp.kt").readText())
		assertFalse(File(out, "src/com/example/app/MyApp.java").exists())
		assertEquals("raw \${{ APP_NAME }}", File(out, "readme.txt").readText())
		assertFalse(File(out, "template").exists())
	}

	@Test
	fun uncheckedFlagSkipsItsDirectory() {
		val file = archive("demo/DOCS/readme.txt" to "x", "demo/a.txt" to "a")

		AitTemplateRenderer().render(AitTemplateReader.read(file).single(), config(docs = false))

		assertFalse(File(temp.root, "out/readme.txt").exists())
		assertEquals("a", File(temp.root, "out/a.txt").readText())
	}

	@Test
	fun entryEscapingTheProjectFailsAndLeavesNothing() {
		val file = archive("demo/a.txt" to "a", "demo/../../evil.txt" to "evil")
		val template = AitTemplateReader.read(file).single()

		assertThrows(IllegalArgumentException::class.java) {
			AitTemplateRenderer().render(template, config(docs = true))
		}

		assertFalse(File(temp.root, "out").exists())
		assertFalse(File(temp.root, "evil.txt").exists())
	}
}
