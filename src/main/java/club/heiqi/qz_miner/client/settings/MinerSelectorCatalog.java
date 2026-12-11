package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import net.minecraft.block.Block;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

import club.heiqi.qz_miner.objectrule.BlockSelector;
import club.heiqi.qz_miner.toolswap.ToolCandidate;
import club.heiqi.qz_miner.toolswap.ToolHarvestEligibility;
import club.heiqi.qz_miner.toolswap.ToolSelector;
import club.heiqi.qz_miner.toolswap.ToolSelectorParser;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;

/** 页面所属的只读目录；在客户端主线程查询，资源或语言换代由所属页面显式通知。 */
public final class MinerSelectorCatalog implements AutoCloseable {

    public enum Domain {
        TOOL,
        BLOCK
    }

    private enum Kind {
        ITEM,
        BLOCK,
        ORE
    }

    private static final int MAX_PAGE_SIZE = 128;
    private static final int MAX_CACHED_ROOTS = 6;
    private static final int MAX_CACHED_VARIANTS = 8192;
    private static final Comparator<Entry> ORDER = new Comparator<Entry>() {
        @Override
        public int compare(Entry left, Entry right) {
            String leftKey = left.canonical == null ? left.registry : left.canonical;
            String rightKey = right.canonical == null ? right.registry : right.canonical;
            return leftKey.compareTo(rightKey);
        }
    };

    private final Domain domain;
    private final Map<String, Root> rootByRegistry = new HashMap<String, Root>();
    private final LinkedHashMap<String, List<Entry>> expanded =
            new LinkedHashMap<String, List<Entry>>(8, 0.75F, true);
    private List<Entry> rootEntries;
    private long resourceRevision;
    private String locale = "";
    private int cachedVariants;
    private boolean closed;

    public MinerSelectorCatalog(Domain domain) {
        this.domain = Objects.requireNonNull(domain, "domain");
    }

    /** 只在首次查询或换代后建立浅 root 索引，不在搜索时枚举子类型。 */
    public Page roots(String query, int page, int pageSize) {
        ensureOpen();
        ensureRoots();
        return page(rootEntries, query, page, pageSize);
    }

    /** 仅展开本代目录返回的 root；旧代 Entry 不能接管新缓存。 */
    public Page variants(Entry root, String query, int page, int pageSize) {
        ensureOpen();
        ensureRoots();
        Root source = root == null ? null : rootByRegistry.get(root.registry);
        if (source == null || source.entry != root || !root.expandable) {
            return page(Collections.<Entry>emptyList(), query, page, pageSize);
        }
        List<Entry> entries = expanded.get(root.registry);
        if (entries == null) {
            entries = expand(source);
            cache(root.registry, entries);
        }
        return page(entries, query, page, pageSize);
    }

    /** revision 也可承载注册表/可选能力代际；相同信号不重复重建目录。 */
    public void invalidate(long resourceRevision, String locale) {
        ensureOpen();
        String nextLocale = locale == null ? "" : locale;
        if (this.resourceRevision != resourceRevision || !this.locale.equals(nextLocale)) {
            this.resourceRevision = resourceRevision;
            this.locale = nextLocale;
            clear();
        }
    }

    @Override
    public void close() {
        if (!closed) {
            clear();
            closed = true;
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("目录已经关闭");
        }
    }

    private void clear() {
        rootEntries = null;
        rootByRegistry.clear();
        expanded.clear();
        cachedVariants = 0;
    }

