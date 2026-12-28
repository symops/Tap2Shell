#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static char **to_argv(JNIEnv *env, jobjectArray a) {
    jsize n = (*env)->GetArrayLength(env, a);
    char **r = calloc((size_t) n + 1, sizeof(char *));
    if (!r) return NULL;
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring) (*env)->GetObjectArrayElement(env, a, i);
        const char *c = (*env)->GetStringUTFChars(env, s, NULL);
        if (c) { r[i] = strdup(c); (*env)->ReleaseStringUTFChars(env, s, c); }
        (*env)->DeleteLocalRef(env, s);
    }
    return r;
}
static void free_argv(char **a) { if (a) { for (char **p = a; *p; p++) free(*p); free(a); } }

/* Returns {fd, pid} or {-errno, 0}. */
JNIEXPORT jintArray JNICALL Java_com_symo_tap2shell_transport_pty_PtyNative_spawn(
        JNIEnv *env, jclass cls, jobjectArray jargv, jobjectArray jenv, jstring jcwd,
        jint cols, jint rows, jint w, jint h) {
    (void) cls;
    jint out[2] = {0, 0};
    char name[64];
    /* All memory is allocated before fork(): malloc is unsafe in the child of a multithreaded process. */
    char **argv = to_argv(env, jargv), **envp = to_argv(env, jenv);
    const char *cwd = (*env)->GetStringUTFChars(env, jcwd, NULL);
    int fd = open("/dev/ptmx", O_RDWR | O_CLOEXEC);
    if (!argv || !envp || !cwd || fd < 0 || grantpt(fd) || unlockpt(fd) || ptsname_r(fd, name, sizeof name)) {
        out[0] = errno ? -errno : -ENOMEM;
        if (fd >= 0) close(fd);
    } else {
        struct termios t;
        tcgetattr(fd, &t);
        t.c_iflag |= IUTF8;
        t.c_iflag &= ~(tcflag_t) (IXON | IXOFF);
        tcsetattr(fd, TCSANOW, &t);
        struct winsize ws = {(unsigned short) rows, (unsigned short) cols, (unsigned short) w, (unsigned short) h};
        ioctl(fd, TIOCSWINSZ, &ws);
        pid_t pid = fork();
        if (pid < 0) {
            out[0] = -errno;
            close(fd);
        } else if (pid == 0) {
            sigset_t all;
            sigfillset(&all);
            sigprocmask(SIG_UNBLOCK, &all, NULL);
            signal(SIGPIPE, SIG_DFL);
            setsid();
            int pts = open(name, O_RDWR);
            if (pts < 0) _exit(126);
            dup2(pts, 0); dup2(pts, 1); dup2(pts, 2);
            for (int i = 3; i < 1024; i++) close(i);
            if (chdir(cwd)) { /* stay in the current directory */ }
            execve(argv[0], argv, envp);
            _exit(127);
        } else {
            out[0] = fd;
            out[1] = pid;
        }
    }
    if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
    free_argv(argv); free_argv(envp);
    jintArray r = (*env)->NewIntArray(env, 2);
    if (r) (*env)->SetIntArrayRegion(env, r, 0, 2, out);
    return r;
}

JNIEXPORT void JNICALL Java_com_symo_tap2shell_transport_pty_PtyNative_resize(
        JNIEnv *env, jclass cls, jint fd, jint cols, jint rows, jint w, jint h) {
    (void) env; (void) cls;
    struct winsize ws = {(unsigned short) rows, (unsigned short) cols, (unsigned short) w, (unsigned short) h};
    ioctl(fd, TIOCSWINSZ, &ws);
}

JNIEXPORT jint JNICALL Java_com_symo_tap2shell_transport_pty_PtyNative_waitFor(JNIEnv *env, jclass cls, jint pid) {
    (void) env; (void) cls;
    int st;
    while (waitpid(pid, &st, 0) < 0) if (errno != EINTR) return -1;
    return WIFEXITED(st) ? WEXITSTATUS(st) : 128 + WTERMSIG(st);
}
