package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class NotificationMailConfigurationTest {

    private static final String PREFIX = "devflow.notification.mail.";

    @TempDir
    Path secrets;

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean("notificationEmailExecutor", TaskExecutor.class, SyncTaskExecutor::new)
            .withBean(NotificationEmailWorker.class, () -> mock(NotificationEmailWorker.class))
            .withBean(NotificationDigests.class, () -> mock(NotificationDigests.class))
            .withUserConfiguration(NotificationMailConfiguration.class);

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void withoutAMailHostThereIsNoSenderAndTheContextStarts(String host) {
        context.run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(JavaMailSender.class));
        // An unset Compose variable arrives as an empty value.
        context.withPropertyValues(PREFIX + "host=" + host, PREFIX + "username=", PREFIX + "password-file=")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(JavaMailSender.class)
                        .as("nothing may use up the tries of a queued email").doesNotHaveBean(NotificationEmailScheduler.class));
    }

    @Test
    void aHostAloneRequiresEncryptedDelivery() {
        context.withPropertyValues(PREFIX + "host=smtp.example.test").run(ctx -> {
            assertThat(ctx).hasSingleBean(NotificationEmailScheduler.class);
            var sender = ctx.getBean(JavaMailSenderImpl.class);
            assertThat(sender.getHost()).isEqualTo("smtp.example.test");
            assertThat(sender.getPort()).isEqualTo(587);
            assertThat(sender.getUsername()).isNull();
            assertThat(sender.getJavaMailProperties())
                    .containsEntry("mail.smtp.auth", "false")
                    .containsEntry("mail.smtp.starttls.enable", "true")
                    .containsEntry("mail.smtp.starttls.required", "true")
                    .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
                    .containsEntry("mail.smtp.connectiontimeout", "5000")
                    .containsEntry("mail.smtp.timeout", "10000")
                    .containsEntry("mail.smtp.writetimeout", "10000");
        });
    }

    @Test
    void credentialsComeFromAFile() throws Exception {
        Path password = Files.writeString(secrets.resolve("smtp"), "from-the-file\n");
        context.withPropertyValues(PREFIX + "host=smtp.example.test", PREFIX + "port=2587",
                PREFIX + "username=mailer", PREFIX + "password-file=" + password).run(ctx -> {
            var sender = ctx.getBean(JavaMailSenderImpl.class);
            assertThat(sender.getPort()).isEqualTo(2587);
            assertThat(sender.getUsername()).isEqualTo("mailer");
            assertThat(sender.getPassword()).isEqualTo("from-the-file");
            assertThat(sender.getJavaMailProperties()).containsEntry("mail.smtp.auth", "true");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"mailpit", "localhost", "127.0.0.1"})
    void cleartextNeedsTheExplicitSettingAndALocalServer(String host) {
        context.withPropertyValues(PREFIX + "host=" + host, PREFIX + "port=1025", PREFIX + "starttls=false")
                .run(ctx -> assertThat(ctx.getBean(JavaMailSenderImpl.class).getJavaMailProperties())
                        .containsEntry("mail.smtp.starttls.enable", "false")
                        .containsEntry("mail.smtp.starttls.required", "false"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "host=smtp.example.test,starttls=false",
            "host=192.0.2.10,starttls=false",
            "host=3221225994,starttls=false",
            "host=0xC000020A,starttls=false",
            "host=mailpit,starttls=false,username=mailer,password-file=/dev/null",
            "host=smtp.example.test,username=mailer",
            "host=smtp.example.test,password-file=/dev/null",
            "host=smtp.example.test,username=mailer,password-file=/does/not/exist",
            "host=smtp.example.test,username=mailer,password-file=/dev/null",
            "host=smtp.example.test,port=0"})
    void unsafeOrIncompleteSettingsStopTheStartup(String settings) {
        String[] values = java.util.Arrays.stream(settings.split(",")).map(PREFIX::concat).toArray(String[]::new);
        context.withPropertyValues(values).run(ctx -> assertThat(ctx).hasFailed());
    }
}
