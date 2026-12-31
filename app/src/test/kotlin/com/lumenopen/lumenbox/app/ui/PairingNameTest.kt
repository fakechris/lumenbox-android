package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.storage.InstallationConnection.Kind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PairingNameTest {
    @Test
    fun `the source stays identifiable without duplicating its type`() {
        assertEquals("Personal Mac (2)", installationLabel("Personal Mac (2)", Kind.PERSONAL_MAC, "Organisation"))
        assertEquals("个人 Mac", installationLabel("个人 Mac", Kind.PERSONAL_MAC, "组织"))
        assertEquals("Studio · Mac", installationLabel("Studio", Kind.PERSONAL_MAC, "Organisation"))
        assertEquals("Studio · 组织", installationLabel("Studio", Kind.ORGANISATION, "组织"))
    }

    @Test
    fun `default and repeated nicknames remain distinct in the switcher`() {
        val names = setOf("Personal Mac", "Personal Mac (2)", "Studio ")
        assertEquals("Personal Mac (3)", availableMacName("Personal Mac", names))
        assertEquals("Studio (2)", availableMacName("Studio", names))
        assertEquals("Travel", availableMacName("Travel", names))
    }
}
