package com.alky.aide.python;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/** One socket, one interpreter, one isolated UID. Never expose a Context to Python. */
public final class PythonService extends Service {
    private final AtomicBoolean started = new AtomicBoolean();

    private static native byte[] evaluate(String apk, String libraryDir, byte[] modules, byte[] script,
                                          byte[] request, byte[][] archives);

    private static void stopProcess() { Process.killProcess(Process.myPid()); }

    @Override public IBinder onBind(Intent intent) {
        new Handler(Looper.getMainLooper()).postDelayed(PythonService::stopProcess, 35000);
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                if (code != FIRST_CALL_TRANSACTION || !started.compareAndSet(false, true)) return false;
                data.enforceInterface("com.alky.aide.python.v1");
                ParcelFileDescriptor socket = ParcelFileDescriptor.CREATOR.createFromParcel(data);
                new Thread(() -> execute(socket), "CPython").start();
                return true;
            }
        };
    }

    @Override public void onDestroy() { stopProcess(); }

    private byte[] asset(String name) throws IOException {
        try (InputStream input = getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            while ((n = input.read(buf)) != -1) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    private static byte[] frame(DataInputStream in, int max) throws IOException {
        int len = in.readInt();
        if (len <= 0 || len > max) throw new IOException("Frame size");
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return bytes;
    }

    private void execute(ParcelFileDescriptor socket) {
        try (DataInputStream in = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(socket));
             DataOutputStream out = new DataOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(socket))) {
            byte[] request = frame(in, 4 << 20);
            int count = in.readInt();
            if (count < 0 || count > 24) throw new IOException("Wheel count");
            byte[][] archives = new byte[count][];
            int remaining = 8 << 20;
            for (int i = 0; i < count; i++) {
                archives[i] = frame(in, remaining);
                remaining -= archives[i].length;
            }
            System.loadLibrary("aidepython");
            byte[] result = evaluate(getApplicationInfo().sourceDir, getApplicationInfo().nativeLibraryDir,
                    asset("extensions.txt"), asset("runner.py"), request, archives);
            if (result == null) throw new IOException("CPython startup failed");
            out.writeInt(result.length);
            out.write(result);
            out.flush();
        } catch (Throwable e) {
            Log.e("AidePython", "Interpreter unavailable", e);
        } finally {
            stopProcess();
        }
    }
}
