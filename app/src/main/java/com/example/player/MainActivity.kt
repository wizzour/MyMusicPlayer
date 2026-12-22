package com.example.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class Track(
    val title: String,
    val artist: String,
    val url: String,
    val coverUrl: String
)

class OkHttpDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        .readTimeout(30, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()

    override fun execute(request: Request): Response {
        val body = request.dataToSend()?.toRequestBody("application/json".toMediaTypeOrNull())
        val builder = okhttp3.Request.Builder()
            .url(request.url())
            .method(request.httpMethod(), body)
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")

        request.headers().forEach { (key, values) ->
            values.forEach { value ->
                builder.addHeader(key, value)
            }
        }

        val response = client.newCall(builder.build()).execute()
        val responseBody = response.body?.string() ?: ""
        return Response(
            response.code,
            response.message,
            response.headers.toMultimap(),
            responseBody,
            response.request.url.toString()
        )
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            NewPipe.init(OkHttpDownloader())
        } catch (_: Exception) {
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF0E0E12),
                    surface = Color(0xFF181820),
                    primary = Color(0xFF9C7AFF)
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF0E0E12)
                ) {
                    MusicPlayerApp()
                }
            }
        }
    }
}

@Composable
fun MusicPlayerApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val player = remember { ExoPlayer.Builder(context).build() }

    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<Track>>(emptyList()) }
    var relatedTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var currentTrack by remember { mutableStateOf<Track?>(null) }
    var lyrics by remember { mutableStateOf("выбери трек чтобы подгрузить текст") }
    var activeTab by remember { mutableIntStateOf(0) } // 0 - поиск, 1 - плеер, 2 - текст, 3 - похожие
    var isLoading by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    var isPlaying by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    duration = player.duration.coerceAtLeast(0L)
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            position = player.currentPosition.coerceAtLeast(0L)
            delay(300)
        }
    }

    fun doSearch() {
        val q = searchQuery.trim()
        if (q.isEmpty()) return
        focusManager.clearFocus()
        activeTab = 0
        isLoading = true
        errorText = null
        scope.launch {
            try {
                val results = withContext(Dispatchers.IO) { searchYouTube(q) }
                searchResults = results
                if (results.isEmpty()) errorText = "ничего не нашлось"
            } catch (e: Exception) {
                errorText = "ошибка поиска: ${e.message}"
            } finally {
                isLoading = false
            }
        }
    }

    fun playTrack(track: Track) {
        currentTrack = track
        activeTab = 1
        isLoading = true
        errorText = null
        lyrics = "ищу текст..."
        scope.launch {
            try {
                val data = withContext(Dispatchers.IO) {
                    val info = StreamInfo.getInfo(ServiceList.YouTube, track.url)
                    val audioUrl = info.audioStreams
                        .maxByOrNull { it.averageBitrate }
                        ?.content ?: throw Exception("аудиопоток не найден")

                    val related = info.relatedItems
                        .filterIsInstance<StreamInfoItem>()
                        .take(15)
                        .map {
                            Track(
                                title = it.name,
                                artist = it.uploaderName ?: "",
                                url = it.url,
                                coverUrl = it.thumbnails.lastOrNull()?.url ?: ""
                            )
                        }
                    Pair(audioUrl, related)
                }

                player.setMediaItem(MediaItem.fromUri(data.first))
                player.prepare()
                player.play()
                relatedTracks = data.second
                isLoading = false

                // подтягиваем текст в фоне
                val foundLyrics = withContext(Dispatchers.IO) {
                    fetchLyrics(track.title)
                }
                lyrics = foundLyrics
            } catch (e: Exception) {
                errorText = "не удалось включить: ${e.message}"
                isLoading = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // строка поиска
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("поиск трека или артиста", color = Color(0xFF7A7A8C)) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                IconButton(onClick = { doSearch() }) {
                    Icon(Icons.Rounded.Search, contentDescription = "найти", tint = Color.White)
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { doSearch() })
        )

        Spacer(modifier = Modifier.height(10.dp))

        // вкладки
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("поиск", "плеер", "текст", "похожие").forEachIndexed { index, title ->
                FilterChip(
                    selected = activeTab == index,
                    onClick = { activeTab = index },
                    label = { Text(title, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        }

        errorText?.let {
            Text(
                text = it,
                color = Color(0xFFFF6B6B),
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // основной контент
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                0 -> TrackList(tracks = searchResults, onClick = { playTrack(it) })
                1 -> PlayerView(
                    track = currentTrack,
                    isPlaying = isPlaying,
                    position = position,
                    duration = duration,
                    onPlayPause = { if (isPlaying) player.pause() else player.play() },
                    onSeek = { frac ->
                        val newPos = (frac * duration).toLong()
                        position = newPos
                        player.seekTo(newPos)
                    }
                )
                2 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp)
                    ) {
                        Text(
                            text = lyrics,
                            color = Color(0xFFE0E0EA),
                            fontSize = 16.sp,
                            lineHeight = 26.sp
                        )
                    }
                }
                3 -> TrackList(tracks = relatedTracks, onClick = { playTrack(it) })
            }
        }
    }
}

