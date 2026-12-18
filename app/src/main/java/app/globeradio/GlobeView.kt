package app.globeradio

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20 as G
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

/** Globe on raw OpenGL ES 2.0. Renders only on demand (no frames while idle -> no battery drain). */
class GlobeView(ctx: Context) : GLSurfaceView(ctx) {
    var onPick: ((List<Station>) -> Unit)? = null
    @Volatile private var yaw = 120f
    @Volatile private var pitch = 15f
    @Volatile private var dist = 7f
    private var tYaw = -10f; private var tPitch = 15f; private var tDist = 3.2f
    private var vYaw = 0f; private var vPitch = 0f
    private var flying = true; private var running = false; private var last = 0L
    private var stations: List<Station> = emptyList()
    private val dens = resources.displayMetrics.density
    private val rd = R()

    init {
        setEGLContextClientVersion(2); setEGLConfigChooser(8, 8, 8, 0, 16, 0)
        setRenderer(rd); renderMode = RENDERMODE_WHEN_DIRTY; preserveEGLContextOnPause = true
        post { kick() }
    }

    fun setStations(l: List<Station>) {
        stations = l
        val a = FloatArray(l.size * 3)
        l.forEachIndexed { i, s -> a[i * 3] = s.x * 1.004f; a[i * 3 + 1] = s.y * 1.004f; a[i * 3 + 2] = s.z * 1.004f }
        rd.pPts = a; requestRender()
    }
    fun setTexture(b: Bitmap) { rd.pTex = b; requestRender() }
    fun select(s: Station?) {
        rd.pSel = s?.let { floatArrayOf(it.x * 1.006f, it.y * 1.006f, it.z * 1.006f) } ?: FloatArray(0)
        if (s != null) { tYaw = -s.lon; tPitch = s.lat.coerceIn(-70f, 70f); tDist = min(dist, 2.4f); flying = true; kick() }
        else requestRender()
    }

