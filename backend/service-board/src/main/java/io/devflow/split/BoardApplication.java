package io.devflow.split;

public final class BoardApplication {
    public static void main(String[] args) throws Exception {
        Database.launch("board", 6, args);
    }
}
