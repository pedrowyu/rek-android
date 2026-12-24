package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
class StudioAccountApiTest {
    @Test fun onlyAcceptsHttpsOrigin(){
        assertEquals("https://auth.example.com",StudioAccountApi.origin("https://auth.example.com"))
        assertNull(StudioAccountApi.origin("http://auth.example.com"))
        assertNull(StudioAccountApi.origin("https://auth.example.com/path"))
        assertNull(StudioAccountApi.origin("https://user@auth.example.com"))
        assertNull(StudioAccountApi.origin("https://auth.example.com?token=abc"))
    }
    @Test fun fourProvidersHaveStableIds(){
        assertEquals(setOf("youtube","twitch","kick","tiktok"),StudioAccounts.PROFILES.map(StudioAccountApi::provider).toSet())
    }
}
