package panko.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import panko.app.ring.RingService
import panko.app.ring.RingTransport
import panko.core.Workout

/**
 * Panko starts. The real application class, the real view model and the real ring service are created the way
 * Android creates them (on Robolectric), with the simulated ring. Build 155 crashed on every launch because a
 * property was read before it existed; nothing on the JVM built these classes, so no test could notice. These do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PankoApp::class)
class StartupTest {
    private val app: PankoApp get() = ApplicationProvider.getApplicationContext()

    /** Runs the main thread and moves Robolectric's clock on, so timers on the ring thread come due too. */
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))

    /** Waits for work on other threads (the IO dispatcher, the ring thread), running the main thread meanwhile. */
    private fun waitFor(what: String, seconds: Int = 20, done: () -> Boolean) {
        val until = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            assertTrue("timed out waiting for $what (${RingService.live.value.let { "${it.link} ${it.linkDetail} ${it.serviceError}" }})", System.currentTimeMillis() < until)
            Thread.sleep(20); idle()
        }
    }

    @After fun tearDown() { runCatching { app.db.close() } }

    @Test fun theAppAndItsScreensStart() {
        assertNotNull(app.db); assertNotNull(app.prefs)
        val vm = MainViewModel(app)
        idle()
        // everything a screen reads at once is there
        assertNotNull(vm.screens.value); assertNotNull(vm.settings.value); assertNotNull(vm.live.value)
        assertTrue(vm.workouts.value.isEmpty())
        assertNull(vm.firmwareOffer.value)
        vm.onResume(); vm.refresh(); vm.checkFirmwareOffer(); idle()
    }

    @Test fun aSavedWorkoutShowsUpAndAWipeRemovesIt() {
        app.db.putWorkout(Workout.Record(kind = Workout.Kind.entries.first(), startUtc = 1_800_000_000, endUtc = 1_800_000_600, points = emptyList(), steps = 12))
        val vm = MainViewModel(app)
        waitFor("the workouts list") { vm.workouts.value.size == 1 }
        vm.wipeAll()
        waitFor("the wipe") { vm.workouts.value.isEmpty() }
        assertTrue(app.db.workouts().isEmpty())
    }

    /** Things you tap keep working when the database can't be written: the failure is logged, the app stays up. */
    @Test fun aFailedWriteFromAScreenDoesNotEndTheApp() {
        val vm = MainViewModel(app)
        idle()
        app.db.close()
        app.deleteDatabase(app.db.databaseName)
        app.getDatabasePath(app.db.databaseName).mkdirs()   // a folder where the file should be: every open fails
        vm.addTag("coffee"); vm.removeTag(1); vm.clearLogs()
        Thread.sleep(500); idle()
        app.getDatabasePath(app.db.databaseName).deleteRecursively()
    }

    @Test fun theRingServiceStartsAndConnectsTheSimulatedRing() {
        app.prefs.demoRing = true
        val controller = Robolectric.buildService(RingService::class.java).create()
        try {
            assertNotNull(RingService.instance)
            waitFor("the simulated ring to connect") { RingService.live.value.link == RingTransport.State.READY }
            waitFor("its battery") { RingService.live.value.battery != null }
            // requests from the screens reach the ring thread and come back
            RingService.instance!!.syncNow()
            RingService.instance!!.readTemperature()
            idle()
            assertNull(RingService.live.value.serviceError)
        } finally {
            controller.destroy()
            app.prefs.demoRing = false
        }
        assertNull(RingService.instance)
        waitFor("the service to let go of the ring") { RingService.live.value.link == RingTransport.State.IDLE }
    }
}
