package com.hectrvictorious.rehearse

import android.content.Context
import java.io.File

/** One manuscript on the shelf: its title (its file's name, else its first line), length, and when it was last opened or added. */
data class Shelved(val id: String, val title: String, val words: Int, val at: Long)

/**
 * His manuscripts, kept in the app's own files on his phone and nowhere else, with the place he got to in each.
 * Small enough to read whole: a sermon is a few thousand words.
 */
class Library(context: Context) {
    private val dir = File(context.filesDir, "manuscripts").apply { mkdirs() }
    private val places = context.getSharedPreferences("places", Context.MODE_PRIVATE)
    private val names = context.getSharedPreferences("titles", Context.MODE_PRIVATE)

    fun all(): List<Shelved> = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty()
        .map { f ->
            val text = f.readText()
            val id = f.name.removeSuffix(".txt")
            Shelved(id, titleOf(id, text), WORD.findAll(text).count(), f.lastModified())
        }
        .sortedByDescending { it.at }

    /** Keeps [text] as a new manuscript, or, when the same text is already here, brings that one to the top. */
    fun add(text: String): String {
        val same = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().firstOrNull { it.readText() == text }
        if (same != null) {
            same.setLastModified(System.currentTimeMillis())
            return same.name.removeSuffix(".txt")
        }
        val id = "m" + System.currentTimeMillis()
        File(dir, "$id.txt").writeText(text)
        return id
    }

    fun text(id: String): String? = file(id)?.takeIf { it.exists() }?.readText()

    /** [id]'s title: the name it came with (a file's name), else its first line. */
    fun titleOf(id: String, text: String): String = names.getString(id, null) ?: title(text)

    /** Names [id] [title], as its file is called; a manuscript that opens with "Welcome" still reads as its sermon. */
    fun name(id: String, title: String) {
        names.edit().putString(id, title).apply()
    }

    /** [id]'s text replaced by a newer copy; his place stays unless the new text is shorter. */
    fun replace(id: String, text: String) {
        val f = file(id) ?: return
        f.writeText(text)
        val words = WORD.findAll(text).count()
        if (place(id) >= words) places.edit().remove(id).apply()
    }

    /** Opened just now: first on the shelf. */
    fun touch(id: String) {
        file(id)?.setLastModified(System.currentTimeMillis())
    }

    fun delete(id: String) {
        file(id)?.delete()
        places.edit().remove(id).apply()
        names.edit().remove(id).apply()
    }

    /** The word he got to, to open there next time. */
    fun place(id: String): Int = places.getInt(id, 0)

    fun keepPlace(id: String, word: Int) {
        places.edit().putInt(id, word).apply()
    }

    // Ids are made here ("m" and a time); anything else is not looked up.
    private fun file(id: String): File? = if (ID.matches(id)) File(dir, "$id.txt") else null

    companion object {
        private val ID = Regex("m[0-9]{1,19}")
        private val WORD = Regex("[\\p{L}\\p{N}]+")
        private val DATED = Regex("^\\d{4}-\\d{2}-\\d{2}[\\s_-]*")

        /** A file's name as a title: "2026-12-24 Christmas Eve.docx" is "Christmas Eve". */
        fun fileTitle(fileName: String): String? =
            fileName.substringBeforeLast('.').replace(DATED, "").trim().takeIf { it.isNotEmpty() }

        /** The first line that says something, short enough for a list. */
        fun title(text: String): String {
            val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return "Untitled"
            return if (line.length <= 70) line else line.take(67).trimEnd() + "…"
        }
    }
}
