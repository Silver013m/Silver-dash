package com.silver.dash

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlin.math.cos
import kotlin.math.sin

private val Background = Color(0xFF05070B)
private val Panel = Color(0xFF0A0D13)
private val Blue = Color(0xFF159DFF)
private val White = Color(0xFFE8EDF3)
private val Gray = Color(0xFF87919D)
private val Red = Color(0xFFFF3D42)
private data class Track(val title: String, val artist: String, val uri: String)

class MainActivity : ComponentActivity() {
    private var player: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private lateinit var locationManager: LocationManager
    private var locationListener: LocationListener? = null
    private var fusedLocationCallback: LocationCallback? = null
    private val fusedLocationClient by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var speedSink: ((Float, Boolean, String) -> Unit)? = null
    private var refreshLibrary: (() -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var staleGpsTask: Runnable? = null
    private var gpsSignalTimeoutTask: Runnable? = null
    private var previousGpsLocation: Location? = null
    private var filteredGpsSpeedKmh: Float? = null

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            startGps()
            refreshLibrary?.invoke()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { future ->
            future.addListener({
                try { player = future.get() } catch (_: Exception) { }
            }, mainExecutor)
        }

        setContent {
            var speed by remember { mutableFloatStateOf(0f) }
            var gpsLive by remember { mutableStateOf(false) }
            var gpsStatus by remember { mutableStateOf("در حال راه‌اندازی GPS…") }
            var tracks by remember { mutableStateOf(emptyList<Track>()) }
            var selected by remember { mutableIntStateOf(-1) }
            var playing by remember { mutableStateOf(false) }
            var pickerOpen by remember { mutableStateOf(false) }
            var libraryMessage by remember { mutableStateOf("در حال جست‌وجوی موسیقی…") }

            speedSink = { value, live, status -> speed = value; gpsLive = live; gpsStatus = status }
            refreshLibrary = {
                tracks = scanTracks()
                libraryMessage = if (tracks.isEmpty()) "فایلی برای پخش پیدا نشد" else ""
                if (selected >= tracks.size) selected = -1
            }

            LaunchedEffect(Unit) {
                val audioPermission =
                    if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
                    else Manifest.permission.READ_EXTERNAL_STORAGE
                val wanted = listOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    audioPermission
                )
                val missing = wanted.distinct().filter {
                    ContextCompat.checkSelfPermission(this@MainActivity, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isEmpty()) {
                    startGps()
                    refreshLibrary?.invoke()
                } else permissionRequest.launch(missing.toTypedArray())
            }

            DisposableEffect(Unit) {
                onDispose { stopGps(); speedSink = null; refreshLibrary = null }
            }

            MaterialTheme(colorScheme = darkColorScheme(
                background = Background, surface = Panel, primary = Blue,
                onBackground = White, onSurface = White
            )) {
                Row(
                    Modifier.fillMaxSize().background(Background).padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Classic Peugeot 405-inspired instrument cluster
                    Box(
                        Modifier.weight(1.12f).fillMaxHeight()
                            .background(Panel, RoundedCornerShape(18.dp)).padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("SILVER DASH", color = White, fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                                Text(if (gpsLive) "GPS فعال" else gpsStatus,
                                    color = if (gpsLive) Blue else Gray, fontSize = 10.sp, maxLines = 1)
                            }
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Classic405Gauge(speed)
                            }
                        }
                    }

                    // Minimal local music player
                    Column(
                        Modifier.weight(0.88f).fillMaxHeight()
                            .background(Panel, RoundedCornerShape(18.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            Modifier.size(94.dp).background(Background, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(Modifier.fillMaxSize().background(Color.Transparent, CircleShape))
                            Text("♫", color = Blue, fontSize = 58.sp, fontWeight = FontWeight.Light)
                        }
                        Spacer(Modifier.height(12.dp))
                        Box {
                            val current = tracks.getOrNull(selected)
                            Column(
                                Modifier.fillMaxWidth().clickable { pickerOpen = true }.padding(horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    current?.title ?: "موسیقی",
                                    color = White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    current?.artist ?: "انتخاب آهنگ از گوشی",
                                    color = Gray, fontSize = 13.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            DropdownMenu(expanded = pickerOpen, onDismissRequest = { pickerOpen = false }) {
                                if (tracks.isEmpty()) {
                                    DropdownMenuItem(text = { Text(libraryMessage) }, onClick = { pickerOpen = false })
                                } else {
                                    tracks.forEachIndexed { index, track ->
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(track.artist, fontSize = 11.sp, color = Gray)
                                                }
                                            },
                                            onClick = {
                                                selected = index
                                                playTrack(track)
                                                playing = true
                                                pickerOpen = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(22.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = {
                                if (tracks.isNotEmpty()) {
                                    selected = if (selected <= 0) tracks.lastIndex else selected - 1
                                    playTrack(tracks[selected]); playing = true
                                }
                            }) { Text("◀|", color = White, fontSize = 22.sp) }

                            Button(
                                onClick = {
                                    if (player?.isPlaying == true) {
                                        player?.pause(); playing = false
                                    } else if (selected >= 0) {
                                        player?.play(); playing = true
                                    } else if (tracks.isNotEmpty()) {
                                        selected = 0; playTrack(tracks[0]); playing = true
                                    } else pickerOpen = true
                                },
                                modifier = Modifier.size(68.dp),
                                shape = CircleShape,
                                contentPadding = PaddingValues(0.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Blue)
                            ) {
                                Text(if (playing) "Ⅱ" else "▶", color = Background, fontSize = 27.sp)
                            }

                            TextButton(onClick = {
                                if (tracks.isNotEmpty()) {
                                    selected = if (selected < 0) 0 else (selected + 1) % tracks.size
                                    playTrack(tracks[selected]); playing = true
                                }
                            }) { Text("|▶", color = White, fontSize = 22.sp) }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("موسیقی محلی گوشی", color = Gray, fontSize = 10.sp, letterSpacing = 1.sp)
                    }
                }
            }
        }
    }

    private fun playTrack(track: Track) {
        player?.setMediaItem(MediaItem.fromUri(track.uri))
        player?.prepare()
        player?.play()
    }

    private fun markGpsStale() {
        staleGpsTask?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            previousGpsLocation = null
            filteredGpsSpeedKmh = null
            speedSink?.invoke(0f, false, "سیگنال GPS قطع شد")
        }
        staleGpsTask = task
        mainHandler.postDelayed(task, 6000L)
    }

    private fun clearGpsStale() {
        staleGpsTask?.let { mainHandler.removeCallbacks(it) }
        staleGpsTask = null
    }

    private fun clearGpsSignalTimeout() {
        gpsSignalTimeoutTask?.let { mainHandler.removeCallbacks(it) }
        gpsSignalTimeoutTask = null
    }

    private fun gpsDiagnosticStatus(): String {
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasGpsFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)
        val allProviders = try { locationManager.allProviders?.joinToString(",") ?: "نامشخص" }
            catch (_: Exception) { "خطا" }
        val enabledProviders = try { locationManager.getProviders(true).joinToString(",") }
            catch (_: Exception) { "خطا" }
        val gpsListed = try { locationManager.allProviders?.contains(LocationManager.GPS_PROVIDER) == true }
            catch (_: Exception) { false }
        val gpsEnabled = try { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) }
            catch (_: Exception) { false }
        return "بدون موقعیت معتبر | مجوز دقیق: ${if (fineGranted) "بله" else "خیر"} | سخت‌افزار GPS: ${if (hasGpsFeature) "بله" else "خیر"} | GPS موجود: ${if (gpsListed) "بله" else "خیر"} | GPS روشن: ${if (gpsEnabled) "بله" else "خیر"} | فعال‌ها: $enabledProviders | سرویس‌ها: $allProviders"
    }

    private fun handleGpsLocation(location: Location) {
        val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        if (ageNanos < 0L || ageNanos > 5_000_000_000L) return
        if (!location.hasAccuracy() || location.accuracy > 25f) return

        val previous = previousGpsLocation
        // Ignore duplicate/out-of-order samples (the fused and native providers run together).
        if (previous != null && location.elapsedRealtimeNanos <= previous.elapsedRealtimeNanos) return

        val elapsedSeconds = if (previous != null) {
            (location.elapsedRealtimeNanos - previous.elapsedRealtimeNanos) / 1_000_000_000f
        } else 0f
        val distanceMeters = if (previous != null && elapsedSeconds in 0.7f..4f) {
            previous.distanceTo(location)
        } else null

        // Prefer the receiver's Doppler speed only when its reported uncertainty is useful.
        val receiverSpeed = if (location.hasSpeed() &&
            location.speed.isFinite() &&
            (!location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond <= 1.5f)
        ) location.speed * 3.6f else null

        // Position-delta speed is a fallback; discard movement smaller than GPS position noise.
        val positionSpeed = if (distanceMeters != null && previous != null) {
            val noiseFloor = maxOf(2.5f, (previous.accuracy + location.accuracy) * 0.35f)
            if (distanceMeters >= noiseFloor) distanceMeters / elapsedSeconds * 3.6f else null
        } else null

        previousGpsLocation = location
        val rawSpeed = receiverSpeed ?: positionSpeed ?: filteredGpsSpeedKmh ?: 0f
        if (!rawSpeed.isFinite() || rawSpeed < 0f || rawSpeed > 240f) return

        // Smooth short GPS spikes without making the needle sluggish.
        val prior = filteredGpsSpeedKmh
        val filtered = if (prior == null) rawSpeed else prior + (rawSpeed - prior) * 0.45f
        filteredGpsSpeedKmh = filtered.coerceIn(0f, 240f)

        clearGpsSignalTimeout()
        speedSink?.invoke(filteredGpsSpeedKmh!!, true, "GPS دقیق فعال")
        markGpsStale()
    }

    private fun startGps() {
        val fine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        stopGps()
        if (!fine) {
            speedSink?.invoke(0f, false, "برای سرعت دقیق، مجوز مکان‌یابی دقیق لازم است")
            return
        }

        previousGpsLocation = null
        filteredGpsSpeedKmh = null
        clearGpsSignalTimeout()
        speedSink?.invoke(0f, false, "در حال اتصال به موقعیت‌یاب دقیق…")

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { handleGpsLocation(it) }
            }
        }
        fusedLocationCallback = callback

        try {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
                .setMinUpdateIntervalMillis(500L)
                .setWaitForAccurateLocation(false)
                .build()

            fusedLocationClient.requestLocationUpdates(
                request, callback, Looper.getMainLooper()
            ).addOnFailureListener { error ->
                if (fusedLocationCallback === callback) {
                    speedSink?.invoke(
                        0f, false,
                        "سرویس مکان‌یابی در دسترس نیست: ${error.localizedMessage ?: "خطای نامشخص"}"
                    )
                }
            }

            // Use Android's native GPS provider in parallel. This is important on
            // devices whose vendor firmware does not deliver fused-location callbacks.
            val nativeGpsListener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    handleGpsLocation(location)
                }
                @Deprecated("Deprecated by Android")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            locationListener = nativeGpsListener
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L,
                0f,
                nativeGpsListener,
                Looper.getMainLooper()
            )

