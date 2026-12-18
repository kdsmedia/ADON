package com.altomedia.adon

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * google-services.json is now the only description of the Firebase project, so these checks guard
 * the file itself: a wrong package or a missing web client would break sign-in at runtime.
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

    private fun oauthClients(): List<JSONObject> {
        val list = client().getJSONArray("oauth_client")
        return (0 until list.length()).map { list.getJSONObject(it) }
    }

    @Test
    fun `the file describes the adon project`() {
        assumeTrue("google-services.json not present", config != null)
        val info = config!!.getJSONObject("project_info")
        assertTrue(info.getString("project_id").isNotBlank())
        assertTrue(info.getString("firebase_url").startsWith("https://"))
    }

    @Test
    fun `the android app is registered with an api key`() {
        assumeTrue("google-services.json not present", config != null)
        val appId = client().getJSONObject("client_info").getString("mobilesdk_app_id")
        assertTrue(appId.startsWith("1:"))
        val key = client().getJSONArray("api_key").getJSONObject(0).getString("current_key")
        assertTrue(key.isNotBlank())
    }

    @Test
    fun `a web client exists for google sign in`() {
        assumeTrue("google-services.json not present", config != null)
        val web = oauthClients().filter { it.getInt("client_type") == 3 }
        assertEquals("web oauth client", 1, web.size)
        assertTrue(web.first().getString("client_id").endsWith(".apps.googleusercontent.com"))
    }
}
