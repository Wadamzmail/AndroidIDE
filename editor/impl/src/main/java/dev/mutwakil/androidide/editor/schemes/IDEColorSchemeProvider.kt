/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.editor.schemes

import android.content.Context
import androidx.annotation.WorkerThread
import dev.mutwakil.androidide.eventbus.events.editor.ColorSchemeInvalidatedEvent
import dev.mutwakil.androidide.preferences.internal.EditorPreferences
import dev.mutwakil.androidide.syntax.colorschemes.SchemeAndroidIDE
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.utils.isSystemInDarkMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.slf4j.LoggerFactory
import java.io.File
import java.io.FileFilter
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

/** @author Akash Yadav */
object IDEColorSchemeProvider {

  private val log = LoggerFactory.getLogger(IDEColorSchemeProvider::class.java)
  private val schemesDir
    get() = File(Environment.ANDROIDIDE_UI, "editor/schemes")

  private val schemes = ConcurrentHashMap<String, IDEColorScheme>()

  private const val SCHEME_NAME = "scheme.name"
  private const val SCHEME_VERSION = "scheme.version"
  private const val SCHEME_IS_DARK = "scheme.isDark"
  private const val SCHEME_FILE = "scheme.file"

  /**
   * Held to load a scheme and keep it, and to replace the schemes, so that a scheme whose load began
   * before a [reload] is not kept after it.
   */
  private val lock = Any()

  /**
   * A loaded color scheme with the dark variant that was loaded with it. A [reload] can link another
   * variant to the [scheme], which is not loaded yet.
   */
  private class LoadedScheme(val scheme: IDEColorScheme, private val dark: IDEColorScheme?) {
    fun variantFor(context: Context) = dark?.takeIf { context.isSystemInDarkMode() } ?: scheme

    fun supports(type: String?) = type == null || scheme.getLanguageScheme(type) != null
  }

  /** The default and the current color scheme once they are loaded, for any thread to look at. */
  @Volatile
  private var loadedDefaultScheme: LoadedScheme? = null

  @Volatile
  private var loadedCurrentScheme: LoadedScheme? = null

  /**
   * The default color scheme.
   *
   * This property must not be accessed from the main thread as we may need to perform
   * I/O operations if the scheme isn't loaded yet.
   */
  private val defaultScheme: LoadedScheme?
    get() = loadedDefaultScheme ?: synchronized(lock) {
      loadedDefaultScheme
        ?: getColorScheme(EditorPreferences.DEFAULT_COLOR_SCHEME).also { loadedDefaultScheme = it }
    }

  /**
   * The current color scheme.
   *
   * This property must not be accessed from the main thread as we may need to perform
   * I/O operations if the scheme isn't loaded yet.
   */
  private val currentScheme: LoadedScheme?
    get() = loadedCurrentScheme ?: synchronized(lock) {
      loadedCurrentScheme
        ?: getColorScheme(EditorPreferences.colorScheme).also { loadedCurrentScheme = it }
    }

  /**
   * Get the color scheme with the given [name]. This reads the color schemes
   * from file system if the scheme isn't loaded yet.
   */
  @WorkerThread
  private fun getColorScheme(name: String): LoadedScheme? {
    val scheme = schemes[name] ?: return null
    loadColorScheme(scheme)
    return LoadedScheme(scheme, scheme.darkVariant)
  }

  /**
   * Loads the given [color scheme][scheme], then returns the same [scheme].
   */
  private fun loadColorScheme(scheme: IDEColorScheme): IDEColorScheme? {
    return try {
      scheme.load()
      scheme.darkVariant?.load()
      scheme
    } catch (err: Exception) {
      log.error("An error occurred while loading color scheme '{}'", EditorPreferences.colorScheme,
        err)
      null
    }
  }

  /**
   * Initialize the color schemes. This lists the available color schemes
   * (by reading the `scheme.prop` file), but does not load them.
   */
  @JvmStatic
  @WorkerThread
  fun init() {
    synchronized(lock) {
      register(readSchemes())
    }
  }

  private fun register(installed: Map<String, IDEColorScheme>) {
    schemes.putAll(installed)
    schemes.values.forEach {
      it.darkVariant = schemes["${it.key}-dark"]
    }
  }

  /** The installed color schemes by their keys, not loaded. */
  private fun readSchemes(): Map<String, IDEColorScheme> {
    val schemes = mutableMapOf<String, IDEColorScheme>()
    val schemeDirs =
      schemesDir.listFiles(FileFilter { it.isDirectory && File(it, "scheme.prop").exists() })
        ?: run {
          log.error("No color schemes found")
          return schemes
        }

    for (schemeDir in schemeDirs) {
      val prop = File(schemeDir, "scheme.prop")
      val props =
        try {
          prop.reader().use { reader ->
            Properties().apply { load(reader) }
          }
        } catch (err: Exception) {
          log.error("Failed to read properties for scheme '{}'", schemeDir.name)
          continue
        }

      val name = props.getProperty(SCHEME_NAME, "Unknown")
      val version = props.getProperty(SCHEME_VERSION, "0").toInt()
      val isDark = props.getProperty(SCHEME_IS_DARK, "false").toBoolean()
      val file =
        props.getProperty(SCHEME_FILE)
          ?: run {
            log.error(
              "Scheme '${schemeDir.name}' does not specify 'scheme.file' in scheme.prop file"
            )
            ""
          }

      if (version <= 0) {
        log.warn("Version code of color scheme '{}' must be set to >= 1", schemeDir)
      }

      if (file.isBlank()) {
        continue
      }

      val scheme = IDEColorScheme(File(schemeDir, file), schemeDir.name)
      scheme.name = name
      scheme.version = version
      scheme.isDarkScheme = isDark
      schemes[schemeDir.name] = scheme
    }
    return schemes
  }

