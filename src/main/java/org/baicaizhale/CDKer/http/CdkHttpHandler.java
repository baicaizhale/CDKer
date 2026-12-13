package org.baicaizhale.CDKer.http;

import org.baicaizhale.CDKer.CDKer;
import org.baicaizhale.CDKer.database.DbToYmlExporter;
import org.baicaizhale.CDKer.database.YmlToDbImporter;
import org.baicaizhale.CDKer.model.CdkLog;
import org.baicaizhale.CDKer.model.CdkRecord;
import org.baicaizhale.CDKer.util.CommandUtils;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** CDK 业务端点：创建 / 销毁 / 查询 / 列表 / 修改 / 加次数 / 日志 / 重载。 */
public final class CdkHttpHandler extends HttpSupport {

    private static final SimpleDateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    public CdkHttpHandler(CDKer plugin) {
        super(plugin);
    }

    public void handleHealth(Exchange ex) throws IOException {
        execute(ex, "health", exchange -> {
            Map<String, Object> result = payload("success");
            result.put("plugin", plugin.getName());
            result.put("version", plugin.getDescription().getVersion());
            sendJson(exchange, 200, result);
        });
    }

    public void handleCreate(Exchange ex) throws IOException {
        execute(ex, "create", exchange -> {
            int amount = requiredInt(exchange, "amount");
            if (amount <= 0 || amount > 100) {
                throw new IllegalArgumentException("amount must be between 1 and 100");
            }
            String commandsRaw = required(exchange, "commands");
            List<String> commands = CommandUtils.parseCommands(commandsRaw);
            if (commands.isEmpty()) {
                throw new IllegalArgumentException("commands must not be empty");
            }
            String invalidSleep = CommandUtils.findInvalidSleepCommand(commands);
            if (invalidSleep != null) {
                throw new IllegalArgumentException("Invalid sleep command: " + invalidSleep);
            }

            int uses = intOr(exchange, "uses", plugin.getConfig().getInt("cdk.default-uses", 1));
            if (uses != -1 && uses <= 0) {
                throw new IllegalArgumentException("uses must be -1 or a positive integer");
            }
            String note = orEmpty(query(exchange, "note"));
            String expire = orEmpty(query(exchange, "expire"));
            if (expire.isEmpty()) {
                expire = "forever";
            }
            if (!CommandUtils.isValidExpireTime(expire)) {
                throw new IllegalArgumentException("Invalid expire time: " + expire);
            }
            String type = orEmpty(query(exchange, "type"));
            boolean multi = boolQuery(exchange, "multi", false);

            String charset = plugin.getConfig().getString(
                    "cdk.charset", "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789");
            int length = plugin.getConfig().getInt("cdk.length", 12);
            List<String> codes = new ArrayList<>();
            for (int i = 0; i < amount; i++) {
                String code = CommandUtils.generateCdkCode(charset, length);
                plugin.getCdkRecordDao().createCdk(
                        new CdkRecord(code, uses, commands, expire, note, type, multi));
                codes.add(code);
            }

            Map<String, Object> result = payload("success");
            result.put("amount", amount);
            result.put("codes", codes);
            result.put("uses", uses);
            result.put("expire", expire);
            result.put("type", type);
            sendJson(exchange, 200, result);
        });
    }

    public void handleDelete(Exchange ex) throws IOException {
        execute(ex, "delete", exchange -> {
            CdkRecord record = findRecord(exchange);
            if (record == null) {
                sendJson(exchange, 404, "failure", "CDK not found");
                return;
            }
            plugin.getCdkRecordDao().deleteCdk(record.getCdkCode());
            Map<String, Object> result = payload("success");
            result.put("deleted", record.getCdkCode());
            result.put("id", record.getId());
            sendJson(exchange, 200, result);
        });
    }

    public void handleQuery(Exchange ex) throws IOException {
        execute(ex, "query", exchange -> {
            CdkRecord record = findRecord(exchange);
            if (record == null) {
                sendJson(exchange, 404, "failure", "CDK not found");
                return;
            }
            Map<String, Object> result = recordJson(record);
            result.put("status", "success");
            sendJson(exchange, 200, result);
        });
    }

    public void handleList(Exchange ex) throws IOException {
        execute(ex, "list", exchange -> {
            int page = Math.max(1, intOr(exchange, "page", 1));
            int perPage = Math.max(1, Math.min(100, intOr(exchange, "per-page", 10)));
            String type = orEmpty(query(exchange, "type"));
            int total = plugin.getCdkRecordDao().countCdks(type.isEmpty() ? null : type);
            int totalPages = (int) Math.ceil((double) total / perPage);
            if (totalPages > 0 && page > totalPages) {
                page = totalPages;
            }

            List<Map<String, Object>> records = new ArrayList<>();
            for (CdkRecord record : plugin.getCdkRecordDao().getCdksPage(
                    page, perPage, type.isEmpty() ? null : type)) {
                records.add(recordJson(record));
            }
            Map<String, Object> result = payload("success");
            result.put("page", page);
            result.put("perPage", perPage);
            result.put("total", total);
            result.put("totalPages", totalPages);
            result.put("records", records);
            sendJson(exchange, 200, result);
        });
    }

