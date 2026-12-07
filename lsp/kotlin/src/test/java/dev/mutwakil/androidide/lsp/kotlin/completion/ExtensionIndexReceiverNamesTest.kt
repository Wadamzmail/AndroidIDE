package dev.mutwakil.androidide.lsp.kotlin.completion

import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionIndexReceiverNamesTest {
	@Test
	fun `matches both source and library spellings for nested extension receivers`() {
		val receiver = ClassId(FqName("com.example"), FqName("Outer.Inner.Deep"), false)

		assertEquals(
			setOf("com/example/Outer\$Inner\$Deep", "com/example/Outer.Inner.Deep"),
			extensionIndexReceiverNames(receiver),
		)
	}

	@Test
	fun `uses one key for top level classes including the default package`() {
		assertEquals(setOf("Widget"), extensionIndexReceiverNames(ClassId.topLevel(FqName("Widget"))))
		assertEquals(setOf("com/example/Widget"), extensionIndexReceiverNames(ClassId.topLevel(FqName("com.example.Widget"))))
	}
}
