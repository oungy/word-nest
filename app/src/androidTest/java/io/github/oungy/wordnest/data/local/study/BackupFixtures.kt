package io.github.oungy.wordnest.data.local.study

import java.security.MessageDigest
import org.json.JSONObject

// Exercise row and graph checks with valid, independently recomputed digests.
internal fun JSONObject.rehashedBackup(): String {
    val sum = MessageDigest.getInstance("SHA-256")
    fun add(v: Any) {
        val bytes = v.toString().toByteArray()
        for (shift in 24 downTo 0 step 8) sum.update((bytes.size ushr shift).toByte())
        sum.update(bytes)
    }
    val version = getInt("version")
    if (version >= 3) add(version)
    add(getLong("created"))
    val tables = getJSONObject("tables")
    for (name in tables.keys()) {
        add(name)
        val rows = tables.getJSONArray(name)
        for (r in 0 until rows.length()) {
            val row = rows.getJSONArray(r)
            for (i in 0 until row.length()) {
                if (name == "review_memory" && i in 2..3) add(row.getDouble(i).toBits()) else add(row.get(i))
            }
        }
    }
    return put("sha256", sum.digest().joinToString("") { "%02x".format(it) }).toString()
}
