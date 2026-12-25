package io.devflow.split;

public final class NotificationApplication {
    public static void main(String[] args) throws Exception {
        Database.launch("notification", 3, args);
    }
}
