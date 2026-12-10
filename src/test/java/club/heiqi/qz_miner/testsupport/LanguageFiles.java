package club.heiqi.qz_miner.testsupport;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import org.junit.Assert;

/** 按运行资源键读取语言文案，保留资源缺失、空值与本地化结果的实际验证。 */
public final class LanguageFiles {

    private LanguageFiles() {
    }

    /** 解析类路径语言资源（如 {@code assets/qz_miner/lang/en_US.lang}）；资源缺失即判失败。 */
    public static Properties read(String classpathResource) {
        InputStream stream = LanguageFiles.class.getClassLoader().getResourceAsStream(classpathResource);
        Assert.assertNotNull("语言资源必须存在: " + classpathResource, stream);
        return parse(stream, classpathResource);
    }

    /**
     * 解析任意输入流（UTF-8）；流由本方法关闭。
     *
     * <p>供「自己定位文件、缺失时 Assume 跳过」的调用方使用（定位策略留在调用方，
     * 解析口径仍然只有这一份）。</p>
     */
    public static Properties parse(InputStream stream, String label) {
        try {
            return load(new InputStreamReader(stream, StandardCharsets.UTF_8), label);
        } finally {
            closeQuietly(stream);
        }
    }

    /** Map 视图（键 → 文案原文）；顺序不保证（{@code Properties} 是哈希表），判定只用键与值。 */
    public static Map<String, String> asMap(Properties language) {
        Map<String, String> entries = new LinkedHashMap<String, String>();
        for (String name : language.stringPropertyNames()) {
            entries.put(name, language.getProperty(name));
        }
        return entries;
    }

    private static Properties load(Reader reader, String label) {
        Properties language = new Properties();
        try {
            language.load(reader);
        } catch (IOException failure) {
            throw new AssertionError("lang 解析失败: " + label, failure);
        } finally {
            closeQuietly(reader);
        }
        return language;
    }

    private static void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException ignored) {
            // 只读资源，关闭失败无后续影响
        }
    }
}
