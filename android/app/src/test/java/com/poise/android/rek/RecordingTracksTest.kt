package com.poise.android.rek

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class RecordingTracksTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun wav(dir: File, name: String, seconds: Int = 43): File =
        File(dir, name).apply { writeBytes(ByteArray(44 + seconds * 48000 * 2)) }

    private fun sidecar(dir: File, id: Long, raw: String, treated: String?, internal: String?) {
        val p = Properties()
        p.setProperty("id", id.toString())
        p.setProperty("rawVoice", raw)
        treated?.let { p.setProperty("treatedVoice", it) }
        internal?.let { p.setProperty("internal", it) }
        p.setProperty("rate", "48000")
        p.setProperty("micOffsetUs", "120000")
        p.setProperty("internalOffsetUs", "0")
        File(dir, "${id}_tracks.properties").outputStream().use { p.store(it, "REK tracks") }
    }

    @Test fun newGalleryRecordingResolvesByExactIdAndByGalleryName() {
        // Pedro's Beta 21 report: a brand-new 43 s gallery recording failed cleanup with
        // "voice track not found". The UI resolved the tracks from the gallery name, but the
        // service rebuilt the video with an empty name (MediaStore videos have no file) and
        // re-derived the id from it. Resolution by the exact recording id must work, and so
        // must resolution from the second-rounded gallery name.
        val dir = tmp.newFolder("recordings")
        val id = 1765834210456L // ms inside the gallery name's second
        wav(dir, "${id}_original.wav")
        wav(dir, "${id}_treated.wav")
        wav(dir, "${id}_internal.wav")
        sidecar(dir, id, "${id}_original.wav", "${id}_treated.wav", "${id}_internal.wav")

        val byId = RecordingTracksStore.findIn(dir, id)
        assertTrue(byId != null && byId.exact)
        assertEquals(id, byId!!.id)
        assertEquals("${id}_original.wav", byId.rawVoice.name)
        assertEquals("${id}_internal.wav", byId.internal?.name)
        assertEquals(120000L, byId.micOffsetUs)

        val approxId = RecordingTracksStore.idFromName(RecordingTracksStore.galleryName(id))
        assertTrue(approxId != null)
        val byName = RecordingTracksStore.findIn(dir, approxId!!)
        assertEquals(id, byName?.id)
        assertTrue(byName!!.exact)
    }

    @Test fun preBeta21RecordingWithoutSidecarResolvesByTrackNames() {
        val dir = tmp.newFolder("recordings")
        val id = 1765820000123L
        wav(dir, "${id}_voice_merged.wav")
        wav(dir, "${id}_treated_shizuku.wav")
        wav(dir, "${id}_shell_call.wav")

        val tracks = RecordingTracksStore.findIn(dir, id)
        assertTrue(tracks != null && !tracks.exact)
        assertEquals("${id}_voice_merged.wav", tracks!!.rawVoice.name)
        assertEquals("${id}_treated_shizuku.wav", tracks.treatedVoice?.name)
        assertEquals("${id}_shell_call.wav", tracks.internal?.name)
    }

    @Test fun recordingWithoutVoiceTrackResolvesToNull() {
        val dir = tmp.newFolder("recordings")
        val id = 1765820000456L
        wav(dir, "${id}_internal.wav") // internal audio only: no mic track to clean
        assertNull(RecordingTracksStore.findIn(dir, id))
        assertFalse(File(dir, "${id}_tracks.properties").exists())
    }
}
