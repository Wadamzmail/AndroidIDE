package dev.mutwakil.androidide.editor.schemes

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.treesitter.TSLanguage
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryError
import io.github.rosemoe.sora.editor.ts.LocalsCaptureSpec
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LanguageSpecProviderTest {
	private val context =
		mockk<Context> { every { assets } returns mockk { every { open(any()) } answers { "(a) @b".byteInputStream() } } }
	private val language = mockk<TSLanguage>(relaxed = true)
	private var queriesFail = false

	@Before
	fun createQueries() {
		mockkStatic(TSQuery::class)
		every { TSQuery.create(any(), any<String>()) } answers {
			require(!queriesFail)
			mockk(relaxed = true) {
				every { canAccess() } returns true
				every { errorType } returns TSQueryError.None
			}
		}
	}

	@After
	fun restore() = unmockkStatic(TSQuery::class)

	private fun open(capture: LocalsCaptureSpec) = LanguageSpecProvider.getLanguageSpec(context, "sample", language, capture)

	@Test
	fun `files of a type share the spec until the color scheme changes`() {
		val old = object : LocalsCaptureSpec() {}
		val first = open(old)
		assertThat(open(old)).isSameInstanceAs(first)

		val second = open(object : LocalsCaptureSpec() {})
		assertThat(second).isNotSameInstanceAs(first)
		assertThat(first.spec.closed).isFalse()

		first.close()
		assertThat(first.spec.closed).isFalse()
		first.close()
		assertThat(first.spec.closed).isTrue()
		second.close()
	}

	@Test
	fun `queries that fail do not close those of the open files`() {
		val capture = object : LocalsCaptureSpec() {}
		val open = open(capture)

		queriesFail = true
		repeat(3) {
			assertThrows(IllegalArgumentException::class.java) { open(object : LocalsCaptureSpec() {}) }
		}

		assertThat(open.spec.closed).isFalse()
		assertThat(open(capture)).isSameInstanceAs(open)
		repeat(2) { open.close() }
	}
}
