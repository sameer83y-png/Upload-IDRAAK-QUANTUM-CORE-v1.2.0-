package com.idraak.quantum.core

import java.util.Locale

/**
 * Small, deterministic offline conversation layer.
 * It answers common social turns without pretending to be a general language model.
 */
object OfflineConversationPolicy {
    fun reply(rawText: String): String? {
        val text = rawText.lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return when (text) {
            "how are you", "how are you doing", "aap kaise ho", "aap kaise hain",
            "tum kaise ho", "آپ کیسے ہیں", "آپ کیسے ہو", "کیا حال ہے", "کیسے ہو" ->
                "میں ٹھیک ہوں، شکریہ۔ آپ سنائیں، آج آپ کس بارے میں بات کرنا چاہتے ہیں؟"

            "what can you do", "what can you help me with", "tum kya kar sakte ho",
            "aap kya kar sakte hain", "آپ کیا کر سکتے ہیں", "تم کیا کر سکتے ہو" ->
                "میں فون کی کچھ سیٹنگز کھولنے، دستیاب ایپس چلانے، یاد دہانی بنانے، آواز اور آف لائن کمانڈز میں مدد کر سکتا ہوں۔ ہر کام Android کی اجازت اور اس ایپ کی دستیاب صلاحیتوں کے مطابق ہوگا۔"

            "talk to me", "lets talk", "let's talk", "baat karo", "mujh se baat karo",
            "مجھ سے بات کرو", "بات کرتے ہیں", "چلو بات کرتے ہیں" ->
                "ضرور، آپ کس موضوع پر بات کرنا چاہتے ہیں؟ میں سن رہا ہوں۔"

            "who are you", "tum kon ho", "aap kon hain", "آپ کون ہیں", "تم کون ہو" ->
                "میں ادراک ہوں، آپ کا آف لائن فون اسسٹنٹ۔ میں عام گفتگو اور دستیاب فون کمانڈز میں مدد کرنے کی کوشش کرتا ہوں۔"

            "thank you", "thanks", "shukriya", "شکریہ", "بہت شکریہ" ->
                "خوش رہیں۔ اگر کسی اور کام یا بات میں مدد چاہیے تو بتائیے۔"

            else -> null
        }
    }
}
