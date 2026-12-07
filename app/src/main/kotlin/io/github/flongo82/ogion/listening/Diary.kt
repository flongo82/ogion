package io.github.flongo82.ogion.listening

import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The test diary, development build only: the same lines as the Android log (logcat), which
 * the phone however keeps only for a few minutes, also written to a file in the app's private
 * storage. This way tests can be done anywhere and read later
 * (dev/test-audio.sh diary). On reaching [MAX_BYTES], the old file becomes
 * diary.1.txt and a new one is started.
 */
class Diary(dir: File) {
    private val file = File(dir, "diary.txt")
    private val old = File(dir, "diary.1.txt")
    private val format = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss")

    @Synchronized
    fun write(line: String) {
        runCatching {
            if (file.length() > MAX_BYTES) {
                old.delete()
                file.renameTo(old)
            }
            file.appendText("${format.format(LocalDateTime.now())} $line\n")
        }.onFailure { Log.w("Ogion", "Diary not written", it) }
    }

    private companion object {
        const val MAX_BYTES = 2_000_000L
    }
}
