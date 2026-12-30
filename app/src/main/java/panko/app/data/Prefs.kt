package panko.app.data

import android.content.Context
import android.content.SharedPreferences
import panko.app.ring.Actions
import panko.core.HeartRateProfile
import panko.core.PoseEngine
import panko.core.SleepHabits

/** The settings the analysis needs, as one immutable snapshot (so a screen never sees half an edit). */
data class UserSettings(
    /** Null until you enter them; the ring still gets a sensible default. */
    val age: Int? = null,
    val male: Boolean = true,
    val heightCm: Int? = null,
    val weightKg: Int? = null,
    val stepGoal: Int = 8000,
    val sleepNeedMin: Int = SleepHabits.DEFAULT_NEED_MIN,
    val heartRateProfile: HeartRateProfile = HeartRateProfile.DEFAULT,
    val batteryGuard: Boolean = true,
    /** Night window in minutes after midnight; heart rate uses the night interval inside it. */
    val nightStartMin: Int = 22 * 60,
    val nightEndMin: Int = 8 * 60,
    val nudgesOn: Boolean = true,
    val nudgeStartMin: Int = 9 * 60,
    val nudgeEndMin: Int = 20 * 60,
    /** What Today calls you. Optional. */
    val name: String? = null,
    /** The step goal follows your usual days and how ready you are ([panko.core.StepGoal]); off = [stepGoal] as set. */
    val adaptiveGoal: Boolean = true,
    /** Rest mode ([panko.core.RestMode]): no step goal, no move reminders. */
    val restMode: Boolean = false,
    /** The morning brief ([panko.core.MorningBrief]): one notification once last night is in. Replaces the morning note. */
    val morningBrief: Boolean = true,
    /** Caffeine ([panko.core.Caffeine]): half-life in hours and the mg of each quick drink. */
    val caffeineHalfLifeH: Int = panko.core.Caffeine.DEFAULT_HALF_LIFE_H,
    val coffeeMg: Int = panko.core.Caffeine.Drink.COFFEE.defaultMg,
    val teaMg: Int = panko.core.Caffeine.Drink.TEA.defaultMg,
    val energyDrinkMg: Int = panko.core.Caffeine.Drink.ENERGY.defaultMg,
    /** Bank sleep before this day (epoch day; 0 = off): the bedtime window moves earlier the nights before ([panko.core.SleepBank]). */
    val bankUntilDay: Long = 0,
    /** Ready tuned to how you feel ([panko.core.ReadinessTuning.Tuning.encode]); null = plain Ready. */
    val readinessTuning: String? = null,
    /** Answers to "How do you feel?" before this (UTC seconds) no longer count: set when you reset the tuning. */
    val tuneResetUtc: Long = 0,
) {
    fun caffeineMg(d: panko.core.Caffeine.Drink): Int = when (d) {
        panko.core.Caffeine.Drink.COFFEE -> coffeeMg
        panko.core.Caffeine.Drink.TEA -> teaMg
        panko.core.Caffeine.Drink.ENERGY -> energyDrinkMg
    }

    val profileComplete: Boolean get() = age != null && heightCm != null && weightKg != null
}

