package com.macedonga.visor.connection

import java.io.ByteArrayOutputStream
import java.util.UUID

/** What an MMS shows besides its words: a JPEG or an MP4, its encoded content type, and how long it shows. */
internal class MmsMedia private constructor(val contentType: ByteArray, val name: String, val element: String, val data: ByteArray, val durationMs: Long) {
    companion object {
        // Name, a well-known parameter.
        private const val NAME = 0x85.toByte()

        // image/jpeg, well-known 0x1E; name=image.jpg
        fun jpeg(data: ByteArray) = MmsMedia(MmsPdu.valueLength(byteArrayOf(0x9E.toByte(), NAME) + MmsPdu.text("image.jpg")), "image.jpg", "img", data, 5_000)

        // video/mp4 has no well-known code, so it goes as text; name=video.mp4
        fun mp4(data: ByteArray, durationMs: Long) =
            MmsMedia(MmsPdu.valueLength(MmsPdu.text("video/mp4") + byteArrayOf(NAME) + MmsPdu.text("video.mp4")), "video.mp4", "video", data, durationMs)
    }
}

/** An M-Send.req (OMA MMS 1.2) with a multipart/related body: the SMIL, then the picture or video, then the words. */
internal object MmsPdu {
    fun sendReq(to: String, media: MmsMedia, caption: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x8C.toByte(), 0x80.toByte())) // X-Mms-Message-Type: m-send-req
        out.write(0x98) // X-Mms-Transaction-ID
        out.write(text(UUID.randomUUID().toString().replace("-", "")))
        out.write(byteArrayOf(0x8D.toByte(), 0x92.toByte())) // X-Mms-MMS-Version: 1.2
        out.write(byteArrayOf(0x89.toByte(), 0x01, 0x81.toByte())) // From: insert-address-token
        out.write(0x97) // To
        out.write(text("${to.filter { it.isDigit() || it == '+' }}/TYPE=PLMN"))
        // Content-Type, last of the headers: multipart/related, start <smil>, type application/smil.
        out.write(0x84)
        out.write(valueLength(byteArrayOf(0xB3.toByte()) + byteArrayOf(0x8A.toByte()) + text("<smil>") + byteArrayOf(0x89.toByte()) + text("application/smil")))

        val parts = mutableListOf(
            part(text("application/smil"), "smil.xml", "<smil>", smil(media, caption.isNotBlank()).encodeToByteArray()),
            part(media.contentType, media.name, "<${media.element}>", media.data),
        )
        if (caption.isNotBlank()) {
            // text/plain; charset=utf-8
            parts += part(valueLength(byteArrayOf(0x83.toByte(), 0x81.toByte(), 0xEA.toByte())), "text.txt", "<text>", caption.encodeToByteArray())
        }
        out.write(uintvar(parts.size.toLong()))
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** One body part: its encoded content type, then Content-Location and Content-ID, then the data. */
    private fun part(contentType: ByteArray, location: String, id: String, data: ByteArray): ByteArray {
        val headers = contentType + byteArrayOf(0x8E.toByte()) + text(location) + byteArrayOf(0xC0.toByte(), 0x22) + id.encodeToByteArray() + byteArrayOf(0)
        return uintvar(headers.size.toLong()) + uintvar(data.size.toLong()) + headers + data
    }

    private fun smil(media: MmsMedia, withText: Boolean): String =
        "<smil><head><layout><root-layout/>" +
            "<region id=\"Image\" fit=\"meet\" top=\"0\" left=\"0\" height=\"80%\" width=\"100%\"/>" +
            "<region id=\"Text\" top=\"80%\" left=\"0\" height=\"20%\" width=\"100%\"/>" +
            "</layout></head><body><par dur=\"${media.durationMs}ms\"><${media.element} src=\"${media.name}\" region=\"Image\"/>" +
            (if (withText) "<text src=\"text.txt\" region=\"Text\"/>" else "") +
            "</par></body></smil>"

    /** Text-string: a leading byte at or above 0x80 is quoted, and the string ends with a zero. */
    fun text(s: String): ByteArray {
        val b = s.encodeToByteArray()
        return (if (b.isNotEmpty() && (b[0].toInt() and 0xFF) >= 0x80) byteArrayOf(0x7F) else ByteArray(0)) + b + byteArrayOf(0)
    }

    fun valueLength(value: ByteArray): ByteArray =
        (if (value.size <= 30) byteArrayOf(value.size.toByte()) else byteArrayOf(31) + uintvar(value.size.toLong())) + value

    private fun uintvar(v: Long): ByteArray {
        var n = v
        val groups = ArrayList<Int>()
        do {
            groups.add((n and 0x7F).toInt())
            n = n shr 7
        } while (n > 0)
        return ByteArray(groups.size) { i -> (groups[groups.size - 1 - i] or if (i < groups.size - 1) 0x80 else 0).toByte() }
    }
}