            val timeout = Runnable {
                if (fusedLocationCallback === callback && speedSink != null) {
                    speedSink?.invoke(0f, false, gpsDiagnosticStatus())
                }
            }
            gpsSignalTimeoutTask = timeout
            mainHandler.postDelayed(timeout, 20000L)
        } catch (_: SecurityException) {
            fusedLocationCallback = null
            speedSink?.invoke(0f, false, "مجوز مکان‌یابی دقیق کافی نیست")
        } catch (_: Exception) {
            fusedLocationCallback = null
            speedSink?.invoke(0f, false, "اتصال به سرویس مکان‌یابی ناموفق بود")
        }
    }

    private fun stopGps() {
        clearGpsStale()
        clearGpsSignalTimeout()
        previousGpsLocation = null

        fusedLocationCallback?.let { callback ->
            try { fusedLocationClient.removeLocationUpdates(callback) } catch (_: Exception) { }
        }
        fusedLocationCallback = null

        locationListener?.let {
            try { locationManager.removeUpdates(it) } catch (_: SecurityException) { }
        }
        locationListener = null
    }

    private fun scanTracks(): List<Track> {
        val permission =
            if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST)
        val result = mutableListOf<Track>()
        contentResolver.query(
            collection, projection, MediaStore.Audio.Media.IS_MUSIC + " != 0",
            null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = android.content.ContentUris.withAppendedId(collection, id).toString()
                result += Track(
                    cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown title",
                    cursor.getString(artistCol)?.takeIf { it.isNotBlank() } ?: "Unknown artist",
                    uri
                )
            }
        }
        return result
    }

    override fun onResume() {
        super.onResume()
        if (::locationManager.isInitialized) startGps()
    }

    override fun onPause() {
        stopGps()
        super.onPause()
    }

    override fun onDestroy() {
        stopGps()
        speedSink = null
        refreshLibrary = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        player = null
        super.onDestroy()
    }
}

