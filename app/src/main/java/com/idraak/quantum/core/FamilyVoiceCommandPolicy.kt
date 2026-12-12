package com.idraak.quantum.core

/**
 * Family members receive only the normal actions explicitly approved for them.
 * Sensitive settings, accessibility, sharing, diagnostics, memory administration,
 * coding actions and arbitrary URLs remain Owner-only.
 */
internal object FamilyVoiceCommandPolicy {
    fun isAllowed(rawCommand: String): Boolean {
        val command = rawCommand.trim()
        if (command.isBlank()) return false
        val sequence = CommandSequenceParser.parse(command)
        if (sequence != null) return sequence.isNotEmpty() && sequence.all(::isAllowedSingle)
        return isAllowedSingle(command)
    }

    private fun isAllowedSingle(command: String): Boolean {
        val action = OfflineCommandEngine().process(command).action
        return when (action) {
            is CommandAction.OpenApp,
            is CommandAction.DialNumber,
            is CommandAction.DialContact,
            is CommandAction.SetAlarm,
            is CommandAction.ScheduleReminder,
            is CommandAction.AdjustVolume,
            CommandAction.OpenAlarm -> true
            CommandAction.None -> OfflineConversationPolicy.reply(command) != null
            else -> false
        }
    }
}
