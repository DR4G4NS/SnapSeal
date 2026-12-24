package org.snapseal.nativeapp

import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Suggestions are opt-in. Never issue network requests for clipboard URLs or addresses. */
internal fun suggestible(input: String): Boolean = input.length in 3..100 &&
    input.count { it.isLetter() } >= 2 && input.none { it.isISOControl() || it in "/@:#?=&\\." }

internal fun parseSuggestions(json: String, query: String): List<String> {
    val data = JSONArray(json)
    if (data.optString(0) != query) return emptyList()
    val titles = data.optJSONArray(1) ?: return emptyList()
    return (0 until minOf(titles.length(), 25)).mapNotNull { index ->
        (titles.opt(index) as? String)?.trim()?.takeIf {
            it.length in 1..120 && it.none(Char::isISOControl) &&
                !it.equals(query, true) && "://" !in it
        }
    }.distinct().take(7)
}

internal suspend fun searchSuggestions(query: String, language: String): List<String> =
    withContext(Dispatchers.IO) {
        if (!suggestible(query)) return@withContext emptyList()
        val encoded = URLEncoder.encode(query, "UTF-8")
        val lang = URLEncoder.encode(language, "UTF-8")
        val target = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt" +
            "&hl=$lang&ie=utf-8&oe=utf-8&q=$encoded"
        val request = URL(target).openConnection() as HttpsURLConnection
        try {
            request.instanceFollowRedirects = false
            request.connectTimeout = 3500
            request.readTimeout = 4000
            request.setRequestProperty("Accept", "application/json")
            if (request.responseCode != 200) return@withContext emptyList()
            val text = request.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                val content = StringBuilder()
                while (true) {
                    val n = reader.read(buffer)
                    if (n == -1) break
                    if (content.length + n > 65536) return@withContext emptyList()
                    content.append(buffer, 0, n)
                }
                content.toString()
            }
            parseSuggestions(text, query)
        } finally { request.disconnect() }
    }
