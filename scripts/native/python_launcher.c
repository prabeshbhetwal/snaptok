/* SPDX-License-Identifier: GPL-3.0-only */
#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <sys/wait.h>
#include <unistd.h>

/* CPython's stable ABI. The launcher can also be rebuilt against a staged libpython. */
extern int Py_BytesMain(int argc, char **argv);

static volatile sig_atomic_t child_group;

static void terminate_process_group(int signal_number)
{
    /* Only our child and its helpers are members. Never signal the caller's group. */
    if (child_group > 1) kill(-child_group, SIGKILL);
    _exit(128 + signal_number);
}

int main(int argc, char **argv)
{
    sigset_t termination;
    struct sigaction action = {.sa_handler = terminate_process_group};

    sigemptyset(&termination);
    sigaddset(&termination, SIGTERM);
    sigemptyset(&action.sa_mask);

    if (sigprocmask(SIG_BLOCK, &termination, NULL) == -1) {
        perror("SnapTok Python process group setup");
        return 125;
    }

    int ready[2];
    if (pipe(ready) == -1) return 125;
    pid_t child = fork();
    if (child == -1) return 125;
    if (child == 0) {
        close(ready[0]);
        if (setpgid(0, 0) == -1 || write(ready[1], "1", 1) != 1) return 125;
        close(ready[1]);
        if (sigprocmask(SIG_UNBLOCK, &termination, NULL) == -1) return 125;
        return Py_BytesMain(argc, argv);
    }

    /* Do not signal a group before it exists, or race a short-lived child's setpgid. */
    close(ready[1]);
    char established;
    ssize_t count;
    do {
        count = read(ready[0], &established, 1);
    } while (count == -1 && errno == EINTR);
    close(ready[0]);
    if (count != 1) return 125;
    child_group = child;
    if (sigaction(SIGTERM, &action, NULL) == -1 ||
        sigprocmask(SIG_UNBLOCK, &termination, NULL) == -1) {
        kill(child, SIGKILL);
        kill(-child, SIGKILL);
        return 125;
    }
    /* Keep the PID reserved until every remaining helper has been signalled, even on a Python crash. */
    siginfo_t info = {0};
    int result;
    do {
        result = waitid(P_PID, (id_t)child, &info, WEXITED | WNOWAIT);
    } while (result == -1 && errno == EINTR);
    if (result == -1) return 125;
    kill(-child, SIGKILL);
    child_group = 0;
    while (waitpid(child, NULL, 0) == -1 && errno == EINTR) {}
    return info.si_code == CLD_EXITED ? info.si_status : 128 + info.si_status;
}
