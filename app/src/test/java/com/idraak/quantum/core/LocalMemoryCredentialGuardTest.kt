package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMemoryCredentialGuardTest {
    @Test
    fun detectsExplicitPasswordAndPinAssignments() {
        assertTrue(LocalMemoryStore.containsCredentialMaterial("my password is Example123"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("PIN: 4829"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("OTP = 123456"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("OTP 123456"))
    }

    @Test
    fun detectsUrduAndHindiCredentialAssignmentsAndNumericCodes() {
        assertTrue(LocalMemoryStore.containsCredentialMaterial("میرا پاس ورڈ: Example123"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("او ٹی پی ۱۲۳۴۵۶"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("میرا پاسورڈ ہے Secret123"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("ओटीपी १२३४५६"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("पिन: 4829"))
    }

    @Test
    fun detectsCredentialsInCorrectionReasonsToo() {
        assertTrue(LocalMemoryStore.containsCredentialMaterial("reason: OTP 123456 was entered"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("وجہ: پاس ورڈ: Secret123"))
    }

    @Test
    fun detectsCommonApiAndSessionTokens() {
        assertTrue(LocalMemoryStore.containsCredentialMaterial("API key: sk-1234567890abcdef"))
        assertTrue(LocalMemoryStore.containsCredentialMaterial("token eyJabcdefghijklmnopqrstuvwxyz.abcdefghijk.abcdefghijk"))
    }

    @Test
    fun rejectsCredentialsInMemoryCategoryOrSourceMetadata() {
        assertFalse(LocalMemoryStore.isSafeMetadata("general", "user"))
        assertFalse(LocalMemoryStore.isSafeMetadata("password: Secret123", "user"))
        assertFalse(LocalMemoryStore.isSafeMetadata("general", "OTP 123456"))
        assertFalse(LocalMemoryStore.isSafeMetadata("api-key=sk-1234567890abcdef", "voice"))
    }

    @Test
    fun allowsOrdinaryMemoryMetadata() {
        assertTrue(LocalMemoryStore.isSafeMetadata("preferences", "user"))
        assertTrue(LocalMemoryStore.isSafeMetadata("projects", "voice-command"))
    }

    @Test
    fun allowsOrdinaryNonSecretMemories() {
        assertFalse(LocalMemoryStore.containsCredentialMaterial("My preferred language is Urdu"))
        assertFalse(LocalMemoryStore.containsCredentialMaterial("I use a password manager"))
        assertFalse(LocalMemoryStore.containsCredentialMaterial("Idraak project uses offline memory"))
    }
}
