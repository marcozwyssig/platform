package info.zwyssig.platform.consensus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.ratis.conf.RaftProperties;
import org.apache.ratis.protocol.RaftGroup;
import org.apache.ratis.protocol.RaftGroupId;
import org.apache.ratis.protocol.RaftPeer;
import org.apache.ratis.server.RaftServer;
import org.apache.ratis.server.storage.RaftStorage;
import org.apache.ratis.statemachine.StateMachine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * netctl#2188 (Multi-Raft): one RaftServer serves several Raft groups, each with its own state machine from a
 * {@link StateMachine.Registry}. In-JVM, one node, real gRPC on loopback. Proves the two facts the plan marked
 * as unproven: a group added at runtime gets its own state machine, and a RECOVER restart brings back every
 * group found in the storage directory, not only the configured one.
 */
@Timeout(60) // a server that never elects a leader would otherwise retry forever
class RatisConfigRegistryTest {

    @TempDir
    Path storage;

    private final Map<RaftGroupId, CountingStateMachine> created = new ConcurrentHashMap<>();
    private final StateMachine.Registry registry = id -> created.computeIfAbsent(id, i -> new CountingStateMachine());

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static RaftGroup group(RaftPeer self) {
        return RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), self);
    }

    private RaftServer start(RaftPeer self, RaftGroup configured, RaftStorage.StartupOption option,
                             StateMachine single, StateMachine.Registry stateMachines) throws Exception {
        RaftProperties p = RatisTestServers.properties(self, storage.resolve(self.getId().toString()));
        RaftServer.Builder builder = RaftServer.newBuilder().setServerId(self.getId()).setGroup(configured)
                .setProperties(p).setOption(option);
        RatisConfig.withStateMachines(builder, single, stateMachines);
        RaftServer server = builder.build();
        server.start();
        return server;
    }

    @Test
    @DisplayName("a group added at runtime gets its own state machine from the registry and applies its writes")
    void aGroupAddedAtRuntimeGetsItsOwnStateMachine() throws Exception {
        // arrange
        RaftPeer self = RatisTestServers.peer("n1", freePort());
        RaftGroup catalogue = group(self);
        RaftGroup region = group(self);
        try (RaftServer server = start(self, catalogue, RaftStorage.StartupOption.FORMAT, null, registry)) {
            // act
            RatisTestServers.send(catalogue, "c1");
            RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);
            RatisTestServers.send(region, "r1");
            RatisTestServers.send(region, "r2");

            // assert
            assertEquals(Set.of(catalogue.getGroupId(), region.getGroupId()), created.keySet());
            assertEquals(List.of("c1"), created.get(catalogue.getGroupId()).applied());
            assertEquals(List.of("r1", "r2"), created.get(region.getGroupId()).applied());
        }
    }

    @Test
    @DisplayName("a RECOVER restart brings back every group in the storage directory")
    void aRecoverRestartBringsBackEveryGroup() throws Exception {
        // arrange: a catalogue group from config, a region group added at runtime, then a stop
        RaftPeer self = RatisTestServers.peer("n1", freePort());
        RaftGroup catalogue = group(self);
        RaftGroup region = group(self);
        try (RaftServer server = start(self, catalogue, RaftStorage.StartupOption.FORMAT, null, registry)) {
            RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);
            RatisTestServers.send(region, "before");
        }
        created.clear();

        // act: restart with ONLY the catalogue group configured, as RatisConfig does
        try (RaftServer server = start(self, catalogue, RaftStorage.StartupOption.RECOVER, null, registry)) {
            Set<RaftGroupId> groups = new HashSet<>();
            server.getGroupIds().forEach(groups::add);
            RatisTestServers.send(region, "after");

            // assert
            assertEquals(Set.of(catalogue.getGroupId(), region.getGroupId()), groups);
            assertEquals(List.of("before", "after"), created.get(region.getGroupId()).applied(),
                    "the recovered region group replays its log into a fresh state machine and applies new writes");
        }
    }

    @Test
    @DisplayName("without a registry the single state machine serves the one group, as before")
    void aSingleStateMachineServesTheOneGroup() throws Exception {
        // arrange
        RaftPeer self = RatisTestServers.peer("n1", freePort());
        RaftGroup only = group(self);
        CountingStateMachine single = new CountingStateMachine();

        // act
        try (RaftServer server = start(self, only, RaftStorage.StartupOption.FORMAT, single, null)) {
            RatisTestServers.send(only, "x");

            // assert
            assertSame(single, server.getDivision(only.getGroupId()).getStateMachine());
            assertEquals(List.of("x"), single.applied());
        }
    }

    @Test
    @DisplayName("a server with neither a state machine nor a registry is refused")
    void neitherAStateMachineNorARegistryIsRefused() {
        // act + assert
        assertThrows(IllegalStateException.class,
                () -> RatisConfig.withStateMachines(RaftServer.newBuilder(), null, null));
    }

    @Test
    @DisplayName("given both, the registry wins: the product opted into several groups")
    void theRegistryWinsOverTheSingleStateMachine() throws Exception {
        // arrange
        RaftPeer self = RatisTestServers.peer("n1", freePort());
        RaftGroup only = group(self);
        CountingStateMachine single = new CountingStateMachine();

        // act
        try (RaftServer server = start(self, only, RaftStorage.StartupOption.FORMAT, single, registry)) {
            // assert
            assertSame(created.get(only.getGroupId()), server.getDivision(only.getGroupId()).getStateMachine());
        }
    }
}
