package org.snapseal.nativeapp

import android.webkit.WebView
import org.json.JSONObject

/**
 * One read of the rendered document. Nothing is installed on the page.
 * Inspect public declarations and already displayed media, including open
 * web components. Never read frames, cookies, storage, network logs or blobs.
 */
internal val inspectVisibleSources = """
    (function () {
        const media = [], pictures = [], roots = [document];
        const mediaSeen = new Set(), pictureSeen = new Set();
        const denied = {blocked:true,media:[],pictures:[]};
        if (!window.isSecureContext) return denied;
        const file = /\.(?:mp[34]|webm|m4[av]|mov|mkv|og[agv]|opus|wav|flac|aac|m3u8|mpd)(?:[?#]|$)/i;
        const image = /\.(?:jpe?g|png|webp|avif|gif)(?:[?#]|$)/i;
        const protectedKey = /token|password|secret|signature|session|auth|credential|cookie|api.?key|^(?:key|sig|jwt|nonce|ticket|hdnea|hdnts|x-amz-.+)$/i;
        function address(raw) {
            if (typeof raw !== 'string' || !raw.trim() || raw.length > 4096 || raw.startsWith('#')) return '';
            try {
                const url = new URL(raw,document.baseURI);
                if (url.protocol !== 'https:' || url.username || url.password) return '';
                for (const key of url.searchParams.keys()) if (protectedKey.test(key)) return '';
                url.hash = '';
                return url.href;
            } catch (_) { return ''; }
        }
        function visible(el,min) {
            if (!el || el.hidden || el.getClientRects().length === 0 ||
                el.clientWidth < min || el.clientHeight < min ||
                el.closest('[hidden],[aria-hidden="true"]')) return false;
            if (el.checkVisibility && !el.checkVisibility({checkOpacity:true,checkVisibilityCSS:true})) return false;
            const style = getComputedStyle(el);
            return style.display !== 'none' && style.visibility !== 'hidden' && style.opacity !== '0';
        }
        function label(el) {
            const figure = el.closest('figure');
            const caption = figure && figure.querySelector('figcaption');
            return el.getAttribute('aria-label') || el.alt || el.title ||
                (caption && caption.textContent) || document.title;
        }
        function addMedia(raw,title,kind,player) {
            if (media.length >= 32) return;
            const url = address(raw);
            if (!url || mediaSeen.has(url)) return;
            const active = !!player && player.currentSrc === raw;
            const playing = active && !player.paused && !player.ended && player.readyState >= 2;
            mediaSeen.add(url);
            media.push({url,title:String(title || '').trim().slice(0,140),kind,playing,
              width:active ? player.videoWidth || 0 : 0, height:active ? player.videoHeight || 0 : 0,
              seconds:active && Number.isFinite(player.duration) ? Math.floor(player.duration) : 0});
        }
        function addPicture(raw,title,kind,width,height) {
            if (pictures.length >= 60) return;
            const url = address(raw);
            if (!url || pictureSeen.has(url) ||
                /(?:avatar|favicon|sprite|emoji|pixel\.gif|tracking[._-]|logo[._-])/i.test(new URL(url).pathname)) return;
            pictureSeen.add(url);
            pictures.push({url,title:String(title || document.title || '').trim().slice(0,140),
                           kind,width:width||0,height:height||0});
        }
        function take(root,selector,count) {
            const list = root.querySelectorAll(selector), selected = [];
            for (let i=0;i<list.length && i<count;i++) selected.push(list[i]);
            return selected;
        }
        let walked = 0;
        for (let i=0;i<roots.length && roots.length<8 && walked<800;i++) {
            const walker=document.createTreeWalker(roots[i],NodeFilter.SHOW_ELEMENT);
            for (let el=walker.nextNode();el && walked++<800 && roots.length<8;el=walker.nextNode()) {
                if (el.shadowRoot && visible(el,1)) roots.push(el.shadowRoot);
            }
        }
        const players=[];
        for (const root of roots) {
            if (root.querySelector('[itemprop="isAccessibleForFree"][content="false" i],[data-private=true],'+
                '[data-protected=true],[data-paywall=true],[data-download-disabled=true],[data-allow-download=false],'+
                '[data-download-allowed=false],[data-login-required=true],[data-age-gate=true],[data-drm=true]') ||
                take(root,'input[type=password],form[action*=captcha]',6).some(el=>visible(el,1))) return denied;
            for (const el of take(root,'audio,video',64)) {
                if (el.mediaKeys || /\bnodownload\b/i.test(el.getAttribute('controlslist') || '')) return denied;
                if (el.closest('[hidden],[aria-hidden=true]')) continue;
                if ((el.tagName === 'VIDEO' || el.controls) && !visible(el,1)) continue;
                if (players.length<64) players.push(el);
            }
        }
        players.sort((a,b)=>Number(a.paused || a.ended)-Number(b.paused || b.ended));
        for (const el of players) {
            const kind = el.tagName === 'AUDIO' ? 'audio' : 'video';
            addMedia(el.currentSrc || el.src,label(el),kind,el);
            for (const source of take(el,'source[src]',16)) addMedia(source.src,label(el),kind,el);
            if (el.poster && visible(el,64)) addPicture(el.poster,label(el),'poster',el.clientWidth,el.clientHeight);
        }
        let budget=260, protectedObject=false;
        function structured(node,depth) {
            if (!node || depth>7 || --budget<0 || typeof node!=='object') return;
            if (Array.isArray(node)) {
                for (const child of node.slice(0,32)) structured(child,depth+1);
                return;
            }
            const types=[].concat(node['@type'] || []).map(x=>String(x).split('/').pop());
            if (node.isAccessibleForFree===false || node.isAccessibleForFree==='false') {
                protectedObject=true;
                return;
            }
            const video=types.includes('VideoObject'), audio=types.includes('AudioObject');
            if (video || audio) {
                addMedia(node.contentUrl,node.name,audio?'audio':'video');
                addMedia(node.embedUrl,node.name,'embedded');
            }
            for (const key of ['@graph','itemListElement','item','mainEntity','video','audio','associatedMedia','encoding'])
                if (node[key]) structured(node[key],depth+1);
        }
        for (const root of roots) {
            for (const tag of take(root,'script[type="application/ld+json"]',10)) {
                const data=tag.textContent;
                if (data && data.length<=120000) {
                    try { structured(JSON.parse(data),0); } catch (_) {}
                }
                if (protectedObject) return denied;
            }
            for (const tag of take(root,'meta[property^="og:video"],meta[property^="og:audio"],meta[name="twitter:player:stream"]',20)) {
                const type = tag.getAttribute('property') || '';
                if (type && !/^og:(?:video|audio)(?::(?:url|secure_url))?$/.test(type)) continue;
                addMedia(tag.content,document.title,type.includes('audio')?'audio':'video');
            }
            for (const scope of take(root,'[itemscope][itemtype]',28)) {
                const type = scope.getAttribute('itemtype');
                if (!/schema\.org\/(?:Video|Audio)Object/i.test(type)) continue;
                const title = scope.querySelector('[itemprop=name]');
                for (const item of take(scope,'[itemprop=contentUrl],[itemprop=embedUrl]',8)) {
                    if (!item.parentElement || item.parentElement.closest('[itemscope]') !== scope) continue;
                    addMedia(item.content || item.href || item.src || item.textContent,
                        title && (title.content || title.textContent) || document.title,
                        item.getAttribute('itemprop')==='embedUrl'?'embedded':(/AudioObject/i.test(type)?'audio':'video'));
                }
            }
            for (const frame of take(root,'iframe[src]',24))
                if (visible(frame,64) && /\/(?:embed|video|player|videos)\//i.test(frame.src))
                    addMedia(frame.src,frame.title || document.title,'embedded');
            for (const imageEl of take(root,'img',350)) {
                if (pictures.length>=60) break;
                const w=imageEl.naturalWidth,h=imageEl.naturalHeight;
                if (!imageEl.complete || Math.min(w,h)<160 || Math.max(w,h)<300 || !visible(imageEl,64)) continue;
                const link=imageEl.closest('a[href]');
                const direct=link && image.test(link.href) && address(link.href);
                addPicture(direct || imageEl.currentSrc || imageEl.src,label(imageEl),direct?'link':'image',w,h);
            }
            for (const el of take(root,'[role=img],figure,[style*="background-image"]',100)) {
                if (pictures.length>=60) break;
                const w=el.clientWidth, h=el.clientHeight;
                if (Math.max(w,h)<300 || !visible(el,160)) continue;
                const style=getComputedStyle(el).backgroundImage || '';
                const match=/^url\(["']?(https:\/\/[^"')]+)["']?\)$/.exec(style);
                if (match) addPicture(match[1],label(el),'background',w,h);
            }
            for (const a of take(root,'a[href]',300)) {
                if (media.length>=32) break;
                if (!visible(a,0)) continue;
                if (file.test(a.href)) addMedia(a.href,a.title||a.textContent,'link');
                else if (/\/(?:watch\?v=|(?:shorts|videos?|reels?|status|post|p|pin|spotlight)\/[^/?#]+)/i.test(a.href))
                    addMedia(a.href,a.title||a.textContent,'embedded');
            }
        }
        if (!pictures.length) {
            const selectors='meta[property="og:image"],meta[property="og:image:secure_url"],meta[name="twitter:image"]';
            for (const tag of take(document,selectors,6)) addPicture(tag.content,document.title,'poster');
        }
        ${readHtmlPlayer}
        return {media,pictures,blocked:false,player:singlePlayer()};
    })();
""".trimIndent()

