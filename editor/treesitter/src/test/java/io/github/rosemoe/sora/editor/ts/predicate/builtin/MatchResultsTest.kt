package io.github.rosemoe.sora.editor.ts.predicate.builtin

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.spyk
import io.mockk.verify
import org.junit.Test

class MatchResultsTest {
	private class Document(
		text: String,
		override val matchResults: MatchResults = MatchResults(),
	) : CharSequence by text,
		MatchResults.Owner

	private val regex = spyk(Regex("^[A-Z]"))

	private fun assertSearches(count: Int) = verify(exactly = count) { regex.containsMatchIn(any()) }

	@Test
	fun `a document asks for a name once`() {
		val document = Document("Name name Name")
		repeat(3) {
			assertThat(MatchResults.isFound(regex, "Name", document)).isTrue()
			assertThat(MatchResults.isFound(regex, "name", document)).isFalse()
		}
		assertSearches(2)
	}

	/** So what is remembered of a file goes away with it. */
	@Test
	fun `another document does not see the results`() {
		MatchResults.isFound(regex, "Name", Document("Name"))
		MatchResults.isFound(regex, "Name", Document("Name"))
		assertSearches(2)
	}

	@Test
	fun `a text without results is searched`() {
		every { regex.containsMatchIn(any()) } returns true
		assertThat(MatchResults.isFound(regex, "name", "name")).isTrue()
		assertSearches(1)
	}
}
