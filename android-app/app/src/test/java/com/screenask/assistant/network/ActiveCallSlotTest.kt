package com.screenask.assistant.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ActiveCallSlotTest {
    @Test fun cancelInterruptsInFlightCall() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.start()
        try {
            val slot = ActiveCallSlot()
            val call = OkHttpClient().newCall(Request.Builder().url(server.url("/")).build())
            val finished = CountDownLatch(1)
            Executors.newSingleThreadExecutor().execute {
                runCatching { slot.execute(call).close() }
                finished.countDown()
            }
            assertTrue(server.takeRequest(2, TimeUnit.SECONDS) != null)
            slot.cancel()
            assertTrue(finished.await(2, TimeUnit.SECONDS))
            assertTrue(call.isCanceled())
        } finally {
            server.shutdown()
        }
    }
}
