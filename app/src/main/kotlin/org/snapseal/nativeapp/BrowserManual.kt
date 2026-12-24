package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject

/** Separate, manually selected public pages. Never offer a preview or a
 * recommendation as the movie. A tap submits the original page to the same
 * Kotlin reader used by Paste. The page only reports a state, never a file,
 * title, thumbnail, credential or an alternate URL. */
internal val manualVideoOrigins: Set<String> by lazy {
    val active = NativeMature.homes.values.map { URI(it).host.removePrefix("www.") }
    (active + manualArticleHosts).flatMap { host ->
        listOf("", "www.", "m.", "mobile.").map { "https://$it$host" }
    }.toSet()
}

internal fun manualVideoSite(url: String?): String? {
    if (url == null || !url.startsWith("https://", true)) return null
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
    val bare = host.removePrefix("www.").removePrefix("m.")
    return if (bare in manualArticleHosts) bare else NativeMature.name(host)
}

internal fun manualVideoPost(page: String): String? = try {
    if (manualVideoSite(page) in manualArticleHosts) embedArticle(page)?.domain?.takeIf { it in manualArticleHosts }
    else maturePost(page)?.site
} catch (_: ProtectedMedia) {
    null
}

internal fun manualVideoSources(page: String, state: String?): BrowserSources {
    if (!screenPageAllowed(page)) return BrowserSources(blocked = true)
    val post = manualVideoPost(page) ?: return BrowserSources(blocked = true)
    if (state == "0") return BrowserSources()
    if (state != "1" && state != "2") return BrowserSources(blocked = true)
    val clip = Clip(page, post, post, "", 0)
    return BrowserSources(listOf(WebMedia(clip, state == "2", embedded = true, fromPost = true)), publication = page)
}

internal fun inspectManualVideo(page: String): String {
    val site = manualVideoSite(page)
    return "$inspectManualFrame(${JSONObject.quote(page)},${site in manualArticleHosts},${site in mp3Articles});"
}

private val inspectManualFrame by lazy {
    """
    (function(address,article,music) {
        if (window.top!==window || !window.isSecureContext || location.protocol!=='https:' ||
            location.href!==new URL(address).href || location.hash || location.port) return -1;
        const rules=${matureBrowserRules()};
        const restricted=new Set(rules.markers);
        const labels=new RegExp(rules.labels,'i'), reference=new RegExp(rules.reference,'i');
        const extras=new RegExp(rules.extras,'i');
        const denied=rules.flags.map(pattern=>new RegExp(pattern,'i'));
        ${xAccessForm}
        if (hasVisibleAccessForm() || document.querySelector('[data-protected=true], [data-download-allowed=false],'+
            '[data-download-allowed="0"], [controlslist*="nodownload" i]')) return -1;
        const checks=rules.attributes.map(key=>'['+key+']').join(',');
        const controls='title,h1,h2,button,legend,form,iframe,[id],[class],[name],[data-allow-download],'+
            '[itemprop=isAccessibleForFree],'+checks;
        const all=document.querySelectorAll(controls);
        if (all.length>5000) return -1;
        for (const el of all) {
            const names=[el.id,el.getAttribute('class'),el.getAttribute('name')].join(' ').toLowerCase();
            if (names.split(/\s+/).some(name=>restricted.has(name.replace(/[-_]/g,'')))) return -1;
            if (el.matches('title,h1,h2,button,legend') &&
                labels.test(el.textContent.trim().slice(0,160).replace(/^¿/,''))) return -1;
            if (el.matches('form,iframe') &&
                reference.test((el.getAttribute('action')||'')+' '+(el.getAttribute('src')||''))) return -1;
            if (/^(?:false|0|no)$/i.test(el.getAttribute('data-allow-download')||'') ||
                el.matches('[itemprop=isAccessibleForFree]') &&
                    /^(?:false|0|no)$/i.test((el.getAttribute('content')||el.textContent).trim())) return -1;
            if (el.matches(checks)) for (const key of rules.attributes) if (el.hasAttribute(key) &&
                !/^(?:false|0|no|off)$/i.test(el.getAttribute(key))) return -1;
        }
        let size=0;
        for (const node of document.querySelectorAll('script:not([src])')) {
            const data=node.textContent;
            if ((size+=data.length)>4000000 || denied.some(pattern=>pattern.test(data))) return -1;
        }
        const pages=document.querySelectorAll('link[rel=canonical][href],meta[property="og:url"][content],meta[name="og:url"][content]');
        if (pages.length>16) return -1;
        const current=new URL(location.href);
        for (const el of pages) {
            const declared=new URL(el.href || el.content,document.baseURI);
            if (declared.protocol!=='https:' || declared.port || declared.username || declared.password ||
                declared.hostname.replace(/^www\./,'')!==location.hostname.replace(/^www\./,'') ||
                declared.pathname.replace(/\/$/,'')!==location.pathname.replace(/\/$/,'') ||
                declared.searchParams.get('viewkey')!==current.searchParams.get('viewkey') ||
                article && declared.search!==current.search) return -1;
        }
        function primary(player) {
            if (player.closest('aside,nav,footer,template,noscript,[role=navigation],[hidden],[inert],'+
                '[aria-hidden=true],[data-related],[data-recommendation]')) return false;
            const box=player.getBoundingClientRect();
            if (!box.width || !box.height || player.checkVisibility &&
                !player.checkVisibility({checkOpacity:true,checkVisibilityCSS:true})) return false;
            for(let node=player;node;node=node.parentElement)
                if (extras.test(node.id+' '+(node.getAttribute('class')||''))) return false;
            return true;
        }
        const players=document.querySelectorAll('video,audio');
        if (players.length>64) return -1;
        let found=0;
        for (const player of players) {
            if (player.mediaKeys) return -1;
            if (primary(player)) found=player.tagName==='VIDEO'?1:(found || 2);
        }
        if (found) return found;
        // Only a matching canonical page may declare a player before
        // mounting it. The actual media is always reread anonymously.
        if (pages.length && document.querySelector('meta[property="og:type"][content^="video" i]') &&
            document.querySelector('meta[property="og:video"][content^="https://"],'+
                'meta[property="og:video:secure_url"][content^="https://"]')) return 1;
        if (!article) return 0;
        const controlsForSong='a[href*=".mp3" i],a[data-dwn*=".mp3" i]';
        const targets=document.querySelectorAll('main iframe,article iframe,#player iframe,'+
            '.download_btn a[href],.watchSectionServers [data-server],[data-video-id],'+controlsForSong);
        if (targets.length>64) return -1;
        for (const el of targets) {
            if (!primary(el)) continue;
            if (el.matches(controlsForSong)) {
                if (music && (el.hasAttribute('data-bitrate') || /\d{2,3}\s*k(?:bps|bit\/s|b\/s)\b/i.test(el.textContent))) return 2;
            } else if (el.tagName!=='IFRAME' ||
                /^https:\/\/(?:(?:www\.|m\.)?(?:youtube(?:-nocookie)?\.com|dailymotion\.com|vidio\.com)|player\.vimeo\.com|archive\.org)\//i.test(el.src))
                return 1;
        }
        return 0;
    })
    """.trimIndent()
}
