package com.github.redebug.standalone;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SshTunnelTest {
    @Test void rejectsArgumentsThatCouldBeInterpretedAsSshOptionsOrShell() {
        assertThrows(IllegalArgumentException.class, () -> SshTunnel.connect("-oProxyCommand=bad", 22, 63343));
        assertThrows(IllegalArgumentException.class, () -> SshTunnel.connect("host;touch x", 22, 63343));
        assertThrows(IllegalArgumentException.class, () -> SshTunnel.connect("host", 0, 63343));
        assertThrows(IllegalArgumentException.class, () -> SshTunnel.connect("host", 22, 65536));
    }
}
