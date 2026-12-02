package za.co.maxtmedia.mobileremote.rfb

import java.io.DataInputStream
import java.io.IOException
import java.util.zip.Inflater

/**
 * Turns the server's picture data into pixels.
 * Handles Raw, CopyRect, Tight (incl. JPEG) and ZRLE: what wayvnc sends.
 * Pixel format is always ours: 32-bit little-endian 0x00RRGGBB.
 */
class Decoders(private val jpeg: JpegDecoder) {
    private val tightStreams = Array(4) { Inflater() }
    private val zrleStream = Inflater()
    private var buf = ByteArray(1 shl 16)

    fun decode(enc: Int, x: Int, y: Int, w: Int, h: Int, input: DataInputStream, fb: Framebuffer) {
        when (enc) {
            RfbClient.ENC_RAW -> raw(x, y, w, h, input, fb)
            RfbClient.ENC_COPY_RECT -> copyRect(x, y, w, h, input, fb)
            RfbClient.ENC_TIGHT -> tight(x, y, w, h, input, fb)
            RfbClient.ENC_ZRLE -> zrle(x, y, w, h, input, fb)
            else -> throw IOException("Server sent an encoding we didn't ask for: $enc")
        }
    }

    private fun need(n: Int): ByteArray {
        if (buf.size < n) buf = ByteArray(maxOf(n, buf.size * 2))
        return buf
    }

    // ----- Raw -----

    private fun raw(x: Int, y: Int, w: Int, h: Int, input: DataInputStream, fb: Framebuffer) {
        val row = need(w * 4)
        val px = fb.pixels; val stride = fb.width
        for (j in 0 until h) {
            input.readFully(row, 0, w * 4)
            var o = (y + j) * stride + x
            var i = 0
            repeat(w) {
                px[o++] = OPAQUE or ((row[i + 2].toInt() and 0xFF) shl 16) or
                    ((row[i + 1].toInt() and 0xFF) shl 8) or (row[i].toInt() and 0xFF)
                i += 4
            }
        }
    }

    // ----- CopyRect -----

    private fun copyRect(x: Int, y: Int, w: Int, h: Int, input: DataInputStream, fb: Framebuffer) {
        val sx = input.readUnsignedShort(); val sy = input.readUnsignedShort()
        val px = fb.pixels; val stride = fb.width
        if (sy < y) {
            for (j in h - 1 downTo 0) System.arraycopy(px, (sy + j) * stride + sx, px, (y + j) * stride + x, w)
        } else {
            for (j in 0 until h) System.arraycopy(px, (sy + j) * stride + sx, px, (y + j) * stride + x, w)
        }
    }

    // ----- Tight -----

    private fun compactLength(input: DataInputStream): Int {
        var b = input.readUnsignedByte()
        var len = b and 0x7F
        if (b and 0x80 != 0) {
            b = input.readUnsignedByte()
            len = len or ((b and 0x7F) shl 7)
            if (b and 0x80 != 0) {
                b = input.readUnsignedByte()
                len = len or (b shl 14)
            }
        }
        return len
    }

    private fun tight(x: Int, y: Int, w: Int, h: Int, input: DataInputStream, fb: Framebuffer) {
        val ctl = input.readUnsignedByte()
        for (i in 0..3) if (ctl and (1 shl i) != 0) tightStreams[i].reset()
        val kind = ctl shr 4
        when {
            kind == 0x08 -> { // fill
                val c = readTPixel(input)
                fill(fb, x, y, w, h, c)
            }
            kind == 0x09 -> { // JPEG
                val len = compactLength(input)
                val data = ByteArray(len)
                input.readFully(data)
                jpeg.decode(data, fb, x, y, w, h)
            }
            kind > 0x09 -> throw IOException("Bad Tight data")
            else -> tightBasic(kind, x, y, w, h, input, fb)
        }
    }

