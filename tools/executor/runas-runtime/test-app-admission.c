/* Host-only rejection/receipt regressions. Never launches an Android session. */
#define _GNU_SOURCE
#include <assert.h>
#include "../shizuku-service/transport/src/main/cpp/app-spawn.c"

static struct app_identity ordinary(void) {
    struct app_identity value = {0};
    value.real = value.effective = value.saved = 10273;
    value.greal = value.geffective = value.gsaved = 10273;
    value.seccomp = 2;
    return value;
}
static void refuses(struct app_identity value, const char *reason, int expected_error) {
    int error = -1;
    assert(strcmp(identity_refusal(10273, &value, &error), reason) == 0);
    assert(error == expected_error);
}
int main(void) {
    int error = -1;
    for (int seccomp = 0; seccomp <= 2; seccomp += 2) {
        for (int nnp = 0; nnp <= 1; ++nnp) {
            struct app_identity value = ordinary();
            value.seccomp = seccomp; value.no_new_privs = nnp;
            assert(identity_refusal(10273, &value, &error) == NULL && error == 0);
            char receipt[4]; snprintf(receipt, sizeof(receipt), "%d:%d", seccomp, nnp);
            assert(codex_app_state_matches(receipt, seccomp, nnp));
            assert(!codex_app_state_matches(receipt, 2 - seccomp, nnp));
            assert(!codex_app_state_matches(receipt, seccomp, 1 - nnp));
        }
    }
    const char *bad[] = {NULL, "", "0", "0:", "2:0\n", "02:0", "2:00", "1:0", "0:2"};
    for (size_t i = 0; i < sizeof(bad) / sizeof(*bad); ++i) assert(!codex_app_state_matches(bad[i], 2, 0));
    struct app_identity value = ordinary(); value.saved = 0; refuses(value, "uid_mismatch", 0);
    value = ordinary(); value.geffective = 0; refuses(value, "gid_mismatch", 0);
    value = ordinary(); value.seccomp = 1; refuses(value, "seccomp_unsupported", 0);
    value = ordinary(); value.no_new_privs = 2; refuses(value, "no_new_privs_unsupported", 0);
    value = ordinary(); value.seccomp = -1; value.seccomp_error = EINVAL; refuses(value, "seccomp_unavailable", EINVAL);
    value = ordinary(); value.nnp_error = ENOSYS; refuses(value, "no_new_privs_unavailable", ENOSYS);
    value = ordinary(); value.uid_error = EPERM; refuses(value, "uid_unavailable", EPERM);
    value = ordinary(); value.gid_error = EACCES; refuses(value, "gid_unavailable", EACCES);
    value = ordinary(); value.cap_error = EPERM; refuses(value, "capabilities_unavailable", EPERM);
    for (int i = 0; i < 2; ++i) {
        value = ordinary(); value.capabilities[i].permitted = 1; refuses(value, "capabilities_present", 0);
        value = ordinary(); value.capabilities[i].effective = 1; refuses(value, "capabilities_present", 0);
        value = ordinary(); value.capabilities[i].inheritable = 1; refuses(value, "capabilities_present", 0);
    }
    puts("PASS: app identity guards, exact receipts and syscall errors (host only)");
    return 0;
}
