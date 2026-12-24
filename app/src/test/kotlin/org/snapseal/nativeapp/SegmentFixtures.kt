package org.snapseal.nativeapp

/** Same local manifest and fMP4 fragments on the JVM and in the test APK.
 * Android stores AssetManager files under assets/ in the APK. */
internal fun segmentFixture(file: String): ByteArray {
    require(file.isNotEmpty() && '/' !in file && '\\' !in file && ".." !in file)
    val loader = NativeDashTransferTest::class.java
    val input = loader.getResourceAsStream("/segments/$file")
        ?: loader.getResourceAsStream("/assets/segments/$file")
        ?: error("Missing test segment $file")
    return input.use { it.readBytes() }
}
