package pl.jardol.e2stream

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdaterTest {
    @Test
    fun filtersReleaseChannelAndSortsVersions() {
        val releases = listOf(
            release("e2stream-0.18.29", asset("e2stream-0.18.29.apk", "29")),
            release("e2stream-v0.18.31-beta.1", asset("e2stream-0.18.31-beta.1.apk", "beta"), prerelease = true),
            release("e2stream-0.18.30", asset("e2stream-0.18.30.apk", "30")),
            release("e2stream-0.18.32", asset("e2stream-0.18.32.apk", "draft"), draft = true),
            release("plugin-1.0", asset("plugin-1.0.ipk", "plugin")),
        )

        assertEquals(
            listOf("0.18.30", "0.18.29"),
            Updater.selectReleases(releases, "stable").map { it.version },
        )
        assertEquals(
            listOf("0.18.31-beta.1", "0.18.30", "0.18.29"),
            Updater.selectReleases(releases, "beta").map { it.version },
        )
    }

    @Test
    fun ignoresReleasesWithoutMatchingApk() {
        val release = release("e2stream-0.18.30", asset("other.apk", "other"))

        assertEquals(emptyList<Updater.Info>(), Updater.selectReleases(listOf(release), "stable"))
    }

    @Test
    fun selectsOnlyTheRequestedVariantAndNeverFallsBackToUniversal() {
        val release = release("e2stream-1.0", asset("e2stream-1.0.apk", "legacy"),
            asset("e2stream-1.0-exo.apk", "exo"), asset("e2stream-1.0-vlc32.apk", "32"),
            asset("e2stream-1.0-vlc64.apk", "64"))
        for ((variant, name) in listOf(
            Updater.Variant.UNIVERSAL to "e2stream-1.0.apk",
            Updater.Variant.EXO to "e2stream-1.0-exo.apk",
            Updater.Variant.VLC32 to "e2stream-1.0-vlc32.apk",
            Updater.Variant.VLC64 to "e2stream-1.0-vlc64.apk",
        )) assertEquals(name, Updater.selectReleases(listOf(release), "stable", variant).single().name)
        val legacy = release("e2stream-1.1", asset("e2stream-1.1.apk", "legacy"))
        assertEquals(emptyList<Updater.Info>(), Updater.selectReleases(listOf(legacy), "stable", Updater.Variant.EXO))
    }

    @Test
    fun choosesVlcFromSupportedAbisInAndroidPreferenceOrder() {
        assertEquals(Updater.Variant.VLC64, Updater.Variant.vlcForAbis(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals(Updater.Variant.VLC32, Updater.Variant.vlcForAbis(listOf("armeabi-v7a")))
        assertEquals(null, Updater.Variant.vlcForAbis(listOf("x86_64", "x86")))
    }

    private fun release(
        tag: String,
        vararg assets: Updater.Asset,
        prerelease: Boolean = false,
        draft: Boolean = false,
    ) = Updater.Release(tag, prerelease, draft, assets.toList())

    private fun asset(name: String, suffix: String) =
        Updater.Asset(name, "https://example.test/$suffix.apk")
}
