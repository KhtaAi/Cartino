package com.example.shizuku;

import android.os.ParcelFileDescriptor;

interface IClipboardMonitorCallback {
    void onClipboardTextChanged(String text);
    void onClipboardImageReceived(in ParcelFileDescriptor pfd, String mimeType, long sizeBytes, String sourcePackage);
    void onDiagnosticEvent(String code, String exceptionClass, String authority, String mimeSource);
    void onTraceEvent(String line);
    void onImageClipPending(String uriString, String mimeType);
}