/** Everything the screens show from settings, published as one value whenever you change something. */
data class AppSettings(
    val user: UserSettings = UserSettings(),
    val ringName: String? = null,
    val ringAddress: String? = null,
    /** Names you gave your rings, by address ([panko.core.RingNames]). */
    val ringNames: Map<String, String> = emptyMap(),
    /** The colour of each ring, by address: what you picked, or what its box number said when you chose it. */
    val ringColours: Map<String, String> = emptyMap(),
    val demoRing: Boolean = false,
    val shortVideo: Boolean = false,
    val overnightMotion: Boolean = false,
    val gesturesOn: Boolean = false,
    val calibrated: Boolean = false,
    val gestureActions: Map<PoseEngine.Command, String> = emptyMap(),
    val streamRate: Int = 1,
    val enterPct: Int = 45,
    val settleMs: Int = 150,
    val gestureIdleOffMin: Int = 15,
    val vibrateOnWake: Boolean = true,
    val broadcastGestures: Boolean = false,
    val knockOn: Boolean = false,
    val palmKnockToggle: Boolean = true,
    val knockToConfirm: Boolean = true,
    val remoteOn: Boolean = false,
    val autoTvPreset: Boolean = true,
    /** The preset the gestures match, or null when they're your own. */
    val preset: panko.app.ring.GesturePresets.Preset? = panko.app.ring.GesturePresets.Preset.MUSIC,
    val hasSavedActions: Boolean = false,
    val doubleKnockOn: Boolean = false,
    /** "SYSTEM", "LIGHT" or "DARK". */
    val theme: String = "SYSTEM",
    /** Things move on screen (the water in the ring, pages sliding, the intro); off shows every change at once. */
    val animations: Boolean = true,
    /** Write heart rate, sleep and the rest to Android Health Connect after each sync ([HealthConnectSync]). */
    val healthConnect: Boolean = false,
    /** The last Health Connect write, for the settings line. */
    val healthConnectStatus: String? = null,
    /** Knocks answer a ringing call and the camera ([panko.app.ring.ContextGestures]). Off by default. */
    val contextKnocks: Boolean = false,
    /** Unused: declining a call isn't possible for an app that isn't the phone app. Kept so old settings still read. */
    val declineCalls: Boolean = false,
    /** Automatic presets by app or Bluetooth host ([panko.core.PresetRules]). Off by default. */
    val presetRulesOn: Boolean = false,
    val presetRules: List<panko.core.PresetRules.Rule> = emptyList(),
    /** Two knocks within this many ms are a double knock (tuned by Practice). */
    val doubleKnockMs: Int = 600,
    /** Smart alarm ([panko.app.alarm.WakeAlarm]): off by default; latest wake time, window and days (bit 0 = Monday). */
    val smartAlarmOn: Boolean = false,
    val smartAlarmMin: Int = 7 * 60,
    val smartAlarmWindow: Int = 30,
    val smartAlarmDays: Int = 0x1f,
    /** The deadline (UTC seconds) of the last alarm dismissed, so "Next" skips it. Bookkeeping. */
    val alarmHandledUtc: Long = 0,
    /** Screen time around sleep through Usage Access ([ScreenTimeRecorder]); off by default. */
    val screenTime: Boolean = false,
    /** A notification when the phone is still in use 15 minutes into the bedtime window; off by default. */
    val screenNudge: Boolean = false,
    /** One notification 30–45 minutes before the bedtime window opens ([panko.core.WindDown]); off by default. */
    val windDownNudge: Boolean = false,
    /** Sleep automations ([panko.app.ring.SleepAutomations]), each off by default. */
    val autoPauseMedia: Boolean = false,
    val autoRemotePause: Boolean = false,
    val autoDnd: Boolean = false,
    val autoBroadcast: Boolean = false,
    /** Roll to adjust ([panko.core.RollDial]); off by default. */
    val rollDial: Boolean = false,
    /** The automatic update check ([UpdateCheck]): on by default; the newer version it found, if any, and its page. */
    val updateCheck: Boolean = true,
    val updateLatest: String? = null,
    val updateUrl: String? = null,
    /** First run ([panko.app.ui.FirstRun]): the intro has played, and the setup wizard is finished or skipped. */
    val introSeen: Boolean = true,
    val setupDone: Boolean = true,
) {
    val hasRing: Boolean get() = ringAddress != null || demoRing
    /** The name you gave the chosen ring, if you gave it one. */
    val ringNickname: String? get() = panko.core.RingNames.of(ringNames, ringAddress)
    /** What to call the chosen ring: your name for it, else the name it advertised when you chose it. */
    val ringLabel: String? get() = ringNickname ?: ringName
    /**
     * The colour to draw the chosen ring in: the one kept for its address, else the one its factory name says
     * ("Anko43796298" is a silver ring), else black, the colour most of these rings are.
     */
    val ringColour: panko.core.RingCatalog.Colour get() =
        panko.core.RingNames.of(ringColours, ringAddress)?.let { saved -> panko.core.RingCatalog.Colour.entries.firstOrNull { it.name == saved } }
            ?: panko.core.RingCatalog.fromName(ringName)?.colour
            ?: panko.core.RingCatalog.Colour.BLACK
}

/**
 * Settings live in SharedPreferences "panko"; only those keys notify the UI. The service's own bookkeeping (last
 * sync, last interval sent, …) lives in "panko-state", so it can change every few minutes without disturbing screens.
 */
class Prefs(ctx: Context) : panko.app.ring.SessionPrefs, panko.app.ring.SensorPrefs {
    private val p: SharedPreferences = ctx.getSharedPreferences("panko", Context.MODE_PRIVATE)
    private val s: SharedPreferences = ctx.getSharedPreferences("panko-state", Context.MODE_PRIVATE)

