package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.ToolResult
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The wearer asks about the phone's notifications, not about something in view: no photo is waited for. */
fun asksNotifications(transcript: String): Boolean = NOTIFICATIONS.containsMatchIn(transcript.lowercase())

private val NOTIFICATIONS = Regex(
    "\\b(?:my|the|any|new|unread|latest|last|recent|missed|phone|phone's|these|those|read|check)\\s+(?:\\w+\\s+)?(?:notifications?|alerts)\\b",
)

/** What the model reads for "read my notifications": [notices] (null when they can't be seen), of [app] only when given. */
fun noticesRead(notices: List<Notice>?, app: String): ToolResult {
    if (notices == null) return ToolResult(NO_ACCESS, true)
    val theirs = notices.filter { app.isEmpty() || it.app.contains(app, true) || it.title.contains(app, true) }
    val (quiet, loud) = theirs.partition { it.quiet }
    // Named, a quiet app is read in full; else only its name, so the news isn't lost among the weather and the sync.
    val read = if (app.isEmpty()) loud else theirs
    val names = if (app.isEmpty()) quiet.map { it.app }.distinct() else emptyList()
    val whose = if (app.isEmpty()) "" else " from $app"
    val lines = read.take(MAX_READ).map { n ->
        "[${n.app}] ${clock(n.time)} " + listOf(n.title, n.text.replace(Regex("\\s+"), " ").take(MAX_TEXT)).filter { it.isNotBlank() }.joinToString(": ")
    }
    val parts = listOfNotNull(
        if (lines.isEmpty()) "No notifications$whose on the phone now." else "${read.size} on the phone now, newest first:\n" + lines.joinToString("\n"),
        "${read.size - lines.size} older ones are not listed.".takeIf { read.size > lines.size },
        "Quiet ones not read here, from: ${names.joinToString()}. Name an app to read them.".takeIf { names.isNotEmpty() },
    )
    return ToolResult(parts.joinToString("\n"), false)
}

private const val MAX_READ = 15
private const val MAX_TEXT = 300
private const val NO_ACCESS = "The app cannot see the phone's notifications. Tell the wearer to allow Notification access in the " +
    "glasses app, Settings > Phone access."

/** "2:02 PM" today, else "Mon 9 Nov 2:02 PM". */
private fun clock(time: Long): String {
    val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    return at.format(DateTimeFormatter.ofPattern(if (at.toLocalDate() == LocalDate.now()) "h:mm a" else "EEE d MMM h:mm a", Locale.US))
}
