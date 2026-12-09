package com.syncit.proxy

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class BlacklistDb(private val dbFile: File) {
    private val lock = Any()

    init {
        dbFile.parentFile?.mkdirs()
        synchronized(lock) {
            openDb().use { db ->
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS blacklist (
                        ip TEXT PRIMARY KEY,
                        added_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }
    }

    private fun openDb(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(dbFile, null)

    fun pruneExpired(ttlSeconds: Int) {
        if (ttlSeconds <= 0) return
        val cutoff = (System.currentTimeMillis() / 1000L) - ttlSeconds.toLong()
        synchronized(lock) {
            openDb().use { db ->
                db.delete("blacklist", "added_at < ?", arrayOf(cutoff.toString()))
            }
        }
    }

    fun isBlacklisted(ip: String, ttlSeconds: Int): Boolean {
        pruneExpired(ttlSeconds)
        synchronized(lock) {
            openDb().use { db ->
                db.rawQuery("SELECT added_at FROM blacklist WHERE ip = ?", arrayOf(ip)).use { c ->
                    return c.moveToFirst()
                }
            }
        }
    }

    fun add(ip: String) {
        val now = System.currentTimeMillis() / 1000L
        synchronized(lock) {
            openDb().use { db ->
                val cv = ContentValues().apply {
                    put("ip", ip)
                    put("added_at", now)
                }
                db.insertWithOnConflict("blacklist", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    fun remove(ip: String) {
        synchronized(lock) {
            openDb().use { db ->
                db.delete("blacklist", "ip = ?", arrayOf(ip))
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            openDb().use { db ->
                db.delete("blacklist", null, null)
            }
        }
    }

    fun count(ttlSeconds: Int): Int {
        pruneExpired(ttlSeconds)
        synchronized(lock) {
            openDb().use { db ->
                db.rawQuery("SELECT COUNT(*) FROM blacklist", null).use { c ->
                    return if (c.moveToFirst()) c.getInt(0) else 0
                }
            }
        }
    }

    fun listAllJson(ttlSeconds: Int): JSONArray {
        pruneExpired(ttlSeconds)
        val now = System.currentTimeMillis() / 1000L
        val arr = JSONArray()
        synchronized(lock) {
            openDb().use { db ->
                db.rawQuery("SELECT ip, added_at FROM blacklist ORDER BY added_at DESC", null).use { c ->
                    while (c.moveToNext()) {
                        val ip = c.getString(0)
                        val addedAt = c.getLong(1)
                        val age = (now - addedAt).coerceAtLeast(0L)
                        val remaining = if (ttlSeconds > 0) (ttlSeconds - age).coerceAtLeast(0L) else -1L
                        arr.put(JSONObject().apply {
                            put("ip", ip)
                            put("added_at", addedAt)
                            put("age", age)
                            put("remaining", remaining)
                        })
                    }
                }
            }
        }
        return arr
    }
}
