package dev.denismasterherobrine.argentum.common;

public record CapturedFailure(Throwable error) {
    @SuppressWarnings("unchecked")
    public <E extends Throwable> RuntimeException rethrow() throws E {
        throw (E) error;
    }
}
