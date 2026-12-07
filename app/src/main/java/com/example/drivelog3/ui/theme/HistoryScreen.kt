package com.example.drivelog3

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.osmdroid.util.GeoPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatDate(ms: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))

// ---------- History list ----------

class HistoryViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = AppDatabase.get(app).sessionDao()

    // Room re-sends the list every time the table changes
    val sessions: StateFlow<List<SessionEntity>> = dao.allSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

@Composable
fun HistoryScreen(
    onOpen: (Long) -> Unit,
    onBack: () -> Unit,
    vm: HistoryViewModel = viewModel()
) {
    val sessions by vm.sessions.collectAsState()

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Session History", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))

        if (sessions.isEmpty()) {
            Text("No sessions yet. Record one and it will appear here.")
            Spacer(Modifier.weight(1f))
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sessions, key = { it.id }) { s ->
                    SessionRow(s) { onOpen(s.id) }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Button(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Back to home")
        }
    }
}

@Composable
fun SessionRow(s: SessionEntity, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable { onClick() }) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(formatDate(s.startedAt), style = MaterialTheme.typography.titleMedium)
            Text("Time ${formatTime(s.durationMs)}  ·  %.2f km".format(s.distanceM / 1000f))
            Text(
                "Top %.0f km/h  ·  Avg %.0f km/h  ·  Peak %.2f G"
                    .format(s.topSpeedKmh, s.avgSpeedKmh, s.peakG)
            )
        }
    }
}

// ---------- Session details ----------

@Composable
fun SessionDetailScreen(sessionId: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).sessionDao() }

    val session by produceState<SessionEntity?>(null, sessionId) {
        value = dao.sessionById(sessionId)
    }
    val route by produceState<List<GeoPoint>>(emptyList(), sessionId) {
        value = dao.pointsFor(sessionId).map { GeoPoint(it.latitude, it.longitude) }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val s = session
        if (s == null) {
            Text("Loading…")
        } else {
            Text(formatDate(s.startedAt), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Stat("Duration", formatTime(s.durationMs))
                Stat("Distance", "%.2f km".format(s.distanceM / 1000f))
                Stat("Route points", "${route.size}")
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Stat("Top speed", "%.0f km/h".format(s.topSpeedKmh))
                Stat("Avg speed", "%.0f km/h".format(s.avgSpeedKmh))
                Stat("Peak G", "%.2f".format(s.peakG))
            }
            Spacer(Modifier.height(8.dp))
            RouteMap(route = route, modifier = Modifier.weight(1f).fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onBack) { Text("Back") }
    }
}