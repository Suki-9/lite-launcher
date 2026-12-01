package app.lite.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.Space
import android.widget.TextClock
import android.widget.TextView
import java.util.Locale

/**
 * Niagara 風の超軽量ランチャー。
 * - ホーム: 時計 / 日付 / お気に入りの縦リスト
 * - 右端のアルファベットをなぞる → 全アプリ一覧がその文字へジャンプ（波エフェクト）
 * - 上スワイプ → 全アプリ + 検索、下スワイプ → 通知パネル
 * - 長押し → お気に入り追加/削除・並べ替え・アプリ情報・アンインストール
 * レイアウト XML も AndroidX も使わず、View をコードで直接組み立てています。
 */
class MainActivity : Activity() {
    private lateinit var repo: AppRepository
    private lateinit var favs: Favorites
    private lateinit var root: GestureFrame
    private lateinit var home: LinearLayout
    private lateinit var favBox: LinearLayout
    private lateinit var drawer: LinearLayout
    private lateinit var search: EditText
    private lateinit var list: ListView
    private lateinit var alphabet: AlphabetView
    private lateinit var widgets: WidgetPage
    private val adapter = AppAdapter()
    private var apps: List<AppEntry> = emptyList()      // 表示対象（非表示を除く）
    private var allApps: List<AppEntry> = emptyList()   // 非表示も含む全部
    private lateinit var hidden: Hidden
    private lateinit var footer: TextView
    private var drawerOpen = false
    private var widgetsOpen = false
    private var accent = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        accent = if (Build.VERSION.SDK_INT >= 31) getColor(android.R.color.system_accent1_200)
        else 0xFF8AB4F8.toInt()

