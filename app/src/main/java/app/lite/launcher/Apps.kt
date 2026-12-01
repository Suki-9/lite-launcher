package app.lite.launcher

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import android.widget.Toast
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors

class AppEntry(
    val info: LauncherActivityInfo,
    val label: String,
    val user: UserHandle,
    val key: String,
    /** 並び替え・インデックス用のローマ字（英字）キー */
    val sortKey: String,
) {
    val component: ComponentName get() = info.componentName
    val bucket: String = Buckets.of(sortKey)
    val bucketOrder: Int = Buckets.order(bucket)
    val norm: String = Text.normalize(label) + "\u0000" + sortKey
}

object Text {
    /** 検索用: 小文字化 + カタカナ→ひらがな */
    fun normalize(s: String): String {
        val sb = StringBuilder(s.length)
        val n = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
        for (ch in n.lowercase(Locale.ROOT)) {
            sb.append(if (ch in 'ァ'..'ヶ') (ch.code - 0x60).toChar() else ch)
        }
        return sb.toString()
    }
}

/** インデックス: A–Z + #（英字にできないもの）。# は末尾。 */
object Buckets {
    fun of(sortKey: String): String {
        val c = sortKey.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: return "#"
        return if (c in 'A'..'Z') c.toString() else "#"
    }

    fun order(bucket: String): Int = if (bucket == "#") 26 else bucket[0] - 'A'
}

/** ひらがな・カタカナ → ローマ字（ヘボン式）。それ以外の文字は小文字化してそのまま残す。 */
object Romaji {
    private val table: Map<Char, String> by lazy {
        val m = HashMap<Char, String>()
        ("あa いi うu えe おo かka きki くku けke こko がga ぎgi ぐgu げge ごgo " +
            "さsa しshi すsu せse そso ざza じji ずzu ぜze ぞzo たta ちchi つtsu てte とto " +
            "だda ぢji づzu でde どdo なna にni ぬnu ねne のno はha ひhi ふfu へhe ほho " +
            "ばba びbi ぶbu べbe ぼbo ぱpa ぴpi ぷpu ぺpe ぽpo まma みmi むmu めme もmo " +
            "やya ゆyu よyo らra りri るru れre ろro わwa ゐi ゑe をo んn ゔvu ゕka ゖke " +
            "ぁa ぃi ぅu ぇe ぉo ゎwa")
            .split(' ').forEach { m[it[0]] = it.substring(1) }
        m
    }

    private fun hira(c: Char) = if (c in 'ァ'..'ヶ') (c.code - 0x60).toChar() else c

    fun of(src: String): String {
        val s = java.text.Normalizer.normalize(src, java.text.Normalizer.Form.NFKC)
        val out = StringBuilder()
        var sokuon = false
        var i = 0
        while (i < s.length) {
            val c = hira(s[i])
            val next = if (i + 1 < s.length) hira(s[i + 1]) else ' '
            when {
                // ウィ/ウェ/ウォ → wi/we/wo（ウォレット → woretto）
                c == 'う' && next in "ぃぇぉ" -> {
                    out.append('w').append(table[next]); i++
                }
                c == 'っ' -> sokuon = true
                c == 'ー' -> out.lastOrNull()?.takeIf { it in "aiueo" }?.let { out.append(it) }
                c == 'ゃ' || c == 'ゅ' || c == 'ょ' -> {
                    val v = table[c]!!.last()
                    // きゃ → kya, しゃ → sha, ちゃ → cha, じゃ → ja
                    if (out.endsWith("i") && out.length >= 2) {
                        out.setLength(out.length - 1)
                        if (!(out.endsWith("sh") || out.endsWith("ch") || out.endsWith("j"))) out.append('y')
                        out.append(v)
                    } else out.append('y').append(v)
                }
                c in "ぁぃぅぇぉ" && out.isNotEmpty() && out.last() in "aiueo" && out.length >= 2 -> {
                    // ふぁ → fa, てぃ → ti, ゔぉ → vo
                    out.setLength(out.length - 1)
                    out.append(table[c])
                }
                else -> {
                    val r = table[c] ?: c.lowercaseChar().toString()
                    if (sokuon && r[0] in "bcdfghjklmpqrstvwxyz") out.append(if (r.startsWith("ch")) 't' else r[0])
                    sokuon = false
                    out.append(r)
                }
            }
            i++
        }
        return out.toString()
    }

    /** 先頭の文字（記号以外）が英字か */
    fun isLatin(s: String) = s.firstOrNull { it.isLetterOrDigit() }?.lowercaseChar()?.let { it in 'a'..'z' } == true
}

