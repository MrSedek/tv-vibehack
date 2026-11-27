package com.gathin.tvcompanion.bridge

/**
 * The tvbridge:// links the phone opens on the TV through the Remote service; the bridge's
 * TrampolineLink reads them:
 * ```
 *   tvbridge://pair?n=<nonce>      confirms this phone's pairing
 *   tvbridge://open?k=<shelf key>  reopens a shelf item
 *   tvbridge://open?app=<package>  launches an app
 * ```
 */
object Links {

    private const val HEX = "0123456789ABCDEF"

    fun pair(nonce: String): String = "tvbridge://pair?n=" + percentEncode(nonce)

    fun openKey(key: String): String = "tvbridge://open?k=" + percentEncode(key)

    fun openApp(pkg: String): String = "tvbridge://open?app=" + percentEncode(pkg)

    /**
     * UTF-8 bytes, everything but A-Z a-z 0-9 - . _ ~ as %XX. The bridge decodes with URLDecoder,
     * which turns a raw "+" into a space, so "+" is encoded too; URLEncoder would write a space as
     * "+" and android.net.Uri is a stub in local tests, hence our own.
     */
    fun percentEncode(s: String): String {
        val out = StringBuilder()
        for (byte in s.toByteArray(Charsets.UTF_8)) {
            val b = byte.toInt() and 0xFF
            val c = b.toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~') {
                out.append(c)
            } else {
                out.append('%').append(HEX[b shr 4]).append(HEX[b and 0xF])
            }
        }
        return out.toString()
    }

    /** The app a shelf key belongs to: keys are "<package>|id:…", "<package>|t:…" or "<package>|app". */
    fun packageOf(key: String): String = key.substringBefore('|')
}
