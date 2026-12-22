package app.strap.api

import app.strap.pairing.ServerLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

/** The server as the phone's backup (D34): what [app.strap.sync.Owner] and [app.strap.sync.Restore] fetch and send. */
interface BackupServer {
    /** The profile, weights and zones the phone computes with (D34). */
    suspend fun profile(): JSONObject

    /** The server's backup (D34 S5): everything but the samples, then the samples a page at a time. */
    suspend fun backupRecords(): JSONObject

    suspend fun backupSamples(afterTs: Long?, afterMetric: String): JSONObject

    /** Replaces the server's copy of the profile (D34: the phone owns it). */
    suspend fun putProfile(profile: JSONObject): JSONObject

    suspend fun journal(from: LocalDate, to: LocalDate): JSONArray

    suspend fun addJournal(entry: JSONObject): JSONObject

    /** Deletes an entry; one the server no longer has counts as deleted. */
    suspend fun deleteJournal(id: String)

    /** One of the owner's workout changes (D43): returns its id on the server. */
    suspend fun addSession(session: JSONObject): JSONObject

    /** As [deleteJournal]. */
    suspend fun deleteSession(id: String)
}

/** The server over HTTP. Every call returns the parsed JSON or throws [ApiException]. */
class ApiClient(private val link: ServerLink) : BackupServer {
    override suspend fun profile(): JSONObject = get("/v1/profile")

    override suspend fun backupRecords(): JSONObject = get("/v1/backup/records")

    override suspend fun backupSamples(afterTs: Long?, afterMetric: String): JSONObject =
        get("/v1/backup/samples" + (afterTs?.let { "?after_ts=$it&after_metric=" + java.net.URLEncoder.encode(afterMetric, "UTF-8") } ?: ""))

    override suspend fun putProfile(profile: JSONObject): JSONObject = parsed(request("PUT", "/v1/profile", profile.toString()), ::JSONObject)

    override suspend fun journal(from: LocalDate, to: LocalDate): JSONArray = parsed(request("GET", "/v1/journal?from=$from&to=$to", null), ::JSONArray)

    override suspend fun addJournal(entry: JSONObject): JSONObject = parsed(request("POST", "/v1/journal", entry.toString()), ::JSONObject)

    override suspend fun deleteJournal(id: String) = delete("/v1/journal/$id")

    override suspend fun addSession(session: JSONObject): JSONObject = parsed(request("POST", "/v1/sessions", session.toString()), ::JSONObject)

    override suspend fun deleteSession(id: String) = delete("/v1/sessions/$id")

    /**
     * The first try may have reached the server and only its reply got lost: "no such entry" is
     * then the answer to the next one. Any other 404 is not the server's own (a proxy in front of
     * a server that is down answers one too), and stays a failure.
     */
    private suspend fun delete(path: String) {
        try {
            request("DELETE", path, null)
        } catch (e: ApiException) {
            if (e.status != 404 || e.detail?.contains(GONE) != true) throw e
        }
    }

    private suspend fun get(path: String): JSONObject = parsed(request("GET", path, null), ::JSONObject)

    /** A page from something in front of the server (a login, a captive portal) is not its answer. */
    private fun <T> parsed(body: String, parse: (String) -> T): T =
        try { parse(body) } catch (e: JSONException) { throw ApiException("The server's answer could not be read. Check its address in the settings.", e) }

    private suspend fun request(method: String, path: String, body: String?): String = withContext(Dispatchers.IO) {
        val conn = URL(link.baseUrl + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 60_000 // a weight entry re-derives before answering
            conn.setRequestProperty("Authorization", "Bearer ${link.token}")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            when (val code = conn.responseCode) {
                200 -> conn.inputStream.bufferedReader().use { it.readText() }
                401 -> throw ApiException("The server refused the token.")
                else -> throw ApiException("The server answered HTTP $code.", status = code,
                    detail = conn.errorStream?.bufferedReader()?.use { it.readText() })
            }
        } catch (e: IOException) {
            throw ApiException("Could not reach the server.", e)
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        /** How the server's own 404 for a delete begins (`api.py`). */
        const val GONE = "\"no such "
    }
}

/** Why a read or a request failed, in words for the screen; [status] and [detail] are the HTTP answer's, when there was one. */
open class ApiException(message: String, cause: Throwable? = null, val status: Int? = null, val detail: String? = null) : Exception(message, cause)
