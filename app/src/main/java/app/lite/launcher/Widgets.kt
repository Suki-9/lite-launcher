package app.lite.launcher

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import java.text.Collator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** 長押しを検知できるウィジェット枠（中のウィジェットがタッチを消費しても拾う） */
class LongPressWidgetView(ctx: Context) : AppWidgetHostView(ctx) {
    private val timeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var longPressed = false
    private val check = Runnable {
        if (isAttachedToWindow) longPressed = performLongClick()
    }

    private fun track(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressed = false; downX = ev.x; downY = ev.y
                removeCallbacks(check); postDelayed(check, timeout)
            }
            MotionEvent.ACTION_MOVE ->
                if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) removeCallbacks(check)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(check)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (longPressed) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) longPressed = false
            return true
        }
        track(ev)
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN) track(ev)
        if (longPressed) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) longPressed = false
            return true
        }
        return super.onTouchEvent(ev)
    }

    override fun cancelLongPress() {
        super.cancelLongPress()
        removeCallbacks(check)
    }
}

class WidgetHost(ctx: Context, id: Int) : AppWidgetHost(ctx, id) {
    override fun onCreateView(c: Context, id: Int, info: AppWidgetProviderInfo?): AppWidgetHostView =
        LongPressWidgetView(c)
}

/**
 * ホームの左側にあるウィジェット置き場。
 * ウィジェットは初めて開いたときに生成する（起動を軽く保つため）。
 */
class WidgetPage(private val act: Activity) : FrameLayout(act) {
    companion object {
        private const val HOST_ID = 1024
        const val REQ_BIND = 101
        const val REQ_CONFIG = 102
    }

    private val awm = AppWidgetManager.getInstance(act)
    private val host = WidgetHost(act.applicationContext, HOST_ID)
    private val sp = act.getSharedPreferences("lite", Context.MODE_PRIVATE)
    private val d = resources.displayMetrics.density
    private val scroll = ScrollView(act)
    private val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val views = HashMap<Int, AppWidgetHostView>()
    private var pendingId = -1
    private var dirty = true

    private fun dp(v: Int) = (v * d).toInt()

    init {
        setBackgroundColor(0xE60B0D10.toInt())
        scroll.isVerticalScrollBarEnabled = false
        scroll.clipToPadding = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.addView(box, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(scroll, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    fun setInsets(top: Int, bottom: Int) = scroll.setPadding(dp(16), top + dp(16), dp(16), bottom + dp(24))

    fun startListening() = try { host.startListening() } catch (_: Exception) {}
    fun stopListening() = try { host.stopListening() } catch (_: Exception) {}

    fun ensureRendered() {
        if (dirty) render()
    }

    // ---- 保存形式: "id:高さdp,id:高さdp,..."
    private fun load(): MutableList<IntArray> =
        sp.getString("widgets", "").orEmpty().split(',').mapNotNull {
            val p = it.split(':')
            if (p.size == 2) intArrayOf(p[0].toIntOrNull() ?: return@mapNotNull null, p[1].toIntOrNull() ?: 120) else null
        }.toMutableList()

    private fun save(l: List<IntArray>) =
        sp.edit().putString("widgets", l.joinToString(",") { "${it[0]}:${it[1]}" }).apply()

    private fun render() {
        dirty = false
        box.removeAllViews()
        val list = load()
        val alive = list.filter { awm.getAppWidgetInfo(it[0]) != null }
        if (alive.size != list.size) {
            list.filter { it !in alive }.forEach { host.deleteAppWidgetId(it[0]); views.remove(it[0]) }
            save(alive)
        }
        val widthDp = (resources.displayMetrics.widthPixels / d).toInt() - 32
        for (w in alive) {
            val id = w[0]
            val h = w[1]
            val v = views.getOrPut(id) {
                host.createView(act, id, awm.getAppWidgetInfo(id)).also { hv ->
                    hv.setOnLongClickListener { showMenu(id, hv); true }
                }
            }
            (v.parent as? ViewGroup)?.removeView(v)
            box.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, dp(h)).apply { bottomMargin = dp(12) })
            @Suppress("DEPRECATION")
            v.updateAppWidgetSize(Bundle(), widthDp, h, widthDp, h)
        }
        box.addView(TextView(act).apply {
            text = if (alive.isEmpty()) "＋ ウィジェットを追加\n（長押しで並べ替え・サイズ変更・削除）" else "＋ ウィジェットを追加"
            gravity = Gravity.CENTER
            setTextColor(0xDDFFFFFF.toInt())
            textSize = 15f
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0x22FFFFFF) }
            setOnClickListener { pick() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // ---- 追加フロー: 選択 → バインド許可 → (必要なら)設定画面 → 配置
    private fun pick() {
        val pm = act.packageManager
        val collator = Collator.getInstance(Locale.JAPANESE)
        val labelCache = HashMap<String, String>()
        fun appLabel(pkg: String) = labelCache.getOrPut(pkg) {
            try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
        }
        val items = awm.installedProviders.map { p ->
            Triple(p, appLabel(p.provider.packageName), p.loadLabel(pm) ?: "")
        }.sortedWith { a, b ->
            val c = collator.compare(a.second, b.second)
            if (c != 0) c else collator.compare(a.third, b.third)
        }
        val adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = convertView as? LinearLayout ?: LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(20), dp(10), dp(20), dp(10))
                    addView(ImageView(act), LinearLayout.LayoutParams(dp(36), dp(36)))
                    addView(TextView(act).apply { setTextColor(Color.WHITE); textSize = 15f },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
                }
                val (p, app, label) = items[position]
                (row.getChildAt(0) as ImageView).setImageDrawable(
                    try { p.loadIcon(act, resources.displayMetrics.densityDpi) } catch (_: Exception) { null }
                )
                val cols = max(1, (p.minWidth / d / 70).toInt() + 1)
                val rows = max(1, (p.minHeight / d / 70).toInt() + 1)
                (row.getChildAt(1) as TextView).text = "$label\n$app · ${cols}×${rows}"
                return row
            }
        }
        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("ウィジェットを追加")
            .setAdapter(adapter) { _, which -> add(items[which].first) }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun add(p: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId()
        if (awm.bindAppWidgetIdIfAllowed(id, p.profile, p.provider, null)) {
            configureOrCommit(id)
        } else {
            pendingId = id
            act.startActivityForResult(
                Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, p.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, p.profile),
                REQ_BIND
            )
        }
    }

