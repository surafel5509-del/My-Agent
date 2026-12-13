package com.myaiphone.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelInfoFreePricingTest {
    @Test
    fun verifiesFreeOnlyWhenBothCatalogPricesAreNumericZero() {
        assertTrue(model("0", "0").verifiedFree)
        assertTrue(model("0.0000", "0E-12").verifiedFree)
    }

    @Test
    fun rejectsUnknownMissingMalformedOrNonzeroPricing() {
        assertFalse(model(null, "0").verifiedFree)
        assertFalse(model("0", null).verifiedFree)
        assertFalse(model("free", "0").verifiedFree)
        assertFalse(model("0", "0.0000001").verifiedFree)
        assertFalse(model("0.0001", "0").verifiedFree)
    }

    private fun model(prompt: String?, completion: String?) = ModelInfo(
        id = "test/model",
        name = "Test model",
        promptPrice = prompt,
        completionPrice = completion
    )
}