    init { migrateBookkeeping(); stampFirstRun() }

    /**
     * The intro and setup are for new installs: an install that already has a ring, a profile or the simulated ring
     * (everyone from before the wizard existed) counts as set up, once, so an update never shows it to them.
     */
    private fun stampFirstRun() {
        if (p.contains("setupDone")) return
        val existing = p.contains("ringAddress") || p.contains("age") || p.contains("userName") || p.getBoolean("demoRing", false) ||
            s.contains("lastSyncUtc")
        p.edit().putBoolean("setupDone", existing).putBoolean("introSeen", existing).apply()
    }

    var introSeen: Boolean get() = bool("introSeen", true); set(v) = p.edit().putBoolean("introSeen", v).apply()
    var setupDone: Boolean get() = bool("setupDone", true); set(v) { p.edit().putBoolean("setupDone", v).commit() } // read right after a restart

    private fun int(k: String, d: Int) = p.getInt(k, d)
    private fun intOrNull(k: String) = if (p.contains(k)) p.getInt(k, 0) else null
    private fun bool(k: String, d: Boolean) = p.getBoolean(k, d)
    private fun str(k: String): String? = p.getString(k, null)

    override var ringAddress: String?
        get() = str("ringAddress"); set(v) = p.edit().putString("ringAddress", v).apply()
    override var ringName: String?
        get() = str("ringName"); set(v) = p.edit().putString("ringName", v).apply()
    override var provenRing: String?
        get() = str("provenRing"); set(v) { if (v != str("provenRing")) p.edit().putString("provenRing", v).apply() }
    /** Names you gave your rings, by address; they stay when a ring is forgotten. */
    var ringNames: Map<String, String>
        get() = panko.core.RingNames.decode(str("ringNames"))
        set(v) = p.edit().putString("ringNames", panko.core.RingNames.encode(v)).apply()
    /** Calls the ring at [address] [name]; an empty name goes back to the ring's own. */
    fun nameRing(address: String, name: String?) { ringNames = panko.core.RingNames.with(ringNames, address, name) }
    /** The colour of each ring, by address; like the names, they stay when a ring is forgotten. */
    var ringColours: Map<String, String>
        get() = panko.core.RingNames.decode(str("ringColours"))
        set(v) = p.edit().putString("ringColours", panko.core.RingNames.encode(v)).apply()
    fun colourRing(address: String, colour: panko.core.RingCatalog.Colour) {
        ringColours = panko.core.RingNames.with(ringColours, address, colour.name)
    }
    /** User wants the service to keep the ring connected. */
    override var keepConnected: Boolean
        get() = bool("keepConnected", true); set(v) = p.edit().putBoolean("keepConnected", v).apply()
    /** Use the built-in simulated ring instead of Bluetooth (for trying Panko without a ring). */
    override var demoRing: Boolean
        get() = bool("demoRing", false); set(v) { p.edit().putBoolean("demoRing", v).commit() } // read again right after a restart

    // profile and goals; the ring gets a default until you enter your own
    var userName: String? get() = p.getString("userName", null)?.takeIf { it.isNotBlank() }
        set(v) = p.edit().apply { if (v.isNullOrBlank()) remove("userName") else putString("userName", v.trim().take(30)) }.apply()
    var age: Int? get() = intOrNull("age"); set(v) = p.edit().apply { if (v == null) remove("age") else putInt("age", v) }.apply()
    override var male: Boolean get() = bool("male", true); set(v) = p.edit().putBoolean("male", v).apply()
    var heightCm: Int? get() = intOrNull("heightCm"); set(v) = p.edit().apply { if (v == null) remove("heightCm") else putInt("heightCm", v) }.apply()
    var weightKg: Int? get() = intOrNull("weightKg"); set(v) = p.edit().apply { if (v == null) remove("weightKg") else putInt("weightKg", v) }.apply()
    override val ageOrDefault: Int get() = age ?: 30
    override val heightOrDefault: Int get() = heightCm ?: 175
    override val weightOrDefault: Int get() = weightKg ?: 75
    override var stepGoal: Int get() = int("stepGoal", 8000); set(v) = p.edit().putInt("stepGoal", v).apply()
    var sleepNeedMin: Int get() = int("sleepNeedMin", SleepHabits.DEFAULT_NEED_MIN); set(v) = p.edit().putInt("sleepNeedMin", v).apply()

