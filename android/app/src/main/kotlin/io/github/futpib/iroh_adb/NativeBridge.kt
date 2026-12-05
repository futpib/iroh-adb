package io.github.futpib.iroh_adb

import android.content.Context
import org.json.JSONObject

object NativeBridge {
    init { System.loadLibrary("iroh_adb") }
    private var initialized = false
    private external fun initVerifier(context: Context)
    private external fun request(input: String): String

    @Synchronized fun initialize(context: Context) {
        if (!initialized) {
            initVerifier(context.applicationContext)
            initialized = true
        }
    }

    fun call(value: JSONObject): JSONObject {
        val response = JSONObject(request(value.toString()))
        check(response.getBoolean("ok")) { response.optString("error", "Transport failed") }
        return response.getJSONObject("result")
    }

    fun call(method: String) = call(JSONObject().put("method", method))
}