    private void ensureRoots() {
        if (rootEntries != null) {
            return;
        }
        List<Entry> entries = new ArrayList<Entry>();
        Map<String, String> modNames = modNames();
        if (domain == Domain.TOOL) {
            for (Object value : Item.itemRegistry) {
                if (value instanceof Item) {
                    Item item = (Item) value;
                    addRoot(entries, Kind.ITEM, Item.itemRegistry.getNameForObject(item), item, null, modNames);
                }
            }
            // 仅索引已注册矿辞名，展开前不遍历其成员，也不创建未知矿辞。
            for (String oreName : OreDictionary.getOreNames()) {
                if (oreName != null && !oreName.trim().isEmpty()) {
                    String canonical = ToolSelectorParser.parse("ore:" + oreName).canonicalText();
                    if (!canonical.equals("ore:" + oreName)) {
                        continue;
                    }
                    Entry entry = new Entry(canonical, oreName, "ore", canonical, null, true, oreName);
                    entries.add(entry);
                    rootByRegistry.put(canonical, new Root(entry, Kind.ORE, null, oreName));
                }
            }
        } else {
            for (Object value : Block.blockRegistry) {
                if (value instanceof Block) {
                    Block block = (Block) value;
                    addRoot(entries, Kind.BLOCK, Block.blockRegistry.getNameForObject(block),
                            Item.getItemFromBlock(block), block, modNames);
                }
            }
        }
        Collections.sort(entries, ORDER);
        rootEntries = Collections.unmodifiableList(entries);
    }

    private void addRoot(List<Entry> entries, Kind kind, Object name, Item item, Block block,
            Map<String, String> modNames) {
        if (name == null) {
            return;
        }
        String registry = String.valueOf(name);
        try {
            // 生成规则仍交给原有领域值和 parser；非法注册名不形成第二套语法。
            if (kind == Kind.BLOCK) {
                BlockSelector.wildcard(registry);
            } else {
                ToolSelector selector = ToolSelectorParser.parse(registry + "@*");
                if (selector.kind() != ToolSelector.Kind.ITEM) {
                    return;
                }
            }
        } catch (IllegalArgumentException invalidRegistry) {
            return;
        }
        String namespace = namespace(registry);
        ItemStack icon = stack(item, 0);
        String displayName = displayName(icon, block, registry);
        String modName = modNames.get(normalize(namespace));
        Entry entry = new Entry(registry, displayName, namespace, null, icon, true, modName);
        entries.add(entry);
        rootByRegistry.put(registry, new Root(entry, kind, item, null));
    }

    private List<Entry> expand(Root root) {
        List<Entry> entries = new ArrayList<Entry>();
        if (root.kind == Kind.BLOCK) {
            addBlockVariants(root, entries);
        } else if (root.kind == Kind.ORE) {
            addOreVariants(root, entries);
        } else {
            addItemVariants(root, entries);
        }
        Collections.sort(entries, ORDER);
        return Collections.unmodifiableList(entries);
    }

    private void addBlockVariants(Root root, List<Entry> entries) {
        Entry entry = root.entry;
        entries.add(variant(entry, BlockSelector.wildcard(entry.registry).canonical(),
                entry.displayName + " @*", entry.icon));
        // 这些是通用 world metadata，不是物品子类型。图像沿用根，不伪造 GT MTE 的图像或名称。
        // NBT/TileEntity、GT MTE ID 与更完整 metadata 保留原手写入口，不能从 item damage 推断。
        for (int metadata = 0; metadata <= 15; metadata++) {
            String canonical = BlockSelector.single(entry.registry, metadata).canonical();
            entries.add(variant(entry, canonical, entry.displayName + " @" + metadata, entry.icon));
        }
    }

    private void addItemVariants(Root root, List<Entry> entries) {
        Entry entry = root.entry;
        entries.add(variant(entry, ToolSelectorParser.parse(entry.registry + "@*").canonicalText(),
                entry.displayName + " @*", entry.icon));
        if (root.item == null) {
            return;
        }
        Map<String, Entry> identities = new LinkedHashMap<String, Entry>();
        try {
            if (!root.item.getHasSubtypes()) {
                addToolIdentity(identities, entry, stack(root.item, 0));
            } else {
                List<ItemStack> gtTools = ReflectiveGtToolCatalogAdapter.snapshots(root.item);
                if (gtTools != null) {
                    for (ItemStack tool : gtTools) {
                        addToolIdentity(identities, entry, tool);
                    }
                } else {
                    List<ItemStack> subtypes = new ArrayList<ItemStack>();
                    CreativeTabs[] tabs = root.item.getCreativeTabs();
                    if (tabs == null || tabs.length == 0) {
                        root.item.getSubItems(root.item, null, subtypes);
                    } else {
                        for (CreativeTabs tab : tabs) {
                            root.item.getSubItems(root.item, tab, subtypes);
                        }
                    }
                    for (ItemStack subtype : subtypes) {
                        addToolIdentity(identities, entry, subtype);
                    }
                }
            }
        } catch (RuntimeException failure) {
            // 单个模组的目录失败只保留可验证身份和通配项；手写不受目录能力限制。
        } catch (LinkageError failure) {
            // 可选依赖不完整时安全保留通配项。
        }
        entries.addAll(identities.values());
    }

