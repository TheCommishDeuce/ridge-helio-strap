package app.strap.sync

import app.strap.pairing.ServerLink
import app.strap.store.LocalStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sends the phone's outbox to the server (`POST /v1/ingest`).
 *
 * Order matters for the science: raw samples first, oldest first, in pages; then sleep,
 * workouts and counter readings, in as many requests as the server's caps ask for — so every
 * night is derived once its samples are already on the server, and the days those nights touch
 * are re-derived with it. A row is marked sent only after a 200, so an interrupted push resumes
 * where it stopped. [SyncRunner] runs one upload at a time, but a sync can store new rows while
 * one is on: only what a request carried is marked sent.
 *
 * A store from before 0.11.1 also goes up once more as a whole ([LocalStore.startFullUpload]):
 * its records as if they had never been sent, then its samples, after everything new, so a
 * long one never holds the day's data up. It resumes where it stopped.
 */
class PushClient(private val store: LocalStore, private val zones: ZoneLog, private val owner: Owner, private val log: (String) -> Unit) {
    data class Outcome(val samples: Int, val records: Int, val failure: String?)

    fun push(link: ServerLink, onProgress: (String) -> Unit = {}): Outcome {
        if (store.fullUploadDue()) {
            log("full upload: everything goes up once more")
            zones.markUnpushed()
            owner.resendProfile() // sent by [Owner.push], after this
            store.startFullUpload() // last: a start cut short is made again
        }
        // Timezone changes go first (D31): the server dates everything after by them.
        zones.record()
        val changes = zones.unpushed()
        if (changes.length() > 0) {
            onProgress("uploading timezone changes")
            post(link, JSONObject().put("zones", changes))?.let { return Outcome(0, 0, it) }
            zones.markPushed(changes)
        }
        var sent = 0
        while (true) {
            val page = store.unpushedSamples(PAGE)
            if (page.isEmpty()) break
            onProgress("uploading samples: $sent sent")
            val failure = post(link, JSONObject().put("samples", JSONArray(page.map { it.toJson() })))
            if (failure != null) return Outcome(sent, 0, failure)
            store.markSamplesPushed(page)
            sent += page.size
        }
        store.settleRecords(sent = false) // what an upload cut short by the app's end left on its way
        var records = 0
        while (true) {
            val page = store.takeUnpushedRecords() ?: break
            val count = listOf("sleep", "workouts", "daily_totals").sumOf { page.getJSONArray(it).length() }
            // None when the page held only sessions without stages, which the server has no use for.
            if (count > 0) {
                onProgress("uploading sleep, workouts and step counter")
                post(link, page)?.let { store.settleRecords(sent = false); return Outcome(sent, records, it) }
            }
            store.settleRecords(sent = true)
            records += count
        }
        var again = 0
        while (true) {
            val page = store.fullUploadPage(PAGE)
            if (page.isEmpty()) break
            onProgress("uploading your history once more: $again sent")
            post(link, JSONObject().put("samples", JSONArray(page.map { it.toJson() })))?.let { return Outcome(sent + again, records, it) }
            store.fullUploadSent(page.last())
            again += page.size
        }
        store.fullUploadSent(null)
        return Outcome(sent + again, records, null)
    }

    /** Null on success; otherwise a secret-free sentence. */
    private fun post(link: ServerLink, body: JSONObject): String? {
        val conn = URL("${link.baseUrl}/v1/ingest").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 120_000 // a page is stored and derived before the reply
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer ${link.token}")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            when (val code = conn.responseCode) {
                200 -> {
                    log("pushed: " + conn.inputStream.bufferedReader().use { it.readText() })
                    null
                }
                401 -> "The server refused the token. Check it in the settings."
                else -> "The server answered HTTP $code.".also { log("push failed: HTTP $code") }
            }
        } catch (e: IOException) {
            "Could not reach the server: ${e.javaClass.simpleName}".also { log("push failed: ${e.message}") }
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val PAGE = 5_000
    }
}