        favs = Favorites(this)
        hidden = Hidden(this)
        repo = AppRepository(this, ::onApps)
        buildUi()
        setContentView(root)
        repo.reload()
    }

    override fun onDestroy() {
        repo.dispose()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        widgets.startListening()
    }

    override fun onStop() {
        super.onStop()
        widgets.stopListening()
        showHome(animate = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (drawerOpen) showHome(animate = true)
        if (widgetsOpen) closeWidgets()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerOpen) showHome(animate = true)
        else if (widgetsOpen) closeWidgets()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!widgets.onResult(requestCode, resultCode)) super.onActivityResult(requestCode, resultCode, data)
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi() {
        root = GestureFrame(this).apply {
            allow = { up ->
                when {
                    widgetsOpen -> false
                    !drawerOpen -> true
                    else -> !up && listAtTop()
                }
            }
            onSwipeUp = { if (!drawerOpen) openDrawer(withSearch = true) }
            onSwipeDown = { if (drawerOpen) showHome(animate = true) else expandNotifications() }
            // ホームで右スワイプ → ウィジェット置き場、置き場で左スワイプ → ホーム
            allowH = { right ->
                when {
                    drawerOpen -> false
                    widgetsOpen -> !right
                    else -> right
                }
            }
            onSwipeRight = { if (!widgetsOpen && !drawerOpen) openWidgets() }
            onSwipeLeft = { if (widgetsOpen) closeWidgets() }
        }
        widgets = WidgetPage(this).apply { visibility = View.GONE }

        // --- ホーム
        home = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), 0, dp(72), 0)
        }
        val clock = TextClock(this).apply {
            format24Hour = "H:mm"
            format12Hour = "h:mm"
            textSize = 64f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            shadow()
            setOnClickListener { safeStart(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }
        }
        val datePattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMdEEEE")
        val date = TextClock(this).apply {
            format24Hour = datePattern
            format12Hour = datePattern
            textSize = 16f
            setTextColor(0xDDFFFFFF.toInt())
            shadow()
            setOnClickListener {
                safeStart(
                    Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build())
                )
            }
        }
        favBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        home.addView(clock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        home.addView(date, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        home.addView(Space(this), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        home.addView(favBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        home.addView(Space(this), LinearLayout.LayoutParams(MATCH_PARENT, dp(72)))

        // --- 全アプリ
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(0xE60B0D10.toInt())
        }
        search = EditText(this).apply {
            hint = "アプリを検索"
            setHintTextColor(0x88FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 17f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(0x22FFFFFF)
            }
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = adapter.setData(apps, s?.toString().orEmpty())
            })
            setOnEditorActionListener { v, actionId, ev ->
                val go = actionId == EditorInfo.IME_ACTION_GO ||
                    (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
                if (go && adapter.count > 0) repo.launch(adapter.getItem(0), v)
                go
            }
        }
        list = ListView(this).apply {
            divider = null
            selector = ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // 一覧の一番下: 非表示アプリの選択
            footer = TextView(this@MainActivity).apply {
                textSize = 14f
                setTextColor(0x99FFFFFF.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(28), dp(16), dp(20))
                background = ripple()
                setOnClickListener { chooseHidden() }
            }
            addFooterView(footer, null, false)
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, v, pos, _ ->
                if (pos < this@MainActivity.adapter.count) repo.launch(this@MainActivity.adapter.getItem(pos), v)
            }
            setOnItemLongClickListener { _, v, pos, _ ->
                if (pos >= this@MainActivity.adapter.count) return@setOnItemLongClickListener false
                showMenu(this@MainActivity.adapter.getItem(pos), v, onHome = false); true
            }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView, state: Int) {
                    if (state == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) hideKeyboard()
                }
                override fun onScroll(v: AbsListView, f: Int, c: Int, t: Int) {}
            })
        }
        drawer.addView(search, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(20), 0, dp(72), dp(4))
        })
        drawer.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // --- 右端アルファベット
        alphabet = AlphabetView(this, accent).apply {
            onStart = { openDrawer(withSearch = false) }
            onLetter = { b ->
                if (search.length() > 0) search.setText("")
                this@MainActivity.adapter.highlight = b
                footer.alpha = 0f
                list.setSelectionFromTop(this@MainActivity.adapter.firstIndexOf(b), 0)
            }
            // 指を離したら全体を再表示（並びは変わらないので位置は跳ねない）
            onEnd = {
                this@MainActivity.adapter.highlight = null
                footer.alpha = 1f
            }
        }

        root.addView(home, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(widgets, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(drawer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(alphabet, FrameLayout.LayoutParams(dp(200), MATCH_PARENT, Gravity.END))

        root.setOnApplyWindowInsetsListener { _, ins ->
            @Suppress("DEPRECATION") val top = ins.systemWindowInsetTop
            @Suppress("DEPRECATION") val bottom = ins.systemWindowInsetBottom
            home.setPadding(home.paddingLeft, top + dp(56), home.paddingRight, bottom)
            drawer.setPadding(0, top + dp(12), 0, 0)
            list.setPadding(0, dp(8), dp(64), bottom + dp(16))
            alphabet.setPadding(0, top + dp(16), 0, bottom + dp(16))
            widgets.setInsets(top, bottom)
            ins
        }
    }

    private fun TextView.shadow() = setShadowLayer(dp(6).toFloat(), 0f, dp(1).toFloat(), 0x66000000)

    private fun ripple(): Drawable? {
        val a = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        return a.getDrawable(0).also { a.recycle() }
    }

    private class Row(val view: LinearLayout, val letter: TextView, val icon: ImageView, val label: TextView)

    private fun makeRow(withLetter: Boolean): Row {
        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (withLetter) 54 else 58)
            background = ripple()
            setPadding(dp(if (withLetter) 12 else 4), 0, dp(8), 0)
        }
        val letter = TextView(this).apply {
            textSize = 15f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        if (withLetter) ll.addView(letter, LinearLayout.LayoutParams(dp(36), WRAP_CONTENT))
        val icon = ImageView(this)
        ll.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)))
        val label = TextView(this).apply {
            textSize = if (withLetter) 17f else 20f
            setTextColor(Color.WHITE)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            shadow()
        }
        ll.addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
        return Row(ll, letter, icon, label).also { ll.tag = it }
    }

    private inner class AppAdapter : BaseAdapter() {
        private var items: List<AppEntry> = emptyList()
        private var all: List<AppEntry> = emptyList()
        private var query = ""
        /**
         * インデックスをシーク中は、全体の並びはそのままで、選択中の塊以外を透明にする。
         * （末尾の塊でも位置が跳ねない）
         */
        var highlight: String? = null
            set(v) {
                if (field != v) { field = v; notifyDataSetChanged() }
            }

        fun setData(all: List<AppEntry>, query: String) {
            this.all = all
            this.query = Text.normalize(query.trim())
            refresh()
        }

        private fun refresh() {
            items = if (query.isEmpty()) all else all.filter { it.norm.contains(query) }
            notifyDataSetChanged()
        }

        fun firstIndexOf(bucket: String) = items.indexOfFirst { it.bucket == bucket }.coerceAtLeast(0)

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView?.tag as? Row) ?: makeRow(withLetter = true)
            val e = items[position]
            val first = position == 0 || items[position - 1].bucket != e.bucket
            row.letter.text = if (first) e.bucket else ""
            // 文字グループ（A の塊 / B の塊…）の間に余白を入れる
            val gap = if (first && position > 0) dp(18) else 0
            row.view.setPadding(row.view.paddingLeft, gap, row.view.paddingRight, 0)
            row.view.minimumHeight = dp(54) + gap
            val h = highlight
            row.view.alpha = if (h == null || e.bucket == h) 1f else 0f
            row.label.text = e.label
            repo.bindIcon(row.icon, e)
            return row.view
        }
    }

    // ---------------------------------------------------------------- data

    private fun onApps(all: List<AppEntry>) {
        allApps = all
        seedDefaults(all)
        applyHidden()
    }

    private fun applyHidden() {
        val h = hidden.get()
        apps = allApps.filter { it.key !in h }
        adapter.setData(apps, search.text.toString())
        alphabet.letters = apps.map { it.bucket }.distinct()
        val n = allApps.size - apps.size
        footer.text = if (n > 0) "非表示のアプリを選択（$n 個を非表示中）" else "非表示にするアプリを選択"
        renderFavs()
    }

    /** 全アプリをチェックリストで表示し、非表示にするものを選ぶ */
    private fun chooseHidden() {
        val list = allApps
        if (list.isEmpty()) return
        val h = hidden.get()
        val checked = BooleanArray(list.size) { list[it].key in h }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("非表示にするアプリ")
            .setMultiChoiceItems(list.map { it.label }.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("保存") { _, _ ->
                hidden.set(list.filterIndexed { i, _ -> checked[i] }.map { it.key }.toSet())
                applyHidden()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    /** 初回だけ、電話・メッセージ・ブラウザ・カメラ・ギャラリーをお気に入りに入れておく */
    private fun seedDefaults(all: List<AppEntry>) {
        if (favs.seeded || all.isEmpty()) return
        val intents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY),
        )
        val pkgs = intents.mapNotNull {
            packageManager.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.filter { it != "android" }.distinct()
        favs.set(pkgs.mapNotNull { p -> all.firstOrNull { it.component.packageName == p }?.key })
    }

    private fun renderFavs() {
        favBox.removeAllViews()
        val byKey = apps.associateBy { it.key }
        val list = favs.get().mapNotNull { byKey[it] }
        if (list.isEmpty()) {
            favBox.addView(TextView(this).apply {
                text = "右端の文字をなぞる / 上スワイプで全アプリ\nアプリを長押しでお気に入りに追加"
                setTextColor(0xAAFFFFFF.toInt())
                textSize = 14f
                shadow()
            })
            return
        }
        for (e in list) {
            val row = makeRow(withLetter = false)
            row.label.text = e.label
            repo.bindIcon(row.icon, e)
            row.view.setOnClickListener { repo.launch(e, it) }
            row.view.setOnLongClickListener { showMenu(e, it, onHome = true); true }
            favBox.addView(row.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun showMenu(e: AppEntry, anchor: View, onHome: Boolean) {
        val pm = PopupMenu(this, anchor, Gravity.END)
        val isFav = favs.contains(e.key)
        if (onHome) {
            pm.menu.add(0, 1, 0, "上へ移動")
            pm.menu.add(0, 2, 0, "下へ移動")
        }
        pm.menu.add(0, 3, 0, if (isFav) "お気に入りから外す" else "お気に入りに追加")
        pm.menu.add(0, 6, 0, "読みを設定（${e.bucket}）")
        pm.menu.add(0, 7, 0, "非表示にする")
        pm.menu.add(0, 4, 0, "アプリ情報")
        pm.menu.add(0, 5, 0, "アンインストール")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> favs.move(e.key, -1)
                2 -> favs.move(e.key, +1)
                3 -> favs.toggle(e.key)
                4 -> repo.appInfo(e, anchor)
                5 -> repo.uninstall(e)
                6 -> editReading(e)
                7 -> {
                    hidden.add(e.key)
                    applyHidden()
                    android.widget.Toast.makeText(this, "非表示にしました（全アプリ一覧の一番下から戻せます）",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            renderFavs()
            true
        }
        pm.show()
    }

    /** 漢字名などのアプリに、インデックス用の読み（ローマ字 or かな）を設定 */
    private fun editReading(e: AppEntry) {
        val readings = Readings(this)
        val input = EditText(this).apply {
            setText(readings.get(e.key).orEmpty())
            hint = "例: tokei / とけい（空欄で自動に戻す）"
            isSingleLine = true
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("「${e.label}」の読み")
            .setMessage("現在: ${e.sortKey}（${e.bucket}）")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                readings.set(e.key, input.text.toString())
                repo.reload()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // ---------------------------------------------------------------- state

    private fun openDrawer(withSearch: Boolean) {
        if (!drawerOpen) {
            drawerOpen = true
            list.setSelection(0)
            drawer.visibility = View.VISIBLE
            drawer.alpha = 0f
            drawer.animate().alpha(1f).setDuration(160).withEndAction(null).start()
            home.animate().alpha(0f).setDuration(120)
                .withEndAction { if (drawerOpen) home.visibility = View.INVISIBLE }.start()
        }
        if (withSearch) {
            search.requestFocus()
            search.post {
                getSystemService(InputMethodManager::class.java).showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun showHome(animate: Boolean) {
        val was = drawerOpen
        drawerOpen = false
        adapter.highlight = null
        hideKeyboard()
        if (search.length() > 0) search.setText("")
        search.clearFocus()
        home.visibility = View.VISIBLE
        if (animate && was) {
            home.animate().alpha(1f).setDuration(160).withEndAction(null).start()
            drawer.animate().alpha(0f).setDuration(120)
                .withEndAction { if (!drawerOpen) drawer.visibility = View.GONE }.start()
        } else {
            drawer.animate().cancel()
            if (!widgetsOpen) {
                home.animate().cancel()
                home.alpha = 1f
            }
            drawer.visibility = View.GONE
        }
    }

    private fun openWidgets() {
        widgetsOpen = true
        widgets.ensureRendered()
        val w = root.width.toFloat()
        widgets.visibility = View.VISIBLE
        widgets.translationX = -w
        widgets.animate().translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
        home.animate().translationX(w * 0.3f).alpha(0f).setDuration(220).withEndAction(null).start()
        alphabet.animate().alpha(0f).setDuration(150)
            .withEndAction { if (widgetsOpen) alphabet.visibility = View.GONE }.start()
    }

    private fun closeWidgets() {
        widgetsOpen = false
        val w = root.width.toFloat()
        widgets.animate().translationX(-w).setDuration(200).setInterpolator(DecelerateInterpolator())
            .withEndAction { if (!widgetsOpen) widgets.visibility = View.GONE }.start()
        home.visibility = View.VISIBLE
        home.animate().translationX(0f).alpha(1f).setDuration(200).withEndAction(null).start()
        alphabet.visibility = View.VISIBLE
        alphabet.animate().alpha(1f).setDuration(150).withEndAction(null).start()
    }

    private fun listAtTop(): Boolean =
        list.childCount == 0 || (list.firstVisiblePosition == 0 && list.getChildAt(0).top >= list.paddingTop)

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
    }

    @SuppressLint("WrongConstant")
    private fun expandNotifications() {
        try {
            val sb = getSystemService("statusbar")
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sb)
        } catch (_: Throwable) {
        }
    }

    private fun safeStart(i: Intent) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }
}
