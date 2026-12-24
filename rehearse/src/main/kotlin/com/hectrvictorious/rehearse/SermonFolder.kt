package com.hectrvictorious.rehearse

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.json.JSONObject

/**
 * The one folder (his OneDrive "Sermons", read from Microsoft or from a folder on the phone) whose sermons come onto the shelf by themselves: each new or changed file is
 * read again when the app opens or he checks. A file replaced later replaces its manuscript, keeping his place.
 * Only the folder he picks; Android keeps the permission across restarts.
 */
class SermonFolder(context: Context, private val library: Library) {
    private val prefs = context.getSharedPreferences("sermon_folder", Context.MODE_PRIVATE)

    /** His OneDrive, when he signed in to it: read straight from there instead of a folder on the phone. */
    val onedrive = OneDrive(context)

    /** The folder's tree uri, or null when none is watched. */
    val tree: Uri? get() = prefs.getString(TREE, null)?.let(Uri::parse)

    val name: String? get() = if (onedrive.connected) "OneDrive › ${onedrive.folder}" else prefs.getString(NAME, null)

    /** Signed in to OneDrive just now: it takes the phone folder's place. */
    fun useOneDrive(resolver: ContentResolver) {
        tree?.let { runCatching { resolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        prefs.edit().remove(TREE).remove(NAME).putString(SEEN, "{}").apply()
    }

    /** He picked [uri] in the folder picker: keep reading it. */
    fun watch(resolver: ContentResolver, uri: Uri) {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        tree?.takeIf { it != uri }?.let { old -> runCatching { resolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        val folder = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        val label = resolver.query(folder, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
        prefs.edit().putString(TREE, uri.toString()).putString(NAME, label ?: "Sermons").putString(SEEN, "{}").apply()
    }

    fun stop(resolver: ContentResolver) {
        onedrive.disconnect()
        tree?.let { runCatching { resolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        prefs.edit().clear().apply()
    }

    /** Takes what is new or changed in the folder; what happened, in words, or null when nothing did. Off the main thread. */
    fun sync(resolver: ContentResolver): String? {
        if (onedrive.connected) return syncOneDrive()
        val uri = tree ?: return null
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE)
        val files: List<Listed> = try {
            resolver.query(children, columns, null, null, null)?.use { c ->
                buildList<Listed> {
                    while (c.moveToNext()) {
                        val type = c.getString(2).orEmpty()
                        if (type == Document.MIME_TYPE_DIR) continue
                        add(Listed(c.getString(0).orEmpty(), c.getString(1).orEmpty(), type, (if (c.isNull(3)) 0L else c.getLong(3)).toString(), if (c.isNull(4)) 0L else c.getLong(4)))
                    }
                }
            } ?: return "The sermons folder couldn't be read."
        } catch (e: SecurityException) {
            return "The app lost access to the sermons folder. Pick it again."
        }
        return take(files) { f ->
            val doc = DocumentsContract.buildDocumentUriUsingTree(uri, f.id)
            runCatching { resolver.openInputStream(doc)?.use { it.readBytes() } }.getOrNull()
        }
    }

    private fun syncOneDrive(): String? {
        val items = try {
            onedrive.list()
        } catch (e: Exception) {
            return e.message ?: "OneDrive couldn't be read."
        }
        val byId = items.associateBy { it.id }
        // Graph ids start with a drive id; "od:" keeps them apart from a phone folder's.
        return take(items.map { Listed("od:" + it.id, it.name, "", it.modified, it.size) }) { f ->
            byId[f.id.removePrefix("od:")]?.let { onedrive.bytes(it, Import.MAX_BYTES) }
        }
    }

    private fun take(files: List<Listed>, read: (Listed) -> ByteArray?): String? {
        val seen = JSONObject(prefs.getString(SEEN, "{}") ?: "{}")
        var added = 0
        var updated = 0
        val refused = mutableListOf<String>()
        for (f in files.filter { readable(it.name, it.type) }) {
            val stamp = "${f.modified}/${f.size}"
            val before = seen.optJSONObject(f.id)
            if (before?.optString("stamp") == stamp) {
                // Taken before titles came from file names: name it now.
                before.optString("id").takeIf { it.isNotEmpty() && library.text(it) != null }?.let { id ->
                    Library.fileTitle(f.name)?.let { library.name(id, it) }
                }
                continue
            }
            val bytes: ByteArray? = read(f)
            if (bytes == null || bytes.size > Import.MAX_BYTES) {
                refused += f.name
                continue
            }
            when (val r = Import.file(bytes, f.name, f.type)) {
                is Import.Result.Refused -> refused += f.name
                is Import.Result.Text -> {
                    val old = before?.optString("id")?.takeIf { it.isNotEmpty() && library.text(it) != null }
                    val id = if (old != null) {
                        library.replace(old, r.text)
                        updated++
                        old
                    } else {
                        added++
                        library.add(r.text)
                    }
                    Library.fileTitle(f.name)?.let { library.name(id, it) }
                    seen.put(f.id, JSONObject().put("stamp", stamp).put("id", id))
                }
            }
        }
        prefs.edit().putString(SEEN, seen.toString()).apply()
        return listOfNotNull(
            if (added > 0) "$added new from ${name ?: "the folder"}" else null,
            if (updated > 0) "$updated updated" else null,
            if (refused.isNotEmpty()) "couldn't read ${refused.joinToString()}" else null,
        ).takeIf { it.isNotEmpty() }?.joinToString(", ")?.replaceFirstChar { it.uppercase() }?.plus(".")
    }

    private class Listed(val id: String, val name: String, val type: String, val modified: String, val size: Long)

    private companion object {
        const val TREE = "tree"
        const val NAME = "name"
        const val SEEN = "seen"

        fun readable(name: String, type: String): Boolean {
            val n = name.lowercase()
            return n.endsWith(".docx") || n.endsWith(".md") || n.endsWith(".txt") || type == Import.DOCX || type == "text/plain" || type == "text/markdown"
        }
    }
}
