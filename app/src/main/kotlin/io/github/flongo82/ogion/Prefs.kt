package io.github.flongo82.ogion

import android.content.Context
import androidx.core.content.edit

/** Ogion's preferences. Only one for now: whether listening should stay on. */
object Prefs {
    private const val FILE = "ogion"
    private const val LISTENING_WANTED = "listening_wanted"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** True if the last choice was "listen": it resumes on opening and after a reboot. */
    fun listeningWanted(context: Context): Boolean = prefs(context).getBoolean(LISTENING_WANTED, false)

    fun setListeningWanted(context: Context, wanted: Boolean) =
        prefs(context).edit { putBoolean(LISTENING_WANTED, wanted) }
}
