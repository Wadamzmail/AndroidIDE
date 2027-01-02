package dev.mutwakil.androidide.filetree

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updatePaddingRelative
import androidx.recyclerview.widget.AdapterListUpdateCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.mutwakil.androidide.filetree.databinding.FileTreeRowBinding
import dev.mutwakil.androidide.resources.R.string
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/** Shows the rows of a [FileTree]. It scrolls to the side if some of them are wider than it. */
class FileTreeList
	@JvmOverloads
	constructor(
		context: Context,
		attrs: AttributeSet? = null,
	) : HorizontalScrollView(context, attrs) {
		var onClick: (FileTreeNode) -> Unit = {}
		var onLongClick: (FileTreeNode) -> Unit = {}

		private val adapter = Adapter()
		private val layoutManager = LinearLayoutManager(context)
		private val rows = RecyclerView(context)
		private val widths = RowWidths()
		private val main = Handler(Looper.getMainLooper())
		private val requests = AtomicInteger()

		/** The rows that are shown last, which only the background thread uses. */
		private var prepared = emptyList<FileTreeRow>()

		/** The positions of the rows that are shown, by the ids of their nodes. */
		private var positions = emptyMap<String, Int>()
		private var widestRow = 0
		private var selected: String? = null
		private var loading = emptySet<String>()
		private var colors = emptyMap<File, Int>()

		init {
			isHorizontalScrollBarEnabled = false
			rows.layoutManager = layoutManager
			rows.adapter = adapter
			rows.itemAnimator = null
			rows.clipToPadding = false
			val padding = resources.getDimensionPixelSize(R.dimen.file_tree_text_gap)
			rows.setPaddingRelative(padding, padding, padding, padding)
			addView(rows, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
		}

		/**
		 * Shows [rows] soon. All that takes longer with more rows is done in the background. If others are to be shown
		 * before that is over, these are left out, and [whenShown] is not called.
		 */
		fun show(
			rows: List<FileTreeRow>,
			whenShown: () -> Unit = {},
		) {
			val request = requests.incrementAndGet()
			BACKGROUND.execute {
				if (request != requests.get()) return@execute
				val changes = RowChanges(prepared, rows)
				val widest = rows.maxOfOrNull(widths::of) ?: 0
				val positions = HashMap<String, Int>(rows.size * 2)
				rows.forEachIndexed { i, row -> positions[row.node.id] = i }
				if (request != requests.get()) return@execute
				prepared = rows
				// Each of these has to be shown, as the next changes go on from it
				main.post {
					adapter.rows = rows
					this.positions = positions
					changes.tell(AdapterListUpdateCallback(adapter))
					if (widest != widestRow) {
						widestRow = widest
						requestLayout()
					}
					whenShown()
				}
			}
		}

		/** Marks the row of the node with [id], and no other. */
		fun select(id: String?) {
			if (id == selected) return
			val changed = listOfNotNull(selected, id)
			selected = id
			for (node in changed) positions[node]?.let { adapter.notifyItemChanged(it, STATE) }
		}

		/** Gives the names of these files other colors, and all others their own again. */
		fun showColors(colors: Map<File, Int>) {
			if (colors == this.colors) return
			this.colors = colors
			// Only the rows that are on the screen are done again
			adapter.notifyItemRangeChanged(0, adapter.itemCount, STATE)
		}

		/** Marks the rows of the nodes with [ids], and no others, as being opened. */
		fun showLoading(ids: Set<String>) {
			if (ids == loading) return
			val changed = (loading - ids) + (ids - loading)
			loading = ids
			for (node in changed) positions[node]?.let { adapter.notifyItemChanged(it, STATE) }
		}

		/** Whether a row for the node with [id] is shown. */
		fun has(id: String): Boolean = id in positions

		fun scrollTo(id: String) {
			val position = positions[id] ?: return
			val first = layoutManager.findFirstCompletelyVisibleItemPosition()
			val last = layoutManager.findLastCompletelyVisibleItemPosition()
			if (position !in first..last) layoutManager.scrollToPositionWithOffset(position, height / 3)
		}

		private val indent = resources.getDimensionPixelSize(R.dimen.file_tree_indent)
		private val iconSize = resources.getDimensionPixelSize(R.dimen.file_tree_icon_size)
		private val iconGap = resources.getDimensionPixelSize(R.dimen.file_tree_icon_gap)
		private val textGap = resources.getDimensionPixelSize(R.dimen.file_tree_text_gap)
		private val rowPadding = resources.getDimensionPixelSize(R.dimen.file_tree_row_padding)

		/** Its own way is to let the child choose, but a list only knows the rows that it shows. */
		override fun measureChildWithMargins(
			child: View,
			parentWidthMeasureSpec: Int,
			widthUsed: Int,
			parentHeightMeasureSpec: Int,
			heightUsed: Int,
		) {
			val width = maxOf(MeasureSpec.getSize(parentWidthMeasureSpec), widestRow + rows.paddingLeft + rows.paddingRight)
			val height = getChildMeasureSpec(parentHeightMeasureSpec, heightUsed, child.layoutParams.height)
			child.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), height)
		}

		override fun onLayout(
			changed: Boolean,
			l: Int,
			t: Int,
			r: Int,
			b: Int,
		) {
			val before = rows.width
			super.onLayout(changed, l, t, r, b)
			// From right to left the rows begin at the side that moves when the width changes
			if (before != 0 && layoutDirection == View.LAYOUT_DIRECTION_RTL) scrollBy(rows.width - before, 0)
		}

		private inner class Row(
			val binding: FileTreeRowBinding,
		) : RecyclerView.ViewHolder(binding.root) {
			init {
				itemView.setOnClickListener { node()?.let(onClick) }
				itemView.setOnLongClickListener {
					node()?.let(onLongClick)
					true
				}
			}

			private val textColor = binding.name.currentTextColor

			/** Only made for a row that needs it. */
			private var progress: View? = null

			private fun node() = adapter.rows.getOrNull(bindingAdapterPosition)?.node

			fun bind(row: FileTreeRow) {
				val node = row.node
				itemView.updatePaddingRelative(start = indent * row.depth)
				binding.chevron.setImageResource(if (row.isExpanded) R.drawable.file_tree_chevron_down else R.drawable.file_tree_chevron_right)
				binding.icon.setImageResource(node.icon)
				binding.name.text = node.name
				binding.name.setTypeface(null, if (node.isBold) Typeface.BOLD else Typeface.NORMAL)
				binding.note.isVisible = node.note != null
				binding.note.text = node.note?.let { "($it)" }
				val state = if (row.isExpanded) string.file_tree_expanded else string.file_tree_collapsed
				ViewCompat.setStateDescription(itemView, if (node.isExpandable) context.getString(state) else null)
				bindState(node)
			}

			fun bindState(node: FileTreeNode) {
				itemView.isActivated = node.id == selected
				val isLoading = node.id in loading
				binding.chevron.isInvisible = isLoading || !node.isExpandable
				if (isLoading && progress == null) progress = binding.loading.inflate()
				progress?.isVisible = isLoading
				binding.name.setTextColor(colors[node.file] ?: textColor)
			}
		}

		private inner class Adapter : RecyclerView.Adapter<Row>() {
			var rows = emptyList<FileTreeRow>()

			override fun getItemCount() = rows.size

			override fun onCreateViewHolder(
				parent: ViewGroup,
				viewType: Int,
			) = Row(FileTreeRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

			override fun onBindViewHolder(
				holder: Row,
				position: Int,
			) = holder.bind(rows[position])

			override fun onBindViewHolder(
				holder: Row,
				position: Int,
				payloads: List<Any>,
			) {
				if (payloads.isNotEmpty() && payloads.all { it === STATE }) holder.bindState(rows[position].node) else holder.bind(rows[position])
			}
		}

		private companion object {
			val STATE = Any()

			/** One thread for all, so that the rows are shown in the order in which they came. */
			val BACKGROUND = Executors.newSingleThreadExecutor { Thread(it, "FileTreeList").apply { isDaemon = true } }
		}

		/**
		 * A list cannot tell how wide the rows are that it does not show, so they are measured by their texts. Only the
		 * background thread does that, with paints of its own.
		 */
		private inner class RowWidths {
			private val row = FileTreeRowBinding.inflate(LayoutInflater.from(context), this@FileTreeList, false)
			private val name = TextPaint(row.name.paint)
			private val note = TextPaint(row.note.paint)
			private val bold = TextPaint(row.name.apply { setTypeface(null, Typeface.BOLD) }.paint)
			private val known = HashMap<String, Int>()

			fun of(row: FileTreeRow): Int {
				val node = row.node
				val nameWidth = if (node.isBold) bold.widthOf(node.name) else known.getOrPut(node.name) { name.widthOf(node.name) }
				val noteWidth = node.note?.let { note.widthOf("($it)") + textGap } ?: 0
				if (known.size > MAX_KNOWN) known.clear()
				return indent * row.depth + 2 * iconSize + iconGap + textGap + nameWidth + noteWidth + rowPadding
			}

			private fun TextPaint.widthOf(text: String) = ceil(measureText(text)).toInt()
		}
	}

private const val MAX_KNOWN = 50_000
