/* Close inherited descriptors without depending on Android's syscall allowlist.
 * Call only during single-threaded native child setup, before installing any
 * additional sandbox. Nothing is cached across threads, processes or policies.
 */
#ifndef CODEX_FD_CLEANUP_H
#define CODEX_FD_CLEANUP_H
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/resource.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static int codex_fd_preserved(int fd, const int *keep, size_t count) {
    if (fd < 3) return 1;
    for (size_t i = 0; i < count; ++i) if (fd == keep[i]) return 1;
    return 0;
}

static int codex_fd_ranges(const int *keep, size_t count) {
#ifdef SYS_close_range
    unsigned first = 3;
    for (size_t i = 0; i < count; ++i) {
        if (first < (unsigned)keep[i] && syscall(SYS_close_range, first, (unsigned)keep[i] - 1, 0U) < 0) return -1;
        first = (unsigned)keep[i] + 1;
    }
    return (int)syscall(SYS_close_range, first, UINT_MAX, 0U);
#else
    (void)keep; (void)count;
    errno = ENOSYS;
    return -1;
#endif
}

/* An Android filter can kill on close_range instead of returning errno. Test
 * the exact ranges in a disposable child inheriting this calling thread's
 * policy. Block/reset SIGCHLD until reaping so timeout cancellation cannot
 * target a PID already reaped and reused by another process.
 */
static int codex_fd_ranges_supported(const int *keep, size_t count) {
    sigset_t block, previous;
    struct sigaction normal = {0}, old_action;
    sigemptyset(&block);
    sigaddset(&block, SIGCHLD);
    normal.sa_handler = SIG_DFL;
    sigemptyset(&normal.sa_mask);
    if (sigprocmask(SIG_BLOCK, &block, &previous) < 0) return 0;
    if (sigaction(SIGCHLD, &normal, &old_action) < 0) {
        sigprocmask(SIG_SETMASK, &previous, NULL);
        return 0;
    }
    /* JNI has already forked out of a multithreaded VM. Do not run inherited
     * pthread_atfork handlers (including vendor graphics hooks) a second time. */
#ifdef SYS_fork
    pid_t child = (pid_t)syscall(SYS_fork);
#elif defined(SYS_clone)
    pid_t child = (pid_t)syscall(SYS_clone, (unsigned long)SIGCHLD, 0UL, 0UL, 0UL, 0UL);
#else
    pid_t child = -1;
#endif
    if (child == 0) {
        /* Do not invoke the inherited Android crash handler for a deliberate
         * capability probe. SIGSYS still terminates this child on denial. */
        sigaction(SIGSYS, &normal, NULL);
        struct rlimit no_core = {0, 0};
        setrlimit(RLIMIT_CORE, &no_core);
        sigdelset(&previous, SIGSYS);
        sigprocmask(SIG_SETMASK, &previous, NULL);
        _exit(codex_fd_ranges(keep, count) == 0 ? 0 : 125);
    }
    int supported = 0, reaped = 0, status = 0;
    if (child > 0) {
        struct timespec begin, current, delay = {.tv_sec = 0, .tv_nsec = 1000000};
        int timed = clock_gettime(CLOCK_MONOTONIC, &begin) == 0;
        for (;;) {
            pid_t result = waitpid(child, &status, WNOHANG);
            if (result == child) { reaped = 1; supported = WIFEXITED(status) && WEXITSTATUS(status) == 0; break; }
            if (result < 0 && errno != EINTR) { reaped = 1; break; }
            if (!timed || clock_gettime(CLOCK_MONOTONIC, &current) < 0 ||
                    (current.tv_sec - begin.tv_sec) * 1000000000LL + current.tv_nsec - begin.tv_nsec >= 500000000LL) break;
            nanosleep(&delay, NULL);
        }
        if (!reaped) {
            kill(child, SIGKILL);
            while (waitpid(child, &status, 0) < 0 && errno == EINTR) { }
        }
    }
    sigaction(SIGCHLD, &old_action, NULL);
    sigprocmask(SIG_SETMASK, &previous, NULL);
    return supported;
}

struct codex_fd_dirent {
    uint64_t ino;
    int64_t offset;
    unsigned short reclen;
    unsigned char type;
    char name[];
};

/* No heap allocation or directory-library locks after fork. The second pass
 * verifies the result; an unavailable or malformed FD view is an explicit
 * failure, never permission to leak Binder/JVM or runner descriptors.
 */
static int codex_fd_walk(int directory, const int *keep, size_t count, int verify) {
    _Alignas(uint64_t) unsigned char buffer[4096];
    for (;;) {
        long bytes = syscall(SYS_getdents64, directory, buffer, sizeof(buffer));
        if (bytes < 0) { if (errno == EINTR) continue; return -1; }
        if (!bytes) return 0;
        for (size_t at = 0; at < (size_t)bytes;) {
            struct codex_fd_dirent *entry = (void *)(buffer + at);
            size_t prefix = offsetof(struct codex_fd_dirent, name);
            if ((size_t)bytes - at <= prefix || entry->reclen <= prefix ||
                    entry->reclen > (size_t)bytes - at || !memchr(entry->name, 0, entry->reclen - prefix)) {
                errno = EIO; return -1;
            }
            if (entry->name[0] != '.') {
                unsigned fd = 0;
                const char *name = entry->name;
                if (!*name) { errno = EIO; return -1; }
                for (; *name; ++name) {
                    if (*name < '0' || *name > '9' || fd > ((unsigned)INT_MAX - (*name - '0')) / 10) {
                        errno = EIO; return -1;
                    }
                    fd = fd * 10 + (*name - '0');
                }
                if ((int)fd != directory && !codex_fd_preserved((int)fd, keep, count)) {
                    if (verify) { errno = EBUSY; return -1; }
                    if (close((int)fd) < 0 && errno != EINTR && errno != EBADF) return -1;
                }
            }
            at += entry->reclen;
        }
    }
}

static int codex_close_fds_except(const int *keep, size_t count) {
    int ordered[16];
    if (count > sizeof(ordered) / sizeof(ordered[0]) || (count && !keep)) { errno = EINVAL; return -1; }
    for (size_t i = 0; i < count; ++i) {
        if (keep[i] < 3) { errno = EINVAL; return -1; }
        ordered[i] = keep[i];
    }
    for (size_t i = 0; i < count; ++i) for (size_t j = i + 1; j < count; ++j)
        if (ordered[j] < ordered[i]) { int swap = ordered[i]; ordered[i] = ordered[j]; ordered[j] = swap; }
    for (size_t i = 1; i < count; ++i) if (ordered[i] == ordered[i - 1]) { errno = EINVAL; return -1; }
    if (codex_fd_ranges_supported(ordered, count) && codex_fd_ranges(ordered, count) == 0) return 0;
    int directory = open("/proc/self/fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (directory < 0) return -1;
    int result = codex_fd_walk(directory, ordered, count, 0);
    if (!result && lseek(directory, 0, SEEK_SET) < 0) result = -1;
    if (!result) result = codex_fd_walk(directory, ordered, count, 1);
    int saved = errno;
    if (close(directory) < 0 && !result) { result = -1; saved = errno; }
    errno = saved;
    return result;
}
#endif
