package dev.volumen.network

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .dns(TrustedHostDns())
        .addInterceptor { chain ->
            val request = chain.request()
            requireTrustedRequest(request)
            chain.proceed(request)
        }
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            requireTrustedRequest(request)
            chain.proceed(request)
        }
        .build()

    internal fun isTrustedHost(host: String): Boolean = host.lowercase() in TRUSTED_HOSTS

    private fun requireTrustedRequest(request: Request) {
        require(request.url.isHttps && isTrustedHost(request.url.host)) {
            "Refusing a network request to ${request.url.host}"
        }
    }

    private val TRUSTED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "pypi.org",
        "files.pythonhosted.org",
    )

    @Provides
    @Singleton
    fun provideReleaseParser(json: Json): GitHubReleaseParser = GitHubReleaseParser(json)

    @Provides
    @Singleton
    fun provideGalleryDlReleaseParser(json: Json): GalleryDlReleaseParser = GalleryDlReleaseParser(json)
}

/** Rejects untrusted hosts before DNS, TCP, or TLS is attempted, including redirects. */
internal class TrustedHostDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (!NetworkModule.isTrustedHost(hostname)) {
            throw UnknownHostException("Refusing an untrusted host: $hostname")
        }
        return delegate.lookup(hostname)
    }
}
