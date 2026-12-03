package com.example

import com.example.data.RoutingRule
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun testDomainNormalization() {
        assertEquals(
            "instagram.com",
            RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "https://www.Instagram.com/reels/123?utm=1")
        )
        assertEquals(
            "example.org",
            RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "http://example.org:8080/path")
        )
        assertEquals(
            "org.telegram.messenger",
            RoutingRule.normalize(RoutingRule.TYPE_PROCESS, "  org.telegram.messenger  ")
        )
    }
}
