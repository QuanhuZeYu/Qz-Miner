package club.heiqi.qz_miner.client.settings;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_miner.config.ConfigSemanticValidator;
import club.heiqi.qz_miner.config.QzMinerConfigSchema;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.settings.SettingsColors;

/** 保留原始输入的页面草稿；只有全量校验成功的不可变候选可以进入原提交入口。 */
public final class MinerSettingsDraft {
    private ConfigDocument baseline;
    private final MinerSettingsAccess access;
    private final Map<ConfigKey<?>, Object> edits = new LinkedHashMap<ConfigKey<?>, Object>();
    private final Map<ConfigKey<?>, String> numericInputs = new LinkedHashMap<ConfigKey<?>, String>();

    public MinerSettingsDraft(ConfigDocument baseline, MinerSettingsAccess access) {
        this.baseline = Objects.requireNonNull(baseline, "baseline");
        this.access = Objects.requireNonNull(access, "access");
    }

    public ConfigDocument baseline() { return baseline; }
    public MinerSettingsAccess access() { return access; }
    public Object value(ConfigKey<?> key) {
        if (numericInputs.containsKey(key)) {
            return numericInputs.get(key);
        }
        return edits.containsKey(key) ? edits.get(key) : baseline.get(key);
    }
    public boolean dirty() { return !edits.isEmpty(); }

    public void set(ConfigKey<?> key, Object rawValue) {
        if (!access.canEdit(key)) throw new IllegalStateException("此配置由服务器管理，只读: " + key.name());
        Object comparable = rawValue;
        if (key.defaultValue() instanceof Double && rawValue instanceof String) {
            numericInputs.put(key, (String) rawValue);
            try {
                comparable = number(key, (String) rawValue);
            } catch (IllegalArgumentException ignored) {
                // 非法输入保留在同一草稿，字段和提交共享错误。
            }
        } else {
            numericInputs.remove(key);
        }
        if (Objects.equals(baseline.get(key), comparable)) edits.remove(key);
        else edits.put(key, rawValue);
    }

    public Validation validate() {
        Map<String, String> errors = new LinkedHashMap<String, String>();
        Map<ConfigKey<?>, Object> typed = new LinkedHashMap<ConfigKey<?>, Object>();
        for (Map.Entry<ConfigKey<?>, Object> edit : edits.entrySet()) {
            ConfigKey<?> key = edit.getKey();
            try {
                if (!access.canEdit(key)) throw new IllegalStateException("服务器管理字段只读");
                Object raw = edit.getValue();
                Object value = key.defaultValue() instanceof Double && raw instanceof String
                        ? number(key, (String) raw) : raw;
                // withAll 使用正式 codec、范围和不可变快照；不复制类型/范围校验规则。
                ConfigDocument checked = baseline.withAll(Collections.singletonMap(key, value));
                typed.put(key, checked.get(key));
            } catch (IllegalArgumentException | IllegalStateException failure) {
                errors.put(key.name(), failure.getMessage());
            }
        }
        ConfigDocument candidate = null;
        if (errors.isEmpty()) {
            candidate = baseline.withAll(typed);
            ConfigSemanticValidator.ParseOutcome outcome = ConfigSemanticValidator.validate(candidate);
            errors.putAll(outcome.result.errors());
        }
        return new Validation(errors.isEmpty() ? candidate : null, typed, errors);
    }

    public boolean modified(ConfigKey<?> key) {
        return edits.containsKey(key);
    }

    /** 仅接受本页已成功提交的文档，不跟随其它入口覆盖草稿。 */
    public void committed(ConfigDocument document) {
        baseline = Objects.requireNonNull(document, "document");
        edits.clear();
        numericInputs.clear();
    }

    private static Double number(ConfigKey<?> key, String raw) {
        if (QzMinerConfigSchema.color(key)) {
            return Double.valueOf(SettingsColors.parseRgb(raw));
        }
        return Double.valueOf(raw);
    }

    public static final class Validation {
        public final ConfigDocument candidate;
        public final Map<ConfigKey<?>, Object> updates;
        public final Map<String, String> errors;

        Validation(ConfigDocument candidate, Map<ConfigKey<?>, Object> updates, Map<String, String> errors) {
            this.candidate = candidate;
            this.updates = Collections.unmodifiableMap(new LinkedHashMap<ConfigKey<?>, Object>(updates));
            this.errors = Collections.unmodifiableMap(new LinkedHashMap<String, String>(errors));
        }
        public boolean valid() { return candidate != null && errors.isEmpty(); }
    }
}
