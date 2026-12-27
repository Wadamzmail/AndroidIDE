package dev.mutwakil.androidide.lsp.java.utils

import java.nio.file.Path

/**
 * Whether [file] is a generated stub of a Kotlin source (under `.idea/completion/kotlin-stubs*`). The
 * compiler reads those as class sources; as documents they are not the user's code to analyze.
 */
fun isKotlinStubFile(file: Path): Boolean =
	file
		.toAbsolutePath()
		.normalize()
		.toString()
		.replace('\\', '/')
		.contains("/.idea/completion/kotlin-stubs")
