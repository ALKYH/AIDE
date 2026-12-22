package com.alky.aide;
import android.os.ParcelFileDescriptor;

interface IProjectDevice {
    void destroy() = 16777114;
    String install(in ParcelFileDescriptor apk, long bytes, int userId) = 1;
    String logs(int uid) = 2;
    int identity() = 3;
    String skyWindow(String target, int uid) = 4;
    String skyObserve(String target, int uid, String window) = 5;
    void skyAct(String ticket, int op, int x, int y, int endX, int endY, String text) = 6;
    void skyCancel() = 7;
    String skyForeground() = 8;
    void skyInterrupt() = 9;
    String listRoot(String path) = 10;
}
