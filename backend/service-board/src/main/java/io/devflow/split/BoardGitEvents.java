package io.devflow.split;

import java.util.function.Function;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;

/** Starts the Git consumer when the beans that run automation rules are ready, and stops it with the context. */
final class BoardGitEvents implements ApplicationListener<ContextRefreshedEvent>, AutoCloseable {
    private final Function<ApplicationContext, AutoCloseable> consumer;
    private AutoCloseable running;

    BoardGitEvents(Function<ApplicationContext, AutoCloseable> consumer) {
        this.consumer = consumer;
    }

    @Override
    public synchronized void onApplicationEvent(ContextRefreshedEvent event) {
        // The management port has a child context, which reports to its parent as well.
        if (running == null && event.getApplicationContext().getParent() == null) {
            running = consumer.apply(event.getApplicationContext());
        }
    }

    @Override
    public synchronized void close() throws Exception {
        if (running != null) running.close();
    }
}
