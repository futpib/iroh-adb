package io.github.futpib.iroh_adb

import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object RootAccess {
    private const val MAGISK = "com.topjohnwu.magisk"
    val worker = Executors.newSingleThreadExecutor()
    @Volatile var status = "unchecked"
        private set

    fun snapshot(context: Context): JSONObject {
        val manager = runCatching { context.packageManager.getPackageInfo(MAGISK, 0) }.getOrNull()
        val version = if (Build.VERSION.SDK_INT >= 28) manager?.longVersionCode ?: 0 else {
            @Suppress("DEPRECATION")
            manager?.versionCode?.toLong() ?: 0
        }
        return JSONObject().put("status", status)
            .put("magiskInstalled", manager != null)
            .put("manualGrant", version >= 31100)
            .put("pending", AppState.prefs(context).getBoolean("rootSetupPending", false))
    }

    fun openManager(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(MAGISK)
            ?: error("Magisk could not be opened. Open your root manager and allow Iroh ADB in its Superuser screen, then return here.")
        intent.putExtra("section", "superuser")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
    }

    fun check(context: Context, setup: Boolean) {
        val prefs = AppState.prefs(context)
        if (setup) check(prefs.edit().putBoolean("rootSetupPending", true).commit())
        if (run(context, "id -u", 30)) {
            if (prefs.getBoolean("rootSetupPending", false)) {
                check(prefs.edit().putBoolean("root", true).putBoolean("rootSetupPending", false).commit())
            }
        }
    }

    fun disable(context: Context) {
        check(AppState.prefs(context).edit().putBoolean("root", false).putBoolean("rootSetupPending", false).commit())
    }

    fun restore(context: Context, port: Int) {
        require(port in 1..65535)
        val prefs = AppState.prefs(context)
        if (!prefs.getBoolean("root", false) || !prefs.getBoolean("enabled", false) || prefs.getInt("port", 5555) != port) return
        if (run(context, "id -u && setprop service.adb.tcp.port $port && setprop ctl.restart adbd", 20)) {
            android.util.Log.i("IrohADB", "Restored network ADB with root on port $port")
        }
    }

    private fun run(context: Context, command: String, timeout: Long): Boolean {
        status = "checking"
        var output: File? = null
        try {
            output = File.createTempFile("root-check-", ".txt", AppState.storage(context).cacheDir)
            val process = try {
                ProcessBuilder("su", "-c", command).redirectErrorStream(true).redirectOutput(output).start()
            } catch (_: IOException) {
                status = "unavailable"
                return false
            }
            try {
                if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
                    status = "timeout"
                    return false
                }
                val uid = output.bufferedReader().use { it.readLine()?.trim() }
                status = when {
                    process.exitValue() == 0 && uid == "0" -> "granted"
                    uid == "0" -> "error"
                    else -> "denied"
                }
                return status == "granted"
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } catch (failure: Exception) {
            status = "error"
            android.util.Log.w("IrohADB", "Root access check failed", failure)
            return false
        } finally {
            output?.delete()
        }
    }
}
