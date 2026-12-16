package com.metriowl.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.settings by preferencesDataStore("options")

@Entity(primaryKeys = ["account", "key"])
data class Record(val account: String, val key: String, val sealed: ByteArray, val tag: String?, val at: Long)

@Dao
interface Entries {
    @Query("SELECT * FROM Record WHERE account=:account AND `key`=:key")
    fun get(account: String, key: String): Record?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(record: Record)
    @Query("DELETE FROM Record")
    fun clear()
    @Query("DELETE FROM Record WHERE account=:account AND `key`=:key")
    fun remove(account: String, key: String)
}

@Database(entities = [Record::class], version = 1, exportSchema = false)
abstract class Cache : RoomDatabase() {
    abstract fun entries(): Entries
}

interface LocalData {
    fun save(name: String, data: JSONObject?)
    fun load(name: String): JSONObject?
    fun write(account: String, key: String, value: Snapshot)
    fun read(account: String, key: String): Snapshot?
    fun clear()
    fun remove(account: String, key: String)
    suspend fun option(name: String): String
    suspend fun setOption(name: String, value: String)
    suspend fun clearOptions(account: String)
}

class Store(private val context: Context) : LocalData {
    private val secret by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey("vault", null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("vault", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    private val entries = Room.databaseBuilder(context, Cache::class.java, "records").build().entries()
    private fun seal(key: String, data: JSONObject): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, secret)
        updateAAD(key.toByteArray())
        iv + doFinal(data.toString().toByteArray())
    }

    private fun open(key: String, data: ByteArray): JSONObject = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, data, 0, 12))
        updateAAD(key.toByteArray())
        JSONObject(String(doFinal(data, 12, data.size - 12), Charsets.UTF_8))
    }

    private fun file(name: String) = AtomicFile(File(context.noBackupFilesDir, name))

    @Synchronized override fun save(name: String, data: JSONObject?) {
        val file = file(name)
        if (data == null) return file.delete()
        val sealed = seal(name, data)
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    @Synchronized override fun load(name: String): JSONObject? = runCatching { open(name, file(name).readFully()) }.getOrNull()

    override fun write(account: String, key: String, value: Snapshot) {
        val hash = key.digest()
        val encrypted = seal(account + hash, value.json)
        // Keep oversized result pages out of Android's per-row CursorWindow. Never return an
        // older value next launch just because the newest one was too large to retain.
        if (encrypted.size > 1_500_000) entries.remove(account, hash)
        else entries.put(Record(account, hash, encrypted, value.tag, value.at))
    }

    override fun read(account: String, key: String): Snapshot? {
        val hash = key.digest()
        val row = entries.get(account, hash) ?: return null
        return runCatching { Snapshot(open(account + hash, row.sealed), row.at, row.tag, cached = true) }.getOrNull()
    }

    override fun clear() = entries.clear()
    override fun remove(account: String, key: String) = entries.remove(account, key.digest())
    suspend override fun option(name: String) = context.settings.data.first()[stringPreferencesKey(name)].orEmpty()
    suspend override fun setOption(name: String, value: String) {
        context.settings.edit { it[stringPreferencesKey(name)] = value }
    }

    override suspend fun clearOptions(account: String) {
        context.settings.edit { values ->
            for (key in values.asMap().keys.toList()) if (account in key.name) values.remove(key)
        }
    }
}
