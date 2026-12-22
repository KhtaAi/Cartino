package com.example.shizuku;

import com.example.shizuku.IClipboardMonitorCallback;

interface IClipboardMonitor {
    void startMonitoring(IClipboardMonitorCallback callback);
    void stopMonitoring();
    int scanScreenshots(long sinceMillis);
}
