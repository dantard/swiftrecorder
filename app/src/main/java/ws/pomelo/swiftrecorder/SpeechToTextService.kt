package ws.pomelo.swiftrecorder

import okhttp3.RequestBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Query

interface SpeechToTextService {
    @POST("v1/speech:recognize")
    fun transcribe(
        @Query("key") apiKey: String,
        @Body request: TranscriptionRequest
    ): Call<TranscriptionResponse>
}

data class TranscriptionRequest(
    val config: RecognitionConfig,
    val audio: RecognitionAudio
)

data class RecognitionConfig(
    val encoding: String = "MP3",
    val sampleRateHertz: Int = 44100,
    val languageCode: String = "es-ES"
)

data class RecognitionAudio(
    val content: String // Base64 encoded audio
)

data class TranscriptionResponse(
    val results: List<SpeechRecognitionResult>?
)

data class SpeechRecognitionResult(
    val alternatives: List<SpeechRecognitionAlternative>?
)

data class SpeechRecognitionAlternative(
    val transcript: String?,
    val confidence: Float
)
