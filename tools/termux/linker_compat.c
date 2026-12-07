/* POSIX compatibility for Termux programs launched by Android's linker.
 * Keep the upstream CLI and termux-exec unchanged. Rust can use posix_spawn or
 * fork/execvp with a scrubbed environment. Preserve spawn attributes/file actions
 * and only adapt app-private ELF programs and their script interpreters.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <spawn.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef CODEX_SYSTEM_LINKER
#define CODEX_SYSTEM_LINKER "/system/bin/linker64"
#endif

static char saved_prefix[PATH_MAX], canonical_prefix[PATH_MAX], saved_preload[PATH_MAX * 2];
static char saved_data[PATH_MAX], saved_legacy_data[PATH_MAX];

static void remember(char *buffer, size_t size, const char *key) {
    const char *value = getenv(key);
    if (value && value[0] == '/' && strlen(value) < size) memcpy(buffer, value, strlen(value) + 1);
}

/* Rust may replace environ with a sanitized MCP environment before execvp.
 * Capture only this process's immutable runtime loader context before that. */
__attribute__((constructor)) static void remember_runtime(void) {
    remember(saved_prefix, sizeof(saved_prefix), "CODEX_TERMUX_PREFIX");
    remember(saved_preload, sizeof(saved_preload), "CODEX_TERMUX_PRELOAD");
    remember(saved_data, sizeof(saved_data), "TERMUX_APP__DATA_DIR");
    remember(saved_legacy_data, sizeof(saved_legacy_data), "TERMUX_APP__LEGACY_DATA_DIR");
    if (*saved_prefix && !realpath(saved_prefix, canonical_prefix)) canonical_prefix[0] = 0;
}

static const char *prefix(void) {
    const char *value = getenv("CODEX_TERMUX_PREFIX");
    if (!value) value = saved_prefix;
    return value[0] == '/' ? value : NULL;
}

static const char *preload(void) {
    const char *value = getenv("CODEX_TERMUX_PRELOAD");
    if (!value) value = saved_preload;
    return value[0] == '/' ? value : NULL;
}

static bool below(const char *path, const char *root) {
    return root && *root && !strncmp(path, root, strlen(root)) && path[strlen(root)] == '/';
}

static bool private_program(const char *path) {
    return below(path, prefix()) || below(path, canonical_prefix)
        || below(path, getenv("TERMUX_APP__DATA_DIR")) || below(path, saved_data)
        || below(path, getenv("TERMUX_APP__LEGACY_DATA_DIR")) || below(path, saved_legacy_data);
}

static bool self_exe(const char *path) {
    if (!strcmp(path, "/proc/self/exe") || !strcmp(path, "/proc/thread-self/exe")) return true;
    char own[64];
    snprintf(own, sizeof(own), "/proc/%ld/exe", (long)getpid());
    return !strcmp(path, own);
}

ssize_t readlinkat(int dirfd, const char *path, char *buffer, size_t size) {
    char actual[PATH_MAX];
    ssize_t length = syscall(SYS_readlinkat, dirfd, path, actual, sizeof(actual));
    if (length < 0) return length;
    if (!size) { errno = EINVAL; return -1; }
    const char *declared = getenv("TERMUX_EXEC__PROC_SELF_EXE");
    const char *value = actual;
    /* Never reuse a stale environment hint after a normal kernel exec. */
    if (self_exe(path) && declared && declared[0] == '/' && private_program(declared)
            && ((length == (ssize_t)strlen(CODEX_SYSTEM_LINKER)
                 && !memcmp(actual, CODEX_SYSTEM_LINKER, (size_t)length))
                || (length == (ssize_t)strlen("/apex/com.android.runtime/bin/linker64")
                    && !memcmp(actual, "/apex/com.android.runtime/bin/linker64", (size_t)length)))) {
        value = declared;
        length = (ssize_t)strlen(declared);
    }
    size_t copied = (size_t)length < size ? (size_t)length : size;
    memcpy(buffer, value, copied);
    return (ssize_t)copied;
}

ssize_t readlink(const char *path, char *buffer, size_t size) {
    return readlinkat(AT_FDCWD, path, buffer, size);
}

/* Keep the invocation name: coreutils applets and shells dispatch on argv[0].
 * Canonicalize separately for classification and /proc/self/exe, never for
 * the pathname passed to the ELF loader. */
