package org.snapseal.nativeapp

/**
 * X uses a recycled list of articles. A video may point to a MediaSource blob
 * and the only stable identifier is the time link in its own article. No
 * script is injected across navigations. Never read a blob, session or frame.
 *
 * The automatic badge only inspects visible elements. On an explicit action
 * the caller may also match a player's poster to a public master playlist
 * already loaded by that player, through the standard Resource Timing API.
 */
internal val xAfterLogin = """
    (function() {
        if (!window.isSecureContext || location.hash || location.search && location.pathname==='/home') return '';
        return /^\/(?:home|(?:[A-Za-z0-9_]{1,32}|i\/web)\/status(?:es)?\/[0-9]{3,32}(?:\/(?:video(?:\/[1-4])?|photo\/[1-4]))?\/?)$/.test(location.pathname)
            ? location.pathname : '';
    })()
""".trimIndent()

/** A zero-opacity parent can hide a player while preserving its bounds.
 * Keep older WebViews consistent with the visibility check in Chromium. */
internal const val xPainted = """
    function xPainted(node) {
        if (node.checkVisibility) return node.checkVisibility({checkOpacity:true,checkVisibilityCSS:true});
        if (getComputedStyle(node).visibility!=='visible') return false;
        for (let p=node;p;p=p.parentElement)
            if (getComputedStyle(p).opacity==='0') return false;
        return true;
    }
"""

/** A successful sign-in can leave a hidden form in the document. Use
 * the same visibility check for the button and the poster cache. */
internal const val xAccessForm = """
    ${xPainted}
    function hasVisibleAccessForm() {
        const gates=document.querySelectorAll('input[type=password],form[action*=captcha]');
        if (gates.length>6) return true;
        for (const el of gates) {
            if (el.closest('[hidden],[aria-hidden="true"]')) continue;
            const box=el.getBoundingClientRect();
            if (!box.width || !box.height) continue;
            if (xPainted(el)) return true;
        }
        return false;
    }
"""

