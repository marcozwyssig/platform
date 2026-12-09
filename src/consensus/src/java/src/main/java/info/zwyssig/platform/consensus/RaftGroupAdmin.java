package info.zwyssig.platform.consensus;

import java.io.IOException;
import org.apache.ratis.client.RaftClient;
import org.apache.ratis.conf.Parameters;
import org.apache.ratis.conf.RaftProperties;
import org.apache.ratis.protocol.RaftClientReply;
import org.apache.ratis.protocol.RaftGroup;
import org.apache.ratis.protocol.RaftPeer;
import org.apache.ratis.protocol.exceptions.AlreadyExistsException;
import org.apache.ratis.protocol.exceptions.GroupMismatchException;

/**
 * Adds a Raft group to, and removes it from, the servers that are its members, ONLINE (netctl#2188,
 * Multi-Raft): a server built with a {@link org.apache.ratis.statemachine.StateMachine.Registry} creates the
 * group's state machine from it when the group arrives. Mechanism only: which group a product creates, with
 * which members and when, is the product's decision.
 */
public final class RaftGroupAdmin {

    private RaftGroupAdmin() {
    }

    /**
     * Add {@code group} on every one of its members. A member that already serves it is left alone, so a
     * retried call converges instead of failing.
     *
     * @param parameters the client's transport parameters (the mTLS config), or {@code null} for plaintext
     */
    public static void addOnEveryMember(RaftGroup group, RaftProperties properties, Parameters parameters)
            throws IOException {
        try (RaftClient client = client(group, properties, parameters)) {
            for (RaftPeer peer : group.getPeers()) {
                RaftClientReply reply;
                try {
                    reply = client.getGroupManagementApi(peer.getId()).add(group);
                } catch (AlreadyExistsException alreadyServed) {
                    continue;
                }
                if (!reply.isSuccess()) {
                    throw new IOException("adding group " + group.getGroupId() + " on " + peer.getId() + " failed",
                            reply.getException());
                }
            }
        }
    }

    /**
     * Remove {@code group} from every one of its members. A member that no longer serves it is left alone, so a
     * retried call converges. A member that cannot be reached fails the call, and the members after it are not
     * tried: the caller's next reconcile retries the whole set (the same holds for {@link #addOnEveryMember}).
     *
     * @param deleteDirectory whether each member deletes the group's storage directory
     * @param parameters      the client's transport parameters (the mTLS config), or {@code null} for plaintext
     */
    public static void removeFromEveryMember(RaftGroup group, boolean deleteDirectory, RaftProperties properties,
                                             Parameters parameters) throws IOException {
        try (RaftClient client = client(group, properties, parameters)) {
            for (RaftPeer peer : group.getPeers()) {
                RaftClientReply reply;
                try {
                    reply = client.getGroupManagementApi(peer.getId())
                            .remove(group.getGroupId(), deleteDirectory, false);
                } catch (GroupMismatchException notServed) {
                    continue; // already gone here: a retry after a partial removal converges
                }
                if (!reply.isSuccess()) {
                    throw new IOException("removing group " + group.getGroupId() + " from " + peer.getId()
                            + " failed", reply.getException());
                }
            }
        }
    }

    private static RaftClient client(RaftGroup group, RaftProperties properties, Parameters parameters) {
        RaftClient.Builder builder = RaftClient.newBuilder().setRaftGroup(group).setProperties(properties);
        if (parameters != null) {
            builder.setParameters(parameters);
        }
        return builder.build();
    }
}
