package app.globeradio

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.net.URL
import java.util.concurrent.Executor

@Suppress("DEPRECATION")
class MainActivity : Activity() {
    private lateinit var globe: GlobeView
    private lateinit var title: TextView; private lateinit var name: TextView
    private lateinit var sub: TextView; private lateinit var play: TextView
    private lateinit var list: ListView
    private val ui = Handler(Looper.getMainLooper())
    private var ctrl: MediaController? = null
    private var future: ListenableFuture<MediaController>? = null
    private var all = emptyList<Station>()
    private var pending: Station? = null
    private var cur = "Коснитесь точки на глобусе"
    private val items = ArrayList<Station>()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val ACCENT = 0xFFFFB020.toInt()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, v: View?, p: ViewGroup?): View =
            ((v as? TextView) ?: TextView(this@MainActivity).apply {
                setPadding(dp(18), dp(10), dp(18), dp(10)); setTextColor(Color.WHITE); textSize = 15f })
                .also { it.text = "${items[i].name}\n${items[i].info}" }
    }

    private val pl = object : Player.Listener {
        override fun onIsPlayingChanged(p: Boolean) { play.text = if (p) "❚❚" else "▶" }
        override fun onPlaybackStateChanged(s: Int) {
            if (s == Player.STATE_BUFFERING) sub.text = "Загрузка…" else if (s == Player.STATE_READY) sub.text = cur }
        override fun onPlayerError(e: PlaybackException) { sub.text = "Станция недоступна — выберите другую" }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = 0; window.navigationBarColor = 0
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        globe = GlobeView(this)
        title = TextView(this).apply { text = "Globe Radio"; setTextColor(Color.WHITE); textSize = 20f
            setShadowLayer(8f, 0f, 2f, Color.BLACK) }
        name = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; setSingleLine(); text = "Выберите станцию" }
        sub = TextView(this).apply { setTextColor(0xFF9AA7C2.toInt()); textSize = 12f; setSingleLine(); text = cur }
        fun btn(t: String, bg: Int) = TextView(this).apply { text = t; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(if (bg == ACCENT) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(8) } }
        play = btn("▶", ACCENT).apply { setOnClickListener { toggle() } }
        val dice = btn("🎲", 0x33FFFFFF).apply { setOnClickListener { if (all.isNotEmpty()) play(all.random()) } }
        list = ListView(this).apply { adapter = this@MainActivity.adapter; visibility = View.GONE; dividerHeight = 0
            setOnItemClickListener { _, _, i, _ -> play(items[i]) } }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(sub)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; addView(texts); addView(dice); addView(play) }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(0xEB0A1020.toInt()); val r = dp(24).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
            addView(list, LinearLayout.LayoutParams(-1, dp(230))); addView(row) }
        val root = FrameLayout(this).apply { addView(globe); addView(title)
            addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)) }
        root.setOnApplyWindowInsetsListener { _, ins: WindowInsets ->
            title.setPadding(dp(18), ins.systemWindowInsetTop + dp(12), 0, 0)
            panel.setPadding(dp(16), dp(14), dp(16), ins.systemWindowInsetBottom + dp(14)); ins }
        setContentView(root)

        globe.onPick = { hits -> items.clear(); items.addAll(hits); adapter.notifyDataSetChanged()
            list.visibility = if (hits.isEmpty()) View.GONE else View.VISIBLE }
        Thread { loadTexture() }.start()
        Thread {
            val l = RadioApi.load(File(cacheDir, "stations.tsv"))
            ui.post { all = l; globe.setStations(l)
                title.text = if (l.isEmpty()) "Globe Radio · нет сети" else "Globe Radio · ${l.size} станций" }
        }.start()
    }

    private fun loadTexture() {
        val f = File(filesDir, "earth.jpg")
        if (!f.exists()) for (u in listOf(   // NASA Blue Marble (public domain) + mirror
            "https://eoimages.gsfc.nasa.gov/images/imagerecords/57000/57752/land_shallow_topo_2048.jpg",
            "https://cdn.jsdelivr.net/npm/three-globe/example/img/earth-blue-marble.jpg")) try {
            val t = File(filesDir, "earth.tmp")
            URL(u).openStream().use { i -> t.outputStream().use { o -> i.copyTo(o) } }
            if (t.renameTo(f)) break
        } catch (_: Exception) {}
        if (!f.exists()) return
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o)
        var s = 1; while (o.outWidth / s > 2048) s *= 2
        val bm = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = s; inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 }) ?: return
        val pot = if (bm.width == 2048 && bm.height == 1024) bm
            else android.graphics.Bitmap.createScaledBitmap(bm, 2048, 1024, true)
        globe.setTexture(pot)
    }

    private fun play(s: Station) {
        name.text = s.name; cur = s.info; sub.text = "Загрузка…"; globe.select(s)
        val c = ctrl ?: run { pending = s; return }
        c.setMediaItem(MediaItem.Builder().setUri(s.url).setMediaMetadata(
            MediaMetadata.Builder().setTitle(s.name).setArtist(s.country).build()).build())
        c.prepare(); c.play()
    }
    private fun toggle() { ctrl?.let { if (it.isPlaying) it.pause() else if (it.mediaItemCount > 0) { it.prepare(); it.play() } } }

    override fun onStart() {
        super.onStart()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        future = f
        f.addListener({ try { val c = f.get(); ctrl = c; c.addListener(pl)
            c.mediaMetadata.title?.let { name.text = it; cur = c.mediaMetadata.artist?.toString() ?: ""; sub.text = cur }
            play.text = if (c.isPlaying) "❚❚" else "▶"
            pending?.let { pending = null; play(it) } } catch (_: Exception) {} }, Executor { ui.post(it) })
    }
    override fun onStop() { future?.let { MediaController.releaseFuture(it) }; ctrl = null; super.onStop() }
    override fun onResume() { super.onResume(); globe.onResume() }
    override fun onPause() { globe.onPause(); super.onPause() }
}
