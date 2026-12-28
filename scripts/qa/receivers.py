"""Opt-in real receiver checks using existing Notification service Testcontainers fixtures."""
import json
import re
import subprocess as sp

from delivery import mailbox, received
from providers import Lab, SAFE, require


def modify(folder, secrets):
    email = folder / "NotificationEmailSplitIntegrationTest.java"
    chat = folder / "ChatWebhookDeliveryIntegrationTest.java"
    prefix = "Path.of(" + json.dumps(str(secrets)) + ")"
    text = email.read_text()
    # Only the dedicated test below is selected. Keep the service, outbox and worker intact.
    start = text.index('"--devflow.notification.mail.host=localhost"')
    end = text.index('"--devflow.notification.email.poll-ms=', start)
    text = text[:start] + f'''"--devflow.notification.mail.host=smtp-relay.brevo.com",
                "--devflow.notification.mail.port=587", "--devflow.notification.mail.starttls=true",
                "--devflow.notification.mail.username=" + setting("login"),
                "--devflow.verification.mail-from=" + setting("sender"),
                "--devflow.notification.mail.password-file=" + {prefix}.resolve("key"),
                ''' + text[end:]
    begin = text.index('        channel(user, "CI_FAILURE"', text.index("void aLateCiSummary"))
    snippet = text[begin:text.index("        assertThat(SMTP.to", begin)]
    email.write_text(text.rstrip()[:-1] + f'''
    private static String setting(String key) {{
        try {{ return Files.readString({prefix}.resolve(key)); }}
        catch (java.io.IOException e) {{ throw new IllegalStateException("Missing QA configuration"); }}
    }}

    @Test
    void liveReceiver() throws Exception {{
        VERIFIED.put(user, setting("account"));
        Files.writeString({prefix}.resolve("task"), task.toString());
{snippet}
        assertThat(jdbc.queryForObject("select status from notification_email_outbox", String.class))
                .isEqualTo("SENT");
    }}
}}
''')
    text = chat.read_text().replace("chat.connect(started);", "").replace("Retry the payment", "DevFlow QA alert")
    begin = text.index("        UUID pipeline =", text.index("void aFailedCiRun"))
    snippet = text[begin:text.index('        consume(event("git.pr_merged"', begin)]
    chat.write_text(text.rstrip()[:-1] + f'''
    @Test
    void liveReceiver() throws Exception {{
        webhook("DISCORD", Files.readString({prefix}.resolve("path")), true, "CI_FAILURE");
{snippet}
        drain();
        assertThat(statuses()).containsExactly("SENT");
    }}
}}
''')


def run(args, root):
    lab = Lab(args, root)
    private = root / "receiver"
    private.mkdir(mode=0o700)
    hook, login, key, sender, account, confirm, password = lab.keys(
        "DISCORD_TEST_WEBHOOK_URL", "BREVO_SMTP_LOGIN", "BREVO_SMTP_KEY", "BREVO_MAIL_FROM",
        "TEST_EMAIL_ADDRESS", "TEST_EMAIL", "TEST_EMAIL_APP_PASSWORD")
    require(re.fullmatch(r"https://discord\.com/api/webhooks/[0-9]+/[\w.-]+", hook), "webhook")
    require(account == confirm and re.fullmatch(r"[\w.+-]+@gmail\.com", account), "mailbox")
    for name, value in dict(path=hook.removeprefix("https://discord.com"), login=login,
                            key=key, sender=sender, account=account).items():
        (private / name).write_text(value)
    with mailbox(account, password) as box:
        first = int(box.response("UIDNEXT")[1][0])
    backend = lab.src / "backend"
    modify(backend / "service-notification/src/test/java/io/devflow/split", private)
    with (root / "receiver.log").open("wb") as log:
        outcome = sp.run(["./gradlew", "--no-build-cache", "--max-workers=2", ":service-notification:test",
                          "--tests", "*NotificationEmailSplitIntegrationTest.liveReceiver",
                          "--tests", "*ChatWebhookDeliveryIntegrationTest.liveReceiver"],
                         cwd=backend, env=SAFE, stdout=log, stderr=sp.STDOUT, timeout=480)
    from xml.etree import ElementTree
    for name, label in (("ChatWebhookDelivery", "Discord-sent"), ("NotificationEmailSplit", "SMTP-sent")):
        files = list((backend / "service-notification/build/test-results/test").glob(f"TEST-*.{name}IntegrationTest.xml"))
        ok = len(files) == 1 and any(c.get("name", "").startswith("liveReceiver") and len(c) == 0
                                     for c in ElementTree.parse(files[0]).iter("testcase"))
        lab.record(label, "PASS" if ok else "FAIL")
    if args.evidence.get("SMTP-sent") == "PASS":
        found = received(account, password, first, sender, (private / "task").read_text())
        lab.record("Gmail-CI", "PASS" if found else "FAIL")
    require(outcome.returncode == 0 and all(args.evidence.get(k) == "PASS"
            for k in ("Gmail-CI", "SMTP-sent", "Discord-sent")), "receiver verification")
