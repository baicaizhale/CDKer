package org.baicaizhale.CDKer;

import org.baicaizhale.CDKer.command.MainCommandExecutor;
import org.baicaizhale.CDKer.http.HttpAdminService;
import org.baicaizhale.CDKer.library.LibraryManager;
import org.baicaizhale.CDKer.library.LibrarySet;
import org.baicaizhale.CDKer.listener.PlayerJoinListener;
import org.baicaizhale.CDKer.manager.ConfigurationManager;
import org.baicaizhale.CDKer.database.DatabaseManager;
import org.baicaizhale.CDKer.database.CdkRecordDao;
import org.baicaizhale.CDKer.database.CdkLogDao;
import org.baicaizhale.CDKer.database.PendingSequenceDao;
import org.bukkit.plugin.java.JavaPlugin;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.SimplePie;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

public class CDKer extends JavaPlugin {
    private ConfigurationManager configurationManager;
    private DatabaseManager databaseManager;
    private CdkRecordDao cdkRecordDao;
    private CdkLogDao cdkLogDao;
    private PendingSequenceDao pendingSequenceDao;
    private LibraryManager libraryManager;
    private HttpAdminService httpAdminService;
    private volatile WatchService watcher;
    private volatile Thread watchThread;
    private volatile boolean disabling = false;
    private long lastReloadTime = 0L; // 新增：记录上次重载时间

