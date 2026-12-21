package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SupabaseConfigurationTest {
    @Test
    fun validProjectUrlAndPublishableKeyAreAccepted() {
        val settings = SupabaseConfiguration.validate(
            "https://example-project.supabase.co",
            "sb_publishable_local_test_key"
        )

        assertEquals("https://example-project.supabase.co", settings?.projectUrl)
        assertEquals("sb_publishable_local_test_key", settings?.publishableKey)
    }

    @Test
    fun missingValuesRemainUnconfigured() {
        assertNull(SupabaseConfiguration.validate("", ""))
    }

    @Test
    fun nonHttpsAndUnexpectedOriginsAreRejected() {
        assertNull(SupabaseConfiguration.validate("http://example.supabase.co", "sb_publishable_test"))
        assertNull(SupabaseConfiguration.validate("https://example.invalid", "sb_publishable_test"))
        assertNull(SupabaseConfiguration.validate("https://user@example.supabase.co", "sb_publishable_test"))
    }

    @Test
    fun secretOrLegacyKeyFormatsAreNotAccepted() {
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co", "service_role_secret"))
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co", "sb_secret_local_test_key"))
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co", "eyJlegacyAnonJwt"))
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co", "sb_publishable_service_role_test"))
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co", "sb_publishable_"))
    }

    @Test
    fun projectUrlCannotContainPathQueryOrFragment() {
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co/rest/v1", "sb_publishable_test"))
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co?x=1", "sb_publishable_test"))
        assertNull(SupabaseConfiguration.validate("https://example.supabase.co/#fragment", "sb_publishable_test"))
    }
}
