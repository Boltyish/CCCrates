package cc.crates.api;

import java.util.Objects;

/** Explicit outcome of a producer key-grant request. Only GRANTED mints a key. */
public record GrantResult(Status status, int granted, String detail) {
    public enum Status {
        /** New entitlement minted. */
        GRANTED,
        /** Same producer + source event was already applied; nothing minted now. */
        ALREADY_GRANTED,
        /** A weekly/monthly/event/season/lifetime cap blocks the grant; nothing minted. */
        CAP_REACHED,
        /** Integration not usable now (disabled, incompatible, unhealthy, outside window, locked). Queue at producer and retry with the SAME source event id. */
        UNAVAILABLE,
        /** Request is not permitted or invalid; do not retry. */
        DENIED
    }

    public GrantResult {
        Objects.requireNonNull(status);
        detail = detail == null ? "" : detail;
    }

    public boolean minted() {
        return status == Status.GRANTED;
    }

    public static GrantResult granted(int n, String detail) {
        return new GrantResult(Status.GRANTED, n, detail);
    }

    public static GrantResult already(String detail) {
        return new GrantResult(Status.ALREADY_GRANTED, 0, detail);
    }

    public static GrantResult capped(String detail) {
        return new GrantResult(Status.CAP_REACHED, 0, detail);
    }

    public static GrantResult unavailable(String detail) {
        return new GrantResult(Status.UNAVAILABLE, 0, detail);
    }

    public static GrantResult denied(String detail) {
        return new GrantResult(Status.DENIED, 0, detail);
    }
}
