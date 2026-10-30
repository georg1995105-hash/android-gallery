package io.personal.gallery.data.inpaint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Облачный ластик: FLUX Erase (Black Forest Labs, api.bfl.ai) — модель, обученная именно удалять объекты по маске
 * (без текстовой подсказки), включая надписи. Единственная сетевая функция приложения: работает только в режиме
 * «Облако» с ключом владельца, отправляет фрагмент фото вокруг маски и саму маску, оплачивается по тарифу BFL.
 *
 * Протокол (docs.bfl.ai): POST /v1/flux-tools/erase-v1 с заголовком x-key и JSON {image, mask} в base64
 * (белое в маске — удалить) → {id, polling_url}; опрос polling_url до status = Ready → result.sample — ссылка
 * на результат (действует ограниченное время, скачивается сразу).
 */
/** Удаление по маске во внешнем сервисе (облако); подставляется в проверках. */
interface RemoteEraser {
    /** [image] и [mask] (белое — удалить) одного размера. Возвращает изображение-результат. Не из главного потока. */
    fun erase(image: Bitmap, mask: Bitmap, isCancelled: () -> Boolean): Bitmap
}

class CloudEraser(private val apiKey: String) : RemoteEraser {
    companion object {
        const val ENDPOINT = "https://api.bfl.ai/v1/flux-tools/erase-v1"
        private const val TIMEOUT_MS = 180_000L
        private const val POLL_MS = 1_000L
    }

    override fun erase(image: Bitmap, mask: Bitmap, isCancelled: () -> Boolean): Bitmap {
        require(image.width == mask.width && image.height == mask.height)
        val body = JSONObject()
            .put("image", base64(image, Bitmap.CompressFormat.JPEG, 95))
            .put("mask", base64(mask, Bitmap.CompressFormat.PNG, 100))
            .put("output_format", "png")
        val created = request(ENDPOINT, body.toString())
        val polling = created.optString("polling_url").ifEmpty {
            created.optString("id").takeIf { it.isNotEmpty() }?.let { "https://api.bfl.ai/v1/get_result?id=$it" }
        } ?: throw InpaintException("Облако не вернуло номер задачи")
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (true) {
            if (isCancelled()) throw InpaintException("Отменено")
            if (System.currentTimeMillis() > deadline) throw InpaintException("Облако не ответило за 3 минуты")
            Thread.sleep(POLL_MS)
            if (isCancelled()) throw InpaintException("Отменено")
            val state = request(polling, null)
            when (val status = state.optString("status")) {
                "Ready" -> {
                    val sample = state.optJSONObject("result")?.optString("sample").orEmpty()
                    if (sample.isEmpty()) throw InpaintException("Облако не вернуло результат")
                    return download(sample)
                }
                "Pending", "Queued", "Processing", "" -> Unit
                "Request Moderated", "Content Moderated" -> throw InpaintException("Облако отклонило фото модерацией")
                else -> throw InpaintException("Облако: $status")
            }
        }
    }

    private fun base64(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): String {
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(format, quality, out)) throw InpaintException("Не удалось подготовить фрагмент")
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 60_000
        setRequestProperty("accept", "application/json")
        setRequestProperty("x-key", apiKey)
    }

    private fun request(url: String, json: String?): JSONObject {
        val c = open(url)
        try {
            if (json != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(json.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) throw InpaintException(describe(code, text))
            return runCatching { JSONObject(text) }.getOrElse { throw InpaintException("Облако вернуло непонятный ответ") }
        } catch (e: IOException) {
            throw InpaintException("Нет связи с облаком (api.bfl.ai): ${e.message ?: e.javaClass.simpleName}. Проверьте интернет или VPN")
        } finally {
            c.disconnect()
        }
    }

    private fun download(url: String): Bitmap {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        try {
            if (c.responseCode !in 200..299) throw InpaintException("Не удалось скачать результат: HTTP ${c.responseCode}")
            val bytes = c.inputStream.use { it.readBytes() }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inMutable = true })
                ?: throw InpaintException("Облако вернуло повреждённое изображение")
        } catch (e: IOException) {
            throw InpaintException("Нет связи с облаком при скачивании результата. Проверьте интернет или VPN")
        } finally {
            c.disconnect()
        }
    }

    private fun describe(code: Int, text: String): String = when (code) {
        401, 403 -> "Облако отклонило ключ API (HTTP $code). Проверьте ключ BFL"
        402 -> "На счёте BFL закончились кредиты (HTTP 402)"
        429 -> "Облако занято или превышен лимит запросов (HTTP 429). Повторите позже"
        else -> "Ошибка облака HTTP $code: ${text.take(160)}"
    }
}

/**
 * Ключ BFL владельца: зашифрован ключом Android Keystore (AES-GCM), хранится в личных настройках приложения
 * (резервное копирование выключено). В журнал и на экран целиком не выводится.
 */
object CloudKeyStore {
    private const val PREFS = "cloud_eraser"
    private const val ALIAS = "cloud_eraser_key"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    fun load(context: Context): String? = runCatching {
        val p = prefs(context)
        val data = p.getString("key", null) ?: return null
        val iv = p.getString("iv", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)).decodeToString()
    }.getOrNull()

    fun save(context: Context, key: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret())
        val data = cipher.doFinal(key.trim().toByteArray())
        prefs(context).edit()
            .putString("key", Base64.encodeToString(data, Base64.NO_WRAP))
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove("key").remove("iv").putBoolean("enabled", false).apply()
    }

    fun hasKey(context: Context): Boolean = prefs(context).contains("key")

    /** Выбран ли режим «Облако» (запоминается между запусками). */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean("enabled", false) && hasKey(context)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
    }
}
