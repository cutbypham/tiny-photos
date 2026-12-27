package com.cutbypham.tinyphotos

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class RiverAdapter(
    private val loader: ThumbLoader,
    private val onClick: (position: Int) -> Unit
) : RecyclerView.Adapter<RiverAdapter.TileHolder>() {

    var items: List<MediaItem> = emptyList()
    var columnWidthPx: Int = 360

    class TileHolder(
        val root: FrameLayout,
        val image: ImageView,
        val badge: TextView
    ) : RecyclerView.ViewHolder(root)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TileHolder {
        val ctx = parent.context
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.parseColor("#161616"))
            layoutParams = ViewGroup.MarginLayoutParams(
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

        val dp = ctx.resources.displayMetrics.density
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

        return TileHolder(root, image, badge).also { holder ->
            root.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onClick(pos)
            }
        }
    }

    override fun onBindViewHolder(holder: TileHolder, position: Int) {
        val item = items[position]
        val tileHeight = (columnWidthPx * item.heightRatio).toInt().coerceAtLeast(100)

        val lp = holder.root.layoutParams
        if (lp.height != tileHeight) {
            lp.height = tileHeight
            holder.root.layoutParams = lp
        }

        if (item.isVideo && item.durationMs > 0) {
            holder.badge.text = item.formattedDuration()
            holder.badge.visibility = TextView.VISIBLE
        } else {
            holder.badge.visibility = TextView.GONE
        }

        loader.loadThumb(holder.image, item, columnWidthPx)
    }

    override fun onViewRecycled(holder: TileHolder) {
        loader.cancel(holder.image)
        holder.image.setImageBitmap(null)
    }
}
