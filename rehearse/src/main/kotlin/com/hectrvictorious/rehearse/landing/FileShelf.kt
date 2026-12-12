package com.hectrvictorious.rehearse.landing

import java.io.File

/** The book's small files in a folder of the app's own, each replaced whole so a crash never leaves half of one. */
class FileShelf(private val dir: File) : Shelf {
    override fun read(name: String): String? = file(name).takeIf { it.exists() }?.readText()

    override fun write(name: String, text: String) {
        dir.mkdirs()
        val tmp = File(dir, "$name.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file(name))) {
            file(name).delete()
            tmp.renameTo(file(name))
        }
    }

    override fun delete(name: String) {
        file(name).delete()
    }

    private fun file(name: String) = File(dir, "$name.json")
}