    @Override
    public void onEnable() {
        saveDefaultConfig();

        // 初始化配置管理器
        configurationManager = new ConfigurationManager(this);
        configurationManager.loadAllConfigs();

        // HTTP 服务依赖（Undertow）改为后台异步下载，避免首次开服时逐个下载阻塞主线程；
        // 下载完成后再回到主线程启动 HTTP 服务。下载失败不禁用插件，仅 HTTP 接口不可用。
        libraryManager = new LibraryManager(this);

        // 初始化数据库
        try {
            databaseManager = new DatabaseManager(this);
            cdkRecordDao = new CdkRecordDao(databaseManager);
            cdkLogDao = new CdkLogDao(databaseManager);
            pendingSequenceDao = new PendingSequenceDao(databaseManager);
        } catch (Exception e) {
            getLogger().severe("初始化数据库失败，插件将被禁用: " + e.getMessage());
            e.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // 注册命令
        MainCommandExecutor mainCommandExecutor = new MainCommandExecutor(this);
        getCommand("cdk").setExecutor(mainCommandExecutor);
        getCommand("cdk").setTabCompleter(mainCommandExecutor);

        // 注册监听器：玩家上线时恢复挂起的 CDK 剩余命令序列（sleep 等待期间离线/重启的场景）
        getServer().getPluginManager().registerEvents(
                new PlayerJoinListener(this, mainCommandExecutor.getUseExecutor()), this);

        // 启动 HTTP 管理接口（默认关闭）：依赖准备放到后台线程
        httpAdminService = new HttpAdminService(this, libraryManager);
        startHttpAdminAsync();

        // 启动文件监听
        startWatchingConfigs();

        // bStats
        int pluginId = 28557; // bStats id
        Metrics metrics = new Metrics(this, pluginId);
        metrics.addCustomChart(
            new SimplePie("chart_id", () -> "My value")
        );

        getLogger().info("CDKer plugin has been enabled!");
    }

    @Override
    public void onDisable() {
        disabling = true;
        // 停止 HTTP 管理接口
        if (httpAdminService != null) {
            httpAdminService.stop();
        }

        // 停止文件监听
        stopWatchingConfigs();

        // 保存配置
        if (databaseManager != null) {
            databaseManager.close();
        }
        getLogger().info("CDKer plugin has been disabled!");
    }

    /**
     * 后台准备 HTTP 依赖并启动服务，全程不占用主线程，避免首次开服因下载 jar 卡顿。
     * 只有配置确实启用了 HTTP 接口时才下载依赖。
     */
    private void startHttpAdminAsync() {
        if (!libraryManager.isHttpAdminEnabled(getConfig())) {
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                libraryManager.ensure(LibrarySet.UNDERTOW);
            } catch (RuntimeException e) {
                getLogger().severe("后台准备 HTTP 服务依赖失败，HTTP 接口将不可用: " + e.getMessage());
                return;
            }
            if (disabling || !isEnabled()) {
                return;
            }
            // 依赖就绪后回到主线程启动服务（Undertow 绑定端口本身很快，不阻塞开服）
            getServer().getScheduler().runTask(this, () -> {
                if (disabling || !isEnabled()) {
                    return;
                }
                try {
                    httpAdminService.start();
                } catch (RuntimeException e) {
                    getLogger().severe("启动 HTTP 管理接口失败: " + e.getMessage());
                }
            });
        }, "CDKer-HTTP-LibraryLoader");
        thread.setDaemon(true);
        thread.start();
    }

    public ConfigurationManager getConfigurationManager() {
        return configurationManager;
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public CdkRecordDao getCdkRecordDao() {
        return cdkRecordDao;
    }

    public CdkLogDao getCdkLogDao() {
        return cdkLogDao;
    }

    public PendingSequenceDao getPendingSequenceDao() {
        return pendingSequenceDao;
    }

    public HttpAdminService getHttpAdminService() {
        return httpAdminService;
    }

    /**
     * 启动配置文件监听服务。
     */
    private void startWatchingConfigs() {
        try {
            watcher = FileSystems.getDefault().newWatchService();
            Path dataFolderPath = this.getDataFolder().toPath();
            registerRecursive(dataFolderPath);

            watchThread = new Thread(() -> {
                WatchKey key;
                while (true) {
                    try {
                        key = watcher.take();
                    } catch (InterruptedException e) {
                        getLogger().info("配置文件监听线程已中断。");
                        return;
                    }

                    for (WatchEvent<?> event : key.pollEvents()) {
                        WatchEvent.Kind<?> kind = event.kind();

                        if (kind == StandardWatchEventKinds.OVERFLOW) {
                            continue;
                        }

                        // 确保事件是关于文件的修改或创建
                        Path changed = (Path) event.context();
                        if (changed.toString().endsWith(".yml")) {
                            long currentTime = System.currentTimeMillis();
                            // 仅当变更的文件是 config.yml 或语言文件时才触发重载
                            String changedFileName = changed.getFileName().toString();
                            getLogger().info("文件变更检测: 文件名 = " + changedFileName + ", 是否为配置/语言文件 = " + ("config.yml".equals(changedFileName) || changedFileName.startsWith("lang_")));
                            if (("config.yml".equals(changedFileName) || changedFileName.startsWith("lang_")) && currentTime - lastReloadTime > 500) { // 500毫秒内只重载一次
                                getLogger().info("检测到配置文件变更: " + changed.getFileName() + "，正在重新加载...");
                                // Bukkit 配置对象非线程安全，必须在主线程重载
                                getServer().getScheduler().runTask(this, () -> configurationManager.reloadAllConfigs());
                                lastReloadTime = currentTime;
                            }
                            // 移除 break; 语句，让所有事件都被处理，但通过时间戳控制重载频率
                        }
                    }

                    boolean valid = key.reset();
                    if (!valid) {
                        getLogger().warning("配置文件监听键已失效，停止监听。");
                        break;
                    }
                }
            }, "CDKer-配置监听");
            watchThread.start();
            getLogger().info("已启动配置文件变更监听。");
        } catch (IOException e) {
            getLogger().severe("启动配置文件监听失败: " + e.getMessage());
        }
    }

    /**
     * 递归注册目录监听。
     */
    private void registerRecursive(Path path) throws IOException {
        // 注册当前目录
        path.register(watcher, 
            StandardWatchEventKinds.ENTRY_CREATE,
            StandardWatchEventKinds.ENTRY_MODIFY,
            StandardWatchEventKinds.ENTRY_DELETE);

        // 递归注册子目录
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(path)) {
            for (Path child : ds) {
                if (Files.isDirectory(child)) {
                    registerRecursive(child);
                }
            }
        }
    }

    /**
     * 停止配置文件监听服务。
     */
    private void stopWatchingConfigs() {
        if (watchThread != null) {
            watchThread.interrupt();
            try {
                watchThread.join(TimeUnit.SECONDS.toMillis(5));
            } catch (InterruptedException e) {
                getLogger().warning("中断配置文件监听线程时出错: " + e.getMessage());
            }
        }
        if (watcher != null) {
            try {
                watcher.close();
            } catch (IOException e) {
                getLogger().warning("关闭配置文件监听服务时出错: " + e.getMessage());
            }
        }
    }
}