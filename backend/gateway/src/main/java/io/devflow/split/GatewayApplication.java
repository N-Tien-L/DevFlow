package io.devflow.split;

public final class GatewayApplication {
    public static void main(String[] args) throws Exception {
        Management.start(() -> true, () -> {});
    }
}
