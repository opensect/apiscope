package com.apiscope.core.chat;

import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.aiservice.AiServiceException;
import com.apiscope.core.aiservice.DocumentSyncService;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.scanner.EndpointRepository;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.lang.reflect.Field;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Streaming chat always closes with a {@code done} event, including
 * on the error path, so clients have one termination signal.
 */
class ChatStreamDoneTest {

    @Test
    @SuppressWarnings("unchecked")
    void errorPathSendsErrorThenDone() throws Exception {
        AiServiceClient aiService = mock(AiServiceClient.class);
        when(aiService.streamTimeoutSeconds()).thenReturn(10);
        when(aiService.chatStream(any(), any())).thenAnswer(invocation -> {
            AiServiceClient.StreamListener listener =
                    invocation.getArgument(1);
            listener.onError(new AiServiceException(503,
                    AiServiceException.UNAVAILABLE_KIND, "down"));
            return (Runnable) () -> {};
        });
        var controller = new ApiScopeChatController(
                mock(EndpointRepository.class), aiService,
                mock(DocumentSyncService.class));

        SseEmitter emitter = controller.chatStream(new ChatRequest("hi"));

        Field field = ResponseBodyEmitter.class
                .getDeclaredField("earlySendAttempts");
        field.setAccessible(true);
        Set<ResponseBodyEmitter.DataWithMediaType> sent =
                (Set<ResponseBodyEmitter.DataWithMediaType>)
                        field.get(emitter);
        String all = sent.stream()
                .map(data -> String.valueOf(data.getData()))
                .reduce("", String::concat);
        assertThat(all).contains("error").contains("[DONE]");
        assertThat(all.indexOf("error"))
                .isLessThan(all.indexOf("[DONE]"));
    }
}