    // heart rate and battery
    override var heartRateProfile: HeartRateProfile
        get() = HeartRateProfile.byName(str("hrProfile")); set(v) = p.edit().putString("hrProfile", v.name).apply()
    override var batteryGuard: Boolean get() = bool("batteryGuard", true); set(v) = p.edit().putBoolean("batteryGuard", v).apply()
    override var movingReadings: Boolean get() = bool("movingReadings", false); set(v) = p.edit().putBoolean("movingReadings", v).apply()
    override var continuousHeart: Boolean get() = bool("continuousHeart", false); set(v) = p.edit().putBoolean("continuousHeart", v).apply()
    override var autoHrEnabled: Boolean get() = bool("autoHr", true); set(v) = p.edit().putBoolean("autoHr", v).apply()
    override var nightStartMin: Int get() = int("nightStart", 22 * 60); set(v) = p.edit().putInt("nightStart", v).apply()
    override var nightEndMin: Int get() = int("nightEnd", 8 * 60); set(v) = p.edit().putInt("nightEnd", v).apply()
    /** Overnight mode: stream the accelerometer during the night window for sharper wake detection (costs ring battery). */
    override var overnightMotion: Boolean get() = bool("overnightMotion", false); set(v) = p.edit().putBoolean("overnightMotion", v).apply()

    // nudges
    /** What you set. Move reminders are also quiet while rest mode is on: see [nudgesOn]. */
    var nudgesSet: Boolean get() = bool("nudgesOn", true); set(v) = p.edit().putBoolean("nudgesOn", v).apply()
    override val nudgesOn: Boolean get() = nudgesSet && !restMode
    var adaptiveGoal: Boolean get() = bool("adaptiveGoal", true); set(v) = p.edit().putBoolean("adaptiveGoal", v).apply()
    var restMode: Boolean get() = bool("restMode", false); set(v) = p.edit().putBoolean("restMode", v).apply()
    /** The morning brief; until it's set, whatever the old morning note was set to (that key goes on the first change). */
    var morningBrief: Boolean get() = if (p.contains("morningBrief")) bool("morningBrief", true) else bool("morningNote", true)
        set(v) = p.edit().putBoolean("morningBrief", v).remove("morningNote").apply()
    var healthConnect: Boolean get() = bool("healthConnect", false); set(v) = p.edit().putBoolean("healthConnect", v).apply()
    /** Written to the settings file on purpose: the settings line shows it. */
    var healthConnectStatus: String? get() = str("healthConnectStatus"); set(v) = p.edit().putString("healthConnectStatus", v).apply()
    var nudgeStartMin: Int get() = int("nudgeStart", 9 * 60); set(v) = p.edit().putInt("nudgeStart", v).apply()
    var nudgeEndMin: Int get() = int("nudgeEnd", 20 * 60); set(v) = p.edit().putInt("nudgeEnd", v).apply()

    override var shortVideo: Boolean get() = bool("shortVideo", false); set(v) = p.edit().putBoolean("shortVideo", v).apply()

