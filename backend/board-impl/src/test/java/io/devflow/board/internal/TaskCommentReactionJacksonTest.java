package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.AddCommentReactionRequest;
import io.devflow.board.api.CommentReactionEmoji;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TaskCommentReactionJacksonTest {

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        mapper.registerModule(new BoardJacksonConfiguration().boardStrictEstimationJacksonModule());
    }

    @ParameterizedTest
    @EnumSource(CommentReactionEmoji.class)
    void acceptsEveryAllowlistedEmojiString(CommentReactionEmoji emoji) throws Exception {
        AddCommentReactionRequest parsed = mapper.readValue(
                "{\"emoji\":\"" + emoji.name() + "\"}", AddCommentReactionRequest.class);
        assertThat(parsed.emoji()).isEqualTo(emoji);
    }

    @Test
    void rejectsOrdinalsUnlistedStringsUnknownFieldsAndNullEmoji() {
        assertThatThrownBy(() -> mapper.readValue("{\"emoji\":0}", AddCommentReactionRequest.class))
                .isInstanceOf(BoardApiException.class)
                .extracting(ex -> ((BoardApiException) ex).code())
                .isEqualTo("INVALID_REACTION_EMOJI");
        assertThatThrownBy(() -> mapper.readValue("{\"emoji\":\"FIRE\"}", AddCommentReactionRequest.class))
                .isInstanceOf(BoardApiException.class)
                .extracting(ex -> ((BoardApiException) ex).code())
                .isEqualTo("INVALID_REACTION_EMOJI");
        assertThatThrownBy(() -> mapper.readValue("{\"emoji\":\"thumbs_up\"}", AddCommentReactionRequest.class))
                .isInstanceOf(BoardApiException.class)
                .extracting(ex -> ((BoardApiException) ex).code())
                .isEqualTo("INVALID_REACTION_EMOJI");
        assertThatThrownBy(() -> mapper.readValue("{\"emoji\":null}", AddCommentReactionRequest.class))
                .isInstanceOf(BoardApiException.class)
                .extracting(ex -> ((BoardApiException) ex).code())
                .isEqualTo("INVALID_REACTION_EMOJI");
        assertThatThrownBy(() -> mapper.readValue("{}", AddCommentReactionRequest.class))
                .isInstanceOf(BoardApiException.class)
                .extracting(ex -> ((BoardApiException) ex).code())
                .isEqualTo("INVALID_REACTION_EMOJI");
        assertThatThrownBy(() -> mapper.readValue(
                "{\"emoji\":\"HEART\",\"extra\":true}", AddCommentReactionRequest.class))
                .isInstanceOf(BoardApiException.class)
                .extracting(ex -> ((BoardApiException) ex).code())
                .isEqualTo("UNKNOWN_FIELDS");
        assertThatThrownBy(() -> mapper.readValue("[\"HEART\"]", AddCommentReactionRequest.class))
                .isInstanceOf(BoardApiException.class)
                .extracting(ex -> ((BoardApiException) ex).code())
                .isEqualTo("INVALID_REQUEST");
    }
}
