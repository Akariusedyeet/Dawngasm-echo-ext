plugins {
    id("dev.brahmkshatriya.echo.wasm") version "1.0.0"
}

echoExtensionRepo {
    packageId = "dev.brahmkshatriya.echo.extension.dawngasm"
    version = "1.0.0"
    versionCode = 1
    minEchoVersion = "0.1.0"
    author("Akariusedyeet", "https://github.com/Akariusedyeet")
    repoUrl = "https://github.com/Akariusedyeet/Dawngasm-echo-ext"
    license = "GPL-3.0"

    extension("dawngasm") {
        name = "Dawngasm"
        description = "Browse and play audio posts from the Dawngasm index (soundgasm, audiochan, whyp)."
        tags("audio", "reddit", "nsfw", "soundgasm", "audiochan", "whyp")
        adultContent("yes")

        permissions {
            http(
                "dawngasm.dawnusedyeet.workers.dev",
                "soundgasm.net",
                "www.soundgasm.net",
                "media.soundgasm.net",
                "whyp.it",
                "www.whyp.it",
                "cdn.whyp.it",
                "audiochan.com",
                "www.audiochan.com",
                "api.audiochan.com",
                "stream.audiochan.com",
            )
            webView("audiochan.com", "*.audiochan.com")
            storage()
        }

        links {
            https("www.reddit.com", "reddit.com")
        }
    }
}
