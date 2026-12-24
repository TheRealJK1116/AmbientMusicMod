package com.kieronquinn.app.ambientmusicmod.providers

import com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path

interface GitHubProvider {

    companion object {
        /**
         * All of AMM's release sources now live under the maintainer's account - the
         * AmbientMusicMod and NowPlaying forks are the canonical repositories, upstream is
         * no longer consulted.
         */
        const val DEFAULT_OWNER = "TheRealJK1116"

        fun getGitHubProvider(
            repository: String,
            owner: String = DEFAULT_OWNER
        ): GitHubProvider = Retrofit.Builder()
            .baseUrl("https://api.github.com/repos/$owner/$repository/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GitHubProvider::class.java)
    }

    @GET("releases")
    fun getReleases(): Call<Array<GitHubRelease>>

    /**
     * Fetches a single release by its tag. Used to reach pinned, non-version releases such as
     * `build-inputs`, which must never be picked up by [getReleases]-based "latest" logic.
     */
    @GET("releases/tags/{tag}")
    fun getRelease(@Path("tag") tag: String): Call<GitHubRelease>

}
