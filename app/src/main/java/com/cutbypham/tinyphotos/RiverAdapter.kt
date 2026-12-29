package com.cutbypham.tinyphotos

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager

sealed class RiverRow {
    class Header(
        val label: String,
        val dayKey: Long,
        val mediaIds: List<Long>
    ) : RiverRow()

    class Media(
        val item: MediaItem,
        val mediaIndex: Int
    ) : RiverRow()
}

class RiverAdapter(
    private val loader: ThumbLoader,
    private val onClickMedia: (mediaIndex: Int, adapterPos: Int) -> Unit,
    private val onLongClickMedia: (mediaIndex: Int, adapterPos: Int) -> Unit,
    private val onToggleDay: (mediaIds: List<Long>) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var rows: List<RiverRow> = emptyList()
    var columnWidthPx: Int = 360
    val selectedIds: MutableSet<Long> = HashSet()
    var selectionMode: Boolean = false

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = when (val r = rows[position]) {
        is RiverRow.Header -> -1000L - r.dayKey
        is RiverRow.Media -> r.item.id
    }

    class TileHolder(
        val root: FrameLayout,
        val image: ImageView,
        val badge: TextView,
        val scrim: View,
        val check: TextView
    ) : RecyclerView.ViewHolder(root)

    class HeaderHolder(
        val root: LinearLayout,
        val title: TextView,
        val dayCheckWrap: FrameLayout,
        val dayCheck: TextView,
        val dayCheckBg: GradientDrawable
    ) : RecyclerView.ViewHolder(root)

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is RiverRow.Header -> TYPE_HEADER
        is RiverRow.Media -> TYPE_MEDIA
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val dp = ctx.resources.displayMetrics.density

        if (viewType == TYPE_HEADER) {
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), (10 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt())
                layoutParams = StaggeredGridLayoutManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    isFullSpan = true
                }
            }
            val title = TextView(ctx).apply {
                setTextColor(Color.parseColor("#E4E4E7"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            root.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val dayCheckBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            val size = (22 * dp).toInt()
            val dayCheck = TextView(ctx).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                background = dayCheckBg
                layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
            }
            val dayCheckWrap = FrameLayout(ctx).apply {
                addView(dayCheck)
                layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (40 * dp).toInt())
            }
            root.addView(dayCheckWrap)

            return HeaderHolder(root, title, dayCheckWrap, dayCheck, dayCheckBg).also { holder ->
                dayCheckWrap.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    val row = rows.getOrNull(pos) as? RiverRow.Header ?: return@setOnClickListener
                    onToggleDay(row.mediaIds)
                }
            }
        }

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.parseColor("#0D0D0D"))
            layoutParams = StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val image = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(image)

        val badge = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding((6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(150, 0, 0, 0))
                cornerRadius = 6 * dp
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                val m = (5 * dp).toInt()
                setMargins(m, m, m, m)
            }
        }
        root.addView(badge)

        val scrim = View(ctx).apply {
            setBackgroundColor(Color.argb(95, 0, 0, 0))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(scrim)

        val checkSize = (22 * dp).toInt()
        val check = TextView(ctx).apply {
            text = "✓"
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#38BDF8"))
            }
            layoutParams = FrameLayout.LayoutParams(
                checkSize,
                checkSize,
                Gravity.TOP or Gravity.END
            ).apply {
                val m = (6 * dp).toInt()
                setMargins(m, m, m, m)
            }
        }
        root.addView(check)

        return TileHolder(root, image, badge, scrim, check).also { holder ->
            root.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                val row = rows.getOrNull(pos) as? RiverRow.Media ?: return@setOnClickListener
                onClickMedia(row.mediaIndex, pos)
            }
            root.setOnLongClickListener {
                val pos = holder.bindingAdapterPosition
                val row = rows.getOrNull(pos) as? RiverRow.Media ?: return@setOnLongClickListener false
                onLongClickMedia(row.mediaIndex, pos)
                true
            }
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isNotEmpty()) {
            val row = rows[position]
            if (holder is HeaderHolder && row is RiverRow.Header) {
                bindHeaderSelection(holder, row)
            } else if (holder is TileHolder && row is RiverRow.Media) {
                val isSelected = selectionMode && selectedIds.contains(row.item.id)
                holder.scrim.visibility = if (isSelected) View.VISIBLE else View.GONE
                holder.check.visibility = if (isSelected) View.VISIBLE else View.GONE
            }
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindHeaderSelection(holder: HeaderHolder, row: RiverRow.Header) {
        val allDaySelected = row.mediaIds.isNotEmpty() && row.mediaIds.all { selectedIds.contains(it) }
        val dp = holder.root.context.resources.displayMetrics.density
        if (allDaySelected) {
            holder.dayCheck.text = "✓"
            holder.dayCheck.setTextColor(Color.BLACK)
            holder.dayCheckBg.setColor(Color.parseColor("#38BDF8"))
            holder.dayCheckBg.setStroke(0, Color.TRANSPARENT)
        } else {
            holder.dayCheck.text = ""
            holder.dayCheckBg.setColor(Color.TRANSPARENT)
            holder.dayCheckBg.setStroke(
                (1.5f * dp).toInt().coerceAtLeast(2),
                Color.parseColor("#52525B")
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = rows[position]
        if (holder is HeaderHolder && row is RiverRow.Header) {
            val lp = holder.root.layoutParams as? StaggeredGridLayoutManager.LayoutParams
            if (lp != null && !lp.isFullSpan) {
                lp.isFullSpan = true
                holder.root.layoutParams = lp
            }
            holder.title.text = row.label
            bindHeaderSelection(holder, row)
            return
        }

        val tile = holder as TileHolder
        val media = row as RiverRow.Media
        val item = media.item
        val tileHeight = (columnWidthPx * item.heightRatio).toInt().coerceAtLeast(100)

        val lp = tile.root.layoutParams as? StaggeredGridLayoutManager.LayoutParams
        if (lp != null) {
            if (lp.height != tileHeight || lp.isFullSpan) {
                lp.height = tileHeight
                lp.isFullSpan = false
                tile.root.layoutParams = lp
            }
        } else {
            tile.root.layoutParams = StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                tileHeight
            ).apply { isFullSpan = false }
        }

        if (item.isVideo && item.durationMs > 0) {
            tile.badge.text = item.formattedDuration()
            tile.badge.visibility = TextView.VISIBLE
        } else if (item.mimeType.equals("image/gif", ignoreCase = true)) {
            tile.badge.text = "GIF"
            tile.badge.visibility = TextView.VISIBLE
        } else {
            tile.badge.visibility = TextView.GONE
        }

        val isSelected = selectionMode && selectedIds.contains(item.id)
        tile.scrim.visibility = if (isSelected) View.VISIBLE else View.GONE
        tile.check.visibility = if (isSelected) View.VISIBLE else View.GONE

        loader.loadThumb(tile.image, item, columnWidthPx)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is TileHolder) {
            loader.cancel(holder.image)
            holder.image.setImageBitmap(null)
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_MEDIA = 1
        const val PAYLOAD_SELECTION = "sel"
    }
}
