package com.example.drivelog3

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import kotlinx.coroutines.NonCancellable
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import kotlin.math.abs

// ---------- Data ----------

data class GForce(val x: Float = 0f, val y: Float = 0f, val peak: Float = 0f)

data class TrackState(
    val running: Boolean = false,
    val finished: Boolean = false,
    val saved: Boolean = false,
    val hasFix: Boolean = false,
    val elapsedMs: Long = 0L,
    val speedKmh: Float = 0f,
    val topSpeedKmh: Float = 0f,
    val distanceM: Float = 0f,
    val route: List<GeoPoint> = emptyList()
) {
    val avgSpeedKmh: Float
        get() = if (elapsedMs > 0) distanceM / (elapsedMs / 1000f) * 3.6f else 0f
}

fun formatTime(ms: Long): String {
    val tenths = ms / 100
    val minutes = tenths / 600
    val seconds = (tenths / 10) % 60
    return "%02d:%02d.%d".format(minutes, seconds, tenths % 10)
}

// ---------- ViewModel ----------

class LiveViewModel(app: Application) : AndroidViewModel(app), SensorEventListener {

    private val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val motionSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val fused = LocationServices.getFusedLocationProviderClient(app)
    private val dao = AppDatabase.get(app).sessionDao()

    private val _g = MutableStateFlow(GForce())
    val g: StateFlow<GForce> = _g

    private val _track = MutableStateFlow(TrackState())
    val track: StateFlow<TrackState> = _track

    private var startTime = 0L
    private var timerJob: Job? = null
    private var lastLocation: Location? = null
    private var startedAtMillis = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (loc in result.locations) handleLocation(loc)
        }
    }

    // Called only after the location permission has been granted
    @SuppressLint("MissingPermission")
    fun startSession() {
        if (_track.value.running || _track.value.finished) return
        startTime = SystemClock.elapsedRealtime()
        startedAtMillis = System.currentTimeMillis()
        lastLocation = null
        _g.value = GForce()
        _track.value = TrackState(running = true)

        val sensorToUse = motionSensor
        if (sensorToUse != null) {
            sensorManager.registerListener(
                this, sensorToUse, SensorManager.SENSOR_DELAY_GAME
            )
        }

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        fused.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())

        timerJob = viewModelScope.launch {
            while (true) {
                _track.update { it.copy(elapsedMs = SystemClock.elapsedRealtime() - startTime) }
                delay(100)
            }
        }
    }

    fun stopSession() {
        if (!_track.value.running) return
        stopListening()
        _track.update {
            it.copy(
                running = false,
                finished = true,
                elapsedMs = SystemClock.elapsedRealtime() - startTime
            )
        }
        saveSession()
    }

    private fun saveSession() {
        val s = _track.value
        if (s.elapsedMs < 2000) return   // ignore accidental taps

        val session = SessionEntity(
            startedAt = startedAtMillis,
            durationMs = s.elapsedMs,
            distanceM = s.distanceM,
            topSpeedKmh = s.topSpeedKmh,
            avgSpeedKmh = s.avgSpeedKmh,
            peakG = _g.value.peak
        )
        val points = s.route.mapIndexed { i, p ->
            RoutePointEntity(
                sessionId = 0,
                latitude = p.latitude,
                longitude = p.longitude,
                position = i
            )
        }
        // NonCancellable: the save still finishes if the user leaves the screen straight away
        viewModelScope.launch(NonCancellable) {
            dao.saveSession(session, points)
            _track.update { it.copy(saved = true) }
        }
    }

    private fun stopListening() {
        timerJob?.cancel()
        sensorManager.unregisterListener(this)
        fused.removeLocationUpdates(locationCallback)
    }

    private fun handleLocation(loc: Location) {
        // Ignore inaccurate GPS fixes
        if (loc.hasAccuracy() && loc.accuracy > 25f) return

        val speedKmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        val prev = lastLocation
        val step = prev?.distanceTo(loc) ?: 0f

        // Ignore GPS jitter when almost standing still: update speed only
        if (prev != null && step < 3f) {
            _track.update { it.copy(speedKmh = speedKmh) }
            return
        }

        lastLocation = loc
        _track.update { s ->
            s.copy(
                hasFix = true,
                speedKmh = speedKmh,
                topSpeedKmh = maxOf(s.topSpeedKmh, speedKmh),
                distanceM = s.distanceM + step,
                route = s.route + GeoPoint(loc.latitude, loc.longitude)
            )
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0] / SensorManager.GRAVITY_EARTH
        val y = event.values[1] / SensorManager.GRAVITY_EARTH
        val peak = maxOf(_g.value.peak, abs(x), abs(y))
        _g.value = GForce(x, y, peak)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    public override fun onCleared() {
        stopListening()
        super.onCleared()
    }
}

