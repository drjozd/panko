package panko.app.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import panko.app.R

/**
 * The first-run sound effects: the intro's spray can, pops and chime, and the wizard's tap, ring-found and all-set
 * sounds. All of them are Panko's own, synthesised from scratch (`tools/sfx/sfx.py`), so there is nothing to license.
 *
 * Polite by design: quiet on a phone set to silent or vibrate, played as interface sounds (so they follow the media
 * volume the phone uses for touch sounds), and [muted] can switch them off for the session.
 */
class Sfx(private val ctx: Context) {
    enum class Sound(val res: Int, val volume: Float) {
        SPRAY(R.raw.sfx_spray, 0.55f), POP(R.raw.sfx_pop, 0.7f), CHIME(R.raw.sfx_chime, 0.8f),
        TAP(R.raw.sfx_tap, 0.5f), FOUND(R.raw.sfx_found, 0.75f), DONE(R.raw.sfx_done, 0.8f),
    }

    private val pool = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val ids = HashMap<Sound, Int>()
    private val loaded = HashSet<Int>()
    @Volatile var muted = false

    init {
        pool.setOnLoadCompleteListener { _, id, status -> if (status == 0) synchronized(loaded) { loaded += id } }
        for (s in Sound.values()) ids[s] = pool.load(ctx, s.res, 1)
    }

    /** False when the phone is on silent or vibrate: then Panko makes no sound either. */
    private fun phoneAllowsSound(): Boolean =
        ctx.getSystemService(AudioManager::class.java)?.ringerMode == AudioManager.RINGER_MODE_NORMAL

    /** Waits up to [maxMs] for the sounds to load, so the intro doesn't start ahead of its own soundtrack. */
    suspend fun awaitLoaded(maxMs: Long = 700) {
        var waited = 0L
        while (synchronized(loaded) { loaded.size } < ids.size && waited < maxMs) { delay(25); waited += 25 }
    }

    fun play(s: Sound, rate: Float = 1f) {
        if (muted || !phoneAllowsSound()) return
        val id = ids[s] ?: return
        if (synchronized(loaded) { id !in loaded }) return
        pool.play(id, s.volume, s.volume, 1, 0, rate)
    }

    fun release() = pool.release()
}

/** One [Sfx] for as long as the caller is on screen. */
@Composable
fun rememberSfx(): Sfx {
    val ctx = LocalContext.current
    val sfx = remember { Sfx(ctx.applicationContext) }
    DisposableEffect(sfx) { onDispose { sfx.release() } }
    return sfx
}
