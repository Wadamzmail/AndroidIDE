-ignorewarnings

-dontwarn **
-dontnote **
-dontobfuscate

-keep class javax.** { *; }
-keep class jdkx.** { *; }

# keep javac classes
-keep class openjdk.** { *; }

# Android builder model interfaces
-keep class com.android.** { *; }

# Tooling API classes
-keep class dev.mutwakil.androidide.tooling.** { *; }

# Builder model implementations
-keep class dev.mutwakil.androidide.builder.model.** { *; }

# Eclipse
-keep class org.eclipse.** { *; }

# JAXP
-keep class jaxp.** { *; }
-keep class org.w3c.** { *; }
-keep class org.xml.** { *; }

# Services
# ServiceLoader instantiates providers reflectively. AGP 9 no longer keeps the default constructor
# of a class kept without member rules, so name it.
-keep @com.google.auto.service.AutoService class ** {
    <init>();
}
-keepclassmembers class ** {
    @com.google.auto.service.AutoService <methods>;
}

# EventBus
-keepclassmembers class ** {
    @org.greenrobot.eventbus.Subscribe <methods>;
}
-keep enum org.greenrobot.eventbus.ThreadMode { *; }
-keepclassmembers class * extends org.greenrobot.eventbus.util.ThrowableFailureEvent {
    <init>(java.lang.Throwable);
}

# Accessed reflectively
-keep class io.github.rosemoe.sora.widget.component.EditorAutoCompletion {
    io.github.rosemoe.sora.widget.component.EditorCompletionAdapter adapter;
    int currentSelection;
}
-keep class dev.mutwakil.androidide.projects.util.StringSearch {
    packageName(java.nio.file.Path);
}
-keep class * implements org.antlr.v4.runtime.Lexer {
    <init>(...);
}
-keep class * extends dev.mutwakil.androidide.lsp.java.providers.completion.IJavaCompletionProvider {
    <init>(...);
}
-keep class dev.mutwakil.androidide.editor.api.IEditor { *; }
-keep class * extends dev.mutwakil.androidide.inflater.IViewAdapter { *; }
-keep class * extends dev.mutwakil.androidide.inflater.drawable.IDrawableParser {
    <init>(...);
    android.graphics.drawable.Drawable parse();
    android.graphics.drawable.Drawable parseDrawable();
}
-keep class dev.mutwakil.androidide.utils.DialogUtils {  public <methods>; }

# APK Metadata
-keep class dev.mutwakil.androidide.models.** { *; }
#-keep class dev.mutwakil.androidide.models.ArtifactType { *; }
#-keep class dev.mutwakil.androidide.models.MetadataElement { *; }

# Parcelable
-keepclassmembers class * implements android.os.Parcelable {
  public static final android.os.Parcelable$Creator CREATOR;
}

# Used in preferences
-keep enum org.eclipse.lemminx.dom.builder.EmptyElements { *; }
-keep enum dev.mutwakil.androidide.xml.permissions.Permission { *; }

# Lots of native methods in tree-sitter
# There are some fields as well that are accessed from native field
-keepclasseswithmembers class ** {
    native <methods>;
}

-keep class dev.mutwakil.androidide.treesitter.** { *; }

-keep class com.itsaky.androidide.treesitter.** { *; }

-keep class dev.mutwakil.androidide.** { *; }

# Retrofit 2
-dontwarn retrofit2.**
-keep class retrofit2.** { *; }

-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}

# OkHttp3
-keep class okhttp3.** { *; }
-keep interface okhttp3.** { *; }
-dontwarn okhttp3.**

# Stat uploader
-keep class dev.mutwakil.androidide.stats.** { *; }

# Gson
-keep class * extends com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer

-keepclassmembers,allowobfuscation class * {
  @com.google.gson.annotations.SerializedName <fields>;
}

## Retain generic signatures of TypeToken and its subclasses with R8 version 3.0 and higher.
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken

## Themes
-keep enum dev.mutwakil.androidide.ui.themes.IDETheme {
  *;
}

## Contributor models - deserialized with GSON
-keep class * implements dev.mutwakil.androidide.contributors.Contributor {
  *;
}

# Suppress wissing class warnings
## These are used in annotation processing process in the Java Compiler
-dontwarn sun.reflect.annotation.AnnotationParser
-dontwarn sun.reflect.annotation.AnnotationType
-dontwarn sun.reflect.annotation.EnumConstantNotPresentExceptionProxy
-dontwarn sun.reflect.annotation.ExceptionProxy

## Used in Logback. We do not need this though.
-dontwarn jakarta.servlet.ServletContainerInitializer

## These are used in JGit
## TODO(itsaky): Verify if it is safe to ignore these warnings
-dontwarn java.lang.ProcessHandle
-dontwarn java.lang.management.ManagementFactory
-dontwarn org.ietf.jgss.GSSContext
-dontwarn org.ietf.jgss.GSSCredential
-dontwarn org.ietf.jgss.GSSException
-dontwarn org.ietf.jgss.GSSManager
-dontwarn org.ietf.jgss.GSSName
-dontwarn org.ietf.jgss.Oid

## Sentry
#-keepattributes SourceFile.LineNumberTable
#-keep class io.sentry.** { *; }
#-dontwarn io.sentry.**

-keep class androidx.compose.** { *; }
-keep class androidx.lifecycle.** { *; }
-keep class androidx.activity.** { *; }
-keep class androidx.savedstate.** { *; }

## R8 Kotlin metadata workaround for Kotlin 2.3.0 compatibility
## Suppresses D8 errors when parsing kotlin metadata for StopWatch inline functions
-keep class dev.mutwakil.androidide.utils.StopWatch { *; }
-keepclassmembers class dev.mutwakil.androidide.utils.StopWatch** { *; }

-dontoptimize

# Unused code is removed, and with it the resources that only that code uses. What follows is reached by
# name, from native code or through extension points, which R8 cannot see. When you add a library like
# that, add it here: a missing rule shows only when the release build runs.

## The Compose preview runs the user's code on these, and the layout editors create their views by name.
-keep class androidx.** { *; }
-keep class com.google.android.material.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }

## The Kotlin compiler and analysis API load most of themselves by name, from XML and services.
-keep class org.jetbrains.** { *; }
-keep class com.github.benmanes.caffeine.** { *; }
-keep class com.sun.jna.** { *; }

## Terminal, code editor and grammars.
-keep class com.termux.** { *; }
-keep class io.github.rosemoe.** { *; }
-keep class org.jcodings.** { *; }
-keep class org.joni.** { *; }
-keep class org.antlr.** { *; }

## Protobuf's full runtime calls accessors by name, and its lite one reads fields by name.
-keep class com.google.protobuf.** { *; }
-keep class com.android.aapt.** { *; }
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}

## Configured or created by class name.
-keep class ch.qos.logback.** { *; }
-keep class org.slf4j.** { *; }
-keep class com.github.javaparser.** { *; }
-keep class com.google.googlejavaformat.** { *; }
-keep class com.blankj.utilcode.** { *; }
-keep class com.itsaky.androidide.** { *; }
-keep class * implements java.nio.file.spi.FileSystemProvider { *; }
-keep class * extends java.nio.charset.spi.CharsetProvider { *; }

## Plugins load parent-first through DexClassLoader, so they link against the app's copy of the
## libraries they share with it (androidx, material, kotlin, sora and slf4j are kept above).
-keep class com.google.gson.** { *; }
-keep class org.snakeyaml.engine.** { *; }
-keep class io.noties.markwon.** { *; }
-keep class io.pebbletemplates.pebble.** { *; }
-keep class org.greenrobot.eventbus.** { *; }
