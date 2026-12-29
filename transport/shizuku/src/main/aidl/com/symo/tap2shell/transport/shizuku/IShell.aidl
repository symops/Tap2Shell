package com.symo.tap2shell.transport.shizuku;

import android.os.ParcelFileDescriptor;

/** Runs with the permissions of Shizuku: adb or root. Shells are told apart by the id chosen by the app. */
interface IShell {
    /** The transaction code is set by Shizuku. */
    void destroy() = 16777114;
    /** Returns the output of the shell to read and its input to write. */
    ParcelFileDescriptor[] start(int id, String term, int cols, int rows, int width, int height) = 1;
    void resize(int id, int cols, int rows, int width, int height) = 2;
    /** Blocks until the shell ends and returns its exit code. */
    int waitFor(int id) = 3;
    void kill(int id) = 4;
}
