#define PY_SSIZE_T_CLEAN
#include <Python.h>
#include <jni.h>
#include <sys/syscall.h>
#include <sys/resource.h>
#include <sys/prctl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <linux/sched.h>
#include <unistd.h>
#include <errno.h>

// The Android isolated UID is the trust boundary. Also prevent child processes
// from outliving the service and limit native allocations on the worker.
#define DENY(n) BPF_JUMP(BPF_JMP|BPF_JEQ|BPF_K, __NR_##n, 0, 1), \
    BPF_STMT(BPF_RET|BPF_K, SECCOMP_RET_ERRNO | EPERM)
static int restrict_worker(int archive_count) {
    struct sock_filter code[] = {
        BPF_STMT(BPF_LD|BPF_W|BPF_ABS, offsetof(struct seccomp_data, nr)),
        DENY(execve), DENY(execveat), DENY(socket), DENY(connect),
        DENY(clone),
#ifdef __NR_clone3
        DENY(clone3),
#endif
#ifdef __NR_fork
        DENY(fork),
#endif
#ifdef __NR_vfork
        DENY(vfork),
#endif
        BPF_STMT(BPF_RET|BPF_K, SECCOMP_RET_ALLOW)
    };
    struct sock_fprog filter = {sizeof(code) / sizeof(code[0]), code};
    struct rlimit cpu = {32, 33};
    // ART reserves a large device-dependent address space before the JNI call.
    unsigned long pages = 0;
    FILE *statm = fopen("/proc/self/statm", "r");
    if (!statm || fscanf(statm, "%lu", &pages) != 1) return -1;
    fclose(statm);
    // The host supplies verified wheels, including transitive dependencies.
    // Their extracted sources, compiled modules and linker mappings all count
    // against RLIMIT_AS. Allow bounded address space, not a heap preallocation.
    unsigned long wheel_count = archive_count > 6 ? 6 : (unsigned long)archive_count;
    rlim_t cap = pages * (unsigned long)sysconf(_SC_PAGESIZE)
        + ((192UL + 16UL * wheel_count) << 20);
    struct rlimit heap = {cap, cap};
    if (setrlimit(RLIMIT_CPU, &cpu) || setrlimit(RLIMIT_AS, &heap)) return -1;
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) return -1;
    return prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &filter);
}

static PyObject *bytes(JNIEnv *env, jbyteArray arr) {
    jsize size = (*env)->GetArrayLength(env, arr);
    PyObject *obj = PyBytes_FromStringAndSize(NULL, size);
    if (obj) (*env)->GetByteArrayRegion(env, arr, 0, size, (jbyte *)PyBytes_AS_STRING(obj));
    return obj;
}

#include <android/log.h>
extern PyObject *PyInit_zlib(void);

// Process exit reclaims all descriptors and CPython state, including on timeout.
JNIEXPORT jbyteArray JNICALL Java_com_alky_aide_python_PythonService_evaluate(
        JNIEnv *env, jclass cls, jstring apk, jstring libs, jbyteArray names, jbyteArray script,
        jbyteArray request, jobjectArray archives, jint channel) {
    PyConfig cfg;
    PyConfig_InitIsolatedConfig(&cfg);
    cfg.install_signal_handlers = cfg.write_bytecode = cfg.site_import = 0;
    cfg.module_search_paths_set = 1;
    cfg.configure_c_stdio = 0;
    if (PyStatus_Exception(PyConfig_SetString(&cfg, &cfg.home, L"/"))) return NULL;
    const char *base = (*env)->GetStringUTFChars(env, apk, NULL);
    if (!base) return NULL;
    wchar_t zip[4096];
    int n = swprintf(zip, 4096, L"%s/assets/py", base);
    (*env)->ReleaseStringUTFChars(env, apk, base);
    if (n <= 0 || PyStatus_Exception(PyWideStringList_Append(&cfg.module_search_paths, zip)) ||
        PyImport_AppendInittab("zlib", PyInit_zlib)) return NULL;
    PyStatus status = Py_InitializeFromConfig(&cfg);
    PyConfig_Clear(&cfg);
    int count = (*env)->GetArrayLength(env, archives);
    if (PyStatus_Exception(status) || restrict_worker(count) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, "AidePython", "%s (%d)",
            status.err_msg ? status.err_msg : "worker limits", errno);
        return NULL;
    }
    PyObject *wheels = PyList_New(count);
    if (!wheels) return NULL;
    for (int i = 0; i < count; i++) {
        PyObject *archive = bytes(env, (*env)->GetObjectArrayElement(env, archives, i));
        if (!archive) return NULL;
        PyList_SET_ITEM(wheels, i, archive);
    }
    const char *path = (*env)->GetStringUTFChars(env, libs, NULL);
    if (!path) return NULL;
    PyObject *globals = PyModule_GetDict(PyImport_AddModule("__main__"));
    PyObject *dir = PyUnicode_FromString(path);
    (*env)->ReleaseStringUTFChars(env, libs, path);
    // A single inherited full-duplex socket. No filesystem descriptor or host path
    // crosses the isolation boundary. Negative means the legacy one-shot protocol.
    PyObject *fd = PyLong_FromLong(channel);
    if (!fd || PyDict_SetItemString(globals, "_channel", fd)) return NULL;
    Py_DECREF(fd);
    PyObject *modules = bytes(env, names), *payload = bytes(env, request), *runner = bytes(env, script);
    if (!dir || !modules || !payload || !runner ||
        PyDict_SetItemString(globals, "_wheels", wheels) ||
        PyDict_SetItemString(globals, "_dir", dir) ||
        PyDict_SetItemString(globals, "_modules", modules) ||
        PyDict_SetItemString(globals, "_payload", payload)) return NULL;
    if (!PyRun_String(PyBytes_AS_STRING(runner), Py_file_input, globals, globals)) {
        // Guest exceptions must not leak script contents into logcat.
        return NULL;
    }
    PyObject *result = PyDict_GetItemString(globals, "_reply");
    if (!result || !PyBytes_Check(result) || PyBytes_GET_SIZE(result) > 800 * 1024) return NULL;
    jsize size = PyBytes_GET_SIZE(result);
    jbyteArray output = (*env)->NewByteArray(env, size);
    if (output) (*env)->SetByteArrayRegion(env, output, 0, size, (jbyte *)PyBytes_AS_STRING(result));
    return output;
}
