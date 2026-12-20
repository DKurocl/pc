package tls

import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager

/** Existing loopback identities shared by the relay and the PC client tests. */
object TestIdentity {
    private val PASS = "testpass".toCharArray()

    fun keys(name: String): KeyStore =
        KeyStore.getInstance("PKCS12").apply { File(if (File("src/test/resources/tls").isDirectory) "." else "../../relay", "src/test/resources/tls/$name.p12").inputStream().use { load(it, PASS) } }

    fun cert(name: String) = keys(name).getCertificate(name) as X509Certificate
    fun key(name: String) = keys(name).getKey(name, PASS) as PrivateKey
    fun managers(name: String) = KeyManagerFactory.getInstance("SunX509").apply { init(keys(name), PASS) }.keyManagers
    fun context(name: String, trust: TrustManager? = null): SSLContext =
        SSLContext.getInstance("TLSv1.3").apply { init(managers(name), trust?.let { arrayOf(it) }, null) }
}
