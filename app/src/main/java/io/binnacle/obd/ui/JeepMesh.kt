package io.binnacle.obd.ui

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Loads the parametric articulated 2015 Jeep Wrangler JK Sahara binary mesh (`jeep_jk_sahara.j3d`).
 * Vertex layout per float10 stride: (x, y, z, nx, ny, nz, r, g, b, matId) in local space relative to pivot.
 */
class JeepMesh(val parts: List<PartData>) {
    data class PartData(
        val name: String,
        val partId: Int,
        val isGlass: Boolean,
        val pivotX: Float,
        val pivotY: Float,
        val pivotZ: Float,
        val vertexCount: Int,
        val vertices: FloatArray,
    )

    companion object {
        const val FLOATS_PER_VERTEX = 10
        const val BYTES_PER_VERTEX = FLOATS_PER_VERTEX * 4

        fun loadFromAssets(ctx: Context, assetPath: String = "jeep3d/jeep_jk_sahara.j3d"): JeepMesh =
            ctx.assets.open(assetPath).use { parse(it.readBytes()) }

        fun parse(bytes: ByteArray): JeepMesh {
            require(bytes.size >= 6) { "Invalid .j3d file: too short (${bytes.size} bytes)" }
            require(
                bytes[0] == 'J'.code.toByte() &&
                    bytes[1] == '3'.code.toByte() &&
                    bytes[2] == 'D'.code.toByte() &&
                    bytes[3] == '1'.code.toByte()
            ) { "Invalid .j3d magic header" }

            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(4)
            val partCount = bb.short.toInt() and 0xFFFF
            val parts = ArrayList<PartData>(partCount)

            repeat(partCount) {
                val nameLen = bb.short.toInt() and 0xFFFF
                val nameBytes = ByteArray(nameLen)
                bb.get(nameBytes)
                val name = String(nameBytes, Charsets.UTF_8)
                val partId = bb.get().toInt() and 0xFF
                val flags = bb.get().toInt() and 0xFF
                val isGlass = (flags and 1) != 0
                val px = bb.float
                val py = bb.float
                val pz = bb.float
                val vCount = bb.int
                require(vCount >= 0 && vCount % 3 == 0) { "Invalid vertexCount $vCount for part $name" }
                val floats = FloatArray(vCount * FLOATS_PER_VERTEX)
                bb.asFloatBuffer().get(floats)
                bb.position(bb.position() + floats.size * 4)
                parts += PartData(name, partId, isGlass, px, py, pz, vCount, floats)
            }
            return JeepMesh(parts)
        }
    }
}
