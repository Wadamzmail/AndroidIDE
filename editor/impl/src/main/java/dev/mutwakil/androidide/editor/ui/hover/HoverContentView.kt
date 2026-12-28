package dev.mutwakil.androidide.editor.ui.hover

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.core.widget.TextViewCompat
import dev.mutwakil.androidide.lsp.models.Documentation
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.SectionKind
import dev.mutwakil.androidide.resources.R
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.movement.MovementMethodPlugin

/**
 * The quick documentation as Android Studio lays it out: the signature, the text, a table of what the
 * block tags say, and the class or package that holds the declaration.
 */
@SuppressLint("ViewConstructor")
internal class HoverContentView(
	context: Context,
	scheme: EditorColorScheme,
	private val codeTypeface: Typeface,
) : ScrollView(context) {
	// The default schemes have a transparent background, which lets the screen behind the editor through.
	private val background = ColorUtils.setAlphaComponent(scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND), 0xFF)
	private val textColor = scheme.getColor(EditorColorScheme.TEXT_NORMAL)
	private val mutedColor = blend(0.6f)
	private val lineColor = blend(0.2f)
	private val highlighter = CodeHighlighter(scheme)
	private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

	private val markwon =
		Markwon
			.builder(context)
			// Links are shown as text; none may lead out of the IDE.
			.usePlugin(MovementMethodPlugin.none())
			.usePlugin(
				object : AbstractMarkwonPlugin() {
					override fun configureTheme(builder: MarkwonTheme.Builder) {
						builder
							.codeTypeface(codeTypeface)
							.codeBlockTypeface(codeTypeface)
							.codeTextColor(blend(0.9f))
							.codeBackgroundColor(blend(0.1f))
							.codeBlockBackgroundColor(blend(0.08f))
							.linkColor(textColor)
							.isLinkUnderlined(false)
							.thematicBreakColor(lineColor)
							.blockMargin(dp(16))
					}

					override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
						builder.syntaxHighlight { language, code -> highlighter.highlight(code, language) }
					}
				},
			).build()

	init {
		setBackground(
			GradientDrawable().apply {
				setColor(blend(0.05f))
				setStroke(dp(1), lineColor)
				cornerRadius = dp(8).toFloat()
			},
		)
		clipToOutline = true
		isVerticalScrollBarEnabled = true
		// Leaves the border visible beside the lines that span the whole width.
		setPadding(dp(1), dp(1), dp(1), dp(1))
		addView(content, MATCH_PARENT, WRAP_CONTENT)
	}

	fun show(full: Hover) {
		val hover = full.shortened()
		content.removeAllViews()
		if (hover.signature.isNotBlank()) {
			add(text(CODE_SIZE).apply {
				typeface = codeTypeface
				text = highlighter.highlight(hover.signature, hover.language)
			})
		}
		if (!hover.documentation.isEmpty) {
			if (hover.signature.isNotBlank()) addLine()
			addDocumentation(hover.documentation)
		}
		hover.container?.let {
			addLine()
			add(containerRow(it))
		}
		scrollTo(0, 0)
	}

	fun showMessage(
		@StringRes message: Int,
	) {
		content.removeAllViews()
		add(
			text(BODY_SIZE).apply {
				setTextColor(mutedColor)
				setText(message)
			},
		)
	}

	/** Views are made and measured on the main thread, and what a language server sends can have any size. */
	private fun Hover.shortened(): Hover {
		var left = MAX_LENGTH

		fun cut(text: String): String {
			val shown = if (text.length <= left) text else text.take(left) + "…"
			left -= minOf(left, text.length)
			return shown
		}

		return copy(
			signature = cut(signature),
			documentation =
				Documentation(
					cut(documentation.description),
					documentation.sections.mapNotNull { section ->
						val entries = section.entries.asSequence().takeWhile { left > 0 }.map(::cut).toList()
						if (entries.isEmpty()) null else section.copy(entries = entries)
					},
				),
		)
	}

	private fun addDocumentation(documentation: Documentation) {
		if (documentation.description.isNotBlank()) {
			add(text(BODY_SIZE).also { markwon.setMarkdown(it, documentation.description) })
		}
		if (documentation.sections.isEmpty()) return
		val table = TableLayout(context).apply { setColumnShrinkable(1, true) }
		for (section in documentation.sections) {
			table.addView(
				TableRow(context).apply {
					addView(
						text(BODY_SIZE).apply {
							setTextColor(mutedColor)
							setText(labelOf(section.kind))
							setPaddingRelative(0, 0, dp(12), dp(6))
						},
					)
					addView(
						text(BODY_SIZE).apply {
							setPaddingRelative(0, 0, 0, dp(6))
							// Two spaces and a line break keep entries together, unlike a paragraph.
							markwon.setMarkdown(this, section.entries.joinToString("  \n"))
						},
					)
				},
			)
		}
		add(table)
	}

	private fun containerRow(container: String): View =
		text(CONTAINER_SIZE).apply {
			setTextColor(mutedColor)
			text = container
			gravity = Gravity.CENTER_VERTICAL
			val icon = AppCompatResources.getDrawable(context, R.drawable.ic_package)?.mutate()
			val size = (textSize * 1.3f).toInt()
			icon?.setBounds(0, 0, size, size)
			setCompoundDrawablesRelative(icon, null, null, null)
			compoundDrawablePadding = dp(6)
			TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(mutedColor))
		}

	private fun text(sizeSp: Float): TextView =
		TextView(context).apply {
			setTextColor(textColor)
			setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
			// Signatures and identifiers are read left to right in every language.
			textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
			setLineSpacing(0f, 1.1f)
		}

	private fun add(view: View) {
		val params = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
		params.setMargins(dp(12), dp(8), dp(12), dp(8))
		content.addView(view, params)
	}

	private fun addLine() {
		content.addView(View(context).apply { setBackgroundColor(lineColor) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
	}

	@StringRes
	private fun labelOf(kind: SectionKind): Int =
		when (kind) {
			SectionKind.DEPRECATED -> R.string.doc_section_deprecated
			SectionKind.RECEIVER -> R.string.doc_section_receiver
			SectionKind.PARAMETERS -> R.string.doc_section_parameters
			SectionKind.PROPERTIES -> R.string.doc_section_properties
			SectionKind.RETURNS -> R.string.doc_section_returns
			SectionKind.THROWS -> R.string.doc_section_throws
			SectionKind.SAMPLES -> R.string.doc_section_samples
			SectionKind.SEE_ALSO -> R.string.doc_section_see_also
			SectionKind.SINCE -> R.string.doc_section_since
			SectionKind.AUTHORS -> R.string.doc_section_authors
		}

	private fun blend(amount: Float): Int = ColorUtils.blendARGB(background, textColor, amount)

	private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt().coerceAtLeast(1)

	private companion object {
		/** Characters. The longest comments of the SDK's classes have about 50000, and are cut. */
		const val MAX_LENGTH = 20_000
		const val CODE_SIZE = 13f
		const val BODY_SIZE = 14f
		const val CONTAINER_SIZE = 12f
	}
}
