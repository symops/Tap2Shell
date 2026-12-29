package com.symo.tap2shell.transport

import org.junit.Assert.*
import org.junit.Test

class SshConfigTest {
    @Test fun usualFile() {
        val h = SshConfig.parse("""
            # comment
            AddressFamily inet
            Host web web2 *.example.com
              HostName %h.example.com
              User=admin
              Port 2222
              IdentityFile "~/.ssh/my key"
              LocalForward 8080 localhost:80
              LocalForward 127.0.0.1:8081 [::1]:81
              RemoteForward 9000 10.0.0.1:9001
              DynamicForward 1080
            Host inner !web
              ProxyJump bastion,root@[fe80::1]:23
              ForwardAgent yes
              Port 5
            Match host x
              User nobody
            Host bastion
            Host bad
              Port 99999
            Host -x
              HostName -oProxyCommand=x
            Host * !bastion
              User common
              Port 7
        """.trimIndent()).associateBy { it.alias }
        assertEquals(setOf("web", "web2", "inner", "bastion"), h.keys)
        val w = h.getValue("web"); assertEquals(listOf("web.example.com", 2222, "admin", "my key", IpFamily.V4), listOf(w.address, w.port, w.user, w.key, w.family)); assertFalse(w.agent)
        assertEquals(listOf(ForwardSpec(ForwardMode.LOCAL, 8080, "localhost", 80), ForwardSpec(ForwardMode.LOCAL, 8081, "::1", 81), ForwardSpec(ForwardMode.REMOTE, 9001, "10.0.0.1", 9000), ForwardSpec(ForwardMode.SOCKS, 1080)), w.forwards)
        val i = h.getValue("inner"); assertEquals("common", i.user); assertEquals(5, i.port); assertTrue(i.agent); assertEquals(listOf("bastion", "fe80::1"), i.jumps.map { it.host }); assertEquals("root", i.jumps[1].user); assertEquals(23, i.jumps[1].port); assertNull(i.jumps[0].user)
        assertNull(h.getValue("bastion").user); assertEquals(22, h.getValue("bastion").port)
    }
    @Test fun oddFiles() { assertTrue(SshConfig.parse("").isEmpty()); assertTrue(SshConfig.parse("\u0000\u0001\nHost\nHost *\nUser x").isEmpty()); assertEquals("a", SshConfig.parse("\uFEFFhost a\r\n  hostname a\r\n").single().address) }
}
