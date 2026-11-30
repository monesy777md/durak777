package com.durak.assistant

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class OverlayService : LifecycleService(), SavedStateRegistryOwner {

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    private lateinit var windowManager: WindowManager
    private var hudView: ComposeView? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var roiEditorView: ComposeView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var visionEngine: CardVisionEngine
    private val stateTracker = DurakStateTracker()
    private val solverEngine = DurakSolverEngine()

    private var isPaused by mutableStateOf(false)
    private var isEditingRoi by mutableStateOf(false)

    private var trumpText by mutableStateOf("Atu: ?")
    private var unknownCount by mutableStateOf(36)
    private var oppKnownText by mutableStateOf("-")
    private var recommendationText by mutableStateOf("Deschide masa Durak...")
    private var winProbText by mutableStateOf("--%")

    private var trumpRoi by mutableStateOf(RoiRect(0.00f, 0.36f, 0.22f, 0.56f))
    private var tableRoi by mutableStateOf(RoiRect(0.08f, 0.20f, 0.96f, 0.60f))
    private var handRoi by mutableStateOf(RoiRect(0.00f, 0.70f, 1.00f, 0.92f))

    override fun onCreate() {
        savedStateController.performRestore(null)
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        visionEngine = CardVisionEngine(this)
        loadSavedRois()
        attachHudOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode == Activity.RESULT_OK && data != null && mediaProjection == null) {
            try {
                startForegroundNotification()
                setupMediaProjection(resultCode, data)
            } catch (e: Exception) {
                recommendationText = "Eroare ecran: ${e.message}"
            }
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "durak_assistant_channel"
        val channel = NotificationChannel(channelId, "Durak Assistant", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Durak Assistant activ")
            .setContentText("Citire automata carti")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(101, notification)
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mgr.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection

        val metrics = resources.displayMetrics
        captureThread = HandlerThread("DurakCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                virtualDisplay?.release()
                imageReader?.close()
                mediaProjection = null
            }
        }, Handler(Looper.getMainLooper()))

        imageReader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "DurakVirtualDisplay",
            metrics.widthPixels,
            metrics.heightPixels,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )

        scheduleLoop()
    }

    private fun scheduleLoop() {
        captureHandler?.postDelayed({
            serviceScope.launch {
                hudView?.let { v ->
                    if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
                    hudParams?.let { p ->
                        try {
                            getActiveWindowManager().updateViewLayout(v, p)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            if (!isPaused && !isEditingRoi) {
                analyzeScreenFrame()
            }
            scheduleLoop()
        }, 300L)
    }

    private fun grabScreenBitmap(): Bitmap? {
        val image = imageReader?.acquireLatestImage() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val raw = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            raw.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(raw, 0, 0, image.width, image.height)
            raw.recycle()
            cropped
        } finally {
            image.close()
        }
    }

    private fun analyzeScreenFrame() {
        val screen = grabScreenBitmap() ?: return
        try {
            val res = visionEngine.processFrame(screen, trumpRoi, tableRoi, handRoi)
            if (res.isStable) {
                val changed = stateTracker.updateFromVision(res.trumpCard, res.myHand, res.tableCards)
                if (changed) {
                    serviceScope.launch {
                        val rec = withContext(Dispatchers.Default) {
                            solverEngine.solveBestMove(stateTracker)
                        }
                        trumpText = "Atu: ${stateTracker.trumpSuit.symbol}"
                        unknownCount = stateTracker.unknownPool.size
                        oppKnownText = if (stateTracker.knownOpponentCards.isEmpty()) {
                            "-"
                        } else {
                            stateTracker.knownOpponentCards.joinToString(" ") { c -> c.label }
                        }
                        recommendationText = rec.bestMove?.toString()
                            ?: if (stateTracker.myHand.isEmpty()) "Caut cartile..." else "Astept randul..."
                        val exactSuffix = if (rec.isExactEndgame) " EXACT" else ""
                        winProbText = "${rec.winProbability.roundToInt()}%$exactSuffix"
                    }
                }
            }
        } finally {
            screen.recycle()
        }
    }

    private fun getActiveWindowManager(): WindowManager {
        return (DurakAccessibilityService.instance?.getSystemService(WINDOW_SERVICE) as? WindowManager)
            ?: windowManager
    }

    private fun getOverlayType(): Int {
        return if (DurakAccessibilityService.instance != null) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
    }

    private fun attachHudOverlay() {
        if (hudView != null) return
        val wm = getActiveWindowManager()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            getOverlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 110
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hudParams = params

        hudView = ComposeView(DurakAccessibilityService.instance ?: this).apply {
            setViewTreeLifecycleOwner(this@OverlayService)
            setViewTreeSavedStateRegistryOwner(this@OverlayService)
            setContent {
                HudCard(
                    onDrag = { dx, dy ->
                        params.x += dx.roundToInt()
                        params.y += dy.roundToInt()
                        wm.updateViewLayout(this, params)
                    }
                )
            }
        }
        try {
            wm.addView(hudView, params)
        } catch (e: Exception) {
            Toast.makeText(this, "Activeaza permisiunea Overlay / Accessibility!", Toast.LENGTH_LONG).show()
        }
    }

    @Composable
    private fun HudCard(onDrag: (Float, Float) -> Unit) {
        Surface(
            modifier = Modifier.pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                }
            },
            shape = RoundedCornerShape(14.dp),
            color = Color(0xF00F172A),
            border = BorderStroke(1.5.dp, Color(0xFF38BDF8))
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(trumpText, color = Color(0xFFFACC15), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Spacer(Modifier.width(8.dp))
                    Text("Ramase: $unknownCount", color = Color(0xFFCBD5E1), fontSize = 11.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(winProbText, color = Color(0xFF4ADE80), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Text(
                    text = recommendationText,
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
                Text(
                    text = "Adv. are sigur: $oppKnownText",
                    color = Color(0xFFF87171),
                    fontSize = 11.sp
                )
                Row(
                    modifier = Modifier.padding(top = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HudMiniButton(if (isPaused) "Play" else "Pauza") { isPaused = !isPaused }
                    HudMiniButton("Reset") {
                        stateTracker.reset()
                        recommendationText = "Resetat"
                        unknownCount = 36
                        oppKnownText = "-"
                    }
                    HudMiniButton("Bita/Luat") { stateTracker.toggleLastTransitionResult() }
                    HudMiniButton(if (isEditingRoi) "OK Zone" else "Zone") { toggleRoiEditor() }
                }
            }
        }
    }

    @Composable
    private fun HudMiniButton(label: String, onClick: () -> Unit) {
        OutlinedButton(
            onClick = onClick,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 1.dp),
            modifier = Modifier.height(24.dp),
            border = BorderStroke(1.dp, Color(0xFF64748B))
        ) {
            Text(label, fontSize = 10.sp, color = Color.White)
        }
    }

    private fun toggleRoiEditor() {
        isEditingRoi = !isEditingRoi
        val wm = getActiveWindowManager()
        if (isEditingRoi) {
            val fullParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                getOverlayType(),
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            roiEditorView = ComposeView(DurakAccessibilityService.instance ?: this).apply {
                setViewTreeLifecycleOwner(this@OverlayService)
                setViewTreeSavedStateRegistryOwner(this@OverlayService)
                setContent {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color(0x33000000))) {
                        val sw = constraints.maxWidth.toFloat()
                        val sh = constraints.maxHeight.toFloat()
                        DraggableZone("ATU", trumpRoi, Color.Yellow, sw, sh) { trumpRoi = it }
                        DraggableZone("MASA", tableRoi, Color.Cyan, sw, sh) { tableRoi = it }
                        DraggableZone("MANA MEA", handRoi, Color.Green, sw, sh) { handRoi = it }
                    }
                }
            }
            wm.addView(roiEditorView, fullParams)
        } else {
            saveRois()
            roiEditorView?.let {
                try {
                    wm.removeView(it)
                } catch (_: Exception) {
                }
            }
            roiEditorView = null
        }
    }

    @Composable
    private fun DraggableZone(
        title: String,
        roi: RoiRect,
        color: Color,
        screenW: Float,
        screenH: Float,
        onUpdate: (RoiRect) -> Unit
    ) {
        val wPx = (roi.rightPct - roi.leftPct) * screenW
        val hPx = (roi.bottomPct - roi.topPct) * screenH
        val xPx = roi.leftPct * screenW
        val yPx = roi.topPct * screenH

        Box(
            modifier = Modifier
                .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
                .size((wPx / resources.displayMetrics.density).dp, (hPx / resources.displayMetrics.density).dp)
                .border(2.dp, color)
                .background(color.copy(alpha = 0.15f))
                .pointerInput(roi) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        val dx = drag.x / screenW
                        val dy = drag.y / screenH
                        onUpdate(
                            RoiRect(
                                (roi.leftPct + dx).coerceIn(0f, 0.9f),
                                (roi.topPct + dy).coerceIn(0f, 0.9f),
                                (roi.rightPct + dx).coerceIn(0.1f, 1f),
                                (roi.bottomPct + dy).coerceIn(0.1f, 1f)
                            )
                        )
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(title, color = color, fontWeight = FontWeight.Bold)
        }
    }

    private fun saveRois() {
        getSharedPreferences("durak_roi", Context.MODE_PRIVATE).edit().apply {
            putFloat("t_l", trumpRoi.leftPct)
            putFloat("t_t", trumpRoi.topPct)
            putFloat("t_r", trumpRoi.rightPct)
            putFloat("t_b", trumpRoi.bottomPct)
            putFloat("tb_l", tableRoi.leftPct)
            putFloat("tb_t", tableRoi.topPct)
            putFloat("tb_r", tableRoi.rightPct)
            putFloat("tb_b", tableRoi.bottomPct)
            putFloat("h_l", handRoi.leftPct)
            putFloat("h_t", handRoi.topPct)
            putFloat("h_r", handRoi.rightPct)
            putFloat("h_b", handRoi.bottomPct)
            apply()
        }
    }

    private fun loadSavedRois() {
        val sp = getSharedPreferences("durak_roi", Context.MODE_PRIVATE)
        if (sp.contains("t_l")) {
            trumpRoi = RoiRect(
                sp.getFloat("t_l", 0.00f),
                sp.getFloat("t_t", 0.36f),
                sp.getFloat("t_r", 0.22f),
                sp.getFloat("t_b", 0.56f)
            )
            tableRoi = RoiRect(
                sp.getFloat("tb_l", 0.08f),
                sp.getFloat("tb_t", 0.20f),
                sp.getFloat("tb_r", 0.96f),
                sp.getFloat("tb_b", 0.60f)
            )
            handRoi = RoiRect(
                sp.getFloat("h_l", 0.00f),
                sp.getFloat("h_t", 0.70f),
                sp.getFloat("h_r", 1.00f),
                sp.getFloat("h_b", 0.92f)
            )
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        captureThread?.quitSafely()
        hudView?.let {
            try {
                getActiveWindowManager().removeView(it)
            } catch (_: Exception) {
            }
        }
        roiEditorView?.let {
            try {
                getActiveWindowManager().removeView(it)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }
}
