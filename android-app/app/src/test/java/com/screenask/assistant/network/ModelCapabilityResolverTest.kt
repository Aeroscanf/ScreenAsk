package com.screenask.assistant.network

import com.screenask.assistant.settings.ModelInputMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCapabilityResolverTest {
    @Test fun qwen35UsesVisionInAutoMode() {
        assertTrue(ModelCapabilityResolver.acceptsImages("qwen3.5-122b-a10b", ModelInputMode.AUTO))
    }

    @Test fun explicitModeOverridesCapabilityTable() {
        assertFalse(ModelCapabilityResolver.acceptsImages("gpt-4o", ModelInputMode.TEXT_OCR))
        assertTrue(ModelCapabilityResolver.acceptsImages("unknown-model", ModelInputMode.VISION))
    }

    @Test fun smartFastCanFallBackToVisionForKnownModels() {
        assertTrue(ModelCapabilityResolver.acceptsImages("qwen3.5-122b-a10b", ModelInputMode.SMART_FAST))
        assertFalse(ModelCapabilityResolver.acceptsImages("unknown-model", ModelInputMode.SMART_FAST))
    }
}
