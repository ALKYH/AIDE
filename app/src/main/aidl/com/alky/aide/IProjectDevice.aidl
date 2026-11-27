package com.alky.aide;
import android.os.ParcelFileDescriptor;

interface IProjectDevice {
    void destroy() = 16777114;
    String install(in ParcelFileDescriptor apk, long bytes, int userId) = 1;
    String logs(int uid) = 2;
    int identity() = 3;
}
