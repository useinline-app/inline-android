package app.useinline

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import org.json.JSONException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * One of your waiting rooms. Ask it to let someone in before something that can get busy, such as a checkout:
 *
 * ```
 * val room = InlineRoom(context, "your room's ID")
 * room.enter(activity) { entry ->
 *     if (entry is Entry.LetIn) checkOut(room.headers)
 * }
 * ```
 *
 * People only see the waiting room when there is a line. Send [headers] with every request to your protected
 * API, where the Inline guard checks the pass. The room's secret stays on your server and is never needed here.
 *
 * Use it from the main thread.
 *
 * @param id your waiting room's ID
 * @param whenDown what happens when the waiting room can't be reached
 * @param queue where waiting rooms are. Only for testing.
 */
public class InlineRoom(
    context: Context,
    public val id: String,
    private val whenDown: WhenDown = WhenDown.LET_IN,
    queue: String = "https://queue.useinline.app",
) {
    private val store = context.applicationContext.getSharedPreferences("app.useinline", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val asking = mutableListOf<(Entry) -> Unit>()
    internal val address = "${queue.trimEnd('/')}/r/$id"

    init {
        require(Regex("[a-z0-9]{12}").matches(id)) { "Inline: the room's ID is wrong" }
    }

    /** The pass of someone who was let in, until it ends. */
    public val pass: String?
        get() = store.getString(id, null)?.takeIf { store.getLong("$id.until", 0) > System.currentTimeMillis() }

    /** Send these with every request to your protected API, also without a pass: the guard then knows that it talks to an app. */
    public val headers: Map<String, String>
        get() = mapOf(HEADER to (pass ?: "none"))

    /**
     * Lets someone in, at once or after waiting in line, and tells you how it went on the main thread.
     * Someone who still has a pass goes straight through. Calling it again while it is busy doesn't start a second visit.
     *
     * Turning the phone while someone waits rebuilds [activity], so [done] shouldn't depend on it. Keep what happens
     * next in a ViewModel, or handle the change yourself with `android:configChanges`.
     */
    public fun enter(activity: Activity, done: (Entry) -> Unit) {
        pass?.let { return done(Entry.LetIn(it)) }
        asking += done
        if (asking.size > 1) return
        // Most of the time the room is off, and then the page isn't needed.
        thread(name = "inline", isDaemon = true) {
            val status = status()
            main.post {
                when {
                    status == null -> unavailable()
                    status == "draft" || status == "ended" -> finish(Entry.LetIn(null))
                    activity.isFinishing || activity.isDestroyed -> finish(Entry.Closed)
                    else -> {
                        open[id] = this
                        activity.startActivity(Intent(activity, InlineActivity::class.java).putExtra(InlineActivity.ROOM, id))
                    }
                }
            }
        }
    }

    /**
     * Whether your API's answer is the guard's "wait in line first". Then call [enter] and send the request again.
     * A pass the guard didn't accept is forgotten.
     */
    public fun mustWait(status: Int, body: String?): Boolean {
        if (status != 429 || body == null) return false
        val queued = try {
            JSONObject(body).optJSONObject("error")?.optString("code") == "queue"
        } catch (_: JSONException) {
            false
        }
        if (queued) forget()
        return queued
    }

    /** Forgets the pass, for example after a purchase, so the next visit starts in line again. */
    public fun forget() {
        store.edit().remove(id).remove("$id.until").apply()
    }

    internal fun admitted(pass: String, seconds: Long) {
        store.edit().putString(id, pass).putLong("$id.until", System.currentTimeMillis() + seconds * 1000).apply()
        finish(Entry.LetIn(pass))
    }

    internal fun unavailable() = finish(if (whenDown == WhenDown.LET_IN) Entry.LetIn(null) else Entry.Unavailable)

    internal fun finish(entry: Entry) {
        open.remove(id)
        val waiting = asking.toList()
        asking.clear()
        waiting.forEach { it(entry) }
    }

    /** The room's state, or null when it can't be reached or doesn't exist. */
    private fun status(): String? = try {
        val connection = URL("$address/status").openConnection() as HttpURLConnection
        connection.connectTimeout = PATIENCE
        connection.readTimeout = PATIENCE
        try {
            if (connection.responseCode == 200) JSONObject(connection.inputStream.bufferedReader().readText()).getString("status") else null
        } finally {
            connection.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    public companion object {
        /** The request header that holds the pass. */
        public const val HEADER: String = "X-Inline-Pass"
        private const val PATIENCE = 4000

        /** The rooms whose page is open, for [InlineActivity] to find. */
        internal val open = mutableMapOf<String, InlineRoom>()
    }
}

/** How a visit to the waiting room went. */
public sealed interface Entry {
    /** Go on. There is no pass when the room is off, or can't be reached and lets people in then. */
    public data class LetIn(val pass: String?) : Entry

    /** They closed the waiting room. They keep their place for when they come back. */
    public data object Closed : Entry

    /** The waiting room can't be reached, and [WhenDown.HOLD] says to hold people then. */
    public data object Unavailable : Entry
}

public enum class WhenDown {
    /** Let people in, so a problem at Inline doesn't stop your sales. The guard on your server has the same setting. */
    LET_IN,

    /** Hold them, for an event where a rush would be worse. */
    HOLD,
}
