package com.macedonga.visor.connection

import com.macedonga.visor.core.settings.ProtoField
import com.macedonga.visor.core.settings.encodeProto
import com.macedonga.visor.core.settings.parseProto
import java.net.URI

/**
 * The entries of partner_app_settings field 3 (display configs), each `{1 key, 2 DisplayConfig}` with
 * DisplayConfig `{1 Item {1 title, 2 icon Image {1 uri}}, 2 url, 3 signed manifest}`. Plain functions, so tests run them.
 */
object WebAppEntries {
    const val DISPLAY_CONFIGS = 3

    /** A new entry: [icon] goes in as Image {1 uri}, and [manifest] as the catalogue sent it. */
    fun entry(key: String, name: String, url: String, icon: String? = null, manifest: ByteArray? = null): ProtoField =
        message(DISPLAY_CONFIGS, listOf(text(1, key), message(2, config(name, url, icon, manifest))))

    fun keyOf(entry: ProtoField): String? =
        entry.takeIf { it.number == DISPLAY_CONFIGS }?.let { parseProto(it.bytes) }?.firstOrNull { it.number == 1 }?.bytes?.decodeToString()

    fun urlOf(entry: ProtoField): String? = configOf(entry)?.firstOrNull { it.number == 2 }?.bytes?.decodeToString()?.takeIf { it.startsWith("http") }

    fun appOf(entry: ProtoField): WebApp? {
        val key = keyOf(entry) ?: return null
        val config = configOf(entry) ?: return null
        val url = urlOf(entry) ?: return null
        val item = config.firstOrNull { it.number == 1 }?.bytes?.let(::parseProto).orEmpty()
        val name = item.firstOrNull { it.number == 1 }?.bytes?.decodeToString().orEmpty()
        val icon = item.firstOrNull { it.number == 2 }?.bytes?.let(::iconOf).orEmpty()
        return WebApp(key, name.ifEmpty { hostOf(url) }, url, icon)
    }

    /**
     * [entry] with an icon written as a bare address made into Image {1 uri}, or null when it needs no mending. Josh's
     * Glasses 0.2.7 wrote bare addresses: read as a message, "https://" ends in a group tag, so the glasses could not
     * read the list at all and the Display showed none of it.
     */
    fun mended(entry: ProtoField): ProtoField? {
        if (entry.number != DISPLAY_CONFIGS) return null
        val e = parseProto(entry.bytes) ?: return null
        var changed = false
        val out = e.map { f ->
            val config = if (f.number == 2) parseProto(f.bytes) else null
            if (config == null) f else message(2, config.map { c ->
                val item = if (c.number == 1) parseProto(c.bytes) else null
                if (item == null) c else message(1, item.map { i ->
                    if (i.number == 2 && i.wireType == 2 && bare(i.bytes)) {
                        changed = true
                        message(2, listOf(ProtoField(1, 2, bytes = i.bytes)))
                    } else i
                })
            })
        }
        return if (changed) message(DISPLAY_CONFIGS, out) else null
    }

    /**
     * [fields] with the entry for page [from] opening [to] instead, as [name] with [icon], under the same key; when [to]
     * has an entry already, the one for [from] just goes. Null when no entry opens [from].
     */
    fun moved(fields: List<ProtoField>, from: String, to: String, name: String, icon: String?): List<ProtoField>? {
        val old = fields.firstOrNull { it.number == DISPLAY_CONFIGS && urlOf(it) == from } ?: return null
        val key = keyOf(old) ?: return null
        if (fields.any { it.number == DISPLAY_CONFIGS && urlOf(it) == to }) return fields.filterNot { it === old }
        return fields.map { if (it === old) entry(key, name, to, icon) else it }
    }

    private fun config(name: String, url: String, icon: String?, manifest: ByteArray?): List<ProtoField> = listOfNotNull(
        message(1, listOfNotNull(text(1, name.ifEmpty { hostOf(url) }), icon?.takeIf { it.startsWith("https://") }?.let { message(2, listOf(text(1, it))) })),
        text(2, url),
        manifest?.let { ProtoField(3, 2, bytes = it) },
    )

    private fun configOf(entry: ProtoField): List<ProtoField>? =
        entry.takeIf { it.number == DISPLAY_CONFIGS }?.let { parseProto(it.bytes) }?.firstOrNull { it.number == 2 }?.bytes?.let(::parseProto)

    /** Image {1 uri}; a bare address from 0.2.7 reads as itself. */
    private fun iconOf(bytes: ByteArray): String =
        if (bare(bytes)) bytes.decodeToString()
        else parseProto(bytes)?.firstOrNull { it.number == 1 && it.wireType == 2 }?.bytes?.decodeToString().orEmpty()

    private fun bare(bytes: ByteArray): Boolean = bytes.decodeToString().let { it.startsWith("https://") || it.startsWith("http://") }

    private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty()

    private fun text(number: Int, value: String) = ProtoField(number, 2, bytes = value.encodeToByteArray())

    private fun message(number: Int, fields: List<ProtoField>) = ProtoField(number, 2, bytes = encodeProto(fields))
}
