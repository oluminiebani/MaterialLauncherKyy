package com.kyy.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class RootManagerTest {
    @Test
    fun detectsKnownRootManagers() {
        assertEquals("KernelSU", RootManager.managerLabel(listOf("me.weishu.kernelsu")))
        assertEquals("KernelSU Next", RootManager.managerLabel(listOf("com.rifsxd.ksunext")))
        assertEquals("Magisk", RootManager.managerLabel(listOf("com.topjohnwu.magisk")))
        assertEquals("APatch", RootManager.managerLabel(listOf("me.bmax.apatch")))
    }

    @Test
    fun ignoresUnknownPackages() {
        assertEquals("", RootManager.managerLabel(listOf("com.example.app", "org.other")))
    }

    @Test
    fun firstKnownManagerWins() {
        assertEquals("Magisk", RootManager.managerLabel(listOf("com.example", "com.topjohnwu.magisk", "me.weishu.kernelsu")))
    }
}
