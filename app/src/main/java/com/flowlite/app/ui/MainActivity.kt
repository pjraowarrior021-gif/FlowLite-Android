package com.flowlite.app.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.flowlite.app.data.FlowStore
import com.flowlite.app.engine.CommandTransformer
import com.flowlite.app.engine.DictationProcessor
import com.flowlite.app.engine.StyleProfiles
import com.flowlite.app.model.BubbleVisibilityMode
import com.flowlite.app.model.CommandAction
import com.flowlite.app.model.DictionaryEntry
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.HistoryItem
import com.flowlite.app.model.RetentionPolicy
import com.flowlite.app.model.StyleProfile
import com.flowlite.app.model.VoiceSnippet
import com.flowlite.app.security.SecretVault
import com.flowlite.app.service.FlowAccessibilityService
import com.flowlite.app.service.FlowOverlayService
import com.flowlite.app.speech.EngineRouter
import com.flowlite.app.speech.ModelCatalog
import com.flowlite.app.speech.ModelManager
import com.flowlite.app.speech.SpeechEngineListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), SpeechEngineListener {

    private lateinit var store: FlowStore
    private lateinit var vault: SecretVault
    private lateinit var modelManager: ModelManager
    private lateinit var engineRouter: EngineRouter
    private val processor = DictationProcessor()

    private lateinit var rootView: LinearLayout
    private lateinit var contentContainer: LinearLayout
    private lateinit var tabBar: LinearLayout
    private var activeTab = 0
    private var showingHistory = false
    private var onboardingExpanded = false
    private var cleanupStudioExpanded = false

    // Live references for Flow tab
    private var rawInputRef: EditText? = null
    private var cleanedOutputRef: TextView? = null
    private var metaRef: TextView? = null
    private var orbBgRef: GradientDrawable? = null
    private var orbRingRef: View? = null
    private var orbStatusRef: TextView? = null
    private var orbHintRef: TextView? = null
    private var pulseAnimator: ObjectAnimator? = null
    private var micActive = false

    // Model download live state
    private val downloadProgress = mutableMapOf<String, Int>()
    private val downloadStatusText = mutableMapOf<String, String>()

    // Palette
    private val colBg = Color.parseColor("#0A0B0E")
    private val colSurface = Color.parseColor("#12141A")
    private val colElevated = Color.parseColor("#1A1D26")
    private val colBorder = Color.parseColor("#23262F")
    private val colPrimary = Color.parseColor("#6366F1")
    private val colPrimaryLight = Color.parseColor("#818CF8")
    private val colViolet = Color.parseColor("#8B5CF6")
    private val colPrimarySoft = Color.parseColor("#1E1B4B")
    private val colAccent = Color.parseColor("#10B981")
    private val colAccentBg = Color.parseColor("#0B1F18")
    private val colAccentBorder = Color.parseColor("#134E3A")
    private val colDanger = Color.parseColor("#EF4444")
    private val colOrange = Color.parseColor("#F97316")
    private val colWarn = Color.parseColor("#F59E0B")
    private val colText = Color.parseColor("#F4F6FA")
    private val colMuted = Color.parseColor("#8E95A5")

    private val micPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        toast(if (granted) "Microphone ready" else "Microphone permission required")
        renderCurrentTab()
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { renderCurrentTab() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        store = FlowStore(this)
        vault = SecretVault(this)
        modelManager = ModelManager(this)
        engineRouter = EngineRouter(this, modelManager, vault)
        buildShell()
        renderCurrentTab()
        engineRouter.warmUp(store.getSettings())
    }

    override fun onResume() {
        super.onResume()
        renderCurrentTab()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopOrbPulse()
        engineRouter.releaseAll()
    }

    private fun buildShell() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootView = root

        // Edge-to-edge safe insets for Android 14/15 & HyperOS
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Top header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }
        header.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(colPrimary, colViolet)
            ).apply { shape = GradientDrawable.OVAL }
            layoutParams = LinearLayout.LayoutParams(dp(11), dp(11)).apply { rightMargin = dp(10) }
        })
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(tv("FlowLite v3.1", 19f, colText, bold = true).apply { letterSpacing = -0.02f })
        titleCol.addView(tv("English & Kannada · Offline Whisper Default", 11f, colMuted))
        header.addView(titleCol)

        header.addView(tv(
            if (store.getSettings().strictOffline) "STRICT OFFLINE" else "LOCAL FIRST",
            9f, colAccent, bold = true
        ).apply {
            background = roundBg(colAccentBg, dp(999), colAccentBorder)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        })
        root.addView(header)

        root.addView(View(this).apply {
            setBackgroundColor(colBorder)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        })

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(22))
        }
        scroll.addView(contentContainer)
        root.addView(scroll)

        // Bottom pill navigation
        val navWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundBg(colSurface, dp(22), colBorder)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        navWrap.addView(tabBar)
        root.addView(navWrap)

        setContentView(root)
    }

    private fun renderTabs() {
        tabBar.removeAllViews()
        val tabs = listOf("Flow", "Models", "Styles", "Dictionary", "Settings")
        tabs.forEachIndexed { idx, label ->
            val active = !showingHistory && idx == activeTab
            tabBar.addView(TextView(this).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 1
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) Color.WHITE else colMuted)
                background = if (active) {
                    GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(colPrimary, colViolet)
                    ).apply { cornerRadius = dp(16).toFloat() }
                } else null
                setPadding(dp(2), dp(10), dp(2), dp(10))
                minHeight = dp(44)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    showingHistory = false
                    activeTab = idx
                    renderCurrentTab()
                }
            })
        }
    }

    private fun renderCurrentTab() {
        stopOrbPulse()
        renderTabs()
        contentContainer.removeAllViews()
        if (showingHistory) {
            renderHistoryTab()
            return
        }
        when (activeTab) {
            0 -> renderFlowTab()
            1 -> renderModelsTab()
            2 -> renderStylesTab()
            3 -> renderDictionaryTab()
            4 -> renderSettingsTab()
        }
    }

    // =========================================================================
    // TAB 0: FLOW (Hero Orb, Floating Bubble, Savings, Onboarding, Cleanup Studio)
    // =========================================================================
    private fun renderFlowTab() {
        val settings = store.getSettings()
        val (resolvedEngine, fallbackNote) = engineRouter.resolveEngine(settings)
        val micOk = OnboardingHelper.hasMicPermission(this)
        val notifOk = OnboardingHelper.hasNotificationPermission(this)
        val a11yOk = OnboardingHelper.isAccessibilityEnabled(this)
        val batteryOk = OnboardingHelper.isBatteryOptimizationIgnored(this)
        val imeOk = OnboardingHelper.isImeEnabled(this)

        // Hero Orb Card
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#161826"), colSurface)
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#2A2D42"))
            }
            setPadding(dp(18), dp(20), dp(18), dp(18))
            layoutParams = lpBottom(dp(12))
        }

        val statusWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val statusTv = tv("● ACTIVE: ${resolvedEngine.id.shortLabel.uppercase(Locale.ROOT)}", 10f, colAccent, bold = true).apply {
            letterSpacing = 0.08f
            background = roundBg(colAccentBg, dp(999), colAccentBorder)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        orbStatusRef = statusTv
        statusWrap.addView(statusTv)
        heroCard.addView(statusWrap)

        val orbFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(106), dp(106)).apply {
                topMargin = dp(14)
                bottomMargin = dp(10)
            }
        }
        val ring = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#266366F1"))
                setStroke(dp(1), Color.parseColor("#66818CF8"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(102), dp(102), Gravity.CENTER)
        }
        orbRingRef = ring
        orbFrame.addView(ring)

        val orbBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(colPrimary, colViolet)
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(2), Color.parseColor("#66FFFFFF"))
        }
        orbBgRef = orbBg
        orbFrame.addView(ImageView(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.WHITE)
            background = orbBg
            setPadding(dp(22), dp(22), dp(22), dp(22))
            elevation = dp(10).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(74), dp(74), Gravity.CENTER)
            setOnClickListener {
                if (!micOk) {
                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    return@setOnClickListener
                }
                if (engineRouter.isListening()) engineRouter.stopAndCommit()
                else engineRouter.start(store.getSettings(), this@MainActivity)
            }
        })
        heroCard.addView(orbFrame)

        val hintTv = tv(
            fallbackNote ?: "Tap orb to dictate · Check to insert · X to discard",
            12f, if (fallbackNote != null) colWarn else colMuted
        ).apply { gravity = Gravity.CENTER }
        orbHintRef = hintTv
        heroCard.addView(hintTv)

        heroCard.addView(gradientButton(
            text = if (FlowOverlayService.isRunning) "■  Stop Floating Bubble" else "✦  Start Floating Bubble",
            colors = if (FlowOverlayService.isRunning) intArrayOf(colDanger, colOrange) else intArrayOf(colPrimary, colViolet)
        ) {
            if (FlowOverlayService.isRunning) {
                stopService(Intent(this, FlowOverlayService::class.java))
                toast("Bubble stopped")
            } else {
                if (!micOk || !a11yOk) {
                    toast("Allow Microphone & Accessibility below first")
                    return@gradientButton
                }
                ContextCompat.startForegroundService(this, Intent(this, FlowOverlayService::class.java))
                toast("Floating bubble active")
            }
            contentContainer.postDelayed({ renderCurrentTab() }, 180)
        }.apply { layoutParams = lpTop(dp(12)) })

        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lpTop(dp(8))
        }
        quickRow.addView(pillAction("Undo Last", colElevated) {
            val ok = FlowAccessibilityService.instance?.undoLastInsert() ?: false
            toast(if (ok) "Undid last insert" else "No active field to undo in")
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f) })
        quickRow.addView(spacerW(dp(8)))
        quickRow.addView(pillAction("Paste Last", colElevated) {
            val last = store.getLastTranscription()
            if (last.isBlank()) toast("No previous transcription")
            else {
                val outcome = FlowAccessibilityService.instance?.insertText(last)
                val ok = outcome == FlowAccessibilityService.InsertOutcome.INSERTED_IME ||
                    outcome == FlowAccessibilityService.InsertOutcome.INSERTED_SET_TEXT ||
                    outcome == FlowAccessibilityService.InsertOutcome.INSERTED_PASTE
                if (!ok) copyText(last)
                else toast("Inserted last transcription")
            }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f) })
        heroCard.addView(quickRow)
        contentContainer.addView(heroCard)

        // Savings & Warm Rolling-Median Latency Dashboard
        val stats = store.getStats()
        val warmMedianMs = com.flowlite.app.data.LatencyLogEntry.rollingMedianWarmMs(store.getLatencyLog())
        val latencyLabel = com.flowlite.app.data.LatencyLogEntry.formatLatency(
            if (warmMedianMs > 0L) warmMedianMs else stats.lastLatencyMs
        )
        val statsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lpBottom(dp(12))
        }
        statsRow.addView(statTile("WORDS", "${stats.totalWords}"))
        statsRow.addView(spacerW(dp(6)))
        statsRow.addView(statTile("WPM", "${stats.averageWpm}"))
        statsRow.addView(spacerW(dp(6)))
        statsRow.addView(statTile("SAVED", "${String.format(Locale.US, "%.1f", stats.estimatedMinutesSaved.coerceAtLeast(0.0))}m"))
        statsRow.addView(spacerW(dp(6)))
        statsRow.addView(statTile("LATENCY", latencyLabel))
        contentContainer.addView(statsRow)

        // Recent Dictations card (routes to History via "See all")
        val recentItems = store.getHistory().take(2)
        val recentCard = card()
        val recentHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        recentHeader.addView(tv("Recent", 15f, colText, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        recentHeader.addView(tv("See all →", 12f, colPrimaryLight, bold = true).apply {
            setPadding(dp(8), dp(2), dp(2), dp(2))
            setOnClickListener {
                showingHistory = true
                renderCurrentTab()
            }
        })
        recentCard.addView(recentHeader)
        if (recentItems.isEmpty()) {
            recentCard.addView(tv("No dictations saved yet.", 12f, colMuted).apply { setPadding(0, dp(6), 0, 0) })
        } else {
            recentItems.forEach { item ->
                recentCard.addView(tv(item.cleanedText, 13f, colText).apply {
                    maxLines = 2
                    setPadding(0, dp(6), 0, dp(2))
                })
            }
        }
        contentContainer.addView(recentCard)

        // Onboarding & HyperOS Checklist (auto-collapses once all 4 core permissions are Ready)
        val coreReady = micOk && notifOk && a11yOk && batteryOk
        val permCard = card()
        val permHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                onboardingExpanded = !onboardingExpanded
                renderCurrentTab()
            }
        }
        permHeader.addView(tv("Onboarding & HyperOS Checklist", 15f, colText, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        permHeader.addView(tv(
            if (coreReady && !onboardingExpanded) "● All Ready  ▾" else if (coreReady) "Hide  ▴" else "Setup",
            11f, if (coreReady) colAccent else colPrimaryLight, bold = true
        ))
        permCard.addView(permHeader)
        if (!coreReady || onboardingExpanded) {
            permCard.addView(permRow("Microphone Access", micOk) {
                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            })
            permCard.addView(permRow("Notifications (Mic Indicator)", notifOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            })
            permCard.addView(permRow("Accessibility (Bubble + Cursor Insert)", a11yOk) {
                OnboardingHelper.openAccessibilitySettings(this)
            })
            permCard.addView(permRow("Battery Saver → Unrestricted", batteryOk) {
                OnboardingHelper.openBatteryOptimizationSettings(this)
            })
            permCard.addView(permRow("HyperOS Autostart Guidance", false, actionLabel = "Open") {
                OnboardingHelper.openHyperOsAutostart(this)
            })
            permCard.addView(permRow("Secondary Voice Keyboard (Optional)", imeOk, actionLabel = if (imeOk) "Switch" else "Enable") {
                if (imeOk) OnboardingHelper.showKeyboardPicker(this)
                else OnboardingHelper.openKeyboardSettings(this)
            })
        }
        contentContainer.addView(permCard)

        // Expandable Cleanup Studio & Command Mode (collapsed by default to keep Flow clean)
        val pad = card()
        val padHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                cleanupStudioExpanded = !cleanupStudioExpanded
                renderCurrentTab()
            }
        }
        padHeader.addView(tv("Test Cleanup & Command Mode", 15f, colText, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        padHeader.addView(tv(if (cleanupStudioExpanded) "Hide  ▴" else "Open  ▾", 11f, colPrimaryLight, bold = true))
        pad.addView(padHeader)

        if (cleanupStudioExpanded) {
            val rawEt = EditText(this).apply {
                hint = "Speak or type messy text…"
                setHintTextColor(colMuted)
                setTextColor(colText)
                textSize = 13f
                background = roundBg(colElevated, dp(12), colBorder)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                minLines = 2
                gravity = Gravity.TOP
                layoutParams = lpTop(dp(8))
                setText("um meet at three thirty pm no actually 4 pm comma twenty twenty six")
            }
            rawInputRef = rawEt
            pad.addView(rawEt)

            val cleanedTv = tv("", 14f, Color.parseColor("#D1FAE5")).apply {
                background = roundBg(colAccentBg, dp(12), colAccentBorder)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = lpTop(dp(8))
            }
            cleanedOutputRef = cleanedTv
            pad.addView(cleanedTv)

            val metaTv = tv("", 11f, colMuted).apply { setPadding(dp(2), dp(6), 0, dp(8)) }
            metaRef = metaTv
            pad.addView(metaTv)

            val chipScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                isHorizontalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(18))
                setPadding(dp(2), 0, dp(16), 0)
            }
            val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            CommandAction.entries.forEach { cmd ->
                chipRow.addView(tv(cmd.displayName, 12f, colText).apply {
                    background = roundBg(colElevated, dp(999), colBorder)
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) }
                    setOnClickListener {
                        cleanedTv.text = CommandTransformer.apply(cleanedTv.text.toString(), cmd)
                        toast("Applied: ${cmd.displayName}")
                    }
                })
            }
            chipScroll.addView(chipRow)
            pad.addView(chipScroll)

            if (settings.cloudCleanupEnabled && !settings.strictOffline) {
                val instrEt = inputEt("Cloud rewrite instruction (e.g. shorten to 1 line)")
                instrEt.layoutParams = lpTop(dp(10))
                pad.addView(instrEt)
                pad.addView(pillAction("Run Cloud Rewrite", colPrimary) {
                    val instr = instrEt.text.toString().trim()
                    if (instr.isEmpty()) return@pillAction
                    engineRouter.cloudEngine.rewriteAsync(
                        settings = store.getSettings(),
                        inputText = cleanedTv.text.toString(),
                        instruction = instr,
                        onResult = { out -> cleanedTv.text = out; toast("Cloud rewrite applied") },
                        onError = { err -> toast(err) }
                    )
                })
            }

            val runPreview = {
                val res = processor.process(
                    rawText = rawEt.text.toString(),
                    settings = store.getSettings(),
                    dictionary = store.getDictionary(),
                    snippets = store.getSnippets()
                )
                cleanedTv.text = res.cleanedText.ifEmpty { "(empty)" }
                val fWord = if (res.fillersRemoved == 1) "filler" else "fillers"
                val bWord = if (res.correctionsApplied == 1) "backtrack" else "backtracks"
                metaTv.text = "${res.fillersRemoved} $fWord · ${res.correctionsApplied} $bWord · ${res.stagesApplied.joinToString(" → ")}"
            }
            rawEt.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = runPreview()
            })
            runPreview()
        }
        contentContainer.addView(pad)
    }

    // =========================================================================
    // TAB 1: MODEL MANAGER (download, SHA-256 verify, size, progress, delete)
    // =========================================================================
    private fun renderModelsTab() {
        val settings = store.getSettings()
        val head = card()
        head.addView(tv("Offline Whisper Models", 18f, colText, bold = true))
        head.addView(tv("Downloaded on demand with SHA-256 verification. Each model is under 600 MB. Respects Strict Offline.", 12f, colMuted).apply {
            setPadding(0, dp(3), 0, dp(8))
        })
        head.addView(tv("English model: ${settings.modelForEnglish}  ·  Kannada model: ${settings.modelForKannada}", 12f, colPrimaryLight, bold = true))
        contentContainer.addView(head)

        ModelCatalog.MODELS.forEach { spec ->
            val installed = modelManager.isModelInstalled(spec.id)
            val pct = downloadProgress[spec.id]
            val c = card()
            c.addView(tv(spec.displayName, 16f, colText, bold = true))
            c.addView(tv("${spec.description}\nSize: ${spec.totalSizeMb} MB · Languages: ${spec.languages.joinToString(", ").uppercase()}", 12f, colMuted).apply {
                setPadding(0, dp(3), 0, dp(8))
            })

            if (pct != null && pct in 0..99) {
                c.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = pct
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10))
                })
                c.addView(tv(downloadStatusText[spec.id] ?: "$pct%", 11f, colPrimaryLight).apply { setPadding(0, dp(4), 0, dp(6)) })
                c.addView(pillAction("Cancel Download", colDanger) {
                    modelManager.cancelDownload()
                    downloadProgress.remove(spec.id)
                    renderCurrentTab()
                })
            } else if (installed) {
                val diskMb = modelManager.installedSizeBytes(spec.id) / (1024L * 1024L)
                c.addView(tv("✓ Installed & verified ($diskMb MB on disk)", 12f, colAccent, bold = true))
                val btnRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = lpTop(dp(8))
                }
                val enActive = settings.modelForEnglish == spec.id
                val enBtn = if (enActive) {
                    tv("✓ Active for EN", 12f, colAccent, bold = true).apply {
                        gravity = Gravity.CENTER
                        background = roundBg(colAccentBg, dp(10), colAccentBorder)
                        minHeight = dp(42)
                        layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
                    }
                } else {
                    pillAction("Use for EN", colPrimary) {
                        store.saveSettings(store.getSettings().copy(modelForEnglish = spec.id))
                        renderCurrentTab()
                    }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f) }
                }
                btnRow.addView(enBtn)
                btnRow.addView(spacerW(dp(6)))
                if ("kn" in spec.languages) {
                    val knActive = settings.modelForKannada == spec.id
                    val knBtn = if (knActive) {
                        tv("✓ Active for KN", 12f, colAccent, bold = true).apply {
                            gravity = Gravity.CENTER
                            background = roundBg(colAccentBg, dp(10), colAccentBorder)
                            minHeight = dp(42)
                            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
                        }
                    } else {
                        pillAction("Use for KN", colPrimary) {
                            store.saveSettings(store.getSettings().copy(modelForKannada = spec.id))
                            renderCurrentTab()
                        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f) }
                    }
                    btnRow.addView(knBtn)
                    btnRow.addView(spacerW(dp(6)))
                }
                btnRow.addView(pillAction("Delete", colDanger) {
                    modelManager.deleteModel(spec.id)
                    toast("Deleted ${spec.displayName}")
                    renderCurrentTab()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f) })
                c.addView(btnRow)
            } else {
                val startModelDownload = { allowOneTime: Boolean ->
                    val effectiveSettings = if (allowOneTime) store.getSettings().copy(strictOffline = false) else store.getSettings()
                    downloadProgress[spec.id] = 0
                    downloadStatusText[spec.id] = "Starting…"
                    renderCurrentTab()
                    modelManager.downloadModel(spec, effectiveSettings, object : ModelManager.DownloadListener {
                        override fun onProgress(modelId: String, fileName: String, percent: Int, downloadedBytes: Long, totalBytes: Long) {
                            runOnUiThread {
                                downloadProgress[modelId] = percent
                                downloadStatusText[modelId] = "$fileName · $percent% (${downloadedBytes / (1024 * 1024)}/${totalBytes / (1024 * 1024)} MB)"
                                if (activeTab == 1 && !showingHistory) renderCurrentTab()
                            }
                        }

                        override fun onComplete(modelId: String) {
                            runOnUiThread {
                                downloadProgress.remove(modelId)
                                downloadStatusText.remove(modelId)
                                toast("${spec.displayName} verified & ready!")
                                engineRouter.warmUp(store.getSettings())
                                if (activeTab == 1 && !showingHistory) renderCurrentTab()
                            }
                        }

                        override fun onError(modelId: String, message: String) {
                            runOnUiThread {
                                downloadProgress.remove(modelId)
                                downloadStatusText.remove(modelId)
                                toast(message)
                                if (activeTab == 1 && !showingHistory) renderCurrentTab()
                            }
                        }
                    })
                }
                val isStrict = store.getSettings().strictOffline
                val dlBtn = gradientButton(
                    text = if (isStrict) "Download (${spec.totalSizeMb} MB) · Offline ON" else "Download (${spec.totalSizeMb} MB)",
                    colors = if (isStrict) intArrayOf(colElevated, colElevated) else intArrayOf(colPrimary, colViolet)
                ) {
                    if (store.getSettings().strictOffline) {
                        android.app.AlertDialog.Builder(this)
                            .setTitle("Strict Offline is ON")
                            .setMessage("Strict Offline is ON — allow this one-time SHA-256 verified model download (${spec.totalSizeMb} MB)?")
                            .setNegativeButton("Keep Offline", null)
                            .setPositiveButton("Allow Once") { _, _ -> startModelDownload(true) }
                            .show()
                        return@gradientButton
                    }
                    startModelDownload(false)
                }.apply {
                    if (isStrict) {
                        alpha = 0.65f
                        setTextColor(colMuted)
                    }
                }
                c.addView(dlBtn)
                if (isStrict) {
                    c.addView(tv("Tap to allow a one-time SHA-256 verified download, or turn off Strict Offline in Settings.", 11f, colMuted).apply {
                        setPadding(dp(2), dp(6), dp(2), 0)
                    })
                }
            }
            contentContainer.addView(c)
        }
    }

    // =========================================================================
    // HISTORY (Routed from Flow -> Recent -> See all)
    // =========================================================================
    private fun renderHistoryTab() {
        val policy = store.getSettings().retentionPolicy
        val items = store.getHistory()
        val topCard = card()
        val hRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hRow.addView(tv("Dictation History", 18f, colText, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hRow.addView(tv("← Flow", 12f, colPrimaryLight, bold = true).apply {
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener {
                showingHistory = false
                activeTab = 0
                renderCurrentTab()
            }
        })
        topCard.addView(hRow)
        val countLabel = if (items.size == 1) "1 item" else "${items.size} items"
        topCard.addView(tv("${policy.displayName} · 100% local ($countLabel)", 12f, colMuted).apply {
            setPadding(0, dp(3), 0, dp(8))
        })
        topCard.addView(pillAction("Clear All History", colDanger) {
            store.clearHistory()
            toast("History cleared")
            renderCurrentTab()
        })
        contentContainer.addView(topCard)

        if (items.isEmpty()) {
            contentContainer.addView(card().apply {
                addView(tv("No dictations saved yet.", 13f, colMuted))
            })
            return
        }
        val fmt = SimpleDateFormat("MMM d · HH:mm", Locale.getDefault())
        items.forEach { item ->
            val c = card()
            c.addView(tv("${fmt.format(Date(item.timestampMs))} · ${item.engineUsed.shortLabel} · ${item.styleProfile.displayName}${if (item.stopToInsertMs > 0) " · ${item.stopToInsertMs}ms" else ""}", 11f, colPrimaryLight, bold = true))
            c.addView(tv(item.cleanedText, 14f, colText).apply { setPadding(0, dp(6), 0, dp(6)) })
            c.addView(pillAction("Copy", colElevated) { copyText(item.cleanedText) })
            contentContainer.addView(c)
        }
    }

    // =========================================================================
    // TAB 3: DICTIONARY & SNIPPETS
    // =========================================================================
    private fun renderDictionaryTab() {
        val dictCard = card()
        dictCard.addView(tv("Personal Dictionary", 18f, colText, bold = true))
        val spokenEt = inputEt("Spoken phrase (e.g. super base)")
        val repEt = inputEt("Exact spelling (e.g. Supabase)")
        dictCard.addView(spokenEt); dictCard.addView(spacerH(dp(6))); dictCard.addView(repEt)
        dictCard.addView(gradientButton("Add Term", intArrayOf(colPrimary, colViolet)) {
            val sp = spokenEt.text.toString().trim()
            val rp = repEt.text.toString().trim()
            if (sp.isEmpty() || rp.isEmpty()) return@gradientButton
            val updated = store.getDictionary().toMutableList()
            updated.add(0, DictionaryEntry(sp, rp))
            store.saveDictionary(updated)
            renderCurrentTab()
        })
        store.getDictionary().take(15).forEachIndexed { idx, e ->
            dictCard.addView(removableRow("${e.spoken}  →  ${e.replacement}") {
                val list = store.getDictionary().toMutableList()
                if (idx in list.indices) list.removeAt(idx)
                store.saveDictionary(list)
                renderCurrentTab()
            })
        }
        contentContainer.addView(dictCard)

        val snipCard = card()
        snipCard.addView(tv("Voice Snippets", 18f, colText, bold = true))
        val trigEt = inputEt("Cue phrase (e.g. my calendar)")
        val expEt = inputEt("Expanded text")
        snipCard.addView(trigEt); snipCard.addView(spacerH(dp(6))); snipCard.addView(expEt)
        snipCard.addView(pillAction("Add Snippet", colAccent) {
            val t = trigEt.text.toString().trim()
            val ex = expEt.text.toString().trim()
            if (t.isEmpty() || ex.isEmpty()) return@pillAction
            val updated = store.getSnippets().toMutableList()
            updated.add(0, VoiceSnippet(t, ex))
            store.saveSnippets(updated)
            renderCurrentTab()
        })
        store.getSnippets().forEachIndexed { idx, s ->
            snipCard.addView(removableRow("\"${s.trigger}\" → ${s.expansion}") {
                val list = store.getSnippets().toMutableList()
                if (idx in list.indices) list.removeAt(idx)
                store.saveSnippets(list)
                renderCurrentTab()
            })
        }
        contentContainer.addView(snipCard)
    }

    // =========================================================================
    // TAB 4: STYLES & BANKING GUARD
    // =========================================================================
    private fun renderStylesTab() {
        val s = store.getSettings()
        val styleCard = card()
        styleCard.addView(tv("Default Tone Profile", 18f, colText, bold = true))
        StyleProfile.entries.forEach { profile ->
            val active = s.defaultStyle == profile
            val btn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(if (active) colPrimarySoft else colElevated, dp(12), if (active) colPrimary else colBorder)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = lpTop(dp(8))
                setOnClickListener {
                    store.saveSettings(s.copy(defaultStyle = profile))
                    renderCurrentTab()
                }
            }
            btn.addView(tv("${profile.displayName}${if (active) "  ✓" else ""}", 14f, colText, bold = true))
            btn.addView(tv(profile.description, 12f, colMuted))
            styleCard.addView(btn)
        }
        contentContainer.addView(styleCard)

        val guardCard = card()
        guardCard.addView(tv("Banking & Password Guard", 18f, colText, bold = true))
        guardCard.addView(tv("${StyleProfiles.DEFAULT_BANKING_PACKAGES.size} banking, UPI & password apps pre-blocked.", 12f, colMuted).apply {
            setPadding(0, dp(3), 0, dp(8))
        })
        val pkgEt = inputEt("Add package to block")
        guardCard.addView(pkgEt)
        guardCard.addView(pillAction("Block Package", colDanger) {
            val pkg = pkgEt.text.toString().trim()
            if (pkg.isEmpty()) return@pillAction
            val set = store.getExtraBlockedApps().toMutableSet()
            set.add(pkg)
            store.saveExtraBlockedApps(set)
            renderCurrentTab()
        })
        contentContainer.addView(guardCard)
    }

    // =========================================================================
    // TAB 4: SETTINGS (Engines, Strict Offline, Cloud, Cleanup, Bubble, Privacy)
    // =========================================================================
    private fun renderSettingsTab() {
        val s = store.getSettings()

        // Language & Engine (purple = selected/interactive, green = healthy/active status)
        val engCard = card()
        engCard.addView(tv("Language & Speech Engine", 16f, colText, bold = true))
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = lpTop(dp(8)) }
        listOf("en-IN" to "English", "kn-IN" to "Kannada").forEach { (tag, label) ->
            val active = s.languageTag == tag
            langRow.addView(pillAction(label, if (active) colPrimary else colElevated) {
                store.saveSettings(store.getSettings().copy(languageTag = tag))
                renderCurrentTab()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) } })
        }
        engCard.addView(langRow)

        EngineId.entries.forEach { eid ->
            val active = s.preferredEngine == eid
            engCard.addView(tv("${if (active) "●  " else "○  "}${eid.displayName}", 13f, if (active) colPrimaryLight else colText, bold = active).apply {
                setPadding(dp(4), dp(10), dp(4), dp(6))
                setOnClickListener {
                    store.saveSettings(store.getSettings().copy(preferredEngine = eid))
                    renderCurrentTab()
                }
            })
        }
        contentContainer.addView(engCard)

        // Strict Offline & Optional Cloud
        val cloudCard = card()
        cloudCard.addView(tv("Strict Offline & Optional Cloud", 16f, colText, bold = true))
        cloudCard.addView(toggleRow("Strict Offline (blocks ALL network calls)", s.strictOffline) {
            store.saveSettings(store.getSettings().copy(strictOffline = it))
            renderCurrentTab()
        })
        cloudCard.addView(toggleRow("Optional Cloud Transcription (OFF by default)", s.cloudTranscriptionEnabled) {
            store.saveSettings(store.getSettings().copy(cloudTranscriptionEnabled = it))
            renderCurrentTab()
        })
        cloudCard.addView(toggleRow("Optional Cloud AI Cleanup / Rewrite", s.cloudCleanupEnabled) {
            store.saveSettings(store.getSettings().copy(cloudCleanupEnabled = it))
            renderCurrentTab()
        })

        // Hide OpenAI cloud fields when Strict Offline is ON and both Cloud toggles are OFF
        val showCloudConfig = !s.strictOffline || s.cloudTranscriptionEnabled || s.cloudCleanupEnabled
        if (showCloudConfig) {
            val baseEt = inputEt("Base URL (https://api.openai.com/v1)").apply { setText(s.cloudBaseUrl) }
            val keyEt = inputEt(if (vault.hasCloudApiKey()) "API Key saved (Keystore encrypted) — enter to replace" else "API Key (stored encrypted in Keystore)").apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            cloudCard.addView(spacerH(dp(6))); cloudCard.addView(baseEt)
            cloudCard.addView(spacerH(dp(6))); cloudCard.addView(keyEt)
            val kRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = lpTop(dp(8)) }
            kRow.addView(pillAction("Save Cloud Config", colPrimary) {
                store.saveSettings(store.getSettings().copy(cloudBaseUrl = baseEt.text.toString().trim().ifEmpty { "https://api.openai.com/v1" }))
                val newKey = keyEt.text.toString().trim()
                if (newKey.isNotEmpty()) vault.saveCloudApiKey(newKey)
                toast("Saved encrypted cloud settings")
                renderCurrentTab()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f) })
            kRow.addView(spacerW(dp(6)))
            kRow.addView(pillAction("Clear Key", colDanger) {
                vault.clearCloudApiKey()
                toast("API key removed")
                renderCurrentTab()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(42), 0.7f) })
            cloudCard.addView(kRow)
        } else {
            cloudCard.addView(tv("● Cloud endpoints hidden while Strict Offline is ON and cloud toggles are OFF.", 11f, colAccent).apply {
                setPadding(dp(2), dp(6), dp(2), 0)
            })
        }
        contentContainer.addView(cloudCard)

        // Bubble Visibility & Cleanup toggles
        val opts = card()
        opts.addView(tv("Bubble & Cleanup Options", 16f, colText, bold = true))
        BubbleVisibilityMode.entries.forEach { mode ->
            val active = s.bubbleVisibilityMode == mode
            opts.addView(tv("${if (active) "●  " else "○  "}${mode.displayName}", 12f, if (active) colPrimaryLight else colText).apply {
                setPadding(dp(4), dp(7), dp(4), dp(5))
                setOnClickListener {
                    store.saveSettings(store.getSettings().copy(bubbleVisibilityMode = mode))
                    renderCurrentTab()
                }
            })
        }
        opts.addView(toggleRow("Auto-stop & insert after pause", s.autoStopOnPause) {
            store.saveSettings(store.getSettings().copy(autoStopOnPause = it))
            renderCurrentTab()
        })
        if (s.autoStopOnPause) {
            val pRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            listOf(1000L to "1.0s pause", 1600L to "1.6s pause", 2000L to "2.0s pause").forEach { (ms, label) ->
                val active = s.pauseTimeoutMs == ms
                pRow.addView(pillAction(label, if (active) colPrimary else colElevated) {
                    store.saveSettings(store.getSettings().copy(pauseTimeoutMs = ms))
                    renderCurrentTab()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(6) } })
            }
            opts.addView(pRow)
        }
        opts.addView(toggleRow("Live Partial Text (off = fastest stop)", s.enableLivePartials) { store.saveSettings(store.getSettings().copy(enableLivePartials = it)) })
        opts.addView(toggleRow("Hold-to-Talk (press & hold bubble)", s.holdToTalkEnabled) { store.saveSettings(store.getSettings().copy(holdToTalkEnabled = it)) })
        opts.addView(toggleRow("Numbers as Digits (years/times/phones/decimals)", s.enableNumberFormatting) { store.saveSettings(store.getSettings().copy(enableNumberFormatting = it)) })
        opts.addView(toggleRow("Remove Fillers", s.removeFillers) { store.saveSettings(store.getSettings().copy(removeFillers = it)) })
        opts.addView(toggleRow("Remove Stutters", s.removeStutters) { store.saveSettings(store.getSettings().copy(removeStutters = it)) })
        opts.addView(toggleRow("Backtrack Self-Corrections", s.enableBacktrackCorrections) { store.saveSettings(store.getSettings().copy(enableBacktrackCorrections = it)) })
        opts.addView(toggleRow("Smart Punctuation", s.enableSmartPunctuation) { store.saveSettings(store.getSettings().copy(enableSmartPunctuation = it)) })
        opts.addView(toggleRow("Auto-Format Lists", s.enableListFormatting) { store.saveSettings(store.getSettings().copy(enableListFormatting = it)) })
        opts.addView(toggleRow("Whisper Quiet Mode", s.whisperQuietMode) { store.saveSettings(store.getSettings().copy(whisperQuietMode = it)) })
        opts.addView(toggleRow("Hide in Banking/UPI Apps", s.hideInBankingApps) { store.saveSettings(store.getSettings().copy(hideInBankingApps = it)) })
        contentContainer.addView(opts)

        val dbg = card()
        dbg.addView(tv("Debug: Performance & Latency Log", 16f, colText, bold = true))
        dbg.addView(tv("Whisper CPU threads (2 = cooler/battery, 4 = faster decode):", 11f, colMuted).apply {
            setPadding(0, dp(4), 0, dp(6))
        })
        val thRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lpBottom(dp(8))
        }
        listOf(2, 4).forEach { count ->
            val active = s.whisperThreads == count
            thRow.addView(pillAction(
                "$count threads",
                if (active) colPrimary else colElevated
            ) {
                store.saveSettings(store.getSettings().copy(whisperThreads = count))
                renderCurrentTab()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(6) } })
        }
        dbg.addView(thRow)
        val logs = store.getLatencyLog().take(5)
        if (logs.isEmpty()) {
            dbg.addView(tv("No latency entries yet. No transcript text is ever logged here.", 11f, colMuted))
        } else {
            logs.forEach { e ->
                val warmLabel = if (e.isWarm) "warm" else "cold"
                dbg.addView(tv(
                    "${e.modelId} · ${e.threads}T · $warmLabel ${com.flowlite.app.data.LatencyLogEntry.formatLatency(e.warmTotalMs)} (dec ${e.decodeMs}ms + cln ${e.cleanupMs}ms) · ${e.insertMethod}",
                    11f, if (e.isWarm) colAccent else colWarn
                ).apply { setPadding(0, dp(2), 0, dp(2)) })
            }
            dbg.addView(pillAction("Clear Latency Log", colElevated) {
                store.clearLatencyLog()
                renderCurrentTab()
            }.apply { layoutParams = lpTop(dp(8)).apply { height = dp(36) } })
        }
        contentContainer.addView(dbg)

        val priv = card()
        priv.addView(tv("History Retention", 16f, colText, bold = true))
        RetentionPolicy.entries.forEach { policy ->
            val active = s.retentionPolicy == policy
            priv.addView(tv("${if (active) "●  " else "○  "}${policy.displayName}", 13f, if (active) colPrimaryLight else colText).apply {
                setPadding(dp(4), dp(9), dp(4), dp(9))
                setOnClickListener {
                    store.saveSettings(store.getSettings().copy(retentionPolicy = policy))
                    if (policy == RetentionPolicy.OFF) store.clearHistory()
                    renderCurrentTab()
                }
            })
        }
        contentContainer.addView(priv)
    }

    // SpeechEngineListener callbacks
    override fun onEngineState(engineId: EngineId, listening: Boolean) {
        micActive = listening
        orbBgRef?.colors = if (listening) intArrayOf(colDanger, colOrange) else intArrayOf(colPrimary, colViolet)
        orbStatusRef?.text = if (listening) "● LISTENING (${engineId.shortLabel})" else "● ACTIVE: ${engineId.shortLabel.uppercase(Locale.ROOT)}"
        if (listening) startOrbPulse() else stopOrbPulse()
    }

    override fun onPartialText(text: String) {
        rawInputRef?.setText(text)
    }

    override fun onFinalText(rawText: String, durationMs: Long, stopToInsertMs: Long, engineId: EngineId) {
        rawInputRef?.setText(rawText)
        val res = processor.process(rawText, store.getSettings(), store.getDictionary(), store.getSnippets())
        cleanedOutputRef?.text = res.cleanedText
        store.recordSession(
            HistoryItem(
                id = System.currentTimeMillis(),
                timestampMs = System.currentTimeMillis(),
                rawText = rawText,
                cleanedText = res.cleanedText,
                appPackage = packageName,
                styleProfile = res.appliedStyle,
                engineUsed = engineId,
                fillersRemoved = res.fillersRemoved,
                correctionsApplied = res.correctionsApplied,
                durationMs = durationMs,
                stopToInsertMs = stopToInsertMs
            )
        )
        toast("Cleaned in ${stopToInsertMs}ms (${engineId.shortLabel})")
    }

    override fun onRmsChanged(rmsdB: Float) {
        if (!micActive) return
        val s = (1f + (rmsdB.coerceIn(0f, 12f) / 42f)).coerceIn(1f, 1.24f)
        orbRingRef?.scaleX = s
        orbRingRef?.scaleY = s
    }

    override fun onError(message: String) = toast(message)

    private fun startOrbPulse() {
        val ring = orbRingRef ?: return
        stopOrbPulse()
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            ring,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.26f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.26f),
            PropertyValuesHolder.ofFloat("alpha", 0.9f, 0.2f)
        ).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopOrbPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        orbRingRef?.apply { scaleX = 1f; scaleY = 1f; alpha = 1f }
    }

    // UI Helpers
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundBg(colSurface, dp(18), colBorder)
        setPadding(dp(14), dp(14), dp(14), dp(14))
        layoutParams = lpBottom(dp(12))
    }

    private fun statTile(label: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = roundBg(colSurface, dp(14), colBorder)
        setPadding(dp(4), dp(10), dp(4), dp(10))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        addView(tv(value, 15f, colText, bold = true).apply { gravity = Gravity.CENTER })
        addView(tv(label, 9f, colMuted, bold = true).apply { gravity = Gravity.CENTER })
    }

    private fun permRow(label: String, ok: Boolean, actionLabel: String = "Enable", onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(5), 0, dp(5))
        addView(tv("${if (ok) "●" else "○"}  $label", 12f, if (ok) colAccent else colText).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (!ok || actionLabel == "Switch" || actionLabel == "Open") {
            addView(tv(actionLabel, 11f, Color.WHITE, bold = true).apply {
                background = roundBg(colElevated, dp(999), colBorder)
                setPadding(dp(12), dp(5), dp(12), dp(5))
                setOnClickListener { onClick() }
            })
        } else {
            addView(tv("Ready", 11f, colAccent, bold = true))
        }
    }

    private fun removableRow(label: String, onRemove: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(4))
        addView(tv(label, 12f, colText).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        addView(tv("✕", 14f, colDanger).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { onRemove() }
        })
    }

    private fun toggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label
        textSize = 12f
        setTextColor(colText)
        isChecked = checked
        minHeight = dp(44)
        setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
    }

    private fun gradientButton(text: String, colors: IntArray, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = dp(12).toFloat() }
        minHeight = dp(46)
        layoutParams = lpTop(dp(8))
        setOnClickListener { onClick() }
    }

    private fun pillAction(text: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = roundBg(color, dp(10))
        minHeight = dp(42)
        setOnClickListener { onClick() }
    }

    private fun inputEt(hint: String) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(colMuted)
        setTextColor(colText)
        textSize = 12f
        background = roundBg(colElevated, dp(10), colBorder)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setSingleLine(true)
    }

    private fun tv(text: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun roundBg(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius.toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("FlowLite", text))
        toast("Copied to clipboard")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    private fun lpBottom(px: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px }
    private fun lpTop(px: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px }
    private fun spacerW(px: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(px, 1) }
    private fun spacerH(px: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, px) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
