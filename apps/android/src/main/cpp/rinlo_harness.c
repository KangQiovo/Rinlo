#include <android/dlext.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

typedef int (*node_start_fn)(int, char **);

static bool silence_console(void) {
    int sink = open("/dev/null", O_RDWR | O_CLOEXEC);
    if (sink < 0) return false;
    bool ok = dup2(sink, STDIN_FILENO) >= 0 && dup2(sink, STDOUT_FILENO) >= 0 &&
              dup2(sink, STDERR_FILENO) >= 0;
    if (sink > STDERR_FILENO) close(sink);
    return ok;
}

static int open_readonly(const char *dir, const char *name, char path[PATH_MAX]) {
    int length = snprintf(path, PATH_MAX, "%s/%s", dir, name);
    if (length <= 0 || length >= PATH_MAX) return -1;
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return -1;
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || (st.st_mode & 0222) != 0 ||
        st.st_uid != getuid() || st.st_size <= 0) {
        close(fd);
        return -1;
    }
    return fd;
}

// The service has verified the hashes and private directory. Load the same read-only
// file descriptor that we checked, without searching any user-supplied library paths.
static void *load_runtime(const char *dir, const char *name, int flags) {
    char path[PATH_MAX];
    int fd = open_readonly(dir, name, path);
    if (fd < 0) return NULL;
    android_dlextinfo options = {.flags = ANDROID_DLEXT_USE_LIBRARY_FD, .library_fd = fd};
    void *handle = android_dlopen_ext(path, RTLD_NOW | flags, &options);
    close(fd);
    return handle;
}

static bool read_entry(int fd, char *target, size_t remaining) {
    while (remaining > 0) {
        ssize_t count = read(fd, target, remaining);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0 || memchr(target, 0, (size_t)count)) return false;
        target += count;
        remaining -= count;
    }
    return true;
}

// Called once per dedicated process. Nothing from a Messenger request becomes a flag,
// executable path or script. The two private pipe FDs are argv[2] and argv[3] in JS.
JNIEXPORT void JNICALL
Java_io_github_kangqiovo_rinlo_RinloHarnessService_runVerifiedHost(
        JNIEnv *env, jobject instance, jstring directory, jint input, jint output) {
    (void)instance;
    if (input <= STDERR_FILENO || output <= STDERR_FILENO || input == output || !silence_console()) return;
    if (unsetenv("NODE_OPTIONS") != 0 || unsetenv("NODE_PATH") != 0) return;
    const char *dir = (*env)->GetStringUTFChars(env, directory, NULL);
    if (!dir) return;
    char path[PATH_MAX];
    int entry = dir[0] == '/' ? open_readonly(dir, "rinlo-host.mjs", path) : -1;
    void *node = NULL;
    if (entry >= 0 && load_runtime(dir, "libc++_shared.so", RTLD_GLOBAL)) {
        node = load_runtime(dir, "libnode.so", RTLD_LOCAL);
    }
    (*env)->ReleaseStringUTFChars(env, directory, dir);
    if (entry < 0) return;
    // Both supported 64-bit distributions export int node::Start(int, char**).
    node_start_fn start = node ? (node_start_fn)dlsym(node, "_ZN4node5StartEiPPc") : NULL;
    struct stat st;
    if (!start || fstat(entry, &st) != 0 || st.st_size <= 0 || st.st_size > 32 * 1024 * 1024) {
        close(entry);
        return;
    }

    // libuv expects mutable, contiguous argv storage. The fixed entry is an in-memory ESM.
    char read_fd[16], write_fd[16];
    snprintf(read_fd, sizeof(read_fd), "%d", input);
    snprintf(write_fd, sizeof(write_fd), "%d", output);
    const char *const options[] = {"node", "--permission", "--no-addons", "--no-warnings",
                                   "--input-type=module", "--eval", NULL, "rinlo-host.mjs",
                                   read_fd, write_fd};
    enum { argc = sizeof(options) / sizeof(options[0]) };
    char *argv[argc + 1] = {NULL};
    size_t total = (size_t)st.st_size + 1;
    for (int i = 0; i < argc; ++i) if (options[i]) total += strlen(options[i]) + 1;
    char *storage = malloc(total);
    if (!storage) {
        close(entry);
        return;
    }
    char *cursor = storage;
    for (int i = 0; i < argc; ++i) {
        argv[i] = cursor;
        if (options[i]) {
            size_t size = strlen(options[i]);
            memcpy(cursor, options[i], size);
            cursor += size;
        } else {
            if (!read_entry(entry, cursor, (size_t)st.st_size)) {
                free(storage);
                close(entry);
                return;
            }
            cursor += st.st_size;
        }
        *cursor++ = '\0';
    }
    close(entry);
    start(argc, argv);
    free(storage);
    // The service terminates this process when Start returns. Never unload a live runtime.
}
