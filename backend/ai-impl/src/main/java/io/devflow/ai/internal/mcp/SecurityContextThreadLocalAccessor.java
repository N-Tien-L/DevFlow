package io.devflow.ai.internal.mcp;

import io.micrometer.context.ThreadLocalAccessor;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Lets Reactor's automatic context propagation carry the caller's {@link SecurityContext} from the servlet thread
 * that blocks on an MCP message to the {@code boundedElastic} thread that runs the tool (T-035, design D1).
 *
 * <p>Only an authenticated context is captured. The restored context is a copy, and every reset or restore of an
 * absent value clears the holder, so a pooled thread never keeps another request's user.
 */
public final class SecurityContextThreadLocalAccessor implements ThreadLocalAccessor<SecurityContext> {

    public static final String KEY = "devflow.security-context";

    @Override
    public Object key() {
        return KEY;
    }

    @Override
    public SecurityContext getValue() {
        SecurityContext current = SecurityContextHolder.getContextHolderStrategy().getContext();
        return current.getAuthentication() != null ? current : null;
    }

    @Override
    public void setValue(SecurityContext value) {
        SecurityContext copy = SecurityContextHolder.getContextHolderStrategy().createEmptyContext();
        copy.setAuthentication(value.getAuthentication());
        SecurityContextHolder.getContextHolderStrategy().setContext(copy);
    }

    @Override
    public void setValue() {
        SecurityContextHolder.getContextHolderStrategy().clearContext();
    }

    @Override
    public void restore(SecurityContext previousValue) {
        setValue(previousValue);
    }

    @Override
    public void restore() {
        SecurityContextHolder.getContextHolderStrategy().clearContext();
    }
}
