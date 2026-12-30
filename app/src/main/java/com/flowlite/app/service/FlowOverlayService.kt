package com.flowlite.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.flowlite.app.R
import com.flowlite.app.data.FlowStore
import com.flowlite.app.engine.DictationProcessor
import com.flowlite.app.engine.StyleProfiles
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.HistoryItem
import com.flowlite.app.speech.AudioLifecycleGuard
import com.flowlite.app.speech.EngineRouter
import com.flowlite.app.speech.SpeechEngineListener
import com.flowlite.app.ui.MainActivity
import kotlin.math.abs

/**
 * Foreground microphone service managing the native FlowLite floating bubble.
 * v3.1 updates:
 * - Attaches the bubble via FlowAccessibilityService as TYPE_ACCESSIBILITY_OVERLAY
 *   (no SYSTEM_ALERT_WINDOW permission required!).
 * - Integrates AudioLifecycleGuard (calls, audio focus loss, Bluetooth mic, screen lock).
 * - Adds hold-to-talk mode (holdToTalkEnabled setting).
 * - Replaces deprecated TRIM_MEMORY_RUNNING_CRITICAL constant.
 */
class FlowOverlayService : Service(), SpeechEngineListener {

    companion object {
        private const val CHANNEL_ID = "flowlite_bubble_channel"
        private const val NOTIF_ID = 4301
        const val ACTION_STOP_OVERLAY = "com.flowlite.app.STOP_OVERLAY"

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var store: FlowStore
    private lateinit var engineRouter: EngineRouter
    private lateinit var lifecycleGuard: AudioLifecycleGuard
    private val processor = DictationProcessor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var containerView: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var orbView: ImageView? = null
    private var orbBg: GradientDrawable? = null
    private var controlsRow: LinearLayout? = null
    private var partialStrip: TextView? = null

    private var isListening = false
    private var activeAppPackage = ""
    private var currentEngineLabel = "Whisper"
    private var bubbleAttached = false
    private var pendingTargetSnapshot: FieldTargetSnapshot? = null

    private val fieldReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent ?: return
            when (intent.action) {
                FlowAccessibilityService.ACTION_FIELD_STATE -> {
                    val show = intent.getBooleanExtra(FlowAccessibilityService.EXTRA_SHOW_BUBBLE, true)
                    activeAppPackage = intent.getStringExtra(FlowAccessibilityService.EXTRA_PACKAGE).orEmpty()
                    if (!bubbleAttached) tryAttachBubble()
                    if (show && !isListening) {
                        engineRouter.warmUp(store.getSettings())
                    }
                    containerView?.visibility = if (show || isListening) View.VISIBLE else View.GONE
                }
                FlowAccessibilityService.ACTION_FOCUS_CHANGED_ABORT -> {
                    if (isListening) {
                        cancelSession("Dictation stopped — focus changed")
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = FlowStore(this)
        engineRouter = EngineRouter(this)
        lifecycleGuard = AudioLifecycleGuard(this) { reason ->
            mainHandler.post {
                if (isListening) cancelSession(reason)
                else Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
            }
        }
        createNotificationChannel()

        val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) {
            Toast.makeText(this, "Microphone permission required to start bubble.", Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }

        val fgStarted = try {
            startForeground(NOTIF_ID, buildNotification(listening = false))
            true
        } catch (_: SecurityException) {
            false
        } catch (t: Throwable) {
            // Handles ForegroundServiceStartNotAllowedException on API 31+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                t is android.app.ForegroundServiceStartNotAllowedException
            ) {
                false
            } else {
                false
            }
        }
        if (!fgStarted) {
            Toast.makeText(this, "Could not start FlowLite bubble in background. Open the app first.", Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }

        val filter = IntentFilter().apply {
            addAction(FlowAccessibilityService.ACTION_FIELD_STATE)
            addAction(FlowAccessibilityService.ACTION_FOCUS_CHANGED_ABORT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(fieldReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(fieldReceiver, filter)
        }

        tryAttachBubble()
        engineRouter.warmUp(store.getSettings())
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Never attempt sticky restart from background on Android 14/15 microphone FGS rules
        if (intent == null || intent.action == ACTION_STOP_OVERLAY) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!isRunning) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!bubbleAttached) tryAttachBubble()
        return START_NOT_STICKY
    }

    private fun tryAttachBubble() {
        val a11y = FlowAccessibilityService.instance
        if (a11y == null) {
            Toast.makeText(this, "Enable FlowLite Accessibility Service to show the bubble", Toast.LENGTH_SHORT).show()
            return
        }
        val settings = store.getSettings()
        val density = resources.displayMetrics.density
        val orbSize = (settings.bubbleSizeDp * density).toInt()

        val root = LinearLayout(a11y).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            alpha = settings.bubbleOpacityPercent / 100f
        }

        val preview = TextView(a11y).apply {
            visibility = View.GONE
            maxWidth = (240 * density).toInt()
            maxLines = 3
            textSize = 12f
            setTextColor(Color.parseColor("#F4F6FA"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E612141A"))
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), Color.parseColor("#6366F1"))
            }
            setPadding((10 * density).toInt(), (7 * density).toInt(), (10 * density).toInt(), (7 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (6 * density).toInt() }
        }
        partialStrip = preview
        root.addView(preview)

        val row = LinearLayout(a11y).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val ctrl = LinearLayout(a11y).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            gravity = Gravity.CENTER_VERTICAL
        }
        ctrl.addView(miniActionPill(a11y, "✕", Color.parseColor("#EF4444"), density) {
            hapticTick()
            cancelSession(null)
        })
        ctrl.addView(View(a11y).apply {
            layoutParams = LinearLayout.LayoutParams((6 * density).toInt(), 1)
        })
        ctrl.addView(miniActionPill(a11y, "✓", Color.parseColor("#10B981"), density) {
            hapticTick()
            stopAndCommitSession()
        })
        ctrl.addView(View(a11y).apply {
            layoutParams = LinearLayout.LayoutParams((6 * density).toInt(), 1)
        })
        controlsRow = ctrl
        row.addView(ctrl)

        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#6366F1"), Color.parseColor("#8B5CF6"))
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke((2 * density).toInt(), Color.parseColor("#99FFFFFF"))
        }
        orbBg = bg

        val orb = ImageView(a11y).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.WHITE)
            background = bg
            val pad = (orbSize * 0.24f).toInt()
            setPadding(pad, pad, pad, pad)
            elevation = 12 * density
            contentDescription = "FlowLite dictation bubble"
            layoutParams = LinearLayout.LayoutParams(orbSize, orbSize)
        }
        orbView = orb
        row.addView(orb)
        root.addView(row)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - orbSize - (14 * density).toInt()
            y = (resources.displayMetrics.heightPixels * 0.54f).toInt()
        }

        attachOrbGestures(a11y, orb, root, lp, density)
        containerView = root
        params = lp
        bubbleAttached = a11y.attachOverlayView(root, lp)
    }

    private fun attachOrbGestures(
        a11y: FlowAccessibilityService,
        orb: ImageView,
        root: LinearLayout,
        lp: WindowManager.LayoutParams,
        density: Float
    ) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var downTime = 0L
        var moved = false
        var longPressHandled = false
        var holdToTalkActive = false

        val longPressRunnable = Runnable {
            if (!moved && !isListening) {
                val s = store.getSettings()
                if (s.holdToTalkEnabled) {
                    holdToTalkActive = true
                    hapticTick()
                    startSession()
                } else {
                    longPressHandled = true
                    hapticTick()
                    val next = engineRouter.cycleEngine(s.preferredEngine, s)
                    store.saveSettings(s.copy(preferredEngine = next))
                    currentEngineLabel = next.shortLabel
                    Toast.makeText(this, "Engine: ${next.displayName}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        orb.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    downTime = System.currentTimeMillis()
                    moved = false
                    longPressHandled = false
                    holdToTalkActive = false
                    val delayMs = if (store.getSettings().holdToTalkEnabled) 250L else 550L
                    mainHandler.postDelayed(longPressRunnable, delayMs)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 14 || abs(dy) > 14) {
                        moved = true
                        if (!holdToTalkActive) {
                            mainHandler.removeCallbacks(longPressRunnable)
                            lp.x = startX + dx
                            lp.y = startY + dy
                            a11y.updateOverlayLayout(root, lp)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    val elapsed = System.currentTimeMillis() - downTime
                    if (holdToTalkActive) {
                        holdToTalkActive = false
                        stopAndCommitSession()
                    } else if (longPressHandled) {
                        // Engine cycled while idle
                    } else if (!moved && elapsed < 550L) {
                        hapticTick()
                        if (isListening) stopAndCommitSession() else startSession()
                    } else if (moved) {
                        val screenW = resources.displayMetrics.widthPixels
                        lp.x = if (lp.x < screenW / 2) (10 * density).toInt()
                        else (screenW - root.width - (10 * density).toInt()).coerceAtLeast(0)
                        a11y.updateOverlayLayout(root, lp)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun startSession() {
        val settings = store.getSettings()
        if (!lifecycleGuard.acquireForDictation()) return
        pendingTargetSnapshot = FlowAccessibilityService.instance?.captureCurrentTargetSnapshot()
        val (_, note) = engineRouter.start(settings, this)
        if (note != null) {
            Toast.makeText(this, note, Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopAndCommitSession() {
        pendingTargetSnapshot = FlowAccessibilityService.instance?.captureCurrentTargetSnapshot()
            ?: pendingTargetSnapshot
        engineRouter.stopAndCommit()
        lifecycleGuard.releaseAfterDictation()
    }

    private fun cancelSession(toastMessage: String?) {
        pendingTargetSnapshot = null
        engineRouter.cancel()
        lifecycleGuard.releaseAfterDictation()
        if (!toastMessage.isNullOrBlank()) {
            Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
        }
    }

    private fun miniActionPill(ctx: Context, label: String, color: Int, density: Float, onClick: () -> Unit): TextView {
        val size = (40 * density).toInt()
        return TextView(ctx).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            elevation = 8 * density
            layoutParams = LinearLayout.LayoutParams(size, size)
            setOnClickListener { onClick() }
        }
    }

    override fun onEngineState(engineId: EngineId, listening: Boolean) {
        isListening = listening
        currentEngineLabel = engineId.shortLabel
        orbBg?.colors = if (listening) {
            intArrayOf(Color.parseColor("#EF4444"), Color.parseColor("#F97316"))
        } else {
            intArrayOf(Color.parseColor("#6366F1"), Color.parseColor("#8B5CF6"))
        }
        controlsRow?.visibility = if (listening) View.VISIBLE else View.GONE
        val showPartials = listening && store.getSettings().enableLivePartials
        partialStrip?.visibility = if (showPartials) View.VISIBLE else View.GONE
        if (showPartials) {
            partialStrip?.text = "Listening ($currentEngineLabel)…"
        } else {
            orbView?.scaleX = 1f
            orbView?.scaleY = 1f
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(listening))
    }

    override fun onPartialText(text: String) {
        if (store.getSettings().enableLivePartials) {
            partialStrip?.text = text
        }
    }

    override fun onFinalText(
        rawText: String,
        durationMs: Long,
        stopToInsertMs: Long,
        engineId: EngineId
    ) {
        lifecycleGuard.releaseAfterDictation()
        val settings = store.getSettings()
        val targetSnapshot = pendingTargetSnapshot
        pendingTargetSnapshot = null

        val pkg = targetSnapshot?.packageName?.ifBlank { activeAppPackage }
            ?: activeAppPackage.ifBlank { FlowAccessibilityService.lastFocusedPackage }
        val a11y = FlowAccessibilityService.instance
        val style = StyleProfiles.resolveStyle(pkg, store.getAppStyleOverrides(), settings.defaultStyle)
        val cleanupStartMs = android.os.SystemClock.elapsedRealtime()
        val res = processor.process(
            rawText = rawText,
            settings = settings,
            dictionary = store.getDictionary(),
            snippets = store.getSnippets(),
            styleOverride = style
        )
        val cleanupMs = (android.os.SystemClock.elapsedRealtime() - cleanupStartMs).coerceAtLeast(0L)
        if (res.cleanedText.isBlank()) return

        val outcome = a11y?.insertText(res.cleanedText, expectedTarget = targetSnapshot)
            ?: FlowAccessibilityService.InsertOutcome.FAILED

        when (outcome) {
            FlowAccessibilityService.InsertOutcome.INSERTED_IME,
            FlowAccessibilityService.InsertOutcome.INSERTED_SET_TEXT -> {
                Toast.makeText(this, "Inserted in ${com.flowlite.app.data.LatencyLogEntry.formatLatency(stopToInsertMs)}", Toast.LENGTH_SHORT).show()
            }
            FlowAccessibilityService.InsertOutcome.INSERTED_PASTE -> {
                Toast.makeText(this, "Inserted via paste (${com.flowlite.app.data.LatencyLogEntry.formatLatency(stopToInsertMs)}) — text may remain on clipboard", Toast.LENGTH_SHORT).show()
            }
            FlowAccessibilityService.InsertOutcome.BLOCKED_TARGET_CHANGED -> {
                copyFallbackSensitive(a11y, res.cleanedText)
                Toast.makeText(this, "Field or chat changed — copied to clipboard (${com.flowlite.app.data.LatencyLogEntry.formatLatency(stopToInsertMs)})", Toast.LENGTH_LONG).show()
            }
            FlowAccessibilityService.InsertOutcome.BLOCKED_SENSITIVE -> {
                copyFallbackSensitive(a11y, res.cleanedText)
                Toast.makeText(this, "Sensitive field blocked — copied to clipboard", Toast.LENGTH_LONG).show()
            }
            FlowAccessibilityService.InsertOutcome.FAILED -> {
                copyFallbackSensitive(a11y, res.cleanedText)
                Toast.makeText(this, "Copied to clipboard (${com.flowlite.app.data.LatencyLogEntry.formatLatency(stopToInsertMs)}) — tap Paste", Toast.LENGTH_LONG).show()
            }
        }

        // Privacy-preserving local latency log (strictly NO transcript text)
        val whisperEngine = engineRouter.whisperEngine
        val isWhisper = engineId == EngineId.WHISPER_OFFLINE
        val prepMs = if (isWhisper) whisperEngine.lastPrepMs else 0L
        val decodeMs = if (isWhisper && whisperEngine.lastDecodeMs > 0L) whisperEngine.lastDecodeMs else stopToInsertMs
        val isWarm = if (isWhisper) whisperEngine.lastRunWasWarm else true
        val warmTotalMs = decodeMs + cleanupMs

        val isDebuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            android.util.Log.d(
                "FlowLiteLatency",
                "engine=${engineId.shortLabel} warm=$isWarm prepMs=$prepMs decodeMs=$decodeMs cleanupMs=$cleanupMs warmTotalMs=$warmTotalMs stopToInsertMs=$stopToInsertMs"
            )
        }

        store.recordLatencyLog(
            com.flowlite.app.data.LatencyLogEntry(
                timestampMs = System.currentTimeMillis(),
                engine = engineId.name,
                modelId = if (isWhisper) whisperEngine.lastModelId else engineId.shortLabel,
                threads = if (isWhisper) whisperEngine.lastThreadsUsed else 0,
                audioDurationMs = durationMs,
                partialWaitMs = if (isWhisper) whisperEngine.lastPartialWaitMs else 0L,
                stopToInsertMs = stopToInsertMs,
                insertMethod = outcome.name,
                prepMs = prepMs,
                decodeMs = decodeMs,
                cleanupMs = cleanupMs,
                warmTotalMs = warmTotalMs,
                isWarm = isWarm
            )
        )

        store.recordSession(
            HistoryItem(
                id = System.currentTimeMillis(),
                timestampMs = System.currentTimeMillis(),
                rawText = rawText,
                cleanedText = res.cleanedText,
                appPackage = pkg,
                styleProfile = style,
                engineUsed = engineId,
                fillersRemoved = res.fillersRemoved,
                correctionsApplied = res.correctionsApplied,
                durationMs = durationMs,
                stopToInsertMs = stopToInsertMs
            )
        )
    }

    private fun copyFallbackSensitive(a11y: FlowAccessibilityService?, text: String) {
        if (a11y != null) {
            a11y.copySensitiveToClipboard(text)
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("FlowLite-${System.nanoTime()}", text).apply {
            description.extras = android.os.PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                } else {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
        }
        cm.setPrimaryClip(clip)
    }

    override fun onRmsChanged(rmsdB: Float) {
        if (!isListening) return
        val s = (1f + (rmsdB.coerceIn(0f, 12f) / 48f)).coerceIn(1f, 1.24f)
        orbView?.scaleX = s
        orbView?.scaleY = s
    }

    override fun onError(message: String) {
        lifecycleGuard.releaseAfterDictation()
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !isListening) {
            engineRouter.whisperEngine.release()
        }
    }

    private fun hapticTick() {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vib.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(listening: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, FlowOverlayService::class.java).apply { action = ACTION_STOP_OVERLAY },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(if (listening) R.string.notif_listening_title else R.string.notif_ready_title))
            .setContentText(getString(if (listening) R.string.notif_listening_text else R.string.notif_ready_text))
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        lifecycleGuard.releaseAfterDictation()
        engineRouter.releaseAll()
        runCatching { unregisterReceiver(fieldReceiver) }
        FlowAccessibilityService.instance?.detachOverlayView()
        containerView = null
        bubbleAttached = false
    }
}
