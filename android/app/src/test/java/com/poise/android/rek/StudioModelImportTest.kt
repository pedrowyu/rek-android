package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class StudioModelImportTest {
    private val valid="""{"asset":{"version":"2.0"},"meshes":[{"primitives":[]}],"buffers":[{"byteLength":4,"uri":"data:application/octet-stream;base64,AAAAAA=="}]}"""
    @Test fun acceptsEmbeddedGltf() {
        assertEquals("2.0",StudioModelImport.document(valid.toByteArray()).getJSONObject("asset").getString("version"))
    }
    @Test fun rejectsExternalUri() {
        assertThrows(IllegalArgumentException::class.java) {
            StudioModelImport.document(valid.replace("data:application/octet-stream;base64,AAAAAA==","https://example.com/mesh.bin").toByteArray())
        }
    }
    @Test fun acceptsGlbHeaderAndRejectsTruncation() {
        val json=valid.padEnd((valid.length+3)/4*4,' ').toByteArray()
        val file=ByteBuffer.allocate(20+json.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x46546c67).putInt(2).putInt(20+json.size).putInt(json.size).putInt(0x4e4f534a).put(json).array()
        assertEquals("2.0",StudioModelImport.document(file).getJSONObject("asset").getString("version"))
        assertThrows(IllegalArgumentException::class.java) { StudioModelImport.document(file.copyOf(file.size-1)) }
    }
}
