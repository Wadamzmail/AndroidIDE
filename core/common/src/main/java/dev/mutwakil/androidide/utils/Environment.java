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
package dev.mutwakil.androidide.utils;

import android.annotation.SuppressLint;
import android.content.Context;
import androidx.annotation.NonNull;
import com.blankj.utilcode.util.FileUtils;
import dev.mutwakil.androidide.buildinfo.BuildInfo;
import dev.mutwakil.androidide.javac.config.JavacConfigProvider;
import java.io.File;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@SuppressLint("SdCardPath")
public final class Environment {

	public static final String PROJECTS_FOLDER = "AndroidIDEProjects";
	public static final String DEFAULT_ROOT = "/data/data/" + BuildInfo.PACKAGE_NAME + "/files";
	private static final Logger LOG = LoggerFactory.getLogger(Environment.class);
	public static File ROOT;
	public static File PREFIX;
	public static File HOME;
	public static File ANDROIDIDE_HOME;
	public static File ANDROIDIDE_UI;
	public static File AT_AIDEHOME_PROJECTS;
	public static File COMPOSE_HOME;
	public static File JAVA_HOME;
	public static File ANDROID_HOME;
	public static File TMP_DIR;
	public static File BIN_DIR;
	public static File LIB_DIR;
	public static File PROJECTS_DIR;

	/** Where a plugin project keeps the plugin API jar, relative to its root. */
	public static final String PLUGIN_API_JAR_RELATIVE_PATH = "libs/plugin-api.jar";
	public static File REALM_DB_DIR;

	public static File SNIPPETS_DIR;

	/** Holds the .ait template archives, including the ones plugins register. */
	public static File TEMPLATES_DIR;

	public static File NDK_DIR;
	public static File DOWNLOAD_KT_SCRIPT;

	/**
	 * Used by Java LSP until the project is initialized.
	 */
	public static File ANDROID_JAR;

	private static final String ANDROID_JAR_HOME = ANDROID_HOME + "/platforms/android-37.0";

	public static File ANDROIDIDE_GRADLE_PLUGIN_JAR;

	private static final AtomicBoolean isInitialized = new AtomicBoolean(false);

	public static File TOOLING_API_JAR;

	public static File INIT_SCRIPT;
	public static File GRADLE_USER_HOME;
	public static File AAPT2;
	public static File JAVA;
	public static File BASH_SHELL;
	public static File LOGIN_SHELL;

	private static final String ANDROIDIDE_PROJECT_CACHE_DIR = SharedEnvironment.PROJECT_CACHE_DIR_NAME;

	@NonNull
	public static File createTempFile() {
		var file = newTempFile();
		while (file.exists()) {
			file = newTempFile();
		}

		return file;
	}

	public static File getProjectCacheDir(File projectDir) {
		return new File(projectDir, ".androidide");
	}

	public static void init(Context context) {
		if (isInitialized.get()) {
			return;
		}
		ROOT = context.getFilesDir();
		PREFIX = mkdirIfNotExists(new File(ROOT, "usr"));
		HOME = mkdirIfNotExists(new File(ROOT, "home"));
		ANDROIDIDE_HOME = mkdirIfNotExists(new File(HOME, ".androidide"));
		COMPOSE_HOME = mkdirIfNotExists(new File(ANDROIDIDE_HOME, "compose"));
		AT_AIDEHOME_PROJECTS = mkdirIfNotExists(new File(HOME, PROJECTS_FOLDER));
		TMP_DIR = mkdirIfNotExists(new File(PREFIX, "tmp"));
		BIN_DIR = mkdirIfNotExists(new File(PREFIX, "bin"));
		LIB_DIR = mkdirIfNotExists(new File(PREFIX, "lib"));
		PROJECTS_DIR = mkdirIfNotExists(new File(FileUtil.getExternalStorageDir(), PROJECTS_FOLDER));
		ANDROID_JAR = new File(ANDROIDIDE_HOME, "android.jar");
		TOOLING_API_JAR = new File(mkdirIfNotExists(new File(ANDROIDIDE_HOME, "tooling-api")),
				"tooling-api-all.jar");
		ANDROIDIDE_GRADLE_PLUGIN_JAR = new File(mkdirIfNotExists(new File(ANDROIDIDE_HOME, "plugin")),
				"androidide-gradle-plugin.jar");
		AAPT2 = new File(ANDROIDIDE_HOME, "aapt2");
		ANDROIDIDE_UI = mkdirIfNotExists(new File(ANDROIDIDE_HOME, "ui"));
		DOWNLOAD_KT_SCRIPT = new File(mkdirIfNotExists(new File(ANDROIDIDE_HOME, "scripts")),
				"download-kotlin-artifacts.sh");
		REALM_DB_DIR = mkdirIfNotExists(new File(ROOT, "realm-dbs"));

		INIT_SCRIPT = new File(mkdirIfNotExists(new File(ANDROIDIDE_HOME, "init")), "init.gradle");
		GRADLE_USER_HOME = new File(HOME, ".gradle");

		ANDROID_HOME = new File(HOME, "android-sdk");
		JAVA_HOME = new File(PREFIX, "lib/jvm/java-21-openjdk");

		JAVA = new File(JAVA_HOME, "bin/java");
		BASH_SHELL = new File(BIN_DIR, "bash");
		LOGIN_SHELL = new File(BIN_DIR, "login");

		SNIPPETS_DIR = mkdirIfNotExists(new File(ANDROIDIDE_HOME, "snippets"));

		TEMPLATES_DIR = mkdirIfNotExists(new File(ANDROIDIDE_HOME, "templates"));
		NDK_DIR = new File(ANDROID_HOME, "ndk");

		setExecutable(JAVA);
		setExecutable(BASH_SHELL);

		System.setProperty("user.home", HOME.getAbsolutePath());
		System.setProperty(JavacConfigProvider.PROP_ANDROIDIDE_JAVA_HOME, JAVA_HOME.getAbsolutePath());

		isInitialized.set(true);
	}

	public static File mkdirIfNotExists(File in) {
		if (in != null && !in.exists()) {
			FileUtils.createOrExistsDir(in);
		}

		return in;
	}

	public static void putEnvironment(Map<String, String> env, boolean forFailsafe) {

		env.put("HOME", HOME.getAbsolutePath());
		env.put("ANDROID_HOME", ANDROID_HOME.getAbsolutePath());
		env.put("ANDROID_SDK_ROOT", ANDROID_HOME.getAbsolutePath());
		env.put("ANDROID_USER_HOME", HOME.getAbsolutePath() + "/.android");
		env.put("JAVA_HOME", JAVA_HOME.getAbsolutePath());
		env.put("GRADLE_USER_HOME", GRADLE_USER_HOME.getAbsolutePath());
		env.put("SYSROOT", PREFIX.getAbsolutePath());
		env.put("PROJECTS", PROJECTS_DIR.getAbsolutePath());

		// add user envs for non-failsafe sessions
		if (!forFailsafe) {
			// No mirror select
			env.put("TERMUX_PKG_NO_MIRROR_SELECT", "true");
		}
	}

	public static void setExecutable(@NonNull final File file) {
		if (!file.setExecutable(true)) {
			LOG.error("Unable to set executable permissions to file: {}", file);
		}
	}

	public static void setProjectDir(@NonNull File file) {
		PROJECTS_DIR = new File(file.getAbsolutePath());
	}

	@NonNull
	private static File newTempFile() {
		return new File(TMP_DIR, "temp_" + UUID.randomUUID().toString().replace('-', 'X'));
	}
}
