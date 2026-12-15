package com.gvent.app.data

import com.gvent.app.domain.Workspace
import com.gvent.app.domain.WorkspaceOperation
import com.gvent.app.domain.repository.WorkspaceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class ArduinoWifiRepository(
    private val delegate: WorkspaceRepository,
    private val defaultArduinoUrl: String = "http://192.168.43.100"
) : WorkspaceRepository {

    override suspend fun read(userId: String): Result<Workspace> {
        val baseResult = delegate.read(userId)
        val workspace = baseResult.getOrNull() ?: return baseResult

        val arduinoData = fetchArduino("$defaultArduinoUrl/status")
        return if (arduinoData != null) {
            val temp = arduinoData.optDouble("temp", 24.0)
            val gas = arduinoData.optInt("gas", 150)
            val isRunning = arduinoData.optBoolean("running", workspace.controls.running)

            val gasStatus = when {
                gas >= workspace.controls.danger -> "Crítico"
                gas >= workspace.controls.warning -> "Advertencia"
                else -> "Normal"
            }

            val updatedDevices = workspace.devices.map { device ->
                when (device.id) {
                    "sensor-gas" -> device.copy(
                        value = "$gas ppm",
                        status = gasStatus
                    )
                    "sensor-climate" -> device.copy(
                        value = String.format(Locale.US, "%.1f °C", temp),
                        status = if (temp > 28.0) "Alto" else "Normal"
                    )
                    else -> device
                }
            }

            val updated = workspace.copy(
                devices = updatedDevices,
                controls = workspace.controls.copy(
                    running = isRunning
                )
            )
            Result.success(updated)
        } else {
            Result.success(workspace)
        }
    }

    override suspend fun update(userId: String, operations: List<WorkspaceOperation>): Result<Workspace> {
        val result = delegate.update(userId, operations)
        val workspace = result.getOrNull() ?: return result

        val params = mutableListOf<String>()

        operations.filterIsInstance<WorkspaceOperation.ControlsOperation>().forEach { op ->
            op.patch.running?.let { isRunning ->
                params.add("running=$isRunning")
                if (op.patch.mode == null) {
                    params.add(if (isRunning) "mode=Manual" else "mode=Auto")
                }
            }
            op.patch.mode?.let { params.add("mode=$it") }
            op.patch.speed?.let { params.add("speed=$it") }
            op.patch.warning?.let { params.add("warning=$it") }
            op.patch.danger?.let { params.add("danger=$it") }
        }

        if (params.isNotEmpty()) {
            val query = params.joinToString("&")
            fetchArduino("$defaultArduinoUrl/cmd?$query")
        }

        return Result.success(workspace)
    }

    private suspend fun fetchArduino(urlString: String): JSONObject? = withContext(Dispatchers.IO) {
        try {
            val url = URL(urlString)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 1500
            conn.readTimeout = 1500
            val response = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(response)
        } catch (_: Exception) {
            null
        }
    }
}
