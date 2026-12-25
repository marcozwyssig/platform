package info.zwyssig.platform.consensus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.ratis.conf.RaftProperties;
import org.apache.ratis.grpc.GrpcTlsConfig;
import org.apache.ratis.protocol.RaftGroup;
import org.apache.ratis.server.RaftServer;
import org.apache.ratis.server.RaftServerConfigKeys;
import org.apache.ratis.statemachine.StateMachine;
import org.apache.ratis.util.TimeDuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** netctl#2414: a product may set its own server settings, and nothing changes for one that does not. */
class RatisConfigServerSettingsTest {

    @TempDir
    Path storage;

    private RaftProperties propertiesOfAServerWith(RaftServerSettings settings) throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        RatisProperties props = new RatisProperties(null, "n1", List.of("n1:127.0.0.1:" + port),
                storage.resolve("raft").toString(), 0, 0, null);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("stateMachine", new CountingStateMachine());
        if (settings != null) {
            beans.addBean("settings", settings);
        }
        RatisConfig config = new RatisConfig();
        RaftGroup group = config.raftGroup(props);
        try (RaftServer server = config.raftServer(props, group, beans.getBeanProvider(StateMachine.class),
                beans.getBeanProvider(StateMachine.Registry.class), beans.getBeanProvider(GrpcTlsConfig.class),
                beans.getBeanProvider(RaftServerSettings.class))) {
            return server.getProperties();
        }
    }

    @Test
    @DisplayName("the product's settings are applied after the shared ones, so they win")
    void theProductsSettingsWin() throws Exception {
        // act
        RaftProperties applied = propertiesOfAServerWith(raft -> {
            RaftServerConfigKeys.Snapshot.setAutoTriggerEnabled(raft, true);
            RaftServerConfigKeys.Rpc.setTimeoutMin(raft, TimeDuration.valueOf(4, TimeUnit.SECONDS));
        });

        // assert
        assertTrue(RaftServerConfigKeys.Snapshot.autoTriggerEnabled(applied));
        assertEquals(TimeDuration.valueOf(4, TimeUnit.SECONDS), RaftServerConfigKeys.Rpc.timeoutMin(applied));
    }

    @Test
    @DisplayName("a product without settings of its own keeps the shared ones")
    void withoutSettingsNothingChanges() throws Exception {
        // act
        RaftProperties applied = propertiesOfAServerWith(null);

        // assert
        assertFalse(RaftServerConfigKeys.Snapshot.autoTriggerEnabled(applied));
        assertEquals(TimeDuration.valueOf(3, TimeUnit.SECONDS), RaftServerConfigKeys.Rpc.timeoutMin(applied));
    }
}
