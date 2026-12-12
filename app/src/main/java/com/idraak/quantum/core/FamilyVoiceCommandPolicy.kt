package com.idraak.quantum.core

/** Per-member allowlist; sensitive operations remain Owner-only. */
internal object FamilyVoiceCommandPolicy {
    fun isAllowed(rawCommand: String, permissions: FamilyVoicePermissions): Boolean {
        val command = rawCommand.trim()
        if (command.isBlank()) return false
        val sequence = CommandSequenceParser.parse(command)
        return if (sequence != null) sequence.isNotEmpty() &&
            sequence.all { isAllowedSingle(it, permissions) }
        else isAllowedSingle(command, permissions)
    }

    private fun isAllowedSingle(command: String, permissions: FamilyVoicePermissions): Boolean {
        return when (val action = OfflineCommandEngine().process(command).action) {
            is CommandAction.OpenApp -> permissions.openApps
            is CommandAction.DialNumber, is CommandAction.DialContact -> permissions.calls
            is CommandAction.SetAlarm, is CommandAction.ScheduleReminder,
            CommandAction.OpenAlarm -> permissions.alarmsAndReminders
            is CommandAction.AdjustVolume -> permissions.volumeControl
            CommandAction.None -> permissions.conversations &&
                OfflineConversationPolicy.reply(command) != null
            else -> false
        }
    }
}
