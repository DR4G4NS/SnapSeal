package org.snapseal.nativeapp

import android.os.SystemClock
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

private val observedOrigins = listOf("x.com", "twitter.com").flatMap { host ->
    listOf("", "www.", "mobile.", "m.").map { "https://$it$host" }
}.toSet() + playerOrigins + manualVideoOrigins

/** A notification requests a debounced DOM check. It cannot provide the URL,
 * issue a transfer, read private state, or select a format. Do not expose this
 * object to origins outside the selected first-party web apps. */
internal fun BrowserWindow.installMediaSignals(view: WebView) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
    var due = 0L
    var dueInSheet = 0L
    WebViewCompat.addWebMessageListener(view, "SnapSealPageChange", observedOrigins) { owner, _, origin, main, _ ->
        if (!main || owner !== web || origin.toString().trimEnd('/') !in observedOrigins)
            return@addWebMessageListener
        val now = SystemClock.elapsedRealtime()
        if (!isCurrent()) {
            // The format sheet covers this browser while an early tap waits
            // for the same visible player. No subscribers means no scan.
            if (now >= dueInSheet && xPage(owner.url)) {
                dueInSheet = now + 80L
                xPlayerSignal.changed()
            }
            return@addWebMessageListener
        }
        if (now < due) return@addWebMessageListener
        due = now + 220L
        contentUpdated(owner)
    }
}

/** No network calls, identifiers or page data in notifications. One observer
 * per document, even after restoring a tab from the back/forward cache. */
internal fun watchPlayerChanges(page: String) = "$mediaObserver(${manualVideoSite(page) != null});"