@Composable
private fun Classic405Gauge(speed: Float) {
    val smoothSpeed by animateFloatAsState(
        targetValue = speed.coerceIn(0f, 240f),
        animationSpec = tween(durationMillis = 420),
        label = "classic405speed"
    )
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val dialSize = minOf(maxWidth, maxHeight) * 0.98f
        Box(Modifier.size(dialSize), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = minOf(size.width, size.height) * 0.455f
                val arcRect = androidx.compose.ui.geometry.Offset(
                    center.x - radius, center.y - radius
                )
                val arcSize = Size(radius * 2f, radius * 2f)

                // Fine metallic outer bezel and classic dark dial
                drawCircle(Color(0xFF202A36), radius * 1.025f, center, style = Stroke(5f))
                drawCircle(Color(0xFF65717E), radius * 0.99f, center, style = Stroke(2f))
                drawArc(Color(0xFFB9C2CC), 135f, 270f, false, arcRect, arcSize, style = Stroke(3f))

                val paint = android.graphics.Paint().apply {
                    isAntiAlias = true
                    textAlign = android.graphics.Paint.Align.CENTER
                    color = android.graphics.Color.rgb(230, 235, 241)
                    typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
                }

                // 0–240 km/h, classic 405-style markings
                for (i in 0..48) {
                    val angle = Math.toRadians(135.0 + i * 5.625)
                    val major = i % 4 == 0
                    val outerR = radius * 0.94f
                    val innerR = radius * if (major) 0.82f else 0.885f
                    val outer = Offset(
                        center.x + cos(angle).toFloat() * outerR,
                        center.y + sin(angle).toFloat() * outerR
                    )
                    val inner = Offset(
                        center.x + cos(angle).toFloat() * innerR,
                        center.y + sin(angle).toFloat() * innerR
                    )
                    drawLine(if (major) White else Gray, inner, outer, if (major) 3.2f else 1.6f, StrokeCap.Square)
                    if (major) {
                        val value = (i / 4) * 20
                        val labelR = radius * 0.70f
                        val x = center.x + cos(angle).toFloat() * labelR
                        val y = center.y + sin(angle).toFloat() * labelR + radius * 0.035f
                        paint.textSize = radius * 0.105f
                        drawContext.canvas.nativeCanvas.drawText(value.toString(), x, y, paint)
                    }
                }

                // Red needle, with a slim metallic counterweight
                val needleAngle = Math.toRadians(135.0 + smoothSpeed / 240.0 * 270.0)
                val tip = Offset(
                    center.x + cos(needleAngle).toFloat() * radius * 0.77f,
                    center.y + sin(needleAngle).toFloat() * radius * 0.77f
                )
                val tail = Offset(
                    center.x - cos(needleAngle).toFloat() * radius * 0.13f,
                    center.y - sin(needleAngle).toFloat() * radius * 0.13f
                )
                drawLine(Color(0xFF7A1118), tail, tip, radius * 0.027f, StrokeCap.Round)
                drawLine(Red, tail, tip, radius * 0.014f, StrokeCap.Round)
                drawCircle(Color(0xFF111722), radius * 0.075f, center)
                drawCircle(Color(0xFF8D99A8), radius * 0.075f, center, style = Stroke(radius * 0.012f))
                drawCircle(Color(0xFF252D38), radius * 0.045f, center)
            }

            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = dialSize * 0.075f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    smoothSpeed.toInt().toString().padStart(2, '0'),
                    color = White, fontSize = 31.sp, fontWeight = FontWeight.Light,
                    letterSpacing = 1.sp
                )
                Text("km/h", color = Gray, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