    // gestures
    override var gesturesOn: Boolean get() = bool("gesturesOn", false); set(v) = p.edit().putBoolean("gesturesOn", v).apply()
    /** 0 = stock (~1 Hz), 1 = 20 Hz (V116+), 2 = 50 Hz (V117+). */
    override var streamRate: Int get() = int("streamRate", 1); set(v) = p.edit().putInt("streamRate", v).apply()
    var calibration: String? get() = str("calibration"); set(v) = p.edit().putString("calibration", v).apply()
    override var gestureIdleOffMin: Int get() = int("gestureIdleOff", 15); set(v) = p.edit().putInt("gestureIdleOff", v).apply()
    override var vibrateOnWake: Boolean get() = bool("vibrateOnWake", true); set(v) = p.edit().putBoolean("vibrateOnWake", v).apply()
    /** Also broadcast each gesture as `panko.GESTURE` for automation apps (any app can receive it). */
    override var knockOn: Boolean get() = bool("knockOn", false); set(v) = p.edit().putBoolean("knockOn", v).apply()
    override var palmKnockToggle: Boolean get() = bool("palmKnockToggle", true); set(v) = p.edit().putBoolean("palmKnockToggle", v).apply()
    override var knockToConfirm: Boolean get() = bool("knockToConfirm", true); set(v) = p.edit().putBoolean("knockToConfirm", v).apply()
    override var doubleKnockOn: Boolean get() = bool("doubleKnockOn", false); set(v) = p.edit().putBoolean("doubleKnockOn", v).apply()
    /** Panko presents itself as a Bluetooth remote; [remoteHost] is the TV or computer it last connected to. */
    var remoteOn: Boolean get() = bool("remoteOn", false); set(v) = p.edit().putBoolean("remoteOn", v).apply()
    /** Switch gestures to the TV-remote preset while the Bluetooth remote is connected, and back after. */
    var autoTvPreset: Boolean get() = bool("autoTvPreset", true); set(v) = p.edit().putBoolean("autoTvPreset", v).apply()
    var remoteHost: String? get() = s.getString("remoteHost", null); set(v) = s.edit().putString("remoteHost", v).apply()
    /** The gesture actions as they were before the TV-remote preset, as "COMMAND=action;…", to put them back. */
    var savedActions: String? get() = p.getString("savedActions", null); set(v) = p.edit().putString("savedActions", v).apply()
    /** The first calibration's thermometer pairs; moved into the database once (see [TempCalibration]). */
    var tempCalibration: TempCalibration
        get() = TempCalibration.decode(p.getString("tempCalibration", null))
        set(v) = p.edit().putString("tempCalibration", v.encode()).apply()
    var theme: String get() = p.getString("theme", "SYSTEM") ?: "SYSTEM"; set(v) = p.edit().putString("theme", v).apply()
    var animations: Boolean get() = bool("animations", true); set(v) = p.edit().putBoolean("animations", v).apply()
    var broadcastGestures: Boolean get() = bool("broadcastGestures", false); set(v) = p.edit().putBoolean("broadcastGestures", v).apply()
    // context-aware gestures (calls, camera, automatic presets)
    var contextKnocks: Boolean get() = bool("contextKnocks", false); set(v) = p.edit().putBoolean("contextKnocks", v).apply()
    var declineCalls: Boolean get() = bool("declineCalls", false); set(v) = p.edit().putBoolean("declineCalls", v).apply()
    var presetRulesOn: Boolean get() = bool("presetRulesOn", false); set(v) = p.edit().putBoolean("presetRulesOn", v).apply()
    /** Your rules; until you change them, the reader and short-video apps ([panko.core.PresetRules.defaults]). */
    var presetRules: List<panko.core.PresetRules.Rule>
        get() = str("presetRules")?.let { panko.core.PresetRules.decode(it) } ?: panko.core.PresetRules.defaults()
        set(v) = p.edit().putString("presetRules", panko.core.PresetRules.encode(v)).apply()
    var settleMs: Int get() = int("settleMs", 150); set(v) = p.edit().putInt("settleMs", v).apply()
    var enterPct: Int get() = int("enterPct", 45); set(v) = p.edit().putInt("enterPct", v).apply()
    // smart alarm
    var smartAlarmOn: Boolean get() = bool("smartAlarmOn", false); set(v) = p.edit().putBoolean("smartAlarmOn", v).apply()
    var smartAlarmMin: Int get() = int("smartAlarmMin", 7 * 60); set(v) = p.edit().putInt("smartAlarmMin", v).apply()
    var smartAlarmWindow: Int get() = int("smartAlarmWindow", 30); set(v) = p.edit().putInt("smartAlarmWindow", v).apply()
    var smartAlarmDays: Int get() = int("smartAlarmDays", 0x1f); set(v) = p.edit().putInt("smartAlarmDays", v).apply()
    /** The alarm set now (UTC seconds of its latest wake time), 0 for none, and the snoozes used on it. Bookkeeping. */
    var alarmDeadlineUtc: Long get() = s.getLong("alarmDeadlineUtc", 0); set(v) { s.edit().putLong("alarmDeadlineUtc", v).commit() }
    var alarmWindowMin: Int get() = s.getInt("alarmWindowMin", 30); set(v) { s.edit().putInt("alarmWindowMin", v).commit() }
    var alarmSnoozeUntilMs: Long get() = s.getLong("alarmSnoozeUntilMs", 0); set(v) { s.edit().putLong("alarmSnoozeUntilMs", v).commit() }
    var alarmSnoozes: Int get() = s.getInt("alarmSnoozes", 0); set(v) { s.edit().putInt("alarmSnoozes", v).commit() }
    /** The latest wake time (UTC seconds) of the last alarm dismissed or given up on: scheduling looks past it. */
    /** The preset automatic presets put in place, "PRESET|KIND", or null: put back after a restart too. Bookkeeping. */
    var autoPresetApplied: String? get() = s.getString("autoPresetApplied", null); set(v) { s.edit().putString("autoPresetApplied", v).apply() }
    var alarmHandledUtc: Long get() = s.getLong("alarmHandledUtc", 0); set(v) { s.edit().putLong("alarmHandledUtc", v).commit() }
    override var doubleKnockMs: Int get() = int("doubleKnockMs", 600); set(v) = p.edit().putInt("doubleKnockMs", v).apply()
    /** Roll to adjust: a knock at rest grabs a knob that turning the hand turns. Off by default. */
    override var rollDial: Boolean get() = bool("rollDial", false); set(v) = p.edit().putBoolean("rollDial", v).apply()
    override fun dialActions(): Pair<String, String>? = panko.app.ring.RollKnob.targets(panko.app.ring.GesturePresets.current(this))
    // screen time around sleep
    var screenTime: Boolean get() = bool("screenTime", false); set(v) = p.edit().putBoolean("screenTime", v).apply()
    var screenNudge: Boolean get() = bool("screenNudge", false); set(v) = p.edit().putBoolean("screenNudge", v).apply()
    var windDownNudge: Boolean get() = bool("windDownNudge", false); set(v) = p.edit().putBoolean("windDownNudge", v).apply()
    var updateCheck: Boolean get() = bool("updateCheck", true); set(v) = p.edit().putBoolean("updateCheck", v).apply()
    var updateLatest: String? get() = str("updateLatest"); set(v) = p.edit().putString("updateLatest", v).apply()
    var updateUrl: String? get() = str("updateUrl"); set(v) = p.edit().putString("updateUrl", v).apply()
    var updateLastCheckMs: Long get() = s.getLong("updateLastCheckMs", 0); set(v) = s.edit().putLong("updateLastCheckMs", v).apply()
    var updateNotified: String? get() = s.getString("updateNotified", null); set(v) = s.edit().putString("updateNotified", v).apply()
    /** The evening (epoch day) the wind-down nudge was last sent. Bookkeeping. */
    var windDownDay: Long get() = s.getLong("windDownDay", 0); set(v) = s.edit().putLong("windDownDay", v).apply()
    /** When "Start wind-down" turned Do Not Disturb on (UTC seconds; 0 = not pending). Bookkeeping. */
    var windDownDndUtc: Long get() = s.getLong("windDownDndUtc", 0); set(v) = s.edit().putLong("windDownDndUtc", v).apply()
    /** The evening (epoch day) the screen nudge was last sent. Bookkeeping. */
    var screenNudgeDay: Long get() = s.getLong("screenNudgeDay", 0); set(v) = s.edit().putLong("screenNudgeDay", v).apply()
    // sleep automations, all off by default
    var autoPauseMedia: Boolean get() = bool("autoPauseMedia", false); set(v) = p.edit().putBoolean("autoPauseMedia", v).apply()
    var autoRemotePause: Boolean get() = bool("autoRemotePause", false); set(v) = p.edit().putBoolean("autoRemotePause", v).apply()
    var autoDnd: Boolean get() = bool("autoDnd", false); set(v) = p.edit().putBoolean("autoDnd", v).apply()
    var autoBroadcast: Boolean get() = bool("autoBroadcast", false); set(v) = p.edit().putBoolean("autoBroadcast", v).apply()
    val anyAutomation: Boolean get() = autoPauseMedia || autoRemotePause || autoDnd || autoBroadcast
    /** Bookkeeping for the automations: the live sleep and ring-wear states, and whether Panko turned Do Not Disturb on. */
    var liveSleepState: String? get() = s.getString("liveSleepState", null); set(v) = s.edit().putString("liveSleepState", v).apply()
    var ringWearState: String? get() = s.getString("ringWearState", null); set(v) = s.edit().putString("ringWearState", v).apply()
    var autoDndSet: Boolean get() = s.getBoolean("autoDndSet", false); set(v) = s.edit().putBoolean("autoDndSet", v).apply()
    // caffeine
    var caffeineHalfLifeH: Int get() = int("caffeineHalfLifeH", panko.core.Caffeine.DEFAULT_HALF_LIFE_H)
        set(v) = p.edit().putInt("caffeineHalfLifeH", v.coerceIn(panko.core.Caffeine.MIN_HALF_LIFE_H, panko.core.Caffeine.MAX_HALF_LIFE_H)).apply()
    fun caffeineMg(d: panko.core.Caffeine.Drink): Int = int("caffeineMg_" + d.name, d.defaultMg)
    fun setCaffeineMg(d: panko.core.Caffeine.Drink, mg: Int) = p.edit().putInt("caffeineMg_" + d.name, mg.coerceIn(5, 500)).apply()

