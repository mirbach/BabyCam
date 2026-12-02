package com.babycam.update

/** Pure decisions about a downloaded APK, kept apart from Android so they can be unit-tested. */
internal object ApkCheck {
    /**
     * A downloaded archive is installed only if it is BabyCam itself ([archivePackage] equals [ownPackage]) and
     * strictly newer than the installed build. Anything unreadable (null) is rejected. Android checks the
     * signature when installing, so a different signer cannot replace the app either.
     */
    fun acceptable(archivePackage: String?, archiveVersionCode: Long?, ownPackage: String, installedVersionCode: Long): Boolean =
        archivePackage != null && archiveVersionCode != null &&
            archivePackage == ownPackage && archiveVersionCode > installedVersionCode
}