    private void addOreVariants(Root root, List<Entry> entries) {
        entries.add(variant(root.entry, root.entry.canonical, root.entry.displayName, null));
        Map<String, Entry> identities = new LinkedHashMap<String, Entry>();
        // false 很关键：查询现有目录绝不能注册未知 ore。
        for (ItemStack member : OreDictionary.getOres(root.oreName, false)) {
            addToolIdentity(identities, root.entry, member);
        }
        entries.addAll(identities.values());
    }

    private void addToolIdentity(Map<String, Entry> identities, Entry root, ItemStack source) {
        try {
            ItemStack icon = copy(source);
            if (icon == null || Item.itemRegistry.getNameForObject(icon.getItem()) == null) {
                return;
            }
            ToolCandidate identity = ToolHarvestEligibility.snapshotIdentity(0, icon);
            if (identity == null || identity.subtype() < 0) {
                return;
            }
            if (root.canonical == null && !root.registry.equals(identity.registryId())) {
                return;
            }
            // 矿辞中的 wildcard 栈描述任意 subtype，不是一个实际的 32767 子类型。
            String subtype = icon.getItem().getHasSubtypes()
                    && icon.getItemDamage() == OreDictionary.WILDCARD_VALUE ? "*"
                    : Integer.toString(identity.subtype());
            if (root.canonical == null && "*".equals(subtype)) {
                return;
            }
            // snapshotIdentity 统一使用 stableSubtype；普通工具的磨损不形成变体。
            ToolSelector selector = ToolSelectorParser.parse(identity.registryId() + "@" + subtype);
            if (selector.kind() != ToolSelector.Kind.ITEM) {
                return;
            }
            String canonical = selector.canonicalText();
            if (identities.containsKey(canonical)) {
                return;
            }
            String namespace = namespace(identity.registryId());
            String displayName = "*".equals(subtype) ? identity.registryId() + " @*"
                    : displayName(icon, null, identity.registryId()) + " @" + subtype;
            StringBuilder search = new StringBuilder(root.searchText);
            Root itemRoot = rootByRegistry.get(identity.registryId());
            if (itemRoot != null && itemRoot.entry != root) {
                search.append(' ').append(itemRoot.entry.searchText);
            }
            for (String oreName : identity.oreNames()) {
                search.append(' ').append(oreName);
            }
            identities.put(canonical, new Entry(identity.registryId(), displayName, namespace, canonical,
                    "*".equals(subtype) ? null : icon, false, search.toString()));
        } catch (RuntimeException failure) {
            // 一个错误栈不阻断同 root 的其它真实身份。
        } catch (LinkageError failure) {
            // 身份依赖缺失的栈不成为目录事实。
        }
    }

    private static Entry variant(Entry root, String canonical, String displayName, ItemStack icon) {
        return new Entry(root.registry, displayName, root.namespace, canonical, icon, false, root.searchText);
    }

    private void cache(String registry, List<Entry> entries) {
        // 超预算的单个目录独占缓存，避免同一 root 每输入一个搜索字符就重新枚举。
        // 普通目录受 root 数和总项数双重预算约束，换代/关闭均立即释放。
        Iterator<List<Entry>> oldest = expanded.values().iterator();
        while (oldest.hasNext() && (expanded.size() >= MAX_CACHED_ROOTS
                || (long) cachedVariants + entries.size() > MAX_CACHED_VARIANTS)) {
            cachedVariants -= oldest.next().size();
            oldest.remove();
        }
        expanded.put(registry, entries);
        cachedVariants += entries.size();
    }

