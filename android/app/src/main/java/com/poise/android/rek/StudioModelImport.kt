package com.poise.android.rek

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File

/** Only a user-selected self-contained glTF 2.0 document. No path resolution,
 * network downloads, zip extraction, or access to neighboring storage files. */
internal object StudioModelImport {
    const val MAX_BYTES = 48 * 1024 * 1024
    private const val GLB_MAGIC = 0x46546c67
    private const val JSON_CHUNK = 0x4e4f534a

    fun document(bytes: ByteArray): JSONObject {
        require(bytes.size in 4..MAX_BYTES)
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val json=if(b.getInt(0)==GLB_MAGIC) {
            require(bytes.size>=20 && b.getInt(4)==2 && b.getInt(8)==bytes.size)
            val n=b.getInt(12)
            require(n in 2..(bytes.size-20) && n%4==0 && b.getInt(16)==JSON_CHUNK)
            String(bytes,20,n,Charsets.UTF_8).trimEnd(' ','\u0000','\n','\r','\t')
        } else String(bytes,Charsets.UTF_8).removePrefix("\uFEFF")
        val doc=JSONObject(json)
        require(doc.getJSONObject("asset").getString("version")=="2.0")
        require((doc.optJSONArray("meshes")?.length() ?: 0)>0)
        for(name in listOf("buffers","images")) {
            val items=doc.optJSONArray(name) ?: continue
            for(i in 0 until items.length()) {
                val item=items.getJSONObject(i)
                if(item.has("uri")) {
                    val uri=item.getString("uri")
                    require(uri.startsWith("data:") && uri.substringBefore(',').endsWith(";base64")) {
                        "External resources are not supported"
                    }
                }
                if(name=="buffers") require(item.getLong("byteLength") in 0L..MAX_BYTES.toLong())
            }
        }
        // Bound geometry allocation even when a very small file declares huge accessors.
        var values=0L
        val accessors=doc.optJSONArray("accessors")
        if(accessors!=null) for(i in 0 until accessors.length()) {
            val count=accessors.getJSONObject(i).getLong("count")
            require(count in 0L..2_000_000L)
            values+=count
            require(values<=12_000_000L)
        }
        return doc
    }
    fun read(file: File): ByteArray {
        require(file.length() in 4L..MAX_BYTES.toLong())
        return file.readBytes().also { document(it) }
    }
    fun import(context: Context, uri: Uri): StudioLayer {
        require(uri.scheme=="content")
        val id=studioId()
        val file=StudioProjects.modelAsset(context,id)
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                file.outputStream().use { output ->
                    val buffer=ByteArray(32768)
                    var total=0L
                    while(true) {
                        if(Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n=input.read(buffer)
                        if(n<0)break
                        total+=n
                        require(total<=MAX_BYTES)
                        output.write(buffer,0,n)
                    }
                }
            }
            read(file)
            return StudioLayer(source=StudioSource.AVATAR3D,name="Avatar 3D",value=id,rect=StudioRect(.64f,.4f,.34f,.58f))
        } catch(e:Exception) { file.delete(); throw e }
    }
}
