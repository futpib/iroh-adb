package io.github.futpib.iroh_adb

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object AdbAuthorizations {
    @Synchronized private fun records(context: Context) = JSONObject(AppState.prefs(context).getString("adbAuthorizations", "{}")!!)

    @Synchronized fun snapshot(context: Context) = records(context)

    @Synchronized fun change(context: Context, action: String, peerId: String, publicKey: String = "") {
        require(action in setOf("authorize", "revoke", "status"))
        val peers = AppState.config(context).getJSONArray("peers")
        check((0 until peers.length()).any { peers.getJSONObject(it).getString("id") == peerId }) { "Trust this computer before managing its ADB key" }
        val records = records(context)
        val previous = records.optJSONObject(peerId)
        val key = AdbKey.normalize(if (action == "authorize") publicKey else previous?.getString("key") ?: error("No ADB key is recorded for this computer"))
        val fingerprint = AdbKey.fingerprint(key)
        if (action == "authorize") {
            check(previous == null || previous.getString("fingerprint") == fingerprint) { "Revoke the previous key before replacing it" }
            for (id in records.keys()) check(id == peerId || records.getJSONObject(id).getString("fingerprint") != fingerprint) { "This ADB key is already linked to another computer" }
            records.put(peerId, JSONObject().put("key", key).put("fingerprint", fingerprint).put("state", "pending"))
            persist(context, records)
        }
        try {
            val result = JSONObject(AdbAuthorization.run(context.applicationInfo.sourceDir, action, key))
            if (action == "revoke") records.remove(peerId)
            else records.put(peerId, JSONObject().put("key", key).put("fingerprint", fingerprint)
                .put("state", if (result.getBoolean("authorized")) "authorized" else "not_authorized")
                .put("checkedAt", System.currentTimeMillis()))
            persist(context, records)
        } catch (failure: Exception) {
            records.optJSONObject(peerId)?.put("error", failure.message ?: "ADB authorization failed")
            persist(context, records)
            throw failure
        }
    }

    @Synchronized fun revokeRemoved(context: Context, peers: JSONArray) {
        val remaining = (0 until peers.length()).map { peers.getJSONObject(it).getString("id") }.toSet()
        val removed = records(context).keys().asSequence().filter { it !in remaining }.toList()
        for (id in removed) change(context, "revoke", id)
    }

    private fun persist(context: Context, value: JSONObject) {
        check(AppState.prefs(context).edit().putString("adbAuthorizations", value.toString()).commit()) { "Could not save ADB authorization record" }
    }
}