/** アプリ一覧の取得・アイコンキャッシュ・起動。依存ライブラリなし。 */
class AppRepository(private val ctx: Context, private val onChange: (List<AppEntry>) -> Unit) {
    private val la = ctx.getSystemService(LauncherApps::class.java)
    private val um = ctx.getSystemService(UserManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val listIo = Executors.newSingleThreadExecutor()
    private val iconIo = Executors.newSingleThreadExecutor()
    private val densityDpi = ctx.resources.displayMetrics.densityDpi
    private val iconPx = (ctx.resources.displayMetrics.density * 40).toInt()

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 16).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String, u: UserHandle) = changed(p)
        override fun onPackageAdded(p: String, u: UserHandle) = changed(p)
        override fun onPackageChanged(p: String, u: UserHandle) = changed(p)
        override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = reload()
        override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = reload()
    }

    init {
        la.registerCallback(callback, main)
    }

    fun dispose() {
        la.unregisterCallback(callback)
        listIo.shutdownNow()
        iconIo.shutdownNow()
    }

    private fun changed(pkg: String) {
        for (k in cache.snapshot().keys) {
            if (k.substringAfter('/').startsWith("$pkg/")) cache.remove(k)
        }
        reload()
    }

    fun reload() {
        listIo.execute {
            val list = load()
            main.post { onChange(list) }
        }
    }

    private fun load(): List<AppEntry> {
        val collator = Collator.getInstance(Locale.ENGLISH)
        val readings = Readings(ctx)
        val out = ArrayList<AppEntry>(256)
        for (user in um.userProfiles) {
            val serial = um.getSerialNumberForUser(user)
            for (info in la.getActivityList(null, user)) {
                if (info.componentName.packageName == ctx.packageName) continue
                val label = info.label?.toString()?.trim().orEmpty().ifEmpty { info.componentName.packageName }
                val key = "$serial/${info.componentName.flattenToString()}"
                out += AppEntry(info, label, user, key, sortKeyOf(info, label, readings.get(key)))
            }
        }
        out.sortWith { a, b ->
            if (a.bucketOrder != b.bucketOrder) a.bucketOrder - b.bucketOrder
            else collator.compare(a.sortKey, b.sortKey).let { if (it != 0) it else collator.compare(a.label, b.label) }
        }
        return out
    }

    /**
     * 並び替えキー:
     * 1. 手動で設定した読み  2. 英字・かなはローマ字化  3. 漢字などはアプリの英語名
     * （Android には漢字の読み辞書が無いので、英語名で代用。合わなければ長押しで読みを設定）
     */
    private fun sortKeyOf(info: LauncherActivityInfo, label: String, reading: String?): String {
        if (!reading.isNullOrBlank()) return Romaji.of(reading)
        val r = Romaji.of(label)
        if (Romaji.isLatin(r)) return r
        val en = englishLabel(info)
        if (en != null && Romaji.isLatin(en)) return en.lowercase(Locale.ROOT)
        return r
    }

    private val enConfig by lazy {
        android.content.res.Configuration(ctx.resources.configuration).apply { setLocale(Locale.ENGLISH) }
    }

    private fun englishLabel(info: LauncherActivityInfo): String? = try {
        val ai = ctx.packageManager.getActivityInfo(info.componentName, 0)
        val res = if (ai.labelRes != 0) ai.labelRes else ai.applicationInfo.labelRes
        if (res == 0) null
        else ctx.createPackageContext(info.componentName.packageName, 0)
            .createConfigurationContext(enConfig).resources.getString(res)
    } catch (_: Exception) {
        null
    }

    fun bindIcon(iv: ImageView, e: AppEntry) {
        val key = e.key
        iv.tag = key
        cache.get(key)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        iconIo.execute {
            val bmp = cache.get(key) ?: render(e)?.also { cache.put(key, it) } ?: return@execute
            main.post { if (iv.tag == key) iv.setImageBitmap(bmp) }
        }
    }

    private fun render(e: AppEntry): Bitmap? = try {
        val d = e.info.getBadgedIcon(densityDpi)
        val bmp = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, iconPx, iconPx)
        d.draw(Canvas(bmp))
        bmp
    } catch (_: Exception) {
        null
    }

    fun launch(e: AppEntry, v: View) {
        val r = Rect().also { v.getGlobalVisibleRect(it) }
        val opts = ActivityOptions.makeClipRevealAnimation(v, 0, 0, v.width, v.height).toBundle()
        try {
            la.startMainActivity(e.component, e.user, r, opts)
        } catch (ex: Exception) {
            Toast.makeText(ctx, "起動できません", Toast.LENGTH_SHORT).show()
        }
    }

    fun appInfo(e: AppEntry, v: View) {
        val r = Rect().also { v.getGlobalVisibleRect(it) }
        try {
            la.startAppDetailsActivity(e.component, e.user, r, null)
        } catch (_: Exception) {
        }
    }

    fun uninstall(e: AppEntry) {
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_DELETE, Uri.fromParts("package", e.component.packageName, null))
                    .putExtra(Intent.EXTRA_USER, e.user)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }
}

/** 手動で設定したアプリの読み（ローマ字 or かな） */
class Readings(ctx: Context) {
    private val sp = ctx.getSharedPreferences("lite", Context.MODE_PRIVATE)
    fun get(key: String): String? = sp.getString("yomi:$key", null)
    fun set(key: String, v: String?) {
        if (v.isNullOrBlank()) sp.edit().remove("yomi:$key").apply()
        else sp.edit().putString("yomi:$key", v.trim()).apply()
    }
}

/** 非表示にしたアプリ */
class Hidden(ctx: Context) {
    private val sp = ctx.getSharedPreferences("lite", Context.MODE_PRIVATE)
    fun get(): Set<String> = sp.getStringSet("hidden", emptySet())!!.toSet()
    fun set(s: Set<String>) = sp.edit().putStringSet("hidden", HashSet(s)).apply()
    fun add(k: String) = set(get() + k)
}

/** お気に入り（並び順つき）を SharedPreferences に保存 */
class Favorites(ctx: Context) {
    private val sp = ctx.getSharedPreferences("lite", Context.MODE_PRIVATE)

    fun get(): List<String> = sp.getString("fav", "").orEmpty().split('\n').filter { it.isNotEmpty() }
    val seeded: Boolean get() = sp.getBoolean("seeded", false)
    fun set(l: List<String>) = sp.edit().putString("fav", l.joinToString("\n")).putBoolean("seeded", true).apply()
    fun contains(k: String) = k in get()

    fun toggle(k: String) {
        val l = get().toMutableList()
        if (!l.remove(k)) l.add(k)
        set(l)
    }

    fun move(k: String, delta: Int) {
        val l = get().toMutableList()
        val i = l.indexOf(k)
        val j = i + delta
        if (i < 0 || j !in l.indices) return
        l[i] = l[j].also { l[j] = l[i] }
        set(l)
    }
}
