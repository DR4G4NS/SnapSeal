package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject

/** On sites that frequently attach a blob to a video, the public permalink
 * is the input to the normal resolver. The DOM never provides its credentials
 * or a replacement CDN address. The allowlist is also the message origin list. */
private val playerDomains = listOf(
    "instagram.com", "facebook.com", "tiktok.com", "threads.net", "threads.com", "bsky.app", "dailymotion.com",
    "vimeo.com", "youtube.com", "twitch.tv", "kwai.com", "snackvideo.com", "snapchat.com", "reddit.com",
    "vk.com", "vk.ru", "vkvideo.ru", "vkvideo.com", "ok.ru", "odnoklassniki.ru", "archive.org",
    "metatube.com", "ted.com", "icc-cricket.com", "bola.com", "vidio.com", "mixcloud.com",
    "soundcloud.com", "palcomp3.com", "palcomp3.com.br", "mthai.com", "4shared.com", "funnyordie.com",
    "iqiyi.com", "youku.com", "tudou.com", "youku.tv", "iq.com"
) + SocialSite.PINTEREST.origins
private val playerSites = buildMap {
    for (host in playerDomains) for (prefix in listOf("", "www.", "m.")) put(prefix + host, host)
    for (host in NativeProviders.peerHosts) put(host, host)
    put("old.reddit.com", "reddit.com")
    put("player.vimeo.com", "vimeo.com")
    put("clips.twitch.tv", "twitch.tv")
    put("music.youtube.com", "youtube.com")
    put("video.mthai.com", "mthai.com")
    put("blog.4shared.com", "blog.4shared.com")
    for (host in listOf("vevo.com", "www.vevo.com", "hq.vevo.com", "www.hq.vevo.com")) put(host, "vevo.com")
    put("v.youku.com", "youku.com")
    put("play.tudou.com", "tudou.com")
}
internal val playerOrigins = playerSites.keys.mapTo(mutableSetOf()) { "https://$it" }

internal fun playerSite(address: String?): String? {
    if (address == null || !address.startsWith("https://") || address.length > 4096) return null
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    if (uri.userInfo != null || uri.port !in setOf(-1, 443)) return null
    val host = uri.host?.lowercase() ?: return null
    if (driveViewerSite(uri)) return host
    return playerSites[host] ?: "bandcamp.com".takeIf {
        host.endsWith(".bandcamp.com") && host.count { it == '.' } == 2 &&
            host.substringBefore('.') !in setOf("www", "api", "discover", "daily")
    }
}

internal fun observedSite(page: String?) = xPage(page) || playerSite(page) != null || manualVideoSite(page) != null

private val playerFeed = Regex("""/(?:home|feed|explore|following|foryou|reels?|watch|shorts|videos)?/?""")

private val publicVideoQuery = Regex("""v=[A-Za-z0-9_-]{3,32}""")
private val encodedPlayerPath = Regex("""/(?:v_show/id_|video/)[A-Za-z0-9_-]{6,90}={0,2}(?:\.html?)?/?""")
private val publicPlayerPath = Regex("""/[a-zA-Z0-9_@./-]{1,250}""")

/** The public URL goes through the existing resolver. The key is used only for
 * matching a main-frame article to a player, never as the URL of a download. */
internal data class BrowserPublication(val site: String, val key: String, val url: String, val audio: Boolean = false)

private val vevoArticle = Regex("""/(?:vevo-[a-zA-Z0-9_-]{2,100}|(?:videos?|watch)/[a-zA-Z0-9_-]{2,96}(?:/[a-zA-Z0-9_-]{2,96})?)/?""")
private val sharedBlogArticle = Regex("""/(?:about|[0-9]{4}/[0-9]{1,2}/(?:[0-9]{1,2}/)?[a-zA-Z0-9_-]{3,128})/?""")
private val articlePaths = mapOf(
    "metatube.com" to Regex("/(?:[a-z]{2}/)?videos/([0-9]{3,18})(?:/[a-zA-Z0-9_.-]+)?/?"),
    "ted.com" to Regex("/talks/([a-zA-Z0-9_-]{3,230})/?"),
    "icc-cricket.com" to Regex("/videos/([a-zA-Z0-9_-]{3,230})/?")
)

