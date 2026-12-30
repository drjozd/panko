package panko.app

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import panko.app.ui.components.DayRing
import panko.app.ui.components.DayRingModel
import panko.app.ui.components.DropTabs
import panko.app.ui.components.LoopPart
import panko.app.ui.components.RING_WIDTH
import panko.app.ui.components.RingInk
import panko.app.ui.components.RingPart
import panko.app.ui.components.RingStage
import panko.app.ui.components.RingWater
import panko.app.ui.components.dropShape
import panko.app.ui.components.reach
import panko.app.ui.components.touchAt
import panko.app.ui.components.whileShown
import panko.app.ui.theme.PankoTheme
import panko.core.DayShape
import kotlin.math.cos
import kotlin.math.sin

/** The ring under a finger, its water, and pages opening out of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class DayRingTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    /** The empty activity the rule opens has to be known to Android first. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app.packageName, ComponentActivity::class.java.name))
        }
    }).around(compose)

    private val part = RingPart("v", "b", "w", "m")
    private fun shape(sleep: Float, heart: Float, steps: Float) = DayShape.Shape(FloatArray(40) { sleep }, FloatArray(40) { heart }, FloatArray(40) { steps }, -1)
    private fun modelOf(s: DayShape.Shape) = DayRingModel(part, part, part, s, "67", "Ready", "fair")
    private val model = modelOf(shape(0.74f, 1f, 0.89f))

    private fun at(part: LoopPart, x: Float, r: Float = 132f): Offset =
        (RingWater.START.getValue(part) + x * RingWater.SPAN).let { Offset(r * cos(it), r * sin(it)) }

    @Test fun eachThirdBelongsToOneColour() {
        for (p in LoopPart.entries) for (x in listOf(0.01f, 0.5f, 0.99f)) {
            val t = touchAt(at(p, x))!!
            assertEquals(p, t.part); assertEquals(x, t.x, 0.01f)
        }
        assertNull("the middle", touchAt(Offset(10f, 20f))); assertNull("beside it", touchAt(at(LoopPart.HEART, 0.5f, 195f)))
    }

    private fun RingWater.run(seconds: Float, fps: Int = 120) = repeat((seconds * fps).toInt()) { advance(1f / fps) }

    @Test fun waterRunsInAndComesToRestInTheDaysShape() {
        for (fps in listOf(24, 60, 120)) {
            val w = RingWater()
            model.body.copyInto(w.target)
            w.run(0.15f, fps)
            assertTrue("on its way: ${w.body[60]}", w.body[60] in 0.05f..0.9f)
            w.run(10f, fps)
            for (i in 0 until RingWater.N) assertEquals("at $fps frames a second", model.body[i], w.body[i], 0.003f)
            assertTrue("calm again: ${w.height()}", w.height() < 0.2f)
        }
    }

    @Test fun thePartsRunIntoEachOther() {
        val b = modelOf(shape(0.2f, 1f, 0.6f)).body
        assertEquals(0.2f, b[20], 0.001f); assertEquals(1f, b[60], 0.001f); assertEquals(0.6f, b[100], 0.001f)
        for (i in b.indices) assertTrue("no step at $i", kotlin.math.abs(b[i] - b[(i + 1) % b.size]) < 0.25f)
    }

    @Test fun whatWasNotMeasuredIsAnOpening() {
        val m = modelOf(DayShape.Shape(DayShape.none, DayShape.none, FloatArray(40) { 0f }, null))
        assertEquals("steps to come are still part of the day", 40, m.known.count { it })
        val ink = RingInk(m, panko.app.ui.theme.LightPanko)
        assertEquals(listOf(150f to 120f), ink.bands)
        assertEquals(listOf(0f to 360f), RingInk(model, panko.app.ui.theme.LightPanko).bands)
    }

    @Test fun aFingerLiftsTheWaterAndLettingGoSendsWavesOff() {
        val w = RingWater()
        w.finger = LoopPart.HEART to 0.5f
        w.run(0.4f)
        assertTrue("up under the finger: ${w.h[60]}", w.h[60] > 4f)
        assertEquals("none is made", 0f, w.h.average().toFloat(), 0.01f)
        w.finger = null
        val far = w.h[0]; var most = 0f
        repeat(300) { w.advance(1f / 120); most = maxOf(most, kotlin.math.abs(w.h[0] - far)) }
        assertTrue("a wave came all the way round: $most", most > 0.5f)
        w.run(8f)
        assertTrue(w.height() < 0.2f)
    }

    @Test fun aLateFrameDoesNotMakeTheWaterJump() {
        val w = RingWater()
        model.body.copyInto(w.target)
        w.advance(2f)
        assertTrue("${w.body[60]}", w.body[60] < 0.05f)
    }

    @Test fun aDropEndsUpCoveringTheWholePage() {
        val size = androidx.compose.ui.geometry.Size(1080f, 2200f)
        for (o in listOf(Offset(0f, 0f), Offset(540f, 700f), Offset(1080f, 2200f))) {
            val far = reach(o, size, 2.7f)
            var before = -1f
            for (i in 0..50) { val s = dropShape(i / 50f, far, 2.7f); assertTrue(s.inner <= s.outer && s.outer >= before); before = s.outer }
            val s = dropShape(1f, far, 2.7f)
            val corner = kotlin.math.hypot(maxOf(o.x, size.width - o.x), maxOf(o.y, size.height - o.y))
            assertTrue("${s.inner} < $corner", s.inner - 2.1f * s.wobble > corner)
            assertEquals(0f, dropShape(0f, far, 2.7f).outer, 0.01f)
        }
    }

    private var opened: LoopPart? = null
    private var scrolled = 0

    private fun showRing() = compose.setContent {
        PankoTheme(dark = false) {
            val scroll = rememberScrollState()
            scrolled = scroll.value
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                DayRing(model, remember { RingStage() }, { opened = it })
                Box(Modifier.fillMaxWidth().height(1500.dp))
            }
        }
    }

    private fun ring() = compose.onNodeWithContentDescription("Your day as a ring", substring = true)
    private fun TouchInjectionScope.on(part: LoopPart, x: Float) = Offset(center.x, 188f * width / RING_WIDTH) + at(part, x) * (width / RING_WIDTH)

    /** The water never stops moving, so the test moves the clock instead of waiting for it to settle. */
    private fun pass(ms: Long) = compose.mainClock.advanceTimeBy(ms)

    @Test fun aTapOpensTheColour() {
        compose.mainClock.autoAdvance = false
        showRing(); pass(100)
        for (p in LoopPart.entries) {
            opened = null
            ring().performTouchInput { down(on(p, 0.4f)); advanceEventTime(60); up() }
            pass(300)
            assertEquals(p, opened)
        }
    }

    @Test fun slidingAlongReadsAndLettingGoInTheMiddleOpensNothing() {
        compose.mainClock.autoAdvance = false
        showRing(); pass(100)
        ring().performTouchInput { down(on(LoopPart.HEART, 0.5f)); advanceEventTime(300) }
        pass(300)
        ring().performTouchInput { moveTo(on(LoopPart.STEPS, 0.3f)) }
        pass(50)
        ring().performTouchInput { moveTo(center) }
        pass(50)
        ring().performTouchInput { up() }
        pass(300)
        assertNull(opened)
        assertEquals("the page stays put while you read", 0, scrolled)
    }

    @Test fun aQuickSwipeOverTheRingStillScrolls() {
        compose.mainClock.autoAdvance = false
        showRing(); pass(100)
        ring().performTouchInput { down(on(LoopPart.HEART, 0.5f)); for (i in 1..8) moveBy(Offset(0f, -60f), 10); up() }
        pass(500)
        assertNull(opened)
        assertTrue("scrolled $scrolled", scrolled > 200)
    }

    private val tabs = listOf("today", "sleep", "steps", "body", "gestures")
    private val built = HashMap<String, Int>()

    @Test fun changingTabLandsOnTheNewPage() {
        var tab by mutableStateOf("today")
        var live by mutableStateOf(0)
        val stage = RingStage()
        compose.setContent {
            PankoTheme(dark = false) {
                DropTabs(tab, tabs, stage, { it == "today" }, { when (it) { "sleep" -> LoopPart.SLEEP; "body" -> LoopPart.HEART; "steps" -> LoopPart.STEPS; else -> null } }, { 0.5f }) { t, shown ->
                    val now = whileShown(shown) { live }
                    androidx.compose.runtime.SideEffect { built[t] = (built[t] ?: 0) + 1 }
                    Text("page $t $now")
                }
            }
        }
        fun go(to: String) = compose.runOnUiThread { tab = to }
        fun only(page: String) {
            compose.onNodeWithText("page $page", substring = true).assertIsDisplayed()
            for (other in tabs - page) compose.onNodeWithText("page $other", substring = true).assertIsNotDisplayed()
        }
        compose.waitForIdle(); only("today")
        // into a colour, across to another, to a tab that isn't on the ring, back out; then a change of mind mid-flight
        for (next in listOf("sleep", "body", "gestures", "today", "steps")) { go(next); compose.waitForIdle(); only(next) }
        compose.mainClock.autoAdvance = false
        go("sleep"); pass(250); go("body"); pass(250); go("today"); pass(200)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle(); only("today")
        // a page kept behind the one on show isn't worked out again when figures change, and catches up when it is back
        built.clear()
        compose.runOnUiThread { live = 7 }
        compose.waitForIdle()
        compose.onNodeWithText("page today 7").assertIsDisplayed()
        assertEquals(setOf("today"), built.keys)
        go("sleep"); compose.waitForIdle()
        compose.onNodeWithText("page sleep 7").assertIsDisplayed()
    }

    /** While a page closes the ring is drawn larger; the page still has to fall back to where the ring rests. */
    @Test fun aPageFallsBackIntoItsOwnColour() {
        var tab by mutableStateOf("today")
        val stage = RingStage()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PankoTheme(dark = false) {
                DropTabs(tab, listOf("today", "sleep"), stage, { it == "today" }, { if (it == "sleep") LoopPart.SLEEP else null }, { 0.5f }) { t, _ ->
                    if (t == "today") Column(Modifier.fillMaxSize()) { DayRing(model, stage, {}) } else Text("page sleep")
                }
            }
        }
        pass(500)
        val rest = stage.centre!!; val unit = stage.unit
        for (next in listOf("sleep", "today")) {
            compose.runOnUiThread { tab = next }
            repeat(20) { pass(100); assertEquals(rest, stage.centre); assertEquals(unit, stage.unit, 0f) }
        }
    }
}
