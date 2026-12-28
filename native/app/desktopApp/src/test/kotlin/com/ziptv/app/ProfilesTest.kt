package com.ziptv.app

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfilesTest {
    @Test fun keepsTheOldDataAndRemembersWho() {
        val dir = createTempDirectory().toFile()
        val p = Profiles(dir)
        assertEquals("user", p.prefix()); assertFalse(p.picking) // one person: nobody is asked
        assertTrue(p.add(" Mia ")); assertFalse(p.add("mia")); assertFalse(p.add("  "))
        val mia = p.list[1]
        p.activate(mia.id)
        val again = Profiles(dir)
        assertTrue(again.picking); assertEquals("Mia", again.current.name); assertEquals("user-${mia.id}", again.prefix())

        File(dir, "user-1.json").writeText("{}"); File(dir, "user-${mia.id}-1.json").writeText("{}")
        again.remove(""); again.remove(mia.id) // never the first one, never the one in use
        assertEquals(2, again.list.size)
        again.activate(""); again.remove(mia.id)
        assertEquals(1, again.list.size)
        assertTrue(File(dir, "user-1.json").exists()); assertFalse(File(dir, "user-${mia.id}-1.json").exists())
    }

    @Test fun damagedFileStartsOver() {
        val dir = createTempDirectory().toFile()
        File(dir, "profiles.json").writeText("{\"list\":[]}")
        assertEquals("", Profiles(dir).current.id)
    }
}
