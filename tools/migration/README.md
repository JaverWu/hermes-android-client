# 在手机内迁移旧版 Hermes

用于同一设备、同一 Android 用户下的本项目旧版调试安装。旧版包名为 `com.hermes.chat`，需要 Android 系统正常允许对该包使用 `run-as`。没有该能力时脚本会退出。不得用来覆盖其他来源的应用。

1. 用 JDK 17 运行 `./gradlew assembleRelease`。准备 Android SDK 36、Build Tools 35.0.0、Python 3、adb 和一份自己的签名密钥。密钥库和密码文件保存在工程外，妥善保管。
2. 向当前终端设置 `ANDROID_HOME`、`HERMES_KEYSTORE`、`HERMES_ALIAS`、`HERMES_PASSWORD_FILE`。后三项分别是密钥库路径、别名和只含密码的本地文件路径。脚本按密钥库密码与私钥密码一致处理。
3. 运行 `bash tools/migration/package.sh`。生成目录为 `app/build/distribution/Hermes`。同一密钥签署两个阶段，安装工具内含每份 APK 的 SHA-256。
4. 在 Mac 连接唯一一台经本人授权的 USB 手机，解锁，等旧版任务结束，执行 `安装并迁移.command`。先安装无代码的 Hermes Transfer，再原位更新到同包名的正式版。Android 10 使用单独的兼容清单，预声明联网权限以便系统正确分配更新后的网络权限。

脚本只在手机 shell 中把旧版的配置、SQLite 主库和日志、旧版附件送入新版私有 `no_backup/legacy` 目录。应用在读取副本时做 SQLite 检查、事务导入和行数核对，并将连接信息用 Android Keystore 密钥重新封装。写入迁移回执后清理副本。只要已有正式版，脚本就跳过复制，避免覆盖记录。中途取消第二次安装时应保持设备在自己控制下，尽快再次执行原工具完成更新。

系统会暂停空闲的旧版进程。没有卸载、清数据、root、导出到电脑或共享存储的步骤。历史中的旧审批只供查看。迁移是一次性的，本机的新旧应用随后各自独立。
