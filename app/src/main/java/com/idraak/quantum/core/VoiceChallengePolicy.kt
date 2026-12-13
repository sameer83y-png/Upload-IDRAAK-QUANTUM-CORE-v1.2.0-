package com.idraak.quantum.core

import java.security.SecureRandom

/**
 * Fresh spoken challenge phrases make a previously recorded command less useful
 * for impersonation. This is a replay-resistance layer, not certified biometric
 * liveness: real-time synthesis or relay attacks still require stronger controls.
 */
internal object VoiceChallengePolicy {
    private val random = SecureRandom()
    private val firstWords = listOf("لال", "سبز", "نیلا", "سفید", "کالا", "پیلا", "نرم", "تیز", "نارنجی", "جامنی", "بھورا", "سنہرا", "ہلکا", "گہرا", "روشن", "گرم")
    private val secondWords = listOf("کتاب", "دروازہ", "چاند", "پانی", "پرندہ", "پہاڑ", "چراغ", "دریا", "پھول", "کمرہ", "بادل", "راستہ", "پتھر", "کپڑا", "پیالہ", "صندوق")
    private val thirdWords = listOf("دیکھو", "سنو", "کھولو", "بولو", "پڑھو", "چنو", "لاؤ", "رکھو", "پکڑو", "گنو", "بتاؤ", "لکھو", "ہٹاؤ", "اٹھاؤ", "دکھاؤ", "دہراؤ")
    private val fourthWords = listOf("ابھی", "آج", "آہستہ", "جلدی", "دوبارہ", "یہاں", "وہاں", "پہلے", "بعد", "ذرا", "خاموشی", "صاف", "اونچا", "آرام", "فوراً", "ایکبار")

    @Synchronized
    fun create(): String =
        "${firstWords[random.nextInt(firstWords.size)]} " +
            "${secondWords[random.nextInt(secondWords.size)]} " +
            "${thirdWords[random.nextInt(thirdWords.size)]} " +
            fourthWords[random.nextInt(fourthWords.size)]

    fun matches(expected: String, actual: String): Boolean {
        val expectedWords = normalize(expected)
        val actualWords = normalize(actual)
        return expectedWords.isNotEmpty() && actualWords.contains(expectedWords)
    }

    private fun normalize(value: String): String =
        value.lowercase()
            .replace("ي", "ی")
            .replace("ك", "ک")
            .filter { it.isLetterOrDigit() }
}
