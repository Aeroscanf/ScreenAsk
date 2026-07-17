package com.screenask.assistant.network

import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal object NetworkRetryPolicy {
    const val MAX_ATTEMPTS = 2

    fun canRetry(error: Throwable, providerEventSeen: Boolean, attempt: Int): Boolean {
        if (providerEventSeen || attempt >= MAX_ATTEMPTS) return false
        if (error is UnknownHostException || error is ConnectException || error is SSLException) return false
        return error is SocketTimeoutException || error is SocketException
    }
}
