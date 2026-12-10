package club.heiqi.qz_miner.client.toolswap;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.network.NetworkMain;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapAction;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapContentFingerprint;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapIntent;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapProtocol;

/** 无网络时发送返回失败，非法 intent 拒绝进入传输。 */
public class QzAutoToolSwapClientTransportStructureTest {

    private NetworkMain previousNetworkMain;

    @Before
    public void clearNetwork() {
        previousNetworkMain = MyMod.networkMain;
        MyMod.networkMain = null;
    }

    @After
    public void restoreNetwork() {
        MyMod.networkMain = previousNetworkMain;
    }

    @Test
    public void missingNetworkReportsFailureAndNullIntentIsRejected() {
        AutoToolSwapClientTransport transport = new QzAutoToolSwapClientTransport();

        // 行为：无网络时两个 API 都降级为 false（不抛、不假装成功）。
        Assert.assertFalse("无网络时 round-start 必须降级为 false", transport.sendRoundStart(7L));
        Assert.assertFalse("无网络时 intent 必须降级为 false", transport.sendIntent(intent(1L)));
        try {
            transport.sendIntent(null);
            Assert.fail("null intent 必须在发送前快速失败");
        } catch (IllegalArgumentException expected) {
            // 预期：参数校验先于网络判定。
        }
    }

    private static AutoToolSwapIntent intent(long serverRoundId) {
        return new AutoToolSwapIntent(AutoToolSwapProtocol.PROTOCOL_VERSION, serverRoundId,
                AutoToolSwapProtocol.FIRST_ACTION_SEQUENCE, AutoToolSwapAction.FREEZE, 0, 1,
                AutoToolSwapContentFingerprint.canonicalEmpty(),
                AutoToolSwapContentFingerprint.canonicalEmpty());
    }
}