static bool absolute_program(const char *file, char result[PATH_MAX]) {
    char cwd[PATH_MAX], canonical[PATH_MAX];
    if (!realpath(file, canonical)) return false;
    if (file[0] == '/') return snprintf(result, PATH_MAX, "%s", file) < PATH_MAX;
    if (!getcwd(cwd, sizeof(cwd))) return false;
    return snprintf(result, PATH_MAX, "%s/%s", cwd, file) < PATH_MAX;
}

static bool resolve_program(const char *file, bool search, char result[PATH_MAX]) {
    if (!search || strchr(file, '/')) return absolute_program(file, result);
    const char *path = getenv("PATH");
    if (!path) return false;
    char *copy = strdup(path);
    if (!copy) return false;
    bool found = false;
    char *cursor = copy, *part;
    while ((part = strsep(&cursor, ":")) != NULL) {
        char candidate[PATH_MAX];
        int n = snprintf(candidate, sizeof(candidate), "%s/%s", *part ? part : ".", file);
        struct stat state;
        if (n > 0 && n < (int)sizeof(candidate) && !stat(candidate, &state)
                && S_ISREG(state.st_mode) && (state.st_mode & 0111) && absolute_program(candidate, result)) {
            found = true;
            break;
        }
    }
    free(copy);
    return found;
}

static ssize_t header(const char *path, char *buffer, size_t size) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    ssize_t length = read(fd, buffer, size - 1);
    close(fd);
    if (length >= 0) buffer[length] = 0;
    return length;
}

static bool elf(const char *data, ssize_t length) {
    return length >= 4 && !memcmp(data, "\177ELF", 4);
}

/* envp may have had LD_* removed by a Rust child-process helper. Restore only
 * the embedded runtime loader for programs requiring linker execution. */
static char **child_environment(char *const envp[], const char *program) {
    const char *loader_preload = preload();
    if (!loader_preload || !prefix()) { errno = EINVAL; return NULL; }
    size_t count = 0;
    while (envp && envp[count]) count++;
    char **result = calloc(count + 7, sizeof(char *));
    if (!result) return NULL;
    const char *keys[] = {"LD_PRELOAD", "LD_LIBRARY_PATH", "TERMUX_EXEC__PROC_SELF_EXE",
                         "CODEX_TERMUX_PREFIX", "CODEX_TERMUX_PRELOAD", "TERMUX_EXEC__SYSTEM_LINKER_EXEC__MODE"};
    char library[PATH_MAX];
    snprintf(library, sizeof(library), "%s/lib", prefix());
    const char *values[] = {loader_preload, library, program, prefix(), loader_preload, "force"};
    size_t used = 0;
    for (size_t i = 0; i < count; i++) {
        bool replaced = false;
        for (size_t j = 0; j < 6; j++)
            if (!strncmp(envp[i], keys[j], strlen(keys[j])) && envp[i][strlen(keys[j])] == '=') replaced = true;
        if (!replaced) result[used++] = envp[i];
    }
    for (size_t j = 0; j < 6; j++) {
        if (asprintf(&result[used], "%s=%s", keys[j], values[j]) < 0) {
            for (size_t k = 0; k < j; k++) free(result[used - 1 - k]);
            free(result);
            return NULL;
        }
        used++;
    }
    return result;
}

static void free_environment(char **env) {
    size_t count = 0;
    while (env[count]) count++;
    for (size_t i = count - 6; i < count; i++) free(env[i]);
    free(env);
}

typedef int (*spawn_fn)(pid_t *, const char *, const posix_spawn_file_actions_t *,
                       const posix_spawnattr_t *, char *const[], char *const[]);

static int original_launch(bool replace, bool search, pid_t *pid, const char *file,
                           const posix_spawn_file_actions_t *actions, const posix_spawnattr_t *attributes,
                           char *const argv[], char *const envp[]) {
    if (replace) {
        typedef int (*exec_fn)(const char *, char *const[], char *const[]);
        exec_fn original = (exec_fn)dlsym(RTLD_NEXT, search ? "execvpe" : "execve");
        if (!original) return ENOSYS;
        original(file, argv, envp);
        return errno;
    }
    spawn_fn original = (spawn_fn)dlsym(RTLD_NEXT, search ? "posix_spawnp" : "posix_spawn");
    return original ? original(pid, file, actions, attributes, argv, envp) : ENOSYS;
}

