package io.devflow.gitci.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class DraftPrPublishClient implements AutoCloseable {
    private final DraftPrGitObjects gitObjects;
    private final GitHubAppTransport transport;
    private final GitHubAppTransport.Exchange exchange;
    private final ObjectMapper json;

    @Autowired
    DraftPrPublishClient(DraftPrGitObjects gitObjects, ObjectMapper json) {
        this.gitObjects = gitObjects;
        this.json = json;
        this.transport = new GitHubAppTransport(json);
        this.exchange = transport::exchange;
    }

    DraftPrPublishClient(DraftPrGitObjects gitObjects, GitHubAppTransport.Exchange exchange) {
        this.gitObjects = gitObjects;
        this.json = new ObjectMapper();
        this.transport = null;
        this.exchange = exchange;
    }

    @Override
    @PreDestroy
    public void close() {
        if (transport != null) {
            transport.close();
        }
    }

    Link createDraftPullRequest(DraftPrAdmission.Scope scope, String credential,
            DraftPrGitObjects.Operation operation, DraftPrGitObjects.Commit commit, Runnable beforeMutation) {
        String repository = gitObjects.verifyForPullRequest(scope, credential, operation, commit);
        String body = pullBody(operation);
        beforeMutation.run();
        GitHubAppTransport.Reply reply = DraftPrGitObjects.sendMutation(
                exchange, "/repos/" + repository + "/pulls", credential, body);
        try {
            JsonNode payload = DraftPrGitObjects.successObject(reply);
            return verifyPull(payload, scope, operation, commit, repository);
        } catch (DraftPrGitObjects.PublishFailure failure) {
            throw DraftPrGitObjects.uncertain();
        }
    }

    private String pullBody(DraftPrGitObjects.Operation operation) {
        ObjectNode root = json.createObjectNode();
        root.put("title", "DevFlow draft " + operation.operationId());
        root.put("body", "Draft changes proposed by DevFlow for operation "
                + operation.operationId() + ".");
        root.put("head", "devflow/draft-pr/" + operation.operationId());
        root.put("base", operation.baseBranch());
        root.put("draft", true);
        try {
            return json.writeValueAsString(root);
        } catch (JsonProcessingException failure) {
            throw DraftPrGitObjects.invalid();
        }
    }

    private Link verifyPull(JsonNode payload, DraftPrAdmission.Scope scope,
                            DraftPrGitObjects.Operation operation,
                            DraftPrGitObjects.Commit commit, String repository) {
        long number = positiveLong(payload, "number");
        if (!"open".equals(requiredText(payload, "state"))) {
            throw DraftPrGitObjects.invalid();
        }
        JsonNode draft = payload.get("draft");
        if (draft == null || !draft.isBoolean() || !draft.booleanValue()) {
            throw DraftPrGitObjects.invalid();
        }

        JsonNode base = requiredObject(payload, "base");
        if (!operation.baseBranch().equals(requiredText(base, "ref"))
                || !operation.baseSha().equals(requiredText(base, "sha"))) {
            throw DraftPrGitObjects.invalid();
        }
        verifyRepository(requiredObject(base, "repo"), scope.remoteId(), repository);

        String expectedHead = "devflow/draft-pr/" + operation.operationId();
        JsonNode head = requiredObject(payload, "head");
        if (!expectedHead.equals(requiredText(head, "ref"))
                || !commit.sha().equals(requiredText(head, "sha"))) {
            throw DraftPrGitObjects.invalid();
        }
        verifyRepository(requiredObject(head, "repo"), scope.remoteId(), repository);

        String expectedUrl = "https://github.com/" + repository + "/pull/" + number;
        if (!expectedUrl.equals(requiredText(payload, "html_url"))) {
            throw DraftPrGitObjects.invalid();
        }
        return new Link(expectedUrl, number);
    }

    private static void verifyRepository(JsonNode repository, long remoteId, String canonicalName) {
        if (positiveLong(repository, "id") != remoteId
                || !canonicalName.equals(requiredText(repository, "full_name"))) {
            throw DraftPrGitObjects.invalid();
        }
    }

    private static long positiveLong(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw DraftPrGitObjects.invalid();
        }
        long result = value.longValue();
        if (result <= 0) {
            throw DraftPrGitObjects.invalid();
        }
        return result;
    }

    private static String requiredText(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual()) {
            throw DraftPrGitObjects.invalid();
        }
        return value.textValue();
    }

    private static JsonNode requiredObject(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isObject()) {
            throw DraftPrGitObjects.invalid();
        }
        return value;
    }

    record Link(String url, long number) {
        Link {
            if (url == null || url.isEmpty() || number <= 0) {
                throw DraftPrGitObjects.invalid();
            }
        }

        @Override
        public String toString() {
            return "Draft PR link";
        }
    }
}
