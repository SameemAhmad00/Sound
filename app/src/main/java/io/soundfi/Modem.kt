package io.soundfi

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock

internal object Modem {
    private const val RATE = 48_000
    private const val FRAME_SAMPLES = 1024

    init {
        System.loadLibrary("soundfi")
    }

    private external fun open(): Long
    private external fun close(handle: Long)
    private external fun encode(handle: Long, packet: ByteArray, fastest: Boolean): ShortArray?
    private external fun decode(handle: Long, pcm: ShortArray, samples: Int): ByteArray?
    private external fun receiving(handle: Long): Boolean
    private external fun receivedFastest(handle: Long): Boolean

    @SuppressLint("MissingPermission")
    fun listen(active: () -> Boolean, onPacket: (Wire.Packet, Long, Boolean) -> Boolean) {
        val handle = open()
        try {
            val frame = ShortArray(FRAME_SAMPLES)
            val format = AudioFormat.Builder()
                .setSampleRate(RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val minSize = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minSize, FRAME_SAMPLES * 8))
                .build()
            try {
                record.startRecording()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone unavailable." }
                var marker = 0L
                while (active()) {
                    val samples = record.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                    check(samples > 0) { "Microphone read failed ($samples)." }
                    val decoded = decode(handle, frame, samples)
                    val capturing = receiving(handle)
                    if (capturing && marker == 0L) marker = SystemClock.elapsedRealtime()
                    if (decoded != null) {
                        val packet = Wire.parse(decoded)
                        if (packet != null && onPacket(packet, marker, receivedFastest(handle))) return
                    }
                    if (!capturing) marker = 0L
                }
            } finally {
                record.release()
            }
        } finally {
            close(handle)
        }
    }

    fun send(packets: List<ByteArray>, fastest: Boolean, active: () -> Boolean, onSent: (Int) -> Unit = {}) {
        val handle = open()
        try {
            for (packet in packets) {
                if (!active()) return
                play(checkNotNull(encode(handle, packet, fastest)) { "Waveform encoding failed." }, active)
                if (!active()) return
                onSent(packet.size - Wire.OVERHEAD)
                if (packets.size > 1) SystemClock.sleep(200)
            }
        } finally {
            close(handle)
        }
    }

    private fun play(pcm: ShortArray, active: () -> Boolean) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        try {
            check(track.write(pcm, 0, pcm.size) == pcm.size) { "Speaker write failed." }
            track.play()
            val deadline = SystemClock.elapsedRealtime() + pcm.size * 1000L / RATE + 2000
            while (active() && track.playbackHeadPosition < pcm.size) {
                check(SystemClock.elapsedRealtime() < deadline) { "Speaker playback timed out." }
                SystemClock.sleep(20)
            }
        } finally {
            track.release()
        }
    }
}