    public void handleSet(Exchange ex) throws IOException {
        execute(ex, "set", exchange -> {
            CdkRecord record = findRecord(exchange);
            if (record == null) {
                sendJson(exchange, 404, "failure", "CDK not found");
                return;
            }
            String property = required(exchange, "property").toLowerCase();
            String value = orEmpty(query(exchange, "value"));
            if ("remaining_uses".equals(property)) {
                int uses;
                try {
                    uses = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid number: value");
                }
                if (uses != -1 && uses <= 0) {
                    throw new IllegalArgumentException("uses must be -1 or a positive integer");
                }
                // 次数用独立 SQL 更新，不整行写回，避免覆盖期间发生的兑换
                plugin.getCdkRecordDao().setRemainingUses(record.getCdkCode(), uses);
            } else {
                switch (property) {
                    case "commands" -> {
                        List<String> commands = CommandUtils.parseCommands(value);
                        String invalid = CommandUtils.findInvalidSleepCommand(commands);
                        if (invalid != null) {
                            throw new IllegalArgumentException("Invalid sleep command: " + invalid);
                        }
                        record.setCommands(commands);
                    }
                    case "expire_time" -> {
                        if (!CommandUtils.isValidExpireTime(value)) {
                            throw new IllegalArgumentException("Invalid expire time: " + value);
                        }
                        record.setExpireTime(value);
                    }
                    case "note" -> record.setNote(value);
                    case "cdk_type" -> record.setCdkType(value);
                    case "per_player_multiple" -> record.setPerPlayerMultiple(Boolean.parseBoolean(value));
                    default -> throw new IllegalArgumentException("Unknown property: " + property);
                }
                // 只写元数据列，不碰 remaining_uses
                plugin.getCdkRecordDao().updateCdkMetadata(record);
            }
            Map<String, Object> result = payload("success");
            result.put("code", record.getCdkCode());
            result.put("property", property);
            result.put("value", value);
            sendJson(exchange, 200, result);
        });
    }

    public void handleAdd(Exchange ex) throws IOException {
        execute(ex, "add", exchange -> {
            CdkRecord record = findRecord(exchange);
            if (record == null) {
                sendJson(exchange, 404, "failure", "CDK not found");
                return;
            }
            int amount = requiredInt(exchange, "amount");
            if (amount <= 0) {
                throw new IllegalArgumentException("amount must be positive");
            }
            // 原子加次数：只在非无限（-1）时生效，SQL 内完成，整行其它列不受影响，
            // 也不会覆盖期间发生的兑换；随后重读以返回准确的最新次数。
            plugin.getCdkRecordDao().addUses(record.getCdkCode(), amount);
            CdkRecord fresh = plugin.getCdkRecordDao().getCdkByCode(record.getCdkCode());
            Map<String, Object> result = payload("success");
            result.put("code", record.getCdkCode());
            result.put("remainingUses", fresh == null ? record.getRemainingUses() : fresh.getRemainingUses());
            sendJson(exchange, 200, result);
        });
    }

    public void handleLogs(Exchange ex) throws IOException {
        execute(ex, "logs", exchange -> {
            int page = Math.max(1, intOr(exchange, "page", 1));
            int perPage = Math.max(1, Math.min(100, intOr(exchange, "per-page", 10)));
            String filterField = null;
            String filterValue = null;
            for (String field : new String[]{"player", "uuid", "type"}) {
                String value = query(exchange, field);
                if (value != null && !value.isBlank()) {
                    filterField = field;
                    filterValue = value.trim();
                    break;
                }
            }
            int total = plugin.getCdkLogDao().countLogs(filterField, filterValue);
            int totalPages = (int) Math.ceil((double) total / perPage);
            if (totalPages > 0 && page > totalPages) {
                page = totalPages;
            }
            List<Map<String, Object>> logs = new ArrayList<>();
            for (CdkLog log : plugin.getCdkLogDao().getLogsPage(
                    page, perPage, filterField, filterValue)) {
                logs.add(logJson(log));
            }
            Map<String, Object> result = payload("success");
            result.put("page", page);
            result.put("perPage", perPage);
            result.put("total", total);
            result.put("totalPages", totalPages);
            result.put("logs", logs);
            sendJson(exchange, 200, result);
        });
    }

    public void handleReload(Exchange ex) throws IOException {
        execute(ex, "reload", exchange -> {
            runOnMain(() -> plugin.getConfigurationManager().reloadAllConfigs());
            Map<String, Object> result = payload("success");
            result.put("note", "HTTP settings (host/port/token) require a server restart to apply");
            sendJson(exchange, 200, result);
        });
    }

