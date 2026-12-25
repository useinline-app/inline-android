package app.useinline

import android.app.Activity
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35])
class InlineRoomTest {
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    private var status = "open"
    private var code = 200
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val answers = mutableListOf<Entry>()

    /** Just enough of a server to answer with the room's status. */
    @Before fun start() {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val asked = socket.getInputStream().bufferedReader().readLine()
                    val body = """{"status":"$status"}"""
                    val answer = if (asked.startsWith("GET /r/$ID/status ")) code else 404
                    socket.getOutputStream().write("HTTP/1.1 $answer -\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
            }
        }
    }

    @After fun stop() {
        server.close()
        InlineRoom.open.clear()
    }

    private fun room(whenDown: WhenDown = WhenDown.LET_IN) = InlineRoom(activity, ID, whenDown, "http://127.0.0.1:${server.localPort}/")

    /** Waits for the status check, which runs on its own thread. */
    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!done() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("took too long", done())
    }

    /** Opens the page the way Android would, after [InlineRoom.enter] asked for it. */
    private fun page(room: InlineRoom) = run {
        room.enter(activity) { answers += it }
        var intent = shadowOf(activity).nextStartedActivity
        until { intent = intent ?: shadowOf(activity).nextStartedActivity; intent != null }
        Robolectric.buildActivity(InlineActivity::class.java, intent).setup()
    }

    @Test fun `goes straight on when the room is off`() {
        for (off in listOf("draft", "ended")) {
            status = off
            answers.clear()
            room().enter(activity) { answers += it }
            until { answers.isNotEmpty() }
            assertEquals(listOf(Entry.LetIn(null)), answers)
        }
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun `does what the owner chose when the room can't be reached`() {
        code = 500
        room().enter(activity) { answers += it }
        until { answers.size == 1 }
        room(WhenDown.HOLD).enter(activity) { answers += it }
        until { answers.size == 2 }
        assertEquals(listOf(Entry.LetIn(null), Entry.Unavailable), answers)
    }

    @Test fun `keeps the pass, sends it, and doesn't ask again while it lasts`() {
        val room = room()
        assertEquals(mapOf("X-Inline-Pass" to "none"), room.headers)
        val page = page(room)
        assertTrue(shadowOf(page.get().web()).lastLoadedUrl.endsWith("/r/$ID?app=1"))
        page.get().hear("""{"type":"waiting"}""")
        page.get().hear("""{"type":"admitted","pass":"a.b","seconds":60}""")
        assertTrue(page.get().isFinishing)
        assertEquals(listOf<Entry>(Entry.LetIn("a.b")), answers)
        assertEquals(mapOf("X-Inline-Pass" to "a.b"), room().headers)
        room().enter(activity) { answers += it }
        assertEquals(2, answers.size)
        page.pause().stop().destroy()
        assertEquals(2, answers.size)

        room.admitted("c.d", 0)
        assertNull(room.pass)
    }

    @Test fun `closing it answers once, also when it was asked twice`() {
        val room = room()
        val page = page(room)
        room.enter(activity) { answers += it }
        page.get().finish()
        page.pause().stop().destroy()
        assertEquals(listOf<Entry>(Entry.Closed, Entry.Closed), answers)
    }

    @Test fun `gives up on a page that says nothing, but not on one that is shown`() {
        val quiet = page(room(WhenDown.HOLD))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        assertEquals(listOf<Entry>(Entry.Unavailable), answers)
        quiet.pause().stop().destroy()

        answers.clear()
        val line = page(room(WhenDown.HOLD))
        line.get().hear("""{"type":"waiting"}""")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertEquals(emptyList<Entry>(), answers)
        line.get().hear("not json")
        line.get().hear("""{"type":"admitted"}""")
        assertFalse(line.get().isFinishing)
        line.get().hear("""{"type":"open"}""")
        assertEquals(listOf<Entry>(Entry.LetIn(null)), answers)
    }

    @Test fun `closes itself when Android restarted the app`() {
        InlineRoom.open.clear()
        assertTrue(Robolectric.buildActivity(InlineActivity::class.java).create().get().isFinishing)
    }

    @Test fun `recognises the guard, and forgets the pass it refused`() {
        val room = room()
        room.admitted("a.b", 60)
        assertFalse(room.mustWait(200, "{}"))
        assertFalse(room.mustWait(429, null))
        assertFalse(room.mustWait(429, "Too many requests"))
        assertFalse(room.mustWait(429, """{"error":"slow down"}"""))
        assertEquals("a.b", room.pass)
        assertTrue(room.mustWait(429, """{"error":{"code":"queue","url":"https://queue.useinline.app/r/x"}}"""))
        assertNull(room.pass)
    }

    @Test fun `refuses an ID that can't be one`() {
        assertThrows(IllegalArgumentException::class.java) { InlineRoom(activity, "https://evil.example") }
    }

    private companion object {
        const val ID = "aaaaaaaaaaaa"
    }
}

/** The page, wherever it is on the screen. */
private fun InlineActivity.web(): android.webkit.WebView {
    fun find(view: android.view.View): android.webkit.WebView? = when (view) {
        is android.webkit.WebView -> view
        is android.view.ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
        else -> null
    }
    return find(window.decorView)!!
}
