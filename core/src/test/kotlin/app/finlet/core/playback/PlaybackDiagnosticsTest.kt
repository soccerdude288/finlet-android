package app.finlet.core.playback

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Recorder
//
// Clocks are injected (never system time in tests) so every timestamp and
// report offset is deterministic.

class PlaybackDiagnosticsTest {

    private var uptime: Double = 1000.0
    private var wallDate: Instant = Instant.ofEpochSecond(1_754_300_000) // 2025-08-04T09:33:20Z
    private lateinit var diagnostics: PlaybackDiagnostics

    @Before
    fun setUp() {
        uptime = 1000.0
        diagnostics = PlaybackDiagnostics(
            uptime = { uptime },
            now = { wallDate },
        )
    }

    // Ring buffer

    @Test
    fun `ring caps at 400 dropping oldest`() {
        for (i in 0 until 450) {
            uptime = 1000.0 + i
            diagnostics.record(PlaybackDiagKind.NETWORK, "event $i")
        }
        val events = diagnostics.recentEvents(limit = 1000)
        assertEquals(400, events.size)
        assertEquals("oldest 50 must be dropped", "event 50", events.first().detail)
        assertEquals("event 449", events.last().detail)
    }

    @Test
    fun `events keep insertion order and stamped clock`() {
        uptime = 1000.0
        diagnostics.record(PlaybackDiagKind.RESOLVE, "directPlay")
        uptime = 1002.5
        diagnostics.record(PlaybackDiagKind.STALL_DETECTED, "buffer empty")

        val events = diagnostics.recentEvents(limit = 10)
        assertEquals(
            listOf(PlaybackDiagKind.RESOLVE, PlaybackDiagKind.STALL_DETECTED),
            events.map { it.kind },
        )
        assertEquals(1000.0, events[0].wallClock, 0.0)
        assertEquals(1002.5, events[1].wallClock, 0.0)
    }

    // recentEvents

    @Test
    fun `recentEvents limit returns newest oldest first`() {
        for (i in 0 until 5) {
            uptime = 1000.0 + i
            diagnostics.record(PlaybackDiagKind.SEEK, "seek $i")
        }
        val recent = diagnostics.recentEvents(limit = 2)
        assertEquals(listOf("seek 3", "seek 4"), recent.map { it.detail })
        assertEquals(emptyList<PlaybackDiagEvent>(), diagnostics.recentEvents(limit = 0))
    }

    // beginSession

    @Test
    fun `beginSession records lifecycle marker and keeps prior tail`() {
        uptime = 990.0
        diagnostics.record(PlaybackDiagKind.ERROR, "old session stall")
        uptime = 1000.0
        diagnostics.beginSession(context = "item=abc method=directStream host=media-server")

        val events = diagnostics.recentEvents(limit = 10)
        assertEquals("prior tail must survive beginSession", 2, events.size)
        assertEquals("old session stall", events[0].detail)
        assertEquals(PlaybackDiagKind.LIFECYCLE, events[1].kind)
        assertEquals("beginSession: item=abc method=directStream host=media-server", events[1].detail)
        assertEquals(1000.0, events[1].wallClock, 0.0)
    }

    // report

    @Test
    fun `report formatting`() {
        uptime = 990.0
        diagnostics.record(PlaybackDiagKind.NETWORK, "wifi -> ethernet") // pre-session tail
        uptime = 1000.0
        diagnostics.beginSession(context = "item=abc")
        uptime = 1123.44
        diagnostics.record(PlaybackDiagKind.STALL_DETECTED, "playhead frozen 4s")

        val report = diagnostics.report(
            context = "Finlet build 13 / tvOS / item abc / directStream / 192.168.1.50"
        )

        // Header: caller-supplied context, absolute session date, count.
        assertTrue(report.contains("Finlet build 13 / tvOS / item abc / directStream / 192.168.1.50"))
        assertTrue(
            "session start must print as an absolute date:\n$report",
            report.contains("2025-08-04T09:33:20Z"),
        )
        assertTrue(report.contains("Events: 3"))

        // Events: "+123.4s [kind] detail", relative to session start,
        // pre-session tail negative, most recent last.
        assertTrue(report, report.contains("-10.0s [network] wifi -> ethernet"))
        assertTrue(report, report.contains("+0.0s [lifecycle] beginSession: item=abc"))
        assertTrue(report, report.contains("+123.4s [stallDetected] playhead frozen 4s"))

        val lines = report.split("\n")
        assertEquals("+123.4s [stallDetected] playhead frozen 4s", lines.last())
    }

    @Test
    fun `report without session anchors on first event`() {
        uptime = 500.0
        diagnostics.record(PlaybackDiagKind.RESOLVE, "localFile")
        uptime = 501.2
        diagnostics.record(PlaybackDiagKind.LIFECYCLE, "player appeared")

        val report = diagnostics.report(context = "ctx")
        assertTrue(report, report.contains("Session start: (no session begun)"))
        assertTrue(report, report.contains("+0.0s [resolve] localFile"))
        assertTrue(report, report.contains("+1.2s [lifecycle] player appeared"))
    }
}
