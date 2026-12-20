package com.example.fm1burger

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        const val REQ_IMPORT = 10
        const val REQ_EXPORT = 11
        const val REQ_EXPORT_FILE = 12
        const val REQ_SYX = 13
        const val REQ_BACKUP = 14              // 3.65: BACKUP EVERYTHING: where the zip goes
        const val REQ_RESTORE = 15             // and RESTORE: the zip to read

        // page numbers (the order of the screens list)
        const val TAB_TRACKS = 0
        const val TAB_STEPS = 1
        const val TAB_MIXER = 2
        const val TAB_LIBRARY = 3
        const val TAB_SETUP = 14
        const val TAB_AUTO = 15

        // the 5 sections of the bottom bar, and the pages inside each one (3.0 Lab)
        val SECTIONS = arrayOf(
            intArrayOf(10, 2),                      // Home: lanes, mixer
            intArrayOf(0, 1, 3),                    // Sampler: SAMPLING, steps, Maker Bank
            intArrayOf(16, 6, 13, 7, 12, 11),       // Instruments: MPC, drum steps, bassline, analog, guitars, ambient (3.19: no Voice)
            intArrayOf(9, 15),                      // Song, automation
            intArrayOf(14)                          // Setup
        )
        val SECTION_NAMES = arrayOf("⌂ Home", "SAMPLE", "Instruments", "Song", "Setup")
        const val TAB_EDIT = 4
        const val TAB_FX = 5
        const val TAB_PADS = 6
        const val TAB_SYNTH = 7
        const val TAB_VOICE = 8
        const val TAB_SONG = 9
        const val TAB_HOME = 10
        const val TAB_AMBIENT = 11
        const val TAB_GUITAR = 12
        const val TAB_BASS = 13
        const val TAB_MPC = 16
    }

    lateinit var ui: Ui
    lateinit var store: Store
    lateinit var engine: Engine
    lateinit var recorder: Recorder
    lateinit var midi: MidiLink
    /** 3.70: FM MONITOR (Home's button): the FM-1's screen over the USB cable. */
    val fmMonitor by lazy { FmMonitor(this) }
    lateinit var project: Project
    lateinit var flow: RecordFlow
    lateinit var editScreen: EditScreen
    lateinit var libraryScreen: LibraryScreen
    lateinit var synthScreen: SynthScreen
    lateinit var bassScreen: SynthScreen
    lateinit var homeScreen: HomeScreen
    lateinit var tracksScreen: SamplingScreen
    lateinit var voiceScreen: VoiceScreen
    lateinit var guitarScreen: GuitarScreen

    /** What the 16 lanes of the Home page show (saved with the project). */
    val lanes = LaneSetup()

    var sel = 0
    /** 4.57: the MPC pad whose sound is being edited on the SAMPLE page (TAKE there brings it back); -1 = none */
    var mpcEditPad = -1
    var lastMix: File? = null
    private var pendingFile: File? = null
    private lateinit var recMixBtn: Button
    private lateinit var recPartBtn: Button
    private var cur = 0
    // 4.00-pro: the pages we came from (Home is the root): Back goes one page back, not straight to Home
    private val backStack = ArrayList<Int>()
    private var backing = false
    private lateinit var backBtn: Button
    private var syncState = 0   // 0 off, 1 LEAD (the app sends the clock), 2 FOLLOW (the FM-1 is the boss)
    private var syncNote = ""
    private var pendingBytes: ByteArray? = null
    private var importTarget = -1
    /** 3.16: a file chosen from this device goes to whoever asked (an MPC pad). */
    private var importCb: ((File?) -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var screens: List<Screen>
    private lateinit var tabBtns: List<Button>
    private lateinit var playBtn: Button
    private lateinit var takeBtn: Button             // 3.34: TAKE ALL, next to PLAY on the Home page
    private var homeBar: View? = null
    // 4.52: the Home look (design D): the picture behind the page, the bars as glass over it
    private lateinit var homeBg: HomeBgDrawable
    private lateinit var headBox: View
    private lateinit var pageBar: View
    private lateinit var syncBtn: Button
    private lateinit var camBtn: Button
    private lateinit var rearBtn: Button
    val rear = RearCam(this)             // 4.37: the back camera window
    val special = SpecialMode(this)      // 4.20: the special mode (front camera, screen recording, screen effect)
    private lateinit var muteAllBtn: Button
    private lateinit var bpmText: TextView
    private lateinit var bpmBar: SeekBar
    private lateinit var statusText: TextView

    /** 4.17: a short name in the status line when a button is pressed (like a small display on gear), for a moment. */
    private var hintText = ""
    private var hintUntil = 0L
    fun hint(text: String) {
        hintText = "\u25B8 $text"
        hintUntil = android.os.SystemClock.uptimeMillis() + 2500
    }
    private lateinit var statusDot: View
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var homeFab: Button
    private lateinit var recBtn: Button
    private lateinit var segRow: LinearLayout
    private var cueRow: View? = null
    private val navBtns = ArrayList<Button>()
    private val lastInSection = intArrayOf(10, 0, 16, 9, 14)
    private var shownSection = -1
    private var dotColor = 0
    private val cueBtns = ArrayList<Button>()
    private var cueKey = ""
    private var lastPartVersion = -1

    // ---------------- lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        SafeIo.cleanTemps(filesDir)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui = Ui(this)
        store = Store(this)
        engine = Engine()
        engine.laneSetup = lanes
        recorder = Recorder(this)
        midi = MidiLink(this, engine)
        project = Project(this)
        flow = RecordFlow(this)

        Features.init(this)
        buildUi()
        // early access: the invite page over everything (under the splash, so the splash still plays first)
        if (Features.GATE && !Features.unlocked) Features.showGate(this, findViewById(android.R.id.content))
        if (savedInstanceState == null) showSplash()
        try {
            val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
            am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.let { engine.nativeRate = it }
            am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()?.let { engine.burst = it }
            // 3.40 CUE: the engine asks for the outputs when the first source goes into CUE
            engine.cueDevices = { am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS) }
        } catch (ex: Exception) {
        }
        engine.start()
        project.load(blank = true)                              // 4.18: the app opens on a blank page: the sounds are not put in
        SynthSave.load(File(filesDir, "synth.json"), engine.bass, engine.analog)
        BassBank.restore(this)                                  // 3.50
        VocalSave.load(File(filesDir, "vocal.json"), engine.vocal)
        AmbientSave.load(File(filesDir, "ambient.json"), engine.ambient)
        GuitarSave.load(File(filesDir, "guitars.json"), engine.rhythmGtr, engine.riffGtr, engine.drumHeavy)
        // 4.18: the last session's work is kept for RESUME (only when there was work: a blank last session must not
        // replace what RESUME keeps), then the page is blank: no sound, no step, the lanes Empty
        if (project.hadSounds || !LaneClear.isBlank(engine)) ResumeSnap.take(filesDir)
        LaneClear.everything(engine, lanes)
        Fm1SampleLink.loud = getSharedPreferences("fm1", MODE_PRIVATE).getInt("loud", 1).coerceIn(0, 2)
        engine.bank.soundLoader = { name -> store.loadEngine(name) }      // (3.34: the slots' sounds, off the audio thread)
        engine.bank.load(File(filesDir, "parts.json"))
        preloadBank()
        engine.bank.loadClips(filesDir)
        lastPartVersion = engine.bank.version
        installRockKit()
        showTab(TAB_HOME)

        val crash = CrashLog.take(this)
        if (crash != null) showCrash(crash)

        audioBox.start()                               // 3.54: the audio box's switches, as they were left
        hub.start()                                    // plug and play: instruments connect by themselves
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        special.onResume()
        rear.onResume()
        audioBox.onForeground()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onStop() {
        fmMonitor.close()                       // 3.70: the app is out of sight: the FM-1 is told to stop sending its screen
        super.onStop()
    }

    override fun onPause() {
        super.onPause()
        // the screen is hidden: no need to redraw 20 times a second (the audio keeps playing)
        handler.removeCallbacks(ticker)
        special.onPause()
        rear.onPause()
        audioBox.onBackground()                         // 3.54: MERGED IN BURGER: the FM-1 plays by itself again
        saveAll()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        special.onPermission(requestCode, grantResults)
        rear.onPermission(requestCode, grantResults)
        if (requestCode == BleLink.PERM_REQ) {          // 3.55: the Bluetooth button's question
            ble.onPermission(grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
        }
    }

    override fun onDestroy() {
        special.shutdown()
        rear.shutdown()
        ble.stop()
        audioBox.stop()
        hub.stop()
        handler.removeCallbacksAndMessages(null)
        saveAll()
        engine.vocal.stop()
        if (engine.mixRec.recording) engine.mixRec.stop()
        recorder.stop()
        engine.shutdown()
        midi.shutdown()
        super.onDestroy()
    }

    /** Writes the whole session to disk. Each part is saved on its own, so one failure does not lose the rest. */
    private var restored = false               // 3.65: a restore put its files in: nothing of now may be saved over them

    private fun saveAll() {
        if (restored) return
        try { project.save() } catch (e: Exception) { }
        try { SynthSave.save(File(filesDir, "synth.json"), engine.bass, engine.analog) } catch (e: Exception) { }
        try { VocalSave.save(File(filesDir, "vocal.json"), engine.vocal) } catch (e: Exception) { }
        try { AmbientSave.save(File(filesDir, "ambient.json"), engine.ambient) } catch (e: Exception) { }
        try { GuitarSave.save(File(filesDir, "guitars.json"), engine.rhythmGtr, engine.riffGtr, engine.drumHeavy) } catch (e: Exception) { }
        try { engine.bank.save(File(filesDir, "parts.json")) } catch (e: Exception) { }
    }

    /** The intro animation over the app; it removes itself when done (or when tapped). */
    private fun showSplash() {
        try {
            val host = findViewById<FrameLayout>(android.R.id.content)
            // when the intro ends (or is skipped) the jingle stops with it
            val sp = SplashView(this) { engine.previewStop() }
            host.addView(sp, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            sp.start()
            engine.previewPlay(SplashView.jingle())
        } catch (e: Exception) {
        }
    }

    private fun showCrash(report: String) {
        val tv = ui.text(report.take(6000), 11f, Theme.DIM)
        tv.typeface = android.graphics.Typeface.MONOSPACE
        tv.setTextIsSelectable(true)
        tv.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8))
        val sc = android.widget.ScrollView(this)
        sc.addView(tv)
        AlertDialog.Builder(this)
            .setTitle("The app closed by itself last time")
            .setMessage("Your work was saved. If it happens again, copy this report and send it along so it can be fixed.")
            .setView(sc)
            .setPositiveButton("Copy report") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Burger Studio crash", report))
                ui.toast("Report copied")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------------- layout ----------------

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        homeBg = HomeBgDrawable(this)
        root.background = homeBg

        // ---- header: transport, status, cue parts ----
        val head = LinearLayout(this)
        head.orientation = LinearLayout.VERTICAL
        head.setBackgroundColor(Theme.PANEL)
        headBox = head
        head.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6))

        val r1 = ui.row()
        r1.gravity = android.view.Gravity.CENTER_VERTICAL
        // 3.22: a bigger PLAY: green to play, red while playing (a tap again stops)
        playBtn = ui.button("▶") { togglePlay() }
        playBtn.textSize = 30f
        playBtn.setPadding(0, 0, 0, 0)
        ui.styleOutline(playBtn, Theme.NEON, true)
        r1.addView(playBtn, LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)).also { it.marginEnd = ui.dp(10) })
        // 3.34: TAKE ALL (Home page only): everything in use goes to a queue slot Q1..Q6, or a slot comes back
        takeBtn = ui.button("TAKE\nALL") { TakeAllPanel(this).show() }
        takeBtn.textSize = 15f
        takeBtn.typeface = Ui.BOLD
        takeBtn.setPadding(0, 0, 0, 0)
        ui.styleOutline(takeBtn, Theme.ACCENT, false, 12)
        r1.addView(takeBtn, LinearLayout.LayoutParams(ui.dp(84), ui.dp(72)).also { it.marginEnd = ui.dp(10) })

        // tempo block: − [ BPM 120 ] +
        val tempo = ui.row()
        tempo.background = ui.chamfer(Theme.PANEL2, 10, Theme.LINE, 1)
        tempo.setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(2))
        val minus = ui.button("−") { changeBpm(-1) }
        minus.setOnLongClickListener {
            changeBpm(-10)
            true
        }
        minus.background = null
        minus.textSize = 18f
        minus.setPadding(ui.dp(10), 0, ui.dp(10), 0)
        val plus = ui.button("+") { changeBpm(1) }
        plus.setOnLongClickListener {
            changeBpm(10)
            true
        }
        plus.background = null
        plus.textSize = 18f
        plus.setPadding(ui.dp(10), 0, ui.dp(10), 0)
        val bpmBox = ui.col()
        bpmBox.gravity = android.view.Gravity.CENTER
        val bpmLabel = ui.text("BPM", 9f, Theme.DIM, true)
        bpmLabel.letterSpacing = 0.15f
        bpmLabel.gravity = android.view.Gravity.CENTER
        bpmText = ui.text("120", 22f, Theme.NEON, true)
        bpmText.typeface = android.graphics.Typeface.MONOSPACE
        bpmText.gravity = android.view.Gravity.CENTER
        bpmText.setOnClickListener { bpmDialog() }
        bpmBox.addView(bpmLabel)
        bpmBox.addView(bpmText)
        tempo.addView(minus, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(44)))
        tempo.addView(bpmBox, LinearLayout.LayoutParams(ui.dp(64), LinearLayout.LayoutParams.WRAP_CONTENT))
        tempo.addView(plus, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(44)))
        r1.addView(tempo)

        bpmBar = SeekBar(this)
        bpmBar.max = 200
        bpmBar.progress = engine.bpm - 40
        ui.tint(bpmBar)
        bpmBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser && !engine.follow) engine.bpm = p + 40
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        r1.addView(bpmBar, ui.w(1f, 4))
        bpmBar.visibility = View.GONE                    // 3.0: tap the number, or − / + (hold for ±10)
        val statusSlot = LinearLayout(this)              // 3.22: the status line here, in the row's free middle
        r1.addView(statusSlot, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
            it.setMargins(ui.dp(8), 0, ui.dp(8), 0)
        })
        camBtn = ui.button("CAM") { hint("CAM"); special.toggle() }
        special.onChange = { ui.styleButton(camBtn, special.open, Theme.PURPLE) }
        r1.addView(camBtn, ui.w(0f, 3))
        rearBtn = ui.button("BACK") { hint("BACK"); rear.toggle() }
        rear.onChange = { ui.styleButton(rearBtn, rear.open, Theme.PURPLE) }
        r1.addView(rearBtn, ui.w(0f, 3))
        syncBtn = ui.button("SYNC") { toggleSync() }
        r1.addView(syncBtn, ui.w(0f, 3))
        muteAllBtn = ui.button("MUTE ALL") { muteAll() }
        r1.addView(muteAllBtn, ui.w(0f, 3))
        muteAllBtn.visibility = View.GONE                // 3.0: on the Setup page
        recBtn = ui.button("● REC") { recPressed() }
        recBtn.setOnLongClickListener {
            mixFormatDialog()
            true
        }
        r1.addView(recBtn, ui.w(0f, 3))
        head.addView(r1)

        // status line in a soft pill, the two record buttons next to it
        val r2 = ui.row()
        val statusBox = ui.row()
        statusBox.background = ui.chamfer(Theme.BG, 8, Theme.LINE, 1)
        statusBox.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6))
        statusDot = View(this)
        statusDot.background = ui.bg(Theme.FAINT, 4)
        statusBox.addView(statusDot, LinearLayout.LayoutParams(ui.dp(8), ui.dp(8)).also { it.marginEnd = ui.dp(8) })
        statusText = ui.text("", 12f, Theme.DIM)
        statusText.maxLines = 2
        statusText.ellipsize = android.text.TextUtils.TruncateAt.END
        statusBox.addView(statusText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statusSlot.addView(statusBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
        recPartBtn = ui.button("● REC PART") { toggleRecPart() }
        recMixBtn = ui.button("● REC MIX") { toggleMixRec() }
        recMixBtn.setOnLongClickListener {
            mixFormatDialog()
            true
        }
        r2.addView(recPartBtn, ui.w(0f, 3))
        r2.addView(recMixBtn, ui.w(0f, 3))
        recPartBtn.visibility = View.GONE                // 3.0: one REC button in the first row
        recMixBtn.visibility = View.GONE
        r2.visibility = View.GONE                        // 3.22: its status line went up into the first row
        head.addView(r2, ui.fullWidth(6))

        // the 6 cue parts, on every page
        val r3 = ui.row()
        for (i in 0 until PartBank.N) {
            val b = ui.button("") { cueSlot(i) }
            b.textSize = 12f
            b.maxLines = 1
            b.ellipsize = android.text.TextUtils.TruncateAt.END
            b.setPadding(ui.dp(4), 0, ui.dp(4), 0)
            b.setOnLongClickListener {
                slotDialog(i)
                true
            }
            cueBtns.add(b)
            r3.addView(b, LinearLayout.LayoutParams(0, ui.dp(42), 1f).also {
                it.setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3))
            })
        }
        head.addView(r3, ui.fullWidth(2))
        cueRow = r3                                      // 3.0: the cues show on Home and Song only
        root.addView(head)

        // screens
        val tracks = SamplingScreen(this)      // 3.19: SAMPLING (the old Sampler, Edit and Voice in one page)
        tracksScreen = tracks
        val steps = StepsScreen(this)
        val mixer = MixerScreen(this)
        libraryScreen = LibraryScreen(this)
        editScreen = EditScreen(this)
        val fx = FxScreen(this)
        val pads = PadsScreen(this)
        val synth = SynthScreen(this, 1)          // the Analog synth page
        synthScreen = synth
        bassScreen = SynthScreen(this, 0)         // the Bassline page
        val voice = VoiceScreen(this)
        voiceScreen = voice
        val song = SongScreen(this)
        homeScreen = HomeScreen(this)
        val ambient = AmbientScreen(this)
        guitarScreen = GuitarScreen(this)
        val setup = SetupScreen(this)
        val autoScreen = AutomationScreen(this)
        val mpc = MpcScreen(this)
        screens = listOf(tracks, steps, mixer, libraryScreen, editScreen, fx, pads, synth, voice, song, homeScreen, ambient, guitarScreen, bassScreen, setup, autoScreen, mpc)

        // ---- tab bar: pills, the open page is filled ----
        val tabRow = ui.row()
        tabRow.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
        val names = listOf("Sampling", "Steps", "Mixer", "Maker Bank", "Edit", "FX", "Drum steps", "Analog synth", "Voice", "Song", "Tracks", "New Ambient", "Guitars", "Bassline", "Setup", "Automation", "MPC")
        val btns = ArrayList<Button>()
        names.forEachIndexed { i, n ->
            val b = ui.button(n) { hint(n.uppercase()); showTab(i) }
            // 4.13: the page names (MPC, Drum steps, Bassline ...) bigger and bolder, easy to read
            b.textSize = 17f
            b.typeface = Ui.BOLD
            b.minHeight = ui.dp(46)
            b.minimumHeight = ui.dp(46)
            b.setPadding(ui.dp(18), ui.dp(6), ui.dp(18), ui.dp(6))
            btns.add(b)
            // 3.0: the buttons are put into the bar per section (see showTab)
        }
        tabBtns = btns
        // the editor and the effects now live inside the Sampler page
        btns[TAB_EDIT].visibility = View.GONE
        btns[TAB_FX].visibility = View.GONE
        tabScroll = HorizontalScrollView(this)
        tabScroll.isHorizontalScrollBarEnabled = false
        tabScroll.setBackgroundColor(Theme.BG)
        // 3.79: the 5 sections (Home, Sampler, Instruments, Song, Setup), moved up from the bottom of the screen, sit
        // in the page bar right after the page buttons (Home: Lanes, Mixer). The page buttons are in segRow (changed per
        // section in showTab); the section buttons are made once, here
        val nav = ui.row()
        nav.setPadding(ui.dp(10), ui.dp(4), ui.dp(2), ui.dp(4))
        // 4.00-pro: Back (one page back), first in the bar, hidden on Home
        backBtn = ui.button("‹ Back") { hint("BACK"); goBack() }
        backBtn.textSize = 12f
        backBtn.minHeight = ui.dp(40)
        backBtn.minimumHeight = ui.dp(40)
        backBtn.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6))
        backBtn.visibility = View.GONE
        nav.addView(backBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also {
            it.marginEnd = ui.dp(10)
        })
        for (k in SECTION_NAMES.indices) {
            // 4.09: SAMPLE is bigger and in the Sampler's own color; on Home it slides the sample sheet down
            val b = ui.button(SECTION_NAMES[k]) {
                hint(if (k == 1 && cur == TAB_HOME) "SAMPLE" else SECTION_NAMES[k].removePrefix("\u2302 ").uppercase())
                if (k == 1 && cur == TAB_HOME) homeScreen.toggleSheet() else openSection(k)
            }
            b.textSize = if (k == 1) 15f else 12f
            b.minHeight = ui.dp(if (k == 1) 48 else 40)
            b.minimumHeight = ui.dp(if (k == 1) 48 else 40)
            b.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6))
            navBtns.add(b)
            nav.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(if (k == 1) 48 else 40)).also {
                it.marginEnd = ui.dp(4)
            })
        }
        val barItems = ui.row()
        barItems.gravity = android.view.Gravity.CENTER_VERTICAL
        barItems.addView(tabRow)
        barItems.addView(nav)
        tabScroll.addView(barItems)
        segRow = tabRow
        // 3.23: the page bar's row also holds Home's own line (its name, the version, a short hint, Reset lanes)
        val barRow = ui.row()
        barRow.gravity = android.view.Gravity.CENTER_VERTICAL
        barRow.setBackgroundColor(Theme.BG)
        pageBar = barRow
        barRow.addView(tabScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val hx = ui.row()
        hx.gravity = android.view.Gravity.CENTER_VERTICAL
        hx.setPadding(0, 0, ui.dp(8), 0)
        val hxText = ui.col()
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (ex: Exception) { "" }
        val hxTitle = ui.text("Home  ·  Burger Studio v$ver", 12f, Theme.TEXT, true)
        hxTitle.maxLines = 1
        hxTitle.ellipsize = android.text.TextUtils.TruncateAt.END
        val hxHint = ui.text("Number: instrument · Icon: its page · Cell: step · Hold cell: note · Hold track: hear · M: mute", 10f, Theme.DIM)
        hxHint.maxLines = 1
        hxHint.ellipsize = android.text.TextUtils.TruncateAt.END
        hxText.addView(hxTitle)
        hxText.addView(hxHint)
        hx.addView(hxText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // 4.40: BANK: the Maker Bank, straight from Home
        hx.addView(ui.button("BANK") { hint("BANK"); showTab(TAB_LIBRARY) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        // 3.70: the FM-1's own screen, full size, over the USB cable (STACK 4.19-beta or newer)
        hx.addView(ui.button("FM MONITOR") { hint("FM MONITOR"); fmMonitor.open() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        // 3.56: the FM-1's whole song (STACK) onto lanes 1 to 8
        hx.addView(ui.button("VACUUM FM-1") { hint("VACUUM FM-1"); Vacuum(this).start() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        hx.addView(ui.button("Reset tracks") {
            hint("RESET TRACKS")
            lanes.reset()
            homeScreen.refresh()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        // 3.83: C ALL: every lane's steps off (asks first)
        hx.addView(ui.button("C all") { hint("C ALL"); homeScreen.confirmClearAll() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        // 4.15: NEW (a blank page, without leaving the app) and RESUME (the work from before NEW comes back)
        hx.addView(ui.button("NEW") { hint("NEW"); newPage() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        hx.addView(ui.button("RESUME") { hint("RESUME"); resumePage() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        // 4.01: everything on Home into Q2 of the song (asks first)
        hx.addView(ui.button("COPY \u2192 Q2") { hint("COPY \u2192 Q2"); homeScreen.confirmCopyToQ2() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)).also { it.marginStart = ui.dp(8) })
        // 4.52: Home's own bar wears Orbitron (these buttons show on Home only)
        hxTitle.typeface = HomeLook.orbitron(this, true)
        hxHint.typeface = HomeLook.mono(this)
        for (k in 0 until hx.childCount) {
            val v = hx.getChildAt(k)
            if (v is Button) { v.typeface = HomeLook.orbitron(this, false); v.textSize = 10.5f }
        }
        takeBtn.typeface = HomeLook.orbitron(this, true)
        barRow.addView(hx, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f))
        homeBar = hx
        root.addView(barRow)
        val line = View(this)
        line.setBackgroundColor(Theme.LINE)
        root.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(1)))

        val content = FrameLayout(this)
        for (s in screens) content.addView(s.root)

        // a floating Home button on every page except Home itself
        homeFab = ui.button("⌂  Home") { hint("HOME"); showTab(TAB_HOME) }
        homeFab.textSize = 14f
        homeFab.typeface = Ui.BOLD
        homeFab.setPadding(ui.dp(18), 0, ui.dp(20), 0)
        ui.styleButton(homeFab, true, Theme.ACCENT, 24)
        homeFab.elevation = ui.dp(8).toFloat()
        val fl = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, ui.dp(48))
        fl.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
        fl.setMargins(0, 0, ui.dp(16), ui.dp(16))
        content.addView(homeFab, fl)

        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        homeFab.visibility = View.GONE                   // 3.0: the section buttons have Home

        setContentView(root)
        keepClearOfSystemBars(root)
    }

    /**
     * 3.67: from Android 15 an app that targets it (Google Play asks for Android 16) draws under the status bar, the
     * navigation bar and the camera cut-out. The app's frame keeps out of them (and of the keyboard, which no longer
     * resizes the window there), as before.
     */
    private fun keepClearOfSystemBars(v: View) {
        if (android.os.Build.VERSION.SDK_INT < 35) return
        v.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        v.requestApplyInsets()
    }

    /** Bottom bar: open a section on the page used last in it. */
    /** 4.09: SAMPLE shows solid while its sheet is open */
    fun refreshSampleButton() {
        if (!::homeScreen.isInitialized || navBtns.size < 2) return
        val c = Inst.color(Inst.SAMPLE)
        if (homeScreen.sheet.isOpen) ui.styleButton(navBtns[1], true, c, 10)
        else if (homeBg.pic == 1 || homeBg.pic == 2) styleSampleHome()
        else ui.styleOutline(navBtns[1], c, false, 10)
    }

    /** 4.56: which picture a page wears: 1 Home, 2 SAMPLE pages, 3 Instruments, 4 Mixer, 5 Song, 6 Setup; 0 = flat dark (pages without a section picture) */
    private fun lookFor(i: Int, sec: Int): Int = when {
        i == TAB_HOME -> 1
        i == TAB_MIXER -> 4
        sec == 1 -> 2
        sec == 2 -> 3
        sec == 3 -> 5
        sec == 4 -> 6
        else -> 0
    }

    private val skinned = HashSet<Int>()

    /** 4.52: the picture shows behind the page and the bars are glass over it; the other pages are flat dark as before. */
    private fun applyHomeLook(pic: Int, i: Int) {
        if (!::homeBg.isInitialized) return
        val look = pic != 0
        homeBg.pic = pic
        headBox.setBackgroundColor(if (look) HomeLook.BAR else Theme.PANEL)
        pageBar.setBackgroundColor(if (look) HomeLook.BAR else Theme.BG)
        tabScroll.setBackgroundColor(if (look) android.graphics.Color.TRANSPARENT else Theme.BG)
        // 4.55: the pages of the Instruments and SAMPLE sections wear glass panels and the fonts, once each (the SAMPLE page itself did it when it was built)
        if (pic >= 2 && i != TAB_TRACKS && i != TAB_MPC && skinned.add(i)) HomeLook.skin(this, screens[i].root)
        if (::homeScreen.isInitialized) {
            if (pic == 1 || pic == 2) styleSampleHome()
            else navBtns[1].typeface = Ui.MEDIUM
            when (pic) {
                3 -> styleNavGlow(2, "#FFB02E", "#FF6A2E", "#05020F")
                4 -> styleNavGlow(0, "#7DF9FF", "#9B5CFF", "#05020F")
                5 -> styleNavGlow(3, "#39FFA0", "#3BE8D0", "#05020F")
                6 -> styleNavGlow(4, "#7DF9FF", "#5BA8FF", "#05020F")
            }
        }
    }

    /** 4.55: the open section's button as a glowing gradient (design D) */
    private fun styleNavGlow(k: Int, c1: String, c2: String, text: String) {
        if (navBtns.size <= k) return
        val g = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(android.graphics.Color.parseColor(c1), android.graphics.Color.parseColor(c2)))
        g.cornerRadius = ui.dp(12).toFloat()
        val b = navBtns[k]
        b.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Theme.alpha(android.graphics.Color.WHITE, 60)), g, null)
        b.setTextColor(android.graphics.Color.parseColor(text))
        b.typeface = HomeLook.orbitron(this, true)
    }

    /** 4.52: SAMPLE on Home: the big pink-to-violet button of design D (white Orbitron). */
    private fun styleSampleHome() {
        if (navBtns.size < 2 || homeScreen.sheet.isOpen) return
        val g = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(android.graphics.Color.parseColor("#FF2BD6"), android.graphics.Color.parseColor("#A855F7")))
        g.cornerRadius = ui.dp(14).toFloat()
        val b = navBtns[1]
        b.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Theme.alpha(android.graphics.Color.WHITE, 60)), g, null)
        b.setTextColor(android.graphics.Color.WHITE)
        b.typeface = HomeLook.orbitron(this, true)
    }

    fun openSection(k: Int) {
        showTab(lastInSection[k])
    }

    private fun sectionOf(i: Int): Int {
        for (k in SECTIONS.indices) if (i in SECTIONS[k]) return k
        return 0
    }

    /** The phone's back button: from any page go back to Home first, from Home leave the app. */
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (fmMonitor.isOpen) {                 // 3.70: the FM-1's screen is up: Back closes it, Home is under it
            fmMonitor.back()                    // 3.84: a screen shown full size goes back among the others first
            return
        }
        if (cur != TAB_HOME) goBack() else super.onBackPressed()
    }

    /** 4.00-pro: one page back (the page we came from); with nothing to go back to, Home. */
    fun goBack() {
        if (cur == TAB_HOME) return
        var prev = backStack.removeLastOrNull() ?: TAB_HOME
        while (prev == cur && backStack.isNotEmpty()) prev = backStack.removeAt(backStack.size - 1)
        backing = true
        try { showTab(prev) } finally { backing = false }
    }

    fun showTab(i0: Int) {
        // Edit and FX are sections of the Sampler page now
        val i = if (i0 == TAB_EDIT || i0 == TAB_FX) TAB_TRACKS else i0
        if (i == TAB_AUTO && !Features.gate(this, Features.AUTOMATION)) return
        if (i == TAB_HOME) backStack.clear()
        else if (i != cur && !backing) {
            if (backStack.lastOrNull() != cur) backStack.add(cur)
            if (backStack.size > 30) backStack.removeAt(0)
        }
        cur = i
        if (i != TAB_TRACKS && i != TAB_MPC) mpcEditPad = -1
        if (::backBtn.isInitialized) backBtn.visibility = if (i == TAB_HOME) View.GONE else View.VISIBLE
        // 3.0: the section, its page bar and the bottom bar
        val sec = sectionOf(i)
        lastInSection[sec] = i
        if (sec != shownSection) {
            shownSection = sec
            segRow.removeAllViews()
            for (idx in SECTIONS[sec]) segRow.addView(tabBtns[idx], ui.w(0f, 3))
            // 3.41: the SAMPLING page's track numbers sit in the bar, after Maker Bank
            if (TAB_TRACKS in SECTIONS[sec]) {
                (tracksScreen.trackBar.parent as? android.view.ViewGroup)?.removeView(tracksScreen.trackBar)
                segRow.addView(tracksScreen.trackBar, ui.w(0f, 0))
            }
            segRow.visibility = if (SECTIONS[sec].size > 1) View.VISIBLE else View.GONE   // (3.79: the section buttons stay)
        }
        for (k in navBtns.indices) {
            if (k == 1) ui.styleOutline(navBtns[k], Inst.color(Inst.SAMPLE), false, 10)   // 4.09: SAMPLE keeps its own color
            else if (k == sec) ui.styleButton(navBtns[k], true, Theme.ACCENT, 14)
            else {
                navBtns[k].background = ui.touchBg(ui.bg(Theme.PANEL, 14), 14)
                navBtns[k].setTextColor(Theme.DIM)
            }
        }
        cueRow?.visibility = if (sec == 3) View.VISIBLE else View.GONE      // (3.39: not on Home any more: Song page only)
        homeFab.visibility = if (i == TAB_HOME) View.GONE else View.VISIBLE
        tracksScreen.trackBar.visibility = if (i == TAB_TRACKS) View.VISIBLE else View.GONE
        homeBar?.visibility = if (i == TAB_HOME) View.VISIBLE else View.GONE   // (3.23: Home's line in the bar)
        applyHomeLook(lookFor(i, sec), i)
        takeBtn.visibility = if (i == TAB_HOME) View.VISIBLE else View.GONE
        screens.forEachIndexed { idx, s -> s.root.visibility = if (idx == i) View.VISIBLE else View.GONE }
        paintTabs()
        special.raise()
        rear.raise()                                  // 4.30: the camera window stays on top on every page
        // keep the open tab visible in the scrolling tab bar
        val b = tabBtns[i]
        tabScroll.post {
            val x = b.left - (tabScroll.width - b.width) / 2
            tabScroll.smoothScrollTo(x.coerceAtLeast(0), 0)
        }
        try {
            screens[i].onShow()
        } catch (e: Exception) {
            ui.toast("This page had a problem: ${e.message}")
        }
    }

    /** The Synth page tells us when it switches between bassline and analog synth. */
    fun onSynthModeChanged() {
        if (::tabBtns.isInitialized) paintTabs()
    }

    private fun paintTabs() {
        tabBtns.forEachIndexed { idx, b -> styleTab(b, idx == cur) }
    }

    /** 4.07: an instrument's page wears that instrument's color (same as its lane on Home); the other tabs stay orange. */
    private fun tabColor(idx: Int): Int = when (idx) {
        TAB_PADS -> Inst.color(Inst.DRUM)
        TAB_BASS -> Inst.color(Inst.BASS)
        TAB_SYNTH -> Inst.color(Inst.SYNTH)
        TAB_VOICE -> Inst.color(Inst.VOICE)
        TAB_SONG -> Inst.color(Inst.SONG)
        TAB_AMBIENT -> Inst.color(Inst.AMBIENT)
        TAB_GUITAR -> Inst.color(Inst.RHYTHM)
        else -> Theme.ACCENT
    }

    private fun styleTab(b: Button, active: Boolean) {
        val idx = tabBtns.indexOf(b)
        val col = tabColor(idx)
        if (active) {
            ui.styleButton(b, true, col, 18)
        } else {
            b.background = ui.touchBg(ui.bg(Theme.BG, 18), 18)
            // an instrument tab shows its color even when it is not open
            b.setTextColor(if (col != Theme.ACCENT) col else Theme.TEXT)      // 4.13: full color, not dimmed
        }
    }

    /** Tap on the BPM number: type a tempo. */
    private fun bpmDialog() {
        if (engine.follow) {
            ui.toast("The tempo comes from the MIDI device while in FOLLOW sync")
            return
        }
        val ed = android.widget.EditText(this)
        ed.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        ed.setText(engine.bpm.toString())
        ed.setSelectAllOnFocus(true)
        val box = FrameLayout(this)
        box.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0)
        box.addView(ed)
        AlertDialog.Builder(this)
            .setTitle("Tempo (40 - 240 BPM)")
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val v = ed.text.toString().trim().toIntOrNull()
                if (v == null) {
                    ui.toast("Type a number")
                } else {
                    engine.bpm = v
                    bpmBar.progress = engine.bpm - 40
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Opens the Guitars page on the rhythm (0) or the riff (1) guitar. */
    fun openGuitar(mode: Int) {
        guitarScreen.showMode(mode)
        showTab(TAB_GUITAR)
    }

    /** First start: put the Rock Heavy kit into the Maker Bank (3.19: the MPC pads start empty: you choose). */
    private fun installRockKit() {
        Thread {
            val ok = try {
                RockKit.install(this, store)
                true
            } catch (ex: Exception) {
                false
            }
            try {
                FmBank.install(this, store)
            } catch (ex: Exception) {
            }
            runOnUiThread {
                if (ok && !isFinishing) {
                    libraryScreen.refresh()
                }
            }
        }.start()
        // the Maker Bank's 112 sounds on their own thread, behind everything else (they made the audio stutter):
        // lowest priority, waits while music plays, and tells how far it is
        Thread {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST)
            } catch (ex: Exception) {
            }
            val made = try {
                MakerBank.install(
                    this, store,
                    busy = { engine.playing || Live.busy() },      // (also while pads or keys are played by hand)
                    progress = { done, total ->
                        if (done == 0 || (done % 25 == 0 && done < total)) {
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    ui.toast(
                                        if (done == 0) "Preparing the Maker Bank's sounds…"
                                        else "Preparing sounds $done/$total"
                                    )
                                }
                            }
                        }
                    },
                    cancel = { isDestroyed }
                )
            } catch (ex: Exception) {
                -1
            }
            runOnUiThread {
                if (made > 0 && !isFinishing && !isDestroyed) {
                    libraryScreen.refresh()
                    ui.toast("Maker Bank: $made new sounds (synths, drum kits, piano, flute, sax)")
                }
            }
            val bass = try {                                       // 4.39: the Bass Pack, once
                MakerBank.installBass(this, store, busy = { engine.playing || Live.busy() }, cancel = { isDestroyed })
            } catch (ex: Exception) {
                -1
            }
            runOnUiThread {
                if (bass > 0 && !isFinishing && !isDestroyed) {
                    libraryScreen.refresh()
                    ui.toast("Maker Bank: Bass Pack $bass sounds")
                }
            }
        }.start()
    }

    /** Opens the Synth page on the bassline (0) or the analog synth (1). */
    fun openSynth(mode: Int) {
        showTab(if (mode == 0) TAB_BASS else TAB_SYNTH)
    }

    /** 4.15 NEW: the work is kept for RESUME, then the page is blank. Asks first. */
    fun newPage() {
        android.app.AlertDialog.Builder(this)
            .setTitle("New page?")
            .setMessage("Every track empty: steps off, sounds out. RESUME brings this work back. The library and Q1–Q6 are not touched.")
            .setPositiveButton("New") { _, _ ->
                if (!LaneClear.isBlank(engine)) {
                    saveAll()
                    ResumeSnap.take(filesDir)          // (a page that is blank already must not replace what RESUME keeps)
                }
                engine.stop()
                engine.previewStop()
                LaneClear.everything(engine, lanes)
                saveAll()
                homeScreen.refresh()
                refreshCurrent()
                ui.toast("New page. RESUME brings the last work back.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** 4.15 RESUME: the work kept by NEW is on the page again (what is there now is kept in its place, so RESUME again swaps back). */
    fun resumePage() {
        if (!ResumeSnap.has(filesDir)) { ui.toast("Nothing to resume yet. NEW keeps the work first."); return }
        val blank = LaneClear.isBlank(engine)
        android.app.AlertDialog.Builder(this)
            .setTitle("Resume?")
            .setMessage(if (blank) "The work from before NEW comes back on the page."
                else "The work from before NEW comes back. What is on the page now is kept: RESUME again brings it back.")
            .setPositiveButton("Resume") { _, _ ->
                val kept = ResumeSnap.read(filesDir)
                if (!blank) { saveAll(); ResumeSnap.take(filesDir) }
                engine.stop()
                engine.previewStop()
                ResumeSnap.write(filesDir, kept)
                LaneClear.everything(engine, lanes)
                project.load(true)                      // (4.16: the edits are baked into a new bank sound)
                SynthSave.load(File(filesDir, "synth.json"), engine.bass, engine.analog)
                AmbientSave.load(File(filesDir, "ambient.json"), engine.ambient)
                GuitarSave.load(File(filesDir, "guitars.json"), engine.rhythmGtr, engine.riffGtr, engine.drumHeavy)
                saveAll()
                homeScreen.refresh()
                refreshCurrent()
                ui.toast("Resumed")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun refreshCurrent() {
        try {
            screens[cur].onShow()
        } catch (e: Exception) {
        }
    }

    fun selectTrack(i: Int) {
        sel = i
        refreshCurrent()
    }

    // ---------------- header actions ----------------

    private fun togglePlay() {
        // 3.22: a tap again always stops (a part playing alone too; the cue buttons go to the full mix)
        if (engine.playing) engine.stop() else engine.play()
    }

    /**
     * Cue slot k (1-6 at the top): an on / off switch of its own for the recording of the part in that slot.
     * Lit = on. Several can be on together; each one starts and stops at the next bar.
     * (Switching the patterns to another part is on the Song page.)
     */
    fun cueSlot(k: Int) {
        val b = engine.bank
        val i = b.slot[k].coerceIn(0, PartBank.N - 1)
        if (!b.toggleLayer(i)) {
            ui.toast("${PartNames.NAMES[i]} has no recording yet. Record one with ● REC PART and send it to ${PartNames.NAMES[i]}.")
            return
        }
        cueKey = ""
        if (b.layerOn[i] && !engine.playing) ui.toast("Cue ${k + 1} on: ${PartNames.NAMES[i]} plays when you press ▶")
    }

    /** Long press on a cue slot: choose which part goes into it. */
    fun slotDialog(k: Int) {
        val b = engine.bank
        val items = Array(PartBank.N) {
            val p = b.parts[it]
            PartNames.NAMES[it] + when {
                p.hasClip() -> "  (recorded, ${p.clipBars} bars)"
                p.used -> ""
                else -> "  (empty)"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Cue ${k + 1}: which part?")
            .setItems(items) { _, which ->
                b.slot[k] = which
                cueKey = ""
            }
            .show()
    }

    // ---------------- live recording of a part ----------------

    private fun toggleRecPart() {
        val b = engine.bank
        when (b.recState) {
            0 -> {
                b.recArm()
                if (!engine.playing) {
                    engine.play()
                    ui.toast("Recording a part. It starts now at bar 1. Play your idea, then press ■ REC PART.")
                } else {
                    ui.toast("Recording starts at the next bar 1.")
                }
            }
            1 -> {
                b.recStop()
                ui.toast("Recording cancelled")
            }
            2 -> {
                if (!b.recStopWanted) {
                    b.recStop()
                    ui.toast("The recording stops at the end of this bar")
                }
            }
        }
    }

    private fun recPartDone() {
        val b = engine.bank
        val got = b.collectRec() ?: return
        val data = got.first
        val bars = got.second
        val items = Array(PartBank.N + 1) {
            if (it < PartBank.N) {
                val p = b.parts[it]
                PartNames.NAMES[it] + (if (p.hasClip()) "  (replaces its ${p.clipBars} bar recording)" else "")
            } else {
                "Throw it away"
            }
        }
        val d = AlertDialog.Builder(this)
            .setTitle("Recording ready: $bars bar" + (if (bars > 1) "s" else "") + ". Send it to which part?")
            .setItems(items) { _, which ->
                if (which < PartBank.N) {
                    b.setClip(filesDir, which, data, bars)
                    b.version++
                    ui.toast("Sent to ${PartNames.NAMES[which]}. Tap its cue at the top to play it, tap again to stop.")
                }
            }
            .setCancelable(false)
            .create()
        d.show()
    }

    /** Play the song list from the top, or stop it. */
    fun playSong() {
        val b = engine.bank
        if (engine.playing && b.songOn) {
            engine.stop()
            return
        }
        if (b.songLen == 0) {
            ui.toast("The song is empty. Add some parts on the Song page first.")
            return
        }
        if (engine.follow) {
            b.songOn = true
            ui.toast("Song mode on. In FOLLOW sync, press play on the MIDI device to start the song.")
            return
        }
        b.songOn = true
        if (engine.playing) engine.stop()
        engine.play()
    }

    private fun paintCues() {
        val b = engine.bank
        val blink = (System.currentTimeMillis() / 250L) % 2L == 0L
        val key = "${b.layerOn.joinToString()}|${b.layerVersion}|$blink|${(0 until PartBank.N).map { b.layerPending(it) }}|" +
            "${b.slot.joinToString()}|${b.version}|${b.parts.map { it.hasClip() }}"
        if (key == cueKey) return
        cueKey = key
        for (k in cueBtns.indices) {
            val btn = cueBtns[k]
            val i = b.slot[k].coerceIn(0, PartBank.N - 1)
            val col = SongScreen.PARTCOL[i]
            val has = b.parts[i].hasClip()
            btn.text = "${k + 1} " + PartNames.SHORT[i] + (if (has) " ●" else "")
            val on = b.layerOn[i]
            // waiting for the next bar: blink between on and off
            val lit = if (b.layerPending(i) && engine.playing) blink else on
            if (lit) {
                btn.background = ui.touchBg(ui.bg(col, 12), 12)
                btn.setTextColor(Theme.onColor(col))
            } else {
                btn.background = ui.touchBg(ui.bg(Theme.alpha(col, 28), 12, Theme.alpha(col, if (has) 150 else 60), 1), 12)
                btn.setTextColor(if (has) Theme.TEXT else Theme.FAINT)
            }
        }
    }

    private fun changeBpm(d: Int) {
        if (engine.follow) return
        engine.bpm = engine.bpm + d
        bpmBar.progress = engine.bpm - 40
    }

    /** The one REC button: stops what is recording, otherwise asks what to record. */
    private fun recPressed() {
        val b = engine.bank
        when {
            engine.mixRec.recording -> toggleMixRec()
            b.recState == 1 || b.recState == 2 -> toggleRecPart()
            else -> AlertDialog.Builder(this)
                .setTitle("Record")
                .setItems(arrayOf(
                    "The whole mix (${MixRecorder.label(engine.mixRec.bits)}, no time limit)" + (if (engine.stemsOn) " + stems" else ""),
                    "A part, from bar 1 (send it to a cue)",
                    "Stems with the mix: " + (if (engine.stemsOn) "ON (tap to turn off)" else "off (tap to turn on)"),
                    "Mix format…",
                    "Last mix…",
                    "Export MIDI (patterns / song)…"
                )) { _, w ->
                    when (w) {
                        0 -> toggleMixRec()
                        1 -> toggleRecPart()
                        2 -> toggleStems()
                        3 -> mixFormatDialog()
                        4 -> mixDialog()
                        else -> exportMidiDialog()
                    }
                }
                .show()
        }
    }

    fun openSyncMenu() = toggleSync()

    fun muteAllTracks() = muteAll()

    // ---------------- Send to FM-1 (Burger Studio firmware: user sample slots over USB) ----------------

    private val fm1Link by lazy { Fm1SampleLink(midi) }
    val hub by lazy { DeviceHub(this) }
    /** 3.54: the audio box (MASTER CLOCK and SOUND switches for the FM-1). */
    val audioBox by lazy { AudioBox(this) }
    val usbAudio by lazy { UsbAudio(this) }          // 4.50: the FM-1s' USB audio, straight from the kernel (as STACK Module)
    /** 3.55: the FM-1 over Bluetooth MIDI (the CONNECT button of the audio box and of Setup). */
    val ble by lazy { BleLink(this) }

    /** The sample-slot protocol (DeviceHub asks a new device with it). */
    fun sampleLink(): Fm1SampleLink = fm1Link

    /** Tempo sync with the connected devices: DeviceHub.SYNC_OFF / SYNC_LEAD / SYNC_FOLLOW. */
    fun setSyncMode(m: Int) {
        if (m == DeviceHub.SYNC_OFF) syncOff() else applySync(m)
    }

    /** Puts a sample (44.1 kHz mono) into USR1..USR3 of the FM-1 running the Burger Studio firmware. */
    fun sendToFm1(name: String, data: FloatArray) {
        if (data.isEmpty()) {
            ui.toast("The sample is empty")
            return
        }
        if (!midi.connected) {
            AlertDialog.Builder(this)
                .setTitle("Send to a device")
                .setMessage("Plug in the device (USB): it connects by itself.")
                .setPositiveButton("MIDI sync…") { _, _ -> openSyncMenu() }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        ui.toast("Asking ${hub.slotDevice ?: midi.deviceName}…")
        Thread {
            val slots = try { fm1Link.info() } catch (ex: Exception) { null }
            runOnUiThread {
                if (slots == null) {
                    AlertDialog.Builder(this)
                        .setTitle("Send to a device")
                        .setMessage("No connected device takes samples into slots of its own. This works with devices whose firmware " +
                            "speaks the sample-slot protocol (for the M-VAVE FM-1: the Burger Studio firmware, Setup > Devices).")
                        .setPositiveButton("OK", null)
                        .show()
                    return@runOnUiThread
                }
                val secs = data.size / Cfg.SR.toDouble()
                val lp = getSharedPreferences("fm1", MODE_PRIVATE)
                Fm1SampleLink.loud = lp.getInt("loud", 1).coerceIn(0, 2)
                var q = lp.getInt("quality", 0).coerceIn(0, 2)
                var spanSel = 0                                   // 0 = as long as it needs, else 1..3 slots
                val join = fm1Link.joinOk
                val lbox = ui.col()
                lbox.setPadding(ui.dp(20), ui.dp(6), ui.dp(20), 0)
                val info = ui.text("", 13f, Theme.TEXT)
                val slotBtns = ArrayList<android.widget.Button>()
                fun spanOf(slot: Int): Int {
                    val need = Fm1SampleLink.spanFor(secs, q, slot).let { if (it == 0) Fm1SampleLink.SLOTS - slot else it }
                    val sp = if (spanSel == 0) need else spanSel
                    return if (join) sp.coerceIn(1, Fm1SampleLink.SLOTS - slot) else 1
                }
                fun refresh() {
                    val sp0 = spanOf(0)
                    val cap = Fm1SampleLink.capSeconds(q, sp0)
                    info.text = String.format(Locale.US, "%.1f s · %s · %d slot%s hold %.1f s%s", secs, Fm1SampleLink.QUALITY_NAMES[q],
                        sp0, if (sp0 > 1) "s" else "", cap, if (secs > cap) String.format(Locale.US, " (cut to %.1f s)", cap) else " ✓")
                    for ((k, b) in slotBtns.withIndex()) {
                        val sp = spanOf(k)
                        val okLen = Fm1SampleLink.capSeconds(q, sp) >= secs
                        b.text = (if (sp > 1) "USR${k + 1}-${k + sp}" else "USR${k + 1}") + "   " + (slots.getOrNull(k)?.substringAfter(": ") ?: "") +
                            if (okLen) "" else "  (cut)"
                    }
                }
                fun chooser(label: String, names: Array<String>, sel: Int, act: (Int) -> Unit) {
                    lbox.addView(ui.text(label, 13f, Theme.DIM), ui.fullWidth(6))
                    val row = ui.row()
                    val bs = ArrayList<android.widget.Button>()
                    for ((k, n) in names.withIndex()) {
                        val b = ui.button(n) {
                            act(k)
                            for (j in bs.indices) ui.styleButton(bs[j], j == k)
                            refresh()
                        }
                        bs.add(b)
                        row.addView(b, ui.w(1f, 3))
                    }
                    for (j in bs.indices) ui.styleButton(bs[j], j == sel)
                    lbox.addView(row, ui.fullWidth(2))
                }
                chooser("Quality (length per slot: HI ${String.format(Locale.US, "%.0f", Fm1SampleLink.capSeconds(0, 1))} s, " +
                    "LONG ${String.format(Locale.US, "%.0f", Fm1SampleLink.capSeconds(1, 1))} s, LO-FI ${String.format(Locale.US, "%.0f", Fm1SampleLink.capSeconds(2, 1))} s)",
                    Fm1SampleLink.QUALITY_NAMES, q) { q = it; lp.edit().putInt("quality", it).apply() }
                if (join) chooser("Slots", arrayOf("As it needs", "1", "2", "3"), 0) { spanSel = it }
                else lbox.addView(ui.text("Joining slots for longer sounds needs the Burger Studio firmware bs10.", 12f, Theme.DIM), ui.fullWidth(6))
                chooser("Loudness", Fm1SampleLink.LOUD_NAMES, Fm1SampleLink.loud) { Fm1SampleLink.loud = it; lp.edit().putInt("loud", it).apply() }
                lbox.addView(info, ui.fullWidth(10))
                lbox.addView(ui.text("Then tap where it goes:", 13f, Theme.DIM), ui.fullWidth(8))
                var dlg: AlertDialog? = null
                for (k in 0 until Fm1SampleLink.SLOTS) {
                    val b = ui.button("USR${k + 1}") {
                        dlg?.dismiss()
                        uploadToFm1(k, name, data, q, spanOf(k))
                    }
                    b.isAllCaps = false
                    b.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                    b.setPadding(ui.dp(14), 0, ui.dp(10), 0)
                    slotBtns.add(b)
                    lbox.addView(b, ui.fullWidth(4))
                }
                refresh()
                // 3.60: an old sample (one of the old firmware's, say) can be taken out of a slot
                lbox.addView(ui.button("Erase a slot…") {
                    dlg?.dismiss()
                    eraseFm1Slots { sendToFm1(name, data) }        // 3.61: then back here, the slots asked for again
                }, ui.fullWidth(12))
                dlg = AlertDialog.Builder(this)
                    .setTitle("Send $name to ${hub.slotDevice ?: "the device"}")
                    .setView(android.widget.ScrollView(this).also { it.addView(lbox) })
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }.start()
    }

    /**
     * 3.60: ERASE a slot of the FM-1 (USR1..USR3; STACK's MY 1..3): the slots as the FM-1 lists them (INFO), an Erase
     * button by each one with a sample, a confirmation naming the slot and its sample, then the list again.
     * 3.61: [then] runs when the list is closed (the Send dialog opens again).
     */
    fun eraseFm1Slots(then: (() -> Unit)? = null) {
        if (!midi.connected) {
            AlertDialog.Builder(this)
                .setTitle("Erase a slot")
                .setMessage("Plug in the FM-1 (USB): it connects by itself.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        if (fm1Link.busy) {
            ui.toast("The FM-1 is busy with a transfer. Wait for it to end, then erase.")
            then?.invoke()
            return
        }
        ui.toast("Asking ${hub.slotDevice ?: midi.deviceName}…")
        Thread {
            val slots = try { fm1Link.info() } catch (ex: Exception) { null }
            if (slots != null && fm1Link.firmware == null) fm1Link.hello()   // 3.61: (which firmware: what ERASE does there)
            val names = fm1Link.slotNames
            val owner = fm1Link.slotOwner
            runOnUiThread {
                if (slots == null || slots.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("Erase a slot")
                        .setMessage("The FM-1 does not answer. Is it running STACK or the Burger Studio firmware, connected with the USB cable?")
                        .setPositiveButton("OK") { _, _ -> then?.invoke() }
                        .setOnCancelListener { then?.invoke() }
                        .show()
                    return@runOnUiThread
                }
                val box = ui.col()
                box.setPadding(ui.dp(20), ui.dp(6), ui.dp(20), 0)
                box.addView(ui.text("What the slots of ${hub.slotDevice ?: "the FM-1"} hold (on STACK: MY 1, MY 2, MY 3):", 13f, Theme.DIM), ui.fullWidth(6))
                if (names.none { it != null })                    // 3.61
                    box.addView(ui.text("Nothing to erase: all slots are empty.", 14f, Theme.TEXT), ui.fullWidth(6))
                var dlg: AlertDialog? = null
                for (k in 0 until Fm1SampleLink.SLOTS) {
                    val row = ui.row()
                    row.gravity = android.view.Gravity.CENTER_VERTICAL
                    row.addView(ui.text(slots.getOrNull(k) ?: "USR${k + 1}: ?", 14f, Theme.TEXT),
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    val nm = names.getOrNull(k)
                    if (nm != null) {                             // (a slot that is part of another's sample: erase that one)
                        val joined = (k + 1 until Fm1SampleLink.SLOTS).filter { owner.getOrNull(it) == k }
                        row.addView(ui.button("Erase") {
                            dlg?.dismiss()
                            confirmEraseFm1(k, nm, joined, then)
                        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40)))
                    }
                    box.addView(row, ui.fullWidth(6))
                }
                dlg = AlertDialog.Builder(this)
                    .setTitle("Erase a slot")
                    .setView(android.widget.ScrollView(this).also { it.addView(box) })
                    .setNegativeButton("Close") { _, _ -> then?.invoke() }
                    .setOnCancelListener { then?.invoke() }
                    .show()
            }
        }.start()
    }

    private fun confirmEraseFm1(slot: Int, name: String, joined: List<Int>, then: (() -> Unit)?) {
        // 3.61: the Burger Studio firmware stops the FM-1's song for an ERASE (STACK plays on)
        val stops = when (fm1Link.firmware) {
            "STACK" -> ""
            "BURGER" -> "\n\nThe FM-1's song stops while it erases (the Burger Studio firmware)."
            else -> "\n\nThe FM-1 may stop playing while it erases."
        }
        val msg = "Erase USR${slot + 1} \"$name\" on the FM-1? This cannot be undone." +
            (if (joined.isEmpty()) "" else "\n\nThe sample runs on over " + joined.joinToString(" and ") { "USR${it + 1}" } + ": those are freed too.") +
            stops
        AlertDialog.Builder(this)
            .setTitle("Erase USR${slot + 1}?")
            .setMessage(msg)
            .setPositiveButton("Erase") { _, _ -> eraseFm1(slot, name, then) }
            .setNegativeButton("Cancel") { _, _ -> eraseFm1Slots(then) }
            .setOnCancelListener { eraseFm1Slots(then) }
            .show()
    }

    private fun eraseFm1(slot: Int, name: String, then: (() -> Unit)?) {
        if (fm1Link.busy) {
            ui.toast("The FM-1 is busy with a transfer. Wait for it to end, then erase.")
            eraseFm1Slots(then)
            return
        }
        val box = ui.col()
        box.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12))
        box.addView(ui.text("Erasing USR${slot + 1}. Keep the cable in.", 13f, Theme.DIM))
        val dlg = AlertDialog.Builder(this).setTitle("Erase a slot").setView(box).setCancelable(false).show()
        Thread {
            var sent = true
            val err = try {
                fm1Link.erase(slot)
                null
            } catch (ex: Fm1SampleLink.Busy) {
                sent = false                                  // (nothing went to the FM-1)
                ex.message
            } catch (ex: Fm1SampleLink.EraseUnsupported) {
                "The FM-1 did not answer ERASE in ${Fm1SampleLink.ERASE_MS / 1000} s: its firmware may not have ERASE, or the cable is out."
            } catch (ex: Exception) {
                ex.message ?: "Erasing failed."
            }
            runOnUiThread {
                try { dlg.dismiss() } catch (e: Exception) {}
                if (err == null) {
                    ui.toast("USR${slot + 1}${if (name.isNotEmpty()) " \"$name\"" else ""} is erased")
                    eraseFm1Slots(then)                           // the list again, as the FM-1 has it now
                } else {
                    // 3.61: the slot may be erased all the same (an answer lost or late): the list can be asked for again
                    AlertDialog.Builder(this)
                        .setTitle("Erasing failed")
                        .setMessage(if (!sent) err else "$err\n\nThe slot may have been erased all the same: Check again shows the slots as the FM-1 has them now.")
                        .setPositiveButton("Check again") { _, _ -> eraseFm1Slots(then) }
                        .setNegativeButton("OK") { _, _ -> then?.invoke() }
                        .setOnCancelListener { then?.invoke() }
                        .show()
                }
            }
        }.start()
    }

    private fun uploadToFm1(slot: Int, name: String, data: FloatArray, q: Int = 0, span: Int = 1) {
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 1000
        val box = ui.col()
        box.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4))
        box.addView(ui.text("Writing into " + (if (span > 1) "USR${slot + 1}-${slot + span}" else "USR${slot + 1}") + ". Keep the cable in.", 13f, Theme.DIM))
        box.addView(bar, ui.fullWidth(8))
        val dlg = AlertDialog.Builder(this).setTitle("Send to ${hub.slotDevice ?: "device"}").setView(box).setCancelable(false).show()
        val nm = name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9 _-]"), "").ifEmpty { "BURGER" }
        Thread {
            val res = try {
                Result.success(fm1Link.upload(slot, nm, data, q, span) { f -> runOnUiThread { bar.progress = (f * 1000).toInt() } }.also {
                    // 3.56: which sound of the library this was (when it is one), by the CRC of what went: VACUUM finds it again
                    val lib = if (name.endsWith(".wav", true)) name else "$name.wav"
                    if (store.file(lib).exists())
                        getSharedPreferences("fm1sent", MODE_PRIVATE).edit().putString(java.lang.Long.toHexString(fm1Link.lastCrc), lib).apply()
                })
            } catch (ex: Exception) {
                Result.failure(ex)
            }
            runOnUiThread {
                try { dlg.dismiss() } catch (e: Exception) {}
                val ok = res.getOrNull()
                AlertDialog.Builder(this)
                    .setTitle(if (ok != null) "On ${hub.slotDevice ?: "the device"} now" else "Sending failed")
                    .setMessage(if (ok != null)
                        "${nm.uppercase().take(8)} ($ok) is in USR${slot + 1} (loudness: ${Fm1SampleLink.LOUD_NAMES[Fm1SampleLink.loud]}).\n\nOn the device: a track with the SAMPLE engine, SET = USR${slot + 1}, " +
                            "plays it on the keys; the SLICE engine, SRC = USR${slot + 1}, chops it on its hits (DIV AUTO)."
                    else (res.exceptionOrNull()?.message ?: "?"))
                    .setPositiveButton("OK", null)
                    .show()
            }
        }.start()
    }

    /** Pattern length for every sequencer: 1, 2, 4 or 8 bars. A longer pattern starts as copies of the bars it has. */
    fun patternLengthDialog() {
        val ls = Pat.lengths()
        val items = Array(ls.size) { val b = ls[it] / Pat.slot(); "$b bar${if (b > 1) "s" else ""} (${b * Pat.spb()} steps, ${Pat.METERS[Pat.meter]})" }
        AlertDialog.Builder(this)
            .setTitle("Pattern length (now ${Pat.bars()} bar${if (Pat.bars() > 1) "s" else ""})")
            .setItems(items) { _, w -> setPatternLength(ls[w]) }
            .show()
    }

    /** 3.28 METER: the time signature of every sequencer (no step is moved: a shorter bar keeps the rest) */
    fun meterDialog() {
        val items = Array(Pat.METERS.size) { "${Pat.METERS[it]}   (${Pat.spbOf(it)} steps a bar)" }
        AlertDialog.Builder(this).setTitle("Meter (now ${Pat.METERS[Pat.meter]})")
            .setItems(items) { _, w -> setMeter(w) }.show()
    }

    fun setMeter(m: Int) {
        if (m == Pat.meter) return
        val nb = Pat.bars()
        moveBars(Pat.slot(), Pat.slotOf(m), nb)
        Pat.meter = m
        val ls = Pat.lengths()
        Pat.len = ls.lastOrNull { it / Pat.slot() <= nb } ?: ls[0]
        if (Pat.view >= Pat.bars()) Pat.view = 0
        ui.toast("Meter ${Pat.METERS[m]}: ${Pat.spb()} steps a bar. Steps past the bar are kept (back to a longer meter: they play again).")
        refreshCurrent()
    }

    /**
     * The meter's bar slot changes size (16 <-> 32 steps) and the pattern has 2 bars or more: every bar's steps go to
     * where the bar is stored now (bar b: from b * oldSlot to b * newSlot), in every sequencer. Bar 1 stays.
     */
    private fun moveBars(oldSlot: Int, newSlot: Int, bars: Int) {
        if (oldSlot == newSlot || bars < 2) return
        val e = engine
        Pat.moveBars(oldSlot, newSlot, bars) { from, to ->
            for (t in e.tracks) {
                val a = t.steps[from]
                val b = t.steps[to]
                b.on = a.on
                b.pitch = a.pitch
                b.level = a.level
            }
            for (p in e.pads) {
                p.on[to] = p.on[from]
                p.lvl[to] = p.lvl[from]
            }
            val bs = e.bass
            bs.on[to] = bs.on[from]
            bs.note[to] = bs.note[from]
            bs.accent[to] = bs.accent[from]
            bs.slide[to] = bs.slide[from]
            e.analogSeq.copyStep(from, to)
            for (g in arrayOf(e.rhythmGtr, e.riffGtr)) {
                g.art[to] = g.art[from]
                g.fret[to] = g.fret[from]
            }
            e.ambient.steps[to] = e.ambient.steps[from]
            for (ps in e.bank.parts) ps.moveStep(from, to)
            e.auto.moveStep(from, to)
        }
    }

    fun setPatternLength(n: Int) {
        val old = Pat.len
        if (n == old || n !in Pat.lengths()) return
        if (n > old) {
            val e = engine
            fun <T> rep(get: (Int) -> T, set: (Int, T) -> Unit) {
                for (k in old until n) set(k, get(k % old))
            }
            for (t in e.tracks) rep({ t.steps[it] }, { k, st ->
                t.steps[k].on = st.on
                t.steps[k].pitch = st.pitch
                t.steps[k].level = st.level
            })
            for (p in e.pads) {
                rep({ p.on[it] }, { k, v -> p.on[k] = v })
                rep({ p.lvl[it] }, { k, v -> p.lvl[k] = v })
            }
            val b = e.bass
            rep({ b.on[it] }, { k, v -> b.on[k] = v })
            rep({ b.note[it] }, { k, v -> b.note[k] = v })
            rep({ b.accent[it] }, { k, v -> b.accent[k] = v })
            rep({ b.slide[it] }, { k, v -> b.slide[k] = v })
            val q = e.analogSeq
            for (k in old until n) q.copyStep(k % old, k)
            for (g in arrayOf(e.rhythmGtr, e.riffGtr)) {
                rep({ g.art[it] }, { k, v -> g.art[k] = v })
                rep({ g.fret[it] }, { k, v -> g.fret[k] = v })
            }
            rep({ e.ambient.steps[it] }, { k, v -> e.ambient.steps[k] = v })
            for (ps in e.bank.parts) ps.extend(old, n)
            e.auto.extend(old, n)
        }
        Pat.len = n
        if (Pat.view >= Pat.bars()) Pat.view = 0
        ui.toast(if (n > old) "Pattern: ${n / Pat.slot()} bars. The new bars start as copies; change them with the bar buttons."
                 else "Pattern: ${n / Pat.slot()} bar${if (n > Pat.slot()) "s" else ""}. The steps after it are kept, not played.")
        refreshCurrent()
    }

    fun syncSummary(): String {
        val s = syncLine()
        val devs = if (midi.connected) "Connected: ${midi.deviceName}" else "No MIDI device connected"
        return (if (s.isNotEmpty()) "$s\n" else "Sync off.\n") + devs
    }

    private fun muteAll() {
        val anyOn = engine.tracks.any { !it.mute }
        for (t in engine.tracks) t.mute = anyOn
        refreshCurrent()
    }

    private fun toggleSync() {
        val now = when (syncState) {
            1 -> "LEAD"
            2 -> "FOLLOW"
            else -> "off"
        }
        val devs = if (midi.connected) midi.deviceName else "none"
        val items = arrayOf(
            "FOLLOW: the other device is the boss. Clock, Start, Stop, Continue and Song Position come from it.",
            "LEAD: the app is the boss. It sends Clock, Start, Stop, Continue and Song Position to every connected device.",
            "Sync off",
            "Connect another MIDI device (connected: $devs)",
            "Clock while stopped (LEAD): " + (if (engine.clockIdle) "ON" else "OFF") + "  · tap to switch",
            "MIDI Thru (pass incoming MIDI on to the other devices): " + (if (midi.thru) "ON" else "OFF"),
            "Disconnect all MIDI devices",
            "AUDIO BOX: master clock and sound switches for the FM-1…",
            "HUB (MOTHER / THRU / SLAVE per device: notes, clock, Start, Stop): " + midi.routeText()
        )
        AlertDialog.Builder(this)
            .setTitle("MIDI sync (now: $now)")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        audioBox.noteSync(true)
                        startSync(2)
                    }
                    1 -> {
                        audioBox.noteSync(false)
                        startSync(1)
                    }
                    7 -> audioBox.show()
                    8 -> routeMenu()
                    2 -> syncOff()
                    3 -> connectAnother()
                    4 -> {
                        engine.clockIdle = !engine.clockIdle
                        ui.toast(if (engine.clockIdle) "LEAD sends the clock all the time, also while stopped (standard)" else "LEAD sends the clock only while playing")
                    }
                    5 -> {
                        midi.thru = !midi.thru
                        ui.toast(if (midi.thru) "MIDI Thru on" else "MIDI Thru off")
                    }
                    else -> {
                        syncOff()
                        midi.close()
                        syncNote = ""
                        ui.toast("All MIDI devices disconnected")
                    }
                }
            }
            .show()
    }

    /** 3.81 HUB: pick a role for each connected device: MOTHER (leads), THRU, SLAVE or OFF. Never SysEx. */
    private fun routeMenu() {
        val ch = midi.routeChoices()
        if (ch.size < 2) {
            ui.toast("HUB needs two or more MIDI devices connected (a powered USB hub works). An FM-1 set to MOTHER (GLO page 2) holds its USB port itself: the tablet cannot see it. Set it to SLAVE.")
            return
        }
        val items = Array(ch.size + 1) { i ->
            if (i < ch.size) ch[i].second + ": " + midi.roleName(midi.roleOf(ch[i].first)) else "All OFF"
        }
        AlertDialog.Builder(this)
            .setTitle("HUB: " + midi.routeText())
            .setItems(items) { _, w ->
                if (w == ch.size) {
                    midi.clearRoute()
                    ui.toast("HUB off")
                    return@setItems
                }
                val d = ch[w]
                val roles = arrayOf("OFF", "MOTHER (leads, only one)", "THRU (passes MOTHER on to the SLAVEs)", "SLAVE (follows)")
                AlertDialog.Builder(this)
                    .setTitle("${d.second} is…")
                    .setItems(roles) { _, r ->
                        midi.setRole(d.first, r)
                        ui.toast("HUB: " + midi.routeText() + if (syncState == 1) " · LEAD also sends the app's clock to every device: use FOLLOW or Sync off" else "")
                        routeMenu()
                    }
                    .show()
            }
            .show()
    }

    /** Adds one more MIDI device: the clock (LEAD) goes to all of them. */
    private fun connectAnother() {
        val infos = midi.freeDevices()
        if (infos.isEmpty()) {
            ui.toast("No other MIDI device found. Connect it by USB (a hub works) or pair it in the Bluetooth settings.")
            return
        }
        val names = Array(infos.size) { midi.nameOf(infos[it]) }
        AlertDialog.Builder(this)
            .setTitle("Connect which MIDI device?")
            .setItems(names) { _, which ->
                midi.open(infos[which]) { ok ->
                    ui.toast(if (ok) "Connected: ${midi.nameOf(infos[which])} (${midi.count} MIDI devices)" else "Could not open the MIDI device")
                }
            }
            .show()
    }

    private fun startSync(mode: Int) {
        if (midi.connected) {
            applySync(mode)
            return
        }
        val infos = midi.devices()
        if (infos.isEmpty()) {
            ui.toast("No MIDI device found. Connect a MIDI keyboard, synth or controller by USB and allow USB access.")
            return
        }
        if (infos.size == 1) {
            connectMidi(infos[0], mode)
        } else {
            val names = Array(infos.size) { midi.nameOf(infos[it]) }
            AlertDialog.Builder(this)
                .setTitle("Which MIDI device?")
                .setItems(names) { _, which -> connectMidi(infos[which], mode) }
                .show()
        }
    }

    private fun connectMidi(info: android.media.midi.MidiDeviceInfo, mode: Int) {
        syncNote = "Connecting to ${midi.nameOf(info)}..."
        midi.open(info) { ok ->
            if (!ok) {
                syncNote = ""
                ui.toast("Could not open the MIDI device")
            } else {
                applySync(mode)
            }
        }
    }

    private fun applySync(mode: Int) {
        engine.stop()
        if (mode == 2) {
            engine.follow = true
            engine.sendClock = false
            syncState = 2
        } else {
            engine.follow = false
            engine.sendClock = true
            syncState = 1
        }
        syncNote = ""
    }

    private fun syncOff() {
        engine.stop()
        engine.follow = false
        engine.sendClock = false
        syncState = 0
        syncNote = if (midi.connected) "SYNC off (MIDI stays connected for the pads)" else ""
    }

    private fun syncLine(): String = when (syncState) {
        1 -> "LEAD: the app sends the clock to ${midi.deviceName}. The play button starts it too."
        2 -> if (midi.clockActive()) {
            "FOLLOW: clock from ${midi.deviceName} OK"
        } else {
            "FOLLOW: no clock from ${midi.deviceName} yet. Press play there."
        }
        else -> syncNote
    }

    // ---------------- ticker ----------------

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 50)
        }
    }

    /**
     * 3.34: the sounds the queue slots name get into memory on a background thread (the audio thread never reads a
     * file); when they are there, a slot that is on screen and still missed one gets its sounds.
     */
    fun preloadBank() {
        val b = engine.bank
        b.preloadSounds {
            runOnUiThread {
                val p = b.soundsPending
                if (p != null) {
                    p.applyMix(engine, false)
                    b.soundsPending = null          // (a sound still missing has no file: the slot takes what is there)
                    refreshCurrent()
                }
            }
        }
    }

    private fun tick() {
        audioBox.tick()           // 3.54
        engine.cueSync()          // 3.40 CUE: the headphone output follows (closes after a recording, a pulled plug...)
        if (engine.bank.wantSounds) preloadBank()
        if (syncState != 0 && !midi.connected) {
            syncOff()
            syncNote = "MIDI device disconnected"
        }
        val pt = if (engine.playing) "■" else "▶"
        if (playBtn.text.toString() != pt) playBtn.text = pt
        val preparing = engine.playing && engine.prepare >= 0
        ui.styleOutline(playBtn, if (!engine.playing) Theme.NEON else if (preparing) Theme.YELLOW else Theme.RED, true)
        val sb = when (syncState) {
            1 -> "LEAD"
            2 -> "FOLLOW"
            else -> "SYNC"
        }
        if (syncBtn.text.toString() != sb) syncBtn.text = sb
        ui.styleButton(syncBtn, syncState != 0)
        val allMuted = engine.tracks.all { it.mute }
        val mt = if (allMuted) "UNMUTE ALL" else "MUTE ALL"
        if (muteAllBtn.text.toString() != mt) {
            muteAllBtn.text = mt
            ui.styleButton(muteAllBtn, allMuted, Theme.RED)
        }
        val bt = if (engine.follow) String.format(Locale.US, "%.1f", engine.bpmF) else "${engine.bpm}"
        if (bpmText.text.toString() != bt) bpmText.text = bt
        bpmBar.isEnabled = !engine.follow
        if (engine.follow) bpmBar.progress = (engine.bpm - 40).coerceIn(0, 200)

        // 3.59: the status line is set only when it says something else (a new text every 50 ms laid the screen out
        // again each time, also while it was being dragged: work that took the CPU from the audio thread)
        var stText: String
        var stCol: Int
        val rec = flow.statusLine()
        if (rec.isNotEmpty()) {
            stCol = Theme.RED
            stText = rec
        } else {
            stCol = Theme.DIM
            val sl = syncLine()
            stText = if (engine.playing && engine.curStep >= 0) {
                "Playing ${PartNames.NAMES[engine.bank.cur]} · step ${engine.curStep + 1} / ${Pat.len}" +
                    (if (engine.bank.songOn) " · song ${engine.bank.songIdx + 1}/${engine.bank.songLen}" else "") +
                    (if (sl.isNotEmpty()) " · $sl" else "")
            } else {
                sl.ifEmpty { "Ready. Press ▶ to play." }
            }
        }
        // 4.17: a button was just pressed: its name, small, for a moment (recording and PREPARE say their own things below)
        if (hintText.isNotEmpty() && android.os.SystemClock.uptimeMillis() < hintUntil && rec.isEmpty()) {
            stCol = Theme.TEXT
            stText = hintText
        }
        val mr = engine.mixRec
        if (mr.autoStopped) {
            mr.autoStopped = false
            lastMix = mr.stop()
            ui.toast("The mix recording stopped (storage full or write error). What was recorded is kept.")
            mixDialog()
        }
        val rt = if (mr.recording) "■ REC " + clock(mr.frames / Cfg.SR) else "● REC MIX"
        if (recMixBtn.text.toString() != rt) recMixBtn.text = rt
        ui.styleButton(recMixBtn, mr.recording, Theme.RED)
        if (mr.recording) {
            stCol = Theme.RED
            stText = "● Recording the whole mix " + clock(mr.frames / Cfg.SR) +
                " · " + String.format(Locale.US, "%.1f", mr.bytesWritten / 1048576.0) + " MB. Press ■ REC to stop."
        }
        if (statusText.currentTextColor != stCol) statusText.setTextColor(stCol)
        if (statusText.text.toString() != stText) statusText.text = stText
        paintCues()
        val bk = engine.bank
        if (bk.recState == 4) recPartDone()
        if (bk.recCancelled) {
            bk.recCancelled = false
            ui.toast("The part recording was shorter than 1 bar, so it was not kept")
        }
        val rp = when (bk.recState) {
            1 -> "WAIT BAR 1..."
            2 -> if (bk.recStopWanted) "STOPPING..." else "■ REC PART ${bk.recBars + 1}"
            else -> "● REC PART"
        }
        if (recPartBtn.text.toString() != rp) recPartBtn.text = rp
        // the one REC button shows whatever is recording
        val rb = when {
            mr.recording -> "■ MIX " + clock(mr.frames / Cfg.SR)
            bk.recState == 1 -> "WAIT…"
            bk.recState == 2 -> "■ PART ${bk.recBars + 1}"
            else -> "● REC"
        }
        if (recBtn.text.toString() != rb) recBtn.text = rb
        ui.styleButton(recBtn, mr.recording || bk.recState == 1 || bk.recState == 2, Theme.RED)
        ui.styleButton(recPartBtn, bk.recState == 1 || bk.recState == 2, Theme.RED)
        if (bk.recState == 2) {
            statusText.setTextColor(Theme.RED)
            statusText.text = "● Recording a part · bar ${bk.recBars + 1}. Press the button again to stop at the end of the bar."
        }
        if (bk.songEnded) {
            bk.songEnded = false
            ui.toast("End of the song")
        }
        if (bk.version != lastPartVersion) {
            lastPartVersion = bk.version
            // the patterns changed to another part: redraw the pages that show patterns
            if (cur in intArrayOf(0, 1, 2, 6, 7, 9, TAB_HOME, TAB_BASS, TAB_MPC)) screens[cur].onShow()
        }
        if (preparing && statusText.currentTextColor != Theme.RED) {
            statusText.setTextColor(Theme.YELLOW)
            statusText.text = "PREPARE · only ${Engine.prepName(engine.prepare)} plays · step ${engine.curStep + 1} / ${Pat.len}" +
                " · not in the master, not recorded. Press ▶ at the top to play everything."
        }
        // the dot in front of the status line: red = recording, yellow = preparing, green = playing, grey = stopped
        val dc = when {
            statusText.currentTextColor == Theme.RED -> Theme.RED
            preparing -> Theme.YELLOW
            engine.playing -> Theme.GREEN
            else -> Theme.FAINT
        }
        if (dc != dotColor) {
            dotColor = dc
            statusDot.background = ui.bg(dc, 4)
        }
        try {
            screens[cur].onTick()
        } catch (e: Exception) {
        }
    }

    private fun clock(s: Long): String = String.format(Locale.US, "%d:%02d", s / 60, s % 60)

    // ---------------- record the whole mix ----------------

    private var stemDir: File? = null

    fun toggleMixRec() {
        val m = engine.mixRec
        if (m.recording) {
            engine.recGate = 0
            lastMix = m.stop()
            val sd = stemDir
            stemDir = null
            if (sd != null) {
                for (r in engine.stemRecs) r.stop()
                engine.recGate = 1
                packStems(sd)
            } else {
                engine.recGate = 1
                if (lastMix != null) mixDialog()
            }
        } else {
            val withStems = engine.stemsOn
            if (withStems) engine.recGate = 0
            val f = m.start(File(filesDir, "mixes"))
            if (f == null) {
                engine.recGate = 1
                ui.toast("Cannot start the mix recording (not enough free storage?)")
                return
            }
            if (withStems) {
                val sd = File(filesDir, "stems/" + f.nameWithoutExtension.replace("Mix_", "Stems_"))
                sd.mkdirs()
                java.util.Arrays.fill(engine.stemPeak, 0f)
                var ok = true
                for ((k, r) in engine.stemRecs.withIndex()) {
                    r.bits = m.recBits
                    if (r.start(sd, String.format(Locale.US, "%02d_%s", k + 1, Engine.STEM_NAMES[k])) == null) ok = false
                }
                if (ok) {
                    stemDir = sd
                    engine.recGate = 3
                } else {
                    for (r in engine.stemRecs) r.stop()
                    sd.deleteRecursively()
                    engine.recGate = 1
                    ui.toast("Stems could not start (storage?). Recording the mix only.")
                }
            }
            ui.toast("Recording the whole mix" + (if (stemDir != null) " + ${Engine.STEM_NAMES.size} stems" else "") +
                " in ${MixRecorder.label(m.recBits)}. Press ■ REC to stop.")
        }
    }

    /** After a recording with stems: drop the silent ones, pack the rest (and the mix) into one .zip to save. */
    private fun packStems(sd: File) {
        ui.toast("Packing the stems…")
        val mix = lastMix
        Thread {
            var zip: File? = null
            var n = 0
            try {
                val files = sd.listFiles()?.sortedBy { it.name } ?: emptyList()
                for (f in files) {
                    val k = (f.name.take(2).toIntOrNull() ?: 0) - 1
                    if (k in engine.stemPeak.indices && engine.stemPeak[k] < 0.00002f) f.delete()
                }
                val keep = sd.listFiles()?.sortedBy { it.name } ?: emptyList()
                val z = File(sd.parentFile, sd.name + ".zip")
                java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(z), 1 shl 16)).use { zo ->
                    zo.setLevel(java.util.zip.Deflater.BEST_SPEED)
                    val all = ArrayList<File>(keep)
                    if (mix != null && mix.exists()) all.add(0, mix)
                    val buf = ByteArray(1 shl 16)
                    for (f in all) {
                        zo.putNextEntry(java.util.zip.ZipEntry(sd.name + "/" + f.name))
                        java.io.FileInputStream(f).use { inp ->
                            while (true) {
                                val r = inp.read(buf)
                                if (r <= 0) break
                                zo.write(buf, 0, r)
                            }
                        }
                        zo.closeEntry()
                        n++
                    }
                }
                sd.deleteRecursively()
                zip = z
            } catch (ex: Exception) {
                zip = null
            }
            runOnUiThread {
                val z = zip
                if (z == null) {
                    ui.toast("Could not pack the stems")
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Stems ready")
                        .setMessage("${n - (if (mix != null) 1 else 0)} stems + the mix in ${z.name} " +
                            String.format(Locale.US, "(%.1f MB). ", z.length() / 1048576.0) +
                            "Every file starts at the same moment, so they line up in any DAW. Silent parts were left out.")
                        .setPositiveButton("Save to device…") { _, _ -> saveFile(z, "application/zip") }
                        .setNeutralButton("The mix…") { _, _ -> mixDialog() }
                        .setNegativeButton("Later", null)
                        .show()
                }
            }
        }.start()
    }

    fun toggleStems() {
        if (!engine.stemsOn && !Features.gate(this, Features.STEMS)) return
        engine.stemsOn = !engine.stemsOn
        ui.toast(if (engine.stemsOn) "Stems on: the next mix recording also writes every part to its own file (.zip)"
                 else "Stems off: the next recording is the mix only")
        refreshCurrent()
    }

    /** Export the patterns (or the song) as a MIDI file for a DAW. */
    fun exportMidiDialog() {
        if (!Features.gate(this, Features.MIDI_EXPORT)) return
        val b = engine.bank
        val items = ArrayList<String>()
        items.add("This pattern (${Pat.bars()} bar${if (Pat.bars() > 1) "s" else ""})")
        if (b.songLen > 0) items.add("The whole song (${b.songLen} parts in the list)")
        AlertDialog.Builder(this)
            .setTitle("Export MIDI")
            .setItems(items.toTypedArray()) { _, w ->
                val bytes = try { MidiExport.build(engine, w == 1) } catch (ex: Exception) { null }
                if (bytes == null) {
                    ui.toast("Nothing to export: no notes in the patterns")
                } else {
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(java.util.Date())
                    saveBytes("BurgerStudio_${if (w == 1) "song" else "pattern"}_$stamp.mid", bytes, "audio/midi")
                }
            }
            .show()
    }

    /** Long press on REC MIX: the format of the next mix recording. */
    fun mixFormatDialog() {
        val m = engine.mixRec
        val opts = intArrayOf(MixRecorder.BITS_24, MixRecorder.FLOAT_32, MixRecorder.BITS_16)
        val items = arrayOf(
            "24 bit: studio quality, about 15 MB a minute",
            "32 bit float: never clips, best to finish in a DAW, about 20 MB a minute",
            "16 bit: smaller (CD quality, with dither), about 10 MB a minute"
        )
        AlertDialog.Builder(this)
            .setTitle("Mix recording format (now: ${MixRecorder.label(m.bits)})")
            .setItems(items) { _, which ->
                if (opts[which] != MixRecorder.BITS_16 && !Features.gate(this, Features.HIRES)) return@setItems
                m.bits = opts[which]
                ui.toast("The next mix recording will be ${MixRecorder.label(m.bits)}" + (if (m.recording) " (this one stays ${MixRecorder.label(m.recBits)})" else ""))
            }
            .show()
    }

    fun mixDialog() {
        val f = lastMix
        if (f == null || !f.exists()) {
            ui.toast("No mix recorded yet. Press ● REC MIX while you play.")
            return
        }
        val secs = (Wav.info(f)?.seconds ?: 0.0).toInt().coerceAtLeast(0)
        val mb = f.length() / 1048576.0
        val items = arrayOf(
            "Save to device (choose a folder)...",
            "Add to the sample library" + (if (secs > 120) " (too long, max 2 min)" else " (mixed to mono)"),
            "Keep it inside the app only",
            "Delete this mix"
        )
        AlertDialog.Builder(this)
            .setTitle(String.format(Locale.US, "%s  %d:%02d  %.1f MB", f.name, secs / 60, secs % 60, mb))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> saveFile(f)
                    1 -> mixToLibrary(f, secs)
                    3 -> {
                        f.delete()
                        lastMix = null
                        ui.toast("Mix deleted")
                    }
                }
            }
            .show()
    }

    private fun mixToLibrary(f: File, secs: Int) {
        if (secs > 120) {
            ui.toast("Too long for the library (max 2 minutes). Use Save to device.")
            return
        }
        Thread {
            try {
                val p = Wav.parse(f.readBytes())
                if (p == null) {
                    runOnUiThread { ui.toast("Cannot read the mix file") }
                } else {
                    val saved = store.saveNew(f.name.removeSuffix(".wav"), p.data, p.rate)
                    runOnUiThread {
                        libraryScreen.refresh()
                        ui.toast("Added ${saved.name} to the library")
                    }
                }
            } catch (ex: Exception) {
                runOnUiThread { ui.toast("Failed: ${ex.message}") }
            }
        }.start()
    }

    // ---------------- 3.65: BACKUP EVERYTHING / RESTORE (Backup.kt) ----------------

    private val prefsDir get() = File(applicationInfo.dataDir, "shared_prefs")

    fun backupAll() {
        saveAll()                                 // (what is in the app now, on disk first)
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "application/zip"
        i.putExtra(Intent.EXTRA_TITLE, "Burger-backup-" +
            java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(java.util.Date()) + ".zip")
        startActivityForResult(i, REQ_BACKUP)
    }

    fun restoreAll() {
        AlertDialog.Builder(this)
            .setTitle("Restore a backup")
            .setMessage("Everything in the app now (sounds, patterns, parts, settings) is replaced by the backup. " +
                "Make a backup of now first if you may want it. The app closes when it is done: open it again.")
            .setPositiveButton("Choose the backup…") { _, _ ->
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                i.addCategory(Intent.CATEGORY_OPENABLE)
                i.type = "*/*"                    // (some file pickers do not mark a .zip as application/zip)
                startActivityForResult(i, REQ_RESTORE)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun backupTo(uri: Uri) {
        ui.toast("Backing up…")
        Thread {
            try {
                val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
                val r = contentResolver.openOutputStream(uri)?.use { Backup.write(filesDir, prefsDir, it, ver) }
                    ?: throw java.io.IOException("cannot write there")
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Backup saved")
                        .setMessage("${r.files} files, ${r.bytes / (1024 * 1024)} MB, in ${displayName(uri)}.\n\n" +
                            "Keep it somewhere safe (Download, Google Drive).")
                        .setPositiveButton("OK", null)
                        .show()
                }
            } catch (ex: Exception) {
                runOnUiThread { ui.toast("Backup failed: ${ex.message}") }
            }
        }.start()
    }

    private fun restoreFrom(uri: Uri) {
        ui.toast("Restoring…")
        engine.stop()                             // (the transport stops: nothing reads the files meanwhile)
        Thread {
            try {
                val r = contentResolver.openInputStream(uri)?.use { Backup.restore(filesDir, prefsDir, it) }
                    ?: throw java.io.IOException("cannot read it")
                restored = true
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Restored")
                        .setMessage("${r.files} files are back. The app closes now: open it again.")
                        .setCancelable(false)
                        .setPositiveButton("Close the app") { _, _ ->
                            finishAffinity()
                            android.os.Process.killProcess(android.os.Process.myPid())
                        }
                        .show()
                }
            } catch (ex: Exception) {
                runOnUiThread { ui.toast("Not restored (the app is as it was): ${ex.message}") }
            }
        }.start()
    }

    fun saveFile(f: File, mime: String = "audio/wav") {
        pendingFile = f
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = mime
        i.putExtra(Intent.EXTRA_TITLE, f.name)
        startActivityForResult(i, REQ_EXPORT_FILE)
    }

    // ---------------- samples ----------------

    fun pickSample(title: String, cb: (File?) -> Unit) = pickSound(title, cb = cb)

    /**
     * 3.16: choose a sound from anywhere: the Maker Bank (by category), this device's files,
     * a sampler track's sound, the built-in kits, or nothing.
     */
    fun pickSound(title: String, emptyLabel: String = "(empty this pad)", hear: Boolean = true, cb: (File?) -> Unit) {
        val items = arrayOf(
            "Maker Bank…",
            "Browse this device (files, downloads, SD card)…",
            "The sound of a sampler track…",
            "Built-in drum kits…",
            emptyLabel
        )
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items) { _, w ->
                when (w) {
                    0 -> pickFromBank(title, hear, cb)
                    1 -> {
                        importCb = cb
                        importFiles(false)
                    }
                    2 -> {
                        val ts = (0 until Cfg.TRACKS).filter { engine.tracks[it].sampleName.isNotEmpty() && store.file(engine.tracks[it].sampleName).exists() }
                        if (ts.isEmpty()) {
                            ui.toast("No sampler track has a sound yet")
                        } else {
                            AlertDialog.Builder(this)
                                .setTitle(title)
                                .also { b ->
                                    val labels = Array(ts.size) { "Sam Track ${ts[it] + 1}: " + engine.tracks[ts[it]].sampleName.removeSuffix(".wav") }
                                    if (hear) hearList(title, ts.map { store.file(engine.tracks[it].sampleName) }, labels, cb)
                                    else b.setItems(labels) { _, k -> cb(store.file(engine.tracks[ts[k]].sampleName)) }.show()
                                }
                        }
                    }
                    3 -> {
                        ui.toast("Getting the kits ready...")
                        Thread {
                            try { RockKit.install(this, store) } catch (ex: Exception) { }
                            try { DrumKit.ensureAll(store) } catch (ex: Exception) { }
                            val names = RockKit.pads + RockKit.extras
                            val files = names.map { store.file(RockKit.fileName(it)) } + DrumKit.names.map { store.file(DrumKit.fileName(it)) }
                            val ok = files.filter { it.exists() }
                            runOnUiThread {
                                val kl = Array(ok.size) { ok[it].nameWithoutExtension.removePrefix("Drum_").replace('_', ' ') }
                                if (ok.isEmpty()) ui.toast("Could not make the kits")
                                else if (hear) hearList(title, ok, kl, cb)
                                else AlertDialog.Builder(this)
                                    .setTitle(title)
                                    .setItems(kl) { _, k -> cb(ok[k]) }
                                    .show()
                            }
                        }.start()
                    }
                    else -> cb(null)
                }
            }
            .show()
    }

    private fun pickFromBank(title: String, hear: Boolean, cb: (File?) -> Unit) {
        val all = store.list()
        if (all.isEmpty()) {
            ui.toast("The Maker Bank is empty. Record or import a sound first.")
            return
        }
        val cats = Store.CATS.filter { c -> all.any { store.categoryOf(it.name) == c } }
        val labels = arrayOf("All  ${all.size}") + Array(cats.size) { k -> cats[k] + "  " + all.count { store.categoryOf(it.name) == cats[k] } }
        AlertDialog.Builder(this)
            .setTitle("$title · category")
            .setItems(labels) { _, w ->
                val files = if (w == 0) all else store.listCat(cats[w - 1])
                val names = Array(files.size) { files[it].nameWithoutExtension }
                if (hear) hearList(if (w == 0) "All" else cats[w - 1], files, names, cb)
                else AlertDialog.Builder(this)
                    .setTitle(if (w == 0) "All" else cats[w - 1])
                    .setItems(names) { _, k -> cb(files[k]) }
                    .show()
            }
            .show()
    }

    private var hearGen = 0

    /** 4.79: a list where a tap HEARS the sound; LOAD takes the one that was heard last (Cancel: nothing) */
    private fun hearList(title: String, files: List<File>, labels: Array<String>, cb: (File?) -> Unit) {
        var sel = -1
        val dlg = AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels, -1) { _, k ->
                sel = k
                val my = ++hearGen
                val f = files[k]
                Thread {
                    val d = store.loadEngine(f.name)
                    runOnUiThread { if (my == hearGen && d != null) engine.previewPlay(d) }
                }.start()
            }
            .setPositiveButton("LOAD", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (sel < 0) ui.toast("Tap a name to hear it first")
                else {
                    hearGen++
                    dlg.dismiss()
                    cb(files[sel])
                }
            }
        }
        dlg.setOnDismissListener { hearGen++ }
        dlg.show()
    }

    /** The L button: load a sample into a track from the library, or from this device. */
    fun loadDialog(i: Int) {
        val files = store.list()
        val items = ArrayList<String>()
        items.add("Browse this device (files, downloads, SD card)...")
        items.add("(empty this slot)")
        items.add("The sounds in the list (tap to hear, then LOAD)...")      // 4.81
        AlertDialog.Builder(this)
            .setTitle("Load into track ${i + 1}")
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> {
                        importTarget = i
                        importFiles(false)
                    }
                    1 -> assignTrack(i, null)
                    else -> hearList("Load into track ${i + 1}", files, Array(files.size) { files[it].nameWithoutExtension }) { f ->
                        if (f != null) assignTrack(i, f, fresh = true)
                    }
                }
            }
            .show()
    }

    /** [fresh]: a new sound for the track (recorded, loaded, picked): the track starts clean (Track.freshSound). */
    /** 4.16: tracks whose edits are baked as soon as their sound has loaded (the start of the app). */
    val bakeAfterLoad = HashSet<Int>()

    /** 4.72: counts the loads of each track / pad: a sound that finishes after a newer pick is dropped (it came to the slot in the wrong order). */
    private val trackGen = IntArray(Cfg.TRACKS)
    private val padGen = IntArray(Cfg.PADS)

    fun assignTrack(i: Int, f: File?, fresh: Boolean = false) {
        if (fresh && f != null && i in engine.tracks.indices) {
            engine.tracks[i].freshSound()
            for (st in engine.tracks[i].steps) st.pitch = 0      // 4.77: a new sound plays at its own pitch, not at the steps' old notes
        }
        val gen = if (i in trackGen.indices) ++trackGen[i] else 0
        if (f == null) {
            engine.setSample(i, "", null)
            refreshCurrent()
            return
        }
        Thread {
            val d = store.loadEngine(f.name)
            runOnUiThread {
                if (i in trackGen.indices && trackGen[i] != gen) return@runOnUiThread
                if (d == null) ui.toast("Cannot read ${f.name}") else engine.setSample(i, f.name, d)
                if (d != null && bakeAfterLoad.remove(i)) EditBake.bake(this, i)
                refreshCurrent()
            }
        }.start()
    }

    fun assignPad(i: Int, f: File?) {
        val gen = if (i in padGen.indices) ++padGen[i] else 0
        if (f == null) {
            engine.setPad(i, "", null)
            refreshCurrent()
            return
        }
        Thread {
            val d = store.loadEngine(f.name)
            runOnUiThread {
                if (i in padGen.indices && padGen[i] != gen) return@runOnUiThread
                if (d == null) ui.toast("Cannot read ${f.name}") else {
                    engine.setPad(i, f.name, d)
                    (screens.getOrNull(TAB_MPC) as? MpcScreen)?.resetPadFx(i)
                }
                refreshCurrent()
            }
        }.start()
    }

    /**
     * Several pads at once (a kit): pad idx[n] gets files[n] (null empties it). One background thread reads all the
     * files, then the pads are set on the UI thread and the page is shown once.
     */
    fun assignPads(idx: IntArray, files: List<File?>) {
        val n = minOf(idx.size, files.size)
        Thread {
            val data = arrayOfNulls<FloatArray>(n)
            for (j in 0 until n) {
                val f = files[j] ?: continue
                data[j] = try { store.loadEngine(f.name) } catch (ex: Exception) { null }
            }
            runOnUiThread {
                var bad: String? = null
                for (j in 0 until n) {
                    val i = idx[j]
                    if (i !in 0 until Cfg.PADS) continue
                    val f = files[j]
                    val d = data[j]
                    padGen[i]++
                    if (f == null) engine.setPad(i, "", null)
                    else if (d == null) bad = f.name
                    else {
                        engine.setPad(i, f.name, d)
                        (screens.getOrNull(TAB_MPC) as? MpcScreen)?.resetPadFx(i)      // 4.72: a kit's pads start clean too
                    }
                }
                if (bad != null) ui.toast("Cannot read $bad")
                refreshCurrent()
            }
        }.start()
    }

    fun reloadByName(name: String) {
        for (i in 0 until Cfg.TRACKS) if (engine.tracks[i].sampleName == name) assignTrack(i, store.file(name))
        for (i in 0 until Cfg.PADS) if (engine.pads[i].name == name) assignPad(i, store.file(name))
        engine.bank.forgetSound(name)       // (3.34: the queue slots read the changed file again)
        engine.bank.wantSounds = true
    }

    fun renameRefs(old: String, new: String) {
        for (t in engine.tracks) if (t.sampleName == old) t.sampleName = new
        for (p in engine.pads) if (p.name == old) p.name = new
        engine.bank.renameSound(old, new)
    }

    /** 3.19: a sound to work on goes onto the selected SAMPLING track (the Edit page is part of SAMPLING now). */
    fun openEdit(f: File) {
        if (engine.tracks[sel].sampleName != f.name) assignTrack(sel, f)
        showTab(TAB_TRACKS)
    }

    // ---------------- import / export ----------------

    fun importFiles(multiple: Boolean = true) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        startActivityForResult(i, REQ_IMPORT)
    }

    /** Library: pick a DX7 / FM-1 .syx file to turn into samples. */
    fun importSyx() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, REQ_SYX)
    }

    /** Choose the voices of a bank and the note, then render them into the library. */
    private fun syxDialog(bank: String, voices: List<FmRender.Voice>) {
        val names = Array(voices.size) { "${it + 1}. ${voices[it].name}" }
        val checked = BooleanArray(voices.size) { true }
        AlertDialog.Builder(this)
            .setTitle("$bank: ${voices.size} FM voices. Which ones become samples?")
            .setMultiChoiceItems(names, checked) { _, which, on -> checked[which] = on }
            .setPositiveButton("Next") { _, _ ->
                val pick = voices.filterIndexed { i, _ -> checked[i] }
                if (pick.isEmpty()) {
                    ui.toast("Nothing chosen")
                    return@setPositiveButton
                }
                val notes = intArrayOf(36, 48, 60, 72)
                val labels = arrayOf("C2 (bass)", "C3", "C4 (middle)", "C5 (bells, leads)")
                AlertDialog.Builder(this)
                    .setTitle("Record them on which note? (the Sampler can pitch them later)")
                    .setItems(labels) { _, w -> renderSyx(bank, pick, notes[w]) }
                    .show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renderSyx(bank: String, pick: List<FmRender.Voice>, note: Int) {
        ui.toast("Turning ${pick.size} FM voices into samples...")
        val nn = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        val nName = nn[note % 12] + (note / 12 - 1)
        Thread {
            var made = 0
            for (v in pick) {
                try {
                    val d = FmRender.render(v.p, note, 100, 1.2, 1.8)
                    if (d.isNotEmpty()) {
                        store.saveNew("$bank ${v.name} $nName", d, Cfg.SR)
                        made++
                    }
                } catch (ex: Exception) {
                } catch (ex: OutOfMemoryError) {
                    break
                }
            }
            runOnUiThread {
                libraryScreen.refresh()
                ui.toast("$made FM sounds added to the Maker Bank. Load them into the Sampler with L.")
            }
        }.start()
    }

    fun saveBytes(name: String, bytes: ByteArray, mime: String = "audio/wav") {
        pendingBytes = bytes
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = mime
        i.putExtra(Intent.EXTRA_TITLE, name)
        startActivityForResult(i, REQ_EXPORT)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SpecialMode.REQ_SCREEN) {     // 4.20: the screen recording question
            special.onScreenResult(resultCode, data)
            return
        }
        if (requestCode == REQ_IMPORT && (resultCode != RESULT_OK || data == null)) {
            importTarget = -1
            importCb = null
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_IMPORT) {
            val uris = ArrayList<Uri>()
            val clip = data.clipData
            if (clip != null) {
                for (k in 0 until clip.itemCount) uris.add(clip.getItemAt(k).uri)
            } else {
                data.data?.let { uris.add(it) }
            }
            val target = importTarget
            importTarget = -1
            val cb = importCb
            importCb = null
            if (uris.isEmpty()) return
            ui.toast(if (uris.size == 1) "Importing..." else "Importing ${uris.size} files...")
            // reading big files on the screen thread would freeze the app, so do it in the background
            Thread {
                val imported = ArrayList<File>()
                for (u in uris) {
                    val f = importUri(u)
                    if (f != null) imported.add(f)
                }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (target >= 0 && imported.isNotEmpty()) assignTrack(target, imported[0], fresh = true)
                    if (cb != null && imported.isNotEmpty()) cb(imported[0])
                    libraryScreen.refresh()
                    if (imported.size > 1) ui.toast("Imported ${imported.size} files")
                }
            }.start()
        } else if (requestCode == REQ_SYX) {
            val uri = data.data ?: return
            Thread {
                val voices = try {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes == null || bytes.size > 1_000_000) null else FmRender.readSyx(bytes)
                } catch (ex: Exception) {
                    null
                }
                val bank = displayName(uri).removeSuffix(".syx").removeSuffix(".SYX").take(20)
                runOnUiThread {
                    if (voices == null) ui.toast("This is not a DX7-style .syx bank (32 voices) or single voice")
                    else syxDialog(bank, voices)
                }
            }.start()
        } else if (requestCode == REQ_EXPORT) {
            val uri = data.data ?: return
            val b = pendingBytes ?: return
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(b) }
                ui.toast("Exported")
            } catch (e: Exception) {
                ui.toast("Export failed: ${e.message}")
            }
            pendingBytes = null
        } else if (requestCode == REQ_BACKUP) {
            data.data?.let { backupTo(it) }
        } else if (requestCode == REQ_RESTORE) {
            data.data?.let { restoreFrom(it) }
        } else if (requestCode == REQ_EXPORT_FILE) {
            val uri = data.data ?: return
            val src = pendingFile ?: return
            pendingFile = null
            Thread {
                try {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        src.inputStream().use { it.copyTo(out, 65536) }
                    }
                    runOnUiThread { ui.toast("Saved ${src.name}") }
                } catch (ex: Exception) {
                    runOnUiThread { ui.toast("Save failed: ${ex.message}") }
                }
            }.start()
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) return c.getString(i)
            }
        } catch (e: Exception) {
        }
        return "Imported.wav"
    }

    private fun toastLater(msg: String) {
        runOnUiThread { ui.toast(msg) }
    }

    /** Background thread: copies one picked file into the library. */
    private fun importUri(uri: Uri): File? {
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null || bytes.size > 40 * 1024 * 1024) {
                toastLater("File unreadable or too large (max 40 MB)")
                return null
            }
            val p = Wav.parse(bytes)
            if (p == null) {
                toastLater("Only WAV files (16 bit, 24 bit or float) can be imported")
                return null
            }
            var base = displayName(uri)
            if (base.lowercase(Locale.ROOT).endsWith(".wav")) base = base.substring(0, base.length - 4)
            val f = store.saveNew(base.ifEmpty { "Imported" }, p.data, p.rate)
            toastLater("Imported ${f.name} (stereo files are mixed to mono)")
            return f
        } catch (e: OutOfMemoryError) {
            toastLater("This file is too big to import")
            return null
        } catch (e: Exception) {
            toastLater("Import failed: ${e.message}")
            return null
        }
    }
}
