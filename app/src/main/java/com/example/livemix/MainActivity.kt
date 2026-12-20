package com.example.livemix

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.BounceInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.gl.render.filters.`object`.BaseObjectFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.SurfaceFilterRender
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.audio.MixAudioSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.library.base.StreamBase
import com.pedro.library.base.recording.RecordController
import com.pedro.library.rtmp.RtmpStream
import com.pedro.library.srt.SrtStream
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), ConnectChecker {

    // ================= Modelos =================
    private data class Preset(val label: String, val w: Int, val h: Int, val fps: Int, val bitrate: Int)
    private data class Pose(val a: Float, val x: Float, val y: Float, val sx: Float, val sy: Float)

    private enum class Tr(val label: String) {
        CUT("Corte"), FADE("Fade"), DIP_B("Mergulho no preto"), DIP_W("Mergulho no branco"),
        SLIDE_L("Deslizar ←"), SLIDE_R("Deslizar →"), SLIDE_U("Deslizar ↑"), SLIDE_D("Deslizar ↓"),
        PUSH_L("Empurrar ←"), PUSH_R("Empurrar →"),
        ZOOM_IN("Zoom in"), ZOOM_OUT("Zoom out"), ZOOM_FADE("Zoom + fade")
    }

    private class Slot(val name: String) {
        var filter: SurfaceFilterRender? = null
        var surface: Surface? = null
        var player: MediaPlayer? = null
        var ready = false
        var onReady: (() -> Unit)? = null
    }

    private val presets = listOf(
        Preset("720p30", 1280, 720, 30, 3_000_000),
        Preset("1080p30", 1920, 1080, 30, 6_000_000),
        Preset("1080p50", 1920, 1080, 50, 9_000_000),
        Preset("1080p60", 1920, 1080, 60, 10_000_000)
    )
    private val easings: List<Pair<String, Interpolator>> = listOf(
        "Linear" to LinearInterpolator(),
        "Suave" to AccelerateDecelerateInterpolator(),
        "Desaceleração" to DecelerateInterpolator(),
        "Overshoot" to OvershootInterpolator(),
        "Bounce" to BounceInterpolator()
    )
    private val durations = listOf(200, 400, 700, 1000, 1500, 2500)
    private val scales = listOf(
        "Ajustar (barras)" to MediaPlayer.ScaleType.SURFACE_BEST_FIT,
        "Preencher (corta)" to MediaPlayer.ScaleType.SURFACE_FILL,
        "Esticar ao ecrã" to MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
        "16:9" to MediaPlayer.ScaleType.SURFACE_16_9
    )

    // ================= Estado =================
    private var presetIdx = 2
    private var useSrt = false
    private var transition = Tr.FADE
    private var durMs = 800
    private var easingIdx = 1
    private var full = true
    private var corner = 0 // 0=BD 1=BE 2=TD 3=TE
    private var mediaVol = 100 // 0..200 (%)
    private var micVol = 1f
    private var hw = true
    private var bufferMs = 1500
    private var rate = 1f
    private var scaleIdx = 0
    private var loop = false

    private var program = -1 // -1 câmara, 0 = A, 1 = B
    private var anim: ValueAnimator? = null
    private var animTo: Int? = null

    private val slots = arrayOf(Slot("A"), Slot("B"))
    private var libVlc: LibVLC? = null
    private var flashF: ImageObjectFilterRender? = null
    private var webF: ImageObjectFilterRender? = null
    private val black = solid(Color.BLACK)
    private val white = solid(Color.WHITE)

    // áudio mix
    private var projection: MediaProjection? = null
    private var mix: MixAudioSource? = null
    private var mixEnabled = false

    // ================= Views / stream =================
    private lateinit var stream: StreamBase
    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var panel: View
    private lateinit var etUrl: EditText
    private lateinit var etA: EditText
    private lateinit var etB: EditText
    private lateinit var etWeb: EditText
    private lateinit var btnLive: Button
    private lateinit var btnRec: Button
    private lateinit var btnProto: Button
    private lateinit var btnQuality: Button
    private lateinit var btnWeb: Button
    private lateinit var btnTrans: Button
    private lateinit var btnAudio: Button
    private lateinit var btnA: Button
    private lateinit var btnB: Button
    private lateinit var btnCam: Button
    private var surfaceOk = false
    private val handler = Handler(Looper.getMainLooper())

    private val perms = arrayOf(Manifest.permission.RECORD_AUDIO)

    private val projLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) {
            ProjectionService.onForeground = { runOnUiThread { enableProjection(r.resultCode, data) } }
            ContextCompat.startForegroundService(this, Intent(this, ProjectionService::class.java))
        } else toast("Sem permissão: o áudio da media não vai para a emissão")
    }

    // ================= Ciclo de vida =================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root)
        surfaceView = findViewById(R.id.surface)
        panel = findViewById(R.id.panel)
        etUrl = findViewById(R.id.etUrl); etA = findViewById(R.id.etA)
        etB = findViewById(R.id.etB); etWeb = findViewById(R.id.etWeb)
        btnLive = findViewById(R.id.btnLive); btnRec = findViewById(R.id.btnRec)
        btnProto = findViewById(R.id.btnProto); btnQuality = findViewById(R.id.btnQuality)
        btnWeb = findViewById(R.id.btnWeb); btnTrans = findViewById(R.id.btnTrans)
        btnAudio = findViewById(R.id.btnAudio)
        btnA = findViewById(R.id.btnA); btnB = findViewById(R.id.btnB); btnCam = findViewById(R.id.btnCam)
        btnQuality.text = presets[presetIdx].label
        btnTrans.text = transition.label

        buildStream()

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, f: Int, w: Int, h: Int) {
                surfaceOk = true
                if (stream.isOnPreview) stream.getGlInterface().setPreviewResolution(w, h) else configure()
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceOk = false
                if (stream.isRecording) stream.stopRecord()
                if (stream.isStreaming) stream.stopStream()
                releaseLayers()
                if (stream.isOnPreview) stream.stopPreview()
            }
        })

        findViewById<Button>(R.id.btnPanel).setOnClickListener {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        btnLive.setOnClickListener { toggleLive() }
        btnRec.setOnClickListener { toggleRec() }
        btnProto.setOnClickListener { toggleProtocol() }
        btnQuality.setOnClickListener { nextQuality() }
        btnWeb.setOnClickListener { toggleWeb() }
        btnCam.setOnClickListener { goTo(-1) }
        btnA.setOnClickListener { goTo(0) }
        btnB.setOnClickListener { goTo(1) }
        btnTrans.setOnClickListener {
            pick("Transição", Tr.values().map { it.label }) { transition = Tr.values()[it]; btnTrans.text = transition.label }
        }
        btnAudio.setOnClickListener { if (mixEnabled) disableMix() else ensureMixAudio() }
        findViewById<Button>(R.id.btnOpt).setOnClickListener { showOptions() }
        findViewById<Button>(R.id.btnSwitch).setOnClickListener { (stream.videoSource as? Camera2Source)?.switchCamera() }

        val req = perms.toMutableList()
        if (Build.VERSION.SDK_INT >= 33) req.add(Manifest.permission.POST_NOTIFICATIONS)
        if (!hasPerms()) ActivityCompat.requestPermissions(this, req.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(c, p, r)
        if (hasPerms() && surfaceOk) configure()
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseLayers()
        projection?.stop()
        stopService(Intent(this, ProjectionService::class.java))
    }

    private fun hasPerms() = perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    private fun busy() = stream.isStreaming || stream.isRecording
    private fun toast(m: String) = runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() }

    private fun pick(title: String, labels: List<String>, cb: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(labels.toTypedArray()) { _, i -> cb(i) }.show()
    }

    // ================= Stream / configuração =================
    private fun buildStream() {
        if (::stream.isInitialized) {
            releaseLayers()
            if (stream.isOnPreview) stream.stopPreview()
            stream.release()
        }
        mix = null
        stream = if (useSrt) SrtStream(this, this, NoVideoSource(), MicrophoneSource())
                 else RtmpStream(this, this, NoVideoSource(), MicrophoneSource())
    }

    private fun configure() {
        if (!hasPerms() || !surfaceOk || busy()) return
        releaseLayers()
        if (stream.isOnPreview) stream.stopPreview()
        val p = presets[presetIdx]
        try {
            val ok = stream.prepareVideo(p.w, p.h, p.bitrate, p.fps) &&
                stream.prepareAudio(48000, true, 128_000, echoCanceler = true, noiseSuppressor = true)
            if (!ok) { toast("Falhou a preparar ${p.label}"); return }
        } catch (e: IllegalArgumentException) {
            toast("${p.label} não é suportado neste telemóvel"); return
        }
        // sem câmara: força o desenho dos frames (as fontes VLC desenham por cima do fundo preto)
        stream.getGlInterface().setForceRender(true, p.fps)
        stream.startPreview(surfaceView)
        buildLayers()
        if (mixEnabled && mix == null) applyMix()
    }

    private fun toggleProtocol() {
        if (busy()) { toast("Pára a emissão/gravação primeiro"); return }
        useSrt = !useSrt
        btnProto.text = if (useSrt) "SRT" else "RTMP"
        buildStream()
        configure()
    }

    private fun nextQuality() {
        if (busy()) { toast("Pára a emissão/gravação primeiro"); return }
        presetIdx = (presetIdx + 1) % presets.size
        btnQuality.text = presets[presetIdx].label
        configure()
    }

    private fun toggleLive() {
        if (!stream.isStreaming) {
            val url = etUrl.text.toString().trim()
            if (url.isEmpty()) { toast("Mete o URL de saída"); return }
            if (url.startsWith("srt://") != useSrt) { toast("O URL não corresponde ao protocolo (${btnProto.text})"); return }
            if (!stream.isOnPreview) { toast("Preview não está pronto"); return }
            stream.startStream(url)
            btnLive.text = "STOP"
        } else {
            stream.stopStream()
            btnLive.text = "LIVE"
        }
    }

    private fun toggleRec() {
        if (!stream.isRecording) {
            val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
            val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            stream.startRecord("${dir.absolutePath}/livemix_$name.mp4", object : RecordController.Listener {
                override fun onStatusChange(status: RecordController.Status) {}
            })
            btnRec.text = "STOP REC"
            toast("A gravar em ${dir.absolutePath}")
        } else {
            stream.stopRecord()
            btnRec.text = "REC"
        }
    }

    // ================= Camadas (A, B, flash, web) =================
    private fun solid(c: Int): Bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(c) }

    private fun setLayer(f: BaseObjectFilterRender?, a: Float, x: Float, y: Float, sx: Float, sy: Float) {
        if (f == null) return
        f.setScale(sx.coerceAtLeast(0.5f), sy.coerceAtLeast(0.5f)) // scale primeiro, depois position
        f.setPosition(x, y)
        f.setAlpha(a.coerceIn(0f, 1f))
    }

    private fun buildLayers() {
        val gl = stream.getGlInterface()
        gl.clearFilters()
        slots.forEach { s ->
            val f = SurfaceFilterRender(object : SurfaceFilterRender.SurfaceReadyCallback {
                override fun surfaceReady(surfaceTexture: SurfaceTexture) {
                    surfaceTexture.setDefaultBufferSize(1920, 1080)
                    s.surface?.release()
                    s.surface = Surface(surfaceTexture)
                    s.player?.let { attachPlayer(s, it) }
                }
            })
            s.filter = f
            gl.addFilter(f)
            setLayer(f, 0f, 0f, 0f, 100f, 100f)
        }
        flashF = ImageObjectFilterRender().also {
            gl.addFilter(it); it.setImage(black); setLayer(it, 0f, 0f, 0f, 100f, 100f)
        }
        webF = ImageObjectFilterRender().also {
            gl.addFilter(it); it.setImage(bmps[0]); setLayer(it, 0f, 0f, 0f, 100f, 100f)
        }
        program = -1
    }

    private fun releaseLayers() {
        anim?.cancel(); anim = null; animTo = null
        stopWeb()
        for (i in slots.indices) unloadSlot(i)
        slots.forEach { it.surface?.release(); it.surface = null; it.filter = null }
        flashF = null; webF = null
        program = -1
    }

    // ================= Fontes de media (VLC) =================
    private fun vlc(): LibVLC = libVlc ?: LibVLC(this, arrayListOf("--aout=audiotrack", "--no-drop-late-frames", "--no-skip-frames"))
        .also { libVlc = it }

    private fun attachPlayer(s: Slot, mp: MediaPlayer) {
        val v = mp.vlcVout
        if (v.areViewsAttached()) v.detachViews()
        v.setVideoSurface(s.surface, null)
        v.setWindowSize(1920, 1080)
        v.attachViews()
    }

    private fun loadSlot(i: Int, url: String, onReady: () -> Unit) {
        val s = slots[i]
        if (s.surface == null) { toast("A preparar o mix, tenta outra vez"); return }
        unloadSlot(i)
        val mp = MediaPlayer(vlc())
        mp.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Opening -> toast("Fonte ${s.name}: a abrir…")
                MediaPlayer.Event.Playing -> toast("Fonte ${s.name}: a reproduzir")
                MediaPlayer.Event.Vout -> if (e.voutCount > 0) runOnUiThread { fireReady(s, mp) }
                MediaPlayer.Event.EncounteredError -> toast("Erro ao abrir a fonte ${s.name} (URL inválido, bloqueado ou offline)")
                else -> {}
            }
        }
        mp.setVolume(0)
        attachPlayer(s, mp)
        val uri = if (url.startsWith("/")) Uri.fromFile(File(url)) else Uri.parse(url)
        val m = Media(vlc(), uri)
        m.setHWDecoderEnabled(hw, false)
        m.addOption(":network-caching=$bufferMs")
        if (loop) m.addOption(":input-repeat=65535")
        mp.setMedia(m)
        m.release()
        mp.setVideoScale(scales[scaleIdx].second)
        mp.setRate(rate)
        mp.play()
        s.player = mp
        s.ready = false
        s.onReady = onReady
        handler.postDelayed({ fireReady(s, mp) }, 6000) // plano B se o evento nunca chegar
    }

    private fun fireReady(s: Slot, mp: MediaPlayer) {
        if (s.player !== mp || s.ready) return
        s.ready = true
        s.onReady?.invoke(); s.onReady = null
    }

    private fun unloadSlot(i: Int) {
        val s = slots[i]
        s.player?.let { runCatching { it.stop(); it.vlcVout.detachViews(); it.release() } }
        s.player = null; s.ready = false; s.onReady = null
        setLayer(s.filter, 0f, 0f, 0f, 100f, 100f)
        if (program == i) program = -1
    }

    // ================= Áudio da media -> emissão =================
    private fun ensureMixAudio() {
        if (mixEnabled) return
        if (Build.VERSION.SDK_INT < 29) { toast("O áudio da media precisa de Android 10 ou superior"); return }
        if (projection != null) { applyMix(); return }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun enableProjection(code: Int, data: Intent) {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data)
        applyMix()
    }

    @SuppressLint("NewApi")
    private fun applyMix() {
        val p = projection ?: return
        try {
            val m = MixAudioSource(p)
            m.microphoneVolume = micVol
            m.internalVolume = 1f
            stream.changeAudioSource(m)
            mix = m; mixEnabled = true
            btnAudio.text = "Áudio media ✓"
        } catch (e: Exception) {
            toast("Falhou o áudio da media: ${e.message}")
        }
    }

    private fun disableMix() {
        try { stream.changeAudioSource(MicrophoneSource()) } catch (_: Exception) {}
        mix = null; mixEnabled = false
        btnAudio.text = "Áudio media"
    }

    // ================= Transições =================
        private fun rect(): FloatArray {
        if (full) return floatArrayOf(0f, 0f, 100f, 100f)
        val s = 35f; val m = 2f
        return when (corner) {
            0 -> floatArrayOf(100f - s - m, 100f - s - m, s, s)
            1 -> floatArrayOf(m, 100f - s - m, s, s)
            2 -> floatArrayOf(100f - s - m, m, s, s)
            else -> floatArrayOf(m, m, s, s)
        }
    }

    private fun zoom(r: FloatArray, k: Float, a: Float): Pose {
        val sx = r[2] * k; val sy = r[3] * k
        return Pose(a, r[0] + r[2] / 2f - sx / 2f, r[1] + r[3] / 2f - sy / 2f, sx, sy)
    }

    /** p = presença (0 ausente .. 1 totalmente presente). entering = a entrar; senão a sair. */
    private fun pose(tr: Tr, p: Float, entering: Boolean): Pose {
        val r = rect(); val x0 = r[0]; val y0 = r[1]; val w = r[2]; val h = r[3]
        val off = (1f - p) * 100f * (if (entering) 1f else -1f)
        return when (tr) {
            Tr.FADE -> Pose(p.coerceIn(0f, 1f), x0, y0, w, h)
            Tr.SLIDE_L, Tr.PUSH_L -> Pose(1f, x0 + off, y0, w, h)
            Tr.SLIDE_R, Tr.PUSH_R -> Pose(1f, x0 - off, y0, w, h)
            Tr.SLIDE_U -> Pose(1f, x0, y0 + off, w, h)
            Tr.SLIDE_D -> Pose(1f, x0, y0 - off, w, h)
            Tr.ZOOM_IN -> zoom(r, p.coerceAtLeast(0.02f), 1f)
            Tr.ZOOM_OUT -> zoom(r, 1f + (1f - p), p.coerceIn(0f, 1f))
            Tr.ZOOM_FADE -> zoom(r, 0.6f + 0.4f * p, p.coerceIn(0f, 1f))
            else -> Pose(1f, x0, y0, w, h)
        }
    }

    private fun put(f: BaseObjectFilterRender?, p: Pose) = setLayer(f, p.a, p.x, p.y, p.sx, p.sy)

    private fun setVol(i: Int, f: Float) {
        slots[i].player?.setVolume((mediaVol * f).toInt().coerceIn(0, 200))
    }

    private fun applyFinal() {
        val r = rect()
        for (i in slots.indices) {
            if (i == program) put(slots[i].filter, Pose(1f, r[0], r[1], r[2], r[3]))
            else put(slots[i].filter, Pose(0f, r[0], r[1], r[2], r[3]))
            setVol(i, if (i == program) 1f else 0f)
        }
        setLayer(flashF, 0f, 0f, 0f, 100f, 100f)
    }

    private fun goTo(to: Int) {
        if (to == program && anim == null) return
        anim?.cancel(); anim = null
        animTo?.let { program = it; animTo = null; applyFinal() }
        if (to == program) return
        if (to >= 0) {
            val s = slots[to]
            if (s.player == null || !s.ready) {
                val url = (if (to == 0) etA else etB).text.toString().trim()
                if (url.isEmpty()) { toast("Mete o URL da fonte ${s.name}"); return }
                ensureMixAudio()
                loadSlot(to, url) { startTransition(program, to) }
                return
            }
        }
        startTransition(program, to)
    }

    private fun startTransition(from: Int, to: Int) {
        if (from == to) { applyFinal(); return }
        val tr = transition
        val inF = if (to >= 0) slots[to].filter else null
        val outF = if (from >= 0) slots[from].filter else null
        if (tr == Tr.CUT) { program = to; applyFinal(); return }
        animTo = to
        val dip = tr == Tr.DIP_B || tr == Tr.DIP_W
        if (dip) flashF?.setImage(if (tr == Tr.DIP_B) black else white)
        val push = tr == Tr.PUSH_L || tr == Tr.PUSH_R
        val r = rect()
        val fin = Pose(1f, r[0], r[1], r[2], r[3])
        var swapped = false

        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = durMs.toLong()
        a.interpolator = easings[easingIdx].second
        a.addUpdateListener { v ->
            val t = v.animatedValue as Float
            val tc = t.coerceIn(0f, 1f)
            if (dip) {
                if (tc < 0.5f) {
                    setLayer(flashF, tc * 2f, 0f, 0f, 100f, 100f)
                    if (from >= 0) setVol(from, 1f - tc * 2f)
                } else {
                    if (!swapped) { swapped = true; program = to; applyFinal() }
                    setLayer(flashF, (1f - tc) * 2f, 0f, 0f, 100f, 100f)
                    if (to >= 0) setVol(to, tc * 2f - 1f)
                }
            } else {
                if (inF != null) {
                    if (from < 0 || push || to > from) put(inF, pose(tr, t, true)) else put(inF, fin)
                    setVol(to, tc)
                }
                if (outF != null) {
                    if (to < 0 || push || from > to) put(outF, pose(tr, 1f - t, false)) else put(outF, fin)
                    setVol(from, 1f - tc)
                }
            }
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (anim !== a) return
                program = to; animTo = null; anim = null
                applyFinal()
            }
        })
        anim = a
        a.start()
    }

    // ================= Overlay web (WebView -> imagem) =================
    private val OW = 1280
    private val OH = 720
    private var web: WebView? = null
    private val bmps = arrayOf(
        Bitmap.createBitmap(OW, OH, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(OW, OH, Bitmap.Config.ARGB_8888)
    )
    private var bmpIdx = 0
    private val tick = object : Runnable {
        override fun run() {
            val w = web ?: return
            val f = webF ?: return
            bmpIdx = 1 - bmpIdx
            val bmp = bmps[bmpIdx]
            bmp.eraseColor(Color.TRANSPARENT)
            w.draw(Canvas(bmp))
            f.setImage(bmp)
            handler.postDelayed(this, 66)
        }
    }

    private fun toggleWeb() {
        if (web == null) {
            val url = etWeb.text.toString().trim()
            if (url.isEmpty()) { toast("Mete o URL do overlay"); return }
            startWeb(if (url.contains("://")) url else "https://$url")
        } else stopWeb()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWeb(url: String) {
        if (webF == null) { toast("Preview ainda não está pronto"); return }
        val w = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            layoutParams = FrameLayout.LayoutParams(OW, OH)
            translationX = -OW * 2f
        }
        root.addView(w, 0)
        w.measure(View.MeasureSpec.makeMeasureSpec(OW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(OH, View.MeasureSpec.EXACTLY))
        w.layout(0, 0, OW, OH)
        w.loadUrl(url)
        web = w
        setLayer(webF, 1f, 0f, 0f, 100f, 100f)
        handler.post(tick)
        btnWeb.text = "Web OFF"
    }

    private fun stopWeb() {
        handler.removeCallbacks(tick)
        setLayer(webF, 0f, 0f, 0f, 100f, 100f)
        web?.let { root.removeView(it); it.destroy() }
        web = null
        if (::btnWeb.isInitialized) btnWeb.text = "Web ON"
    }

    // ================= Menu de opções =================
    private fun showOptions() {
        val corners = listOf("Ecrã inteiro", "PiP baixo-direita", "PiP baixo-esquerda", "PiP cima-direita", "PiP cima-esquerda")
        val items = listOf(
            "Transição: ${transition.label}",
            "Duração: $durMs ms",
            "Curva: ${easings[easingIdx].first}",
            "Layout: ${if (full) corners[0] else corners[corner + 1]}",
            "Volume da media: $mediaVol%",
            "Volume do microfone: ${(micVol * 100).toInt()}%",
            "Descodificação: ${if (hw) "Hardware" else "Software"}",
            "Buffer de rede: $bufferMs ms",
            "Velocidade: ${rate}x",
            "Ajuste do vídeo: ${scales[scaleIdx].first}",
            "Repetir (ficheiros): ${if (loop) "sim" else "não"}",
            "Descarregar fontes A e B"
        )
        pick("Opções", items) { i ->
            when (i) {
                0 -> pick("Transição", Tr.values().map { it.label }) { transition = Tr.values()[it]; btnTrans.text = transition.label }
                1 -> pick("Duração", durations.map { "$it ms" }) { durMs = durations[it] }
                2 -> pick("Curva", easings.map { it.first }) { easingIdx = it }
                3 -> pick("Layout das fontes", corners) {
                    if (it == 0) full = true else { full = false; corner = it - 1 }
                    applyFinal()
                }
                4 -> pick("Volume da media", listOf(0, 25, 50, 75, 100, 150, 200).map { "$it%" }) {
                    mediaVol = listOf(0, 25, 50, 75, 100, 150, 200)[it]; applyFinal()
                }
                5 -> pick("Volume do microfone", listOf(0, 50, 100, 150, 200).map { "$it%" }) {
                    micVol = listOf(0, 50, 100, 150, 200)[it] / 100f
                    if (mix == null) toast("Liga o «Áudio media» para ajustar o microfone")
                    mix?.microphoneVolume = micVol
                }
                6 -> { hw = !hw; toast("Aplica-se na próxima fonte carregada") }
                7 -> pick("Buffer de rede", listOf(300, 800, 1500, 3000, 5000).map { "$it ms" }) {
                    bufferMs = listOf(300, 800, 1500, 3000, 5000)[it]; toast("Aplica-se na próxima fonte carregada")
                }
                8 -> pick("Velocidade", listOf(0.5f, 1f, 1.25f, 1.5f, 2f).map { "${it}x" }) {
                    rate = listOf(0.5f, 1f, 1.25f, 1.5f, 2f)[it]
                    slots.forEach { s -> s.player?.setRate(rate) }
                }
                9 -> pick("Ajuste do vídeo", scales.map { it.first }) {
                    scaleIdx = it
                    slots.forEach { s -> s.player?.setVideoScale(scales[scaleIdx].second) }
                }
                10 -> { loop = !loop; toast("Aplica-se na próxima fonte carregada") }
                11 -> { if (program >= 0) goTo(-1); slots.indices.forEach { unloadSlot(it) } }
            }
        }
    }

    // ================= ConnectChecker =================
    override fun onConnectionStarted(url: String) {}
    override fun onConnectionSuccess() { toast("Em direto!") }
    override fun onConnectionFailed(reason: String) {
        toast("Falhou: $reason")
        runOnUiThread { stream.stopStream(); btnLive.text = "LIVE" }
    }
    override fun onDisconnect() { toast("Desligado") }
    override fun onAuthError() { toast("Erro de autenticação") }
    override fun onAuthSuccess() {}
}
