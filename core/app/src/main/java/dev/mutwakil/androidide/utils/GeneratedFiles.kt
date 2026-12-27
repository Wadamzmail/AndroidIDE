package dev.mutwakil.androidide.utils

import java.io.File

/**
 * Whether [file] is one the IDE writes for completion, such as a Kotlin stub or its metadata: an edit to it
 * would be overwritten, so it opens read-only.
 */
fun isGeneratedCompletionFile(file: File): Boolean = file.invariantSeparatorsPath.contains("/.idea/completion/")
