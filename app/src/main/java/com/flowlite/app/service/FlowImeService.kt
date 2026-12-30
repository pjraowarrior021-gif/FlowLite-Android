package com.flowlite.app.service

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.flowlite.app.data.FlowStore
import com.flowlite.app.engine.DictationProcessor
import com.flowlite.app.engine.StyleProfiles
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.HistoryItem
import com.flowlite.app.model.StyleProfile
import com.flowlite.app.speech.EngineRouter
import com.flowlite.app.speech.SpeechEngineListener

/**
 * Secondary input path: Official Android Voice Keyboard (InputMethodService).
 * Shares the same unified EngineRouter (Whisper offline default, Android fallback,
 * optional Cloud) and 10-stage cleanup engine as the floating bubble.
 */
class FlowImeService : InputMethodService(), SpeechEngineListener {

    private lateinit var store: FlowStore
    private lateinit var engineRouter: EngineRouter
    private val processor = DictationProcessor()

    private var statusTv: TextView? = null
    private var previewTv: TextView? = null
    private var styleBadgeTv: TextView? = null
    private var orbBg: GradientDrawable? = null
    private var ringView: View? = null
    private var pulseAnim: ObjectAnimator? = null

    private var currentPackage: String = ""
    private var currentStyle: StyleProfile = StyleProfile.BALANCED
    private var isBlockedField: Boolean = false
    private var isListening: Boolean = false

    private val colBg = Color.parseColor("#0A0B0E")
    private val colSurface = Color.parseColor("#12141A")
    private val colElevated = Color.parseColor("#1A1D26")
    private val colBorder = Color.parseColor("#23262F")
    private val colPrimary = Color.parseColor("#6366F1")
    private val colViolet = Color.parseColor("#8B5CF6")
    private val colAccent = Color.parseColor("#10B981")
    private val colDanger = Color.parseColor("#EF4444")
    private val colOrange = Color.parseColor("#F97316")
    private val colWarn = Color.parseColor("#F59E0B")
    private val colText = Color.parseColor("#F4F6FA")
    private val colMuted = Color.parseColor("#8E95A5")

