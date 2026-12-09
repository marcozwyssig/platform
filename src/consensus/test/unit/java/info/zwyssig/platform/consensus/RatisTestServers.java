package info.zwyssig.platform.consensus;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.ratis.client.RaftClient;
import org.apache.ratis.conf.RaftProperties;
import org.apache.ratis.grpc.GrpcConfigKeys;
import org.apache.ratis.protocol.Message;
import org.apache.ratis.protocol.RaftClientReply;
import org.apache.ratis.protocol.RaftGroup;
import org.apache.ratis.protocol.RaftPeer;
import org.apache.ratis.server.RaftServerConfigKeys;
import org.apache.ratis.util.TimeDuration;

/** In-JVM Ratis helpers for the multi-group tests: loopback gRPC peers with short election timeouts. */
final class RatisTestServers {

    private RatisTestServers() {
    }

    static RaftPeer peer(String id, int port) {
        return RaftPeer.newBuilder().setId(id).setAddress("127.0.0.1:" + port).build();
    }

    static RaftProperties properties(RaftPeer self, Path storageDir) {
        RaftProperties p = clientProperties();
        GrpcConfigKeys.Server.setPort(p, Integer.parseInt(self.getAddress().split(":")[1]));
        RaftServerConfigKeys.setStorageDir(p, List.of(storageDir.toFile()));
        RaftServerConfigKeys.Rpc.setTimeoutMin(p, TimeDuration.valueOf(300, TimeUnit.MILLISECONDS));
        RaftServerConfigKeys.Rpc.setTimeoutMax(p, TimeDuration.valueOf(600, TimeUnit.MILLISECONDS));
        return p;
    }

    static RaftProperties clientProperties() {
        RaftProperties p = new RaftProperties();
        RatisConfig.RaftConfigKeysHelper.setGrpc(p);
        return p;
    }

    /** Append one entry to {@code group} and require it to commit. */
    static void send(RaftGroup group, String payload) throws Exception {
        try (RaftClient client = RaftClient.newBuilder().setProperties(clientProperties()).setRaftGroup(group)
                .build()) {
            RaftClientReply reply = client.io().send(Message.valueOf(payload));
            assertTrue(reply.isSuccess(), "write " + payload + " to " + group.getGroupId() + ": "
                    + reply.getException());
        }
    }
}
