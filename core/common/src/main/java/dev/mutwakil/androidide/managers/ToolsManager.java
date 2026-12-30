/*
 * This file is part of AndroidIDE.
 *
 * AndroidIDE is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidIDE is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 *
 */
package dev.mutwakil.androidide.managers;

import android.content.pm.PackageManager;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;

import com.blankj.utilcode.util.FileUtils;
import com.blankj.utilcode.util.ResourceUtils;
import dev.mutwakil.androidide.app.BaseApplication;
import dev.mutwakil.androidide.app.configuration.IDEBuildConfigProvider;
import dev.mutwakil.androidide.app.configuration.IJdkDistributionProvider;
import dev.mutwakil.androidide.utils.Environment;

import org.jetbrains.annotations.Contract;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;

import kotlin.io.ConstantsKt;
import kotlin.io.FilesKt;

public class ToolsManager {

  private static final Logger LOG = LoggerFactory.getLogger(ToolsManager.class);

  public static String COMMON_ASSET_DATA_DIR = "data/common";

  public static void init(@NonNull BaseApplication app, Runnable onFinish) {

    if (!IDEBuildConfigProvider.getInstance().supportsCpuAbi()) {
      LOG.error("Device not supported");
      return;
    }

    CompletableFuture.runAsync(() -> {
      // Load installed JDK distributions
      IJdkDistributionProvider.getInstance().loadDistributions();

      writeNoMediaFile();
      extractAndroidIdeGradlePlugin();
      extractAapt2();
      extractToolingApi();
      extractAndroidJar(app);
      extractColorScheme(app);
      writeInitScript();

      deleteIdeenv();
    }).whenComplete((__, error) -> {
      if (error != null) {
        LOG.error("Error extracting tools", error);
      }

      if (onFinish != null) {
        onFinish.run();
      }
    });
  }

  private static void extractAndroidIdeGradlePlugin() {
    if (Environment.ANDROIDIDE_GRADLE_PLUGIN_JAR.exists()) {
      FileUtils.delete(Environment.ANDROIDIDE_GRADLE_PLUGIN_JAR);
    }

    ResourceUtils.copyFileFromAssets(getCommonAsset("androidide-gradle-plugin.jar"),
            Environment.ANDROIDIDE_GRADLE_PLUGIN_JAR.getAbsolutePath());
  }
  
  private static void extractColorScheme(final BaseApplication app) {
    final var defPath = "editor/schemes";
    final var dir = new File(Environment.ANDROIDIDE_UI, defPath);
    try {
      for (final String asset : app.getAssets().list(defPath)) {

        final var prop = new File(dir, asset + "/" + "scheme.prop");
        if (prop.exists() && !shouldExtractScheme(app, new File(dir, asset),
            defPath + "/" + asset)) {
          continue;
        }

        final File schemeDir = new File(dir, asset);
        final var staged = new File(dir.getParentFile(), "schemes-staged/" + asset);
        FilesKt.deleteRecursively(staged);
        if (ResourceUtils.copyFileFromAssets(defPath + "/" + asset, staged.getAbsolutePath())) {
          installScheme(staged, schemeDir);
        }
      }
    } catch (IOException e) {
      LOG.error("Failed to extract color schemes", e);
    }
  }

  /**
   * Puts the color scheme <code>staged</code> in place of <code>schemeDir</code>. The one that was there may
   * have been edited, so it is moved to <code>schemes-backup/name-version</code>, next to the directory of
   * the schemes. Directories are only moved, so there is never a part of a scheme in either place.
   *
   * @return Whether the scheme was replaced. If not, that is tried again at the next start.
   */
  @VisibleForTesting
  static boolean installScheme(final File staged, final File schemeDir) {
    final var parent = schemeDir.getParentFile();
    File backup = null;
    if (schemeDir.exists()) {
      final var backups = new File(parent.getParentFile(), "schemes-backup");
      final var name = schemeDir.getName() + "-" + versionOf(schemeDir);
      backup = new File(backups, name);
      for (int i = 2; backup.exists(); i++) {
        backup = new File(backups, name + "-" + i);
      }

      backups.mkdirs();
      if (!schemeDir.renameTo(backup)) {
        LOG.warn("Failed to back up color scheme '{}' to '{}'", schemeDir, backup);
        return false;
      }
    }

    parent.mkdirs();
    if (!staged.renameTo(schemeDir)) {
      LOG.warn("Failed to move color scheme '{}' to '{}'", staged, schemeDir);
      if (backup != null && !backup.renameTo(schemeDir)) {
        LOG.error("Failed to restore color scheme '{}' from '{}'", schemeDir, backup);
      }
      return false;
    }
    return true;
  }

  private static String versionOf(final File schemeDir) {
    final var props = new Properties();
    try (final var reader = new FileReader(new File(schemeDir, "scheme.prop"))) {
      props.load(reader);
    } catch (IOException | IllegalArgumentException e) {
      LOG.warn("Failed to read the version of color scheme '{}'", schemeDir, e);
    }
    return props.getProperty("scheme.version", "0");
  }

