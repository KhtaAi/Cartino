package com.example.shizuku;

import android.os.ParcelFileDescriptor;

interface IClipboardMonitorCallback {
    void onClipboardTextChanged(String text);
    void onClipboardImageReceived(in ParcelFileDescriptor pfd, String mimeType, long sizeBytes, String sha256, String sourcePackage);
}