    override fun onCreate() {
        super.onCreate()
        store = FlowStore(this)
        engineRouter = EngineRouter(this)
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
            setPadding(dp(12), dp(10), dp(12), dp(12))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Top subtle handle + brand/style bar
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(8))
        }
        val dot = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(colPrimary, colViolet)
            ).apply { shape = GradientDrawable.OVAL }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(6) }
        }
        topRow.addView(dot)
        topRow.addView(TextView(this).apply {
            text = "FlowLite"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colText)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val badge = TextView(this).apply {
            text = currentStyle.displayName
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colAccent)
            background = roundBg(Color.parseColor("#0B1F18"), dp(999), Color.parseColor("#134E3A"))
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        styleBadgeTv = badge
        topRow.addView(badge)
        root.addView(topRow)

        // Main Voice Panel Card
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundBg(colSurface, dp(20), colBorder)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val stTv = TextView(this).apply {
            text = "Tap to speak · Zero AI"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colMuted)
        }
        statusTv = stTv
        panel.addView(stTv)

        // Center pulsing orb
        val orbFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }
        val ring = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#266366F1"))
                setStroke(dp(1), Color.parseColor("#66818CF8"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(92), dp(92), Gravity.CENTER)
        }
        ringView = ring
        orbFrame.addView(ring)

        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(colPrimary, colViolet)
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(2), Color.parseColor("#66FFFFFF"))
        }
        orbBg = bg

        val orbBtn = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.WHITE)
            background = bg
            setPadding(dp(20), dp(20), dp(20), dp(20))
            elevation = dp(8).toFloat()
            contentDescription = "Tap to start or stop dictation"
            layoutParams = FrameLayout.LayoutParams(dp(68), dp(68), Gravity.CENTER)
            setOnClickListener { toggleDictation() }
        }
        orbFrame.addView(orbBtn)
        panel.addView(orbFrame)

        val pvTv = TextView(this).apply {
            text = "Fillers, stutters & backtracks cleaned automatically."
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 2
            setTextColor(colMuted)
        }
        previewTv = pvTv
        panel.addView(pvTv)
        root.addView(panel)

        // Bottom quick-action bar
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

        bottomRow.addView(keyButton("🌐  Gboard", colElevated, 1.3f) {
            switchToPreviousKeyboard()
        })
        bottomRow.addView(spacerW(dp(6)))
        bottomRow.addView(keyButton("Space", colElevated, 1.2f) {
            currentInputConnection?.commitText(" ", 1)
        })
        bottomRow.addView(spacerW(dp(6)))
        bottomRow.addView(keyButton("⌫", colElevated, 0.9f) {
            deleteChar()
        })
        bottomRow.addView(spacerW(dp(6)))
        bottomRow.addView(keyButton("↵", colPrimary, 0.9f) {
            sendEnterOrAction()
        })
        root.addView(bottomRow)

        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val settings = store.getSettings()
        currentPackage = info?.packageName.orEmpty()
        val isPassword = isPasswordInput(info)
        val isBanking = settings.hideInBankingApps &&
            StyleProfiles.isBankingOrSensitiveApp(currentPackage, store.getExtraBlockedApps())
        isBlockedField = isPassword || isBanking

        currentStyle = StyleProfiles.resolveStyle(
            currentPackage,
            store.getAppStyleOverrides(),
            settings.defaultStyle
        )
        styleBadgeTv?.text = when {
            isPassword -> "Password Guard"
            isBanking -> "Banking Guard"
            else -> currentStyle.displayName
        }

        if (isBlockedField) {
            engineRouter.cancel()
            statusTv?.text = if (isPassword) "Voice disabled in password fields" else "Voice paused in banking app"
            statusTv?.setTextColor(colWarn)
            previewTv?.text = "Tap 🌐 Gboard below to type securely."
            orbBg?.colors = intArrayOf(Color.parseColor("#374151"), Color.parseColor("#1F2937"))
        } else {
            val settingsNow = store.getSettings()
            engineRouter.warmUp(settingsNow)
            statusTv?.text = "Tap orb to speak · ${engineRouter.resolveEngine(settingsNow).first.id.shortLabel}"
            statusTv?.setTextColor(colMuted)
            previewTv?.text = "Fillers, numbers & backtracks cleaned automatically."
            orbBg?.colors = intArrayOf(colPrimary, colViolet)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        if (isListening) engineRouter.cancel()
    }

    private fun toggleDictation() {
        hapticTick()
        if (isBlockedField) {
            switchToPreviousKeyboard()
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            statusTv?.text = "Open FlowLite app to allow Microphone"
            statusTv?.setTextColor(colWarn)
            return
        }
        if (engineRouter.isListening()) {
            engineRouter.stopAndCommit()
        } else {
            val (_, fallbackNote) = engineRouter.start(store.getSettings(), this)
            if (fallbackNote != null) previewTv?.text = fallbackNote
        }
    }

    private fun isPasswordInput(info: EditorInfo?): Boolean {
        info ?: return false
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        }
        if (cls == InputType.TYPE_CLASS_NUMBER) {
            return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        return false
    }

    private fun switchToPreviousKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (!switchToPreviousInputMethod()) {
            imm.showInputMethodPicker()
        }
    }

    private fun deleteChar() {
        hapticTick()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
    }

    private fun sendEnterOrAction() {
        hapticTick()
        val ic = currentInputConnection ?: return
        val actionId = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        if (actionId != EditorInfo.IME_ACTION_NONE && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(actionId)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    // SpeechEngineListener callbacks
    override fun onEngineState(engineId: EngineId, listening: Boolean) {
        isListening = listening
        if (listening) {
            orbBg?.colors = intArrayOf(colDanger, colOrange)
            statusTv?.text = "● Listening (${engineId.shortLabel})… tap to insert"
            statusTv?.setTextColor(Color.WHITE)
            previewTv?.text = ""
            startPulse()
        } else {
            orbBg?.colors = intArrayOf(colPrimary, colViolet)
            statusTv?.text = "Tap orb to speak · ${engineId.shortLabel}"
            statusTv?.setTextColor(colMuted)
            stopPulse()
        }
    }

    override fun onPartialText(text: String) {
        previewTv?.text = text
        previewTv?.setTextColor(colText)
    }

    override fun onFinalText(
        rawText: String,
        durationMs: Long,
        stopToInsertMs: Long,
        engineId: EngineId
    ) {
        val settings = store.getSettings()
        val res = processor.process(
            rawText = rawText,
            settings = settings,
            dictionary = store.getDictionary(),
            snippets = store.getSnippets(),
            styleOverride = currentStyle
        )
        if (res.cleanedText.isBlank()) return

        val ic = currentInputConnection
        var committed = false
        if (ic != null) {
            val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
            val needsSpace = before.isNotEmpty() && !before[0].isWhitespace() &&
                res.cleanedText.firstOrNull() !in listOf('.', ',', '!', '?', ';', ':', '\n')
            val finalOut = if (needsSpace) " ${res.cleanedText}" else res.cleanedText
            committed = ic.commitText(finalOut, 1)
            if (committed) {
                store.saveUndoInsert(finalOut, currentPackage)
            }
        }
        if (!committed) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("FlowLite", res.cleanedText))
            previewTv?.text = "Copied to clipboard — tap Paste"
            previewTv?.setTextColor(colWarn)
        } else {
            previewTv?.text = "✓ ${res.cleanedText} (${stopToInsertMs}ms)"
            previewTv?.setTextColor(colAccent)
        }

        store.recordSession(
            HistoryItem(
                id = System.currentTimeMillis(),
                timestampMs = System.currentTimeMillis(),
                rawText = rawText,
                cleanedText = res.cleanedText,
                appPackage = currentPackage,
                styleProfile = currentStyle,
                engineUsed = engineId,
                fillersRemoved = res.fillersRemoved,
                correctionsApplied = res.correctionsApplied,
                durationMs = durationMs,
                stopToInsertMs = stopToInsertMs
            )
        )
    }

    override fun onRmsChanged(rmsdB: Float) {
        if (!isListening) return
        val s = (1f + (rmsdB.coerceIn(0f, 12f) / 42f)).coerceIn(1f, 1.25f)
        ringView?.scaleX = s
        ringView?.scaleY = s
    }

    override fun onError(message: String) {
        statusTv?.text = message
        statusTv?.setTextColor(colWarn)
    }

    private fun startPulse() {
        val ring = ringView ?: return
        stopPulse()
        pulseAnim = ObjectAnimator.ofPropertyValuesHolder(
            ring,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.28f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.28f),
            PropertyValuesHolder.ofFloat("alpha", 0.9f, 0.2f)
        ).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopPulse() {
        pulseAnim?.cancel()
        pulseAnim = null
        ringView?.apply {
            scaleX = 1f
            scaleY = 1f
            alpha = 1f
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

    private fun keyButton(label: String, fill: Int, weight: Float, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        setTypeface(null, Typeface.BOLD)
        setTextColor(colText)
        background = roundBg(fill, dp(12), if (fill == colElevated) colBorder else null)
        minHeight = dp(44)
        layoutParams = LinearLayout.LayoutParams(0, dp(44), weight)
        setOnClickListener { onClick() }
    }

    private fun roundBg(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius.toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun spacerW(px: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(px, 1) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        stopPulse()
        engineRouter.releaseAll()
    }
}