    private fun configureOrCommit(id: Int) {
        val info = awm.getAppWidgetInfo(id)
        if (info?.configure != null) {
            pendingId = id
            try {
                host.startAppWidgetConfigureActivityForResult(act, id, 0, REQ_CONFIG, null)
                return
            } catch (_: Exception) {
                pendingId = -1
            }
        }
        commit(id)
    }

    /** Activity#onActivityResult から呼ぶ。処理したら true */
    fun onResult(req: Int, res: Int): Boolean {
        if (req != REQ_BIND && req != REQ_CONFIG) return false
        val id = pendingId
        pendingId = -1
        if (id < 0) return true
        if (res != Activity.RESULT_OK) {
            host.deleteAppWidgetId(id)
            return true
        }
        if (req == REQ_BIND) configureOrCommit(id) else commit(id)
        return true
    }

    private fun commit(id: Int) {
        val info = awm.getAppWidgetInfo(id) ?: return
        val h = max((info.minHeight / d).toInt(), 100)
        save(load().apply { add(intArrayOf(id, h)) })
        render()
        post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showMenu(id: Int, anchor: View) {
        val pm = PopupMenu(act, anchor, Gravity.END)
        pm.menu.add(0, 1, 0, "高くする")
        pm.menu.add(0, 2, 0, "低くする")
        pm.menu.add(0, 3, 0, "上へ移動")
        pm.menu.add(0, 4, 0, "下へ移動")
        pm.menu.add(0, 5, 0, "削除")
        pm.setOnMenuItemClickListener { item ->
            val l = load()
            val i = l.indexOfFirst { it[0] == id }
            if (i >= 0) {
                when (item.itemId) {
                    1 -> l[i][1] += 40
                    2 -> l[i][1] = max(60, l[i][1] - 40)
                    3 -> if (i > 0) l[i] = l[i - 1].also { l[i - 1] = l[i] }
                    4 -> if (i < l.size - 1) l[i] = l[i + 1].also { l[i + 1] = l[i] }
                    5 -> {
                        l.removeAt(i)
                        host.deleteAppWidgetId(id)
                        views.remove(id)
                    }
                }
                save(l)
                render()
            }
            true
        }
        pm.show()
    }
}
