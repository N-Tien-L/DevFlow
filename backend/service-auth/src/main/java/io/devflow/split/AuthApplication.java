package io.devflow.split;

public final class AuthApplication {
    public static void main(String[] args) throws Exception {
        Database.launch("auth", 4, args);
    }
}
