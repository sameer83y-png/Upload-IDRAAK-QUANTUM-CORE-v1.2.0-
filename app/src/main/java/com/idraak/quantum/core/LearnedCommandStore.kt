package com.idraak.quantum.core

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/** Local, explicit phrase-to-command learning. It stores aliases, not executable code. */
class LearnedCommandStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("idraak_learned_commands", Context.MODE_PRIVATE)

    @Synchronized
    fun remember(phrase: String, supportedCommand: String) {
        val key = normalize(phrase)
        val target = supportedCommand.trim()
        LearnedCommandPolicy.validate(key, target)
        try {
            val commands = readAll()
            commands[key] = target
            while (commands.size > MAX_RULES) commands.remove(commands.keys.first())
            persist(commands)
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                appContext, "memory.learned_command_write", error
            )
            throw error
        }
    }

    @Synchronized
    fun resolve(phrase: String): String? = try {
        readAll()[normalize(phrase)]
    } catch (error: Exception) {
        com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
            appContext, "diagnostics.learned_command_store_read", error
        )
        null
    }

    @Synchronized
    fun all(): Map<String, String> = try {
        readAll()
    } catch (error: Exception) {
        com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
            appContext, "diagnostics.learned_command_store_read", error
        )
        emptyMap()
    }

    @Synchronized
    fun clear(phrase: String): Boolean {
        val key = normalize(phrase)
        return try {
            val commands = readAll()
            if (commands.remove(key) == null) return false
            persist(commands)
            true
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                appContext, "memory.learned_command_write", error
            )
            throw error
        }
    }

    private fun readAll(): LinkedHashMap<String, String> {
        val raw = preferences.getString(KEY_RULES, null) ?: return linkedMapOf()
        val json = JSONObject(raw)
        val result = linkedMapOf<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = json.optString(key)
            require(key.isNotBlank() && value.isNotBlank()) {
                "Stored learned-command entry is malformed."
            }
            LearnedCommandPolicy.validate(key, value)
            result[key] = value
        }
        return result
    }

    private fun persist(commands: LinkedHashMap<String, String>) {
        check(
            preferences.edit()
                .putString(KEY_RULES, JSONObject(commands as Map<*, *>).toString())
                .commit()
        ) { "Could not durably save learned commands." }
    }

    private fun normalize(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    companion object {
        private const val KEY_RULES = "phrase_rules"
        private const val MAX_RULES = 100
    }
}
