package com.cutbypham.tinyphotos

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class TrashActivity : Activity() {

    private val pool = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val items = ArrayList<TrashedItem>()

    private lateinit var recycler: RecyclerView
    private lateinit var adapter: TrashAdapter
    private lateinit var countLabel: TextView
    private lateinit var emptyBtn: TextView
    private lateinit var emptyMsg: TextView

    private var gapPx = 4
    private var tileSizePx = 320

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)

        val dp = resources.displayMetrics.density
        gapPx = (2f * dp).toInt().coerceAtLeast(2)
        tileSizePx = ((resources.displayMetrics.widthPixels - gapPx * 4) / 3).coerceAtLeast(120)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        adapter = TrashAdapter()
        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@TrashActivity, 3)
            adapter = this@TrashActivity.adapter
            clipToPadding = false
            itemAnimator = null
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(
                    outRect: Rect,
                    view: View,
                    parent: RecyclerView,
                    state: RecyclerView.State
                ) {
                    val h = gapPx / 2
                    outRect.set(h, h, h, h)
                }
            })
        }
        root.addView(recycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        emptyMsg = TextView(this).apply {
            text = "Trash is empty."
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        root.addView(emptyMsg, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(230, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
        }

        header.addView(makeChip("←", dp) { finish() })

        header.addView(TextView(this).apply {
            text = "Trash"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding((12 * dp).toInt(), 0, 0, 0)
        })

        countLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((8 * dp).toInt(), 0, 0, 0)
        }
        header.addView(countLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        emptyBtn = makeChip("Empty", dp) { confirmEmpty() }.apply {
            setTextColor(Color.parseColor("#FF6B6B"))
            visibility = View.GONE
        }
        header.addView(emptyBtn)

        root.addView(header, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.statusBars()).top
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetTop
            }
            val bottom = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            }
            header.setPadding((12 * dp).toInt(), top + (8 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
            recycler.setPadding(gapPx / 2, top + (54 * dp).toInt(), gapPx / 2, bottom + (16 * dp).toInt())
            insets
        }

        setContentView(root)
        reload()
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun makeChip(label: String, dp: Float, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(140, 32, 32, 32))
                cornerRadius = 999f
            }
            setOnClickListener { onClick() }
        }

    private fun reload() {
        pool.execute {
            val data = TrashStore.listTrashed(this)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                items.clear()
                items.addAll(data)
                adapter.notifyDataSetChanged()
                countLabel.text = if (items.isEmpty()) "" else "${items.size}"
                emptyBtn.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
                emptyMsg.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                recycler.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            }
        }
    }

    private fun showItemActions(position: Int) {
        val item = items.getOrNull(position) ?: return
        val name = item.file.name.substringAfter('_', item.file.name)
        val where = if (item.originalPath.isNotEmpty()) {
            item.originalPath.substringAfter("/storage/emulated/0/").substringBeforeLast('/')
        } else "DCIM/Restored"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(name)
            .setMessage("Original folder: $where")
            .setPositiveButton("Restore") { _, _ ->
                val ok = TrashStore.restore(this, item)
                Toast.makeText(this, if (ok) "Restored" else "Could not restore", Toast.LENGTH_SHORT).show()
                if (ok) removeAt(position)
            }
            .setNegativeButton("Delete forever") { _, _ ->
                TrashStore.deleteForever(this, item)
                removeAt(position)
            }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun removeAt(position: Int) {
        if (position !in items.indices) return
        items.removeAt(position)
        adapter.notifyItemRemoved(position)
        countLabel.text = if (items.isEmpty()) "" else "${items.size}"
        emptyBtn.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        emptyMsg.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        recycler.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun confirmEmpty() {
        if (items.isEmpty()) return
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Empty trash?")
            .setMessage("Permanently delete ${items.size} item(s)?")
            .setPositiveButton("Empty") { _, _ ->
                TrashStore.emptyAll(this)
                reload()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private inner class TrashAdapter : RecyclerView.Adapter<TrashAdapter.Holder>() {
        inner class Holder(val root: FrameLayout, val image: ImageView, val badge: TextView) :
            RecyclerView.ViewHolder(root)

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val dp = parent.context.resources.displayMetrics.density
            val root = FrameLayout(parent.context).apply {
                setBackgroundColor(Color.parseColor("#0D0D0D"))
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    tileSizePx
                )
            }
            val image = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            root.addView(image)

            val badge = TextView(parent.context).apply {
                text = "VIDEO"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                setPadding((5 * dp).toInt(), (2 * dp).toInt(), (5 * dp).toInt(), (2 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(160, 0, 0, 0))
                    cornerRadius = 5 * dp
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

            return Holder(root, image, badge).also { holder ->
                root.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) showItemActions(pos)
                }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.badge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            holder.image.setImageBitmap(null)
            val tagPath = item.file.absolutePath
            holder.image.tag = tagPath
            pool.execute {
                val bmp = TrashStore.decodeThumb(item, tileSizePx) ?: return@execute
                mainHandler.post {
                    if (holder.image.tag == tagPath) {
                        holder.image.setImageBitmap(bmp)
                    }
                }
            }
        }
    }
}
