package dev.mutwakil.androidide.compose.preview

import android.content.Context
import dev.mutwakil.androidide.utils.Environment as Env
import dev.mutwakil.androidide.app.BaseApplication
import java.io.File

/**
 * Plugin-local replacement for the host `com.itsaky.androidide.utils.Environment`.
 *
 * Keeps the renderer independent of host-internal classes: the plugin runs inside the
 * host process, so [Context.getFilesDir] is the host data dir (`/data/data/<host>/files`)
 * where the bundled SDK + JDK live, and the SDK root is also available through the
 * plugin-api [IdeEnvironmentService]. Initialized once from [ComposePreviewPlugin].
 */
object Environment {

    private val appContext: Context by lazy { BaseApplication.baseInstance.applicationContext }

    val HOME: File
        get() = Env.HOME

    val ANDROID_HOME: File
        get() = Env.ANDROID_HOME

    /** `<filesDir>/usr/lib/jvm/java-21-openjdk/bin/java` — matches host DEFAULT_JAVA_HOME. */
    val JAVA: File
        get() = Env.JAVA

    /** Highest android.jar found under the SDK platforms directory. */
    val ANDROID_JAR: File
        get() {
            val platforms = File(ANDROID_HOME, "platforms")
            val resolved = platforms.listFiles()
                ?.filter { it.isDirectory }
                ?.sortedByDescending { it.name }
                ?.firstNotNullOfOrNull { dir -> File(dir, "android.jar").takeIf { it.exists() } }
            return resolved ?: File(platforms, "android-36/android.jar")
        }

    /** Plugin-writable dir the bundled compose-jars.zip is extracted into. */
    val COMPOSE_HOME: File
        get() {
            return Env.COMPOSE_HOME
        }
}