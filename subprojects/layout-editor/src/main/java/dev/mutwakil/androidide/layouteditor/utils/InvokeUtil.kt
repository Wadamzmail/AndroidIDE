package dev.mutwakil.androidide.layouteditor.utils

import android.content.Context
import android.view.View
import dev.mutwakil.androidide.layouteditor.R.mipmap
import java.lang.reflect.InvocationTargetException

object InvokeUtil {
  @JvmStatic
  fun createView(className: String, context: Context): Any? {
    try {
      val clazz = Class.forName(className)
      val constructor = clazz.getConstructor(Context::class.java)
      return constructor.newInstance(context)
    } catch (e: ClassNotFoundException) {
      e.printStackTrace()
    } catch (e: NoSuchMethodException) {
      e.printStackTrace()
    } catch (e: InstantiationException) {
      e.printStackTrace()
    } catch (e: InvocationTargetException) {
      e.printStackTrace()
    } catch (e: IllegalAccessException) {
      e.printStackTrace()
    }

    return null
  }

  /** Creates the view of a layout tag, which leaves out the package of the framework's widgets. */
  @JvmStatic
  fun createViewForTag(tag: String, context: Context): View? {
    if ('.' in tag) return createView(tag, context) as? View
    return FRAMEWORK_PACKAGES.firstNotNullOfOrNull { createView(it + tag, context) as? View }
  }

  private val FRAMEWORK_PACKAGES = listOf("android.widget.", "android.view.", "android.webkit.")

  @JvmStatic
  fun invokeMethod(
    methodName: String, className: String, target: View, value: String, context: Context
  ) {
    try {
      val clazz = Class.forName("dev.mutwakil.androidide.layouteditor.editor.callers.$className")
      val method =
        clazz.getMethod(methodName, View::class.java, String::class.java, Context::class.java)
      method.invoke(clazz, target, value, context)
    } catch (e: ClassNotFoundException) {
      e.printStackTrace()
    } catch (e: NoSuchMethodException) {
      e.printStackTrace()
    } catch (e: InvocationTargetException) {
      e.printStackTrace()
    } catch (e: IllegalAccessException) {
      e.printStackTrace()
    }
  }

  @JvmStatic
  fun getMipmapId(name: String): Int {
    try {
      val cls = mipmap::class.java
      val field = cls.getField(name)
      return field.getInt(cls)
    } catch (e: NoSuchFieldException) {
      e.printStackTrace()
    } catch (e: IllegalAccessException) {
      e.printStackTrace()
    }

    return 0
  }

  @JvmStatic
  fun getSuperClassName(clazz: String): String? {
    return try {
      Class.forName(clazz).superclass.name
    } catch (e: ClassNotFoundException) {
      null
    }
  }
}