internal fun playerPublication(url: String): BrowserPublication? {
    val site = playerSite(url) ?: return null
    if (!screenPageAllowed(url)) return null
    val uri = URI(url)
    if (driveViewerSite(uri)) return driveViewerArticle(url, uri)
    val path = when (site) {
        "snackvideo.com", "kwai.com" -> uri.rawPath.replaceFirst("/%40", "/@")
        "youku.com", "tudou.com", "youku.tv" -> uri.rawPath.replace("%3d", "=", ignoreCase = true)
        else -> uri.rawPath
    }
    if (site in internationalVideoSites) {
        val article = embedArticle(url)?.takeIf { it.domain == site } ?: return null
        return BrowserPublication(site, article.key, article.url)
    }
    val encodedId = site in setOf("youku.com", "tudou.com") && encodedPlayerPath.matches(path)
    if (uri.fragment != null || !encodedId && !publicPlayerPath.matches(path) || path.contains("//") ||
        path.split('/').any { it == ".." || it == "." }) return null
    if (site == "tudou.com" && uri.rawQuery?.matches(Regex("showid=[a-zA-Z0-9]{10,48}")) == true)
        return playerPublication(url.substringBefore('?'))
    if (site == "twitch.tv" && uri.rawQuery == "desktop-redirect=true" && path.startsWith("/videos/"))
        return playerPublication(url.substringBefore('?'))
    if (uri.rawQuery != null && (site !in setOf("facebook.com", "youtube.com") ||
            path.trimEnd('/') !in setOf("/watch", "/video.php", "/watch.php") ||
            !publicVideoQuery.matches(uri.rawQuery))) return null
    when (site) {
        "vevo.com" -> if (vevoArticle.matches(path) && publicVideoPath(uri)) {
            return BrowserPublication(site, path.trimEnd('/'), url)
        }
        "blog.4shared.com" -> if (sharedBlogArticle.matches(path)) {
            embedArticle(url)?.let { return BrowserPublication(site, it.key, it.url) }
        }
        "snapchat.com" -> Spotlight.id(url)?.let { return BrowserPublication(site, it, url) }
        "reddit.com" -> broadcastRoute(url)?.takeIf { it.kind == BroadcastKind.REDDIT }?.let {
            return BrowserPublication(site, it.id, it.page)
        }
        "bola.com", "mthai.com", "4shared.com", "iqiyi.com", "youku.com", "tudou.com" -> {
            val article = embedArticle(url)?.takeIf { it.domain == site } ?: return null
            return BrowserPublication(site, article.key, article.url, audio = site == "4shared.com" &&
                path.substringAfter('/').substringBefore('/') in setOf("audio", "music", "mp3", "embedMP3"))
        }
        "funnyordie.com" -> if (path.startsWith("/studio/") || path.startsWith("/videos/")) {
            embedArticle(url)?.let { return BrowserPublication(site, it.key, it.url) }
        }
        in articlePaths -> {
            if (!publicVideoPath(uri)) return null
            val id = articlePaths.getValue(site).matchEntire(path)?.groupValues?.get(1) ?: return null
            return BrowserPublication(site, id, url)
        }
    }
    val target = embedTarget(url) ?: return null
    if (playerSite(target.url) != site) return null
    if (target.service == EmbedService.BROADCAST && broadcastRoute(target.url)?.kind == BroadcastKind.TWITCH_CHANNEL)
        return null
    return BrowserPublication(site, target.service.name + "/" + target.key, target.url,
        audio = target.service == EmbedService.MUSIC || uri.host == "music.youtube.com")
}

private fun browserPost(url: String, site: String) = playerPublication(url)?.takeIf { it.site == site }

