package com.macedonga.visor.josh

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.log.logHead

/**
 * The event log straight into the Claude app, for Josh to send. It goes as plain text: from the log page's Share, which
 * hands over a line of text beside a file, only the line arrived.
 */
object SendLog {
    // A log of about 40,000 characters has gone through as one message; the end is what just happened.
    private const val LIMIT = 38_000

    /** The end of [log], from the start of a line. */
    fun end(log: String, limit: Int = LIMIT): String =
        if (log.length <= limit) log else "(earlier lines left out)\n" + log.takeLast(limit).substringAfter('\n')

    fun open(context: Context, log: EventLog) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, logHead() + "\n\n" + end(log.text()))
        try {
            context.startActivity(Intent(send).setPackage(PhoneClaude.PACKAGE))
        } catch (_: ActivityNotFoundException) {
            // No Claude app: whatever takes text.
            context.startActivity(Intent.createChooser(send, null))
        }
        log.add("Log shared from the home screen")
    }
}
