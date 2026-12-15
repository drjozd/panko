package panko.app

import panko.app.data.Insights
import panko.app.data.SyntheticStore
import panko.app.data.UserSettings
import panko.app.ring.LiveRing
import panko.app.ring.RingTransport
import panko.app.data.AppSettings
import panko.core.HeartRateProfile
import panko.core.ManualReading
import panko.core.PoseEngine
import panko.core.RingEvent
import panko.core.SyntheticLife
import java.time.LocalDate
import java.time.ZoneId

/**
 * Fixed, realistic data for the screenshot tests: four weeks of [SyntheticLife] seen on Tuesday 27 Oct 2026, through
 * the same [Insights] code the app runs. Nothing here is hand-written screen state.
 */
object Fixtures {
    val zone: ZoneId = ZoneId.of("Australia/Sydney")
    val today: LocalDate = LocalDate.of(2026, 10, 27)
    val evening: Long = today.atTime(19, 40).atZone(zone).toEpochSecond()
    val settings = UserSettings(age = 36, heightCm = 170, weightKg = 60, stepGoal = 8000, heartRateProfile = HeartRateProfile.DETAILED)

    private val life = SyntheticLife(zone)

    fun insights(nowUtc: Long = evening, noStepHistory: Set<LocalDate> = emptySet(), typedIn: List<ManualReading> = emptyList()) =
        Insights(SyntheticStore(life, nowUtc, HeartRateProfile.DETAILED, noStepHistory, typedIn = typedIn), zone, settings, nowUtc)

    /**
     * A week of readings typed in from other devices, like a real tester's: ear temperatures against a chip that swings
     * from a cool finger to a warm one, a heart rate, a blood pressure and a weight.
     */
    val typedIn: List<ManualReading> = listOf(
        Triple(6, 8 * 60 + 10, 33.1 to 36.3), Triple(5, 13 * 60 + 5, 36.4 to 36.6), Triple(4, 21 * 60 + 30, 37.6 to 36.8),
        Triple(3, 7 * 60 + 40, 32.2 to 36.2), Triple(2, 16 * 60 + 35, 37.9 to 36.9), Triple(1, 11 * 60, 35.0 to 36.5),
        Triple(0, 16 * 60 + 50, 38.1 to 36.8),
    ).mapIndexed { i, (d, m, p) ->
        ManualReading(i + 1L, today.minusDays(d.toLong()).atStartOfDay(zone).plusMinutes(m.toLong()).toEpochSecond(), ManualReading.Kind.TEMPERATURE,
            p.second, site = ManualReading.Site.EAR, posture = if (d % 2 == 0) ManualReading.Posture.SITTING else ManualReading.Posture.STANDING,
            context = if (d == 4) setOf(ManualReading.Context.ALCOHOL) else if (d == 3) setOf(ManualReading.Context.JUST_WOKE, ManualReading.Context.COLD_HANDS) else emptySet(),
            ringChip = p.first)
    } + listOf(
        ManualReading(20, today.atTime(17, 30).atZone(zone).toEpochSecond(), ManualReading.Kind.BLOOD_PRESSURE, 118.0, 76.0,
            posture = ManualReading.Posture.SITTING, note = "Omron cuff, left arm"),
        ManualReading(21, today.atTime(17, 31).atZone(zone).toEpochSecond(), ManualReading.Kind.HEART_RATE, 64.0, posture = ManualReading.Posture.SITTING),
        ManualReading(22, today.minusDays(1).atTime(7, 15).atZone(zone).toEpochSecond(), ManualReading.Kind.WEIGHT, 60.4,
            context = setOf(ManualReading.Context.JUST_WOKE)),
    )

    val live = LiveRing(
        link = RingTransport.State.READY, battery = 76, charging = false, firmware = "000A002BV114", mac = "02:00:00:AB:CD:EF",
        features = RingEvent.Features(byteArrayOf(0x62, 0xe0.toByte(), 0x07, 0x28, 0x09, 0x0a, 0xfe.toByte(), 0xbb.toByte())),
        lastCommand = PoseEngine.Command.RIGHT, inputOn = true, pose = PoseEngine.Pose.RIGHT, sensorHz = 20.0, streaming = true,
        lastSyncUtc = evening - 240,
        lastHistoryUtc = evening - 240,
    )

    val disconnected = LiveRing(link = RingTransport.State.DISCONNECTED, linkDetail = "Waiting for the ring", lastSyncUtc = evening - 3 * 3600, lastHistoryUtc = evening - 3 * 3600)

    val app = AppSettings(
        user = settings, ringName = "Anko12345678", ringAddress = "02:00:00:AB:CD:EF", gesturesOn = true, calibrated = true,
        gestureActions = mapOf(PoseEngine.Command.LEFT to "media_prev", PoseEngine.Command.RIGHT to "media_next",
            PoseEngine.Command.SELECT to "vol_up", PoseEngine.Command.BACK to "nav_back", PoseEngine.Command.CLICK to "media_play_pause"),
    )
}
