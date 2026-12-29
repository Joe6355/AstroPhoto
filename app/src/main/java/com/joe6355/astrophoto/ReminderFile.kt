package com.joe6355.astrophoto

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** Called under the same lock as the single Android alarm. Never backed up to another device. */
internal class ReminderFile(path: File) {
    private val file = AtomicFile(path)

    fun read(): List<SkyReminder> {
        val content = try { file.readFully() } catch (_: FileNotFoundException) { return emptyList() }
        val rows = JSONArray(String(content, Charsets.UTF_8))
        return buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val item = runCatching {
                    val observation = Observation(row.getString("key"), row.getString("title"),
                        row.getString("location"), ZoneId.of(row.getString("zone")),
                        Instant.ofEpochMilli(row.getLong("time")), row.getBoolean("shower"))
                    SkyReminder(observation, row.getInt("minutes").also { require(it in 1..1440) })
                }.getOrNull()
                if (item != null) add(item)
            }
        }.distinctBy { it.key }
    }

    fun write(items: List<SkyReminder>) {
        val data = JSONArray()
        for (item in items) with(item.observation) {
            data.put(JSONObject().put("key", key).put("title", title).put("location", location)
                .put("zone", zone.id).put("time", at.toEpochMilli()).put("shower", shower)
                .put("minutes", item.minutes))
        }
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }
}
