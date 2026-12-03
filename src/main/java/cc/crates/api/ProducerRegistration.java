package cc.crates.api;

/** Result of {@link CCCratesApi#registerProducer}. */
public record ProducerRegistration(Status status, ProducerHandle handle, String detail) {
    public enum Status { OK, INCOMPATIBLE_VERSION, NOT_CONFIGURED, DISABLED, UNAVAILABLE }

    public boolean ok() {
        return status == Status.OK && handle != null;
    }
}
