/* SPDX-License-Identifier: GPL-3.0-only */
#include <Python.h>

#include <signal.h>
#include <stdio.h>
#include <unistd.h>

static void terminate_process_group(int signal_number)
{
    /* The launcher has its own group. FFmpeg and QuickJS inherit it. */
    kill(0, SIGKILL);
    _exit(128 + signal_number);
}

int main(int argc, char **argv)
{
    sigset_t termination;
    struct sigaction action = {.sa_handler = terminate_process_group};

    sigemptyset(&termination);
    sigaddset(&termination, SIGTERM);
    sigemptyset(&action.sa_mask);

    if (sigprocmask(SIG_BLOCK, &termination, NULL) == -1 ||
        setpgid(0, 0) == -1 ||
        sigaction(SIGTERM, &action, NULL) == -1 ||
        sigprocmask(SIG_UNBLOCK, &termination, NULL) == -1) {
        perror("SnapTok Python process group setup");
        return 125;
    }

    return Py_BytesMain(argc, argv);
}
