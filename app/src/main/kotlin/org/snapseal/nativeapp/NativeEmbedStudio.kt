package org.snapseal.nativeapp

import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal val studioPage = Regex("""/studio/(?:digital|film|television)/([a-z0-9][a-z0-9-]{1,96})""")
private val postId = Regex("""post-([1-9][0-9]{1,11})""")
private val offset = Regex("""(?:0|[1-9][0-9]{0,5})(?:\.[0-9]{1,3})?""")
private val words = Regex("""[^a-z0-9]+""")

private fun String.studioSlug() = lowercase().replace(words, "-").trim('-')

/** A YouTube trailer in the WordPress hero is distinct from a full
 * publication. Some heroes specify just a timed excerpt of that video. */
internal data class StudioTrailer(val video: EmbedTarget, val clipped: Boolean) {
    fun identity(page: EmbedArticle) =
        "native-manual-" + manifestId(page.domain, page.key, "studio-youtube", video.key)

    fun matches(item: EmbeddedPage): Boolean {
        val slug = studioPage.matchEntire(item.page.key)?.groupValues?.get(1) ?: return false
        return item.page.domain == "funnyordie.com" && embedArticle(item.page.url) == item.page &&
            item.title.studioSlug() == slug && item.direct == null && item.players == listOf(video) &&
            video.service == EmbedService.YOUTUBE && video == embedTarget(video.url) &&
            item.manualId == identity(item.page)
    }

    fun labels(item: EmbeddedPage, response: JSONObject): Boolean {
        val title = socialText(response.text("title")).take(180)
        if (title.isBlank() || "-${item.title.studioSlug()}-" !in "-${title.studioSlug()}-") return false
        response.put("title", "Vista previa · $title").put("snap_preview", true)
        return true
    }
}

private fun Element.studioOffset(field: String): Double? {
    val value = attr(field)
    if (!offset.matches(value)) return null
    return value.toDoubleOrNull()?.takeIf { it in 0.0..604800.0 }
}

/** A studio hero can use a stylized title or contain a typo. The first
 * project heading after it may supply the exact title only if WordPress
 * identifies both headings with this post and Open Graph concurs. */
private fun Element.projectTitle(doc: Document, number: String, slug: String): String? {
    val headings = select(".entry-content h1,.entry-content h2").asSequence()
        .filter { it.closest("article") === this && !it.unrelatedVideo() }.take(2).toList()
    val first = headings.firstOrNull() ?: return null
    fun title(item: Element) = socialText(item.text()).take(180).takeIf { it.studioSlug() == slug }
    title(first)?.let { return it }
    val second = headings.getOrNull(1) ?: return null
    if (first.closest(".wp-block-nk-awb.hero") == null || second.closest(".wp-block-nk-awb") != null ||
        headings.any { heading ->
            !heading.hasClass("wp-block-kadence-advancedheading") ||
                heading.classNames().none { it.startsWith("kt-adv-heading${number}_") }
        }) return null
    val label = doc.select("meta[property=og:title][content]").singleOrNull()?.attr("content")
        ?.take(220)?.studioSlug() ?: return null
    if (label !in setOf(slug, "$slug-funny-or-die", "funny-or-die-$slug")) return null
    return title(second)
}

/** Restrict the fallback to the selected studio project's own hero.
 * A site-wide video, related post or ordinary link has no such identity. */
internal fun EmbedArticle.studioPlayer(doc: Document): EmbeddedPage? {
    if (domain != "funnyordie.com") return null
    val slug = studioPage.matchEntire(key)?.groupValues?.get(1) ?: return null
    val article = doc.select("article.single-entry.status-publish").singleOrNull() ?: return null
    val number = postId.matchEntire(article.id())?.groupValues?.get(1) ?: return null
    if (!article.hasClass(article.id()) || !doc.body().hasClass("page-id-$number") ||
        article.parents().any { it.normalName() == "article" }) return null
    val block = article.select(".entry-content .wp-block-nk-awb > .nk-awb-wrap[data-awb-video]")
        .filterNot { it.unrelatedVideo() }.singleOrNull() ?: return null
    if (block.attr("data-awb-type") != "yt_vm_video" || block.closest("article") !== article ||
        block.parent()?.hasClass("hero") != true) return null
    block.checkPressControls()
    val title = article.projectTitle(doc, number, slug) ?: return null
    val source = block.attr("data-awb-video").trim()
    val video = embedTarget(source) ?: return null
    if (video.service != EmbedService.YOUTUBE || source != "https://www.youtube.com/watch?v=${video.key}") return null
    val start = if (block.hasAttr("data-awb-video-start-time"))
        block.studioOffset("data-awb-video-start-time") ?: return null else 0.0
    val end = if (block.hasAttr("data-awb-video-end-time"))
        block.studioOffset("data-awb-video-end-time") ?: return null else null
    if (end != null && end <= start) return null
    val trailer = StudioTrailer(video, start > 0 || end != null)
    return EmbeddedPage(this, title, listOf(video), null, manualId = trailer.identity(this), studio = trailer)
}
