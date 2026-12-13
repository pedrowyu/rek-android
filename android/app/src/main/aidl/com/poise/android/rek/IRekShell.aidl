package com.poise.android.rek;

/**
 * REK capture service that runs through Shizuku with ADB shell permissions (uid 2000), granted
 * explicitly by the user. Audio is returned through read() instead of file descriptors: Beta 10
 * passed descriptors of files in REK's private storage, which SELinux may refuse to the shell.
 * Results are "key=value;key=value" strings.
 */
interface IRekShell {
    /** Shizuku destroy transaction (AIDL variant). */
    void destroy() = 16777114;
    String start(int micSource, int rate, boolean wantMic, boolean wantCall) = 1;
    String stop() = 2;
    String status() = 3;
    void setPaused(boolean paused) = 4;
    void setMicMuted(boolean muted) = 5;
    /** Drains up to maxBytes of 16-bit mono PCM from stream 0 (mic) or 1 (call); empty if none yet. */
    byte[] read(int stream, int maxBytes) = 6;
}
