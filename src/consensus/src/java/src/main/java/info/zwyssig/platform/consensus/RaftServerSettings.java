package info.zwyssig.platform.consensus;

import org.apache.ratis.conf.RaftProperties;

/**
 * A product's own settings of the Raft server, an optional bean (netctl#2414): {@link RatisConfig} applies it
 * after the shared ones, so it has the last word. The case it exists for is when to take a snapshot and cut the
 * log: only the product knows whether its state machine can write a snapshot at all, so nothing is switched on
 * here for everybody.
 */
@FunctionalInterface
public interface RaftServerSettings {

    void applyTo(RaftProperties server);
}
