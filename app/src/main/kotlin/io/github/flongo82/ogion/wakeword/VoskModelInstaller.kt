package io.github.flongo82.ogion.wakeword

import android.content.Context
import android.content.res.AssetManager
import java.io.File

/**
 * Vosk reads the model from real files: on first launch (and when the version changes) we
 * copy it from the APK assets into the app's private storage. The copy goes into a
 * temporary folder that gets the right name only when it is complete.
 */
object VoskModelInstaller {
    private const val ASSET_DIR = "vosk-model-it"

    fun install(context: Context): File {
        val target = File(context.filesDir, ASSET_DIR)
        val wanted = context.assets.open("$ASSET_DIR/version").bufferedReader().use { it.readText().trim() }
        val installed = File(target, "version").takeIf { it.exists() }?.readText()?.trim()
        if (installed == wanted) return target

        val temp = File(context.filesDir, "$ASSET_DIR.tmp")
        temp.deleteRecursively()
        copyAssets(context.assets, ASSET_DIR, temp)
        target.deleteRecursively()
        check(temp.renameTo(target)) { "Cannot install the model in $target" }
        return target
    }

    private fun copyAssets(assets: AssetManager, path: String, dest: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
        } else {
            dest.mkdirs()
            children.forEach { copyAssets(assets, "$path/$it", File(dest, it)) }
        }
    }
}
