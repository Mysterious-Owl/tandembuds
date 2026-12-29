package com.tandembuds.app;

import android.bluetooth.BluetoothDevice;
import android.os.ParcelFileDescriptor;

/** Implemented by MicHelper, which Shizuku runs with debug (ADB) rights. */
interface IMicHelper {
    /** Shizuku calls this one, by this number, to end the helper. */
    void destroy() = 16777114;
    /** Other apps then hear the 48 kHz mono sound written to the pipe as their microphone. Returns an error, or null. */
    String start(in BluetoothDevice pods, in ParcelFileDescriptor sound, boolean repairCalls) = 1;
    /** Closes or reopens the Bluetooth call channel. AirPods do not send the better sound while it is open. */
    oneway void closeCallChannel(boolean closed) = 2;
    void stop() = 3;
}
