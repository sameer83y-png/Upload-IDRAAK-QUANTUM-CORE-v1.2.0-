package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionRecoveryPolicyTest {
    @Test
    fun asksForTargetWhenHindiOrRomanHindiOpenCommandIsIncomplete() {
        listOf("खोलो", "चलाओ", "kholo", "chalao").forEach { phrase ->
            val reply = ActionRecoveryPolicy.responseForUnknownCommand(
                phrase,
                "یہ حکم ابھی میرے آف لائن کمانڈز میں شامل نہیں۔ براہ کرم اسے دوسرے الفاظ میں بتائیں۔"
            )
            assertTrue(reply.contains("کون سی ایپ"))
        }
    }

    @Test
    fun recognizesHindiSearchAndScreenTapRequestsInRecoveryPrompts() {
        val search = ActionRecoveryPolicy.responseForUnknownCommand(
            "खोज", "یہ حکم ابھی میرے آف لائن کمانڈز میں شامل نہیں۔ براہ کرم اسے دوسرے الفاظ میں بتائیں۔"
        )
        assertTrue(search.contains("کیا تلاش کرنا ہے"))

        listOf("खोजो", "ढूँढो", "ڈھونڈو").forEach { phrase ->
            val reply = ActionRecoveryPolicy.responseForUnknownCommand(
                phrase,
                "یہ حکم ابھی میرے آف لائن کمانڈز میں شامل نہیں۔ براہ کرم اسے دوسرے الفاظ میں بتائیں۔"
            )
            assertTrue("Search recovery missing for: $phrase", reply.contains("کیا تلاش کرنا ہے"))
        }

        val tap = ActionRecoveryPolicy.responseForUnknownCommand(
            "स्क्रीन पर टैप", "یہ حکم ابھی میرے آف لائن کمانڈز میں شامل نہیں۔ براہ کرم اسے دوسرے الفاظ میں بتائیں۔"
        )
        assertTrue(tap.contains("ٹیپ"))
    }

    @Test
    fun disconnectedTargetAppIsNotReportedAsSuccessful() {
        assertTrue(ActionRecoveryPolicy.isExecutionFailure(
            "یہ ایپ ابھی Idraak Plugin Manager میں connected نہیں۔ پہلے اسے connect کریں۔"
        ))
    }

    @Test
    fun unsupportedTextSharingIsClassifiedAsFailure() {
        assertTrue(ActionRecoveryPolicy.isExecutionFailure(
            "یہ ایپ Android کے ذریعے text sharing سپورٹ نہیں کرتی۔"
        ))
    }

    @Test
    fun unsupportedWebLinkHandoffIsClassifiedAsFailure() {
        assertTrue(ActionRecoveryPolicy.isExecutionFailure(
            "یہ ایپ Android کے ذریعے ویب لنکس کھولنے کی سہولت نہیں دیتی۔"
        ))
    }

    @Test
    fun ambiguousContactNumberIsNotReportedAsSuccessful() {
        assertTrue(ActionRecoveryPolicy.isExecutionFailure(
            "اس رابطے کے ایک سے زیادہ نمبر ہیں۔ براہ کرم نمبر واضح کرکے دوبارہ کہیں۔"
        ))
    }

    @Test
    fun ambiguousInstalledAppsAreNotReportedAsSuccessful() {
        assertTrue(ActionRecoveryPolicy.isExecutionFailure(
            "ایک سے زیادہ ایپس ملیں: Calculator، Calculator Pro۔ براہ کرم ایپ کا پورا نام بتائیں۔"
        ))
    }

    @Test
    fun accessibilityUnavailableIsClassifiedAsFailure() {
        assertTrue(ActionRecoveryPolicy.isExecutionFailure(
            "اسکرین کنٹرول کے لیے Idraak Accessibility فعال کریں۔"
        ))
    }

    @Test
    fun missingVisibleControlIsClassifiedAsFailure() {
        assertTrue(ActionRecoveryPolicy.isExecutionFailure(
            "اسکرین پر “Search” نام کا قابلِ رسائی کنٹرول نہیں ملا۔"
        ))
    }

    @Test
    fun pendingSensitiveActionConfirmationIsNotClassifiedAsFailure() {
        assertFalse(ActionRecoveryPolicy.isExecutionFailure(
            "یہ عمل آپ کے اکاؤنٹ یا مواد کو بدل سکتا ہے۔ کیا میں “follow” دباؤں؟ تصدیق کے لیے “ہاں” کہیں، یا روکنے کے لیے “نہیں”۔"
        ))
    }

    @Test
    fun successfulShareHandoffIsNotClassifiedAsFailure() {
        assertFalse(ActionRecoveryPolicy.isExecutionFailure(
            "ایپ کا شیئر مینو کھل گیا ہے۔ پیغام چیک کرکے خود Send کریں۔"
        ))
    }

    @Test
    fun successfulDialerHandoffIsNotClassifiedAsFailure() {
        assertFalse(ActionRecoveryPolicy.isExecutionFailure(
            "فون ڈائلر کھول دیا گیا ہے۔ کال کرنے سے پہلے نمبر چیک کریں۔"
        ))
    }
}