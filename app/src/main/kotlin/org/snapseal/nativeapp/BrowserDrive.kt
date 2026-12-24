package org.snapseal.nativeapp

import java.net.URI

private val driveViewerOrigins = setOf("drive.google.com", "docs.google.com")

/** The Drive WebView only contributes a typed viewer URL. No page title,
 * captions, thumbnails, object URLs, form fields or account data. */
internal fun driveViewerSite(uri: URI): Boolean =
    uri.host?.lowercase() in driveViewerOrigins && uri.rawPath.orEmpty().startsWith("/file/d/")

internal fun driveViewerArticle(url: String, uri: URI): BrowserPublication? {
    if (!driveViewerSite(uri) || uri.rawFragment != null ||
        uri.rawQuery !in setOf(null, "usp=sharing", "usp=share_link", "usp=drive_link")) return null
    val target = NativeDrive.address(url)?.takeUnless { it.binary } ?: return null
    return BrowserPublication(uri.host.lowercase(), target.id, target.url.substringBefore('?'))
}

// A separate read for an individually opened file. A listing, private sharing
// key or interstitial never becomes a candidate. The normal Kotlin reader
// must still verify the same file anonymously when the user asks for it.
internal val inspectDriveViewer = """
    (function(){
        const stop={blocked:true};
        if (!window.isSecureContext || window.top!==window || location.protocol!=='https:' ||
            location.port || location.hash || !['drive.google.com','docs.google.com'].includes(location.hostname) ||
            !/^(?:\?usp=(?:sharing|share_link|drive_link))?$/.test(location.search)) return stop;
        const match=/^\/file\/d\/([\w-]{12,140})(?:\/view|\/preview)?\/?$/.exec(location.pathname);
        if (!match || document.querySelector('form#download-form,form input[name=confirm],#uc-download-link,'+
            '.uc-warning-caption,form[action*="accounts.google.com"],form[action*=captcha],input[type=password],'+
            '[data-download-disabled=true],[itemprop=isAccessibleForFree][content=false i],[controlslist*=nodownload i],'+
            '[data-drm],[data-protected=true],[data-private=true],[data-download-allowed=false],'+
            '[data-login-required=true],[data-paywall=true],[data-age-gate=true]')) return stop;
        const own=location.origin+location.pathname;
        const labels=document.querySelectorAll('link[rel=canonical][href],meta[property="og:url"]');
        if (labels.length>4) return stop;
        for (const name of labels) {
            try {
                const ref=new URL(name.href||name.content,own);
                if (ref.origin!==location.origin || ref.username || ref.password || ref.hash ||
                    !/^(?:\?usp=(?:sharing|share_link|drive_link))?$/.test(ref.search) ||
                    /^\/file\/d\/([\w-]{12,140})(?:\/view|\/preview)?\/?$/.exec(ref.pathname)?.[1]!==match[1])
                    return stop;
            } catch (_) {return stop;}
        }
        const items=document.querySelectorAll('video,audio');
        let offered=false;
        if (items.length>8) return stop;
        for (const tag of items) {
            if (tag.mediaKeys) return stop;
            if (tag.closest('aside,nav,[hidden],[aria-hidden=true],[data-ad=true]')) continue;
            const r=tag.getBoundingClientRect();
            if (r.height>=20 && r.width>=24 && r.bottom>0 && r.top<innerHeight &&
                r.right>0 && r.left<innerWidth && (!tag.checkVisibility ||
                tag.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}))) offered=true;
        }
        return {playerPage:own,posts:offered ? [{url:own}] : []};
    })()
""".trimIndent()