@Composable
fun TrackList(tracks: List<Track>, onClick: (Track) -> Unit) {
    if (tracks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("пока пусто", color = Color(0xFF6A6A7A))
        }
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(tracks) { track ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF181820))
                    .clickable { onClick(track) }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF252532))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artist,
                        color = Color(0xFF8A8A9E),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun PlayerView(
    track: Track?,
    isPlaying: Boolean,
    position: Long,
    duration: Long,
    onPlayPause: () -> Unit,
    onSeek: (Float) -> Unit
) {
    if (track == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("найди и включи любой трек", color = Color(0xFF6A6A7A))
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(top = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF181820)),
            contentAlignment = Alignment.Center
        ) {
            if (track.coverUrl.isNotEmpty()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Color(0xFF4A4A5A), modifier = Modifier.size(64.dp))
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = track.title,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = track.artist,
                color = Color(0xFF8A8A9E),
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(16.dp))
            Slider(
                value = if (duration > 0) position.toFloat() / duration.toFloat() else 0f,
                onValueChange = onSeek
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(formatTime(position), color = Color(0xFF8A8A9E), fontSize = 12.sp)
                Text(formatTime(duration), color = Color(0xFF8A8A9E), fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.height(16.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                FilledIconButton(
                    onClick = onPlayPause,
                    modifier = Modifier.size(68.dp)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private fun searchYouTube(query: String): List<Track> {
    val extractor = ServiceList.YouTube.getSearchExtractor(query)
    extractor.fetchPage()
    return extractor.initialPage.items
        .filterIsInstance<StreamInfoItem>()
        .take(20)
        .map {
            Track(
                title = it.name,
                artist = it.uploaderName ?: "",
                url = it.url,
                coverUrl = it.thumbnails.lastOrNull()?.url ?: ""
            )
        }
}

private fun fetchLyrics(rawTitle: String): String {
    return try {
        val cleaned = rawTitle
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), "")
            .replace(Regex("(?i)official|video|audio|lyrics|клип|премьера|hd|4k"), "")
            .trim()
        val encoded = URLEncoder.encode(cleaned, "UTF-8")
        val client = OkHttpClient()
        val req = okhttp3.Request.Builder()
            .url("https://lrclib.net/api/search?q=$encoded")
            .header("User-Agent", "MyMusicPlayer/1.0")
            .build()
        val resp = client.newCall(req).execute()
        val body = resp.body?.string() ?: return "текст не найден"
        val arr = JSONArray(body)
        if (arr.length() == 0) return "текст не найден"
        val obj = arr.getJSONObject(0)
        val plain = obj.optString("plainLyrics", "")
        if (plain.isNotBlank()) plain else "текст не найден"
    } catch (_: Exception) {
        "не удалось загрузить текст"
    }
}

private fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
