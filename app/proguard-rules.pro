# kotlinx.serialization ships its own conditional R8 consumer rules.
# The Xposed entry class is referenced only by META-INF/xposed/java_init.list,
# which R8 cannot see, so keep it (and its no-arg constructor) by name.
-keep class io.github.tophtab.lspstore.LspStoreModule {
    <init>();
}
# Shizuku binds this UserService via reflection in a privileged remote process.
-keep class io.github.tophtab.lspstore.data.install.ShizukuInstallerService { *; }
