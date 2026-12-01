package io.github.jerryskywalker.tmcomp.mobile

import io.github.jerryskywalker.tmcomp.core.HubException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionHelpTest {
    @Test fun onboardingExplainsTheNextActionForCommonConnectionFailures() {
        assertTrue(connectionHelp(HubException(401)).contains("Secret"))
        assertTrue(connectionHelp(HubException(404)).contains("根地址"))
        assertTrue(connectionHelp(SocketTimeoutException()).contains("超时"))
        assertTrue(connectionHelp(SSLException("low-level details")).contains("HTTPS 证书"))
    }
}
