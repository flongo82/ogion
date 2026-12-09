package io.github.flongo82.ogion.listening

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.wakeword.Detection
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Development build only: the audio around every call, in files/calls, to understand in the
 * word lab why Ogion triggered, above all when nobody had called it
 * (dev/test-audio.sh calls), and the audio sent to the agents that listen while you speak, to
 * hear what they received. Only the last [MAX_FILES] are kept.
 */
class CallClips(filesDir: File) {
    private val dir = File(filesDir, "calls")
    private val format = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    /** The file for a call just heard: date and time, agent, path and whether it was rejected. */
    fun fileFor(detection: Detection, accepted: Boolean): File {
        val rejected = if (accepted) "" else "-REJECTED"
        return File(dir, "${format.format(LocalDateTime.now())}-${detection.agent}-${detection.path}$rejected.wav")
    }

    /** The file for the audio sent to an agent that listens while you speak. */
    fun fileForAgent(agent: Agent): File = File(dir, "${format.format(LocalDateTime.now())}-$agent-SENT.wav")

    fun save(file: File, pcm: ShortArray) {
        dir.mkdirs()
        Wav.write(file, pcm)
        dir.listFiles { f -> f.name.endsWith(".wav") }
            ?.sortedBy { it.name }
            ?.dropLast(MAX_FILES)
            ?.forEach { it.delete() }
    }

    companion object {
        const val MAX_FILES = 200
        /** How much audio before the end of the name: enough for Vosk to hear it in its context. */
        const val BEFORE_NAME_SAMPLES = SAMPLE_RATE * 4
    }
}
