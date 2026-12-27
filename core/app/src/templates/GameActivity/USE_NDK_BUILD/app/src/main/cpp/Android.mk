 # For more information about using Android.mk:
# https://developer.android.com/ndk/guides/android_mk

LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

# Module name — must match the name used in Java/Kotlin when loading:
# System.loadLibrary("myapplication")
LOCAL_MODULE := myapplication

# Source files
LOCAL_SRC_FILES := \
    main.cpp \
    AndroidOut.cpp \
    Renderer.cpp \
    Shader.cpp \
    TextureAsset.cpp \
    Utility.cpp

# Add additional include directories if needed, e.g.:
# LOCAL_C_INCLUDES += $(LOCAL_PATH)/include

# Add libraries to link against
LOCAL_LDLIBS := -llog -landroid -lEGL -lGLESv3 -ljnigraphics

# Force linker to keep the JNI entry point for GameActivity
LOCAL_LDFLAGS += -u Java_com_google_androidgamesdk_GameActivity_initializeNativeCode

# Include the prebuilt game-activity static library (from Google’s Game SDK)
# Adjust the path if needed depending on where the library is located.
# Example path if you have imported the GameActivity SDK:
# $(call import-add-path, $(NDK_PROJECT_PATH)/../game-activity/prebuilt)
# $(call import-module, game-activity)
# If you have a static lib file instead, link it directly:
# LOCAL_STATIC_LIBRARIES := game-activity_static

include $(BUILD_SHARED_LIBRARY)

# Uncomment if using prebuilt static library for game-activity
# include $(PREBUILT_STATIC_LIBRARY)