    private fun readTPixel(input: DataInputStream): Int {
        val r = input.readUnsignedByte(); val g = input.readUnsignedByte(); val b = input.readUnsignedByte()
        return OPAQUE or (r shl 16) or (g shl 8) or b
    }

    private fun tightBasic(kind: Int, x: Int, y: Int, w: Int, h: Int, input: DataInputStream, fb: Framebuffer) {
        val stream = tightStreams[kind and 0x03]
        val filter = if (kind and 0x04 != 0) input.readUnsignedByte() else 0
        var palette = IntArray(0)
        val size = when (filter) {
            0, 2 -> w * h * 3
            1 -> {
                val n = input.readUnsignedByte() + 1
                palette = IntArray(n) { readTPixel(input) }
                if (n == 2) ((w + 7) / 8) * h else w * h
            }
            else -> throw IOException("Unknown Tight filter $filter")
        }
        val data = ByteArray(size)
        if (size < 12) {
            input.readFully(data)
        } else {
            val len = compactLength(input)
            val packed = need(len)
            input.readFully(packed, 0, len)
            inflate(stream, packed, len, data, size)
        }
        val px = fb.pixels; val stride = fb.width
        when (filter) {
            0 -> {
                var i = 0
                for (j in 0 until h) {
                    var o = (y + j) * stride + x
                    repeat(w) {
                        px[o++] = OPAQUE or ((data[i].toInt() and 0xFF) shl 16) or
                            ((data[i + 1].toInt() and 0xFF) shl 8) or (data[i + 2].toInt() and 0xFF)
                        i += 3
                    }
                }
            }
            1 -> if (palette.size == 2) {
                val rowBytes = (w + 7) / 8
                for (j in 0 until h) {
                    var o = (y + j) * stride + x
                    for (i in 0 until w) {
                        val bit = (data[j * rowBytes + i / 8].toInt() shr (7 - (i and 7))) and 1
                        px[o++] = palette[bit]
                    }
                }
            } else {
                var i = 0
                for (j in 0 until h) {
                    var o = (y + j) * stride + x
                    repeat(w) { px[o++] = palette[(data[i++].toInt() and 0xFF).coerceAtMost(palette.size - 1)] }
                }
            }
            2 -> gradient(data, x, y, w, h, fb)
        }
    }

    private fun gradient(data: ByteArray, x: Int, y: Int, w: Int, h: Int, fb: Framebuffer) {
        val px = fb.pixels; val stride = fb.width
        val prev = IntArray(w * 3); val cur = IntArray(w * 3)
        var i = 0
        for (j in 0 until h) {
            for (c in 0 until w) {
                for (k in 0..2) {
                    val left = if (c > 0) cur[(c - 1) * 3 + k] else 0
                    val up = prev[c * 3 + k]
                    val upLeft = if (c > 0) prev[(c - 1) * 3 + k] else 0
                    val predict = (left + up - upLeft).coerceIn(0, 255)
                    cur[c * 3 + k] = (data[i++].toInt() + predict) and 0xFF
                }
                px[(y + j) * stride + x + c] = OPAQUE or (cur[c * 3] shl 16) or (cur[c * 3 + 1] shl 8) or cur[c * 3 + 2]
            }
            System.arraycopy(cur, 0, prev, 0, cur.size)
        }
    }

    // ----- ZRLE -----

    private var zrleData = ByteArray(0)
    private var zp = 0

    private fun zrle(x: Int, y: Int, w: Int, h: Int, input: DataInputStream, fb: Framebuffer) {
        val len = input.readInt()
        val packed = need(len)
        input.readFully(packed, 0, len)
        // Unpack everything for this rectangle in one go. Worst case is raw: 3 bytes a pixel + a byte a tile.
        val max = w * h * 3 + ((w + 63) / 64) * ((h + 63) / 64) * (1 + 128 * 3) + 64
        if (zrleData.size < max) zrleData = ByteArray(max)
        zrleStream.setInput(packed, 0, len)
        var got = 0
        while (!zrleStream.needsInput() && got < zrleData.size) {
            val n = zrleStream.inflate(zrleData, got, zrleData.size - got)
            if (n == 0 && zrleStream.needsDictionary()) throw IOException("ZRLE needs a dictionary")
            got += n
            if (n == 0) break
        }
        zp = 0
        val px = fb.pixels; val stride = fb.width
        var ty = 0
        while (ty < h) {
            val th = minOf(64, h - ty)
            var tx = 0
            while (tx < w) {
                val tw = minOf(64, w - tx)
                zrleTile(px, stride, x + tx, y + ty, tw, th)
                tx += 64
            }
            ty += 64
        }
    }

