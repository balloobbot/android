package io.homeassistant.companion.android.common.util

import kotlin.time.Duration
import kotlin.time.toJavaDuration
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor

/**
 * Returns a copy of this client for a response that is a stream without end, like the audio of a
 * live Assist run.
 *
 * The copy has no limit on the time of the whole call, and does not log bodies: the logging reads
 * the whole body before the caller gets its first byte.
 *
 * @param readTimeout how long each read can wait for data, including the start of the response
 */
fun OkHttpClient.forEndlessStream(readTimeout: Duration): OkHttpClient = newBuilder()
    .callTimeout(Duration.ZERO.toJavaDuration())
    .readTimeout(readTimeout.toJavaDuration())
    .apply { interceptors().removeAll { it is HttpLoggingInterceptor } }
    .build()
