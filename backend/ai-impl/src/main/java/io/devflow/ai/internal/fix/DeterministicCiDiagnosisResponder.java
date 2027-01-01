package io.devflow.ai.internal.fix;

import io.devflow.ai.internal.llm.DeterministicResponder;
import java.util.Optional;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/** Offline answer: it names no evidence, so the check always hands the failure over. */
@Component
class DeterministicCiDiagnosisResponder implements DeterministicResponder {

    private static final String JSON = "{\"level\":\"HANDOFF\",\"cause\":\"Offline mode makes no diagnosis.\","
            + "\"evidence\":[],\"places\":[],\"hypotheses\":[],\"steps\":[],\"command\":null,\"verify\":null,"
            + "\"missing\":[]}";

    @Override
    public Optional<String> respond(Prompt prompt) {
        SystemMessage system = prompt.getSystemMessage();
        boolean mine = system != null && system.getText() != null
                && system.getText().startsWith(CiDiagnosisPrompts.ROLE_LINE);
        return mine ? Optional.of(JSON) : Optional.empty();
    }
}
