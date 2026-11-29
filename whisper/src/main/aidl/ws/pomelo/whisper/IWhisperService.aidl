package ws.pomelo.whisper;

import ws.pomelo.whisper.IWhisperCallback;

/** Internal to this module: Whisper (client) -> WhisperService (":whisper" process). */
interface IWhisperService {
    /** [language]: ISO-639-1 code, or null to auto-detect. Returns a job id for cancel(). */
    long transcribe(String audioUri, String language, IWhisperCallback callback);
    void cancel(long jobId);
}
