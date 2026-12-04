/* Separate Android application transport. Between fork and exec, use only
 * async-signal-safe operations; never inherit Binder/JVM descriptors. */
#define _GNU_SOURCE
#include "fd-cleanup.h"
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/capability.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>
#include "app-inherited-state.h"

struct app_identity {
    uid_t real, effective, saved;
    gid_t greal, geffective, gsaved;
    int uid_error, gid_error, seccomp, seccomp_error, no_new_privs, nnp_error, cap_error;
    struct __user_cap_data_struct capabilities[2];
};

static struct app_identity observe_identity(void) {
    struct app_identity value = {0};
    struct __user_cap_header_struct header = {.version = _LINUX_CAPABILITY_VERSION_3};
    if (getresuid(&value.real, &value.effective, &value.saved) < 0) value.uid_error = errno;
    if (getresgid(&value.greal, &value.geffective, &value.gsaved) < 0) value.gid_error = errno;
    value.seccomp = prctl(PR_GET_SECCOMP, 0, 0, 0, 0);
    if (value.seccomp < 0) value.seccomp_error = errno;
    value.no_new_privs = prctl(PR_GET_NO_NEW_PRIVS, 0, 0, 0, 0);
    if (value.no_new_privs < 0) value.nnp_error = errno;
    if (syscall(__NR_capget, &header, value.capabilities) < 0) value.cap_error = errno;
    return value;
}

static const char *identity_refusal(uid_t application_uid, const struct app_identity *value, int *error) {
    *error = 0;
    if (application_uid < 10000) return "application_uid_invalid";
    if (value->uid_error) { *error = value->uid_error; return "uid_unavailable"; }
    if (value->gid_error) { *error = value->gid_error; return "gid_unavailable"; }
    if (value->real != application_uid || value->effective != value->real || value->saved != value->real)
        return "uid_mismatch";
    if (value->greal != application_uid || value->geffective != value->greal || value->gsaved != value->greal)
        return "gid_mismatch";
    if (value->seccomp_error) { *error = value->seccomp_error; return "seccomp_unavailable"; }
    if (value->seccomp != 0 && value->seccomp != 2) return "seccomp_unsupported";
    if (value->nnp_error) { *error = value->nnp_error; return "no_new_privs_unavailable"; }
    if (value->no_new_privs != 0 && value->no_new_privs != 1) return "no_new_privs_unsupported";
    if (value->cap_error) { *error = value->cap_error; return "capabilities_unavailable"; }
    for (int i = 0; i < 2; ++i) {
        if (value->capabilities[i].effective || value->capabilities[i].permitted || value->capabilities[i].inheritable)
            return "capabilities_present";
    }
    /* Empty permitted/inheritable sets also exclude all ambient capabilities. */
    return NULL;
}

static void identity_failure(JNIEnv *env, uid_t uid, const struct app_identity *value,
                             const char *reason, int error, int line) {
    char diagnostic[1024];
    snprintf(diagnostic, sizeof(diagnostic),
        "pid=%d tid=%ld expectedUid=%u uid=%u,%u,%u uidErrno=%d gid=%u,%u,%u gidErrno=%d "
        "seccomp=%d seccompErrno=%d noNewPrivs=%d nnpErrno=%d "
        "capEff=%08x%08x capPrm=%08x%08x capInh=%08x%08x capErrno=%d",
        (int)getpid(), syscall(__NR_gettid), (unsigned)uid,
        value->real, value->effective, value->saved, value->uid_error,
        value->greal, value->geffective, value->gsaved, value->gid_error,
        value->seccomp, value->seccomp_error, value->no_new_privs, value->nnp_error,
        value->capabilities[1].effective, value->capabilities[0].effective,
        value->capabilities[1].permitted, value->capabilities[0].permitted,
        value->capabilities[1].inheritable, value->capabilities[0].inheritable, value->cap_error);
    jclass type = (*env)->FindClass(env, "com/ai/codex/shizukuexec/ApplicationAdmissionException");
    if (type == NULL) return;
    jmethodID constructor = (*env)->GetMethodID(env, type, "<init>", "(Ljava/lang/String;Ljava/lang/String;II)V");
    if (constructor == NULL) return;
    jstring code = (*env)->NewStringUTF(env, reason), detail = (*env)->NewStringUTF(env, diagnostic);
    if (code == NULL || detail == NULL) return;
    jobject exception = (*env)->NewObject(env, type, constructor, code, detail, error, line);
    if (exception != NULL) (*env)->Throw(env, exception);
}

static int same_private_data(const char *declared, const char *canonical, uid_t uid) {
    char actual[PATH_MAX];
    struct stat named, resolved;
    if (strcmp(declared, "/data/user/0/com.ai.codex") != 0 ||
            (strcmp(canonical, declared) != 0 && strcmp(canonical, "/data/data/com.ai.codex") != 0) ||
            realpath(declared, actual) == NULL || strcmp(actual, canonical) != 0 ||
            lstat(declared, &named) < 0 || lstat(canonical, &resolved) < 0 ||
            !S_ISDIR(named.st_mode) || !S_ISDIR(resolved.st_mode) ||
            named.st_uid != uid || named.st_gid != uid || resolved.st_uid != uid || resolved.st_gid != uid ||
            (named.st_mode & 0077) != 0 || (resolved.st_mode & 0077) != 0 ||
            named.st_dev != resolved.st_dev || named.st_ino != resolved.st_ino) return 0;
    return 1;
}

