package es.nando.obdinsignia

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/** Celebración cada 50.000 km: mensaje simpático y música de «fase superada» de consola retro. */
object KmCelebration {

    private val messages = listOf(
        "¡Fase superada! Tu Insignia sube de nivel. +1 vida para el motor 🎮",
        "¡Logro desbloqueado: %s km! El FAP aplaude (a su manera) 👏",
        "¡Nuevo récord! %s km y seguimos sumando. Pulsa START para continuar 🕹️",
        "¡Bonus de kilómetros! %s km de carretera conquistada 🏁",
        "Level up: %s km. Tu coche ya podría dar la vuelta al mundo… varias veces 🌍",
        "¡Combo de %s km! Que vengan muchos más, y con el aceite al día 🛢️"
    )

    fun message(km: Long): String {
        val text = String.format(java.util.Locale.forLanguageTag("es-ES"), "%,d", km)
        return messages.random().replace("%s", text)
    }

    /**
     * Arpegio ascendente con onda cuadrada (sonido de 8 bits) y nota final larga,
     * como al pasar de fase en una consola antigua. Se toca en un hilo aparte.
     */
    fun playLevelUp() {
        Thread {
            try {
                val rate = 22050
                // Notas (Hz) y duración (ms): Do-Mi-Sol-Do', Mi-Sol, Do'' largo
                val notes = listOf(
                    523.25 to 90, 659.25 to 90, 783.99 to 90, 1046.5 to 140,
                    0.0 to 40,
                    783.99 to 90, 1046.5 to 90, 1318.5 to 420
                )
                val total = notes.sumOf { it.second } * rate / 1000
                val pcm = ShortArray(total)
                var i = 0
                for ((freq, ms) in notes) {
                    val n = ms * rate / 1000
                    for (k in 0 until n) {
                        if (i >= total) break
                        val v = if (freq == 0.0) 0.0 else {
                            val square = if (sin(2 * PI * freq * k / rate) >= 0) 1.0 else -1.0
                            // Pequeño desvanecimiento al final de cada nota para que no chasquee
                            val env = if (k > n - rate / 200) (n - k).toDouble() / (rate / 200) else 1.0
                            square * env
                        }
                        pcm[i++] = (v * 6000).toInt().toShort()
                    }
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(notes.sumOf { it.second }.toLong() + 200)
                track.release()
            } catch (e: Exception) {
            }
        }.start()
    }
}
