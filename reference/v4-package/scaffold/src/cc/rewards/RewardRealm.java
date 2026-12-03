package cc.rewards;

/** Stable database/API namespaces. No lobby reward realm exists. */
public enum RewardRealm {
    SURVIVAL("survival"), ONEBLOCK("oneblock");
    private final String id;
    RewardRealm(String id) { this.id = id; }
    public String id() { return id; }
}
