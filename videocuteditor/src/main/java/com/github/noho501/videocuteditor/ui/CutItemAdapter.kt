package com.github.noho501.videocuteditor.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Outline
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.github.noho501.videocuteditor.R
import com.github.noho501.videocuteditor.databinding.ItemVideoCutBinding
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.ui.bookend.BookendLabels
import com.github.noho501.videocuteditor.validation.VideoCutFormatting
import kotlin.math.abs

/**
 * Multi-section RecyclerView adapter for the highlight editor list:
 * optional Intro row (section 0), reorderable highlight Cuts with swipe-to-reveal Delete
 * (section 1), and optional Outro row (section 2).
 */
internal class CutItemAdapter(
    private val onSelectCut: (Int) -> Unit,
    private val onDeleteCut: (Int) -> Unit,
    private val onEditBookend: (isIntro: Boolean) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed interface Row {
        data class Bookend(
            val isIntro: Boolean,
            val config: VideoBookendConfiguration?,
            val thumbnail: Bitmap?,
        ) : Row

        data class Cut(val item: CutListItem) : Row
    }

    private val rows = mutableListOf<Row>()
    private var compactRowHeightPx: Int? = null
    private var hasIntroRow: Boolean = false
    private var openSwipeHolder: CutViewHolder? = null

    fun setRowHeightPx(heightPx: Int) {
        if (compactRowHeightPx == heightPx) return
        compactRowHeightPx = heightPx
        notifyDataSetChanged()
    }

    fun closeOpenSwipe(animated: Boolean = true) {
        openSwipeHolder?.closeSwipe(animated)
        openSwipeHolder = null
    }

    fun adapterPositionForCut(cutIndex: Int): Int = cutIndex + if (hasIntroRow) 1 else 0

    private fun cutIndexForAdapterPosition(adapterPosition: Int): Int? {
        rows.getOrNull(adapterPosition) as? Row.Cut ?: return null
        return adapterPosition - if (hasIntroRow) 1 else 0
    }

    fun submitList(
        cuts: List<VideoCut>,
        selectedIndex: Int?,
        introEnabled: Boolean,
        introConfig: VideoBookendConfiguration?,
        introThumbnail: Bitmap?,
        outroEnabled: Boolean,
        outroConfig: VideoBookendConfiguration?,
        outroThumbnail: Bitmap?,
    ) {
        openSwipeHolder?.closeSwipe(animated = false)
        openSwipeHolder = null
        hasIntroRow = introEnabled
        rows.clear()
        if (introEnabled) {
            rows += Row.Bookend(isIntro = true, config = introConfig, thumbnail = introThumbnail)
        }
        cuts.forEachIndexed { index, cut ->
            rows += Row.Cut(CutListItem(index = index, cut = cut, selected = index == selectedIndex))
        }
        if (outroEnabled) {
            rows += Row.Bookend(isIntro = false, config = outroConfig, thumbnail = outroThumbnail)
        }
        notifyDataSetChanged()
    }

    fun updateCutRow(cutIndex: Int, cut: VideoCut, selected: Boolean) {
        val adapterPos = adapterPositionForCut(cutIndex)
        if (adapterPos !in rows.indices || rows[adapterPos] !is Row.Cut) return
        rows[adapterPos] = Row.Cut(CutListItem(index = cutIndex, cut = cut, selected = selected))
        notifyItemChanged(adapterPos)
    }

    fun moveCutLocally(fromCutIndex: Int, toCutIndex: Int) {
        val fromPos = adapterPositionForCut(fromCutIndex)
        val toPos = adapterPositionForCut(toCutIndex)
        if (fromPos !in rows.indices || toPos !in rows.indices) return
        if (rows[fromPos] !is Row.Cut || rows[toPos] !is Row.Cut) return
        val moved = rows.removeAt(fromPos)
        rows.add(toPos, moved)
        notifyItemMoved(fromPos, toPos)
    }

    fun removeCutLocally(cutIndex: Int) {
        openSwipeHolder = null
        val pos = adapterPositionForCut(cutIndex)
        if (pos !in rows.indices || rows[pos] !is Row.Cut) return
        rows.removeAt(pos)
        notifyItemRemoved(pos)
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is Row.Bookend -> VIEW_TYPE_BOOKEND
        is Row.Cut -> VIEW_TYPE_CUT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_BOOKEND -> BookendViewHolder(
                inflater.inflate(R.layout.item_video_bookend, parent, false)
            )
            else -> CutViewHolder(
                ItemVideoCutBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Bookend -> (holder as BookendViewHolder).bind(row, compactRowHeightPx) { isIntro ->
                closeOpenSwipe()
                onEditBookend(isIntro)
            }
            is Row.Cut -> (holder as CutViewHolder).bind(
                item = row.item,
                rowHeightPx = compactRowHeightPx,
                onWillOpen = { opening ->
                    if (openSwipeHolder !== opening) {
                        openSwipeHolder?.closeSwipe(animated = true)
                    }
                    openSwipeHolder = opening
                },
                onClosed = { closed ->
                    if (openSwipeHolder === closed) {
                        openSwipeHolder = null
                    }
                },
                hasAnotherOpenSwipe = { self ->
                    openSwipeHolder != null && openSwipeHolder !== self
                },
                closeOtherSwipe = {
                    openSwipeHolder?.closeSwipe(animated = true)
                    openSwipeHolder = null
                },
                onSelectAdapterPosition = { adapterPos ->
                    cutIndexForAdapterPosition(adapterPos)?.let(onSelectCut)
                },
                onDeleteAdapterPosition = { adapterPos ->
                    cutIndexForAdapterPosition(adapterPos)?.let(onDeleteCut)
                },
            )
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is CutViewHolder) {
            holder.closeSwipe(animated = false)
            if (openSwipeHolder === holder) openSwipeHolder = null
        }
    }

    override fun getItemCount(): Int = rows.size

    fun attachTouchGestures(
        recyclerView: RecyclerView,
        onMove: (fromCutIndex: Int, toCutIndex: Int) -> Unit,
        onDragFinished: () -> Unit,
    ): ItemTouchHelper {
        // Drag-to-reorder only; swipe-to-reveal Delete is handled inline by CutViewHolder
        // so swiping left reveals and holds the Delete button without auto-deleting.
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            private var dragged = false

            override fun isLongPressDragEnabled(): Boolean = true

            override fun isItemViewSwipeEnabled(): Boolean = false

            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ): Int {
                // Intro and Outro rows cannot be reordered.
                if (viewHolder !is CutViewHolder) {
                    return makeMovementFlags(0, 0)
                }
                return super.getMovementFlags(recyclerView, viewHolder)
            }

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    closeOpenSwipe(animated = true)
                }
            }

            override fun canDropOver(
                recyclerView: RecyclerView,
                current: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean = current is CutViewHolder && target is CutViewHolder

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                if (viewHolder !is CutViewHolder || target !is CutViewHolder) return false
                val fromPos = viewHolder.bindingAdapterPosition
                val toPos = target.bindingAdapterPosition
                if (fromPos == RecyclerView.NO_POSITION || toPos == RecyclerView.NO_POSITION) return false
                val fromCut = cutIndexForAdapterPosition(fromPos) ?: return false
                val toCut = cutIndexForAdapterPosition(toPos) ?: return false
                dragged = true
                moveCutLocally(fromCut, toCut)
                onMove(fromCut, toCut)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                if (dragged) {
                    dragged = false
                    onDragFinished()
                }
            }
        }

        return ItemTouchHelper(callback).also { it.attachToRecyclerView(recyclerView) }
    }

    private class BookendViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardContainer: LinearLayout = itemView.findViewById(R.id.bookendCardContainer)
        private val thumbnailView: ImageView = itemView.findViewById(R.id.bookendThumbnail)
        private val titleText: TextView = itemView.findViewById(R.id.bookendTitleText)
        private val subtitleText: TextView = itemView.findViewById(R.id.bookendSubtitleText)
        private val editBadge: TextView = itemView.findViewById(R.id.bookendEditBadge)

        init {
            val radius = 8f * itemView.resources.displayMetrics.density
            thumbnailView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
        }

        fun bind(
            row: Row.Bookend,
            rowHeightPx: Int?,
            onEditBookend: (Boolean) -> Unit,
        ) {
            if (rowHeightPx != null && itemView.layoutParams.height != rowHeightPx) {
                itemView.layoutParams = itemView.layoutParams.apply { height = rowHeightPx }
            }
            val ctx = itemView.context
            val config = row.config
            if (config == null) {
                cardContainer.setBackgroundResource(R.drawable.vce_bg_cut_card)
                titleText.setText(
                    if (row.isIntro) R.string.vce_bookend_add_intro else R.string.vce_bookend_add_outro
                )
                subtitleText.isVisible = false
                editBadge.isVisible = false
                thumbnailView.clipToOutline = false
                thumbnailView.scaleType = ImageView.ScaleType.CENTER_INSIDE
                thumbnailView.setImageResource(R.drawable.vce_ic_plus_rectangle)
            } else {
                val validated = config.validated()
                cardContainer.setBackgroundResource(R.drawable.vce_bg_bookend_card_configured)
                titleText.setText(
                    if (row.isIntro) R.string.vce_bookend_intro else R.string.vce_bookend_outro
                )
                subtitleText.isVisible = true
                subtitleText.text = ctx.getString(
                    R.string.vce_bookend_summary_template_duration,
                    BookendLabels.label(ctx, validated.template),
                    VideoCutFormatting.durationSeconds(validated.duration),
                )
                editBadge.isVisible = true
                if (row.thumbnail != null && !row.thumbnail.isRecycled) {
                    thumbnailView.clipToOutline = true
                    thumbnailView.scaleType = ImageView.ScaleType.CENTER_CROP
                    thumbnailView.setImageBitmap(row.thumbnail)
                } else {
                    thumbnailView.clipToOutline = false
                    thumbnailView.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    thumbnailView.setImageResource(R.drawable.vce_ic_plus_rectangle)
                }
            }
            itemView.setOnClickListener { onEditBookend(row.isIntro) }
        }
    }

    private class CutViewHolder(
        private val binding: ItemVideoCutBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private val density = binding.root.resources.displayMetrics.density
        private val touchSlop = ViewConfiguration.get(binding.root.context).scaledTouchSlop
        private val gapPx = 6f * density
        private val fallbackDeleteWidthPx = 78f * density
        private var isOpen = false

        private fun deleteWidthPx(): Float =
            binding.deleteActionButton.width.takeIf { it > 0 }?.toFloat() ?: fallbackDeleteWidthPx

        private fun maxSwipeWidthPx(): Float = deleteWidthPx() + gapPx

        private fun applyTranslation(dx: Float) {
            val maxSwipe = maxSwipeWidthPx()
            val clampedDx = dx.coerceIn(-maxSwipe, 0f)
            val progress = abs(clampedDx) / maxSwipe
            val deleteW = deleteWidthPx()
            binding.cardContainer.translationX = clampedDx
            binding.deleteActionButton.translationX = (1f - progress) * deleteW
            binding.deleteActionButton.visibility = if (progress > 0.001f) View.VISIBLE else View.INVISIBLE
        }

        fun closeSwipe(animated: Boolean) {
            isOpen = false
            val hiddenX = deleteWidthPx()
            binding.cardContainer.animate().cancel()
            binding.deleteActionButton.animate().cancel()
            if (animated) {
                binding.cardContainer.animate()
                    .translationX(0f)
                    .setDuration(SWIPE_ANIM_MS)
                    .start()
                binding.deleteActionButton.animate()
                    .translationX(hiddenX)
                    .setDuration(SWIPE_ANIM_MS)
                    .withEndAction {
                        if (!isOpen) {
                            binding.deleteActionButton.visibility = View.INVISIBLE
                        }
                    }
                    .start()
            } else {
                binding.cardContainer.translationX = 0f
                binding.deleteActionButton.translationX = hiddenX
                binding.deleteActionButton.visibility = View.INVISIBLE
            }
        }

        private fun openSwipe() {
            isOpen = true
            val maxSwipe = maxSwipeWidthPx()
            binding.cardContainer.animate().cancel()
            binding.deleteActionButton.animate().cancel()
            binding.deleteActionButton.visibility = View.VISIBLE
            binding.cardContainer.animate()
                .translationX(-maxSwipe)
                .setDuration(SWIPE_ANIM_MS)
                .start()
            binding.deleteActionButton.animate()
                .translationX(0f)
                .setDuration(SWIPE_ANIM_MS)
                .start()
        }

        @SuppressLint("ClickableViewAccessibility")
        fun bind(
            item: CutListItem,
            rowHeightPx: Int?,
            onWillOpen: (CutViewHolder) -> Unit,
            onClosed: (CutViewHolder) -> Unit,
            hasAnotherOpenSwipe: (CutViewHolder) -> Boolean,
            closeOtherSwipe: () -> Unit,
            onSelectAdapterPosition: (Int) -> Unit,
            onDeleteAdapterPosition: (Int) -> Unit,
        ) {
            if (rowHeightPx != null && binding.root.layoutParams.height != rowHeightPx) {
                binding.root.layoutParams = binding.root.layoutParams.apply { height = rowHeightPx }
            }
            closeSwipe(animated = false)
            binding.item = item
            binding.executePendingBindings()

            binding.deleteActionButton.setOnClickListener {
                closeSwipe(animated = false)
                onClosed(this)
                val adapterPos = bindingAdapterPosition
                if (adapterPos != RecyclerView.NO_POSITION) {
                    onDeleteAdapterPosition(adapterPos)
                }
            }

            var downRawX = 0f
            var downRawY = 0f
            var startTranslationX = 0f
            var isHorizontalSwipe = false
            var isVerticalScroll = false

            binding.cardContainer.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startTranslationX = view.translationX
                        isHorizontalSwipe = false
                        isVerticalScroll = false
                        view.animate().cancel()
                        binding.deleteActionButton.animate().cancel()
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (!isHorizontalSwipe && !isVerticalScroll) {
                            if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                                // Only start horizontal swipe when moving left to open, or moving right while already open.
                                if (dx < 0f || isOpen) {
                                    isHorizontalSwipe = true
                                    view.parent?.requestDisallowInterceptTouchEvent(true)
                                    if (dx < 0f && hasAnotherOpenSwipe(this)) {
                                        closeOtherSwipe()
                                    }
                                }
                            } else if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                                isVerticalScroll = true
                            }
                        }
                        if (isHorizontalSwipe) {
                            applyTranslation(startTranslationX + dx)
                            true
                        } else {
                            false
                        }
                    }

                    MotionEvent.ACTION_UP -> {
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        if (isHorizontalSwipe) {
                            val maxSwipe = maxSwipeWidthPx()
                            val newDx = (startTranslationX + (event.rawX - downRawX)).coerceIn(-maxSwipe, 0f)
                            val shouldOpen = if (startTranslationX == 0f) {
                                newDx < -maxSwipe * 0.15f
                            } else {
                                newDx <= -maxSwipe * 0.85f
                            }
                            if (shouldOpen) {
                                openSwipe()
                                onWillOpen(this)
                            } else {
                                closeSwipe(animated = true)
                                onClosed(this)
                            }
                            true
                        } else if (!isVerticalScroll) {
                            // Tapping an open row (or tapping while another row is open) smoothly closes it first.
                            if (isOpen) {
                                closeSwipe(animated = true)
                                onClosed(this)
                            } else if (hasAnotherOpenSwipe(this)) {
                                closeOtherSwipe()
                            } else {
                                val adapterPos = bindingAdapterPosition
                                if (adapterPos != RecyclerView.NO_POSITION) {
                                    onSelectAdapterPosition(adapterPos)
                                }
                            }
                            true
                        } else {
                            false
                        }
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        if (isOpen) openSwipe() else closeSwipe(animated = true)
                        false
                    }

                    else -> false
                }
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_BOOKEND = 0
        private const val VIEW_TYPE_CUT = 1
        private const val SWIPE_ANIM_MS = 200L
    }
}
