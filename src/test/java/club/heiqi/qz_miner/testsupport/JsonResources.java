package club.heiqi.qz_miner.testsupport;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.Assert;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** 解析随制品发布的 JSON 清单，供客户端/服务端归属等资源验证使用。 */
public final class JsonResources {

    private JsonResources() {
    }

    /** 从类路径资源解析（UTF-8）；资源缺失或内容非法都判失败（构建产物缺失时必须吵）。 */
    public static JsonObject readResource(String resourcePath) {
        InputStream stream = JsonResources.class.getClassLoader().getResourceAsStream(resourcePath);
        Assert.assertNotNull("资源必须存在: " + resourcePath, stream);
        try {
            Reader reader = new InputStreamReader(stream, "UTF-8");
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[2048];
            int read;
            while ((read = reader.read(buffer)) >= 0) {
                text.append(buffer, 0, read);
            }
            return parse(text.toString(), resourcePath);
        } catch (IOException failure) {
            throw new AssertionError("读取资源失败: " + resourcePath, failure);
        } finally {
            try {
                stream.close();
            } catch (IOException ignored) {
                // 只读资源，关闭失败无后续影响
            }
        }
    }

    /** 解析 JSON 文本；{@code label} 用于失败消息（资源路径或清单名）。 */
    public static JsonObject parse(String json, String label) {
        try {
            return new JsonParser().parse(json).getAsJsonObject();
        } catch (RuntimeException failure) {
            throw new AssertionError("JSON 解析失败（必须是对象）: " + label, failure);
        }
    }

    /** 该键是否为数组（数组缺失即 false）。调用方据此把「清单必须声明该数组」显式钉住。 */
    public static boolean hasArray(JsonObject config, String arrayName) {
        return config.get(arrayName) instanceof JsonArray;
    }

    /** 字符串数组元素集合（保序去重）；数组缺失返回空集，元素非字符串判失败。 */
    public static Set<String> arrayEntrySet(JsonObject config, String arrayName) {
        Set<String> entries = new LinkedHashSet<String>();
        JsonArray array = arrayOf(config, arrayName);
        if (array == null) {
            return entries;
        }
        for (JsonElement entry : array) {
            entries.add(text(entry, arrayName));
        }
        return entries;
    }

    /**
     * 末段简单名集合（条目可带子包前缀，如 {@code client.X} 归一为 {@code X}）；
     * 数组缺失返回空集。归属判定的对象是「哪个类」，不是「写着哪种前缀」。
     */
    public static Set<String> simpleNameSet(JsonObject config, String arrayName) {
        Set<String> names = new LinkedHashSet<String>();
        for (String entry : arrayEntrySet(config, arrayName)) {
            int separator = entry.lastIndexOf('.');
            names.add(separator < 0 ? entry : entry.substring(separator + 1));
        }
        return names;
    }

    private static JsonArray arrayOf(JsonObject config, String arrayName) {
        JsonElement element = config.get(arrayName);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        Assert.assertTrue("mixin 清单的 " + arrayName + " 必须是数组: " + element, element instanceof JsonArray);
        return (JsonArray) element;
    }

    private static String text(JsonElement entry, String arrayName) {
        Assert.assertTrue("mixin 清单 " + arrayName + " 的条目必须是字符串: " + entry,
                entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString());
        return entry.getAsString();
    }
}
