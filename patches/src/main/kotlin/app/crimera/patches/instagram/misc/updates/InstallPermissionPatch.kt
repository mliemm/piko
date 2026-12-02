/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.updates

import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.patch
import org.w3c.dom.Element

/** What installing a downloaded build needs (SiteUpdate in the extension). */
internal const val INSTALL_PACKAGES_PERMISSION = "android.permission.REQUEST_INSTALL_PACKAGES"

/**
 * Declares the permission the update card's own install needs. Android 8 and later refuse a
 * PackageInstaller session to an app that doesn't hold it, and the reader grants it once from the
 * switch the card opens.
 */
internal val installPermissionPatch = patch {
    execute {
        document("AndroidManifest.xml").use { xml ->
            val declared = (0 until xml.getElementsByTagName("uses-permission").length)
                .map { (xml.getElementsByTagName("uses-permission").item(it) as Element).getAttribute("android:name") }
                .toSet()
            if (INSTALL_PACKAGES_PERMISSION !in declared) {
                val manifest = xml.documentElement
                val element = xml.createElement("uses-permission")
                element.setAttribute("android:name", INSTALL_PACKAGES_PERMISSION)
                manifest.insertBefore(element, manifest.firstChild)
            }
        }
    }
}
