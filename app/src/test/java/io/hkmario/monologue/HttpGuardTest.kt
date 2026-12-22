package io.hkmario.monologue

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class HttpGuardTest {
    @Test fun onlyHttpKtBuildsClients() {
        val offenders = File("src/main/java").walkTopDown().filter { it.isFile && it.extension=="kt" && it.name!="Http.kt" }
            .filter { f -> f.readText().let { "OkHttpClient.Builder()" in it || "OkHttpClient()" in it } }
            .map { it.name }.sorted().toList()
        assertEquals(emptyList<String>(), offenders)
    }
}