    /** Ready tuned to how you feel, refitted after each answer; null until there are enough answers. */
    var readinessTuning: String? get() = str("readinessTuning"); set(v) = p.edit().apply { if (v == null) remove("readinessTuning") else putString("readinessTuning", v) }.apply()
    var tuneResetUtc: Long get() = p.getLong("tuneResetUtc", 0); set(v) = p.edit().putLong("tuneResetUtc", v).apply()

    /** Bank sleep before this day (epoch day), 0 = off. */
    var bankUntilDay: Long get() = p.getLong("bankUntilDay", 0); set(v) = p.edit().putLong("bankUntilDay", v).apply()

    override fun action(cmd: PoseEngine.Command): String = p.getString("act_" + cmd.name, Actions.defaultFor(cmd)) ?: Actions.NONE
    fun setAction(cmd: PoseEngine.Command, id: String) = p.edit().putString("act_" + cmd.name, id).apply()

    val isCalibrated: Boolean get() = PoseEngine.decode(calibration).keys.containsAll(PoseEngine.Pose.values().toList())

    override fun applyTo(engine: PoseEngine) {
        engine.calibration = PoseEngine.decode(calibration)
        engine.settleMs = settleMs.toLong()
        engine.enterFrac = enterPct / 100.0
        engine.stayFrac = (enterPct - 10).coerceAtLeast(10) / 100.0
    }

