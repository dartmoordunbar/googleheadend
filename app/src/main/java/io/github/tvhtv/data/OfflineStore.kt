package io.github.tvhtv.data

import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Serializable
internal data class Lineup(
    val channels: List<Channel>,
    val services: Map<String, SatelliteService> = emptyMap(),
)

@OptIn(ExperimentalSerializationApi::class)
internal class OfflineStore(dir: File, config: ServerConfig) {
    private val id = MessageDigest.getInstance("SHA-256")
        .digest(listOf(config.baseUrl, config.username, config.password, config.htspPort).joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }
    val lineup = AtomicFile(File(dir, "$id-channels.gz"))
    val guide = AtomicFile(File(dir, "$id-guide.gz"))

    suspend inline fun <reified T> read(file: AtomicFile): T? = withContext(Dispatchers.IO) {
        try {
            file.openRead().use { input ->
                GZIPInputStream(input).use { Json.decodeFromStream<T>(it) }
            }
        } catch (_: Exception) {
            null // A missing or incompatible snapshot must not prevent online startup.
        }
    }

    suspend inline fun <reified T> write(file: AtomicFile, value: T) = withContext(Dispatchers.IO) {
        try {
            val stream = file.startWrite()
            try {
                val gzip = GZIPOutputStream(stream)
                Json.encodeToStream(value, gzip)
                gzip.finish()
                file.finishWrite(stream)
                gzip.close()
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        } catch (e: Exception) {
            Log.w("OfflineStore", "Could not persist TV data", e)
        }
    }
}
