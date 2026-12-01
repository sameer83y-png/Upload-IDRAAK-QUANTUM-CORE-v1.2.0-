package com.idraak.quantum.core

import java.util.Locale

/**
 * Deterministic offline conversation layer.
 *
 * It handles common social turns locally and deliberately returns null for
 * open-ended questions it cannot answer reliably. It is not a general LLM.
 */
object OfflineConversationPolicy {
    fun reply(rawText: String): String? {
        val text = rawText.lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isBlank()) return null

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

            "who are you", "tum kon ho", "aap kon hain", "آپ کون ہیں", "تم کون ہو",
            "what is your name", "whats your name", "tumhara naam kya hai",
            "aapka naam kya hai", "آپ کا نام کیا ہے", "تمہارا نام کیا ہے" ->
                "میرا نام ادراک ہے۔ میں آپ کا آف لائن فون اسسٹنٹ ہوں اور عام گفتگو اور دستیاب فون کمانڈز میں مدد کرتا ہوں۔"

            "good morning", "good afternoon", "good evening", "صبح بخیر",
            "صبح بخیر ادراک", "گڈ مارننگ" ->
                "صبح بخیر۔ امید ہے آپ کا دن اچھا گزرے۔ آج کیا کرنا پسند کریں گے؟"

            "good night", "shab bakhair", "شب بخیر", "شب بخیر ادراک" ->
                "شب بخیر۔ آرام سے رہیے، جب ضرورت ہو میں مدد کے لیے حاضر ہوں۔"

            "are you listening", "can you hear me", "sun rahe ho", "sun rahe hain",
            "کیا تم سن رہے ہو", "کیا آپ سن رہے ہیں", "میری آواز آ رہی ہے" ->
                "جی، آپ کی بات موصول ہوئی ہے۔ بتائیے، میں کس طرح مدد کروں؟"

            "i am bored", "im bored", "main bore ho raha hun", "main bore ho rahi hun",
            "میں بور ہو رہا ہوں", "میں بور ہو رہی ہوں", "بور ہو رہا ہوں" ->
                "چلیں کچھ دلچسپ بات کرتے ہیں۔ آپ چاہیں تو کوئی سوال پوچھیں، ایک مختصر لطیفہ سنیں یا کسی موضوع پر بات کریں۔"

            "i am happy", "main khush hun", "میں خوش ہوں", "آج میں خوش ہوں" ->
                "یہ سن کر اچھا لگا۔ کیا آج کوئی خاص بات ہوئی جس نے آپ کو خوش کیا؟"

            "i am sad", "main udaas hun", "میں اداس ہوں", "آج دل اداس ہے" ->
                "افسوس ہے کہ آپ ایسا محسوس کر رہے ہیں۔ اگر آپ چاہیں تو مجھے بتا سکتے ہیں کہ کیا بات پریشان کر رہی ہے۔ میں توجہ سے سنوں گا۔"

            "tell me a joke", "joke sunao", "لطیفہ سناؤ", "کوئی لطیفہ سناؤ" ->
                "ایک کمپیوٹر نے چائے کیوں مانگی؟ کیونکہ اس کا سسٹم کافی دیر سے گرم ہو رہا تھا!"

            "tell me a short story", "story sunao", "کہانی سناؤ", "ایک کہانی سناؤ" ->
                "ایک چھوٹا سا پودا روز دھوپ کی طرف بڑھتا رہا۔ اسے جلدی بڑا ہونے کی فکر نہیں تھی؛ وہ بس ہر دن تھوڑا سا بڑھتا تھا۔ اس کی کہانی ہمیں یاد دلاتی ہے کہ مستقل مزاجی اہم ہے۔"

            "thank you", "thanks", "shukriya", "شکریہ", "بہت شکریہ" ->
                "خوش رہیں۔ اگر کسی اور کام یا بات میں مدد چاہیے تو بتائیے۔"

            else -> null
        }
    }
}
