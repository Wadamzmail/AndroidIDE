package dev.mutwakil.androidide.layouteditor.editor.convert

import android.content.Context
import dev.mutwakil.androidide.layouteditor.utils.FileUtil
import dev.mutwakil.androidide.layouteditor.utils.InvokeUtil
import org.json.JSONObject
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

class ConvertImportedXml(private val xml: String?) {

    fun getXmlConverted(context: Context): String? {
        if (xml == null || !isWellFormed(xml)) return null

        return try {
            val classes = JSONObject(FileUtil.readFromAsset("widgetclasses.json", context))
            TAG_NAME.replace(xml) { match ->
                val (bracket, tag) = match.destructured
                bracket + (designClassOf(tag, classes) ?: tag)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * The editor's class for [tag]. A tag with a package has one only if that is the class it stands
     * for: `com.example.Button` is not the framework's `Button`.
     */
    private fun designClassOf(tag: String, classes: JSONObject): String? {
        val designClass = classes.optString(tag.substringAfterLast('.')).ifEmpty { return null }
        val isSameClass =
            '.' !in tag ||
                tag == designClass ||
                tag == InvokeUtil.getSuperClassName(designClass) ||
                tag == "androidx.appcompat.widget.Toolbar"
        return designClass.takeIf { isSameClass }
    }

    private fun isWellFormed(xml: String): Boolean {
        try {
            val factory = DocumentBuilderFactory.newInstance()
            val builder = factory.newDocumentBuilder()
            val source = InputSource(StringReader(xml))
            builder.parse(source)
            return true
        } catch (e: Exception) {
            return false
        }
    }

    private companion object {
        val TAG_NAME = Regex("(</?)([^\\s/>!?]+)")
    }
}
