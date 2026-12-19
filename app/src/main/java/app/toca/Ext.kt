package app.toca

import android.content.Context
import androidx.media3.common.Player

fun Player.showsPause(): Boolean =
    playWhenReady && playbackState != Player.STATE_ENDED && playbackState != Player.STATE_IDLE

fun Player.togglePlay() {
    when {
        playbackState == Player.STATE_ENDED -> { seekToDefaultPosition(0); play() }
        playbackState == Player.STATE_IDLE -> { prepare(); play() }
        playWhenReady -> pause()
        else -> play()
    }
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
