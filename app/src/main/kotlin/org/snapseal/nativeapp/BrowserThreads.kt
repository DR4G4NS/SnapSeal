package org.snapseal.nativeapp

/**
 * Threads can defer construction of every player until a gesture. Inspect the
 * public post declaration locally. Only the yes/no decision is used by the DOM
 * scan. File selection, access checks and the carousel use ThreadMedia on the
 * public permalink. No media URL or script body crosses the WebView boundary.
 */
internal val declaredThreadVideo = """
    (function(code,owner) {
        const refused=data=>{
            if (!data) return false;
            for (const field of Object.keys(data).slice(0,384)) {
                const key=field.toLowerCase().replace(/[_-]/g,'');
                const raw=data[field];
                if (raw==null || typeof raw==='object') continue;
                const value=String(raw).slice(0,40).trim().toLowerCase();
                if (/^(?:isprivate|private|privateaccount|isblocked|isdeleted|isrestricted|hasdrm|isprotected|agerestricted|ispaid|paywall|loginrequired|requireslogin|requiresauthentication|nodownload|downloadrestricted)$/.test(key)
                    && /^(?:1|true|yes|enabled|required)$/.test(value)) return true;
                if (/^(?:ispublic|canview|canplay|allowdownload|downloadallowed|downloadenabled|candownload|isdownloadallowed)$/.test(key)
                    && /^(?:0|false|no|disabled)$/.test(value)) return true;
                if (key==='visibility' && /^(?:private|protected|followers|restricted|friends_only)$/.test(value)) return true;
            }
            return false;
        };
        let budget=16000, found=false, blocked=false;
        function visit(item,depth) {
            if (!item || typeof item!=='object' || --budget<0 || depth>25 || blocked) return;
            if (item.code===code && typeof item.user?.username==='string' &&
                item.user.username.toLowerCase()===owner) {
                if (refused(item) || refused(item.user)) {blocked=true;return;}
                const album=Array.isArray(item.carousel_media) && item.carousel_media.length;
                for (const piece of album?item.carousel_media.slice(0,20):[item]) {
                    if (!piece) continue;
                    if (refused(piece) || refused(piece.user)) {blocked=true;return;}
                    if (piece.media_type!==2 || !Array.isArray(piece.video_versions)) continue;
                    if (piece.video_versions.slice(0,24).some(refused)) {blocked=true;return;}
                    if (piece.video_versions.length>0) found=true;
                }
                return;
            }
            for (const key of Object.keys(item)) {
                if (--budget<0 || blocked) break;
                if (/cookie|credential|password|token|session|authorization/i.test(key)) continue;
                visit(item[key],depth+1);
            }
        }
        let bytes=0, scanned=0;
        for (const node of document.querySelectorAll('script[type="application/json"]')) {
            if (++scanned>160 || budget<=0 || bytes>2000000 || blocked) break;
            const body=node.textContent;
            if (!body || body.length>=640000 || !body.includes(code) || !body.includes('video_versions')) continue;
            bytes+=body.length;
            try {
                const root=JSON.parse(body);
                if (root && Array.isArray(root.require)) visit(root.require,0);
            } catch (_) {}
        }
        return blocked ? -1 : found ? 1 : 0;
    })
""".trimIndent()