internal fun playerSources(page: String, data: JSONObject): BrowserSources {
    val denied = BrowserSources(blocked = true)
    val site = playerSite(page) ?: return denied
    if (!screenPageAllowed(page) || data.optBoolean("blocked")) return denied
    val current = data.text("playerPage")
    val target = current.takeIf { it.isNotEmpty() }?.let { browserPost(it, site) ?: return denied }
    val viewer = driveViewerSite(URI(page))
    if (viewer && (target == null || playerPublication(page)?.key != target.key)) return denied
    val feed = data.text("feedPage").takeIf { it.isNotEmpty() }
    if (feed != null) {
        if (target != null || playerSite(feed) != site) return denied
        val uri = URI(feed)
        if (uri.host != URI(page).host || uri.rawQuery != null || uri.rawFragment != null ||
            !playerFeed.matches(uri.rawPath) || "//" in uri.rawPath || !screenPageAllowed(feed)) return denied
    }
    val actual = feed ?: current.takeIf { target != null } ?: page
    val expected = target ?: browserPost(actual, site)
    if (target != null && URI(current).host != URI(page).host) return denied
    val clips = data.optJSONArray("posts").items().take(12).mapNotNull { row ->
        val entry = browserPost(row.text("url"), site) ?: return@mapNotNull null
        if (expected != null && (entry.key != expected.key || entry.site != expected.site)) return@mapNotNull null
        val url = target?.url ?: entry.url
        val label = browserHost(url)
        val seconds = row.optInt("seconds").takeIf { it in 1..864000 } ?: 0
        val height = row.optInt("height").takeIf { it in 1..16384 } ?: 0
        // Use public route components for the list, not text from the account's feed.
        val title = label + " · " + entry.key.substringAfterLast('/').take(64)
        WebMedia(Clip(url, title, label, seconds = seconds), audio = entry.audio,
            playing = row.optBoolean("playing"), height = height, embedded = true, fromPost = true)
    }.sortedByDescending { it.playing }.distinctBy { it.item.url }
    if (data.optJSONArray("posts")?.length() != 0 && clips.isEmpty()) return denied
    val pictures = if (viewer) emptyList() else pagePictureRows(data.optJSONArray("pictures").items(), actual)
    return BrowserSources(clips, pictures,
        renderedPage = feed ?: current.takeIf { target != null }, publication = target?.url)
}

/** Identify the enclosing public article, never the first link of the whole
 * page. A post with several video elements is resolved as a single publication.
 * Only return public route components, play state and dimensions. */
