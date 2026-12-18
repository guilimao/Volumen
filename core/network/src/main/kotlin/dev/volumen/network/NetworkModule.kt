package dev.volumen.network

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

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
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            require(request.url.isHttps && request.url.host in TRUSTED_HOSTS) {
                "Refusing a network request to ${request.url.host}"
            }
            chain.proceed(request)
        }
        .build()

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
