package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.exc.InputCoercionException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.devflow.board.api.CreateTaskRequest;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskLinkDirection;
import io.devflow.board.api.UpdateTaskRequest;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers strict JSON token deserializers for board task estimation and dependency requests
 * inside {@code board-impl} so {@code board-api} stays Jackson-free while rejecting float truncation,
 * string-to-int coercion, and numeric enum ordinals across POST, PUT, and PATCH.
 */
@Configuration
class BoardJacksonConfiguration {

    @Bean
    Module boardStrictEstimationJacksonModule() {
        SimpleModule module = new SimpleModule("boardStrictEstimation");
        module.addDeserializer(TaskIssueType.class, new StrictStringEnumDeserializer<>(TaskIssueType.class));
        module.addDeserializer(TaskLinkDirection.class, new StrictStringEnumDeserializer<>(TaskLinkDirection.class));
        module.setMixInAnnotation(CreateTaskRequest.class, CreateTaskRequestMixIn.class);
        module.setMixInAnnotation(UpdateTaskRequest.class, UpdateTaskRequestMixIn.class);
        return module;
    }

    abstract static class CreateTaskRequestMixIn {
        @JsonDeserialize(using = StrictStoryPointsDeserializer.class)
        abstract void setStoryPoints(Integer storyPoints);
    }

    abstract static class UpdateTaskRequestMixIn {
        @JsonDeserialize(using = StrictStoryPointsDeserializer.class)
        abstract void setStoryPoints(Integer storyPoints);
    }

    static final class StrictStoryPointsDeserializer extends StdDeserializer<Integer> {

        private static final String INVALID_STORY_POINTS_MESSAGE =
                "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.";

        StrictStoryPointsDeserializer() {
            super(Integer.class);
        }

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonToken token = parser.currentToken();
            if (token == JsonToken.VALUE_NULL) {
                return null;
            }
            if (token == JsonToken.VALUE_NUMBER_INT) {
                try {
                    return parser.getIntValue();
                } catch (InputCoercionException overflow) {
                    throw BoardApiException.badRequest("INVALID_STORY_POINTS", INVALID_STORY_POINTS_MESSAGE);
                }
            }
            throw BoardApiException.badRequest("INVALID_STORY_POINTS", INVALID_STORY_POINTS_MESSAGE);
        }
    }

    static final class StrictStringEnumDeserializer<E extends Enum<E>> extends StdDeserializer<E> {

        private final Class<E> enumType;

        StrictStringEnumDeserializer(Class<E> enumType) {
            super(enumType);
            this.enumType = enumType;
        }

        @Override
        @SuppressWarnings("unchecked")
        public E deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return (E) context.handleUnexpectedToken(enumType, parser);
            }
            String text = parser.getText();
            try {
                return Enum.valueOf(enumType, text);
            } catch (IllegalArgumentException invalid) {
                return (E) context.handleWeirdStringValue(enumType, text, "Invalid value for " + enumType.getSimpleName());
            }
        }
    }
}
