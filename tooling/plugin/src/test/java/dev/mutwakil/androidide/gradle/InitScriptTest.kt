package dev.mutwakil.androidide.gradle

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import dev.mutwakil.androidide.buildinfo.BuildInfo
import dev.mutwakil.androidide.tooling.api.LibrarySourcesConfig.PROPERTY_DOWNLOAD_SOURCES
import dev.mutwakil.androidide.tooling.api.LibrarySourcesModel
import dev.mutwakil.androidide.tooling.api.LogSenderConfig._PROPERTY_IS_TEST_ENV
import dev.mutwakil.androidide.tooling.api.LogSenderConfig._PROPERTY_MAVEN_LOCAL_REPOSITORY
import org.gradle.testkit.runner.GradleRunner
import org.gradle.tooling.GradleConnector
import org.gradle.tooling.UnknownModelException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.zip.ZipOutputStream

/** Runs a build the way the IDE does: with only the one jar it ships on the init script's classpath. */
class InitScriptTest {
	@TempDir
	lateinit var dir: File

	private val repository by lazy { writePublishedPlugin() }

	/** Gradle copies only what it downloads into its cache, not what it finds in a directory. */
	private val server by lazy {
		HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
			createContext("/") { exchange ->
				val file = File(repository, exchange.requestURI.path)
				exchange.let {
					if (file.isFile) {
						it.sendResponseHeaders(200, 0)
						if (it.requestMethod == "GET") file.inputStream().use { input -> input.copyTo(it.responseBody) }
					} else {
						it.sendResponseHeaders(404, -1)
					}
					it.close()
				}
			}
			start()
		}
	}

	@AfterEach
	fun stopServer() = server.stop(0)

	/** A Java project that uses the [artifacts] in different configurations. */
	private fun libraries(vararg artifacts: String): String {
		val configurations = listOf("implementation", "compileOnly", "testImplementation")
		val dependencies = artifacts.zip(configurations).joinToString("\n") { (artifact, name) -> "$name 'lib:$artifact:1.0'" }
		return """
			plugins { id 'java' }
			repositories { maven { url = 'http://127.0.0.1:${server.address.port}/'; allowInsecureProtocol = true } }
			dependencies { $dependencies }
		"""
	}

	@Test
	fun `the shipped jar needs nothing else`() {
		assertThat(run(buildScript = "")).contains("BUILD SUCCESSFUL")
	}

	@Test
	fun `a sync downloads sources, and Javadoc where there are none`() {
		publish("with-sources", "sources", "javadoc")
		publish("only-javadoc", "javadoc")
		publish("with-nothing")

		val model = sync(libraries("with-sources", "only-javadoc", "with-nothing"), isDownloadEnabled = true)

		assertThat(model.libraryCount).isEqualTo(3)
		assertThat(cachedDocs()).containsExactly("with-sources-1.0-sources.jar", "only-javadoc-1.0-javadoc.jar")
	}

	@Test
	fun `a sync downloads no sources when that is off`() {
		publish("with-sources", "sources")

		assertThat(runCatching { sync(libraries("with-sources"), isDownloadEnabled = false) }.exceptionOrNull())
			.isInstanceOf(UnknownModelException::class.java)
		assertThat(cachedDocs()).isEmpty()
	}

	@Test
	fun `a library that is missing does not fail the sync`() {
		publish("with-sources", "sources")

		sync(libraries("with-sources", "only-javadoc"), isDownloadEnabled = true)

		assertThat(cachedDocs()).containsExactly("with-sources-1.0-sources.jar")
	}

	/** Runs `help` and returns its output. */
	private fun run(buildScript: String): String =
		GradleRunner
			.create()
			.withProjectDir(writeProject(buildScript))
			.withArguments(listOf("help") + arguments())
			.build()
			.output

	/** Asks for the model as the IDE does when it syncs. */
	private fun sync(
		buildScript: String,
		isDownloadEnabled: Boolean,
	): LibrarySourcesModel =
		GradleConnector
			.newConnector()
			.forProjectDirectory(writeProject(buildScript))
			.useInstallation(File(System.getProperty("androidide.gradleInstallation")))
			.useGradleUserHomeDir(gradleHome)
			.connect()
			.use { connection ->
				connection
					.model(LibrarySourcesModel::class.java)
					.withArguments(arguments() + "-P$PROPERTY_DOWNLOAD_SOURCES=$isDownloadEnabled" + "-Dorg.gradle.daemon.idletimeout=5000")
					.get()
			}

	private fun writeProject(buildScript: String): File {
		val project = File(dir, "project").apply { mkdirs() }
		File(project, "settings.gradle").writeText("rootProject.name = 'app'")
		File(project, "build.gradle").writeText(buildScript)
		return project
	}

	private fun arguments(): List<String> {
		val plugin = File(System.getProperty("androidide.bundledPlugin"))
		val initScript = File(dir, "init.gradle")
		// As GenerateInitScriptTask writes it.
		initScript.writeText(
			"""
			initscript {
				repositories { flatDir { dirs '${plugin.parentFile.invariantSeparatorsPath}', 'plugin' } }
				dependencies { classpath name: '${plugin.nameWithoutExtension}' }
			}
			apply plugin: dev.mutwakil.androidide.gradle.AndroidIDEInitScriptPlugin
			""".trimIndent(),
		)
		return listOf(
			"--init-script",
			initScript.path,
			"-P$_PROPERTY_IS_TEST_ENV=true",
			"-P$_PROPERTY_MAVEN_LOCAL_REPOSITORY=${repository.path}",
			"--stacktrace",
		)
	}

	private val gradleHome get() = File(dir, "gradle-home")

	private fun cachedDocs(): List<String> =
		File(gradleHome, "caches/modules-2/files-2.1/lib")
			.walk()
			.map { it.name }
			.filter { it.endsWith("-sources.jar") || it.endsWith("-javadoc.jar") }
			.toList()

	private fun publish(
		artifact: String,
		vararg classifiers: String,
	) {
		val module = File(repository, "lib/$artifact/1.0").apply { mkdirs() }
		File(module, "$artifact-1.0.pom").writeText(
			"<project><modelVersion>4.0.0</modelVersion><groupId>lib</groupId>" +
				"<artifactId>$artifact</artifactId><version>1.0</version></project>",
		)
		for (suffix in listOf("") + classifiers.map { "-$it" }) {
			ZipOutputStream(File(module, "$artifact-1.0$suffix.jar").outputStream()).close()
		}
	}

	/** An empty plugin for the root project, under each version that may be asked for. */
	private fun writePublishedPlugin(): File {
		val repository = File(dir, "repository")
		val group = "${BuildInfo.MVN_GROUP_ID}.$LIB_GROUP_TOOLING"
		for (version in setOf(BuildInfo.VERSION_NAME_SIMPLE, BuildInfo.VERSION_NAME_DOWNLOAD)) {
			val module = File(repository, "${group.replace('.', '/')}/plugin/$version").apply { mkdirs() }
			File(module, "plugin-$version.pom").writeText(
				"<project><modelVersion>4.0.0</modelVersion><groupId>$group</groupId>" +
					"<artifactId>plugin</artifactId><version>$version</version></project>",
			)
			ZipOutputStream(File(module, "plugin-$version.jar").outputStream()).close()
		}
		return repository
	}
}