  private static boolean shouldExtractScheme(final BaseApplication app, final File dir,
      final String path) throws IOException {

    final var schemePropFile = new File(dir, "scheme.prop");
    if (!schemePropFile.exists()) {
      return true;
    }

    final var files = app.getAssets().list(path);
    if (Arrays.stream(files).noneMatch("scheme.prop"::equals)) {
      // no scheme.prop file
      return true;
    }

    try {
      final var props = new Properties();
      Reader reader = new InputStreamReader(app.getAssets().open(path + "/scheme.prop"));
      props.load(reader);
      reader.close();

      final var version = Integer.parseInt(props.getProperty("scheme.version", "0"));
      if (version == 0) {
        return true;
      }

      props.clear();

      reader = new FileReader(schemePropFile);
      props.load(reader);
      reader.close();

      final var fileVersion = Integer.parseInt(props.getProperty("scheme.version", "0"));
      if (fileVersion < 0) {
        return true;
      }

      return version > fileVersion;
    } catch (Throwable err) {
      LOG.error("Failed to read color scheme version for scheme '{}'", path, err);
      return false;
    }
  }

  private static void writeNoMediaFile() {
    final var noMedia = new File(BaseApplication.getBaseInstance().getProjectsDir()
            , ".nomedia");
    if (!noMedia.exists()) {
      try {
        if (!noMedia.createNewFile()) {
          LOG.error("Failed to create .nomedia file in projects directory");
        }
      } catch (IOException e) {
        LOG.error("Failed to create .nomedia file in projects directory");
      }
    }
  }

  private static void extractAndroidJar(final BaseApplication app) {
    final var jar = Environment.ANDROID_JAR;
    if (jar.isDirectory()) {
      jar.delete();
    }
    if (!isOlderThanInstall(jar, getInstallTime(app))) {
      return;
    }

    // Renamed into place, so that a copy that stops halfway is not taken for the new JAR.
    final var temp = new File(jar.getParentFile(), jar.getName() + ".tmp");
    if (!ResourceUtils.copyFileFromAssets(getCommonAsset("android.jar"), temp.getAbsolutePath())
        || !temp.renameTo(jar)) {
      LOG.error("Failed to extract {}", jar);
      temp.delete();
    }
  }

  /**
   * Whether {@code file} is missing or was extracted before the app was last installed or updated,
   * so that it can come from another version of the app.
   */
  @VisibleForTesting
  static boolean isOlderThanInstall(final File file, final long installTime) {
    return !file.exists() || file.lastModified() < installTime;
  }

  private static long getInstallTime(final BaseApplication app) {
    try {
      return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).lastUpdateTime;
    } catch (PackageManager.NameNotFoundException e) {
      LOG.error("Failed to read the install time", e);
      return 0;
    }
  }

  private static void deleteIdeenv() {
    final var file = new File(Environment.BIN_DIR, "ideenv");
    if (file.exists() && !file.delete()) {
      LOG.warn("Unable to delete file: {}", file);
    }
  }

  @NonNull
  @Contract(pure = true)
  public static String getCommonAsset(String name) {
    return COMMON_ASSET_DATA_DIR + "/" + name;
  }

  private static void extractAapt2() {
    if (!Environment.AAPT2.exists()) {
      final var context = BaseApplication.getBaseInstance();
      final var nativeLibraryDir = context.getApplicationInfo().nativeLibraryDir;
      final var sourceAapt2 = new File(nativeLibraryDir, "libaapt2.so");
      if (sourceAapt2.exists() && sourceAapt2.isFile()) {
        FilesKt.copyTo(sourceAapt2, Environment.AAPT2, true, ConstantsKt.DEFAULT_BUFFER_SIZE);
      } else {
        LOG.error("{} file does not exist! This can be problematic.", sourceAapt2);
      }
    }

    if (!Environment.AAPT2.canExecute() && !Environment.AAPT2.setExecutable(true)) {
      LOG.error("Cannot set executable permissions to AAPT2 binary");
    }
  }

  private static void extractToolingApi() {
    if (Environment.TOOLING_API_JAR.exists()) {
      FileUtils.delete(Environment.TOOLING_API_JAR);
    }

    ResourceUtils.copyFileFromAssets(getCommonAsset("tooling-api-all.jar"),
        Environment.TOOLING_API_JAR.getAbsolutePath());
  }

  private static void writeInitScript() {
    final var initScript = Environment.INIT_SCRIPT;
    final var initScriptBak = new File(initScript.getParentFile(), initScript.getName() + ".bak");
    final var contents = readInitScript();

    FilesKt.writeText(initScriptBak, contents, StandardCharsets.UTF_8);
    if (!initScript.exists()) {
      FilesKt.writeText(initScript, contents, StandardCharsets.UTF_8);
    }
  }

  @NonNull
  private static String readInitScript() {
    return ResourceUtils.readAssets2String(getCommonAsset("androidide.init.gradle"));
  }

}
