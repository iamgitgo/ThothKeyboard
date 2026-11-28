// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals

class AppProfileTest {
    @Test fun whatsappPackagesGetWhatsappProfile() {
        assertEquals(AppProfile.WHATSAPP, AppProfile.forPackage("com.whatsapp"))
        assertEquals(AppProfile.WHATSAPP, AppProfile.forPackage("com.whatsapp.w4b"))
    }

    @Test fun otherAppsMapToTheirOwnProfile() {
        assertEquals(AppProfile.TELEGRAM, AppProfile.forPackage("org.telegram.messenger"))
        assertEquals(AppProfile.BROWSER, AppProfile.forPackage("com.android.chrome"))
        assertEquals(AppProfile.DEFAULT, AppProfile.forPackage("com.example.unknown"))
        assertEquals(AppProfile.DEFAULT, AppProfile.forPackage(null))
    }

    @Test fun whatsappLeadsWithReplyFirst() {
        assertEquals(HermesMode.REPLY, AppProfile.WHATSAPP.modes.first())
    }
}
