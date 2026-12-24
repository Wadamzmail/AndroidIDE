package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.utils.resolveAnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GenericCompletionProviderTest : KtLspTest() {
    private var fileIndex = 0

    private fun complete(content: String, prefix: String): List<CompletionItem> {
        val fileName = "GenericCompletion${fileIndex++}.kt"
        val ktFile = createSourceFile(fileName, content)
        val offset = content.lastIndexOf(prefix) + prefix.length
        val path = env.sourceRoots.first().resolve(fileName)
        return analyzeMaybeDanglingForTest(ktFile) {
            val analysisContext =
                resolveAnalysisContext(env, path, ktFile, offset, prefix)
                    ?: return@analyzeMaybeDanglingForTest emptyList()
            mutableListOf<CompletionItem>().also { items ->
                context(analysisContext) {
                    collectGenericCompletions(items)
                }
            }
        }
    }

    @Test
    fun offersClassLiteralKeywordAfterDoubleColon() {
        val items = complete(
            """
            class Worker
            val literal = Worker::cl
            """.trimIndent(),
            "cl",
        )
        assertTrue(items.any { it.ideLabel == "class" })
    }

    @Test
    fun completesBoundMemberCallableReferences() {
        val items = complete(
            """
            class Worker {
                fun doThing() {}
                val className: String = ""
            }
            val worker = Worker()
            val action = worker::do
            """.trimIndent(),
            "do",
        )
        assertEquals(listOf("doThing"), items.map { it.ideLabel })
        assertEquals("doThing()", items.single().detail)
        assertEquals("doThing", items.single().insertText)
    }

    @Test
    fun completesBoundPropertyCallableReferences() {
        val items = complete(
            """
            class Worker {
                val className: String = ""
            }
            val worker = Worker()
            val reference = worker::classN
            """.trimIndent(),
            "classN",
        )
        assertEquals(listOf("className"), items.map { it.ideLabel })
        assertEquals("className: kotlin.String", items.single().detail)
    }

    @Test
    fun completesUnboundMemberCallableReferences() {
        val items = complete(
            """
            class Worker {
                fun doThing() {}
            }
            val action = Worker::do
            """.trimIndent(),
            "do",
        )
        assertEquals(listOf("doThing"), items.map { it.ideLabel })
        assertEquals("doThing", items.single().insertText)
    }

    @Test
    fun excludesUnrelatedReceiverMembers() {
        val items = complete(
            """
            class Worker {
                fun doThing() {}
                fun otherThing() {}
            }
            val worker = Worker()
            val action = worker::do
            """.trimIndent(),
            "do",
        )
        assertEquals(listOf("doThing"), items.map { it.ideLabel })
    }
}
