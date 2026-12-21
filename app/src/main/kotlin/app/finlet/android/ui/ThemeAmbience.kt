package app.finlet.android.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale

/** Soft theme-song ambience while Detail is open. */
@Composable
fun ThemeMusicEffect(url: String?) {
    val context = LocalContext.current
    DisposableEffect(url) {
        if (url.isNullOrBlank()) {
            onDispose { }
        } else {
            val player = ExoPlayer.Builder(context).build().apply {
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 0.35f
                setMediaItem(MediaItem.fromUri(url))
                prepare()
                playWhenReady = true
            }
            onDispose {
                player.release()
            }
        }
    }
}

/** Speaks a title once when Read Aloud is active for a kid profile. */
object ReadAloud {
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false

    fun speak(text: String, context: Context? = null) {
        val engine = tts
        if (engine != null && ready) {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "finlet-read-aloud")
            return
        }
        if (context == null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.language = Locale.getDefault()
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "finlet-read-aloud")
            }
        }
    }
}
