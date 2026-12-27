package app.huipai

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * 实况照片的文件格式（Google 的 Motion Photo）：前面是一张普通照片，视频原样接在后面；照片开头的说明里写着视频有多长、
 * 哪一刻是照片。不认识的软件看到的就是一张照片。写法参考了 MotionSaver 和 AppleLivePhotoConvert（都是 MIT）。
 */
object Pack {
    private val XMP = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray()
    private val EXIF = "Exif\u0000\u0000".toByteArray()

    /** [at] 是照片在视频里的第几微秒。 */
    fun write(jpeg: ByteArray, video: ByteArray, at: Long, out: OutputStream) {
        // 照片开头是一段一段的说明：拍摄参数那段改一下，我们的说明跟在它后面，其他的照抄
        val parts = segments(jpeg, jpeg.size)
        val exif = parts.find { jpeg.has(EXIF, it.first + 4) }
        out.write(jpeg, 0, 2)
        out.segment(mark(if (exif != null) jpeg.copyOfRange(exif.first + 4, exif.last + 1) else EXIF + byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 0, 0, 0, 0, 0)))
        out.segment(XMP + about(video.size, at).toByteArray())
        for (p in parts) if (p != exif && !jpeg.has(XMP, p.first + 4)) out.write(jpeg, p.first, p.last + 1 - p.first)
        val rest = parts.lastOrNull()?.let { it.last + 1 } ?: 2
        out.write(jpeg, rest, jpeg.size - rest)
        out.write(video)
    }

    /** 照片后面跟着的视频有多长、照片是其中第几微秒；没有就是 null。[head] 是文件开头的十几万个字节。 */
    fun video(head: ByteArray, size: Int): Pair<Long, Long>? {
        val x = segments(head, size).find { head.has(XMP, it.first + 4) } ?: return null
        val s = String(head, x.first, x.last + 1 - x.first)
        fun find(what: String) = Regex("$what=\"(\\d+)\"").find(s)?.groupValues?.get(1)?.toLong()
        return (find("MicroVideoOffset") ?: find("Semantic=\"MotionPhoto\"[^>]*Length"))?.takeIf { it > 0 }?.let { it to (find("PresentationTimestampUs") ?: 0) }
    }

    /** 开头各段说明的位置（从 FF 到段尾），到图像数据为止。 */
    private fun segments(b: ByteArray, size: Int) = buildList {
        var i = 2
        while (i + 4 < size && b[i] == 0xFF.toByte() && b[i + 1].toInt() and 0xF0 == 0xE0) {
            val end = i + 2 + (b[i + 2].toInt() and 255 shl 8 or (b[i + 3].toInt() and 255))
            if (end > size) break
            add(i until end)
            i = end
        }
    }

    private fun ByteArray.has(what: ByteArray, at: Int) = at + what.size <= size && what.indices.all { this[at + it] == what[it] }

    private fun OutputStream.segment(b: ByteArray) {
        write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (b.size + 2 shr 8).toByte(), (b.size + 2).toByte()))
        write(b)
    }

    /**
     * 有的手机相册除了那段说明，还要看拍摄参数里的 0x8897 是不是 1，系统的工具写不了它，只能自己加：
     * 把装拍摄参数的那张小表抄到最后、多加一行，再让前面改指到新的这张。
     */
    private fun mark(exif: ByteArray): ByteArray {
        val b = ByteBuffer.wrap(exif, EXIF.size, exif.size - EXIF.size).slice()
        b.order(if (b.get(0) == 0x49.toByte()) java.nio.ByteOrder.LITTLE_ENDIAN else java.nio.ByteOrder.BIG_ENDIAN)
        fun rows(at: Int) = List(b.getShort(at).toInt() and 0xFFFF) { at + 2 + 12 * it }
        fun ByteBuffer.row(id: Int, type: Int, value: Int): ByteBuffer = putShort(id.toShort()).putShort(type.toShort()).putInt(1).putInt(value)
        val first = b.getInt(4)
        val link = rows(first).find { b.getShort(it).toInt() and 0xFFFF == 0x8769 }
        val old = link?.let { rows(b.getInt(it + 8)) }.orEmpty()
        val one = if (b.order() == java.nio.ByteOrder.BIG_ENDIAN) 1 shl 24 else 1      // 一个字节的 1，放在四个字节的最前面
        val out = ByteArrayOutputStream()
        out.write(exif)
        if (b.capacity() % 2 == 1) out.write(0)
        var end = b.capacity() + b.capacity() % 2
        /** 一张新表：抄来的几行，加上新的一行，按编号排好。 */
        fun table(copy: List<Int>, id: Int, type: Int, value: Int, next: Int): Int {
            val t = ByteBuffer.allocate(2 + 12 * (copy.size + 1) + 4).order(b.order())
            t.putShort((copy.size + 1).toShort())
            val (less, more) = copy.partition { b.getShort(it).toInt() and 0xFFFF < id }
            for (r in less) t.put(exif, EXIF.size + r, 12)
            t.row(id, type, value)
            for (r in more) t.put(exif, EXIF.size + r, 12)
            t.putInt(next)
            out.write(t.array())
            return end.also { end += t.capacity() }
        }
        val at = table(old.filter { b.getShort(it).toInt() and 0xFFFF != 0x8897 }, 0x8897, 1, one, 0)
        val root = if (link != null) first else rows(first).let { table(it, 0x8769, 4, at, b.getInt(first + 2 + 12 * it.size)) }
        val made = out.toByteArray()
        val m = ByteBuffer.wrap(made, EXIF.size, made.size - EXIF.size).slice().order(b.order())
        m.putInt(4, root)
        if (link != null) m.putInt(link + 8, at)
        return if (made.size + 2 < 0x10000) made else exif      // 一段最多装六万多个字节，装不下就算了
    }

    /** 新旧两种写法都写上，新老相册都认得。 */
    private fun about(length: Int, at: Long) = """
        <?xpacket begin="${'\uFEFF'}" id="W5M0MpCehiHzreSzNTczkc9d"?>
        <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about=""
        xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
        GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="$at"
        GCamera:MicroVideo="1" GCamera:MicroVideoVersion="1" GCamera:MicroVideoOffset="$length" GCamera:MicroVideoPresentationTimestampUs="$at">
        <Container:Directory><rdf:Seq>
        <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>
        <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$length" Item:Padding="0"/></rdf:li>
        </rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>
        <?xpacket end="w"?>
    """.trimIndent()
}
