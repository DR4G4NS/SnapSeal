package org.snapseal.nativeapp

import androidx.test.platform.app.InstrumentationRegistry

/** Both sets contain only literal public page URLs packaged in the test application. */
internal fun publicMediaAsset(): String =
    if (InstrumentationRegistry.getArguments().getString("additional") == "true") "additional_media.json"
    else "public_media.json"
