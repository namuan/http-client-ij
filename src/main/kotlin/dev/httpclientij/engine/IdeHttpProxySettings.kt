package dev.httpclientij.engine

import com.intellij.util.net.ProxyAuthentication
import com.intellij.util.proxy.CommonProxy
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

internal class IdeProxySelector : ProxySelector() {
    override fun select(uri: URI): List<Proxy> = CommonProxy.getInstance().select(uri)

    override fun connectFailed(uri: URI, socketAddress: SocketAddress, exception: IOException) {
        CommonProxy.getInstance().connectFailed(uri, socketAddress, exception)
    }
}

internal fun proxyAuthenticator(credentialsProvider: (String, Int, String) -> PasswordAuthentication?): Authenticator =
    Authenticator { route: Route?, response: Response ->
        if (route?.proxy?.type() != Proxy.Type.HTTP || response.request.header("Proxy-Authorization") != null) {
            null
        } else {
            val challenge = response.challenges().firstOrNull { it.scheme.equals("Basic", true) }
            if (challenge == null) {
                null
            } else {
                val proxyAddress = route.socketAddress
                val credentials = credentialsProvider(proxyAddress.hostString, proxyAddress.port, challenge.realm.orEmpty())
                credentials?.let {
                    response.request.newBuilder()
                        .header("Proxy-Authorization", Credentials.basic(it.userName, String(it.password)))
                        .build()
                }
            }
        }
    }

internal fun ideProxyAuthenticator(): Authenticator = proxyAuthenticator { host, port, realm ->
    ProxyAuthentication.getInstance().getPromptedAuthentication(realm, host, port)?.let {
        PasswordAuthentication(it.userName, it.getPasswordAsString().orEmpty().toCharArray())
    }
}