private val inspectX = """
    (function(includeSources) {
        const media=[], pictures=[], empty={media,pictures,blocked:false};
        const denied={blocked:true,media:[],pictures:[]};
        // view.url can already name a status while Chromium is still
        // displaying its initial, empty document. No post data exists yet.
        if (location.href==='about:blank') return empty;
        if (!window.isSecureContext || location.protocol!=='https:' || location.port ||
            !/^(?:(?:www|mobile|m)\.)?(?:x|twitter)\.com$/i.test(location.hostname)) return denied;
        function list(root, selector, limit) {
            const nodes = root.querySelectorAll(selector), chosen=[];
            for (let i=0; i<nodes.length && i<limit; ++i) chosen.push(nodes[i]);
            return chosen;
        }
        function shown(el, viewport) {
            if (!el || !el.isConnected || el.closest('[hidden],[aria-hidden="true"]')) return false;
            const r=el.getBoundingClientRect();
            if (!r.width || !r.height || (viewport && (r.bottom<=0 || r.top>=innerHeight ||
                r.right<=0 || r.left>=innerWidth))) return false;
            return xPainted(el);
        }
        function link(raw) {
            try {
                const url=new URL(raw,document.baseURI);
                if (url.protocol!=='https:' || url.username || url.password || url.port || url.hash ||
                    !/^(?:(?:www|mobile|m)\.)?(?:x|twitter)\.com$/i.test(url.hostname)) return;
                const m=/^\/(?:[a-z0-9_]{1,32}|i\/web)\/status(?:es)?\/(\d{3,32})(?:\/(video|photo)(?:\/([1-4]))?)?\/?$/i.exec(url.pathname);
                if (!m) return;
                for (const [name,value] of url.searchParams)
                    if (!['s','t','lang','ref_src'].includes(name) ||
                        (name==='s' && !/^\d{1,4}$/.test(value)) || value.length>160) return;
                return {url:url.href,id:m[1],kind:m[2],index:m[3]};
            } catch (_) {}
        }
        if (/^\/(?:i|login|logout|settings|messages|notifications|inbox|direct|signup|compose|account|auth|bookmarks|chat|dm)(?:\/|$)/i.test(location.pathname)
            && !/^\/i\/(?:web\/)?status(?:es)?\//.test(location.pathname)) return denied;
        const current=link(location.href);
        // The Android address can lag behind history.pushState. Only the path of
        // a validated public post is needed. No search text or share code.
        if (current) empty.xPath=location.pathname;
        else if (['/','/home','/explore','/search'].includes(location.pathname)) empty.xPath=location.pathname;
        else if (/^\/[A-Za-z0-9_]{1,32}(?:\/media)?\/?$/.test(location.pathname)) empty.xPath=location.pathname;
        else return denied;
        ${xAccessForm}
        if (document.querySelector('[itemprop="isAccessibleForFree"][content="false" i], [data-paywall="true"],' +
            '[data-login-required="true"], [data-age-gate="true"]') ||
            hasVisibleAccessForm()) return denied;
        if (!current && !/^\/(?:home|search|explore|[A-Za-z0-9_]{1,32}(?:\/media)?)?\/?$/.test(location.pathname)) return empty;
        const articleSelector='article,[data-testid="tweet"],[data-tweet-id]';
        // A quoted card can be mounted before its timestamp. Its media
        // cannot inherit the outer article's identity during that interval.
        function insideQuote(el,article) {
            const quote=el.closest('[data-testid="quoteTweet"]');
            return !!(article && quote && quote!==article && article.contains(quote));
        }
        function belongsTo(el,article) {
            if (!article || el.closest(articleSelector)!==article) return false;
            // A quote can use a role=link container rather than an article.
            // Its timestamp and engagement links identify the quoted post.
            const quote=el.closest('[data-testid="quoteTweet"],[role="link"]:not(a)');
            return !quote || quote===article || !article.contains(quote);
        }
        let expanded;
        function expandedArticle() {
            if (expanded!==undefined) return expanded;
            expanded=null;
            if (!current) return null;
            // The expanded tweet sometimes shows its own date as unlinked
            // text. Require a matching page declaration and a single such
            // article, even when replies or quotations have their own dates.
            const declarations=list(document,'link[rel="canonical"][href],meta[property="og:url"][content]',5);
            if (!declarations.length || declarations.length>4 || declarations.some(el=>{
                const post=link(el.href || el.content);
                return !post || post.id!==current.id || post.kind==='photo' ||
                    post.index && current.index && post.index!==current.index;
            })) return null;
            const stamps=list(document,'main [data-testid="tweet"] time[datetime],'+
                '[role="main"] [data-testid="tweet"] time[datetime]',81);
            if (stamps.length>80) return null;
            let found=null;
            for (const time of stamps) {
                if (time.closest('a[href]') || !shown(time,false)) continue;
                const row=time.closest(articleSelector);
                if (!row || !row.matches('[data-testid="tweet"]') || !belongsTo(time,row)) continue;
                if (found && row!==found) return null;
                found=row;
            }
            expanded=found;
            return found;
        }
        function articleLink(article) {
            if (!article) return;
            const data=article.getAttribute('data-tweet-id');
            if (data && /^\d{3,32}$/.test(data)) return link('/i/web/status/'+data);
            for (const time of list(article,'time',8)) {
                const a=time.closest('a[href]');
                if (a && belongsTo(a,article)) {
                    const post=link(a.href);
                    if (post) return post;
                }
            }
            // The expanded post often has no time link. The same article
            // still owns its media link or a link to its engagement counts.
            let owner;
            for (const a of list(article,'a[href*="/status/"],a[href*="/statuses/"]',36)) {
                if (!belongsTo(a,article)) continue;
                // X also links to the post's replies and engagement summaries.
                // Match only the leading status route, never a URL in a query.
                if (current) {
                    const route=/^\/(?:[a-z0-9_]{1,32}|i\/web)\/status(?:es)?\/(\d{3,32})(?:\/|$)/i.exec(a.pathname);
                    if (route && route[1]===current.id) {
                        const articlePost=link(a.origin+route[0]);
                        if (articlePost) return articlePost;
                    }
                }
                const base=a.href.replace(/\/(?:analytics|likes|retweets|quotes|reposts|retweets\/with_comments)(?:[?#].*)?$/,'');
                const post=link(base) || link(a.origin+a.pathname);
                if (!post) continue;
                if (current && post.id===current.id) return post;
                if (!owner || owner.kind && !post.kind) owner=post;
            }
            return owner || (current && expandedArticle()===article ? current : undefined);
        }
        // Mobile playback can move the surface into a portal, leaving its
        // timestamp beside the video instead of inside the video element.
        function dialogOwner(dialog) {
            const entries=list(dialog,'a[href*="/status/"],a[href*="/statuses/"]',25);
            if (entries.length>24) return false;
            let selected;
            for (const a of entries) {
                if (!shown(a,true) || a.closest('[data-testid="quoteTweet"],[role="link"]:not(a)')) continue;
                const post=link(a.href);
                if (!post || post.kind==='photo') continue;
                if (selected && (selected.id!==post.id || selected.index && post.index &&
                    selected.index!==post.index)) return false;
                if (!selected || post.index) selected=post;
            }
            return selected;
        }
        function cdn(raw,host) {
            if (!raw || raw.length>1024 || !raw.startsWith('https://'+host+'/')) return '';
            try {
                const url=new URL(raw);
                if (url.hash || url.hostname!==host || url.port || url.username || url.password) return '';
                for (const name of url.searchParams.keys())
                    if (!['tag','v','container','format','name'].includes(name)) return '';
                return url.href;
            } catch (_) { return ''; }
        }
        const restriction='[data-protected="true"],[data-private="true"],[data-testid="icon-lock"],'+
            '[data-testid="protectedIcon"],[data-testid="tweetUnavailable"],[data-drm="true"],'+
            '[data-download-allowed="false"],[data-testid="sensitiveMediaWarning"]';
        function restricted(root) {
            return root && (root.matches(restriction) || !!root.querySelector(restriction));
        }
        function playerPoster(v, player, article, chosen) {
            const own=cdn(v && v.poster,'pbs.twimg.com');
            if (own && own.includes('video_thumb/')) return own;
            // The cover can be an image or CSS background on the enclosing player.
            let root=player;
            for (let depth=0;root && depth<7;depth++,root=root.parentElement) {
                if (root.querySelectorAll('video').length>1) break;
                const image=root.querySelector('img[src*="video_thumb/"]');
                const url=image && !insideQuote(image,article) && cdn(image.currentSrc || image.src,'pbs.twimg.com');
                if (url) return url;
                const bg=root.querySelector('[style*="video_thumb/"]');
                const style=(bg && !insideQuote(bg,article) ? bg : root).style.backgroundImage || '';
                const value=/^url\(["']?(https:\/\/pbs\.twimg\.com\/[^"')]+)["']?\)$/.exec(style);
                if (value && value[1].includes('video_thumb/')) return cdn(value[1],'pbs.twimg.com');
                if (root===article || root.tagName==='BODY') break;
            }
            if (current && current.id===chosen.id && !current.index && article &&
                article.querySelectorAll('video').length===1) {
                const tag=document.querySelector('meta[property="og:image"],meta[name="twitter:image"]');
                if (tag && tag.content.includes('video_thumb/')) return cdn(tag.content,'pbs.twimg.com');
            }
            return '';
        }
        let timing;
        function resourcesFor(poster) {
            if (!includeSources || !poster) return [];
            const match=/^https:\/\/pbs\.twimg\.com\/(amplify_video|ext_tw_video)_thumb\/(\d{3,32})\//.exec(poster);
            const gif=/^https:\/\/pbs\.twimg\.com\/tweet_video_thumb\/([A-Za-z0-9_-]{2,128})[.?]/.exec(poster);
            if (!match && !gif) return [];
            const prefix='https://video.twimg.com/'+(match ? match[1]+'/'+match[2]+'/' : 'tweet_video/'+gif[1]+'.mp4');
            const found=[];
            try {
                if (!timing) timing=performance.getEntriesByType('resource').slice(-512);
                for (let i=timing.length-1;i>=0 && found.length<12;--i) {
                    const path=timing[i].name;
                    if (typeof path!=='string' || !path.startsWith(prefix) ||
                        !/\/(?:pl\/[\w-]+\.m3u8|(?:vid\/[^?]+|[\w-]+)\.mp4)(?:\?|$)/i.test(path)) continue;
                    const url=cdn(path,'video.twimg.com');
                    if (url && !found.includes(url)) found.push(url);
                }
            } catch (_) {}
            try {
                const cached=window[Symbol.for('snapseal.xPublicPoster')];
                if (typeof cached==='function' && found.length<12) {
                    const names=cached(poster);
                    if (Array.isArray(names)) for (const name of names.slice(0,12)) {
                        if (typeof name!=='string' || !name.startsWith(prefix)) continue;
                        const url=cdn(name,'video.twimg.com');
                        if (url && !found.includes(url)) found.push(url);
                        if (found.length>=12) break;
                    }
                }
            } catch (_) {}
            return found;
        }
        function replayFor(v,article,chosen) {
            if (!includeSources || !current || !v || !article || chosen.id!==current.id ||
                !Number.isFinite(v.duration) || v.duration<2 ||
                article.querySelectorAll('video').length!==1) return {};
            const links=list(document,'a[href*="/i/broadcasts/"]',24);
            if (links.length===24) return {};
            const ids=new Set();
            let broadcast;
            for (const link of links) {
                if (link.origin!==location.origin) continue;
                const m=/^\/i\/broadcasts\/([a-zA-Z0-9_-]{8,32})\/?$/.exec(link.pathname);
                if (!m) continue;
                ids.add(m[1]);
                if (belongsTo(link,article)) broadcast=m[1];
            }
            if (!broadcast || ids.size!==1) return {};
            const masters=new Set(), variants=new Set();
            try {
                if (!timing) timing=performance.getEntriesByType('resource').slice(-512);
                for (const r of timing) {
                    if (typeof r.name==='string' && r.name.length<=1024 &&
                        /^https:\/\/[a-zA-Z0-9.-]+\.pscp\.tv\/Transcoding\/[A-Za-z0-9._~/-]+\/[\w-]*master[\w-]*\.m3u8\?type=replay$/.test(r.name))
                        masters.add(r.name);
                    if (typeof r.name==='string' && r.name.length<=1024 && variants.size<16 &&
                        /^https:\/\/[a-zA-Z0-9.-]+\.pscp\.tv\/[A-Za-z0-9._~+,:=@/-]+\/[\w-]*playlist[\w-]*\.m3u8\?type=replay$/.test(r.name))
                        variants.add(r.name);
                }
            } catch (_) {}
            return masters.size===1 ? {broadcast,replay:Array.from(masters)[0],renditions:Array.from(variants)} : {};
        }
        // A completed broadcast can keep its poster mounted underneath the
        // video. Match that one DOM node, never all images with the same URL.
        // A still elsewhere in the article must continue to block inference.
        function broadcastCover(v,article) {
            const frame=v && v.parentElement;
            if (!frame || !article || frame===article || !article.contains(frame)) return null;
            const stills=frame.querySelectorAll('img[src*="pbs.twimg.com/media/"]');
            if (stills.length!==1) return null;
            const img=stills[0];
            if (!belongsTo(img,article) || img.closest('a,[role="link"],button,[role="button"],'+
                '[data-testid="tweetPhoto"],[aria-roledescription="carousel"],[data-testid="swipe-to-dismiss"]') ||
                !cdn(img.currentSrc || img.src,'pbs.twimg.com').startsWith('https://pbs.twimg.com/media/')) return null;
            const image=img.getBoundingClientRect(), video=v.getBoundingClientRect();
            if (video.width<32 || video.height<32 || Math.abs(image.left-video.left)>1 ||
                Math.abs(image.top-video.top)>1 || Math.abs(image.width-video.width)>1 ||
                Math.abs(image.height-video.height)>1) return null;
            return img;
        }
        const playerSelector='video,[data-testid="videoPlayer"],[data-testid="videoComponent"]';
        // X sometimes strips /video/1 after navigation. Only an expanded,
        // unnumbered single video can stand for that attachment. Reject any
        // second player, still, carousel or conflicting link, even if hidden.
        function soleVideo(article,surface,cover) {
            if (!includeSources || !current || current.kind || !article ||
                article.querySelector('[data-testid="tweetPhoto"],[data-testid="swipe-to-dismiss"],'+
                    '[aria-roledescription="carousel"]')) return false;
            const stills=list(article,'img[src*="pbs.twimg.com/media/"]',2);
            if (stills.some(img=>img!==cover)) return false;
            const players=list(article,playerSelector,12);
            if (!players.length || players.length===12 ||
                players.some(node=>node!==surface && !node.contains(surface) && !surface.contains(node))) return false;
            if (article.querySelectorAll('video').length>1) return false;
            const links=list(article,'a[href*="/photo/"],a[href*="/video/"]',12);
            if (links.length===12) return false;
            for (const a of links) {
                const ref=link(a.href);
                if (!ref || ref.id!==current.id || ref.kind!=='video' || ref.index && ref.index!=='1') return false;
            }
            return true;
        }
        function candidates() {
            const all=document.querySelectorAll(playerSelector);
            if (all.length<=80) return Array.from(all);
            // Virtualised timelines may retain many older DOM nodes. Give
            // priority to modal, fullscreen and on-screen players, with a
            // bounded fallback for a permalink whose video is off screen.
            const priority=new Set();
            for (const root of [document.fullscreenElement,...list(document,'[role=dialog],[aria-modal=true]',6)]) {
                if (!root || !shown(root,true)) continue;
                if (root.matches(playerSelector)) priority.add(root);
                for (const el of list(root,playerSelector,12)) if (shown(el,true)) priority.add(el);
            }
            for (const y of [.5,.2,.8]) {
                const stack=document.elementsFromPoint(innerWidth/2,innerHeight*y);
                for (const node of stack.slice(0,16)) {
                    const owner=node.closest(playerSelector);
                    if (owner) priority.add(owner);
                    const row=node.closest(articleSelector);
                    if (row) for (const el of list(row,playerSelector,12)) priority.add(el);
                }
            }
            for (let i=0;i<all.length && i<320 && priority.size<64;i++) {
                const node=all[i<160 || all.length<=320 ? i : all.length-320+i];
                if (shown(node,true)) priority.add(node);
            }
            if (current) for (let i=0;i<80 && priority.size<80;i++) priority.add(all[i]);
            return Array.from(priority).slice(0,80);
        }
        const players=candidates();
        const modal=players.find(p=>p.closest('[role="dialog"],[aria-modal=true]') && shown(p,true));
        const claimed=new Set(), covers=new Set(), replayCovers=new Set();
        for (const el of players) {
            if (media.length>=8 || current && current.kind==='photo') break;
            const child=el.tagName==='VIDEO'?el:el.querySelector('video');
            const v=child && shown(child,!current) ? child : null;
            const surface=v || el, article=surface.closest(articleSelector);
            if (insideQuote(surface,article)) continue;
            if (child && !v && (el===child || el.querySelectorAll('video').length!==1 ||
                !el.querySelector('img[src*="video_thumb/"],[style*="video_thumb/"]'))) continue;
            const dialog=surface.closest('[role="dialog"],[aria-modal=true]');
            if (modal && !dialog || claimed.has(surface) || !shown(surface,!current)) continue;
            if (!v && el.querySelector('[data-testid="videoPlayer"],[data-testid="videoComponent"]')) continue;
            claimed.add(surface);
            const anchor=surface.closest('a[href*="/status/"]');
            const scoped=anchor && link(anchor.href);
            const owner=articleLink(article);
            // A detached viewer may wrap only the media in an article,
            // leaving the actual status link in a sibling footer.
            let adjacent;
            if (dialog && !owner && !scoped) {
                if (article && dialog.querySelectorAll(articleSelector).length!==1) continue;
                adjacent=dialogOwner(dialog);
            }
            if (adjacent===false || scoped && owner && scoped.id!==owner.id) continue;
            // A floating recommendation outside the main article has no post
            // identity. Do not assign it to the selected permalink by proximity.
            if (!article && !dialog && !scoped && document.querySelector(articleSelector) &&
                !(document.fullscreenElement && document.fullscreenElement.contains(surface))) continue;
            const target=scoped || owner || adjacent || (!article || dialog ? current : null);
            if (!target || target.kind==='photo' || current && target.id!==current.id) continue;
            if (current && current.index && target.index && current.index!==target.index) continue;
            if (current && current.index && !target.index && !dialog && article &&
                article.querySelectorAll('video').length>1) continue;
            if (restricted(article || dialog || surface) ||
                surface.closest('[data-protected="true"],[data-private="true"],[data-drm="true"],[data-download-allowed="false"]') ||
                child && (child.mediaKeys || /\bnodownload\b/i.test(child.getAttribute('controlslist') || ''))) {
                if (current) return denied;
                continue;
            }
            const chosen=current && current.index ? current : target;
            const quote=surface.closest('[data-testid="quoteTweet"],[role="link"]:not(a)');
            if (article && quote && article.contains(quote) && quote!==article) {
                const time=quote.querySelector('time');
                const inner=time && time.closest('a[href]');
                const nested=inner && link(inner.href);
                if (nested && nested.id!==chosen.id) continue;
            }
            const direct=[], player=surface.closest('[data-testid="videoPlayer"],[data-testid="videoComponent"]')||surface;
            const poster=playerPoster(v,player,article,chosen);
            const still=cdn(v && v.poster,'pbs.twimg.com');
            if (still) covers.add(still.split('?')[0].replace(/\.[a-zA-Z]{3,5}$/,''));
            if (includeSources && v) {
                for (const url of [v.currentSrc,v.src,...list(v,'source[src]',8).map(s=>s.src)]) {
                    const file=cdn(url,'video.twimg.com');
                    if (file && !direct.includes(file)) direct.push(file);
                }
            }
            const caption=includeSources && article && article.querySelector('[data-testid="tweetText"]');
            const heading=includeSources && current && current.id===chosen.id &&
                document.querySelector('meta[property="og:title"]');
            const replay=!poster && !direct.length ? replayFor(v,article,chosen) : {};
            const cover=replay.replay ? broadcastCover(v,article) : null;
            if (cover) replayCovers.add(cover);
            media.push({kind:'x-post',url:chosen.url,sole:!chosen.index && soleVideo(article,surface,cover),
                ...replay,
                width:v?v.videoWidth:0,title:caption?caption.textContent.trim().slice(0,140):
                    (heading?heading.content.trim().slice(0,140):''),
                playing:!!v && !v.paused && !v.ended && v.readyState>=2,height:v?v.videoHeight:0,
                seconds:v && Number.isFinite(v.duration)?Math.floor(v.duration):0,poster,direct,
                resources:resourcesFor(poster)});
        }
        // A post can render an access notice before it mounts any player.
        // Don't start a public lookup for a gated viewer or a login form.
        if (current && !media.length) {
            const notices=list(document,restriction,24);
            if (notices.length===24) return denied;
            for (const notice of notices) {
                const article=notice.closest(articleSelector);
                const owner=articleLink(article);
                if (owner ? owner.id===current.id : shown(notice,true)) return denied;
            }
        }
        if (current && current.kind!=='video') {
            for (const img of list(document,'img[src*="pbs.twimg.com/media/"]',64)) {
                if (replayCovers.has(img) || !shown(img,true) || insideQuote(img,img.closest(articleSelector))) continue;
                const a=img.closest('a[href*="/photo/"]'), photo=a && link(a.href);
                const owner=a ? photo : articleLink(img.closest(articleSelector));
                if (!owner || owner.id!==current.id || current.index && current.index!==owner.index) continue;
                if (restricted(img.closest(articleSelector))) return denied;
                const url=cdn(img.currentSrc || img.src,'pbs.twimg.com');
                // A numbered photo is an explicit attachment even if the
                // broadcaster also used that same image as the video poster.
                if (url && (photo && photo.kind==='photo' && photo.index ||
                    !covers.has(url.split('?')[0].replace(/\.[a-zA-Z]{3,5}$/,''))))
                    pictures.push({url,kind:'image',width:img.naturalWidth,height:img.naturalHeight});
                if (pictures.length===4) break;
            }
        }
        return empty;
    })
""".trimIndent()

internal val inspectXBadge = "$inspectX(false);"
internal val inspectXPlayers = "$inspectX(true);"
