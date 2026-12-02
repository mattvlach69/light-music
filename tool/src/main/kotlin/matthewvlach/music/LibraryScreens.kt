package com.matthewvlach.music

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.audio.LightQueueItem
import com.thelightphone.sdk.ui.LightBarButton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val EMPTY_QUEUE: StateFlow<List<LightQueueItem>> = MutableStateFlow(emptyList())

/** True when the player has something queued (playing or paused). */
@Composable
fun rememberHasQueue(): Boolean {
    val player by Music.playerFlow.collectAsState()
    val queue by (player?.queue ?: EMPTY_QUEUE).collectAsState()
    return queue.isNotEmpty()
}

@InitialScreen
class HomeScreen(host: SealedLightActivity) : MusicScreen(host) {

    override fun willShow() {
        super.willShow()
        Music.refresh(lightContext)
        Podcasts.init(lightContext)
        Audiobooks.refresh(lightContext)
        PhoneSync.autoSync(lightContext)
    }

    @Composable
    override fun Content() {
        val library by Music.library.collectAsState()
        val playlists by Music.playlists.collectAsState()
        val loading by Music.loading.collectAsState()
        val hasQueue = rememberHasQueue()
        val shows by Podcasts.shows.collectAsState()
        val books by Audiobooks.books.collectAsState()
        val syncStatus by PhoneSync.status.collectAsState()
        val syncAlbums by PhoneSync.albums.collectAsState()

        Frame(title = null, onBack = null) {
            val noMusic = !loading && library.tracks.isEmpty()
            RowList {
                if (hasQueue) item {
                    ListRow("Now playing") { navigateTo({ NowPlayingScreen(it) }) }
                }
                if (noMusic) {
                    item {
                        ListRow("No music yet", "Add songs from your computer", dim = true) {}
                    }
                } else {
                    item {
                        ListRow("Artists", plural(library.artists.size, "artist")) {
                            navigateTo({ ArtistsScreen(it) })
                        }
                    }
                    item {
                        ListRow("Albums", plural(library.albums.size, "album")) {
                            navigateTo({ AlbumsScreen(it, artist = null) })
                        }
                    }
                    item {
                        ListRow("Playlists", plural(playlists.size, "playlist")) {
                            navigateTo({ PlaylistsScreen(it) })
                        }
                    }
                    item {
                        ListRow("Songs", if (loading) "Loading…" else plural(library.songs.size, "song")) {
                            navigateTo({ SongsScreen(it, artist = null) })
                        }
                    }
                }
                item {
                    ListRow("From computer", syncStatus.ifEmpty { if (syncAlbums.isEmpty()) "Albums sent from music :-)" else plural(syncAlbums.size, "album") }) {
                        navigateTo({ SyncScreen(it) })
                    }
                }
                item {
                    ListRow("Podcasts", plural(shows.size, "show")) {
                        navigateTo({ PodcastsScreen(it) })
                    }
                }
                item {
                    ListRow("Audiobooks", plural(books.size, "book")) {
                        navigateTo({ AudiobooksScreen(it) })
                    }
                }
            }
        }
    }
}

class ArtistsScreen(host: SealedLightActivity) : MusicScreen(host) {
    @Composable
    override fun Content() {
        val library by Music.library.collectAsState()
        Frame("Artists", onBack = { goBack() }) {
            RowList {
                items(library.artists) { artist ->
                    val n = library.albumsBy(artist).size
                    ListRow(artist, plural(n, "album")) { navigateTo({ ArtistScreen(it, artist) }) }
                }
            }
        }
    }
}

class ArtistScreen(host: SealedLightActivity, private val artist: String) : MusicScreen(host) {
    @Composable
    override fun Content() {
        val library by Music.library.collectAsState()
        val albums = library.albumsBy(artist)
        Frame(artist, onBack = { goBack() }) {
            RowList {
                item {
                    ListRow("All songs", plural(library.songsBy(artist).size, "song")) {
                        navigateTo({ SongsScreen(it, artist) })
                    }
                }
                items(albums) { album ->
                    ListRow(album.title, plural(album.tracks.size, "song")) {
                        navigateTo({ AlbumScreen(it, album.key) })
                    }
                }
            }
        }
    }
}

class AlbumsScreen(host: SealedLightActivity, private val artist: String?) : MusicScreen(host) {
    @Composable
    override fun Content() {
        val library by Music.library.collectAsState()
        // Newest added first: an album counts as added when its newest file landed on the phone.
        val albums = remember(library, artist) {
            (artist?.let(library::albumsBy) ?: library.albums)
                .map { it to (it.tracks.maxOfOrNull { t -> t.file.lastModified() } ?: 0L) }
                .sortedByDescending { it.second }
                .map { it.first }
        }
        Frame(artist ?: "Albums", onBack = { goBack() }) {
            RowList {
                items(albums) { album ->
                    ListRow(album.title, album.artist) { navigateTo({ AlbumScreen(it, album.key) }) }
                }
            }
        }
    }
}

/** Shared body for any ordered list of songs: tap to play from there, or play/shuffle all. */
abstract class TrackListScreen(host: SealedLightActivity) : MusicScreen(host) {

    protected fun playFrom(tracks: List<Track>, index: Int, shuffle: Boolean = false) {
        Music.play(host, tracks, index, shuffle)
        navigateTo({ NowPlayingScreen(it) })
    }

    protected fun playBar(tracks: List<Track>): List<LightBarButton> = listOf(
        LightBarButton.Text("PLAY", onClick = { playFrom(tracks, 0) }),
        LightBarButton.Text("SHUFFLE", onClick = { playFrom(tracks, 0, shuffle = true) }),
    )
}

class AlbumScreen(host: SealedLightActivity, private val key: String) : TrackListScreen(host) {
    @Composable
    override fun Content() {
        val library by Music.library.collectAsState()
        val album = library.album(key)
        val tracks = album?.tracks.orEmpty()
        Frame(album?.title ?: "Album", onBack = { goBack() }, bottom = playBar(tracks).takeIf { tracks.isNotEmpty() }) {
            RowList {
                itemsIndexed(tracks) { i, t ->
                    val n = if (t.trackNo > 0) "${t.trackNo}. " else ""
                    ListRow("$n${t.title}", if (t.artist != album?.artist) t.artist else formatTime(t.durationMs).takeIf { t.durationMs > 0 }) {
                        playFrom(tracks, i)
                    }
                }
            }
        }
    }
}

class SongsScreen(host: SealedLightActivity, private val artist: String?) : TrackListScreen(host) {
    @Composable
    override fun Content() {
        val library by Music.library.collectAsState()
        val tracks = artist?.let(library::songsBy) ?: library.songs
        Frame(artist ?: "Songs", onBack = { goBack() }, bottom = playBar(tracks).takeIf { tracks.isNotEmpty() }) {
            RowList {
                itemsIndexed(tracks) { i, t ->
                    ListRow(t.title, if (artist == null) "${t.artist} · ${t.album}" else t.album) { playFrom(tracks, i) }
                }
            }
        }
    }
}
