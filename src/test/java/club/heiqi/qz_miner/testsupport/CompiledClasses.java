package club.heiqi.qz_miner.testsupport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.Assert;
import org.spongepowered.asm.lib.ClassReader;
import org.spongepowered.asm.lib.Type;
import org.spongepowered.asm.lib.tree.AnnotationNode;
import org.spongepowered.asm.lib.tree.ClassNode;
import org.spongepowered.asm.lib.tree.MethodNode;
import club.heiqi.qz_miner.MyMod;

/** 读取真实编译产物的事件订阅参数与可选依赖类型引用。 */
public final class CompiledClasses {

    public static final String SUBSCRIBE_EVENT = "Lcpw/mods/fml/common/eventhandler/SubscribeEvent;";
    public static final String EVENT_BASE = "cpw/mods/fml/common/eventhandler/Event";

    private CompiledClasses() {
    }

    /** 生产 main 源集编译产物根目录（Gradle 默认布局，取自 {@link MyMod} 的 code source）。 */
    public static File root() {
        try {
            return new File(MyMod.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception failure) {
            throw new IllegalStateException("无法定位生产编译产物目录", failure);
        }
    }

    /** 全部生产 .class（按相对路径排序，保证扫描结果稳定）。 */
    public static List<File> classFiles() {
        List<File> files = new ArrayList<File>();
        collect(root(), files);
        Collections.sort(files, new Comparator<File>() {
            @Override
            public int compare(File left, File right) {
                return relative(left).compareTo(relative(right));
            }
        });
        return files;
    }

    /** 相对产物根的 '/' 分隔路径，例如 {@code club/heiqi/qz_miner/ClientProxy.class}。 */
    public static String relative(File classFile) {
        return root().toURI().relativize(classFile.toURI()).getPath();
    }

    /** 读取类文件的编译产物字节。 */
    public static byte[] bytes(File classFile) throws IOException {
        Assert.assertTrue("编译产物必须存在（先跑 compileJava）: " + classFile.getPath(), classFile.isFile());
        return Files.readAllBytes(classFile.toPath());
    }

    /** 定位指定类型的编译产物（按内部名，例如 {@code club/heiqi/qz_miner/ClientProxy}）。 */
    public static File forInternalName(String internalName) {
        return new File(root(), internalName + ".class");
    }

    public static Set<String> classRefs(File classFile) throws IOException {
        return ConstantPool.read(bytes(classFile));
    }

    private static List<MethodInfo> methods(File classFile) throws IOException {
        List<MethodInfo> methods = new ArrayList<MethodInfo>();
        for (MethodNode method : readNode(classFile).methods) {
            List<String> annotations = new ArrayList<String>();
            if (method.visibleAnnotations != null) {
                for (AnnotationNode annotation : method.visibleAnnotations) {
                    annotations.add(annotation.desc);
                }
            }
            methods.add(new MethodInfo(method.name, method.desc, annotations));
        }
        return methods;
    }

    /**
     * {@code internalName} 是否（传递地）是 {@code expectedSuper} 的子类型。
     *
     * <p>用类加载器资源 + ASM 层次遍历判定，不触发任何类型初始化：Minecraft 侧事件类型
     * 在 headless 测试 JVM 里可以安全读取字节，不必加载。</p>
     */
    public static boolean isSubtypeOf(String internalName, String expectedSuper) throws IOException {
        Set<String> visited = new HashSet<String>();
        List<String> pending = new ArrayList<String>();
        pending.add(internalName);
        while (!pending.isEmpty()) {
            String current = pending.remove(pending.size() - 1);
            if (current == null || current.isEmpty() || !visited.add(current)) {
                continue;
            }
            if (expectedSuper.equals(current)) {
                return true;
            }
            ClassReader reader = readerOf(current);
            if (reader == null) {
                continue;
            }
            pending.add(reader.getSuperName());
            String[] interfaces = reader.getInterfaces();
            if (interfaces != null) {
                for (String implemented : interfaces) {
                    pending.add(implemented);
                }
            }
        }
        return false;
    }

    /** 按内部名从类加载器读取类字节（缺失返回 null）。 */
    public static ClassReader readerOf(String internalName) throws IOException {
        InputStream input = CompiledClasses.class.getClassLoader()
                .getResourceAsStream(internalName + ".class");
        if (input == null) {
            return null;
        }
        try {
            return new ClassReader(readAll(input));
        } finally {
            input.close();
        }
    }

    /** 生产类型中所有带 {@code @SubscribeEvent} 的方法。 */
    public static List<SubscriberMethod> subscribeEventMethods() throws IOException {
        List<SubscriberMethod> found = new ArrayList<SubscriberMethod>();
        for (File classFile : classFiles()) {
            if (!relative(classFile).startsWith("club/heiqi/qz_miner/")) {
                continue;
            }
            for (MethodInfo method : methods(classFile)) {
                if (method.annotations.contains(SUBSCRIBE_EVENT)) {
                    found.add(new SubscriberMethod(relative(classFile), method));
                }
            }
        }
        return found;
    }

    private static ClassNode readNode(File classFile) throws IOException {
        ClassNode node = new ClassNode();
        new ClassReader(bytes(classFile)).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }

    /** 读空一个输入流（类加载器资源与类文件字节共用；只读，不做任何解码）。 */
    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read = input.read(buffer); read >= 0; read = input.read(buffer)) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static void collect(File file, List<File> files) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            Assert.assertNotNull("编译产物目录不可读: " + file.getPath(), children);
            for (File child : children) {
                collect(child, files);
            }
            return;
        }
        if (file.getName().endsWith(".class")) {
            files.add(file);
        }
    }

    public static final class MethodInfo {
        public final String name;
        public final String descriptor;
        public final List<String> annotations;

        MethodInfo(String name, String descriptor, List<String> annotations) {
            this.name = name;
            this.descriptor = descriptor;
            this.annotations = annotations;
        }

        /** 实参类型的内部名（原始类型返回其名字，例如 {@code int}）。 */
        public List<String> parameterInternalNames() {
            List<String> names = new ArrayList<String>();
            for (Type type : Type.getArgumentTypes(descriptor)) {
                names.add(internalName(type));
            }
            return names;
        }

        private static String internalName(Type type) {
            if (type.getSort() == Type.ARRAY) {
                return internalName(type.getElementType());
            }
            if (type.getSort() == Type.OBJECT) {
                return type.getInternalName();
            }
            return type.getClassName();
        }

        @Override
        public String toString() {
            return name + descriptor;
        }
    }

    /** 带 {@code @SubscribeEvent} 的方法及其所属产出。 */
    public static final class SubscriberMethod {
        public final String classPath;
        public final MethodInfo method;

        SubscriberMethod(String classPath, MethodInfo method) {
            this.classPath = classPath;
            this.method = method;
        }

        @Override
        public String toString() {
            return classPath + "#" + method;
        }
    }

    /** 只读取真实 ClassFile 的类型引用，验证可选依赖不会形成硬链接。 */
    private static final class ConstantPool {

        private ConstantPool() {
        }

        static Set<String> read(byte[] classBytes) throws IOException {
            DataInputStream input = new DataInputStream(new ByteArrayInputStream(classBytes));
            if (input.readInt() != 0xcafebabe) {
                throw new IOException("invalid ClassFile magic");
            }
            input.readUnsignedShort();
            input.readUnsignedShort();
            int count = input.readUnsignedShort();
            if (count == 0) {
                throw new IOException("invalid constant_pool_count");
            }
            String[] utf8 = new String[count];
            int[] classNames = new int[count];
            for (int index = 1; index < count; index++) {
                int tag = input.readUnsignedByte();
                switch (tag) {
                    case 1:
                        utf8[index] = input.readUTF();
                        break;
                    case 3:
                    case 4:
                        input.readInt();
                        break;
                    case 5:
                    case 6:
                        input.readLong();
                        index++;
                        if (index >= count) {
                            throw new IOException("long or double constant exceeds constant pool");
                        }
                        break;
                    case 7:
                        classNames[index] = input.readUnsignedShort();
                        break;
                    case 8:
                        input.readUnsignedShort();
                        break;
                    case 9:
                        input.readUnsignedShort();
                        input.readUnsignedShort();
                        break;
                    case 10:
                    case 11:
                        input.readUnsignedShort();
                        input.readUnsignedShort();
                        break;
                    case 12:
                        input.readUnsignedShort();
                        input.readUnsignedShort();
                        break;
                    case 15:
                        input.readUnsignedByte();
                        input.readUnsignedShort();
                        break;
                    case 16:
                    case 19:
                    case 20:
                        input.readUnsignedShort();
                        break;
                    case 17:
                    case 18:
                        input.readUnsignedShort();
                        input.readUnsignedShort();
                        break;
                    default:
                        throw new IOException("unsupported constant pool tag: " + tag);
                }
            }
            Set<String> refs = new LinkedHashSet<String>();
            for (int index = 1; index < count; index++) {
                if (classNames[index] != 0) {
                    String name = utf8[classNames[index]];
                    if (name != null) {
                        refs.add(stripArray(name));
                    }
                }
            }
            return refs;
        }
    }

    /** 去掉数组维度并拆掉 {@code L…;} 包装，得到元素类型的内部名。 */
    private static String stripArray(String internalName) {
        String name = internalName;
        while (name.startsWith("[")) {
            name = name.substring(1);
        }
        if (name.startsWith("L") && name.endsWith(";")) {
            name = name.substring(1, name.length() - 1);
        }
        return name;
    }
}
