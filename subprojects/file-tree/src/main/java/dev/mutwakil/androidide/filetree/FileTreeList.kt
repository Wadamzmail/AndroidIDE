package dev.mutwakil.androidide.filetree

import android.content.Context
import android.graphics.Typeface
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
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import dev.mutwakil.androidide.filetree.databinding.FileTreeRowBinding
import dev.mutwakil.androidide.resources.R.string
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
		private val measure by lazy { FileTreeRowBinding.inflate(LayoutInflater.from(context), this, false) }
		private var widestRow = 0
		private var selected: String? = null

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

		fun show(
			rows: List<FileTreeRow>,
			whenShown: () -> Unit = {},
		) {
			adapter.submitList(rows) {
				widestRow = rows.maxOfOrNull(::widthOf) ?: 0
				requestLayout()
				whenShown()
			}
		}

		/** Marks the row of the node with [id], and no other. */
		fun select(id: String?) {
			if (id == selected) return
			val changed = setOf(selected, id)
			selected = id
			adapter.currentList.forEachIndexed { i, row -> if (row.node.id in changed) adapter.notifyItemChanged(i, SELECTION) }
		}

		fun scrollTo(id: String) {
			val position = adapter.currentList.indexOfFirst { it.node.id == id }
			if (position == -1) return
			val first = layoutManager.findFirstCompletelyVisibleItemPosition()
			val last = layoutManager.findLastCompletelyVisibleItemPosition()
			if (position !in first..last) layoutManager.scrollToPositionWithOffset(position, height / 3)
		}

		/** A list cannot tell how wide the rows are that it does not show, so they are measured by their texts. */
		private fun widthOf(row: FileTreeRow): Int {
			fun TextView.widthOf(text: String) = ceil(paint.measureText(text)).toInt()
			val name = if (row.node.isBold) measure.name.apply { setTypeface(null, Typeface.BOLD) } else measure.name.apply { setTypeface(null, Typeface.NORMAL) }
			val note = row.node.note?.let { measure.note.widthOf("($it)") + textGap } ?: 0
			return indent * row.depth + 2 * iconSize + iconGap + textGap + name.widthOf(row.node.name) + note + rowPadding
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

			private fun node() = adapter.currentList.getOrNull(bindingAdapterPosition)?.node

			fun bind(row: FileTreeRow) {
				val node = row.node
				itemView.updatePaddingRelative(start = indent * row.depth)
				binding.chevron.isInvisible = !node.isExpandable
				binding.chevron.setImageResource(if (row.isExpanded) R.drawable.file_tree_chevron_down else R.drawable.file_tree_chevron_right)
				binding.icon.setImageResource(node.icon)
				binding.name.text = node.name
				binding.name.setTypeface(null, if (node.isBold) Typeface.BOLD else Typeface.NORMAL)
				binding.note.isVisible = node.note != null
				binding.note.text = node.note?.let { "($it)" }
				val state = if (row.isExpanded) string.file_tree_expanded else string.file_tree_collapsed
				ViewCompat.setStateDescription(itemView, if (node.isExpandable) context.getString(state) else null)
				bindSelection(node)
			}

			fun bindSelection(node: FileTreeNode) {
				itemView.isActivated = node.id == selected
			}
		}

		private inner class Adapter : ListAdapter<FileTreeRow, Row>(DIFF) {
			override fun onCreateViewHolder(
				parent: ViewGroup,
				viewType: Int,
			) = Row(FileTreeRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

			override fun onBindViewHolder(
				holder: Row,
				position: Int,
			) = holder.bind(getItem(position))

			override fun onBindViewHolder(
				holder: Row,
				position: Int,
				payloads: List<Any>,
			) {
				if (payloads.isNotEmpty() && payloads.all { it === SELECTION }) holder.bindSelection(getItem(position).node) else holder.bind(getItem(position))
			}
		}

		private companion object {
			val SELECTION = Any()

			val DIFF =
				object : DiffUtil.ItemCallback<FileTreeRow>() {
					override fun areItemsTheSame(
						oldItem: FileTreeRow,
						newItem: FileTreeRow,
					) = oldItem.node.id == newItem.node.id

					override fun areContentsTheSame(
						oldItem: FileTreeRow,
						newItem: FileTreeRow,
					) = oldItem == newItem
				}
		}
	}
