package ws.pomelo.whisper;

import ws.pomelo.whisper.IWhisperCallback;

/** Internal to this module: Whisper (client) -> WhisperService (":whisper" process). */
interface IWhisperService {
    /**
     * [model]: a WhisperModel name. [language]: ISO-639-1 code, or null to auto-detect.
     * Returns a job id for cancel().
     */
    long transcribe(String audioUri, String model, String language, IWhisperCallback callback);
    /** Downloads [model] if it isn't on the device yet. Returns a job id for cancel(). */
    long download(String model, IWhisperCallback callback);

    void cancel(long jobId);
}
