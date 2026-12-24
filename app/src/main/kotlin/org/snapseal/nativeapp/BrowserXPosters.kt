package org.snapseal.nativeapp

/**
 * In a long-running tab the browser's Resource Timing list can fill up before
 * the next post starts. Keep only whole public X video names on an existing
 * poster element. The WeakMap releases a removed player with its DOM node.
 * No change to the site's performance buffer, request or response handling.
 */
internal val watchXPosters = """
    (function(){
        if (!window.isSecureContext || typeof PerformanceObserver!=='function' ||
            !/^(?:(?:m|mobile|www)\.)?(?:x|twitter)\.com$/i.test(location.hostname)) return;
        const key=Symbol.for('snapseal.xPublicPoster');
        if (window[key]) return;
        let sources=new WeakMap();
        const elements='video[poster*="video_thumb/"],img[src*="video_thumb/"]';
        const blocked='[data-protected=true],[data-private=true],[data-paywall=true],[data-age-gate=true],'+
            '[data-login-required=true],[data-drm=true],[data-download-allowed=false]';
        const restricted='[data-testid=protectedIcon],[data-testid=icon-lock],[data-testid=sensitiveMediaWarning],'+
            '[data-testid=tweetUnavailable],video[controlslist*=nodownload]';
        ${xAccessForm}
        function allowed() {
            if (document.hidden || location.hash || hasVisibleAccessForm()) return false;
            const path=location.pathname;
            if (/^\/i\/(?:web\/)?status(?:es)?\/\d{3,32}(?:\/video(?:\/[1-4])?)?\/?$/.test(path)) return true;
            return !/^\/(?:i|login|logout|settings|messages|notifications|inbox|direct|signup|compose|account|auth|bookmarks|chat|dm)(?:\/|$)/i.test(path) &&
                /^\/(?:[A-Za-z0-9_]{1,32}(?:\/media|\/status(?:es)?\/\d{3,32}(?:\/video(?:\/[1-4])?)?)?)?\/?$/.test(path);
        }
        function poster(node) {
            return node.tagName==='VIDEO'?node.poster:node.currentSrc||node.src;
        }
        function withPosters(visit) {
            const nodes=document.querySelectorAll(elements);
            for (let n=0;n<nodes.length && n<160;n++) {
                const node=nodes[n<80 || nodes.length<=160 ? n : nodes.length-160+n];
                const url=poster(node);
                if (!url || !url.startsWith('https://pbs.twimg.com/') || node.closest(blocked)) continue;
                const article=node.closest('article,[data-testid=tweet],[data-tweet-id],[role=dialog]') || node.parentElement;
                if (!article || article.querySelector(restricted) || node.mediaKeys) continue;
                visit(node,url);
            }
        }
        const observer=new PerformanceObserver(batch=>{
            const urls=[];
            for (const event of batch.getEntries()) {
                const name=event.name;
                if (typeof name!=='string' || name.length>1024 || !name.startsWith('https://video.twimg.com/')) continue;
                const m=/^https:\/\/video\.twimg\.com\/(amplify_video|ext_tw_video)\/(\d{3,32})\/(?:pu\/)?(?:pl\/[\w-]{2,192}\.m3u8|vid\/(?:(?:avc1|av01|hvc1)\/)?(?:\d{2,5}x\d{2,5}\/)?[\w-]{2,192}\.mp4)(?:\?([^#]+))?$/.exec(name);
                if (!m) continue;
                const fields=m[3]?m[3].split('&'):[];
                if (fields.length>4 || fields.some(p=>!/^(?:tag=\d{1,5}|container=(?:fmp4|ts)|v=[A-Za-z0-9_-]{1,48}|(?:format|name)=[A-Za-z0-9_-]{1,24})$/.test(p))) continue;
                urls.push({name,prefix:'https://pbs.twimg.com/'+m[1]+'_thumb/'+m[2]+'/'});
                if (urls.length>=32) break;
            }
            if (!urls.length || !allowed()) return;
            let updated=false;
            withPosters((node,url)=>{
                for (const item of urls) {
                    if (!url.startsWith(item.prefix)) continue;
                    let record=sources.get(node);
                    if (!record || record.url!==url) record={url,items:[]};
                    if (!record.items.includes(item.name)) {
                        record.items.unshift(item.name);
                        record.items.length=Math.min(12,record.items.length);
                        sources.set(node,record);
                        updated=true;
                    }
                }
            });
            if (updated && window.top===window) {
                try {if (window.SnapSealPageChange) window.SnapSealPageChange.postMessage('changed');} catch (_) {}
            }
        });
        try {observer.observe({type:'resource',buffered:true});} catch (_) {return;}
        window[key]=function(url) {
            if (!allowed()) return [];
            const items=[];
            withPosters((node,value)=>{
                if (url!==value) return;
                const record=sources.get(node);
                if (record && record.url===value) items.push(...record.items);
            });
            return items.slice(0,12);
        };
        window.addEventListener('pagehide',()=>{sources=new WeakMap();});
    })()
""".trimIndent()
