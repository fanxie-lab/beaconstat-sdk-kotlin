package com.fanxielab.beaconstat

/** SHA-256 hex of `"{packageName}|{installId}"` (lowercase, 64 chars). */
internal fun fingerprint(packageName: String, installId: String): String =
    Signer.sha256Hex("$packageName|$installId".toByteArray(Charsets.UTF_8))
