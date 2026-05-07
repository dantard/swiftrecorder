package ws.pomelo.swiftrecorder

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.InputStream

class TranscriptionManager(private val context: Context) {

    // IMPORTANT: You need to provide your own Google Cloud API Key here
    private val API_KEY = ""

    private val retrofit = Retrofit.Builder()
        .baseUrl("https://speech.googleapis.com/")
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    private val service = retrofit.create(SpeechToTextService::class.java)

    fun transcribe(audioUri: Uri, onResult: (String?) -> Unit) {
        if (API_KEY == "NO") {
            Log.e("Transcription", "API Key not provided")
            onResult(null)
            return
        }

        Thread {
            try {
                val inputStream: InputStream? = context.contentResolver.openInputStream(audioUri)
                val bytes = inputStream?.readBytes()
                inputStream?.close()

                Log.d("Transcription", "File size: ${bytes?.size} bytes")

                if (bytes == null) {
                    onResult(null)
                    return@Thread
                }

                val base64Audio = Base64.encodeToString(bytes, Base64.NO_WRAP)
                
                val request = TranscriptionRequest(
                    config = RecognitionConfig(),
                    audio = RecognitionAudio(content = base64Audio)
                )

                val response = service.transcribe(API_KEY, request).execute()
                if (response.isSuccessful) {
                    Log.d("Transcription", "Full response: ${response.body()}")
                    val results = response.body()?.results
                    Log.d("Transcription", "Results count: ${results?.size}")
                    val transcript = results?.firstOrNull()?.alternatives?.firstOrNull()?.transcript
                    onResult(transcript)
                } else {
                    Log.e("Transcription", "Error: ${response.errorBody()?.string()}")
                    onResult(null)
                }
            } catch (e: Exception) {
                Log.e("Transcription", "Failed to transcreeeeibe$e", e)
                onResult(null)
            }
        }.start()
    }
}
