package com.alky.aide;

// A separate Shizuku UserService. There is no display selector, arbitrary intent
// or shell command on this interface. Each instance owns exactly one display.
interface IVirtualScreen {
    void destroy() = 16777114;
    int open(IBinder lifetime, int expectedUid) = 1;
    byte[] request(IBinder lifetime, int operation, String target, int uid, int x, int y, int endX, int endY) = 2;
    void release(IBinder lifetime) = 3;
}
