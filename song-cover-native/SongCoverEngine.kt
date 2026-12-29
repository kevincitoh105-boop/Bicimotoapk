package com.voicestudio.phone

/**
 * Experimental offline Seed-VC singing conversion bridge.
 *
 * The source must be an isolated vocal stem, not the complete mixed song.
 * The reference must be a clean recording of the device owner's own voice.
 * The native model is loaded from the local GGUF file and audio stays on-device.
 */
object SongCoverEngine {
    val outputSampleRate: Int get() = nativeOutputSampleRate()

    init {
        System.loadLibrary("audiocpp")
        System.loadLibrary("songvc")
    }

    @JvmStatic
    external fun nativeLoadModel(modelPath: String, threads: Int)

    @JvmStatic
    external fun nativeConvert(
        sourceVocal: FloatArray,
        sourceSampleRate: Int,
        targetVoiceReference: FloatArray,
        referenceSampleRate: Int,
        inferenceSteps: Int,
        autoPitchAdjust: Boolean,
        semitoneShift: Int
    ): FloatArray

    @JvmStatic
    external fun nativeOutputSampleRate(): Int

    @JvmStatic
    external fun nativeReleaseModel()

    fun loadModel(modelPath: String, threads: Int = 2) =
        nativeLoadModel(modelPath, threads)

    fun convert(
        sourceVocal: FloatArray,
        sourceSampleRate: Int,
        targetVoiceReference: FloatArray,
        referenceSampleRate: Int,
        inferenceSteps: Int = 20,
        autoPitchAdjust: Boolean = false,
        semitoneShift: Int = 0
    ): FloatArray = nativeConvert(
        sourceVocal,
        sourceSampleRate,
        targetVoiceReference,
        referenceSampleRate,
        inferenceSteps,
        autoPitchAdjust,
        semitoneShift
    )

    fun release() = nativeReleaseModel()
}
