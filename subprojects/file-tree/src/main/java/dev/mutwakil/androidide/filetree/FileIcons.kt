package dev.mutwakil.androidide.filetree

import androidx.annotation.DrawableRes

/** The icons that Android Studio gives files, by their names. They have their own colors, so do not tint them. */
object FileIcons {
	private val BY_NAME =
		mapOf(
			"androidmanifest.xml" to R.drawable.file_tree_file_manifest,
			".gitignore" to R.drawable.file_tree_file_gitignore,
			".gitattributes" to R.drawable.file_tree_file_gitignore,
			".editorconfig" to R.drawable.file_tree_file_config,
			"gradlew" to R.drawable.file_tree_file_shell,
			"cmakelists.txt" to R.drawable.file_tree_file_config,
		)

	private val BY_EXTENSION =
		buildMap {
			fun put(
				@DrawableRes icon: Int,
				vararg extensions: String,
			) = extensions.forEach { put(it, icon) }

			put(R.drawable.file_tree_file_java, "java")
			put(R.drawable.file_tree_file_java_class, "class")
			put(R.drawable.file_tree_file_kotlin, "kt")
			put(R.drawable.file_tree_file_kotlin_script, "kts")
			put(R.drawable.file_tree_file_groovy, "groovy")
			put(R.drawable.file_tree_file_gradle, "gradle")
			put(R.drawable.file_tree_file_xml, "xml")
			put(R.drawable.file_tree_file_html, "html", "htm")
			put(R.drawable.file_tree_file_css, "css", "scss", "less")
			put(R.drawable.file_tree_file_javascript, "js", "mjs", "cjs", "jsx")
			put(R.drawable.file_tree_file_typescript, "ts", "tsx")
			put(R.drawable.file_tree_file_json, "json")
			put(R.drawable.file_tree_file_yaml, "yml", "yaml")
			put(R.drawable.file_tree_file_toml, "toml")
			put(R.drawable.file_tree_file_properties, "properties")
			put(R.drawable.file_tree_file_markdown, "md", "markdown")
			put(R.drawable.file_tree_file_text, "txt", "log", "pro")
			put(R.drawable.file_tree_file_csv, "csv", "tsv")
			put(R.drawable.file_tree_file_sql, "sql")
			put(R.drawable.file_tree_file_database, "db", "sqlite", "sqlite3")
			put(R.drawable.file_tree_file_c, "c")
			put(R.drawable.file_tree_file_cpp, "cpp", "cc", "cxx")
			put(R.drawable.file_tree_file_h, "h", "hh", "hpp", "hxx")
			put(R.drawable.file_tree_file_shell, "sh", "bash")
			put(R.drawable.file_tree_file_windows, "bat", "cmd")
			put(R.drawable.file_tree_file_config, "cfg", "conf", "ini", "cmake")
			put(R.drawable.file_tree_file_image, "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico", "svg")
			put(R.drawable.file_tree_file_font, "ttf", "otf", "woff", "woff2", "ttc")
			put(R.drawable.file_tree_file_archive, "jar", "aar", "zip", "tar", "gz", "xz", "7z", "rar")
			put(R.drawable.file_tree_file_android, "apk", "aab", "aidl")
			put(R.drawable.file_tree_file_binary, "so", "a", "o", "dex", "bin", "jks", "keystore")
		}

	@DrawableRes
	fun of(name: String): Int {
		val lower = name.lowercase()
		return BY_NAME[lower]
			?: if (lower.endsWith(".gradle.kts")) {
				R.drawable.file_tree_file_kotlin_gradle
			} else {
				BY_EXTENSION[lower.substringAfterLast('.', "")] ?: R.drawable.file_tree_file_any
			}
	}

	@DrawableRes
	fun of(
		name: String,
		isDirectory: Boolean,
	): Int = if (isDirectory) R.drawable.file_tree_folder else of(name)
}
