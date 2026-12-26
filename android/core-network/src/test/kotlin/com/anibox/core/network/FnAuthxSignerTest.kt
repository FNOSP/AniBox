package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FnAuthxSignerTest {
    @Test
    fun missingCredentialsReturnsNull() {
        assertNull(FnAuthxSigner.sign(null, "secret", "/v/api/v1/sys/config"))
        assertNull(FnAuthxSigner.sign("key", "", "/v/api/v1/sys/config"))
    }

    @Test
    fun deterministicSignatureMatchesFormula() {
        val result = FnAuthxSigner.sign(
            apiKey = "testKey",
            apiSecret = "testSecret",
            urlPath = "/v/api/v1/login",
            bodyJson = "{\"a\":1}",
            nonce = "123456",
            timestampSec = 1700000000L,
        )
        assertNotNull(result)
        val expectedDataMd5 = FnAuthxSigner.md5Hex("{\"a\":1}")
        val expectedSign = FnAuthxSigner.md5Hex("testKey_/v/api/v1/login_123456_1700000000_${expectedDataMd5}_testSecret")
        assertEquals("nonce=123456&timestamp=1700000000&sign=$expectedSign", result)
        assertTrue(expectedSign.length == 32)
    }
}
