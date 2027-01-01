package io.github.tophtab.lspstore.data.install;

import android.os.ParcelFileDescriptor;

interface IShizukuInstallerService {
    void destroy() = 16777114; // Destroy method defined by Shizuku server
    String install(in ParcelFileDescriptor apkFd, long size, int userId) = 1;
    String uninstall(String packageName, int userId) = 2;
}
