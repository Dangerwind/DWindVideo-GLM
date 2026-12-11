package dev.dwind.motion

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Persistence codec: round trips, damaged records and pruning against a new duration. */
@RunWith(AndroidJUnit4::class)
class EntryCodecTest {
    private val uri = "content://test/video.mp4"

    @Test
    fun round_trip_keeps_every_field() {
        val entry = Entry(
            uri, "clip.mp4", 1234567890L, 65_000L, visible = true,
            study = Study(
                points = Points(1000, 2000, 3000, 4000), speed = .25f, enter = 20, exit = 15,
                repeat = true, muted = true, muteSlow = true,
                view = Viewport(2.5f, .7f, .3f), position = 5000
            )
        )
        val decoded = EntryCodec.decode(uri, EntryCodec.encode(entry))
        assertEquals("clip.mp4", decoded.name)
        assertEquals(1234567890L, decoded.opened)
        assertEquals(65_000L, decoded.duration)
        assertTrue(decoded.visible)
        assertEquals(entry.study, decoded.study)
        assertFalse(decoded.repaired)
    }

    @Test
    fun defaults_survive_partial_records() {
        val decoded = EntryCodec.decode(uri, """{"version":1,"name":"n.mp4"}""")
        assertEquals("n.mp4", decoded.name)
        assertEquals(SpeedProfile.DEFAULT_SPEED, decoded.study.speed, 1e-6f)
        assertEquals(10, decoded.study.enter)
        assertNull(decoded.study.points.a)
        assertEquals(1f, decoded.study.view.zoom, 1e-6f)
    }

    @Test
    fun damaged_json_falls_back_to_defaults() {
        val decoded = EntryCodec.decode(uri, "{not json at all")
        assertEquals("video.mp4", decoded.name)
        assertNotNull(decoded.study)
        assertTrue(decoded.repaired)
    }

    @Test
    fun wrong_version_is_repaired() {
        val decoded = EntryCodec.decode(uri, """{"version":99}""")
        assertTrue(decoded.repaired)
    }

    @Test
    fun points_beyond_new_duration_are_pruned() {
        val raw = EntryCodec.encode(
            Entry(uri, "n.mp4", 0, 60_000, study = Study(points = Points(1000, 2000, 3000, 50_000), repeat = true))
        )
        // Simulate the file becoming 4 seconds long: decode with a manually lowered duration.
        val obj = org.json.JSONObject(raw).put("duration", 4_000)
        val decoded = EntryCodec.decode(uri, obj.toString())
        // A/B/C stay valid; D is clamped to 4000 rather than dropped (still within duration).
        assertEquals(4000L, decoded.study.points.d)
        assertNotNull(decoded.study.points.a)
        assertTrue(decoded.repaired)
    }

    @Test
    fun nan_and_infinite_numbers_are_repaired() {
        // org.json forbids putting NaN directly; the stored text may still contain it
        // (hand-edited or written by an older version), so inject raw JSON.
        val raw = """{"version":1,"speed":NaN,"zoom":-Infinity}"""
        val decoded = EntryCodec.decode(uri, raw)
        assertEquals(SpeedProfile.DEFAULT_SPEED, decoded.study.speed, 1e-6f)
        assertEquals(1f, decoded.study.view.zoom, 1e-6f)
    }

    @Test
    fun null_points_round_trip() {
        val entry = Entry(uri, "n.mp4", 1, study = Study(points = Points(b = 3000, c = 8000)))
        val decoded = EntryCodec.decode(uri, EntryCodec.encode(entry))
        assertNull(decoded.study.points.a)
        assertNull(decoded.study.points.d)
        assertEquals(3000L, decoded.study.points.b)
        assertEquals(8000L, decoded.study.points.c)
    }
}
