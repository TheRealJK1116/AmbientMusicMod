package com.kieronquinn.app.ambientmusicmod;

import android.os.ParcelFileDescriptor;

import com.kieronquinn.app.ambientmusicmod.IRecognitionCallback;
import com.kieronquinn.app.ambientmusicmod.IMicrophoneDisabledStateCallback;

interface IShellProxy {

    boolean ping() = 1;
    boolean isCompatible() = 2;
    boolean isRoot() = 3;

    //AudioRecord proxy
    void AudioRecord_create(in AudioAttributes attributes, in AudioFormat audioFormat, int sessionId, int bufferSizeInBytes) = 4;
    void AudioRecord_startRecording() = 5;
    void AudioRecord_release() = 6;
    int AudioRecord_read(out byte[] audioData, int offsetInShorts, int sizeInShorts) = 7;
    AudioFormat AudioRecord_getFormat() = 8;
    int AudioRecord_getBufferSizeInFrames() = 9;
    int AudioRecord_getSampleRate() = 10;

    //MusicRecognitionManager proxy (only used externally)
    void MusicRecognitionManager_beginStreamingSearch(in RecognitionRequest request, in IRecognitionCallback callback) = 11;

    //Sensor Privacy checks for AMM UI & to know when to not recognise
    boolean isMicrophoneDisabled() = 12;
    String addMicrophoneDisabledListener(in IMicrophoneDisabledStateCallback callback) = 13;
    void removeMicrophoneDisabledListener(String id) = 14;

    //Get SystemUI package name without requiring QUERY_ALL_PACKAGES
    String getSystemUIPackageName() = 15;

    //UNUSED: 16 was grantAccessibilityPermission, functionality moved to onCreate

    //Dismiss Keyguard without an Activity
    oneway void dismissKeyguard(in IBinder callback, String message) = 17;

    //Sets the Lock Screen owner info to a given string. Requires root, AMM only.
    oneway void setOwnerInfo(String info) = 18;

    //Force stops Now Playing to force a reload of data
    oneway void forceStopNowPlaying() = 19;

    //MusicRecognitionManager proxy with added thread injection (not exposed externally)
    void MusicRecognitionManager_beginStreamingSearchWithThread(
        in RecognitionRequest request,
        in IRecognitionCallback callback,
        in IBinder thread,
        in IBinder token
    ) = 20;

    //Called when the service is started by AMM (not used by PAM)
    oneway void onCreate(in Bundle config) = 21;

    //Expedites a list of job IDs to run now, forcibly ignoring constraints if specified
    oneway void expediteJobs(in int[] jobs, boolean force) = 22;

    //Runs a command with shell privileges (required to execute binaries staged outside the
    //app's data directory, which Android 10+ refuses to exec) and returns a pipe carrying its
    //combined stdout+stderr. The stream ends with ShellExec.RESULT_MARKER + the exit code so
    //the caller can tell a clean end-of-output apart from the service dying mid-build.
    //[stdin] is optionally an open read-end handed to the child process, which is how files
    //the app downloads get copied into the shell-writable staging directory.
    ParcelFileDescriptor exec(
        in String[] command,
        in String[] environment,
        String workingDirectory,
        @nullable ParcelFileDescriptor stdin
    ) = 23;

    void destroy() = 16777114;

}