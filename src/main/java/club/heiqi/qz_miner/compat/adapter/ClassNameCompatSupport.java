package club.heiqi.qz_miner.compat.adapter;

import java.util.function.BiConsumer;

/**
 * 按类名探测可选模组类的工具。
 */
public final class ClassNameCompatSupport {

    /** 不加载可选类时的运行时类层级匹配结果。 */
    public enum HierarchyMatch {
        MATCH,
        NO_MATCH,
        UNRESOLVED
    }

    private ClassNameCompatSupport() {}

    /**
     * 判断类名是否可解析。
     *
     * @param className 类名
     * @return 是否存在
     */
    public static boolean isClassPresent(String className) {
        return resolveClass(className) != null;
    }

    /**
     * 按类名解析 Class，缺失或依赖不完整时返回 null。
     *
     * 以 initialize=false 探测可选模组类，静态初始化留到能力实际使用时。
     *
     * @param className 类名
     * @return 解析到的 Class
     */
    public static Class<?> resolveClass(String className) {
        return resolveClass(className, null);
    }

    /** 可选类缺席属于正常情况。仅向关心诊断的调用方报告已有类无法链接或访问。 */
    static Class<?> resolveClass(String className, BiConsumer<String, Throwable> onFailure) {
        if (className == null || className.isEmpty()) {
            return null;
        }

        Throwable problem;
        try {
            return Class.forName(className, false, ClassNameCompatSupport.class.getClassLoader());
        } catch (ClassNotFoundException missing) {
            // LaunchWrapper 也会把字节码转换失败包装成 ClassNotFoundException。
            if (onFailure == null) return null;
            try {
                ClassLoader loader = ClassNameCompatSupport.class.getClassLoader();
                if (loader.getResource(className.replace('.', '/') + ".class") == null) return null;
                problem = missing;
            } catch (LinkageError | SecurityException unavailable) {
                problem = unavailable;
            }
        } catch (LinkageError | SecurityException unavailable) {
            problem = unavailable;
        }
        if (onFailure != null) onFailure.accept(className, problem);
        return null;
    }

    /**
     * 判断对象是否为指定类型实例。
     *
     * @param type 类型
     * @param instance 对象
     * @return 是否为实例
     */
    public static boolean isInstance(Class<?> type, Object instance) {
        return type != null && instance != null && type.isInstance(instance);
    }

    /**
     * 只遍历已经加载的运行时父类，并按完整类名匹配。
     *
     * @param runtimeType 已加载的运行时类型
     * @param expectedClassName 目标完整类名
     * @return 匹配、未匹配或类形不可安全读取
     */
    public static HierarchyMatch matchesHierarchyName(Class<?> runtimeType, String expectedClassName) {
        if (runtimeType == null || expectedClassName == null || expectedClassName.isEmpty()) {
            return HierarchyMatch.UNRESOLVED;
        }

        Class<?> current = runtimeType;
        try {
            while (current != null) {
                if (expectedClassName.equals(current.getName())) {
                    return HierarchyMatch.MATCH;
                }
                current = current.getSuperclass();
            }
            return HierarchyMatch.NO_MATCH;
        } catch (SecurityException | LinkageError ignored) {
            return HierarchyMatch.UNRESOLVED;
        }
    }
}