static int fixed_arguments(const char *entry, char *const argv[], int count, uid_t uid, const char *data) {
    char number[32], expected[PATH_MAX], actual_launch[PATH_MAX];
    const char *base = strrchr(entry, '/');
    if (count != 8 || !base || strcmp(base + 1, "libcodex_app_bootstrap.so") != 0 ||
            strncmp(entry, "/data/app/", 10) != 0 || strcmp(argv[0], entry) != 0 ||
            strcmp(argv[1], "--app-runtime-v1") != 0) return 0;
    snprintf(number, sizeof(number), "%u", (unsigned)uid);
    if (strcmp(argv[2], number) != 0 || !same_private_data(argv[3], data, uid)) return 0;
    snprintf(number, sizeof(number), "%d", (int)getpid());
    if (strcmp(argv[4], number) != 0 || strlen(argv[5]) != 32 ||
            strspn(argv[5], "0123456789abcdef") != 32 || strncmp(argv[6], "/data/app/", 10) != 0) return 0;
    int length = snprintf(expected, sizeof(expected), "%s/com_ai_codex_exec/%s/launch.json", data, argv[5]);
    return length > 0 && (size_t)length < sizeof(expected) && strcmp(argv[7], expected) == 0 &&
            realpath(argv[7], actual_launch) != NULL && strcmp(actual_launch, argv[7]) == 0;
}

static void failure(JNIEnv *env, const char *message) {
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type != NULL) (*env)->ThrowNew(env, type, message);
}

JNIEXPORT jint JNICALL Java_com_ai_codex_shizukuexec_AppNativeSpawn_launch(
        JNIEnv *env, jclass cls, jstring executable, jobjectArray arguments,
        jint application_uid, jstring canonical_data, jint input, jint output, jint report, jint control) {
    (void)cls;
    struct app_identity identity = observe_identity();
    int identity_error;
    const char *refusal = identity_refusal((uid_t)application_uid, &identity, &identity_error);
    if (refusal) {
        identity_failure(env, application_uid, &identity, refusal, identity_error, __LINE__);
        return -1;
    }
    if (!executable || !arguments || !canonical_data) {
        failure(env, "Missing fixed application bootstrap input"); return -1;
    }
    jsize count = (*env)->GetArrayLength(env, arguments);
    if (count != 8) { failure(env, "Invalid fixed application bootstrap argv"); return -1; }
    char *argv[9] = {0};
    int sources[4] = {input, output, report, control};
    int fds[4] = {-1, -1, -1, -1};
    const char *entry = (*env)->GetStringUTFChars(env, executable, NULL);
    if (entry == NULL) return -1;
    const char *data = (*env)->GetStringUTFChars(env, canonical_data, NULL);
    if (data == NULL) { (*env)->ReleaseStringUTFChars(env, executable, entry); return -1; }
    pid_t pid = -1;
    for (jsize i = 0; i < count; ++i) {
        jstring argument = (jstring)(*env)->GetObjectArrayElement(env, arguments, i);
        if (argument == NULL) goto done;
        const char *bytes = (*env)->GetStringUTFChars(env, argument, NULL);
        if (bytes == NULL) { (*env)->DeleteLocalRef(env, argument); goto done; }
        argv[i] = strdup(bytes);
        (*env)->ReleaseStringUTFChars(env, argument, bytes);
        (*env)->DeleteLocalRef(env, argument);
        if (argv[i] == NULL) goto done;
    }
    if (!fixed_arguments(entry, argv, count, (uid_t)application_uid, data)) goto done;
    for (int i = 0; i < 4; ++i) {
        fds[i] = fcntl(sources[i], F_DUPFD_CLOEXEC, 10);
        if (fds[i] < 0) goto done;
    }
    char inherited_state[64];
    snprintf(inherited_state, sizeof(inherited_state), CODEX_APP_STATE_ENV "=%d:%d",
        identity.seccomp, identity.no_new_privs);
    char *const fixed_environment[] = {inherited_state, NULL};
    pid = fork();
    if (pid == 0) {
        for (int i = 0; i < 4; ++i) if (dup2(fds[i], i) < 0) _exit(126);
        { int keep = 3; if (codex_close_fds_except(&keep, 1) < 0) _exit(126); }
        if (chdir(data) < 0) _exit(126);
        execve(entry, argv, fixed_environment);
        _exit(126);
    }
done:
    for (int i = 0; i < 4; ++i) if (fds[i] >= 0) close(fds[i]);
    for (jsize i = 0; i < count; ++i) free(argv[i]);
    (*env)->ReleaseStringUTFChars(env, canonical_data, data);
    (*env)->ReleaseStringUTFChars(env, executable, entry);
    if (pid < 0 && !(*env)->ExceptionCheck(env)) failure(env, "Application bootstrap fork/admission failed");
    return pid;
}

JNIEXPORT jint JNICALL Java_com_ai_codex_shizukuexec_AppNativeSpawn_waitChild(
        JNIEnv *env, jclass cls, jint pid) {
    (void)cls;
    if (pid <= 0) { failure(env, "No owned application bootstrap child"); return -1; }
    int status;
    pid_t found;
    do { found = waitpid(pid, &status, 0); } while (found < 0 && errno == EINTR);
    if (found != pid) { failure(env, "Application bootstrap ownership could not be reaped"); return -1; }
    return status;
}
