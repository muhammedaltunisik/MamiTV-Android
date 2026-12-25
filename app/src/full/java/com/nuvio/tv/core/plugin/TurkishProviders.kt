package com.nuvio.tv.core.plugin

import com.nuvio.tv.domain.model.ScraperInfo

/** Only the tested revision is fetched, lazily on a stream request, never on title search. */
internal object TurkishProviders {
    private const val revision = "78316ad7593f7029ec19510ad7b081aa8069af30"
    private const val repository = "nuvio-tr"
    private fun provider(id: String, name: String, version: String, types: List<String>) =
        ScraperInfo(
            id = "$repository:$id", name = name, version = version,
            repositoryId = repository, enabled = true, manifestEnabled = true,
            supportedTypes = types, contentLanguage = listOf("tr"), logo = null,
            description = "BigBull Türkçe yayınları", formats = null,
            filename = "https://raw.githubusercontent.com/F0Rextasy/bigbullapp-cs/$revision/nuvio/providers/$id.js"
        )

    val providers = mapOf(
        provider("filmekseni", "FilmEkseni", "1.0.29", listOf("movie")) to
            "cf8358e10bcb56ec469bcbf9261e774d832b7b4ec414e518928a0e2a755f7d4d",
        provider("setfilmizle", "SetFilmIzle", "1.0.43", listOf("movie")) to
            "bd6664d4c4ec66ff7f0c6c873bad38db269fc7b7a8fe89430872c2bde235b193",
        provider("dizilab", "Dizilab", "1.0.28", listOf("tv")) to
            "2209fd34ae9484dd627f5f21e96b9721bd3e1ac03ad84433d951d5f97147d666",
        provider("dizifilmizle", "DiziFilmIzle", "1.0.28", listOf("tv")) to
            "db0602155d9c22a0c14075695cf87ade67b0cc36557a1752b4ddee4f485df755"
    )
}
