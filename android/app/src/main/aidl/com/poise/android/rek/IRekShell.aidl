package com.poise.android.rek;

/**
 * REK capture service that runs through Shizuku with ADB shell permissions (uid 2000), granted
 * explicitly by the user. Results are "key=value;key=value" strings to keep the contract simple.
 */
interface IRekShell {
    /** Shizuku destroy transaction (AIDL variant). */
    void destroy() = 16777114;
    /** Starts mic and/or call+media capture into the given files (already holding a 44-byte WAV placeholder). */
    String start(in ParcelFileDescriptor mic, in ParcelFileDescriptor call, int micSource, int rate) = 1;
    String stop() = 2;
    String status() = 3;
    void setPaused(boolean paused) = 4;
    void setMicMuted(boolean muted) = 5;
}
