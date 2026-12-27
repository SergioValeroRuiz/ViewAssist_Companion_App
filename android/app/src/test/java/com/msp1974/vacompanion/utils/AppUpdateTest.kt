package com.msp1974.vacompanion.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdateTest {
    private val sha = "0123456789abcdef".repeat(4)

    @Test
    fun readsTheOrder() {
        assertEquals(
            AppUpdate.Order(100091, sha, "http://192.168.1.2:8123/app/vaca-0.14.2-casita-100091.apk"),
            AppUpdate.parse("vaca-update:100091|$sha|http://192.168.1.2:8123/app/vaca-0.14.2-casita-100091.apk")
        )
    }

    @Test
    fun refusesAnythingElse() {
        listOf(
            "vaca-update:", "vaca-update:abc|$sha|http://a/b", "vaca-update:1|${sha.dropLast(1)}|http://a/b",
            "vaca-update:1|$sha|file:///sdcard/a.apk", "vaca-update:1|$sha|http://a/b c", "vaca-capture:missed",
        ).forEach { assertNull(it, AppUpdate.parse(it)) }
    }
}