    // ---------- gestures ----------
    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true.also { vYaw = 0f; vPitch = 0f; flying = false }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            val k = 0.05f * dist; yaw -= dx * k; pitch = (pitch - dy * k).coerceIn(-85f, 85f); requestRender(); return true }
        override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
            val k = 0.03f * dist; vYaw = -vx * k; vPitch = -vy * k; kick(); return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean { pick(e.x, e.y); return true }
    })
    private val sg = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            flying = false; dist = (dist / d.scaleFactor).coerceIn(1.35f, 6f); requestRender(); return true }
    })
    override fun onTouchEvent(e: MotionEvent): Boolean {
        sg.onTouchEvent(e); if (!sg.isInProgress) gd.onTouchEvent(e); return true
    }

    // ---------- animation loop (runs only while something moves) ----------
    private fun shortest(d: Float) = ((d % 360f) + 540f) % 360f - 180f
    private fun kick() { if (!running) { running = true; last = 0; Choreographer.getInstance().postFrameCallback(frame) } }
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            val dt = if (last == 0L) 0.016f else ((t - last) / 1e9f).coerceAtMost(0.05f); last = t
            var active = false
            if (flying) {
                val a = min(1f, dt * 5f)
                val dy = shortest(tYaw - yaw); val dpi = tPitch - pitch; val dd = tDist - dist
                yaw += dy * a; pitch += dpi * a; dist += dd * a
                if (abs(dy) < 0.05f && abs(dpi) < 0.05f && abs(dd) < 0.003f) flying = false
                active = true
            } else if (abs(vYaw) > 1f || abs(vPitch) > 1f) {
                yaw += vYaw * dt; pitch = (pitch + vPitch * dt).coerceIn(-85f, 85f)
                val f = exp(-3f * dt); vYaw *= f; vPitch *= f; active = true
            }
            requestRender()
            if (active) Choreographer.getInstance().postFrameCallback(this) else { running = false; last = 0 }
        }
    }

    // ---------- picking: ray -> sphere -> lat/lon -> nearest stations ----------
    private fun pick(px: Float, py: Float) {
        val w = width.toFloat(); val h = height.toFloat(); val th = tan(Math.toRadians(22.5)).toFloat()
        var dx = (2 * px / w - 1) * th * (w / h); var dy = (1 - 2 * py / h) * th; var dz = -1f
        val n = sqrt(dx * dx + dy * dy + 1f); dx /= n; dy /= n; dz /= n
        val d = dist; val b = d * dz; val disc = b * b - (d * d - 1f)
        if (disc < 0f) { onPick?.invoke(emptyList()); return }
        val t = -b - sqrt(disc); var x = dx * t; var y = dy * t; var z = d + dz * t
        val p = Math.toRadians(-pitch.toDouble()); val yw = Math.toRadians(-yaw.toDouble())
        val y1 = (y * cos(p) - z * sin(p)).toFloat(); val z1 = (y * sin(p) + z * cos(p)).toFloat()
        val x2 = (x * cos(yw) + z1 * sin(yw)).toFloat(); val z2 = (-x * sin(yw) + z1 * cos(yw)).toFloat()
        val thr = cos(Math.toRadians(1.2 + (dist - 1.4) * 1.2)).toFloat()
        val hits = stations.filter { it.x * x2 + it.y * y1 + it.z * z2 > thr }
            .sortedByDescending { it.x * x2 + it.y * y1 + it.z * z2 }.take(40)
        onPick?.invoke(hits)
    }

    // ---------- renderer ----------
    private inner class R : Renderer {
        @Volatile var pTex: Bitmap? = null; @Volatile var pPts: FloatArray? = null; @Volatile var pSel: FloatArray? = null
        var w = 1; var h = 1; var nPts = 0; var nSel = 0; var nIdx = 0; val nStars = 700
        var sph = 0; var pt = 0; val buf = IntArray(5); var tex = 0

        private fun fb(a: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(a.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().put(a).apply { position(0) }
        private fun load(i: Int, a: FloatArray) { G.glBindBuffer(G.GL_ARRAY_BUFFER, buf[i])
            G.glBufferData(G.GL_ARRAY_BUFFER, a.size * 4, fb(a), G.GL_STATIC_DRAW) }
        private fun prog(vs: String, fs: String): Int {
            fun sh(t: Int, s: String) = G.glCreateShader(t).also { G.glShaderSource(it, s); G.glCompileShader(it) }
            return G.glCreateProgram().also { G.glAttachShader(it, sh(G.GL_VERTEX_SHADER, vs))
                G.glAttachShader(it, sh(G.GL_FRAGMENT_SHADER, fs)); G.glLinkProgram(it) }
        }

        override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
            sph = prog("""uniform mat4 uMvp,uModel; uniform float uScale; attribute vec3 aPos; attribute vec2 aUv;
varying vec2 vUv; varying vec3 vN,vP;
void main(){ vec4 p=vec4(aPos*uScale,1.0); gl_Position=uMvp*p; vUv=aUv; vN=(uModel*vec4(aPos,0.0)).xyz; vP=(uModel*p).xyz; }""",
"""precision mediump float; uniform sampler2D uTex; uniform vec3 uEye; uniform float uAtmo; varying vec2 vUv; varying vec3 vN,vP;
void main(){ vec3 n=normalize(vN); vec3 v=normalize(uEye-vP); float d=dot(n,v);
 if(uAtmo>0.5){ if(d>0.0) discard; float i=min(pow(0.62-d,4.0),1.0); gl_FragColor=vec4(vec3(0.25,0.55,1.0)*i*0.9,1.0); return; }
 vec3 c=texture2D(uTex,vUv).rgb; float df=max(dot(n,normalize(vec3(-0.5,0.4,1.0))),0.0);
 c*=0.45+0.7*df; c+=vec3(0.2,0.45,1.0)*pow(1.0-clamp(d,0.0,1.0),3.0)*0.55; gl_FragColor=vec4(c,1.0); }""")
            pt = prog("""uniform mat4 uMvp; uniform float uSize; attribute vec3 aPos;
void main(){ gl_Position=uMvp*vec4(aPos,1.0); gl_PointSize=uSize; }""",
"""precision mediump float; uniform vec4 uColor;
void main(){ float d=length(gl_PointCoord-0.5); if(d>0.5) discard; gl_FragColor=vec4(uColor.rgb,uColor.a*smoothstep(0.5,0.2,d)); }""")
            G.glGenBuffers(5, buf, 0)
            // sphere mesh: pos(3)+uv(2); index = short
            val la = 48; val lo = 96; val v = FloatArray((la + 1) * (lo + 1) * 5); var k = 0
            for (i in 0..la) { val a = PI / 2 - PI * i / la
                for (j in 0..lo) { val b = -PI + 2 * PI * j / lo
                    v[k++] = (cos(a) * sin(b)).toFloat(); v[k++] = sin(a).toFloat(); v[k++] = (cos(a) * cos(b)).toFloat()
                    v[k++] = j.toFloat() / lo; v[k++] = i.toFloat() / la } }
            load(0, v)
            val idx = ShortArray(la * lo * 6); k = 0
            for (i in 0 until la) for (j in 0 until lo) { val a = (i * (lo + 1) + j).toShort(); val b = (a + lo + 1).toShort()
                idx[k++] = a; idx[k++] = b; idx[k++] = (a + 1).toShort(); idx[k++] = (a + 1).toShort(); idx[k++] = b; idx[k++] = (b + 1).toShort() }
            nIdx = idx.size
            G.glBindBuffer(G.GL_ELEMENT_ARRAY_BUFFER, buf[1])
            G.glBufferData(G.GL_ELEMENT_ARRAY_BUFFER, idx.size * 2, ByteBuffer.allocateDirect(idx.size * 2)
                .order(ByteOrder.nativeOrder()).asShortBuffer().put(idx).apply { position(0) } as ShortBuffer, G.GL_STATIC_DRAW)
            val rnd = java.util.Random(7); val st = FloatArray(nStars * 3)
            for (i in 0 until nStars) { val z = rnd.nextFloat() * 2 - 1; val t = rnd.nextFloat() * 6.2832f; val r = sqrt(1 - z * z)
                st[i * 3] = 20 * r * cos(t); st[i * 3 + 1] = 20 * z; st[i * 3 + 2] = 20 * r * sin(t) }
            load(2, st)
            val t = IntArray(1); G.glGenTextures(1, t, 0); tex = t[0]
            upTex(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF0B2A55.toInt()) })
        }
        private fun upTex(b: Bitmap) {
            G.glBindTexture(G.GL_TEXTURE_2D, tex); GLUtils.texImage2D(G.GL_TEXTURE_2D, 0, b, 0); G.glGenerateMipmap(G.GL_TEXTURE_2D)
            G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_MIN_FILTER, G.GL_LINEAR_MIPMAP_LINEAR)
            G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_MAG_FILTER, G.GL_LINEAR)
            G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_S, G.GL_CLAMP_TO_EDGE)
            G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_T, G.GL_CLAMP_TO_EDGE); b.recycle()
        }
        override fun onSurfaceChanged(g: GL10?, W: Int, H: Int) { w = W; h = max(H, 1); G.glViewport(0, 0, W, H) }

        private fun points(b: Int, n: Int, mvp: FloatArray, size: Float, c: FloatArray) {
            if (n == 0) return
            G.glUniformMatrix4fv(G.glGetUniformLocation(pt, "uMvp"), 1, false, mvp, 0)
            G.glUniform1f(G.glGetUniformLocation(pt, "uSize"), size)
            G.glUniform4fv(G.glGetUniformLocation(pt, "uColor"), 1, c, 0)
            G.glBindBuffer(G.GL_ARRAY_BUFFER, buf[b]); val a = G.glGetAttribLocation(pt, "aPos")
            G.glEnableVertexAttribArray(a); G.glVertexAttribPointer(a, 3, G.GL_FLOAT, false, 0, 0)
            G.glDrawArrays(G.GL_POINTS, 0, n)
        }

        override fun onDrawFrame(g: GL10?) {
            pTex?.let { pTex = null; upTex(it) }
            pPts?.let { pPts = null; load(3, it); nPts = it.size / 3 }
            pSel?.let { pSel = null; nSel = it.size / 3; if (nSel > 0) load(4, it) }
            G.glClearColor(0.01f, 0.014f, 0.035f, 1f); G.glClear(G.GL_COLOR_BUFFER_BIT or G.GL_DEPTH_BUFFER_BIT)
            val d = dist; val pr = FloatArray(16); val vw = FloatArray(16); val md = FloatArray(16)
            val vp = FloatArray(16); val mvp = FloatArray(16)
            Matrix.perspectiveM(pr, 0, 45f, w.toFloat() / h, 0.1f, 50f)
            Matrix.setLookAtM(vw, 0, 0f, 0f, d, 0f, 0f, 0f, 0f, 1f, 0f)
            Matrix.setIdentityM(md, 0); Matrix.rotateM(md, 0, pitch, 1f, 0f, 0f); Matrix.rotateM(md, 0, yaw, 0f, 1f, 0f)
            Matrix.multiplyMM(vp, 0, pr, 0, vw, 0); Matrix.multiplyMM(mvp, 0, vp, 0, md, 0)

            // stars (fixed background)
            G.glDisable(G.GL_DEPTH_TEST); G.glEnable(G.GL_BLEND); G.glBlendFunc(G.GL_SRC_ALPHA, G.GL_ONE_MINUS_SRC_ALPHA)
            G.glUseProgram(pt); points(2, nStars, vp, dens * 1.6f, floatArrayOf(1f, 1f, 1f, 0.6f))
            G.glEnable(G.GL_DEPTH_TEST)
            // globe
            G.glUseProgram(sph)
            G.glUniformMatrix4fv(G.glGetUniformLocation(sph, "uMvp"), 1, false, mvp, 0)
            G.glUniformMatrix4fv(G.glGetUniformLocation(sph, "uModel"), 1, false, md, 0)
            G.glUniform3f(G.glGetUniformLocation(sph, "uEye"), 0f, 0f, d)
            G.glUniform1i(G.glGetUniformLocation(sph, "uTex"), 0)
            G.glBindBuffer(G.GL_ARRAY_BUFFER, buf[0]); G.glBindBuffer(G.GL_ELEMENT_ARRAY_BUFFER, buf[1])
            val aP = G.glGetAttribLocation(sph, "aPos"); val aU = G.glGetAttribLocation(sph, "aUv")
            G.glEnableVertexAttribArray(aP); G.glVertexAttribPointer(aP, 3, G.GL_FLOAT, false, 20, 0)
            G.glEnableVertexAttribArray(aU); G.glVertexAttribPointer(aU, 2, G.GL_FLOAT, false, 20, 12)
            G.glDisable(G.GL_BLEND)
            G.glUniform1f(G.glGetUniformLocation(sph, "uAtmo"), 0f); G.glUniform1f(G.glGetUniformLocation(sph, "uScale"), 1f)
            G.glDrawElements(G.GL_TRIANGLES, nIdx, G.GL_UNSIGNED_SHORT, 0)
            // station markers (halo + core), selected station
            G.glEnable(G.GL_BLEND); G.glUseProgram(pt)
            val s = dens * 5.5f * (3.2f / d).coerceIn(0.7f, 1.8f)
            points(3, nPts, mvp, s * 2.4f, floatArrayOf(1f, 0.69f, 0.12f, 0.22f))
            points(3, nPts, mvp, s, floatArrayOf(1f, 0.78f, 0.25f, 1f))
            points(4, nSel, mvp, s * 3.4f, floatArrayOf(0.4f, 0.95f, 1f, 0.95f))
            // atmosphere glow (additive, back faces only)
            G.glUseProgram(sph); G.glBlendFunc(G.GL_ONE, G.GL_ONE); G.glDepthMask(false)
            G.glBindBuffer(G.GL_ARRAY_BUFFER, buf[0]); G.glBindBuffer(G.GL_ELEMENT_ARRAY_BUFFER, buf[1])
            G.glEnableVertexAttribArray(aP); G.glVertexAttribPointer(aP, 3, G.GL_FLOAT, false, 20, 0)
            G.glEnableVertexAttribArray(aU); G.glVertexAttribPointer(aU, 2, G.GL_FLOAT, false, 20, 12)
            G.glUniform1f(G.glGetUniformLocation(sph, "uAtmo"), 1f); G.glUniform1f(G.glGetUniformLocation(sph, "uScale"), 1.12f)
            G.glDrawElements(G.GL_TRIANGLES, nIdx, G.GL_UNSIGNED_SHORT, 0)
            G.glDepthMask(true)
        }
    }
}
