package io.github.tophtab.lspstore.data.install;

import android.os.ParcelFileDescriptor;

interface IShizukuInstallerService {
    String install(in ParcelFileDescriptor apkFd, long size, int userId);
    String uninstall(String packageName, int userId);
    void destroy();
}