    public void handleDeleteAll(Exchange ex) throws IOException {
        execute(ex, "delete-all", exchange -> {
            int count = plugin.getCdkRecordDao().countCdks(null);
            plugin.getCdkRecordDao().deleteAllCdks();
            Map<String, Object> result = payload("success");
            result.put("deleted", count);
            sendJson(exchange, 200, result);
        });
    }

    public void handleExport(Exchange ex) throws IOException {
        execute(ex, "export", exchange -> {
            String name = orEmpty(query(exchange, "file"));
            if (name.isEmpty()) {
                name = "cdks.yml";
            }
            File file = resolveFile(name);
            new DbToYmlExporter(plugin, plugin.getCdkRecordDao()).exportToYml(file);
            Map<String, Object> result = payload("success");
            result.put("file", name);
            result.put("exported", plugin.getCdkRecordDao().countCdks(null));
            sendJson(exchange, 200, result);
        });
    }

    public void handleImport(Exchange ex) throws IOException {
        execute(ex, "import", exchange -> {
            String name = required(exchange, "file");
            File file = resolveFile(name);
            boolean replace = boolQuery(exchange, "replace", false);
            if (replace && !interfaceEnabled("import-replace")) {
                sendJson(exchange, 403, "failure", "Import replace is disabled");
                return;
            }
            int imported = new YmlToDbImporter(plugin, plugin.getCdkRecordDao())
                    .importFromYml(file, replace);
            Map<String, Object> result = payload("success");
            result.put("file", name);
            result.put("imported", imported);
            result.put("replace", replace);
            sendJson(exchange, 200, result);
        });
    }

    /**
     * 只允许插件数据目录内的简单文件名，防止 query 参数越权读写任意路径；
     * 同时禁止把 CDK 数据写入/读自插件自身配置（config.yml、lang_*.yml）与数据库文件，
     * 避免导出覆盖配置导致数据库设置和 http-admin 配置丢失。
     */
    private File resolveFile(String name) {
        if (!name.matches("[A-Za-z0-9_.-]+") || name.contains("..")) {
            throw new IllegalArgumentException("Invalid file name: " + name);
        }
        if (isProtectedConfigFile(name)) {
            throw new IllegalArgumentException(
                    "Refusing to use a plugin config/database file: " + name);
        }
        File directory = plugin.getDataFolder().getAbsoluteFile();
        File file = new File(directory, name).getAbsoluteFile();
        if (!file.toPath().normalize().startsWith(directory.toPath().normalize())) {
            throw new IllegalArgumentException("Invalid file name: " + name);
        }
        return file;
    }

    /** 插件运行依赖的文件，不允许被导出覆盖或被当作 CDK 数据源导入。 */
    private static boolean isProtectedConfigFile(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.equals("config.yml")
                || lower.equals("database.yml")
                || lower.startsWith("lang_") && (lower.endsWith(".yml") || lower.endsWith(".yaml"))
                || lower.endsWith(".db")
                || lower.endsWith(".db-shm")
                || lower.endsWith(".db-wal");
    }

    private CdkRecord findRecord(Exchange ex) throws SQLException {
        String idRaw = query(ex, "id");
        String code = orEmpty(query(ex, "code"));
        if (code.isEmpty()) {
            code = orEmpty(query(ex, "cdk"));
        }
        if (idRaw != null && !idRaw.isBlank()) {
            int id;
            try {
                id = Integer.parseInt(idRaw.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid number: id");
            }
            return plugin.getCdkRecordDao().getCdkById(id);
        }
        if (!code.isEmpty()) {
            return plugin.getCdkRecordDao().getCdkByCode(code);
        }
        throw new IllegalArgumentException("Missing parameter: id or code");
    }

    private void runOnMain(Runnable task) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                task.run();
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for the server thread");
        }
        if (failure.get() != null) {
            throw new IllegalStateException(rootMsg(failure.get()));
        }
    }

    private static Map<String, Object> recordJson(CdkRecord record) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", record.getId());
        map.put("code", record.getCdkCode());
        map.put("uses", record.getRemainingUses());
        map.put("unlimited", record.getRemainingUses() == -1);
        map.put("commands", record.getCommands());
        map.put("expire", record.getExpireTime());
        map.put("note", record.getNote() == null ? "" : record.getNote());
        map.put("type", record.getCdkType() == null ? "" : record.getCdkType());
        map.put("perPlayerMultiple", record.isPerPlayerMultiple());
        map.put("created", record.getCreatedTime() == null ? null : DATE_FORMAT.format(record.getCreatedTime()));
        map.put("usable", record.canBeUsed());
        return map;
    }

    private static Map<String, Object> logJson(CdkLog log) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", log.getId());
        map.put("player", log.getPlayerName());
        map.put("uuid", log.getPlayerUUID());
        map.put("code", log.getCdkCode());
        map.put("type", log.getCdkType());
        map.put("commands", CommandUtils.parseCommands(
                log.getCommandsExecuted() == null ? "" : log.getCommandsExecuted()));
        map.put("time", log.getUseTime() == null ? null : DATE_FORMAT.format(log.getUseTime()));
        return map;
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
