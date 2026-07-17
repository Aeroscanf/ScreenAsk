package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation
import java.net.URI

object ProviderRequestPolicy {
    fun optionsFor(baseUrl: String, operation: AssistOperation): ProviderRequestOptions {
        if (!isAlibabaOfficialEndpoint(baseUrl)) return ProviderRequestOptions()
        return if (operation == AssistOperation.QUIZ_ANALYZE) {
            ProviderRequestOptions(enableThinking = true, thinkingBudget = 1024)
        } else {
            ProviderRequestOptions(enableThinking = false)
        }
    }

    private fun isAlibabaOfficialEndpoint(baseUrl: String): Boolean {
        val host = runCatching { URI(baseUrl).host.orEmpty().lowercase() }.getOrDefault("")
        return host == "dashscope.aliyuncs.com" ||
            host == "maas.aliyuncs.com" ||
            host == "dashscope-intl.aliyuncs.com" ||
            host == "dashscope-us.aliyuncs.com"
    }
}