    private static Page page(List<Entry> source, String query, int requestedPage, int requestedSize) {
        int pageSize = Math.max(1, Math.min(MAX_PAGE_SIZE, requestedSize));
        String normalized = normalize(query).trim();
        String[] terms = normalized.isEmpty() ? new String[0] : normalized.split("\\s+");
        int total = 0;
        for (Entry entry : source) {
            if (matches(entry, terms)) {
                total++;
            }
        }
        int pageCount = total == 0 ? 0 : 1 + (total - 1) / pageSize;
        int pageIndex = pageCount == 0 ? 0 : Math.max(0, Math.min(pageCount - 1, requestedPage));
        int first = pageIndex * pageSize;
        List<Entry> visible = new ArrayList<Entry>(pageSize);
        int matched = 0;
        for (Entry entry : source) {
            if (matches(entry, terms)) {
                if (matched >= first && visible.size() < pageSize) {
                    visible.add(entry);
                }
                matched++;
                if (visible.size() == pageSize) {
                    break;
                }
            }
        }
        return new Page(visible, total, pageCount, pageIndex);
    }

    private static boolean matches(Entry entry, String[] terms) {
        for (String term : terms) {
            if (!entry.searchText.contains(term)) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, String> modNames() {
        Map<String, String> names = new HashMap<String, String>();
        try {
            for (ModContainer mod : Loader.instance().getIndexedModList().values()) {
                names.put(normalize(mod.getModId()), mod.getName());
            }
        } catch (RuntimeException failure) {
            // 注册路径仍可搜索，不依赖 Mod 展示信息完整。
        } catch (LinkageError failure) {
            // 缺少展示能力不改变目录身份。
        }
        return names;
    }

    private static String namespace(String registry) {
        int colon = registry.indexOf(':');
        return colon < 0 ? registry : registry.substring(0, colon);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static ItemStack stack(Item item, int metadata) {
        if (item == null) {
            return null;
        }
        try {
            return new ItemStack(item, 1, metadata);
        } catch (RuntimeException failure) {
            return null;
        } catch (LinkageError failure) {
            return null;
        }
    }

    private static ItemStack copy(ItemStack source) {
        if (source == null || source.getItem() == null || source.stackSize <= 0) {
            return null;
        }
        ItemStack copy = source.copy();
        copy.stackSize = 1;
        return copy;
    }

    private static String displayName(ItemStack icon, Block block, String fallback) {
        try {
            String name = null;
            if (icon != null) {
                name = icon.getDisplayName();
            } else if (block != null) {
                name = block.getLocalizedName();
            }
            if (name != null && !name.trim().isEmpty()) {
                return name;
            }
        } catch (RuntimeException failure) {
            // 没有可用译名时使用真实 registry。
        } catch (LinkageError failure) {
            // 名称不是身份权威。
        }
        return fallback;
    }

    private static final class Root {
        private final Entry entry;
        private final Kind kind;
        private final Item item;
        private final String oreName;

        private Root(Entry entry, Kind kind, Item item, String oreName) {
            this.entry = entry;
            this.kind = kind;
            this.item = item;
            this.oreName = oreName;
        }
    }

    /** 不可变目录值；图像栈不外露，调用者拿到的只是独立副本。 */
    public static final class Entry {
        public final String registry;
        public final String displayName;
        public final String namespace;
        public final String canonical;
        public final boolean expandable;
        private final ItemStack icon;
        private final String searchText;

        private Entry(String registry, String displayName, String namespace, String canonical, ItemStack icon,
                boolean expandable, String extraSearch) {
            this.registry = registry;
            this.displayName = displayName;
            this.namespace = namespace;
            this.canonical = canonical;
            this.expandable = expandable;
            this.icon = copy(icon);
            searchText = normalize(registry + " " + displayName + " " + namespace + " "
                    + (canonical == null ? "" : canonical) + " " + (extraSearch == null ? "" : extraSearch));
        }

        public ItemStack icon() {
            return copy(icon);
        }
    }

    /** 总数覆盖所有命中项，entries 只包含请求页的可见项；页号从 0 开始。 */
    public static final class Page {
        public final List<Entry> entries;
        public final int totalItems;
        public final int pageCount;
        public final int pageIndex;

        private Page(List<Entry> entries, int totalItems, int pageCount, int pageIndex) {
            this.entries = Collections.unmodifiableList(new ArrayList<Entry>(entries));
            this.totalItems = totalItems;
            this.pageCount = pageCount;
            this.pageIndex = pageIndex;
        }
    }
}
