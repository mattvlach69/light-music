package com.matthewvlach.music

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.audio.LightAudioPlayer
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTouchableProgressBar
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

class NowPlayingScreen(host: SealedLightActivity) : MusicScreen(host) {

    @Composable
    override fun Content() {
        val player by Music.playerFlow.collectAsState()
        player?.let { Body(it) }
    }

    @Composable
    private fun Body(player: LightAudioPlayer) {
        val queue by player.queue.collectAsState()
        val index by player.currentMediaItemIndex.collectAsState()
        val playing by player.isPlaying.collectAsState()
        val position by player.positionMs.collectAsState()
        val duration by player.durationMs.collectAsState()
        val library by Music.library.collectAsState()

        val item = queue.getOrNull(index)
        val track = item?.id?.let { id -> library.tracks.firstOrNull { it.path == id } }
        val isPodcast = item?.id?.startsWith(PODCAST_ID_PREFIX) == true
        val episode = if (isPodcast) Podcasts.episodeFor(item?.id) else null
        val speed by Podcasts.speed.collectAsState()
        val books by Audiobooks.books.collectAsState()
        val bookRef = Audiobooks.parseId(item?.id)
        val book = bookRef?.let { (id, _) -> books.firstOrNull { it.id == id } }
        val chapterIndex = book?.chapterAt(bookRef.second, position)
        val chapter = chapterIndex?.let { book.chapters.getOrNull(it) }
        val spoken = isPodcast || bookRef != null

        val rightButton = when {
            spoken -> LightBarButton.Text(formatSpeed(speed), onClick = { Podcasts.cycleSpeed() })
            track != null -> LightBarButton.LightIcon(LightIcons.ADD, onClick = { navigateTo({ AddToPlaylistScreen(it, track) }) })
            else -> null
        }
        val playPause = LightBarButton.LightIcon(
            if (playing) LightIcons.PAUSE else LightIcons.PLAY,
            onClick = { if (playing) player.pause() else player.play() },
        )
        val controls = if (spoken) listOf(
            LightBarButton.LightIcon(LightIcons.SKIP_BACKWARD_FIFTEEN, onClick = {
                player.seekTo((position - 15_000).coerceAtLeast(0))
            }),
            playPause,
            LightBarButton.LightIcon(LightIcons.SKIP_FORWARD_FIFTEEN, onClick = {
                val target = position + 15_000
                player.seekTo(if (duration > 0) target.coerceAtMost(duration - 1_000) else target)
            }),
        ) else listOf(
            LightBarButton.LightIcon(LightIcons.REWIND, onClick = {
                // Like a CD player: restart the song, or go back if near the start.
                if (position > 3_000) player.seekTo(0) else player.skipToPrevious()
            }),
            playPause,
            LightBarButton.LightIcon(LightIcons.FAST_FORWARD, onClick = { player.skipToNext() }),
        )

        // The album cover for the song playing.
        val art by produceState<ImageBitmap?>(null, track?.albumKey) {
            value = track?.let { t -> withContext(Dispatchers.IO) { AlbumArt.load(t) } }
        }

        Frame(
            title = "Now playing",
            onBack = { goBack() },
            right = rightButton,
            bottom = controls,
            volumeFlash = art != null, // with a cover there's no volume bar, so show the level when the side buttons are pressed
        ) {
            if (item == null) {
                Message("Nothing playing.")
                return@Frame
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 1.5f.gridUnitsAsDp()),
                verticalArrangement = Arrangement.Center,
            ) {
                art?.let { cover ->
                    // The cover takes whatever room is left, so the words and controls below always fit.
                    Box(
                        Modifier.weight(1f).fillMaxWidth().padding(top = 0.5f.gridUnitsAsDp(), bottom = 1f.gridUnitsAsDp()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = cover,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxHeight().aspectRatio(1f, matchHeightConstraintsFirst = true),
                        )
                    }
                }
                LightText(
                    text = item.metadata.title.ifBlank { track?.title ?: "Untitled" },
                    variant = LightTextVariant.Heading,
                    maxLines = if (art != null) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
                LightText(
                    text = when {
                        book != null -> chapter?.title.orEmpty()
                        else -> item.metadata.artist ?: track?.artist.orEmpty()
                    },
                    variant = LightTextVariant.Copy,
                    maxLines = if (book != null) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 0.5f.gridUnitsAsDp()).let { m ->
                        // Tap the chapter name to see every chapter.
                        if (book != null) m.lightClickable { navigateTo({ BookScreen(it, book.id) }) } else m
                    },
                )
                LightText(
                    text = when {
                        book != null && chapterIndex != null -> "Chapter ${chapterIndex + 1} of ${book.chapters.size}"
                        isPodcast -> formatDate(episode?.pubDate ?: 0)
                        else -> item.metadata.album ?: track?.album.orEmpty()
                    },
                    variant = LightTextVariant.Copy,
                    lighten = true,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                LightTouchableProgressBar(
                    colors = LightThemeTokens.colors,
                    progress = progress,
                    onValueChange = { f -> if (duration > 0) player.seekTo((f * duration).toLong()) },
                    modifier = Modifier.fillMaxWidth().padding(top = 1.5f.gridUnitsAsDp()),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    LightText(formatTime(position), LightTextVariant.Detail, monospace = true)
                    LightText(
                        when {
                            book != null && chapterIndex != null -> {
                                val end = book.chapterEndMs(chapterIndex).takeIf { it > 0 } ?: duration
                                if (end > 0) "${formatTime((end - position).coerceAtLeast(0))} left in chapter" else ""
                            }
                            isPodcast -> if (duration > 0) "${formatTime(duration - position)} left" else ""
                            else -> "${index + 1} of ${queue.size}"
                        },
                        LightTextVariant.Detail,
                        lighten = true,
                    )
                    LightText(
                        if (duration > 0) formatTime(duration) else "--:--",
                        LightTextVariant.Detail,
                        monospace = true,
                    )
                }
                // With a cover showing, the side buttons handle volume and the cover gets the room.
                if (art == null) VolumeBar(Modifier.padding(top = 2f.gridUnitsAsDp()))
            }
        }
    }
}