static int launch(bool replace, bool search, pid_t *pid, const char *file,
                 const posix_spawn_file_actions_t *actions, const posix_spawnattr_t *attributes,
                 char *const argv[], char *const envp[]) {
    char program[PATH_MAX], interpreter[PATH_MAX], canonical_target[PATH_MAX];
    char contents[4096], interpreter_contents[4096];
    if (!prefix() || !preload() || !resolve_program(file, search, program))
        return original_launch(replace, search, pid, file, actions, attributes, argv, envp);
    ssize_t length = header(program, contents, sizeof(contents));
    const char *target = program, *option = NULL;
    bool script = length > 2 && contents[0] == '#' && contents[1] == '!';
    if (script) {
        char *end = memchr(contents, '\n', (size_t)length);
        if (!end) return original_launch(replace, search, pid, file, actions, attributes, argv, envp);
        *end = 0;
        char *start = contents + 2;
        while (*start == ' ' || *start == '\t') start++;
        char *argument = start;
        while (*argument && *argument != ' ' && *argument != '\t') argument++;
        if (*argument) {
            *argument++ = 0;
            while (*argument == ' ' || *argument == '\t') argument++;
            char *last = argument + strlen(argument);
            while (last > argument && (last[-1] == ' ' || last[-1] == '\t' || last[-1] == '\r')) *--last = 0;
            if (*argument) option = argument;
        }
        if (!strncmp(start, "/bin/", 5) || !strncmp(start, "/usr/bin/", 9)) {
            const char *name = strrchr(start, '/') + 1;
            if (snprintf(interpreter, sizeof(interpreter), "%s/bin/%s", prefix(), name) >= (int)sizeof(interpreter)) return ENAMETOOLONG;
        } else if (!absolute_program(start, interpreter)) return original_launch(replace, search, pid, file, actions, attributes, argv, envp);
        target = interpreter;
        length = header(target, interpreter_contents, sizeof(interpreter_contents));
        if (!elf(interpreter_contents, length)) return original_launch(replace, search, pid, file, actions, attributes, argv, envp);
    } else if (!elf(contents, length)) return original_launch(replace, search, pid, file, actions, attributes, argv, envp);
    if (!realpath(target, canonical_target) || !private_program(canonical_target))
        return original_launch(replace, search, pid, file, actions, attributes, argv, envp);
    struct stat state;
    if (stat(program, &state) || !(state.st_mode & 0111)) return EACCES;
    size_t count = 0;
    while (argv && argv[count]) count++;
    char **arguments = calloc(count + 5, sizeof(char *));
    if (!arguments) return ENOMEM;
    size_t used = 0;
    arguments[used++] = CODEX_SYSTEM_LINKER;
    arguments[used++] = (char *)target;
    if (script) {
        if (option) arguments[used++] = (char *)option;
        arguments[used++] = program;
    }
    for (size_t i = 1; i < count; i++) arguments[used++] = argv[i];
    char **environment = child_environment(envp, canonical_target);
    if (!environment) { free(arguments); return ENOMEM; }
    int result;
    if (replace) {
        syscall(SYS_execve, CODEX_SYSTEM_LINKER, arguments, environment);
        result = errno;
    } else {
        spawn_fn direct = (spawn_fn)dlsym(RTLD_NEXT, "posix_spawn");
        result = direct ? direct(pid, CODEX_SYSTEM_LINKER, actions, attributes, arguments, environment) : ENOSYS;
    }
    free_environment(environment);
    free(arguments);
    return result;
}

int posix_spawn(pid_t *pid, const char *file, const posix_spawn_file_actions_t *actions,
                const posix_spawnattr_t *attributes, char *const argv[], char *const envp[]) {
    return launch(false, false, pid, file, actions, attributes, argv, envp);
}

int posix_spawnp(pid_t *pid, const char *file, const posix_spawn_file_actions_t *actions,
                 const posix_spawnattr_t *attributes, char *const argv[], char *const envp[]) {
    return launch(false, true, pid, file, actions, attributes, argv, envp);
}

int execve(const char *file, char *const argv[], char *const envp[]) {
    errno = launch(true, false, NULL, file, NULL, NULL, argv, envp);
    return -1;
}

int execvpe(const char *file, char *const argv[], char *const envp[]) {
    errno = launch(true, true, NULL, file, NULL, NULL, argv, envp);
    return -1;
}

int execv(const char *file, char *const argv[]) { return execve(file, argv, environ); }
int execvp(const char *file, char *const argv[]) { return execvpe(file, argv, environ); }