private val readPlayers = """
    (function() {
        const denied={blocked:true}, posts=[], empty={playerPage:'',posts};
        if (!window.isSecureContext || window.top!==window) return denied;
        const domain=name=>({'music.youtube.com':'youtube.com','video.mthai.com':'mthai.com',
            'v.youku.com':'youku.com','play.tudou.com':'tudou.com',
            'www.hq.vevo.com':'vevo.com','hq.vevo.com':'vevo.com'}[name] ||
            name.replace(/^(www|m|player|clips|old)\./,''));
        const host=domain(location.hostname);
        const secret=/(?:token|password|secret|signature|session|auth|credential|cookie|api.?key)|^(?:key|sig|jwt|nonce|ticket|hash|private|access_key|hdnea|hdnts|x-amz-.+)$/i;
        const closed=/^\/(?:accounts?|login|logout|oauth|auth|signup|signin|settings|messages|messaging|i\/flow|inbox|chat|direct|private|checkout|payments|challenge|checkpoint|captcha|consent|verify|premium)(?:\/|$)/i;
        function permitted(u) {
            if (u.protocol!=='https:' || u.username || u.password || u.port || u.hash ||
                closed.test(u.pathname) || /%2f|%5c/i.test(u.pathname)) return false;
            for (const name of u.searchParams.keys()) if (secret.test(name)) return false;
            return true;
        }
        function publicPost(raw) {
            if (!raw || raw.length>2048) return;
            try {
                const u=new URL(raw,location.href);
                if (!permitted(u) || domain(u.hostname)!==host) return;
                let p=u.pathname.replace(/\/$/,'');
                if (host==='snackvideo.com' || host==='kwai.com') p=p.replace(/^\/%40/,'/@');
                if (['tudou.com','youku.com','youku.tv'].includes(host)) p=p.replace(/%3d/ig,'=');
                if ((host==='youku.tv'||host==='iq.com') && u.search &&
                    !/^\?lang=[a-z]{2}(?:[_-][a-z]{2})?$/i.test(u.search)) return;
                if (host==='tudou.com' && u.search && !/^\?showid=[a-zA-Z0-9]{10,48}$/.test(u.search)) return;
                let m;
                if (host==='instagram.com') m=/^\/(?:[\w.]+\/)?(?:reels?|p|tv)\/([\w-]{3,64})$/.exec(p);
                else if (['tiktok.com','kwai.com','snackvideo.com'].includes(host)) m=/^\/(?:@[\w.]+\/)?video\/(\d{3,32})$/.exec(p);
                else if (host==='threads.net' || host==='threads.com') m=/^\/@[\w.]+\/post\/([\w-]{3,64})$/.exec(p);
                else if (host==='bsky.app') m=/^\/profile\/[\w.-]+\/post\/([\w-]{3,64})$/.exec(p);
                else if (host==='dailymotion.com') m=/^\/(?:embed\/)?video\/([a-z0-9]{3,18})(?:_[\w-]+)?$/i.exec(p);
                else if (host==='vimeo.com') m=/^\/(?:video\/)?(\d{3,16})$/.exec(p);
                else if (host==='twitch.tv') m=/^\/(?:videos\/|[\w]+\/clip\/)([\w-]{3,96})$/.exec(p);
                else if (host==='youtube.com') m=/^\/(?:shorts|live)\/([\w-]{11})$/.exec(p);
                else if (host==='facebook.com') m=/^\/(?:(?:[\w.]+\/)?videos\/|reels?\/)(\d{3,32})$/.exec(p);
                else if (host==='snapchat.com') m=/^\/(?:@[\w.-]+\/)?spotlight\/([\w-]{12,192})$/.exec(p);
                else if (host.startsWith('pinterest.')) m=/^\/pin\/(?:[\w-]+--)?(\d{3,32})$/.exec(p);
                else if (['vk.com','vk.ru','vkvideo.com','vkvideo.ru'].includes(host))
                    m=/^\/(?:video|clip)(-?\d{1,20}_\d{1,20})$/.exec(p);
                else if (host==='ok.ru' || host==='odnoklassniki.ru') m=/^\/(?:video|videoembed)\/(\d{3,32})$/.exec(p);
                else if (host==='reddit.com')
                    m=/^\/(?:(?:r|user)\/[\w-]+\/)?comments\/([a-z0-9]{4,12})(?:\/[\w-]+)?$/.exec(p);
                else if (host==='archive.org') m=/^\/(?:details|embed)\/([\w-][\w.-]{1,179})$/.exec(p);
                else if (host==='vidio.com') m=/^\/(?:watch|embed)\/(\d{3,18})(?:-[\w-]+)?$/.exec(p);
                else if (host==='bola.com') m=/^\/(?:[\w-]+\/)?(?:read|video)\/(\d{3,16})(?:\/[\w-]+)?$/.exec(p);
                else if (host==='vevo.com')
                    m=/^(\/(?:vevo-[\w-]{2,100}|(?:videos?|watch)\/[\w-]{2,96}(?:\/[\w-]{2,96})?))$/.exec(p);
                else if (host==='blog.4shared.com')
                    m=/^(\/(?:about|\d{4}\/\d{1,2}\/(?:\d{1,2}\/)?[\w-]{3,128}))$/.exec(p);
                else if (host==='mthai.com') m=/(?:^|\/)(\d{3,18})(?:\.html?)?$/i.exec(p);
                else if (host==='4shared.com') m=/^\/(?:video|music|audio|mp3|file|embed|embedMP3|embedVideo)\/([a-zA-Z0-9_-]{3,96})(?:\/[\w.-]+)?$/.exec(p);
                else if (host==='funnyordie.com') m=/^(\/(?:studio|videos)\/[\w./-]{2,192})$/.exec(p);
                else if (host==='iqiyi.com') m=/^\/(?:v_|w_)([\w-]{4,100})\.html?$/.exec(p);
                else if (host==='youku.tv') m=/^\/v\/v_show\/id_([\w-]{6,90}={0,2})\.html?$/.exec(p);
                else if (host==='iq.com') {
                    m=/^\/(?:short|play)\/(?:[a-zA-Z0-9_][\w-]{0,180}-)?([a-z0-9]{8,18})$/.exec(p);
                    if (m && !/\d/.test(m[1])) return;
                } else if (host==='youku.com' || host==='tudou.com')
                    m=/^\/(?:v_show\/id_|video\/)([\w-]{6,90}={0,2})(?:\.html?)?$/.exec(p);
                else if (host==='ted.com') m=/^\/talks\/([\w-]{3,230})$/.exec(p);
                else if (host==='icc-cricket.com') m=/^\/videos\/([\w-]{3,230})$/.exec(p);
                else if (host==='metatube.com') m=/^\/(?:[a-z]{2}\/)?videos\/(\d{3,18})(?:\/[\w.-]+)?$/.exec(p);
                else if (host.endsWith('.bandcamp.com')) m=/^\/track\/([\w.-]{1,200})$/.exec(p);
                else if (['mixcloud.com','soundcloud.com','palcomp3.com','palcomp3.com.br'].includes(host)) {
                    if (/^\/(?:search|discover|feed|artists|charts|trending|upload|you|people|settings|busca|generos|artistas|playlists?|noticias|app|api|blog|podcasts?|musicas|top|home|downloads?|conta|perfil|widget|categories)\//i.test(p) ||
                        /\/(?:favorites|playlists|sets|tracks|reposts|following|followers|likes|stations|albums|about|uploads)$/i.test(p)) return;
                    m=/^\/([\w~-]+\/[\w~-]+)$/.exec(p);
                } else if ([${NativeProviders.peerHosts.joinToString(",") { "'$it'" }}].includes(host))
                    m=/^\/(?:videos\/(?:watch|embed)|w)\/([\w-]{18,64})$/.exec(p);
                if (m) return {url:u.origin+(['tudou.com','youku.com','youku.tv'].includes(host)?
                    u.pathname.replace(/\/$/,''):p),id:m[1]};
                if ((host==='youtube.com' || host==='facebook.com') && /^\/(?:watch|watch\.php|video\.php)$/.test(p)) {
                    const ids=u.searchParams.getAll('v');
                    if (ids.length!==1 || u.searchParams.has('list')) return;
                    if ((host==='youtube.com' ? /^[\w-]{11}$/ : /^\d{3,32}$/).test(ids[0]))
                        return {url:u.origin+p+'?v='+ids[0],id:ids[0]};
                }
            } catch (_) {}
        }
        const shown=el=>{
            if (!el || !el.isConnected || el.closest('[hidden],[aria-hidden=true]')) return false;
            const r=el.getBoundingClientRect();
            if (r.width<24 || r.height<24 || r.bottom<=0 || r.top>=innerHeight || r.right<=0 || r.left>=innerWidth) return false;
            if (el.checkVisibility && !el.checkVisibility({checkOpacity:true,checkVisibilityCSS:true})) return false;
            const s=getComputedStyle(el);
            return s.display!=='none' && s.visibility!=='hidden' && s.opacity!=='0';
        };
        if (!permitted(new URL(location.href)) || document.querySelector(
            '[data-paywall=true],[data-login-required=true],[itemprop="isAccessibleForFree"][content=false i],[data-age-gate=true]') ||
            Array.from(document.querySelectorAll('input[type=password],form[action*=captcha]')).slice(0,6).some(shown))
            return denied;
        const current=publicPost(location.href);
        if (current) empty.playerPage=current.url;
        else if (!location.search && /^\/(?:home|feed|explore|following|foryou|reels?|watch|shorts|videos)?\/?$/.test(location.pathname))
            empty.feedPage=location.origin+location.pathname;
        const article='article,[role=article],[data-e2e="recommend-list-item-container"],[data-e2e="feed-item"]';
        const music=location.hostname==='music.youtube.com' || host==='4shared.com' &&
            /^\/(?:music|audio|mp3|embedMP3)\//.test(location.pathname) ||
            ['mixcloud.com','soundcloud.com','palcomp3.com','palcomp3.com.br'].includes(host) ||
            host.endsWith('.bandcamp.com');
        const elements=Array.from(document.querySelectorAll(music?'audio,video':'video')).slice(0,64);
        const video=elements.filter(shown);
        const inDialog=video.some(v=>v.closest('[role=dialog],[aria-modal=true]'));
        for (const v of video) {
            if (posts.length>=12) break;
            if (inDialog && !v.closest('[role=dialog],[aria-modal=true]')) continue;
            const row=v.closest(article);
            if (v.closest('[data-ad=true],[data-sponsored=true],[data-testid=placementTracking],.ad-showing')) continue;
            if (v.mediaKeys || /\bnodownload\b/i.test(v.getAttribute('controlslist')||'') ||
                v.closest('[data-drm=true],[data-protected=true],[data-private=true],[data-download-allowed=false]') ||
                (row && row.querySelector('[data-drm=true],[data-protected=true],[data-private=true],[data-download-allowed=false]'))) return denied;
            let own=publicPost(v.closest('a[href]')?.href);
            if (row) {
                const time=Array.from(row.querySelectorAll('time')).slice(0,6).find(t=>t.closest(article)===row);
                const stamp=publicPost(time?.closest('a[href]')?.href);
                if (stamp && own && stamp.id!==own.id) continue;
                own=own || stamp;
                if (!own) {
                    const links=new Map();
                    for (const a of Array.from(row.querySelectorAll('a[href]')).slice(0,32)) {
                        if (a.closest(article)!==row) continue;
                        const ref=publicPost(a.href);
                        if (ref) links.set(ref.id,ref);
                    }
                    if (links.size>1) continue;
                    own=links.values().next().value;
                }
            }
            if (own && current && own.id!==current.id) continue;
            if (!own && (!current || video.length!==1 && !inDialog)) continue;
            const target=own || current;
            posts.push({url:target.url,playing:!v.paused && !v.ended && v.readyState>=2,
                height:v.videoHeight || 0,seconds:Number.isFinite(v.duration)?Math.floor(v.duration):0});
        }
        if (current && !posts.length && !video.length) {
            // A lazy player can be a public iframe or a cover until the first
            // tap. Require a declaration for this ID. No cross-frame access.
            const sensitive='[data-private=true],[data-protected=true],[data-drm=true],[data-download-allowed=false]';
            if (document.querySelector(sensitive) || elements.some(v=>v.mediaKeys ||
                /\bnodownload\b/i.test(v.getAttribute('controlslist')||''))) return denied;
            const labels=Array.from(document.querySelectorAll('link[rel=canonical][href],meta[property="og:url"]'))
                .slice(0,4).map(el=>publicPost(el.href||el.content));
            let canonical=labels.length && labels.every(label=>label && label.id===current.id);
            const peer=[${NativeProviders.peerHosts.joinToString(",") { "'$it'" }}].includes(host);
            // A PeerTube URL can spell one UUID in hex or Flickr base58.
            let peerAlias='', exact=false;
            const samePublication=ref=>ref && (ref.id===current.id || peerAlias && ref.id===peerAlias);
            if (peer && !canonical && /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i.test(current.id) &&
                labels.length===2 && labels.every(tag=>tag && tag.id===labels[0]?.id) &&
                /^[A-Za-z0-9_-]{18,28}$/.test(labels[0]?.id||'') &&
                document.querySelector('meta[property="og:type"][content^="video" i]')) {
                const players=Array.from(document.querySelectorAll('meta[property="og:video"],'+
                    'meta[property="og:video:url"],meta[property="og:video:secure_url"]')).slice(0,8)
                    .map(tag=>publicPost(tag.content)).filter(Boolean);
                if (typeof BigInt==='function') {
                    const digits='123456789abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ';
                    let value=BigInt('0x'+current.id.replace(/-/g,'')), result='';
                    const base=BigInt(58);
                    while (value>0) {
                        result=digits[Number(value%base)]+result;
                        value=value/base;
                    }
                    result=result.padStart(22,'1');
                    if (result===labels[0].id) peerAlias=result;
                }
                exact=!!peerAlias && players.length>0 && players.every(samePublication);
                canonical=exact;
            }
            if (canonical && host==='mixcloud.com' && document.querySelector('meta[property="og:image"][content]')) {
                // A hidden player and an oEmbed declaration can identify
                // a show. The actual preview must still pass NativeMusic.
                const audio=elements.filter(el=>el.tagName==='AUDIO' && !el.closest('aside,nav,footer,[data-ad=true]'));
                const player=audio.length===1 && labels.length===2 &&
                    document.querySelector('link[rel=alternate][type*=oembed]') &&
                    document.querySelector('meta[property="og:title"][content]');
                exact=!!player || Array.from(document.querySelectorAll('script:not([src])')).slice(0,24).some(script=>{
                    const body=script.textContent;
                    return body && body.length<2000000 && body.includes('cloudcast') &&
                        body.includes('previewUrl') && body.includes('audio-previews.mixcloud.com') &&
                        body.includes(current.id.split('/')[1]);
                });
            }
            if (host==='dailymotion.com') {
                const frames=Array.from(document.querySelectorAll('iframe[src]')).slice(0,24);
                for (const frame of frames) {
                    if (!shown(frame) || frame.hasAttribute('srcdoc') ||
                        frame.closest('[data-ad=true],[data-sponsored=true],.ad-showing')) continue;
                    try {
                        const u=new URL(frame.src);
                        if (!permitted(u)) continue;
                        const ids=u.searchParams.getAll('video');
                        if (u.hostname==='geo.dailymotion.com' && /^\/player(?:\/[\w-]{1,64})?\.html\/?$/.test(u.pathname)) {
                            const owner=frame.closest('[data-video-id],[data-video]');
                            const attr=owner?.getAttribute('data-video-id')||owner?.getAttribute('data-video');
                            if (attr && attr!==current.id) continue;
                            if (ids.length===1 && ids[0]===current.id) exact=true;
                            if (canonical && !ids.length && frames.filter(shown).length===1 &&
                                !u.searchParams.has('playlist') && !u.searchParams.has('videoId') &&
                                !frame.closest('aside,nav,footer,[data-ad],[data-sponsored]')) exact=true;
                        }
                        if (u.pathname.startsWith('/embed/video/') && publicPost(frame.src)?.id===current.id &&
                            (!ids.length || ids.length===1 && ids[0]===current.id)) exact=true;
                    } catch (_) {}
                }
            }
            if (canonical && (host==='threads.com' || host==='threads.net')) {
                const owner=location.pathname.split('/')[1].slice(1).toLowerCase();
                const declared=$declaredThreadVideo(current.id,owner);
                if (declared<0) return denied;
                if (declared>0) exact=true;
                // A deferred player must have its own time link on the post,
                // not a neighbouring reply or recommendation.
                for (const v of elements) {
                    let box=v.parentElement;
                    for (let depth=0;box && depth<9;depth++,box=box.parentElement) {
                        if (box.tagName==='BODY' || box.querySelectorAll('video').length>1) break;
                        const stamps=Array.from(box.querySelectorAll('time')).slice(0,8)
                            .map(time=>publicPost(time.closest('a[href]')?.href)).filter(Boolean);
                        if (!stamps.length) continue;
                        if (stamps.every(samePublication) && !v.closest('[data-sponsored=true],[data-ad=true],aside')) exact=true;
                        break;
                    }
                }
            }
            if (canonical && host==='instagram.com' && /^\/(?:[\w.]+\/)?(?:reels?|tv)\//.test(location.pathname) &&
                (document.querySelector('meta[property="og:image"][content]') ||
                    Array.from(document.querySelectorAll('img')).slice(0,20).some(shown))) exact=true;
            if (canonical && ['blog.4shared.com','mthai.com','funnyordie.com','vevo.com'].includes(host)) {
                // A publisher may expose a tutorial or trailer solely in a
                // frame. Never read its document or use the frame as a file.
                for (const frame of Array.from(document.querySelectorAll('iframe[src]')).slice(0,20)) {
                    if (!shown(frame) || frame.hasAttribute('srcdoc') ||
                        frame.closest('aside,nav,footer,[data-ad],[data-sponsored],.ad-showing')) continue;
                    try {
                        const u=new URL(frame.src);
                        if (permitted(u) && /^(?:www\.)?youtube(?:-nocookie)?\.com$/.test(u.hostname) &&
                            /^\/embed\/[\w-]{11}\/?$/.test(u.pathname) && !u.searchParams.has('list')) exact=true;
                    } catch (_) {}
                }
            }
            // Some publishers render a poster until the user starts playback.
            // Count a declared player only for this exact canonical publication.
            // These values never leave the document and never become a file URL.
            if (canonical && (music || ['metatube.com','icc-cricket.com','bola.com','archive.org','ted.com',
                'mthai.com','4shared.com','blog.4shared.com','vevo.com','funnyordie.com','iqiyi.com','youku.com','tudou.com','youku.tv','iq.com'].includes(host) ||
                peer)) {
                const published=raw=>{
                    if (typeof raw!=='string' || raw.length>2048 || !raw.startsWith('https://')) return false;
                    try {
                        const u=new URL(raw);
                        if (!permitted(u)) return false;
                        const self=publicPost(raw);
                        return !self || samePublication(self);
                    } catch (_) {return false;}
                };
                const tags=Array.from(document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],'+
                    'meta[property="og:video:secure_url"],meta[property="og:audio"],meta[property="og:audio:url"]')).slice(0,8);
                const videoType=document.querySelector('meta[property="og:type"][content^="video" i]');
                if ((videoType || music) && tags.some(t=>published(t.content))) exact=true;
                const objects=[];
                function entity(node,depth) {
                    if (!node || depth>3 || objects.length>1 || typeof node!=='object' || --budget<0) return;
                    if (Array.isArray(node)) {
                        for (const item of node.slice(0,16)) entity(item,depth+1);
                        return;
                    }
                    if (node.isAccessibleForFree===false || node.isAccessibleForFree==='false' ||
                        node.downloadAllowed===false || node.downloadAllowed==='false') gated=true;
                    const type=typeof node['@type']==='string'?node['@type'].split('/').pop():'';
                    if (music?['AudioObject','MusicRecording','MusicEpisode'].includes(type):type==='VideoObject') {
                        objects.push(node);
                        return;
                    }
                    for (const key of ['@graph','mainEntity','video','audio']) entity(node[key],depth+1);
                }
                let budget=80, gated=false;
                for (const script of Array.from(document.querySelectorAll('script[type="application/ld+json"]')).slice(0,8)) {
                    const value=script.textContent;
                    if (!value || value.length>120000 || budget<0) continue;
                    try {entity(JSON.parse(value),0);} catch (_) {}
                }
                if (gated) return denied;
                if (objects.length===1) {
                    const item=objects[0], ref=publicPost(item.url);
                    if (ref && !samePublication(ref)) exact=false;
                    else if ((published(item.contentUrl) || published(item.embedUrl)) &&
                        (ref || item.name && (item.thumbnailUrl || item.duration))) exact=true;
                    else if (host==='youku.tv' && !item.url && typeof item.name==='string' &&
                        item.name.trim() && item.uploadDate) {
                        const poster=Array.isArray(item.thumbnailUrl)?item.thumbnailUrl[0]:item.thumbnailUrl;
                        if (typeof poster==='string' && /^https:\/\/(?:[\w-]+\.)*ykimg\.com\//i.test(poster)) exact=true;
                    }
                    // Palco's audio element is created on play. A single titled,
                    // canonical recording is enough to offer the public page.
                    // The Kotlin resolver still requires downloadAllowed and
                    // confirms the artist, the recording and the MP3 headers.
                    else if ((host==='palcomp3.com.br' || host==='palcomp3.com') &&
                        String(item['@type']).split('/').pop()==='MusicRecording' &&
                        (!item.url || ref && ref.id===current.id) && typeof item.name==='string' &&
                        item.name.trim().length>=2 && item.name.length<=300 &&
                        document.title.toLowerCase().includes(item.name.trim().toLowerCase())) exact=true;
                }
            }
            if (exact && (!labels.length || canonical)) posts.push({url:current.url,playing:false,height:0,seconds:0});
        }
        return empty;
    })()
""".trimIndent()

internal val inspectPostBadge = readPlayers
internal val inspectPostMedia by lazy {
    // Preserve the photo panel and the generic reader for ordinary media pages.
    // Discard indirect file URLs when we have an exact public post.
    """(function(){
        const selected=$readPlayers;
        if (selected.blocked) return selected;
        const generic=${inspectVisibleSources.removeSuffix(";")};
        // A page can retain unrelated recommendations while the current
        // player is being replaced. Never return their files for a permalink.
        if (generic.blocked || !selected.playerPage && !selected.posts.length) return generic;
        selected.pictures=generic.pictures;
        return selected;
    })()"""
}
