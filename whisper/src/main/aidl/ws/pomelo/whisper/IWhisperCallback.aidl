package ws.pomelo.whisper;

oneway interface IWhisperCallback {
    /** Model download progress, 0-100 (only while a model is being downloaded). */
    void onProgress(int percent);
    void onSuccess(String transcript);
    void onFailure(String message, boolean retryable);
}