  /**
   * Initializes the color schemes if the no color schemes are available.
   *
   * @see init
   */
  @JvmStatic
  fun initIfNeeded() {
    if (this.schemes.isEmpty()) {
      init()
    }
  }

  /**
   * Reads the current color scheme asynchronously from file system if it is not already loaded,
   * then invokes the [callback].
   *
   * @param context Context used to determine whether the system is in dark mode.
   * @param coroutineScope The scope used to read the scheme asynchronously.
   * @param callback The callback to receive the [SchemeAndroidIDE] instance.
   * @see readScheme
   */
  @JvmOverloads
  fun readSchemeAsync(
    context: Context,
    coroutineScope: CoroutineScope,
    type: String? = null,
    callbackContext: CoroutineContext = Dispatchers.Main.immediate,
    callback: (SchemeAndroidIDE?) -> Unit
  ) {

    // If the scheme has already been loaded, do not bother to dispatch an IO coroutine
    // simply invoke the callback on the requested context providing the already loaded scheme.
    // That one is kept until then: to look it up again could load it on the main thread.
    val loadedScheme = peekLoadedSchemeForType(type)
    if (loadedScheme != null) {
      coroutineScope.launch(callbackContext) {
        callback(loadedScheme.variantFor(context))
      }
      return
    }

    // scheme has not been loaded
    // load the scheme using the IO dispatcher
    coroutineScope.launch(Dispatchers.IO) {
      val scheme = readScheme(context, type)
      withContext(callbackContext) {
        callback(scheme)
      }
    }
  }

  /**
   * Reads the current color scheme synchronously.
   *
   * @see readSchemeAsync
   */
  @JvmOverloads
  @WorkerThread
  fun readScheme(
    context: Context,
    type: String? = null
  ): SchemeAndroidIDE? {
    val scheme = getLoadedSchemeForType(type)
    if (scheme == null) {
      log.error("Failed to read color scheme")
      return null
    }

    return scheme.variantFor(context)
  }

  /** The scheme for the [type] if nothing has to be loaded to tell which it is, or null. */
  private fun peekLoadedSchemeForType(type: String?): LoadedScheme? {
    val current = loadedCurrentScheme ?: return null
    return if (current.supports(type)) current else loadedDefaultScheme
  }

  /**
   * Get the color scheme for the given [file type][type]. If the current color scheme does not
   * support the given file type, the [default color scheme][defaultScheme] is returned.
   */
  @WorkerThread
  fun getColorSchemeForType(type: String?): IDEColorScheme? = getLoadedSchemeForType(type)?.scheme

  private fun getLoadedSchemeForType(type: String?): LoadedScheme? {
    val current = currentScheme
    if (type == null || current?.supports(type) == true) {
      return current
    }

    if (current != null) {
      log.warn("Color scheme '{}' does not support '{}'", current.scheme.name, type)
      log.warn("Falling back to default color scheme")
    }
    return defaultScheme
  }

  /**
   * Get all available color schemes. The returned list does not include the `-dark` variant of
   * the color schemes.
   */
  fun list(): List<IDEColorScheme> {
    // filter out schemes that are dark variants of other schemes
    // schemes with both light and dark variant will be used according to system's dark mode
    return this.schemes.values.filter { !it.key.endsWith("-dark") }.toList()
  }

  /**
   * Destroy the loaded color schemes.
   */
  fun destroy() {
    synchronized(lock) {
      this.schemes.clear()
      clearLoaded()
    }
  }

  private fun clearLoaded() {
    this.loadedCurrentScheme = null
    this.loadedDefaultScheme = null
  }

  /**
   * Replaces the color schemes in use if some of the installed ones are new or have another version:
   * an update of the app installs them while the old ones may already be loaded. Those that cannot
   * be read now stay as they are.
   */
  @WorkerThread
  fun reloadIfUpdated() {
    synchronized(lock) {
      val installed = readSchemes()
      if (installed.all { (key, scheme) -> schemes[key]?.version == scheme.version }) {
        return
      }
      clearLoaded()
      register(installed)
    }
    // notify editors
    EventBus.getDefault().post(ColorSchemeInvalidatedEvent())
  }

  @WorkerThread
  fun reload() {
    synchronized(lock) {
      destroy()
      init()
    }
    // notify editors
    EventBus.getDefault().post(ColorSchemeInvalidatedEvent())
  }
}
