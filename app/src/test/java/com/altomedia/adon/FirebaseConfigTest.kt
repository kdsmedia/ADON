package com.altomedia.adon

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The build reads its project from [Firebase], not from google-services.json, so the file is only
 * a reference. This test fails the moment the two disagree, which is how a stale copy would
 * otherwise point the next person at the wrong project.
 */
class FirebaseConfigTest {

    private val config: JSONObject? = File("google-services.json")
        .takeIf { it.isFile }
        ?.let { JSONObject(it.readText()) }

    private fun client(): JSONObject {
        val clients = config!!.getJSONArray("client")
        return (0 until clients.length())
            .map { clients.getJSONObject(it) }
            .first {
                it.getJSONObject("client_info")
                    .getJSONObject("android_client_info")
                    .getString("package_name") == "com.altomedia.adon"
            }
    }

    @Test
    fun `project info matches the hardcoded config`() {
        assumeTrue("google-services.json not present", config != null)
        val info = config!!.getJSONObject("project_info")
        assertEquals("project_id", Firebase.PROJECT, info.getString("project_id"))
        assertEquals("project_number", Firebase.SENDER_ID, info.getString("project_number"))
        assertEquals("firebase_url", Firebase.DATABASE_URL, info.getString("firebase_url"))
    }

    @Test
    fun `android client matches the hardcoded config`() {
        assumeTrue("google-services.json not present", config != null)
        val client = client()
        assertEquals(
            "mobilesdk_app_id",
            Firebase.APP_ID,
            client.getJSONObject("client_info").getString("mobilesdk_app_id"),
        )
        assertEquals(
            "api_key",
            Firebase.API_KEY,
            client.getJSONArray("api_key").getJSONObject(0).getString("current_key"),
        )
    }
}