private val mediaObserver = """
    (function(manual) {
        ${watchXPosters};
        const port=window.SnapSealPageChange;
        if (!port || typeof port.postMessage!=='function' || window.top!==window) return;
        const mark=Symbol.for('snapseal.publicMediaWatch');
        if (window[mark]) return;
        window[mark]=true;
        let timer=0, last=location.pathname+location.search;
        function notify() {
            if (timer || document.hidden) return;
            timer=setTimeout(function(){
                timer=0;
                if (!document.hidden) {
                    refreshLayout();
                    try {port.postMessage('changed');} catch (_) {}
                }
            },240);
        }
        if (window.navigation) window.navigation.addEventListener('navigatesuccess',notify);
        window.addEventListener('popstate',notify);
        window.addEventListener('pageshow',notify);
        document.addEventListener('visibilitychange',notify);
        let scrollTimer=0;
        document.addEventListener('scroll',function() {
            if (document.hidden || manual) return;
            clearTimeout(scrollTimer);
            scrollTimer=setTimeout(notify,150);
        },{capture:true,passive:true});
        for (const event of ['play','loadedmetadata','emptied','fullscreenchange'])
            document.addEventListener(event,notify,true);
        // A single-page sign-in can remove a form long after the post and
        // player are ready. Only the presence of a gate matters, never its value.
        const watched=(manual?'script:not([src]),[data-age-verification-required],[data-age-verification],'+
            '[id*="age-verification" i],[id*="agegate" i],iframe,a[data-bitrate],.download_btn,[data-server],':'')+
            'video,audio,meta[property="og:video"],meta[property="og:audio"],link[rel=canonical],'+
            'iframe[src*="dailymotion.com"],[data-testid="videoPlayer"],[data-testid="videoComponent"],'+
            'input[type=password],form[action*=captcha],[data-paywall],[data-login-required],[data-age-gate],'+
            '[data-testid=protectedIcon],[data-testid=icon-lock],[data-testid=sensitiveMediaWarning]';
        const x=/^(?:(?:m|mobile|www)\.)?(?:x|twitter)\.com$/i.test(location.hostname);
        // CSS can reveal a mounted player or dismiss a sign-in overlay
        // without adding/removing a node or changing the URL. Watch layout
        // transitions, not every style animation in a scrolling timeline.
        const surfaces='video,[data-testid="videoPlayer"],[data-testid="videoComponent"],'+
            'input[type=password],form[action*=captcha]';
        let refreshLayout=()=>{};
        if (x && typeof IntersectionObserver==='function') {
            const watchedNodes=new Set();
            // IntersectionObserver tracks geometry. Opacity and visibility
            // can hide a mounted player without changing that geometry.
            // Observe only ancestors of intersecting players and emit a
            // signal only on a real change, never on each progress tick.
            const inFrame=new Set(), appearance=new Map(), parents=new Set();
            let paintFrame=0;
            ${xPainted}
            function checkPaint() {
                if (paintFrame || timer || document.hidden) return;
                paintFrame=requestAnimationFrame(()=>{
                    paintFrame=0;
                    for (const [el,visible] of appearance) {
                        if (!el.isConnected || xPainted(el)!==visible) { notify(); break; }
                    }
                });
            }
            const styles=new MutationObserver(checkPaint);
            for (const event of ['transitionend','transitioncancel','animationend'])
                document.addEventListener(event,e=>{
                    if (parents.has(e.target) && (!e.propertyName ||
                        e.propertyName==='opacity' || e.propertyName==='visibility')) checkPaint();
                },true);
            const intersections=new IntersectionObserver(changes=>{
                for (const entry of changes) {
                    const el=entry.target;
                    if (entry.isIntersecting && el.isConnected && watchedNodes.has(el)) inFrame.add(el);
                    else inFrame.delete(el);
                }
                if (changes.some(entry=>entry.target.isConnected)) notify();
            });
            const gates=new MutationObserver(notify);
            refreshLayout=()=>{
                gates.disconnect();
                const nodes=document.querySelectorAll(surfaces);
                const active=new Set();
                const half=160, max=2*half;
                for (let i=0;i<nodes.length && i<max;i++)
                    active.add(nodes[i<half || nodes.length<=max ? i : nodes.length-max+i]);
                for (const node of watchedNodes) if (!active.has(node)) {
                    intersections.unobserve(node);
                    watchedNodes.delete(node);
                    inFrame.delete(node);
                }
                for (const node of active) {
                    if (!watchedNodes.has(node)) {
                        intersections.observe(node);
                        watchedNodes.add(node);
                    }
                    if (!node.matches('input[type=password],form[action*=captcha]')) continue;
                    for (let parent=node;parent;parent=parent.parentElement)
                        gates.observe(parent,{attributes:true,attributeFilter:['class','style']});
                }
                styles.disconnect();
                appearance.clear();
                parents.clear();
                for (const node of inFrame) {
                    if (appearance.size>=32) break;
                    if (!node.isConnected || !active.has(node)) continue;
                    appearance.set(node,xPainted(node));
                    for (let p=node;p && !parents.has(p) && parents.size<384;p=p.parentElement) {
                        parents.add(p);
                        styles.observe(p,{attributes:true,attributeFilter:['class','style']});
                    }
                }
            };
            refreshLayout();
        }
        const identity='time,a[href*="/status/"],a[href*="/statuses/"],img[src*="video_thumb/"],meta[property="og:url"]';
        function relevant(node) {
            if (node.nodeType!==1) return false;
            const filter=x?watched+','+identity:watched;
            return node.matches(filter) || node.querySelector(filter);
        }
        const observer=new MutationObserver(function(changes){
            if (last!==location.pathname+location.search) {
                last=location.pathname+location.search;
                notify();
                return;
            }
            if (timer || document.hidden) return;
            for (let n=0;n<changes.length && n<24;n++) {
                const change=changes[n];
                if (change.type==='attributes') {
                    const a=change.attributeName;
                    if (a==='href' && !(manual && change.target.matches('link[rel=canonical]')) &&
                        (!x || !change.target.matches('link[rel=canonical]') &&
                        !change.target.closest('article,[role=dialog],[aria-modal=true],[data-testid=tweet]'))) continue;
                    if (a==='content' && !change.target.matches('meta[property="og:url"]')) continue;
                    if (a==='hidden' || a==='aria-hidden') {
                        if (!relevant(change.target)) continue;
                    } else if (a==='src' && !['VIDEO','AUDIO','IFRAME'].includes(change.target.tagName) &&
                        !(x && change.target.matches('img[src*="video_thumb/"]'))) continue;
                    notify();
                    return;
                }
                for (const nodes of [change.addedNodes,change.removedNodes]) {
                    for (let j=0;j<nodes.length && j<8;j++) {
                        const node=nodes[j];
                        if (relevant(node)) {
                            notify();
                            return;
                        }
                    }
                }
            }
        });
        observer.observe(document,{childList:true,subtree:true,attributes:true,
            attributeFilter:['src','poster','controlslist','data-protected','data-private','data-drm','data-download-allowed',
                'hidden','aria-hidden','data-login-required','data-paywall','data-age-gate',
                ...(x ? ['href','data-tweet-id','datetime','content'] : []),
                ...(manual ? ['href','content','data-age-verification-required','data-age-verification',
                    'data-download-disabled','data-no-download','data-paywall','data-locked'] : [])]});
    })
""".trimIndent()
