package club.heiqi.qz_miner.chain.planner;

/**
 * 连锁搜索新增目标消费者。
 */
@FunctionalInterface
public interface ChainTargetConsumer {
    void accept(ChainTarget target);

    /** 接纳失败时由遍历器保留当前提交阶段，等待消费端腾出空间。 */
    default boolean tryAccept(ChainTarget target) {
        accept(target);
        return true;
    }
}
