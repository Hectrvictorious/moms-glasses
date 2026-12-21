package com.hectrvictorious.screenhelper

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Super Twila's way in (Josh's Glasses' in the josh flavor): `call`s on content://<application id>.screen. Only an app holding the
 * signature permission, that is one signed with Super Twila's key, gets an answer. No internet here: what this sees
 * goes back to Super Twila, which seals it for Josh's page.
 */
class ScreenDoor : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = checkNotNull(context)
        // Android checks nothing on call() but the provider's own export; this is the real door.
        if (context.checkCallingPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) throw SecurityException("only Super Twila may ask")
        val out = Bundle()
        val helper = ScreenHelper.running
        if (method == STATUS) {
            out.putBoolean("on", helper != null)
            out.putString("version", runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull())
            return out
        }
        if (helper == null) {
            out.putString("error", "off")
            return out
        }
        try {
            when (method) {
                "notice" -> {
                    helper.notice(arg == "on")
                    out.putBoolean("ok", true)
                }
                "take" -> {
                    val frame = helper.take(extras?.getInt("width", 540) ?: 540, extras?.getInt("quality", 60) ?: 60)
                    out.putByteArray("jpeg", frame.jpeg)
                    out.putInt("w", frame.width)
                    out.putInt("h", frame.height)
                    out.putByteArray("sig", frame.sig)
                    out.putString("app", helper.foreground)
                    out.putBoolean("ok", true)
                }
                "tap" -> out.putBoolean("ok", helper.tap(f(extras, "x"), f(extras, "y"), extras?.getBoolean("long", false) == true))
                "swipe" -> out.putBoolean("ok", helper.swipe(f(extras, "x"), f(extras, "y"), f(extras, "x2"), f(extras, "y2"), extras?.getLong("ms", 350L) ?: 350L))
                "global" -> out.putBoolean("ok", helper.global(arg.orEmpty()))
                "type" -> out.putBoolean("ok", helper.type(arg.orEmpty()))
                "spots" -> {
                    val spots = helper.spots()
                    out.putStringArray("words", spots.map { it.words }.toTypedArray())
                    out.putFloatArray("edges", spots.flatMap { listOf(it.left, it.top, it.right, it.bottom) }.toFloatArray())
                    out.putString("app", helper.foreground)
                    out.putBoolean("ok", true)
                }
                else -> out.putString("error", "unknown: $method")
            }
        } catch (e: Exception) {
            out.putString("error", e.message ?: e.javaClass.simpleName)
        }
        return out
    }

    private fun f(extras: Bundle?, key: String): Float = extras?.getFloat(key, -1f)?.takeIf { it in 0f..1f } ?: throw IllegalArgumentException("$key is not on the screen")

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val PERMISSION = "com.hectrvictorious.momsglasses.permission.SCREEN"
        const val STATUS = "status"
    }
}
