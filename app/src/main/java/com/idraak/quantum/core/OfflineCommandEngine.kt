package com.idraak.quantum.core

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Deterministic offline intent router. Unknown requests are never reported as completed.
 * Natural-language coverage is intentionally explicit and grows through tested rules.
 */
class OfflineCommandEngine {
    fun process(rawText: String): CommandResult {
        val rawOriginal = rawText.trim()
        if (rawOriginal.isBlank()) return CommandResult("براہ کرم اپنا حکم بتائیں۔")

        val normalizedGreeting = rawOriginal.lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔।]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        val greetingReply = "وعلیکم السلام۔ ادراک حاضر ہے۔"
        val greetingOnly = normalizedGreeting in setOf(
            "hello", "hi", "hey", "salam", "assalam", "assalamualaikum",
            "assalamu alaikum", "namaste", "namaskar", "adaab",
            "سلام", "السلام", "السلام علیکم", "وعلیکم السلام",
            "नमस्ते", "नमस्कार", "आदाब"
        )
        if (greetingOnly) return CommandResult(greetingReply)

        // Strip a leading greeting so a combined greeting + command still reaches
        // the offline command rules instead of being mistaken for a greeting-only turn.
        val greetingPrefix = Regex(
            "^(?:السلام علیکم|وعلیکم السلام|assalamu\\s+alaikum|assalamualaikum|assalam|salam|namaste|namaskar|adaab|नमस्ते|नमस्कार|आदाब|hello|hi|hey)[\\s،,!.؟?۔।]+",
            RegexOption.IGNORE_CASE
        )
        val original = greetingPrefix.replaceFirst(rawOriginal, "")
            .replace(Regex("[.!?؟،,۔।]+$"), "")
            .trim()
        if (original.isBlank()) return CommandResult(greetingReply)
        val numericText = normalizeDigits(original)
        val text = original.lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔।]+$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        OfflineConversationPolicy.reply(text)?.let { return CommandResult(it) }

        if (containsAny(
                text,
                "accessibility settings", "open accessibility", "accessibility permission",
                "enable accessibility", "ایکسیسبلٹی سیٹنگ", "ایکسیسبلٹی کی اجازت",
                "رسائی کی سہولت کی سیٹنگ", "ادراک کو ایکسیسبلٹی کی اجازت دو"
            )) {
            return CommandResult(
                "Accessibility settings کھول رہا ہوں۔ Idraak کو فہرست میں تلاش کریں اور صرف اپنی رضامندی سے سروس فعال کریں۔",
                CommandAction.OpenAccessibilitySettings
            )
        }
        if (containsAny(
                text,
                "notification access", "notification access settings", "open notification access",
                "نوٹیفکیشن ایکسیس", "اطلاعات تک رسائی", "نوٹیفکیشن کی اجازت کھولو"
            )) {
            return CommandResult(
                "Notification Access settings کھول رہا ہوں۔ Idraak کو اجازت صرف تب دیں جب آپ اس کے استعمال سے متفق ہوں۔",
                CommandAction.OpenNotificationAccessSettings
            )
        }
        if (containsAny(
                text,
                "app permissions", "idraak permissions", "manage app permissions",
                "open app info", "ادراک کی اجازتیں کھولو", "ایپ کی اجازتیں کھولو",
                "اجازتوں کی سیٹنگ کھولو", "ادراک کی ایپ معلومات کھولو"
            )) {
            return CommandResult(
                "Idraak کی App info کھول رہا ہوں۔ آپ یہاں دستیاب اجازتیں دیکھ سکتے ہیں؛ Android کی منظوری خود دینی ہوگی۔",
                CommandAction.OpenAppPermissionSettings
            )
        }
        if (
            text == "open settings" || text == "phone settings" || text == "settings kholo" ||
            text == "سیٹنگ کھولو" || text == "سیٹنگز کھولو" || text == "فون کی سیٹنگ" ||
            text == "فون کی سیٹنگ کھولو"
        ) {
            return CommandResult("فون کی سیٹنگز کھول رہا ہوں۔", CommandAction.OpenSettings)
        }
        if (containsAny(text, "wifi settings", "open wifi", "وائی فائی کھولو", "وائی فائی سیٹنگز", "وائی فائی کی سیٹنگ")) {
            return CommandResult("وائی فائی سیٹنگز کھول رہا ہوں۔", CommandAction.OpenWifiSettings)
        }
        if (containsAny(text, "bluetooth settings", "open bluetooth", "بلوٹوتھ کھولو", "بلوٹوتھ سیٹنگز")) {
            return CommandResult("بلوٹوتھ سیٹنگز کھول رہا ہوں۔", CommandAction.OpenBluetoothSettings)
        }
        if (containsAny(text, "display settings", "screen settings", "ڈسپلے سیٹنگز", "اسکرین سیٹنگز")) {
            return CommandResult("ڈسپلے سیٹنگز کھول رہا ہوں۔", CommandAction.OpenDisplaySettings)
        }
        if (containsAny(text, "sound settings", "audio settings", "ساؤنڈ سیٹنگز", "آواز کی سیٹنگز")) {
            return CommandResult("ساؤنڈ سیٹنگز کھول رہا ہوں۔", CommandAction.OpenSoundSettings)
        }
        if (containsAny(text, "battery settings", "battery saver settings", "بیٹری سیٹنگز", "بیٹری سیور")) {
            return CommandResult("بیٹری سیٹنگز کھول رہا ہوں۔", CommandAction.OpenBatterySettings)
        }

        if (containsAny(
                text,
                "record video", "open video camera", "video camera kholo",
                "ویڈیو ریکارڈ کرو", "ویڈیو بناؤ", "ویڈیو کیمرہ کھولو",
                "ویڈیو کیمرہ چلاؤ", "ویڈیو بنانا شروع کرو"
            )) {
            return CommandResult("ویڈیو کیمرہ کھول رہا ہوں۔", CommandAction.OpenVideoCamera)
        }
        if (containsAny(text, "open camera", "camera kholo", "کیمرہ کھولو", "کیمرا کھولو", "تصویر لینے کے لیے کیمرہ کھولو")) {
            return CommandResult("کیمرہ کھول رہا ہوں۔", CommandAction.OpenCamera)
        }

        if (containsAny(text, "volume up", "increase volume", "آواز بڑھاؤ", "آواز بڑھاؤ", "آواز تیز کرو", "والیوم بڑھاؤ")) {
            return CommandResult("میڈیا کی آواز بڑھا رہا ہوں۔", CommandAction.AdjustVolume(VolumeDirection.UP))
        }
        if (containsAny(text, "volume down", "decrease volume", "آواز کم کرو", "آواز گھٹاؤ", "والیوم کم کرو")) {
            return CommandResult("میڈیا کی آواز کم کر رہا ہوں۔", CommandAction.AdjustVolume(VolumeDirection.DOWN))
        }
        if (containsAny(text, "mute", "mute volume", "آواز بند کرو", "آواز خاموش کرو", "والیوم بند کرو")) {
            return CommandResult("میڈیا کی آواز خاموش کر رہا ہوں۔", CommandAction.AdjustVolume(VolumeDirection.MUTE))
        }

        val englishReminder = Regex(
            "(?:remind me|remind)\\s+(?:to\\s+)?(.+?)\\s+in\\s+(\\d+)\\s+(minutes?|mins?|hours?|hrs?)",
            RegexOption.IGNORE_CASE
        ).find(numericText)
        if (englishReminder != null) {
            val amount = englishReminder.groupValues[2].toLongOrNull() ?: 0L
            val unit = englishReminder.groupValues[3].lowercase(Locale.ROOT)
            val duration = amount * if (unit.startsWith("h")) 3_600_000L else 60_000L
            if (amount in 1..10080) {
                val message = englishReminder.groupValues[1].trim()
                return CommandResult(
                    "یاد دہانی لگا دی گئی ہے: $message",
                    CommandAction.ScheduleReminder(System.currentTimeMillis() + duration, message)
                )
            }
        }

        val urduReminder = Regex(
            "مجھے\\s*(\\d+)\\s*(منٹ|منٹوں|گھنٹے|گھنٹہ)\\s*بعد\\s*(.+?)\\s*(?:یاد دلانا|یاد دلا دینا)",
            RegexOption.IGNORE_CASE
        ).find(numericText)
        if (urduReminder != null) {
            val amount = urduReminder.groupValues[1].toLongOrNull() ?: 0L
            val unit = urduReminder.groupValues[2]
            val duration = amount * if (unit.startsWith("گھن")) 3_600_000L else 60_000L
            if (amount in 1..10080) {
                val message = urduReminder.groupValues[3].trim()
                return CommandResult(
                    "یاد دہانی لگا دی گئی ہے: $message",
                    CommandAction.ScheduleReminder(System.currentTimeMillis() + duration, message)
                )
            }
        }

        val hindiReminder = Regex(
            "मुझे\\s*(\\d+)\\s*(मिनट|मिनटों|घंटे|घंटा)\\s*बाद\\s*(.+?)\\s*(?:याद दिलाना|याद दिला देना)",
            RegexOption.IGNORE_CASE
        ).find(numericText)
        if (hindiReminder != null) {
            val amount = hindiReminder.groupValues[1].toLongOrNull() ?: 0L
            val unit = hindiReminder.groupValues[2]
            val duration = amount * if (unit.startsWith("घंट")) 3_600_000L else 60_000L
            if (amount in 1..10080) {
                val message = hindiReminder.groupValues[3].trim()
                return CommandResult(
                    "یاد دہانی لگا دی گئی ہے: $message",
                    CommandAction.ScheduleReminder(System.currentTimeMillis() + duration, message)
                )
            }
        }

        if (containsAny(text, "open alarm", "show alarms", "alarm kholo", "الارم کھولو", "الارم دکھاؤ", "میرے الارم دکھاؤ")) {
            return CommandResult("الارم کھول رہا ہوں۔", CommandAction.OpenAlarm)
        }

        if (containsAny(text, "set alarm", "add alarm", "create alarm", "alarm lagao", "अलार्म लगाओ", "अलार्म लगाओ", "अलार्म", "الارم لگاؤ", "الارم لگاو", "الارم سیٹ کرو", "الارم لگا دو", "الارم")) {
            val time = Regex("(?<!\\d)(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE).find(numericText)
            if (time == null) return CommandResult("کس وقت کا الارم لگاؤں؟ مثال: 7:30 AM یا 19:30۔")
            var hour = time.groupValues[1].toIntOrNull() ?: return CommandResult("وقت واضح نہیں۔ مثال: 7:30 AM یا 19:30۔")
            val minute = time.groupValues[2].takeIf { it.isNotBlank() }?.toIntOrNull() ?: 0
            val meridiem = time.groupValues[3].lowercase(Locale.ROOT)
            if (minute !in 0..59 || hour !in 0..23) return CommandResult("یہ وقت درست نہیں۔ مثال: 7:30 AM یا 19:30۔")
            if (meridiem.isNotBlank()) {
                if (hour !in 1..12) return CommandResult("AM یا PM کے ساتھ گھنٹہ 1 سے 12 کے درمیان ہونا چاہیے۔")
                hour = when {
                    meridiem == "am" && hour == 12 -> 0
                    meridiem == "pm" && hour != 12 -> hour + 12
                    else -> hour
                }
            }
            return CommandResult(
                "الارم ${time.groupValues[0].trim()} کے لیے گھڑی کی ایپ میں سیٹ کر رہا ہوں۔",
                CommandAction.SetAlarm(hour, minute, "Idraak alarm")
            )
        }

        val phoneMatch = Regex("(?:call|dial|phone|کال کرو|فون کرو|نمبر ملاؤ|नंबर मिलाओ|नम्बर मिलाओ|फोन मिलाओ|कॉल करो)\\s*([+0-9][+0-9() -]{5,})", RegexOption.IGNORE_CASE).find(numericText)
        if (phoneMatch != null) {
            val number = phoneMatch.groupValues[1].filter { it.isDigit() || it == '+' }
            if (number.count(Char::isDigit) in 6..15) return CommandResult(
                "ڈائلر کھول رہا ہوں۔ نمبر چیک کرکے خود کال کریں۔", CommandAction.DialNumber(number)
            )
        }

        val contactName = listOf(
            Regex("^(?:call|dial|phone)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(.+?)\\s+(?:ko\\s+)?(?:call|phone)\\s+karo$", RegexOption.IGNORE_CASE),
            Regex("^(?:کال کرو|فون کرو|رابطہ کرو)\\s+(.+)$"),
            Regex("^(.+?)\\s+(?:کو\\s+)?(?:کال کرو|فون کرو)$"),
            Regex("^(?:कॉल करो|फोन करो)\\s+(.+)$"),
            Regex("^(.+?)\\s+(?:को\\s+)?(?:कॉल करो|फोन करो)$")
        ).firstNotNullOfOrNull { it.find(original)?.groupValues?.get(1)?.trim() }
            ?.takeIf { it.isNotBlank() && it.length <= 80 && it.any { char -> char.isLetter() } }
        if (contactName != null) return CommandResult(
            "رابطہ تلاش کرکے ڈائلر کھول رہا ہوں۔ کال کرنے سے پہلے نمبر چیک کریں۔",
            CommandAction.DialContact(contactName)
        )

        // Composite commands: open YouTube and search in one natural-language request.
        val compositeYoutubePatterns = listOf(
            Regex("^(?:open|launch)\\s+youtube\\s+(?:(?:and\\s+)?then|and)\\s+search(?:\\s+youtube)?\\s+for\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^youtube\\s+(?:kholo|open)\\s+phir\\s+(.+?)\\s+(?:search|talaash)\\s+(?:karo|kar do)$", RegexOption.IGNORE_CASE),
            Regex("^یوٹیوب\\s+(?:کھولو|کھولیں)\\s+پھر\\s+(.+?)\\s+(?:تلاش\\s+کرو|سرچ\\s+کرو)$"),
            Regex("^यूट्यूब\\s+खोलो\\s+फिर\\s+(.+?)\\s+(?:खोजो|सर्च\\s+करो)$", RegexOption.IGNORE_CASE),
            Regex("^youtube\\s+(?:kholo|open)\\s+aur\\s+(.+?)\\s+(?:search|talaash)\\s+(?:karo|kar do)$", RegexOption.IGNORE_CASE),
            Regex("^youtube\\s+(?:kholo|open)\\s+aur\\s+(?:search|talaash)\\s+(?:karo|kar do)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^یوٹیوب\\s+(?:کھولو|کھولیں)\\s+اور\\s+(.+?)\\s+(?:تلاش\\s+کرو|تلاش\\s+کریں|سرچ\\s+کرو|سرچ\\s+کریں|ڈھونڈو|ڈھونڈیں)$"),
            Regex("^یوٹیوب\\s+(?:کھولو|کھولیں)\\s+اور\\s+(?:تلاش|سرچ)\\s+(?:کرو|کریں)\\s+(.+)$"),
            Regex("^یوٹیوب\\s+کھول\\s+کر\\s+(.+?)\\s+(?:تلاش\\s+کرو|تلاش\\s+کریں|سرچ\\s+کرو|سرچ\\s+کریں)$"),
            Regex("^یوٹیوب\\s+کھول\\s+کر\\s+(?:تلاش|سرچ)\\s+(?:کرو|کریں)\\s+(.+)$"),
            Regex("^यूट्यूब\\s+खोलो\\s+और\\s+(.+?)\\s+(?:खोजो|सर्च\\s+करो)$", RegexOption.IGNORE_CASE),
            Regex("^यूट्यूब\\s+खोलो\\s+और\\s+(?:खोजो|सर्च\\s+करो)\\s+(.+)$", RegexOption.IGNORE_CASE)
        )
        val compositeYoutubeQuery = compositeYoutubePatterns.firstNotNullOfOrNull { it.find(original)?.groupValues?.get(1)?.trim() }
        if (!compositeYoutubeQuery.isNullOrBlank()) {
            return CommandResult(
                "یوٹیوب پر تلاش کھول رہا ہوں: $compositeYoutubeQuery",
                CommandAction.OpenUrl("https://www.youtube.com/results?search_query=" + encode(compositeYoutubeQuery))
            )
        }

        val youtubeMarkers = listOf("search youtube for", "youtube par", "youtube pe", "یوتیوب پر", "یوٹیوب پر", "یوٹیوب میں", "یوٹیوب پہ", "यूट्यूब पर", "यूट्यूब में", "یوٹیوب پر تلاش کرو", "یوٹیوب پر سرچ کرو")
        val youtubeMarker = youtubeMarkers.firstOrNull { text.contains(it) }
        if (youtubeMarker != null) {
            val query = extractAfterMarker(original, youtubeMarker)
                .removePrefixes("search", "تلاش کرو", "سرچ کرو", "دکھاؤ", "چلاؤ")
                .removeSuffixes(
                    "search karo", "search", "talaash karo", "talaash",
                    "تلاش کرو", "تلاش کریں", "سرچ کرو", "سرچ کریں", "ڈھونڈو", "ڈھونڈیں", "दिखाओ", "खोजो", "सर्च करो", "दिखाओ", "چلاؤ"
                )
                .trim()
            if (query.isNotBlank()) return CommandResult(
                "یوٹیوب پر تلاش کھول رہا ہوں: $query",
                CommandAction.OpenUrl("https://www.youtube.com/results?search_query=" + encode(query))
            )
            return CommandResult("یوٹیوب پر کیا تلاش کروں؟")
        }

        val englishTargetedShare = Regex(
            "^(?:share|send)(?:\\s+this)?\\s+(.+?)\\s+(?:on|to|via)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (englishTargetedShare != null) {
            val message = englishTargetedShare.groupValues[1].trim()
            val appName = englishTargetedShare.groupValues[2].trim()
            if (message.isNotBlank() && appName.length in 1..60) return CommandResult(
                "متعلقہ ایپ کا شیئر مینو کھول رہا ہوں۔ بھیجنے سے پہلے پیغام چیک کریں۔",
                CommandAction.ShareTextToApp(message, appName)
            )
        }

        val romanUrduAppFirst = Regex(
            "^(.+?)\\s+par\\s+(.+?)\\s+(?:bhejo|share karo)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (romanUrduAppFirst != null) {
            val appName = romanUrduAppFirst.groupValues[1].trim()
            val message = romanUrduAppFirst.groupValues[2].trim()
            if (appName.length in 1..60 && message.isNotBlank()) return CommandResult(
                "متعلقہ ایپ کا شیئر مینو کھول رہا ہوں۔ بھیجنے سے پہلے پیغام چیک کریں۔",
                CommandAction.ShareTextToApp(message, appName)
            )
        }

        val urduAppFirst = Regex(
            "^(.+?)\\s+پر\\s+(.+?)\\s+(?:بھیجو|شیئر کرو)$"
        ).find(original)
        if (urduAppFirst != null) {
            val appName = urduAppFirst.groupValues[1].trim()
            val message = urduAppFirst.groupValues[2].trim()
            if (appName.length in 1..60 && message.isNotBlank()) return CommandResult(
                "متعلقہ ایپ کا شیئر مینو کھول رہا ہوں۔ بھیجنے سے پہلے پیغام چیک کریں۔",
                CommandAction.ShareTextToApp(message, appName)
            )
        }

        val urduMessageFirst = Regex(
            "^(.+)\\s+([^\\s]+)\\s+(?:پر|میں)\\s+(?:بھیجو|شیئر کرو)$"
        ).find(original)
        if (urduMessageFirst != null) {
            val message = urduMessageFirst.groupValues[1].trim()
            val appName = urduMessageFirst.groupValues[2].trim()
            if (appName.length in 1..60 && message.isNotBlank()) return CommandResult(
                "متعلقہ ایپ کا شیئر مینو کھول رہا ہوں۔ بھیجنے سے پہلے پیغام چیک کریں۔",
                CommandAction.ShareTextToApp(message, appName)
            )
        }

        val shareMarkers = listOf(
            "share message ", "share this message ", "send this message ",
            "یہ پیغام شیئر کرو ", "یہ پیغام بھیجو ", "پیغام بھیجو "
        )
        val shareMarker = shareMarkers.firstOrNull { text.startsWith(it) }
        if (shareMarker != null) {
            val message = original.drop(shareMarker.length).trim()
            if (message.isBlank()) return CommandResult("کون سا پیغام شیئر کرنا ہے؟")
            return CommandResult(
                "شیئر کرنے کے لیے ایپ منتخب کریں۔",
                CommandAction.ShareText(message)
            )
        }

        val openAppRules = listOf(
            listOf(
                "open youtube", "youtube kholo", "youtube khol do", "youtube chalao", "youtube chala do",
                "یوٹیوب کھولو", "یوٹیوب کھول دو", "یوٹیوب چلاؤ", "یوٹیوب چلاو", "یوٹیوب چلا دو",
                "यूट्यूब खोलो", "यूट्यूब चलाओ"
            ) to "youtube",
            listOf("open chrome", "chrome kholo", "chrome chalao", "کروم کھولو", "کروم چلاؤ", "براوزر کھولو", "براؤزر کھولو") to "chrome",
            listOf("open chatgpt", "chatgpt kholo", "chatgpt chalao", "چیٹ جی پی ٹی کھولو", "چیٹ جی پی ٹی چلاؤ", "چیٹ جی پی ٹی") to "chatgpt",
            listOf("open gemini", "gemini kholo", "gemini chalao", "جیمنائی کھولو", "جیمنی کھولو", "جیمنائی چلاؤ", "جیمنی چلاؤ") to "gemini",
            listOf("open whatsapp", "whatsapp kholo", "whatsapp chalao", "واٹس ایپ کھولو", "واٹس ایپ چلاؤ") to "whatsapp",
            listOf("open instagram", "instagram kholo", "instagram chalao", "انسٹاگرام کھولو", "انسٹاگرام چلاؤ") to "instagram",
            listOf("open facebook", "facebook kholo", "facebook chalao", "فیس بک کھولو", "فیس بک چلاؤ") to "facebook",
            listOf("open telegram", "telegram kholo", "telegram chalao", "ٹیلیگرام کھولو", "ٹیلیگرام چلاؤ") to "telegram",
            listOf("open maps", "google maps kholo", "maps chalao", "نقشہ کھولو", "گوگل میپس کھولو") to "maps",
            listOf("open gmail", "gmail kholo", "gmail chalao", "جی میل کھولو", "جی میل چلاؤ") to "gmail"
        )
        for ((phrases, app) in openAppRules) {
            if (phrases.any { text == it || text.startsWith("$it ") }) return CommandResult(
                "ایپ کھولنے کی کوشش کر رہا ہوں۔", CommandAction.OpenApp(app)
            )
        }

        // Flexible Urdu and Roman-Urdu web search phrasing.
        val flexibleWebPatterns = listOf(
            Regex("^(?:google|internet|web)\\s+(?:par|pe)\\s+(.+?)\\s+(?:search\\s+karo|talaash\\s+karo|dhundo)$", RegexOption.IGNORE_CASE),
            Regex("^(.+?)\\s+(?:google|internet|web)\\s+(?:par|pe)\\s+(?:search\\s+karo|talaash\\s+karo|dhundo)$", RegexOption.IGNORE_CASE),
            Regex("^(?:گوگل|انٹرنیٹ|ویب)\\s+پر\\s+(.+?)\\s+(?:تلاش\\s+کرو|سرچ\\s+کرو|ڈھونڈو)$"),
            Regex("^(.+?)\\s+(?:گوگل|انٹرنیٹ|ویب)\\s+پر\\s+(?:تلاش\\s+کرو|سرچ\\s+کرو|ڈھونڈو)$")
        )
        val flexibleWebQuery = flexibleWebPatterns.firstNotNullOfOrNull {
            it.find(original)?.groupValues?.get(1)?.trim()
        }
        if (!flexibleWebQuery.isNullOrBlank()) return CommandResult(
            "ویب پر تلاش کر رہا ہوں: $flexibleWebQuery",
            CommandAction.OpenUrl("https://www.google.com/search?q=" + encode(flexibleWebQuery))
        )

        val webMarkers = listOf("search web for", "search google for", "google search", "google پر", "ویب پر تلاش کرو", "گوگل پر تلاش کرو", "انٹرنیٹ پر تلاش کرو", "تلاش کرو")
        val webMarker = webMarkers.firstOrNull { text.startsWith(it) }
        if (webMarker != null) {
            val query = extractAfterMarker(original, webMarker).trim()
            if (query.isNotBlank()) return CommandResult(
                "ویب پر تلاش کر رہا ہوں: $query",
                CommandAction.OpenUrl("https://www.google.com/search?q=" + encode(query))
            )
            return CommandResult("کیا تلاش کرنا ہے؟")
        }

        val targetedWebLink = Regex(
            "^(?:open|visit)\\s+(https?://\\S+)\\s+(?:in|with)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(original) ?: Regex(
            "^(?:یہ لنک|اس لنک کو)\\s+(https?://\\S+)\\s+(.+?)\\s+میں کھولو$"
        ).find(original)
        if (targetedWebLink != null) {
            val url = targetedWebLink.groupValues[1]
            val appName = targetedWebLink.groupValues[2].trim()
            if (appName.isNotBlank() && appName.length <= 60) return CommandResult(
                "لنک ${appName} میں کھول رہا ہوں۔",
                CommandAction.OpenUrlInApp(url, appName)
            )
        }

        val openWebsite = Regex("^(?:open|visit|کھولو|ویب سائٹ کھولو)\\s+(https?://\\S+)$", RegexOption.IGNORE_CASE).find(original)
        if (openWebsite != null) return CommandResult(
            "ویب سائٹ کھول رہا ہوں۔", CommandAction.OpenUrl(openWebsite.groupValues[1])
        )

        val vagueAppRequest = Regex(
            "^(?:(?:open|launch|start|run)\\s+)?(?:another|some other|any other|different|koi|koi bhi|koi doosra|koi dusra)\\s+(?:app|application)(?:\\s+(?:open|kholo|khol do|chalao|chala do))?$",
            RegexOption.IGNORE_CASE
        ).matches(text) || text in setOf(
            "کوئی ایپ کھولو", "کوئی دوسرا ایپ کھولو", "کوئی اور ایپ کھولو",
            "دوسری ایپ کھولو", "کوئی ایپ چلا دو", "کوئی دوسری ایپ چلا دو",
            "کوئی اور ایپ چلاؤ", "دوسری ایپ چلاؤ"
        )
        if (vagueAppRequest) return CommandResult("کون سی ایپ کھولوں؟ براہ کرم ایپ کا نام بتائیں۔")

        val genericOpen = Regex(
            "^(?:open|launch|start|run|chalao|chala do|khol|kholo|khol do|کھولو|کھول دو|چلاؤ|چلاو|چلا دو)\\s+(.+?)(?:\\s+app)?$",
            RegexOption.IGNORE_CASE
        ).find(original)
        val namedAppSuffix = Regex(
            "^(.+?)\\s+(?:app\\s+)?(?:kholo|khol do|chalao|chala do|खोलो|खोल दो|चलाओ|चला दो|کھولو|کھول دو|چلاؤ|چلاو|چلا دو)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        val urduOpenApp = Regex("^(.+?)\\s+(?:ایپ\\s+)?(?:کھولو|کھول دو|چلاؤ|چلاو|چلا دو)$").find(original)
        val appName = (
            genericOpen?.groupValues?.get(1)
                ?: urduOpenApp?.groupValues?.get(1)
                ?: namedAppSuffix?.groupValues?.get(1)
            )
            ?.trim()
            ?.removeSuffix(" app")
            ?.trim()
            ?.takeIf { it.isNotBlank() && it.length <= 40 }
        if (appName != null && !appName.startsWith("http", ignoreCase = true)) {
            return CommandResult(
                "آپ کی مطلوبہ ایپ تلاش کر رہا ہوں: $appName",
                CommandAction.OpenApp(appName)
            )
        }

        return CommandResult("یہ حکم ابھی میرے آف لائن کمانڈز میں شامل نہیں۔ براہ کرم اسے دوسرے الفاظ میں بتائیں۔")
    }

    private fun containsAny(value: String, vararg candidates: String): Boolean = candidates.any(value::contains)

    private fun extractAfterMarker(original: String, marker: String): String {
        val index = original.lowercase(Locale.ROOT).indexOf(marker.lowercase(Locale.ROOT))
        return if (index >= 0) original.substring(index + marker.length) else ""
    }

    private fun String.removePrefixes(vararg prefixes: String): String {
        var value = this.trim()
        for (prefix in prefixes) if (value.lowercase(Locale.ROOT).startsWith(prefix.lowercase(Locale.ROOT))) {
            value = value.drop(prefix.length).trim()
        }
        return value
    }

    private fun String.removeSuffixes(vararg suffixes: String): String {
        var value = this.trim()
        for (suffix in suffixes) {
            if (value.lowercase(Locale.ROOT).endsWith(suffix.lowercase(Locale.ROOT))) {
                value = value.dropLast(suffix.length).trim()
                break
            }
        }
        return value
    }

    private fun normalizeDigits(value: String): String = value.map { char ->
        when (char) {
            in '۰'..'۹' -> ('0'.code + (char.code - '۰'.code)).toChar()
            in '٠'..'٩' -> ('0'.code + (char.code - '٠'.code)).toChar()
            in '०'..'९' -> ('0'.code + (char.code - '०'.code)).toChar()
            else -> char
        }
    }.joinToString("")

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.toString())
}
