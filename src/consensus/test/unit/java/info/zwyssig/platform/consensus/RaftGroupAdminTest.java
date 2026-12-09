package info.zwyssig.platform.consensus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.ratis.client.RaftClient;
import org.apache.ratis.protocol.RaftGroup;
import org.apache.ratis.protocol.RaftGroupId;
import org.apache.ratis.protocol.RaftPeer;
import org.apache.ratis.server.RaftServer;
import org.apache.ratis.server.storage.RaftStorage;
import org.apache.ratis.statemachine.StateMachine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * netctl#2188 (Multi-Raft), task 7: a regional group is added to and removed from its members ONLINE, beside
 * the catalogue group every node serves. Three in-JVM servers on loopback: the catalogue group on all three,
 * a region on two of them.
 */
@Timeout(60) // a server that never elects a leader would otherwise retry forever
class RaftGroupAdminTest {

    @TempDir
    Path storage;

    private final List<RaftServer> servers = new ArrayList<>();
    private final StateMachine.Registry registry = id -> new CountingStateMachine();

    @AfterEach
    void closeServers() {
        for (RaftServer s : servers) {
            try {
                s.close();
            } catch (Exception ignored) {
                // close the rest regardless
            }
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private RaftServer start(RaftPeer self, RaftGroup catalogue) throws Exception {
        RaftServer.Builder builder = RaftServer.newBuilder().setServerId(self.getId()).setGroup(catalogue)
                .setProperties(RatisTestServers.properties(self, storage.resolve(self.getId().toString())))
                .setOption(RaftStorage.StartupOption.FORMAT);
        RatisConfig.withStateMachines(builder, null, registry);
        RaftServer server = builder.build();
        server.start();
        servers.add(server);
        return server;
    }

    private static Set<RaftGroupId> groupsOf(RaftServer server) {
        Set<RaftGroupId> ids = new HashSet<>();
        server.getGroupIds().forEach(ids::add);
        return ids;
    }

    @Test
    @DisplayName("a region added on two of three nodes commits, and keeps committing when the third node stops")
    void aRegionOnTwoNodesKeepsCommittingWithoutTheThird() throws Exception {
        // arrange
        RaftPeer n1 = RatisTestServers.peer("n1", freePort());
        RaftPeer n2 = RatisTestServers.peer("n2", freePort());
        RaftPeer n3 = RatisTestServers.peer("n3", freePort());
        RaftGroup catalogue = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1, n2, n3);
        RaftGroup region = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1, n2);
        RaftServer s1 = start(n1, catalogue);
        RaftServer s2 = start(n2, catalogue);
        RaftServer s3 = start(n3, catalogue);
        RatisTestServers.send(catalogue, "c1");

        // act
        RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);
        RatisTestServers.send(region, "r1");
        boolean nonMemberServesRegion = groupsOf(s3).contains(region.getGroupId());
        s3.close();
        servers.remove(s3);

        // assert: the region lives on its two members only, and both groups still reach a majority
        assertTrue(groupsOf(s1).contains(region.getGroupId()));
        assertTrue(groupsOf(s2).contains(region.getGroupId()));
        assertFalse(nonMemberServesRegion, "n3 is not a member of the region");
        RatisTestServers.send(region, "r2");
        RatisTestServers.send(catalogue, "c2");
    }

    @Test
    @DisplayName("adding a region twice is not an error: a retried reconcile must converge")
    void addingTwiceIsIdempotent() throws Exception {
        // arrange
        RaftPeer n1 = RatisTestServers.peer("n1", freePort());
        RaftGroup catalogue = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1);
        RaftGroup region = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1);
        RaftServer s1 = start(n1, catalogue);

        // act
        RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);
        RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);

        // assert
        assertEquals(Set.of(catalogue.getGroupId(), region.getGroupId()), groupsOf(s1));
    }

    @Test
    @DisplayName("a member that already serves the region does not stop the add on the others")
    void aPartialAddConverges() throws Exception {
        // arrange: a previous add reached n1 only
        RaftPeer n1 = RatisTestServers.peer("n1", freePort());
        RaftPeer n2 = RatisTestServers.peer("n2", freePort());
        RaftGroup catalogue = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1, n2);
        RaftGroup region = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1, n2);
        RaftServer s1 = start(n1, catalogue);
        RaftServer s2 = start(n2, catalogue);
        try (RaftClient client = RaftClient.newBuilder().setProperties(RatisTestServers.clientProperties())
                .setRaftGroup(region).build()) {
            client.getGroupManagementApi(n1.getId()).add(region);
        }

        // act
        RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);

        // assert
        assertTrue(groupsOf(s1).contains(region.getGroupId()));
        assertTrue(groupsOf(s2).contains(region.getGroupId()));
        RatisTestServers.send(region, "r1");
    }

    @Test
    @DisplayName("removing a region twice is not an error: a retried reconcile after a partial removal converges")
    void removingTwiceConverges() throws Exception {
        // arrange
        RaftPeer n1 = RatisTestServers.peer("n1", freePort());
        RaftGroup catalogue = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1);
        RaftGroup region = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1);
        RaftServer s1 = start(n1, catalogue);
        RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);
        RaftGroupAdmin.removeFromEveryMember(region, true, RatisTestServers.clientProperties(), null);

        // act
        RaftGroupAdmin.removeFromEveryMember(region, true, RatisTestServers.clientProperties(), null);

        // assert
        assertEquals(Set.of(catalogue.getGroupId()), groupsOf(s1));
    }

    @Test
    @DisplayName("a removed region leaves every member, and the catalogue group stays")
    void aRemovedRegionLeavesEveryMember() throws Exception {
        // arrange
        RaftPeer n1 = RatisTestServers.peer("n1", freePort());
        RaftPeer n2 = RatisTestServers.peer("n2", freePort());
        RaftGroup catalogue = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1, n2);
        RaftGroup region = RaftGroup.valueOf(RaftGroupId.valueOf(UUID.randomUUID()), n1, n2);
        RaftServer s1 = start(n1, catalogue);
        RaftServer s2 = start(n2, catalogue);
        RaftGroupAdmin.addOnEveryMember(region, RatisTestServers.clientProperties(), null);
        RatisTestServers.send(region, "r1");

        // act
        RaftGroupAdmin.removeFromEveryMember(region, true, RatisTestServers.clientProperties(), null);

        // assert
        assertEquals(Set.of(catalogue.getGroupId()), groupsOf(s1));
        assertEquals(Set.of(catalogue.getGroupId()), groupsOf(s2));
        RatisTestServers.send(catalogue, "c1");
    }
}
