package io.binnacle.obd.core

import android.location.Location
import io.binnacle.obd.data.Trip
import io.binnacle.obd.obd.Elm327
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

data class VehicleInfo(
    val elmVersion: String = "", val protocol: String = "", val vin: String = "",
    val supported: Set<Int> = emptySet(), val ecus: List<String> = emptyList(),
)

/** Process-wide live state shared by the logging service and UI. */
object Live {
    val state = MutableStateFlow(ConnState.DISCONNECTED)
    @Volatile var message: String = "Not connected"
    val info = MutableStateFlow(VehicleInfo())
    val values = ConcurrentHashMap<String, Double>()
    val rawPids = ConcurrentHashMap<Int, String>()
    @Volatile var location: Location? = null
    @Volatile var trip: Trip? = null
    @Volatile var pollHz: Double = 0.0
    @Volatile var consoleEnabled = false

    private val console = ArrayDeque<String>()
    fun log(line: String) {
        synchronized(console) { console.addLast(line); while (console.size > 400) console.removeFirst() }
    }
    fun consoleText(): String = synchronized(console) { console.joinToString("\n") }
    fun clearConsole() = synchronized(console) { console.clear() }

    fun reset() { values.clear(); rawPids.clear(); info.value = VehicleInfo(); location = null; trip = null; pollHz = 0.0 }
}

/** Shared access to the adapter; polling and diagnostics take turns via the mutex. */
object ObdSession {
    @Volatile var elm: Elm327? = null
    val mutex = Mutex()

    val connected get() = elm != null && Live.state.value == ConnState.CONNECTED

    suspend fun <T> use(block: suspend (Elm327) -> T): T {
        val e = elm ?: throw IllegalStateException("Not connected to an adapter")
        return mutex.withLock { block(e) }
    }
}
