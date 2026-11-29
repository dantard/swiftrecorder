package ws.pomelo.whisper;

oneway interface IWhisperCallback {
    void onSuccess(String transcript);
    void onFailure(String message, boolean retryable);
}
