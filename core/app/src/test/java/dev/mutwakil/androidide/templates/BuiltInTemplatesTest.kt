package dev.mutwakil.androidide.templates

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

class BuiltInTemplatesTest {
	private val templates = File("src/templates").listFiles { file -> File(file, "template/template.json").isFile }!!

	/** Only the choice of a language leaves the files of the other one out of the project. */
	@Test
	fun `a template without a language choice has no file in both languages`() {
		assertWithMessage("templates").that(templates).isNotEmpty()
		for (template in templates) {
			if ("LANGUAGE" in File(template, "template/template.json").readText()) continue
			val sources = template.walk().filter { it.isFile }.map { it.path.removeSuffix(".peb") }.toSet()
			val inBoth = sources.filter { it.endsWith(".java") && it.removeSuffix(".java") + ".kt" in sources }
			assertWithMessage(template.name).that(inBoth).isEmpty()
		}
	}
}
