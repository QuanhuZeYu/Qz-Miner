package club.heiqi.qz_miner.client;

import java.lang.reflect.Method;

import org.junit.Assert;
import org.junit.Test;

import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.client.event.MouseEvent;

/** 检查 Forge 实际消费的滚轮订阅签名与优先级。 */
public class KeyListenerMouseEventStructureTest {

    @Test
    public void mouseWheelSubscriptionUsesCancelableForgeEventAtHighestPriority() throws Exception {
        Method onWheel = KeyListener.class.getMethod("onMouseWheel", MouseEvent.class);
        Assert.assertEquals("滚轮处理器必须返回 void", Void.TYPE, onWheel.getReturnType());
        SubscribeEvent annotation = onWheel.getAnnotation(SubscribeEvent.class);
        Assert.assertNotNull("滚轮处理器必须声明 Forge 订阅", annotation);
        Assert.assertEquals(EventPriority.HIGHEST, annotation.priority());
    }
}
