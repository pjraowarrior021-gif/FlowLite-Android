package com.flowlite.app.speech

/**
 * Verified Whisper int8 model catalog (each model strictly < 600 MB).
 * Downloads only the quantized int8 encoder, decoder, and tokens.txt directly from Hugging Face.
 */
data class ModelFileSpec(
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    val role: Role
) {
    enum class Role { ENCODER, DECODER, TOKENS }
}

data class WhisperModelSpec(
    val id: String,
    val displayName: String,
    val description: String,
    val languages: Set<String>,
    val files: List<ModelFileSpec>
) {
    val totalSizeBytes: Long get() = files.sumOf { it.sizeBytes }
    val totalSizeMb: Int get() = (totalSizeBytes / (1024L * 1024L)).toInt()
}

object ModelCatalog {
    const val MODEL_BASE_INT8 = "whisper-base-int8"
    const val MODEL_SMALL_INT8 = "whisper-small-int8"

    private const val TOKENS_SHA256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"

    val MODELS: List<WhisperModelSpec> = listOf(
        WhisperModelSpec(
            id = MODEL_BASE_INT8,
            displayName = "Whisper Base (int8)",
            description = "Fast English default · ~153 MB · Best for quick everyday dictation.",
            languages = setOf("en"),
            files = listOf(
                ModelFileSpec(
                    fileName = "base-encoder.int8.onnx",
                    url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-encoder.int8.onnx",
                    sizeBytes = 29_120_534L,
                    sha256 = "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
                    role = ModelFileSpec.Role.ENCODER
                ),
                ModelFileSpec(
                    fileName = "base-decoder.int8.onnx",
                    url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-decoder.int8.onnx",
                    sizeBytes = 130_672_026L,
                    sha256 = "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
                    role = ModelFileSpec.Role.DECODER
                ),
                ModelFileSpec(
                    fileName = "base-tokens.txt",
                    url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt",
                    sizeBytes = 816_730L,
                    sha256 = TOKENS_SHA256,
                    role = ModelFileSpec.Role.TOKENS
                )
            )
        ),
        WhisperModelSpec(
            id = MODEL_SMALL_INT8,
            displayName = "Whisper Small (int8)",
            description = "Kannada & higher-accuracy English · ~358 MB · Higher CPU time than Base.",
            languages = setOf("en", "kn"),
            files = listOf(
                ModelFileSpec(
                    fileName = "small-encoder.int8.onnx",
                    url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-encoder.int8.onnx",
                    sizeBytes = 112_442_483L,
                    sha256 = "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
                    role = ModelFileSpec.Role.ENCODER
                ),
                ModelFileSpec(
                    fileName = "small-decoder.int8.onnx",
                    url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-decoder.int8.onnx",
                    sizeBytes = 262_226_114L,
                    sha256 = "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
                    role = ModelFileSpec.Role.DECODER
                ),
                ModelFileSpec(
                    fileName = "small-tokens.txt",
                    url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-tokens.txt",
                    sizeBytes = 816_730L,
                    sha256 = TOKENS_SHA256,
                    role = ModelFileSpec.Role.TOKENS
                )
            )
        )
    )

    fun findById(id: String): WhisperModelSpec? = MODELS.find { it.id == id }
}
