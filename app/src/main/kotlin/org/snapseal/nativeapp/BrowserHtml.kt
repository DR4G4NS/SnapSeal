package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject

/** A list of renditions of one visible HTML player. Never conflate a
 * carousel, an unrelated embed or two independent players. */
internal class VisibleHtml private constructor(
    val page: String, val files: List<PageSource>, val audio: Boolean
) {
    companion object {
        fun read(page: String, media: List<WebMedia>, objectData: JSONObject?): VisibleHtml? {
            val row = objectData ?: return null
            if (media.size !in 1..16 || !shareablePage(page) || siteForUrl(page) != null ||
                NativeProviders.skipGeneric(URI(page)) || mediaUrl(page) != null ||
                NativeMature.name(browserHost(page)) != null || NativeEmbed.supports(page)) return null
            val audio = row.text("kind") == "audio"
            if (row.text("kind") !in setOf("video", "audio") ||
                media.any { it.embedded || it.audio != audio }) return null
            val entries = row.optJSONArray("files") ?: return null
            if (entries.length() !in 1..16) return null
            val captions = if (audio) emptyList() else row.optJSONArray("tracks").items().take(32)
                .mapNotNull { track ->
                    htmlCaption(track.text("kind"), track.text("lang"), track.text("url"),
                        track.text("type"), track.text("label"))
                }.distinctBy { it.language.lowercase() }
            val title = browserTitle(row.text("title"), page)
            val cover = if (audio) "" else screenAsset(row.text("poster")).orEmpty()
            val owner = HtmlPlayer(audio, title, cover, captions)
            val files = entries.items().mapIndexed { n, entry ->
                val url = screenAsset(entry.text("url")) ?: return null
                val type = entry.text("type").substringBefore(';').trim().lowercase()
                if (!htmlMediaType(type) || mediaUrl(url, type) == null || url == page || '#' in url) return null
                val height = if (audio) 0 else entry.optInt("height").takeIf { it in 90..8640 } ?: 0
                PageSource("element-$n", url, title, cover, browserHost(page), html = HtmlSource(owner, type, height))
            }.distinctBy { it.url }
            if (files.map { it.url }.toSet() != media.map { it.item.url }.toSet()) return null
            if (files.size < 2 && captions.isEmpty()) return null
            return VisibleHtml(page, files, audio)
        }
    }
}

internal fun MainActivity.chooseVisibleHtml(player: VisibleHtml, read: suspend (VisibleHtml) -> Media) {
    choose(player.page, player.audio, ready = null, itemIndex = 0) { _, _, _ -> read(player) }
}

/** Serialize only the attributes needed by the ordinary HTML reader. No
 * innerHTML, form data, blobs, storage or listeners on unrelated origins. */
internal const val readHtmlPlayer = """
    function singlePlayer() {
        if (players.length!==1 || media.length<1 || media.length>16) return;
        const el=players[0];
        if (el.closest('nav,aside,footer,[inert],.related,.related-videos,.recommendations,'+
            '.recommended,.suggestions,[data-recommendation],[data-related],wix-video')) return;
        const sound=el.tagName==='AUDIO', files=[], tracks=[];
        const sources=take(el,'source[src]',17);
        if (el.hasAttribute('src')) sources.unshift(el);
        if (!sources.length || sources.length>16) return;
        for (const src of sources) {
            if (src!==el && src.parentElement!==el || src.closest('[hidden],[aria-hidden="true"],[inert]')) return;
            const url=address(src.src);
            if (!url) return;
            let height=0;
            for (const name of ['res','data-quality','label','data-height','data-res','size','height']) {
                if (name==='height' && src===el) continue;
                const value=(src.getAttribute(name)||'').trim();
                if (!/^\d{2,4}p?$/i.test(value)) continue;
                const h=parseInt(value,10);
                if (h>=90 && h<=8640) {height=h;break;}
            }
            files.push({url,height,type:(src.getAttribute('type')||'').slice(0,120)});
        }
        if (!sound) for (const tag of take(el,'track[src]',32)) {
            if (tag.parentElement!==el || tag.closest('[hidden],[aria-hidden="true"],[inert]')) continue;
            const url=address(tag.src);
            if (!url) continue;
            tracks.push({url,kind:(tag.getAttribute('kind')||'').slice(0,20),
                lang:(tag.srclang||'').slice(0,40),type:(tag.getAttribute('type')||'').slice(0,64),
                label:(tag.label||'').slice(0,80)});
        }
        if (files.length<2 && !tracks.length) return;
        return {kind:sound?'audio':'video',title:String(label(el)||'').slice(0,140),
            poster:address(el.poster),files,tracks};
    }
"""
