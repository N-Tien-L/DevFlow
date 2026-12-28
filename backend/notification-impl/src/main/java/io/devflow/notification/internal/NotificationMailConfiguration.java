package io.devflow.notification.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.util.StringUtils;

/**
 * SMTP client and email timers of split Notification, with the same rules as {@code AuthMailConfiguration}. The
 * monolith configures its own through {@code spring.mail} and {@code devflow.notification.email.enabled}.
 *
 * <p>Without a host nothing is sent and emails stay queued. Delivery is encrypted and the server certificate is
 * checked. Only a server on this machine or container network, used without credentials, may be reached in cleartext,
 * and only when {@code starttls} is turned off explicitly.
 */
@EnableConfigurationProperties(NotificationMailConfiguration.Settings.class)
class NotificationMailConfiguration {

    private static final String PREFIX = "devflow.notification.mail";

    @ConfigurationProperties(PREFIX)
    record Settings(String host, @DefaultValue("587") int port, String username, String passwordFile,
                    @DefaultValue("true") boolean starttls) {
    }

    /** An unset Compose variable arrives as an empty value, so an empty host counts as no host. */
    static class HostConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return StringUtils.hasText(context.getEnvironment().getProperty(PREFIX + ".host"));
        }
    }

    @Bean
    @Conditional(HostConfigured.class)
    NotificationEmailScheduler notificationEmailScheduler(
            @Qualifier("notificationEmailExecutor") TaskExecutor executor,
            NotificationEmailWorker worker, NotificationDigests digests) {
        return new NotificationEmailScheduler(executor, worker, digests);
    }

    @Bean
    @Conditional(HostConfigured.class)
    JavaMailSender notificationMailSender(Settings settings) {
        String host = settings.host().strip();
        boolean credentials = StringUtils.hasText(settings.username());
        if (settings.port() < 1 || settings.port() > 65535) {
            throw new IllegalStateException("The mail port must be between 1 and 65535");
        }
        if (credentials != StringUtils.hasText(settings.passwordFile())) {
            throw new IllegalStateException("The mail user name and the mail password file must be set together");
        }
        if (!settings.starttls() && (credentials || !isLocal(host))) {
            throw new IllegalStateException(
                    "Mail without STARTTLS is allowed only for a local server that takes no credentials");
        }

        var sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(settings.port());
        if (credentials) {
            sender.setUsername(settings.username().strip());
            sender.setPassword(readPassword(settings.passwordFile().strip()));
        }
        String encrypted = Boolean.toString(settings.starttls());
        var smtp = sender.getJavaMailProperties();
        smtp.setProperty("mail.smtp.auth", Boolean.toString(credentials));
        smtp.setProperty("mail.smtp.starttls.enable", encrypted);
        smtp.setProperty("mail.smtp.starttls.required", encrypted);
        smtp.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        smtp.setProperty("mail.smtp.connectiontimeout", "5000");
        smtp.setProperty("mail.smtp.timeout", "10000");
        smtp.setProperty("mail.smtp.writetimeout", "10000");
        return sender;
    }

    /** Loopback, or a name without a domain such as a Compose service. A leading digit may be a whole IPv4 address. */
    private static boolean isLocal(String host) {
        return host.equals("127.0.0.1") || host.matches("[A-Za-z][A-Za-z0-9-]*");
    }

    private static String readPassword(String file) {
        String password;
        try {
            password = Files.readString(Path.of(file)).strip();
        } catch (IOException unreadable) {
            throw new IllegalStateException("The mail password file cannot be read");
        }
        if (password.isEmpty()) {
            throw new IllegalStateException("The mail password file is empty");
        }
        return password;
    }
}
