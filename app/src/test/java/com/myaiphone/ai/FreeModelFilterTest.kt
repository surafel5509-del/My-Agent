package com.myaiphone.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeModelFilterTest {

    private fun model(
        id: String,
        prompt: Double?,
        completion: Double?,
        free: Boolean = prompt == 0.0 && completion == 0.0,
        tools: Boolean = false,
        context: Int? = 8192
    ) = ModelInfo(
        id = id,
        name = id,
        provider = "openrouter",
        contextLength = context,
        promptPricePerMillion = prompt,
        completionPricePerMillion = completion,
        supportsTools = tools,
        free = free
    )

    @Test
    fun `zero priced models are free`() {
        assertTrue(FreeModelFilter.isFreeByPricing(model("a:free", 0.0, 0.0)))
    }

    @Test
    fun `any non zero price means not free`() {
        assertTrue(!FreeModelFilter.isFreeByPricing(model("b", 0.0000015, 0.0)))
        assertTrue(!FreeModelFilter.isFreeByPricing(model("c", 0.0, 0.000002)))
    }

    @Test
    fun `missing pricing metadata is unknown not free`() {
        assertTrue(!FreeModelFilter.isFreeByPricing(model("d", null, null, free = false)))
    }

    @Test
    fun `unavailable verification never yields free models`() {
        val catalog = ModelCatalog(
            provider = "groq",
            verification = FreeVerification.UNAVAILABLE.wire,
            models = listOf(model("groq-1", null, null, free = true))
        )
        assertTrue(FreeModelFilter.verifiedFreeModels(catalog).isEmpty())
        assertNull(FreeModelFilter.defaultFreeSelection(catalog, null))
    }

    @Test
    fun `operator allowlist is respected`() {
        val catalog = ModelCatalog(
            provider = "groq",
            verification = FreeVerification.OPERATOR_ALLOWLIST.wire,
            models = listOf(
                model("allowed", null, null, free = true),
                model("not-allowed", null, null, free = false)
            )
        )
        val free = FreeModelFilter.verifiedFreeModels(catalog)
        assertEquals(listOf("allowed"), free.map { it.id })
    }

    @Test
    fun `pricing verification filters out models flagged free without evidence`() {
        val catalog = ModelCatalog(
            provider = "openrouter",
            verification = FreeVerification.PRICING_METADATA.wire,
            models = listOf(
                model("honest", 0.0, 0.0),
                model("flagged-but-priced", 1.0, 2.0, free = true)
            )
        )
        assertEquals(listOf("honest"), FreeModelFilter.verifiedFreeModels(catalog).map { it.id })
    }

    @Test
    fun `preferred free model wins otherwise tools then context`() {
        val catalog = ModelCatalog(
            provider = "openrouter",
            verification = FreeVerification.PRICING_METADATA.wire,
            models = listOf(
                model("small", 0.0, 0.0, tools = false, context = 4096),
                model("big-tools", 0.0, 0.0, tools = true, context = 32000),
                model("preferred", 0.0, 0.0, tools = false, context = 1024)
            )
        )
        assertEquals("preferred", FreeModelFilter.defaultFreeSelection(catalog, "preferred")?.id)
        assertEquals("big-tools", FreeModelFilter.defaultFreeSelection(catalog, null)?.id)
        assertEquals("big-tools", FreeModelFilter.defaultFreeSelection(catalog, "gone")?.id)
    }
}