internal fun parseBrowserSources(raw: String?, page: String): BrowserSources {
    if (raw == null || raw.length > 500_000 || !screenPageAllowed(page)) return BrowserSources()
    val data = runCatching { JSONObject(raw) }.getOrNull() ?: return BrowserSources()
    if (data.optBoolean("blocked")) return BrowserSources(blocked = true)
    if (manualVideoSite(page) != null) return BrowserSources(blocked = true)
    if (xPage(page)) return xBrowserSources(data, page)
    if (data.has("posts")) return playerSources(page, data)
    val clips = pageMediaRows(data.optJSONArray("media").items(), page)
    return BrowserSources(
        media = clips,
        html = VisibleHtml.read(page, clips, data.optJSONObject("player")),
        pictures = pagePictureRows(data.optJSONArray("pictures").items(), page)
    )
}

internal fun WebView.scanPublicPage(page: String, includeSources: Boolean = true, found: (BrowserSources) -> Unit) {
    if (url != page) return found(BrowserSources())
    if (!screenPageAllowed(page)) {
        if (!xLoginEntry(page)) return found(BrowserSources(blocked = true))
        // With history.pushState the platform URL can lag behind the main frame.
        // Read no content until the frame itself reports a permitted new route.
        evaluateJavascript(xAfterLogin) { path ->
            val target = "https://" + browserHost(page) + path.orEmpty().trim('"')
            if (url != page || !isAttachedToWindow || (xPermalink(target) == null &&
                    target != "https://" + browserHost(page) + "/home") || !screenPageAllowed(target)) {
                found(BrowserSources(blocked = true))
                return@evaluateJavascript
            }
            evaluateJavascript(if (includeSources) inspectXPlayers else inspectXBadge) { raw ->
                val result = if (isAttachedToWindow && url == page) parseBrowserSources(raw, target) else null
                found(result?.takeIf { it.renderedPage == target } ?: BrowserSources(blocked = true))
            }
        }
        return
    }
    if (manualVideoSite(page) != null) {
        if (manualVideoPost(page) == null) return found(BrowserSources(blocked = true))
        evaluateJavascript(inspectManualVideo(page)) { state ->
            found(if (isAttachedToWindow && url == page) manualVideoSources(page, state)
                else BrowserSources(blocked = true))
        }
        return
    }
    val query = when {
        driveViewerSite(java.net.URI(page)) -> inspectDriveViewer
        playerSite(page) != null -> if (includeSources) inspectPostMedia else inspectPostBadge
        !xPage(page) -> inspectVisibleSources
        includeSources -> inspectXPlayers
        else -> inspectXBadge
    }
    evaluateJavascript(query) { raw ->
        found(if (isAttachedToWindow && url == page) parseBrowserSources(raw, page) else BrowserSources())
    }
}

internal fun WebView.detectPageMedia(page: String, found: (List<WebMedia>) -> Unit) =
    scanPublicPage(page) { found(it.media) }

internal fun WebView.detectPictures(page: String, found: (List<Clip>) -> Unit) =
    scanPublicPage(page) { found(it.pictures) }