// ---------- UI ----------

@Composable
fun LiveScreen(onExit: () -> Unit, vm: LiveViewModel = viewModel()) {
    val ctx = LocalContext.current
    val track by vm.track.collectAsState()
    val g by vm.g.collectAsState()
    var denied by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.startSession()
        else denied = true
    }

    // Start the session as soon as the screen opens (ask for permission first if needed)
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) vm.startSession()
        else permissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    // Keep the screen on while recording
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            if (track.finished) "Session finished" else "Live Session",
            style = MaterialTheme.typography.titleMedium
        )
        if (track.saved) Text("Session saved to database")
        Text(formatTime(track.elapsedMs), style = MaterialTheme.typography.displayMedium)
        Text("%.0f km/h".format(track.speedKmh), style = MaterialTheme.typography.headlineLarge)

        if (denied) {
            Text("Location permission is needed to record your route.")
        } else if (track.running && !track.hasFix) {
            Text("Waiting for GPS signal…")
        }

        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Stat("Top speed", "%.0f km/h".format(track.topSpeedKmh))
            Stat("Distance", "%.2f km".format(track.distanceM / 1000f))
            Stat("Avg speed", "%.0f km/h".format(track.avgSpeedKmh))
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Stat("Lateral G", "%.2f".format(g.x))
            Stat("Long. G", "%.2f".format(g.y))
            Stat("Peak G", "%.2f".format(g.peak))
        }
        Spacer(Modifier.height(8.dp))

        RouteMap(route = track.route, modifier = Modifier.weight(1f).fillMaxWidth())

        Spacer(Modifier.height(8.dp))
        if (track.finished || denied) {
            Button(onClick = onExit) { Text("Back to home") }
        } else {
            Button(onClick = { vm.stopSession() }) { Text("Stop session") }
        }
    }
}

@Composable
fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

// ---------- Map ----------

const val MAPTILER_KEY = "qBWHNORjyJHR2nqVKaPs"

val MapTilerStreets = object : OnlineTileSourceBase(
    "MapTilerStreets", 0, 20, 256, ".png",
    arrayOf("https://api.maptiler.com/maps/streets-v2/256/")
) {
    override fun getTileURLString(pMapTileIndex: Long): String =
        baseUrl + MapTileIndex.getZoom(pMapTileIndex) + "/" +
                MapTileIndex.getX(pMapTileIndex) + "/" +
                MapTileIndex.getY(pMapTileIndex) + mImageFilenameEnding +
                "?key=" + MAPTILER_KEY
}

@Composable
fun RouteMap(route: List<GeoPoint>, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current

    val mapView = remember {
        Configuration.getInstance().load(
            ctx, ctx.getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
        )
        Configuration.getInstance().userAgentValue =
            "DriveLogStudentApp/1.0 (Android; student project)"
        MapView(ctx).apply {
            setTileSource(MapTilerStreets)
            setMultiTouchControls(true)
            controller.setZoom(17.0)
            controller.setCenter(GeoPoint(51.9, -8.47))
        }
    }
    val line = remember {
        Polyline().apply {
            outlinePaint.strokeWidth = 12f
            outlinePaint.color = 0xFF1E88E5.toInt()
        }
    }
    val marker = remember {
        Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = "You are here"
        }
    }

    DisposableEffect(Unit) {
        mapView.onResume()
        onDispose {
            mapView.onPause()
            mapView.onDetach()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
            update = { map ->
                line.setPoints(route)
                if (!map.overlays.contains(line)) map.overlays.add(line)
                route.lastOrNull()?.let { last ->
                    marker.position = last
                    if (!map.overlays.contains(marker)) map.overlays.add(marker)
                    map.controller.animateTo(last)
                }
                map.invalidate()
            }
        )
        // Credit required by MapTiler's free plan
        Text(
            "© MapTiler © OpenStreetMap contributors",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
        )
    }
}