    // ---- service bookkeeping (not settings; never notifies the UI) ----------------------------

    /** UTC seconds up to which minute history is complete (end of the last finished day-0 pass). */
    override var historyCompleteUtc: Long get() = s.getLong("historyCompleteUtc", 0); set(v) { s.edit().putLong("historyCompleteUtc", v).commit() }
    override var chargeState: String? get() = s.getString("chargeState", null); set(v) { s.edit().putString("chargeState", v).apply() }
    override var linkDrops: String? get() = s.getString("linkDrops", null); set(v) { s.edit().putString("linkDrops", v).apply() }
    override var syncLedger: String? get() = s.getString("syncLedger", null); set(v) { s.edit().putString("syncLedger", v).commit() }
    override var lastHistoryUtc: Long get() = s.getLong("lastHistoryUtc", 0); set(v) = s.edit().putLong("lastHistoryUtc", v).apply()
    override var lastSyncUtc: Long get() = s.getLong("lastSyncUtc", 0); set(v) = s.edit().putLong("lastSyncUtc", v).apply()
    override var lastSentHrInterval: Int get() = s.getInt("lastSentHrInterval", -1); set(v) = s.edit().putInt("lastSentHrInterval", v).apply()
    override var lowBatteryWarned: Boolean get() = s.getBoolean("lowBatteryWarned", false); set(v) = s.edit().putBoolean("lowBatteryWarned", v).apply()
    /** The time zone the ring's clock was last set in, and when Panko last moved it to another zone. */
    override var ringZoneId: String? get() = s.getString("ringZoneId", null); set(v) { s.edit().putString("ringZoneId", v).commit() }
    override var ringZoneChangedUtc: Long get() = s.getLong("ringZoneChangedUtc", 0); set(v) { s.edit().putLong("ringZoneChangedUtc", v).commit() }
    override var ringClockSetUtc: Long get() = s.getLong("ringClockSetUtc", 0); set(v) = s.edit().putLong("ringClockSetUtc", v).apply()
    override var ringOffsetS: Int get() = s.getInt("ringOffsetS", Int.MIN_VALUE); set(v) = s.edit().putInt("ringOffsetS", v).apply()
    /** The day (epoch day) the morning note was last decided, sent or not. */
    var morningNoteDay: Long get() = s.getLong("morningNoteDay", 0); set(v) = s.edit().putLong("morningNoteDay", v).apply()
    /** Health Connect has everything up to here (UTC seconds); 0 = nothing written yet. */
    var healthConnectUntilUtc: Long get() = s.getLong("healthConnectUntilUtc", 0); set(v) = s.edit().putLong("healthConnectUntilUtc", v).apply()
    /** When Health Connect was last written (UTC seconds), so a burst of syncs writes once. */
    var healthConnectRunUtc: Long get() = s.getLong("healthConnectRunUtc", 0); set(v) = s.edit().putLong("healthConnectRunUtc", v).apply()
    /** One-off repairs already made (see PankoApp.repairs). */
    var repairsDone: Int get() = s.getInt("repairsDone", 0); set(v) = s.edit().putInt("repairsDone", v).apply()
    override var restNextSeq: Long get() = s.getLong("restNextSeq", 0); set(v) = s.edit().putLong("restNextSeq", v).apply()

