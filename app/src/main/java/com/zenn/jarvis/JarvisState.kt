package com.zenn.jarvis

import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/** Shared live state between the background listener and the screen. */
object JarvisState {
    enum class Status { OFF, LISTENING, HEARING, THINKING, SPEAKING }

    data class Line(val who: String, val text: String)

    val status = MutableStateFlow(Status.OFF)
    val level = MutableStateFlow(0f)
    val log = MutableStateFlow<List<Line>>(emptyList())
    val error = MutableStateFlow<String?>(null)

    private val manual = AtomicBoolean(false)

    fun add(who: String, text: String) {
        log.value = (log.value + Line(who, text)).takeLast(8)
    }

    fun fail(msg: String) {
        error.value = msg
        add("system", msg)
    }

    /** Tapping the orb = same as saying "Jarvis". */
    fun requestManual() = manual.set(true)
    fun takeManualTrigger(): Boolean = manual.getAndSet(false)
}

class SetupException(msg: String) : Exception(msg)

class ApiException(val service: String, val code: Int, val body: String) :
    Exception("$service error $code: ${body.take(300)}")

object Errors {
    fun friendly(e: Throwable): String {
        val name = e.javaClass.simpleName
        return when {
            e is SetupException -> e.message ?: "Something isn't set up yet, sir."
            e is ApiException && (e.code == 401 || e.code == 403) ->
                "${e.service} rejected the key, sir. Please check it in Settings."
            e is ApiException && e.code == 429 ->
                "${e.service} says we've hit the free limit, sir. Give it a minute."
            e is ApiException && e.code == 402 ->
                "Your ${e.service} account is out of credits, sir."
            e is ApiException -> "${e.service} had a problem, error ${e.code}."
            name.contains("Activation") || name.contains("InvalidArgument") ->
                "Picovoice didn't accept the key, sir. Please check it in Settings."
            e is java.net.UnknownHostException || e is java.net.SocketTimeoutException || e is java.io.IOException ->
                "I can't reach the internet right now, sir."
            else -> "Something went wrong, sir: ${e.message ?: name}"
        }
    }
}
