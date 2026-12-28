package dev.mutwakil.androidide.projects.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SourceOverloadsTest {
	private fun find(
		compiled: String,
		vararg candidates: String,
		imports: List<String> = emptyList(),
	): String? = SourceOverloads.find(candidates.toList(), listOf(compiled), imports) { listOf(it) }

	@Test
	fun `classes of the same name are told apart by package`() {
		val imports = listOf("java.util.Date")
		assertThat(find("java.sql.Date", "Date", "java.sql.Date", imports = imports)).isEqualTo("java.sql.Date")
		assertThat(find("java.util.Date", "Date", "java.sql.Date", imports = imports)).isEqualTo("Date")
		assertThat(find("java.util.Date", "Date", "java.sql.Date")).isEqualTo("Date")
	}

	@Test
	fun `array dimensions count, type arguments and annotations do not`() {
		val candidates = arrayOf("List<String>[]", "List<Map<String, int[]>>", "@Nullable List<?>[][]")
		assertThat(find("java.util.List<java.lang.String>[]", *candidates)).isEqualTo(candidates[0])
		assertThat(find("java.util.List", *candidates)).isEqualTo(candidates[1])
		assertThat(find("java.util.List[][]", *candidates)).isEqualTo(candidates[2])
	}

	@Test
	fun `a type parameter hides an imported class`() {
		val found =
			SourceOverloads.find(listOf("Date", "java.util.Date"), listOf("Date"), listOf("java.util.Date"), { if (it == "Date") listOf("Date") else emptyList() }) { listOf(it) }

		assertThat(found).isEqualTo("Date")
	}

	@Test
	fun `nothing is found when several could be meant`() {
		assertThat(find("a.Date", "Date", "@A Date")).isNull()
		assertThat(find("int", "long", "String")).isNull()
		assertThat(find("int", "long")).isEqualTo("long")
	}
}
