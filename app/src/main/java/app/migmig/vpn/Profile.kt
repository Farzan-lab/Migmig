package app.migmig.vpn

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** [last]: a very slow lifeline, used only while no other route works. */
class Route(val id: String, val name: String, val outbound: JSONObject, val last: Boolean = false)

class AppUpdate(val version: Int, val url: String, val notes: String)

/** Everything the app knows about the servers. New servers or protocols arrive here, without a new APK. */
class Profile private constructor(val json: JSONObject) {
    val rev = json.getInt("rev")
    val routes: List<Route> = json.getJSONArray("routes").let { a ->
        (0 until a.length()).map {
            val r = a.getJSONObject(it)
            Route(r.getString("id"), r.getString("name"), r.getJSONObject("outbound"), r.optBoolean("last"))
        }
    }
    val direct: List<String> = strings(json.optJSONArray("direct"))
    private val update = json.optJSONObject("update")
    val updateUrls: List<String> = strings(update?.optJSONArray("urls")).filter { it.startsWith("https://") }
    val app: AppUpdate? = json.optJSONObject("app")
        ?.let { AppUpdate(it.getInt("version"), it.getString("url"), it.optString("notes")) }
        ?.takeIf { it.url.startsWith("https://") }

    init {
        require(json.getInt("v") == 1) { "version" }
        require(routes.isNotEmpty()) { "routes" }
    }

    /** Verifies the signature first, decrypts second. Returns null if this is not newer than what we have. */
    fun openUpdate(text: String): Profile? {
        val keys = requireNotNull(update) { "no update keys" }
        val box = JSONObject(text)
        val iv = box.getString("iv")
        val data = box.getString("data")
        val b64 = Base64.getDecoder()
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(b64.decode(keys.getString("pub"))))
        val ok = Signature.getInstance("SHA256withECDSA").run {
            initVerify(pub)
            update("migmig-update:$iv.$data".toByteArray())
            verify(b64.decode(box.getString("sig")))
        }
        if (!ok) throw SecurityException("bad signature")
        val plain = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(hex(keys.getString("key")), "AES"), IvParameterSpec(hex(iv)))
            doFinal(b64.decode(data))
        }
        return parse(String(plain)).takeIf { it.rev > rev }
    }

    companion object {
        private const val PREFIX = "migmig1."
        private const val MAX_BYTES = 512 * 1024

        fun parse(json: String) = Profile(JSONObject(json))

        /** Accepts a whole pasted message and finds the code in it. */
        fun fromInvite(text: String): Profile {
            val start = text.indexOf(PREFIX)
            require(start >= 0) { "no code" }
            val body = text.substring(start + PREFIX.length).takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' }
            val raw = GZIPInputStream(ByteArrayInputStream(Base64.getUrlDecoder().decode(body))).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    require(out.size() <= MAX_BYTES) { "too big" }
                }
                out.toByteArray()
            }
            return parse(String(raw))
        }

        private fun strings(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

        private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
