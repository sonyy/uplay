package com.example.uplay

import com.example.uplay.extractor.isTransientStreamFailure
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamClientFallbackTest {
    @Test fun unplayableIsTransient() {
        assertTrue(isTransientStreamFailure("Got error UNPLAYABLE: \"This video is not available\""))
    }

    @Test fun botAndLoginAreTransient() {
        assertTrue(isTransientStreamFailure("Sign in to confirm you are not a bot"))
        assertTrue(isTransientStreamFailure("LOGIN_REQUIRED"))
    }

    @Test fun privateAndPaymentAreNotTransient() {
        assertFalse(isTransientStreamFailure("This video is private"))
        assertFalse(isTransientStreamFailure("This video is a paid video"))
        assertFalse(isTransientStreamFailure("This age-restricted video cannot be watched anonymously"))
    }

    @Test fun genericErrorIsTransient() {
        assertTrue(isTransientStreamFailure("VISIONOS player response is not valid"))
    }
}
