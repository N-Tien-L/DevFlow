package io.devflow.split;

public final class GitciApplication {
    public static void main(String[] args) throws Exception {
        Database.launch("gitci", 4, args);
    }
}
