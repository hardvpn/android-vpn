package com.v2ray.ang.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The lists of HardVPN must not be readable in the app. The screens of v2rayNG can show, edit,
 * copy and export every server, so none of them may be declared again without a decision.
 */
class HiddenServersTest {

    @Test
    fun onlyScreensWithoutServerDetailsAreDeclared() {
        val activities = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/AndroidManifest.xml"))
            .getElementsByTagName("activity")
        val declared = (0 until activities.length)
            .map { activities.item(it).attributes.getNamedItem("android:name").nodeValue }
            .toSet()
        assertEquals(
            setOf(
                ".ui.hardvpn.HardVpnActivity",
                ".ui.AboutActivity",
                ".ui.TranslatorsActivity",
                ".ui.shortcut.ScSwitchActivity",
                ".ui.shortcut.ScStartActivity",
                ".ui.shortcut.ScStopActivity",
                // Offers the current server only and names none.
                ".ui.shortcut.TaskerActivity",
            ),
            declared,
        )
    }
}
