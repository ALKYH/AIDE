package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class RepositoryAddressTest {
    @Test fun supportsHostedRepositoriesAndGitHubShortcuts() {
        assertEquals("https://github.com/example/app",repositoryAddress(" example/app ").toString())
        assertEquals("https://git.example.org/team/app.git",repositoryAddress("git@git.example.org:team/app.git").toString())
        assertEquals(8443,repositoryAddress("https://git.example.org:8443/team/subgroup/app.git").port)
    }
    @Test fun rejectsCredentialsQueriesAndNonNetworkTransports() {
        for(url in listOf("file:///sdcard/app","http://git.example.org/a","https://user:secret@host/repo",
            "https://host/repo?token=abc","https://host/%2e%2e/a","ext::git example")) {
            assertThrows(IllegalArgumentException::class.java){repositoryAddress(url)}
        }
    }
}
