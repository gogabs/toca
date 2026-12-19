package app.toca

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

data class Track(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val folder: String,
    val displayName: String,
    val trackNo: Int,
    val isVideo: Boolean,
) {
    val mediaId: String get() = uri.toString()

    fun toMediaItem(): MediaItem {
        val extras = Bundle().apply { putBoolean(EXTRA_VIDEO, isVideo) }
        val meta = MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(artist.ifBlank { null })
            .setAlbumTitle(album.ifBlank { null })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setExtras(extras)
        if (!isVideo && albumId > 0) {
            meta.setArtworkUri(Uri.parse("content://media/external/audio/albumart/$albumId"))
        }
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(uri)
            .setMediaMetadata(meta.build())
            .build()
    }

    companion object {
        const val EXTRA_VIDEO = "toca.video"
    }
}
