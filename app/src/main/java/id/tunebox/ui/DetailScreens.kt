package id.tunebox.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.tunebox.data.ArtistPage
import id.tunebox.data.CollectionPage
import id.tunebox.data.Entity
import id.tunebox.data.InnerTube
import id.tunebox.data.Track

/** Navigasi dari layar detail ke layar lain. */
interface DetailNav {
    fun openArtist(id: String)
    fun openCollection(entity: Entity)
    fun openGenre(name: String, query: String)
    fun playQueue(tracks: List<Track>, index: Int, context: String, shuffle: Boolean = false, resumeMs: Long = 0L)
    fun back()
}

@Composable
fun ArtistScreen(artistId: String, nav: DetailNav, currentTrackId: String?) {
    var page by remember(artistId) { mutableStateOf<ArtistPage?>(null) }
    var error by remember(artistId) { mutableStateOf<String?>(null) }
    var descExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(artistId) {
        try { page = InnerTube.artistPage(artistId) }
        catch (e: Exception) { error = "Gagal memuat artis: ${e.message}" }
    }
    SwipeBackBox(onBack = { nav.back() }) {
        Box(Modifier.fillMaxSize()) { AppBackground { }
            when {
                error != null -> ErrorText(error!!)
                page == null -> LoadingBox()
                else -> {
                    val p = page!!
                    // Latar halaman = foto artis diburamkan + gradasi ke Bg
                    val bgBmp = rememberArtwork(p.artworkUrl)
                    if (TuneTheme.palette.glass) {
                        val blurBmp = rememberBlurredArtwork(p.artworkUrl)
                        blurBmp?.let {
                            Image(it.asImageBitmap(), null,
                                Modifier.fillMaxSize().blur(40.dp),
                                contentScale = ContentScale.Crop,
                                colorFilter = androidx.compose.ui.graphics.ColorFilter
                                    .colorMatrix(androidx.compose.ui.graphics
                                        .ColorMatrix().apply { setToSaturation(0f) }))
                        }
                    }
                    Box(Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(
                            Bg.copy(alpha = 0.42f), Bg.copy(alpha = 0.82f), Bg))))
                    LazyColumn(Modifier.fillMaxSize()) {
                        item {
                            Box(Modifier.fillMaxWidth().height(300.dp)) {
                                val bmp = bgBmp
                                bmp?.let {
                                    Image(it.asImageBitmap(), null,
                                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                } ?: Box(Modifier.fillMaxSize().background(
                                    Brush.linearGradient(listOf(Accent, Accent2))))
                                Box(Modifier.fillMaxSize().background(
                                    Brush.verticalGradient(listOf(
                                        Color.Transparent, Bg.copy(alpha = 0.55f), Bg))))
                                IconButton(onClick = { nav.back() },
                                    modifier = Modifier.padding(8.dp)) {
                                    Icon(Icons.Filled.ArrowBack, "Kembali", tint = Color.White)
                                }
                                Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                                    Text("ARTIS", color = Accent2, fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold)
                                    Text(p.name, fontSize = 34.sp, fontFamily = TitleFont, fontWeight = FontWeight.Bold,
                                        color = Color.White, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if (p.topSongs.isNotEmpty()) {
                            item {
                                Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                                    PlayShuffleButtons(
                                        onPlay = { nav.playQueue(p.topSongs, 0, p.name) },
                                        onShuffle = { nav.playQueue(p.topSongs, 0, p.name, shuffle = true) },
                                    )
                                }
                            }
                            item { SectionHeader("Lagu populer", action = null) }
                            itemsIndexed(p.topSongs) { i, track ->
                                ChartRow(i + 1, track,
                                    onArtist = { nav.openArtist(it) }) {
                                    nav.playQueue(p.topSongs, i, p.name)
                                }
                            }
                        }
                        for (section in p.sections) {
                            item { SectionHeader(section.title) }
                            item {
                                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    items(section.entities) { entity ->
                                        EntityCard(entity) {
                                            if (entity.type.name == "ARTIST") nav.openArtist(entity.id)
                                            else nav.openCollection(entity)
                                        }
                                    }
                                }
                            }
                        }
                        if (p.description.isNotEmpty()) {
                            item { SectionHeader("Tentang", action = null) }
                            item {
                                Text(p.description,
                                    maxLines = if (descExpanded) Int.MAX_VALUE else 3,
                                    overflow = TextOverflow.Ellipsis, color = TextLo,
                                    modifier = Modifier.padding(horizontal = 20.dp)
                                        .clickable { descExpanded = !descExpanded })
                            }
                        }
                        item { Spacer(Modifier.height(32.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
fun CollectionScreen(entity: Entity, nav: DetailNav, currentTrackId: String?) {
    var page by remember(entity.id) { mutableStateOf<CollectionPage?>(null) }
    var error by remember(entity.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(entity.id) {
        try { page = InnerTube.collectionPage(entity.id) }
        catch (e: Exception) { error = "Gagal memuat: ${e.message}" }
    }
    SwipeBackBox(onBack = { nav.back() }) {
        Box(Modifier.fillMaxSize().background(Bg)) {
            when {
                error != null -> ErrorText(error!!)
                page == null -> LoadingBox()
                else -> {
                    val p = page!!
                    // Latar halaman = cover album/playlist diburamkan
                    val bgBmp = rememberArtwork(p.artworkUrl)
                    val blurBmp = if (TuneTheme.palette.glass)
                        rememberBlurredArtwork(p.artworkUrl) else null
                    blurBmp?.let {
                        Image(it.asImageBitmap(), null,
                            Modifier.fillMaxSize().blur(40.dp),
                            contentScale = ContentScale.Crop)
                    }
                    Box(Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(
                            Bg.copy(alpha = 0.45f), Bg.copy(alpha = 0.85f), Bg))))
                    LazyColumn(Modifier.fillMaxSize()) {
                        item {
                            Box(Modifier.fillMaxWidth()) {
                                val bmp = bgBmp
                                blurBmp?.let {
                                    Image(it.asImageBitmap(), null,
                                        Modifier.fillMaxWidth().height(320.dp).blur(20.dp),
                                        contentScale = ContentScale.Crop)
                                }
                                Box(Modifier.fillMaxWidth().height(320.dp).background(
                                    Brush.verticalGradient(listOf(
                                        Bg.copy(alpha = 0.35f), Bg.copy(alpha = 0.75f), Bg))))
                                Column(Modifier.fillMaxWidth().padding(16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Row(Modifier.fillMaxWidth()) {
                                        IconButton(onClick = { nav.back() }) {
                                            Icon(Icons.Filled.ArrowBack, "Kembali", tint = TextHi)
                                        }
                                    }
                                    Box(Modifier.shadow(18.dp, RoundedCornerShape(20.dp))) {
                                        Artwork(p.artworkUrl, 196, radius = 20)
                                    }
                                    Spacer(Modifier.height(16.dp))
                                    Text(p.title, fontSize = 26.sp, fontFamily = TitleFont, fontWeight = FontWeight.Bold,
                                        color = TextHi, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis)
                                    if (p.artist.isNotEmpty()) {
                                        val aid = p.artistId
                                        Text(p.artist, color = Accent2, fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = if (aid != null)
                                                Modifier.clickable { nav.openArtist(aid) }
                                            else Modifier)
                                    }
                                    if (p.subtitle.isNotEmpty())
                                        Text(p.subtitle, color = TextLo,
                                            style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(16.dp))
                                    PlayShuffleButtons(
                                        onPlay = { nav.playQueue(p.tracks, 0, p.title) },
                                        onShuffle = { nav.playQueue(p.tracks, 0, p.title, shuffle = true) },
                                    )
                                }
                            }
                        }
                        itemsIndexed(p.tracks) { i, track ->
                            TrackRow(track, highlighted = track.id == currentTrackId,
                                number = i + 1,
                                onArtist = { nav.openArtist(it) }) {
                                nav.playQueue(p.tracks, i, p.title)
                            }
                        }
                        item { Spacer(Modifier.height(32.dp)) }
                    }
                }
            }
        }
    }
}