    private fun cpixel(): Int {
        val d = zrleData
        val v = (d[zp].toInt() and 0xFF) or ((d[zp + 1].toInt() and 0xFF) shl 8) or ((d[zp + 2].toInt() and 0xFF) shl 16)
        zp += 3
        return OPAQUE or v
    }

    private fun zrleTile(px: IntArray, stride: Int, x: Int, y: Int, w: Int, h: Int) {
        val sub = zrleData[zp++].toInt() and 0xFF
        when {
            sub == 0 -> for (j in 0 until h) { var o = (y + j) * stride + x; repeat(w) { px[o++] = cpixel() } }
            sub == 1 -> { val c = cpixel(); for (j in 0 until h) java.util.Arrays.fill(px, (y + j) * stride + x, (y + j) * stride + x + w, c) }
            sub in 2..16 -> {
                val pal = IntArray(sub) { cpixel() }
                val bits = when { sub == 2 -> 1; sub <= 4 -> 2; else -> 4 }
                val mask = (1 shl bits) - 1
                for (j in 0 until h) {
                    var o = (y + j) * stride + x
                    var shift = 8; var byte = 0
                    repeat(w) {
                        if (shift == 0 || shift == 8) { byte = zrleData[zp++].toInt() and 0xFF; shift = 8 }
                        shift -= bits
                        px[o++] = pal[((byte shr shift) and mask).coerceAtMost(sub - 1)]
                    }
                }
            }
            sub == 128 -> runs(px, stride, x, y, w, h, null)
            sub >= 130 -> {
                val pal = IntArray(sub - 128) { cpixel() }
                runs(px, stride, x, y, w, h, pal)
            }
            else -> throw IOException("Bad ZRLE tile type $sub")
        }
    }

    private fun runs(px: IntArray, stride: Int, x: Int, y: Int, w: Int, h: Int, pal: IntArray?) {
        var i = 0
        val total = w * h
        while (i < total) {
            val c: Int
            var len = 1
            if (pal == null) {
                c = cpixel()
                len = runLength()
            } else {
                val idx = zrleData[zp++].toInt() and 0xFF
                c = pal[(idx and 0x7F).coerceAtMost(pal.size - 1)]
                if (idx and 0x80 != 0) len = runLength()
            }
            repeat(len) {
                if (i < total) { px[(y + i / w) * stride + x + i % w] = c; i++ }
            }
        }
    }

    private fun runLength(): Int {
        var len = 1
        while (true) {
            val b = zrleData[zp++].toInt() and 0xFF
            len += b
            if (b != 255) return len
        }
    }

    // ----- shared -----

    private fun inflate(stream: Inflater, packed: ByteArray, len: Int, out: ByteArray, size: Int) {
        stream.setInput(packed, 0, len)
        var got = 0
        while (got < size) {
            val n = stream.inflate(out, got, size - got)
            if (n == 0) {
                if (stream.needsInput() || stream.needsDictionary()) throw IOException("Picture data cut short")
            }
            got += n
        }
    }

    private fun fill(fb: Framebuffer, x: Int, y: Int, w: Int, h: Int, c: Int) {
        val px = fb.pixels; val stride = fb.width
        for (j in 0 until h) java.util.Arrays.fill(px, (y + j) * stride + x, (y + j) * stride + x + w, c)
    }

    companion object {
        const val OPAQUE = 0xFF000000.toInt()
    }
}
