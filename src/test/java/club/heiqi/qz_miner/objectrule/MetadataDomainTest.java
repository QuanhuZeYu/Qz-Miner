package club.heiqi.qz_miner.objectrule;

import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

/** 完整非负 int metadata 域的并集、匹配、交集与不可变合同。 */
public class MetadataDomainTest {

    @Test
    public void finiteDomainsUnionWithoutMaskingOrOverflow() {
        MetadataDomain left = MetadataDomain.from(
                BlockSelector.set("test:block", Arrays.asList(16, 24902, Integer.MAX_VALUE)));
        MetadataDomain right = MetadataDomain.from(
                BlockSelector.set("test:block", Arrays.asList(65535, 16777216, Integer.MAX_VALUE)));

        MetadataDomain union = left.union(right);

        Assert.assertEquals(Arrays.asList(16, 24902, 65535, 16777216, Integer.MAX_VALUE),
                union.metadata());
        Assert.assertTrue(union.matches(16));
        Assert.assertTrue(union.matches(16777216));
        Assert.assertTrue(union.matches(Integer.MAX_VALUE));
        Assert.assertFalse(union.matches(-1));
        Assert.assertFalse(union.matches(17));
        Assert.assertFalse(union.isWildcard());
    }

    @Test
    public void wildcardMatchesAndIntersectsTheEntireNonNegativeIntDomain() {
        MetadataDomain wildcard = MetadataDomain.from(
                BlockSelector.wildcard("test:block"));
        MetadataDomain maximum = MetadataDomain.from(
                BlockSelector.single("test:block", Integer.MAX_VALUE));

        Assert.assertTrue(wildcard.isWildcard());
        Assert.assertTrue(wildcard.matches(0));
        Assert.assertTrue(wildcard.matches(Integer.MAX_VALUE));
        Assert.assertFalse(wildcard.matches(-1));
        Assert.assertTrue(wildcard.intersects(maximum));
        Assert.assertTrue(maximum.intersects(wildcard));
        Assert.assertTrue(wildcard.union(maximum).isWildcard());
    }

    @Test
    public void finiteIntersectionUsesExactFullIntValues() {
        MetadataDomain first = MetadataDomain.from(
                BlockSelector.set("test:block", Arrays.asList(16, 65535, Integer.MAX_VALUE)));
        MetadataDomain overlap = MetadataDomain.from(
                BlockSelector.set("test:block", Arrays.asList(24902, Integer.MAX_VALUE)));
        MetadataDomain disjoint = MetadataDomain.from(
                BlockSelector.set("test:block", Arrays.asList(0, 16777216)));

        Assert.assertTrue(first.intersects(overlap));
        Assert.assertFalse(first.intersects(disjoint));
        Assert.assertFalse(first.intersects(null));
        try {
            first.metadata().add(Integer.valueOf(1));
            Assert.fail("metadata snapshot must be immutable");
        } catch (UnsupportedOperationException expected) {
            // 合同断言
        }
    }
}