    /** Builds before 0.2 kept bookkeeping with the settings; move it once. */
    private fun migrateBookkeeping() {
        if (s.getBoolean("migrated", false)) return
        val e = s.edit()
        if (p.contains("historyCompleteUtc")) e.putLong("historyCompleteUtc", p.getLong("historyCompleteUtc", 0))
        if (p.contains("lastSyncUtc")) e.putLong("lastSyncUtc", p.getLong("lastSyncUtc", 0))
        e.putBoolean("migrated", true).apply()
        p.edit().remove("historyCompleteUtc").remove("lastSyncUtc").remove("lastSentHrInterval").remove("lowBatteryWarned")
            .remove("dayHrInterval").remove("nightHrInterval").apply()
    }

    // ---- snapshots ------------------------------------------------------------------------------

    fun settings() = UserSettings(age, male, heightCm, weightKg, stepGoal, sleepNeedMin, heartRateProfile, batteryGuard,
        nightStartMin, nightEndMin, nudgesSet, nudgeStartMin, nudgeEndMin, userName, adaptiveGoal, restMode, morningBrief,
        caffeineHalfLifeH = caffeineHalfLifeH, coffeeMg = caffeineMg(panko.core.Caffeine.Drink.COFFEE),
        teaMg = caffeineMg(panko.core.Caffeine.Drink.TEA), energyDrinkMg = caffeineMg(panko.core.Caffeine.Drink.ENERGY),
        bankUntilDay = bankUntilDay, readinessTuning = readinessTuning, tuneResetUtc = tuneResetUtc)

    fun snapshot() = AppSettings(
        user = settings(), ringName = ringName, ringAddress = ringAddress, ringNames = ringNames, ringColours = ringColours, demoRing = demoRing, shortVideo = shortVideo,
        overnightMotion = overnightMotion, gesturesOn = gesturesOn, calibrated = isCalibrated,
        gestureActions = PoseEngine.Command.values().associateWith { action(it) }, streamRate = streamRate, enterPct = enterPct,
        settleMs = settleMs, gestureIdleOffMin = gestureIdleOffMin, vibrateOnWake = vibrateOnWake, broadcastGestures = broadcastGestures,
        theme = theme, animations = animations, knockOn = knockOn, doubleKnockOn = doubleKnockOn, palmKnockToggle = palmKnockToggle, knockToConfirm = knockToConfirm, remoteOn = remoteOn, autoTvPreset = autoTvPreset,
        preset = panko.app.ring.GesturePresets.current(this), hasSavedActions = savedActions != null,
        healthConnect = healthConnect, healthConnectStatus = healthConnectStatus,
        contextKnocks = contextKnocks, declineCalls = declineCalls, presetRulesOn = presetRulesOn, presetRules = presetRules,
        doubleKnockMs = doubleKnockMs,
        smartAlarmOn = smartAlarmOn, smartAlarmMin = smartAlarmMin, smartAlarmWindow = smartAlarmWindow, smartAlarmDays = smartAlarmDays,
        alarmHandledUtc = alarmHandledUtc,
        screenTime = screenTime, screenNudge = screenNudge, windDownNudge = windDownNudge,
        autoPauseMedia = autoPauseMedia, autoRemotePause = autoRemotePause, autoDnd = autoDnd, autoBroadcast = autoBroadcast,
        rollDial = rollDial,
        updateCheck = updateCheck, updateLatest = updateLatest, updateUrl = updateUrl,
        introSeen = introSeen, setupDone = setupDone,
    )

    /** Calls [l] after any settings change (bookkeeping never triggers it). Keep the returned listener to remove it. */
    fun onChange(l: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> l() }.also { p.registerOnSharedPreferenceChangeListener(it) }

    fun removeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = p.unregisterOnSharedPreferenceChangeListener(l)
}
