#define _GNU_SOURCE
#include "fd-cleanup.h"
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <sys/prctl.h>
#include <stdio.h>
#include <stdlib.h>

static int filter(const char *mode) {
    unsigned action = SECCOMP_RET_ALLOW;
    if (!strcmp(mode, "kill")) action = SECCOMP_RET_KILL_PROCESS;
    else if (!strcmp(mode, "trap")) action = SECCOMP_RET_TRAP;
    else if (!strcmp(mode, "enosys")) action = SECCOMP_RET_ERRNO | ENOSYS;
    else if (!strcmp(mode, "eperm") || !strcmp(mode, "proc-denied")) action = SECCOMP_RET_ERRNO | EPERM;
    else if (!strcmp(mode, "timeout")) action = SECCOMP_RET_USER_NOTIF;
    struct sock_filter rules[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_close_range, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, action),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_openat, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, !strcmp(mode, "proc-denied") ? SECCOMP_RET_ERRNO | EACCES : SECCOMP_RET_ALLOW),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog program = {.len = sizeof(rules) / sizeof(rules[0]), .filter = rules};
    if (!strcmp(mode, "timeout")) {
        if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) < 0) return -1;
        return (int)syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_NEW_LISTENER, &program);
    }
    return prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) || prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program);
}

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    int original = open("/dev/null", O_RDWR);
    if (original < 0) return 3;
    int kept[] = {fcntl(original, F_DUPFD_CLOEXEC, 71), fcntl(original, F_DUPFD_CLOEXEC, 129)};
    int stray = fcntl(original, F_DUPFD_CLOEXEC, 8192);
    if (kept[0] < 0 || kept[1] < 0 || stray < 0) return 4;
    struct sigaction ignored = {.sa_handler = SIG_IGN}, after;
    sigemptyset(&ignored.sa_mask);
    if (sigaction(SIGCHLD, &ignored, NULL) < 0 || filter(argv[1]) < 0) {
        if (!strcmp(argv[1], "timeout") && errno == EBUSY) return 77;
        perror("filter setup"); return 5;
    }
    int supported = codex_fd_ranges_supported(kept, 2);
    if (supported != !strcmp(argv[1], "allow")) return 6;
    int result = codex_close_fds_except(kept, 2);
    if (!strcmp(argv[1], "proc-denied")) return result < 0 ? 0 : 7;
    if (result < 0) { perror("fd cleanup"); return 8; }
    if (fcntl(kept[0], F_GETFD) < 0 || fcntl(kept[1], F_GETFD) < 0) return 9;
    if (fcntl(original, F_GETFD) >= 0 || errno != EBADF) return 10;
    if (fcntl(stray, F_GETFD) >= 0 || errno != EBADF) return 11;
    if (sigaction(SIGCHLD, NULL, &after) < 0 || after.sa_handler != SIG_IGN) return 12;
    int status;
    if (waitpid(-1, &status, WNOHANG) >= 0 || errno != ECHILD) return 13;
    if (codex_close_fds_except((int[]){kept[0], kept[0]}, 2) == 0 || errno != EINVAL) return 14;
    if (codex_close_fds_except((int[]){2}, 1) == 0 || errno != EINVAL) return 15;
    puts("PASS");
    return 0;
}
