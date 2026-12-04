/* Observations from the actual Android launching thread. No code here changes
 * seccomp or no_new_privs; the receipt only pins their values across exec. */
#ifndef CODEX_APP_INHERITED_STATE_H
#define CODEX_APP_INHERITED_STATE_H

#define CODEX_APP_STATE_ENV "CODEX_APP_INHERITED_STATE"

static inline int codex_app_state_supported(int seccomp, int no_new_privs) {
    return (seccomp == 0 || seccomp == 2) && (no_new_privs == 0 || no_new_privs == 1);
}

static inline int codex_app_state_matches(const char *receipt, int seccomp, int no_new_privs) {
    return receipt && codex_app_state_supported(seccomp, no_new_privs)
        && receipt[0] == '0' + seccomp && receipt[1] == ':'
        && receipt[2] == '0' + no_new_privs && receipt[3] == '\0';
}

#endif
