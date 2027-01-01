package com.ziptv.app

/** A non-2xx answer from [httpText] / [httpBytes] (404 = "not there", which some callers remember). */
class HttpStatusException(val code: Int) : java.io.IOException("HTTP $code")

/** Why a video link's host refuses it, from its answer ([httpPeek]); null = it does send the file. */
internal fun linkTrouble(code: Int, body: String): String? = when {
    "quota" in body.lowercase() || code == 509 -> "it reached its download limit for today"
    code == 404 || code == 410 -> "the file was removed"
    code == 401 || code == 403 -> "its host refused it"
    code == 429 || code == 503 -> "its host is too busy"
    code >= 400 -> "its host has a problem"
    body.trimStart().startsWith("<!doctype", true) || body.trimStart().startsWith("<html", true) -> "its host sent a web page instead"
    else -> null
}
